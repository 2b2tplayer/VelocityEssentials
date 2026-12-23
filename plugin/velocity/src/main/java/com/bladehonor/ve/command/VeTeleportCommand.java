package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.UUID;

/**
 * /ppvanish &lt;玩家名&gt; —— 【管理员】隐身传送到该玩家所在的服务器与世界。
 * （原来的 /pptp；现在的 /pptp 是"把玩家传送到执行人位置"，两者用途相反。）
 *
 * <p>流程：代理先把管理员切到目标所在的服务器（加入 allowTransfer 白名单以绕过跨服守卫），
 * 再通过 {@code ve:vanish} 通道把（管理员, 目标玩家）发给那台子服；
 * 子服的 PPBridge 收到后把管理员设为旁观模式并传送到目标玩家身上 ——
 * 于是管理员"隐身"地落在目标的同一世界、同一位置。
 *
 * <p><b>为什么必须由子服插件完成：</b>Velocity 层拿不到"玩家在哪个世界"，
 * 也无法改变玩家的游戏模式与隐身状态 —— 这些只有子服能办。
 * 所以<b>目标所在的子服必须装 PPBridge</b>，否则管理员只会被切服、不会隐身传送
 * （这时会在聊天栏看到"隐身传送请求发送失败"）。
 *
 * <p>退出隐身：在子服执行 {@code /ppbridge vanish off} 恢复原来的游戏模式。
 */
public class VeTeleportCommand implements SimpleCommand {

    /** 权限节点 */
    public static final String PERMISSION = "admin.velocityessentials.teleport";

    private final VelocityEssentials plugin;

    public VeTeleportCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();

        // 隐身传送要改变执行者自己的游戏模式，所以只能由玩家执行
        if (!(source instanceof Player admin)) {
            source.sendMessage(msg("§c该命令只能由玩家使用。"));
            return;
        }

        String[] args = invocation.arguments();
        if (args.length == 0) {
            admin.sendMessage(msg("§c用法：§f/ppvanish <玩家名>§c（隐身后传送到该玩家所在处）"));
            return;
        }

        String name = String.join(" ", args).trim();
        Player target = plugin.getServer().getPlayer(name).orElse(null);
        if (target == null) {
            admin.sendMessage(msg("§c玩家 §f" + name + "§c 不在线。"));
            return;
        }

        RegisteredServer targetServer = target.getCurrentServer()
                .map(ServerConnection::getServer)
                .orElse(null);
        if (targetServer == null) {
            admin.sendMessage(msg("§c玩家 §f" + target.getUsername() + "§c 尚未连接到任何服务器。"));
            return;
        }

        // 已经和目标同处一台服务器：不用跨服，直接让本服的 PPBridge 处理
        boolean sameServer = admin.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName())
                .map(n -> n.equals(targetServer.getServerInfo().getName()))
                .orElse(false);
        if (sameServer) {
            sendVanish(admin, target, targetServer);
            return;
        }

        UUID uuid = admin.getUniqueId();
        // 标记跨服白名单，让 ServerGuardListener 放行本次连接
        plugin.getMatchManager().markAllowTransfer(uuid);
        plugin.getLogger().info("管理员 {} 请求隐身传送到玩家 {}（服务器 {}）",
                admin.getUsername(), target.getUsername(), targetServer.getServerInfo().getName());

        admin.showTitle(Title.title(
                msg(plugin.getConfig().getMessage("vanish-sending-title", "player", target.getUsername())),
                msg(plugin.getConfig().getMessage("vanish-sending-subtitle"))));

        admin.createConnectionRequest(targetServer).connectWithIndication()
                .whenComplete((ok, error) -> {
                    plugin.getMatchManager().unmarkAllowTransfer(uuid);
                    if (error != null || !Boolean.TRUE.equals(ok)) {
                        admin.sendMessage(msg("§c隐身传送失败：目标服务器可能已满或暂时不可用。"));
                        plugin.getLogger().warn("管理员 {} 隐身传送到玩家 {} 失败：{}",
                                admin.getUsername(), target.getUsername(),
                                error == null ? "服务端拒绝（可能已满）" : String.valueOf(error));
                        return;
                    }
                    // 已到达目标服，此时该服上有管理员这名玩家，插件消息才投递得进去
                    sendVanish(admin, target, targetServer);
                });
    }

    /** 把（管理员, 目标玩家）发给目标所在子服；子服的 PPBridge 负责隐身 + 传送到目标处 */
    private void sendVanish(Player admin, Player target, RegisteredServer server) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(admin.getUsername());
            out.writeUTF(target.getUsername());
            server.sendPluginMessage(VelocityEssentials.VANISH_CHANNEL, buffer.toByteArray());
            plugin.getLogger().info("已向子服 {} 发送隐身传送请求：{} → {}",
                    server.getServerInfo().getName(), admin.getUsername(), target.getUsername());
            // 记下"这个管理员正在观察这个玩家"：/gm1 的第一格头像就是它，点开即处罚界面
            plugin.getGmCommand().markObserved(admin.getUniqueId(), target.getUsername());
        } catch (IOException e) {
            plugin.getLogger().warn("发送隐身传送请求失败：{}", e.getMessage());
            admin.sendMessage(msg("§c隐身传送请求发送失败，请确认目标服务器已安装 PPBridge。"));
        }
    }

    /**
     * 可点击的"隐身传送"链接：点击即以点击者自己的身份执行 /ppvanish &lt;玩家名&gt;。
     * 供本命令与 /pplist、/ppplayer 的输出共用。
     */
    public static Component teleportLink(String playerName) {
        return Component.text("[隐身传送]").color(NamedTextColor.GREEN)
                .clickEvent(ClickEvent.runCommand("/ppvanish " + playerName))
                .hoverEvent(HoverEvent.showText(Component.text(
                        "点击隐身传送到 " + playerName + " 所在的服务器与世界")));
    }

    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
