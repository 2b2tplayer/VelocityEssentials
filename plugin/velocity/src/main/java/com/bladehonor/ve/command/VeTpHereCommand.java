package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;

/**
 * /pptp &lt;玩家…&gt; —— 【管理员】把指定玩家传送到执行人当前所在服务器的位置。
 *
 * <p>代理层只知道"玩家在哪台子服"，拿不到坐标；所以流程是：
 * 先把目标跨服送到执行人所在子服，再通过 {@code ve:tp-here} 通道告诉子服
 * 「把这些人传到执行人脚下」，由子服插件（VelocityEssentialsBridge）完成真正的传送。
 *
 * <p>执行人必须是玩家（要有位置可传），权限节点与隐身传送共用
 * {@code admin.velocityessentials.teleport}。
 */
public class VeTpHereCommand implements SimpleCommand {

    /** 权限节点：与 /ppvanish 共用 */
    public static final String PERMISSION = "admin.velocityessentials.teleport";

    private final VelocityEssentials plugin;

    public VeTpHereCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player executor)) {
            source.sendMessage(msg("§c该命令只能由玩家使用（需要以你的位置作为传送目标）。"));
            return;
        }
        String[] args = invocation.arguments();
        if (args.length == 0) {
            executor.sendMessage(msg("§c用法：§f/pptp <玩家名…>§c（把这些人传送到你所在的位置）"));
            return;
        }
        RegisteredServer dest = executor.getCurrentServer()
                .map(ServerConnection::getServer)
                .orElse(null);
        if (dest == null) {
            executor.sendMessage(msg("§c你还没有连接到任何服务器。"));
            return;
        }

        for (String name : args) {
            Player target = plugin.getServer().getPlayer(name).orElse(null);
            if (target == null) {
                executor.sendMessage(msg("§c玩家 §f" + name + "§c 不在线。"));
                continue;
            }
            if (target.getUniqueId().equals(executor.getUniqueId())) {
                continue;
            }
            boolean sameServer = target.getCurrentServer()
                    .map(conn -> conn.getServer().getServerInfo().getName()
                            .equalsIgnoreCase(dest.getServerInfo().getName()))
                    .orElse(false);
            if (sameServer) {
                sendTeleport(dest, executor, target);
                continue;
            }
            moveThenTeleport(executor, target, dest);
        }
    }

    /** 目标在别的子服：先跨服过去，到了再让那台子服把它拉到执行人位置 */
    private void moveThenTeleport(Player executor, Player target, RegisteredServer dest) {
        UUID uuid = target.getUniqueId();
        String name = target.getUsername();
        // 跨服守卫默认拦玩家主动切服，这里临时放行本次连接
        plugin.getMatchManager().markAllowTransfer(uuid);
        plugin.getLogger().info("管理员 {} 请求把 {} 传送到 {}",
                executor.getUsername(), name, dest.getServerInfo().getName());

        target.createConnectionRequest(dest).connectWithIndication()
                .whenComplete((ok, error) -> {
                    plugin.getMatchManager().unmarkAllowTransfer(uuid);
                    if (error != null || !Boolean.TRUE.equals(ok)) {
                        executor.sendMessage(msg("§c把 §f" + name
                                + "§c 传送过来失败：目标服务器可能已满或暂时不可用。"));
                        plugin.getLogger().warn("把 {} 传送到 {} 失败：{}", name,
                                dest.getServerInfo().getName(),
                                error == null ? "服务端拒绝（可能已满）" : String.valueOf(error));
                        return;
                    }
                    // 刚连上时子服可能还没把玩家放进来，稍等一拍再发传送请求
                    plugin.getServer().getScheduler()
                            .buildTask(plugin, () -> plugin.getServer().getPlayer(uuid)
                                    .ifPresent(arrived -> sendTeleport(dest, executor, arrived)))
                            .delay(Duration.ofMillis(500))
                            .schedule();
                });
    }

    /** 请目标子服把玩家传送到执行人所在位置 */
    private void sendTeleport(RegisteredServer server, Player executor, Player target) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(64);
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(executor.getUsername());
            out.writeInt(1);
            out.writeUTF(target.getUsername());
            out.flush();
            server.sendPluginMessage(VelocityEssentials.TP_HERE_CHANNEL, buffer.toByteArray());
            executor.sendMessage(msg("§a已把 §f" + target.getUsername() + "§a 传送到你的位置。"));
        } catch (IOException e) {
            plugin.getLogger().warn("发送传送请求失败：{}", e.getMessage());
            executor.sendMessage(msg("§c传送请求发送失败，请确认目标服务器已安装 VelocityEssentialsBridge。"));
        }
    }

    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
