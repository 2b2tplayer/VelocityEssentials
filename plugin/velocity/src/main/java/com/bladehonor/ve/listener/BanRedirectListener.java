package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.Optional;
import java.util.UUID;

/**
 * 封禁玩家重定向（小黑屋）的「代理侧」分支。
 *
 * <p>服务器上 LiteBans 同时装在代理和各子服：
 * <ul>
 *   <li>代理版 LiteBans 在 {@link ServerPreConnectEvent} 里检查封禁并拒绝这次连接
 *       （它自己不会触发 {@code KickedFromServerEvent}，因为玩家压根没连上子服）；</li>
 *   <li>子服版 LiteBans 在握手阶段拒绝时，才会走 {@link KickHandler} 的那条路径。</li>
 * </ul>
 *
 * <p>所以这里用 {@link PostOrder#LAST} 排在 LiteBans 之后，检查"这次连接是不是被拒了"，
 * 再用 LiteBans API（反射调用，不硬依赖它的 jar）确认这名玩家确实处于封禁状态。
 * 两者都成立时，把目标从"被拒绝的服务器"改成配置里的小黑屋服务器。
 *
 * <p>只接管<b>确实被封禁</b>的玩家：普通原因（跨服无权限、服务器满员等）的拒绝原样保留。
 */
public class BanRedirectListener {

    private final VelocityEssentials plugin;
    /** LiteBans API 反射失败时只告警一次，避免刷屏 */
    private boolean apiErrorLogged;

    public BanRedirectListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe(order = PostOrder.LAST)
    public void onPreConnect(ServerPreConnectEvent event) {
        VEConfig cfg = plugin.getConfig();
        if (!cfg.isBanRedirectEnabled()) {
            return;
        }
        // 只处理"被拒绝"的连接；正常放行的一律不碰
        if (event.getResult().isAllowed()) {
            return;
        }

        Player player = event.getPlayer();
        String banServerName = cfg.getBanRedirectServer();

        // 玩家当前就在小黑屋里 → 不要把他再"送"回小黑屋（会自锁）
        if (player.getCurrentServer()
                .map(c -> c.getServerInfo().getName().equalsIgnoreCase(banServerName))
                .orElse(false)) {
            return;
        }

        Optional<RegisteredServer> banServer = plugin.getServer().getServer(banServerName);
        if (banServer.isEmpty() || !plugin.isBanServerAvailable()) {
            // 小黑屋没注册或已离线 → 保持原拒绝，由 LiteBans 自己断开并显示封禁屏幕
            plugin.getLogger().warn("玩家 {} 被封禁拒绝连接，但小黑屋 {} 不可用（未注册或已离线）"
                    + " → 保持原拒绝，交给 LiteBans 显示封禁屏幕",
                    player.getUsername(), banServerName);
            return;
        }

        // 必须确认是封禁导致的拒绝，否则会把"没权限跨服"等正常拒绝也送进小黑屋
        if (!isBanned(player.getUniqueId())) {
            return;
        }

        plugin.getMatchManager().markAllowTransfer(player.getUniqueId());
        event.setResult(ServerPreConnectEvent.ServerResult.allowed(banServer.get()));

        // 放行标记只用于这一次重定向，几秒后清掉，避免变成永久的"可随意跨服"
        plugin.getServer().getScheduler()
                .buildTask(plugin, () ->
                        plugin.getMatchManager().unmarkAllowTransfer(player.getUniqueId()))
                .delay(3, java.util.concurrent.TimeUnit.SECONDS)
                .schedule();

        String notice = cfg.getBanRedirectMessage();
        if (notice != null && !notice.isBlank() && plugin.markBanNotice(player.getUniqueId())) {
            // 配置里写的是 & 颜色代码，统一转成 § 再解析，否则玩家会看到原样的 "&c"
            player.sendMessage(LegacyComponentSerializer.legacySection()
                    .deserialize(notice.replace('&', '§')));
        }
        plugin.getLogger().info("玩家 {} 被封禁，连接 {} 被拒绝 → 改送小黑屋 {}",
                player.getUsername(),
                event.getOriginalServer().getServerInfo().getName(),
                banServerName);
    }

    /**
     * 用 LiteBans API 查询玩家是否处于封禁状态。
     *
     * <p>走反射是为了不把 LiteBans 变成编译期依赖（它不在 Maven 中央仓库）。
     * 查询失败时一律返回 false —— 宁可让玩家看到原来的拒绝屏幕，也不要错误地放进小黑屋。
     */
    private boolean isBanned(UUID uuid) {
        try {
            Class<?> database = Class.forName("litebans.api.Database");
            Object instance = database.getMethod("get").invoke(null);
            if (instance == null) {
                return false;
            }
            Object anyScope = database.getField("ANY_SERVER_SCOPE").get(null);
            Object result = database
                    .getMethod("isPlayerBanned", UUID.class, String.class)
                    .invoke(instance, uuid, anyScope);
            return result instanceof Boolean b && b;
        } catch (Throwable t) {
            if (!apiErrorLogged) {
                apiErrorLogged = true;
                plugin.getLogger().warn("调用 LiteBans API 失败（封禁重定向将不会触发）：{}", t.toString());
            }
            return false;
        }
    }
}
