package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.ban.BanStore;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.Optional;

/**
 * /backlogin —— 从小黑屋返回登录服。
 *
 * <p>为什么需要单独一个命令：在小黑屋里的玩家还没走完登录流程（登录服负责认证），
 * 权限组也没加载，`/pp`、`/hub`、`/server` 这些要么没权限、要么被跨服守卫拦住，
 * 想回去只能断开重连。这个命令给他们一条直接回登录服的路。
 *
 * <p><b>只允许在小黑屋使用</b>：其他服务器上执行一律提示"只能在小黑屋使用"，
 * 避免变成绕过跨服守卫的万能跳服命令。
 *
 * <p>如果玩家其实还在封禁期（例如管理员解封后数据库没刷新），连接登录服只会被
 * LiteBans 再踢回来，所以先查一次封禁状态，还在封禁期就直接拒绝并提示。
 */
public class BackLoginCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public BackLoginCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            source.sendMessage(msg("&c该命令只能由玩家使用。"));
            return;
        }

        String banServer = plugin.getConfig().getBanRedirectServer();
        String current = player.getCurrentServer()
                .map(s -> s.getServerInfo().getName())
                .orElse("");

        if (!current.equalsIgnoreCase(banServer)) {
            player.sendMessage(msg("&c该命令只能在小黑屋 &f" + banServer + " &c使用。"));
            return;
        }

        String loginServerName = plugin.getConfig().getBanRedirectLoginServer();
        Optional<RegisteredServer> loginServer = plugin.getServer().getServer(loginServerName);
        if (loginServer.isEmpty()) {
            plugin.getLogger().warn("玩家 {} 请求返回登录服，但 {} 未在 velocity.toml 注册",
                    player.getUsername(), loginServerName);
            player.sendMessage(msg("&c登录服当前不可用，请稍后重新连接服务器。"));
            return;
        }

        BanStore banStore = plugin.getBanStore();
        if (banStore != null && banStore.isEnabled()) {
            String ip = player.getRemoteAddress().getAddress().getHostAddress();
            banStore.lookup(player.getUniqueId(), ip).thenAccept(info -> {
                if (info != null && info.active(System.currentTimeMillis())) {
                    player.sendMessage(msg("&c你仍处于封禁状态，无法返回登录服。"));
                    return;
                }
                connect(player, loginServer.get());
            }).exceptionally(err -> {
                // 查库失败不阻塞：照常尝试连登录服，真被封禁会被 LiteBans 再送回来
                connect(player, loginServer.get());
                return null;
            });
            return;
        }

        connect(player, loginServer.get());
    }

    private void connect(Player player, RegisteredServer target) {
        String targetName = target.getServerInfo().getName();
        plugin.getMatchManager().markAllowTransfer(player.getUniqueId());
        player.createConnectionRequest(target)
                .connectWithIndication()
                .whenComplete((ok, error) -> {
                    plugin.getMatchManager().unmarkAllowTransfer(player.getUniqueId());
                    if (error != null || !Boolean.TRUE.equals(ok)) {
                        plugin.getLogger().warn("玩家 {} 从小黑屋返回登录服 {} 的连接被拒：{}",
                                player.getUsername(), targetName,
                                error == null ? "服务端拒绝（可能已满或未启动）" : String.valueOf(error));
                        player.sendMessage(msg("&c返回登录服失败，请稍后重新连接服务器。"));
                        return;
                    }
                    plugin.getLogger().info("玩家 {} 从小黑屋返回登录服 {}", player.getUsername(), targetName);
                });
    }

    /** 配置里写的是 & 颜色代码，转成 § 再解析 */
    private static Component msg(String text) {
        return LegacyComponentSerializer.legacySection().deserialize(text.replace('&', '§'));
    }
}
