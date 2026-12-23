package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.Optional;
import java.util.UUID;

/**
 * 封禁玩家的"首次入服重定向"——在 Velocity 决定把玩家送到 try 列表第一个服务器之前，
 * 先查 LiteBans 数据库，确认封禁后直接把初始服务器改成小黑屋。
 *
 * <p><b>为什么要在这个事件里做，而不是继续用 {@link BanRedirectListener}？</b>
 * <ul>
 *   <li>代理版 LiteBans 在玩家登录成功后，会对"要连初始服务器"这件事做两个动作：
 *       <ol>
 *         <li>{@code ServerPreConnectEvent} 里 setResult(DENY) —— 我们的 BanRedirectListener
 *             在 LAST 里把这个 DENY 改回 ALLOW(banServer)，日志上也确实看到玩家连到了 ban；</li>
 *         <li><b>同时调用 {@code player.disconnect(封禁原因)} 直接关掉整个玩家 channel</b> —— 这个
 *             动作跟 ServerPreConnectEvent 完全独立，我们在任何 ServerPreConnectEvent 监听器
 *             里都拦不住。结果就是玩家刚连上 ban 服，channel 立刻被关掉，表现就是"还是封禁屏幕"。</li>
 *       </ol></li>
 *   <li>在 {@code PlayerChooseInitialServerEvent} 里直接 setInitialServer(banServer)，
 *       Velocity 会跳过 try 列表、跳过 login、直接连 ban 服。LiteBans 的"连 login 服被拒绝"
 *       这条路径根本不会发生，它就没有理由主动 disconnect 玩家了。</li>
 * </ul>
 *
 * <p>之后玩家在服务器之间切换时（{@code /server}、匹配、从大厅跳玩法）仍然由
 * {@link BanRedirectListener} + {@link com.bladehonor.ve.listener.KickHandler} 两条路径接管。
 * 本监听器只负责"玩家刚进代理、第一次要选初始服务器"这个瞬间。
 */
public class InitialBanRedirectListener {

    private final VelocityEssentials plugin;
    private boolean apiErrorLogged;

    public InitialBanRedirectListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe(order = PostOrder.LAST)
    public void onChooseInitialServer(PlayerChooseInitialServerEvent event) {
        VEConfig cfg = plugin.getConfig();
        if (!cfg.isBanRedirectEnabled()) {
            return;
        }

        Player player = event.getPlayer();

        Optional<RegisteredServer> currentInitial = event.getInitialServer();
        String banServerName = cfg.getBanRedirectServer();

        // 已经在被送到 ban 服了（比如管理员用 /pp 匹配时 banServerName 被设成别的、
        // 或 Velocity try 列表第一个碰巧就是 ban），不要再套娃
        if (currentInitial.isPresent()
                && currentInitial.get().getServerInfo().getName().equalsIgnoreCase(banServerName)) {
            return;
        }

        Optional<RegisteredServer> banServer = plugin.getServer().getServer(banServerName);
        if (banServer.isEmpty() || !plugin.isBanServerAvailable()) {
            // 小黑屋没注册或已离线 → 不重定向，交给代理版 LiteBans 自己拒绝并显示封禁屏幕
            plugin.getLogger().warn("封禁玩家 {} 首次入服，但小黑屋 {} 不可用（未注册或已离线）"
                    + " → 不重定向，交给 LiteBans 显示封禁屏幕",
                    player.getUsername(), banServerName);
            return;
        }

        if (!isBanned(player.getUniqueId())) {
            return;
        }

        event.setInitialServer(banServer.get());

        String notice = cfg.getBanRedirectMessage();
        if (notice != null && !notice.isBlank() && plugin.markBanNotice(player.getUniqueId())) {
            // 配置里写的是 & 颜色代码，统一转成 § 再解析，否则玩家会看到原样的 "&c"
            player.sendMessage(LegacyComponentSerializer.legacySection()
                    .deserialize(notice.replace('&', '§')));
        }
        plugin.getLogger().info("玩家 {} 首次入服时已被封禁 → 直接送小黑屋 {}（跳过了 try 列表）",
                player.getUsername(), banServerName);
    }

    /** 反射调代理版 LiteBans 的 isPlayerBanned(UUID, ANY_SERVER_SCOPE)，不硬依赖它的 jar */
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
                plugin.getLogger().warn("调用 LiteBans API 失败（首次入服重定向不可用）：{}", t.toString());
            }
            return false;
        }
    }
}
