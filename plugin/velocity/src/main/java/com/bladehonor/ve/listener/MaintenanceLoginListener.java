package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/**
 * 维护模式下拦截未授权玩家登录。
 *
 * <p>用 {@link LoginEvent} 而不是 {@code ServerPreConnectEvent}：维护期间压根不该让玩家
 * 进入代理（不占名额、不进大厅、不触发后续匹配），在登录阶段直接拒绝最干净。
 *
 * <p>放行条件（任一满足）：
 * <ul>
 *   <li>维护模式未开启；</li>
 *   <li>玩家名在维护白名单里；</li>
 *   <li>玩家有 {@code admin.velocityessentials.maintenance} 权限（管理员临时进服处理事务）。</li>
 * </ul>
 *
 * <p>注意顺序：LATE 保证在 LiteBans 之后执行 —— 被封禁的玩家仍然看到封禁提示，
 * 不会被"服务器维护中"这句话盖掉。
 */
public class MaintenanceLoginListener {

    private final VelocityEssentials plugin;

    public MaintenanceLoginListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe(order = PostOrder.LATE)
    public void onLogin(LoginEvent event) {
        if (!event.getResult().isAllowed()) {
            return;   // 前面已经有人拒绝了（比如 LiteBans），保持原提示
        }
        if (plugin.getMaintenanceManager() == null || !plugin.getMaintenanceManager().isEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (plugin.getMaintenanceManager().isWhitelisted(player.getUsername())) {
            return;
        }
        if (player.hasPermission("admin.velocityessentials.maintenance")) {
            return;
        }
        plugin.getLogger().info("维护模式拦截玩家 {}（不在白名单）", player.getUsername());
        event.setResult(ResultedEvent.ComponentResult.denied(kickMessage()));
    }

    private Component kickMessage() {
        String text = plugin.getConfig().getMaintenanceKickMessage();
        return LegacyComponentSerializer.legacySection().deserialize(text.replace('&', '§'));
    }
}
