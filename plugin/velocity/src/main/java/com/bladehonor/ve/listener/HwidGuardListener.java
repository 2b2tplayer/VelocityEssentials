package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/**
 * HWID 黑名单拦截：只拦"绑定类命令"（默认 {@code /bd /bind} 等）。
 *
 * <p>受限玩家不会被拒绝进入任何服务器 —— 限制链路是
 * {@code /pp} 只进黑屋池 + {@code /go} 提示无法使用（见 HwidManager#isRestricted）。
 * 早前这里还有"禁止连接配置里的服务器"，会在换服瞬间把人踢掉，
 * 与"只进黑屋"的设计冲突，已移除。
 */
public class HwidGuardListener {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();

    private final VelocityEssentials plugin;

    public HwidGuardListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onCommand(CommandExecuteEvent event) {
        if (!(event.getCommandSource() instanceof Player player)) {
            return;
        }
        if (!plugin.getConfig().isHwidEnabled()) {
            return;
        }
        if (plugin.getHwidManager().isCommandAllowed(player, event.getCommand())) {
            return;
        }
        event.setResult(CommandExecuteEvent.CommandResult.denied());
        player.sendMessage(LEGACY.deserialize("&c你的设备已被封禁，无法使用该命令。"));
    }
}
