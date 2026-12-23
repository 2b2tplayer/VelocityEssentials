package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/**
 * 跨服守卫：
 * 1) 拦截 /server 命令 —— 无 admin.velocityessentials.server 权限的玩家禁止使用；
 * 2) ServerPreConnectEvent 兜底 —— 拦截一切非白名单的跨服（放行首次进服与匹配流程）。
 */
public class ServerGuardListener {

    /** 跨服权限节点 */
    public static final String PERMISSION = "admin.velocityessentials.server";

    private final VelocityEssentials plugin;

    public ServerGuardListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 拦截 /server 命令 */
    @Subscribe
    public void onCommand(CommandExecuteEvent event) {
        String raw = event.getCommand() == null ? "" : event.getCommand().trim();
        if (raw.startsWith("/")) {
            raw = raw.substring(1);
        }
        String lower = raw.toLowerCase();
        if (!(lower.equals("server") || lower.startsWith("server "))) {
            return;
        }

        CommandSource source = event.getCommandSource();
        if (source instanceof Player player && !player.hasPermission(PERMISSION)) {
            event.setResult(CommandExecuteEvent.CommandResult.denied());
            player.sendMessage(msg(plugin.getConfig().getMessage("no-server-permission")));
        }
    }

    /** 兜底拦截：一切未授权的跨服 */
    @Subscribe
    public void onPreConnect(ServerPreConnectEvent event) {
        if (!plugin.getConfig().isBlockPreConnect()) {
            return;
        }
        Player player = event.getPlayer();
        // 放行首次进服（尚未连接任何服务器）
        if (player.getCurrentServer().isEmpty()) {
            return;
        }
        // 放行有权限者
        if (player.hasPermission(PERMISSION)) {
            return;
        }
        // 放行匹配流程自己发起的连接
        if (plugin.getMatchManager().isAllowedTransfer(player.getUniqueId())) {
            return;
        }

        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        player.sendMessage(msg(plugin.getConfig().getMessage("no-server-permission")));
    }

    /** 玩家掉线时清理匹配状态 */
    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        plugin.getMatchManager().cleanup(event.getPlayer().getUniqueId());
    }

    private net.kyori.adventure.text.Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
