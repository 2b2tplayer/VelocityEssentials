package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.command.HubCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * 处理玩家从子服被踢出的事件（KickedFromServerEvent 是 AwaitingEvent，Velocity 会等事件处理完再执行结果）。
 *
 * 两条分支：
 * 1. 被踢的服务器在 kick-blacklist 里 → 先显示 title，再 setResult(DisconnectPlayer) 踢出代理
 *    （断开界面上显示的是子服原样给出的踢出原因，不会被插件覆盖）
 * 2. 普通子服被踢 → 自动 setResult(RedirectPlayer) 到一个在线且人数最少的大厅
 *
 * 与旧版 PlayerServerDisconnectEvent 不同：KickedFromServerEvent 在踢出发生前触发，
 * 可以直接 setResult 控制行为（Redirect / Disconnect / Notify），无需 scheduler 延迟。
 */
public class KickHandler {

    private final VelocityEssentials plugin;

    /**
     * 等待画面用的虚拟服务器：指向 RFC 5737 的 TEST-NET-1（192.0.2.0/24），
     * 永远连不通。把玩家重定向到这里，客户端会一直停在"正在加入世界"的地狱门加载画面，
     * 连接超时后再由本类重新判断大厅是否恢复 —— 相当于一个不用额外开服的"等待室"。
     */
    private static final com.velocitypowered.api.proxy.server.ServerInfo WAITING_SERVER =
            new com.velocitypowered.api.proxy.server.ServerInfo(
                    "ve-wait", new java.net.InetSocketAddress("192.0.2.1", 25565));
    private static final String WAITING_TITLE = "§c啊哦，服务器好像崩溃了喵~";
    private static final String WAITING_SUBTITLE = "§7正在等待服务器恢复，这不是你的原因，抱歉！";

    private volatile RegisteredServer waitingServer;
    /** 每位玩家的重试窗口（起点毫秒 / 次数）：防止目标地址立即拒绝时空转 */
    private final java.util.Map<UUID, long[]> retryWindow = new java.util.concurrent.ConcurrentHashMap<>();
    /** 每位玩家上一次输出等待日志的时间，避免刷屏 */
    private final java.util.Map<UUID, Long> lastWaitLog = new java.util.concurrent.ConcurrentHashMap<>();

    public KickHandler(VelocityEssentials plugin) {
        this.plugin = plugin;
        plugin.getServer().getEventManager().register(plugin,
                com.velocitypowered.api.event.connection.DisconnectEvent.class,
                event -> {
                    UUID uuid = event.getPlayer().getUniqueId();
                    retryWindow.remove(uuid);
                    lastWaitLog.remove(uuid);
                });
    }

    @Subscribe
    public void onKicked(KickedFromServerEvent event) {
        Player player = event.getPlayer();
        String fromServer = event.getServer().getServerInfo().getName();
        Optional<Component> reason = event.getServerKickReason();
        String reasonPlain = reason
                .map(r -> PlainTextComponentSerializer.plainText().serialize(r))
                .orElse("");

        // 0. 玩家就在小黑屋里被踢（超时、重启、控制台踢人）：
        //    不拦截、不覆盖提示 —— 交给 Velocity 默认处理（断开并原样显示子服给的原因）。
        //    他重进时如果小黑屋仍不可用，InitialBanRedirect 会跳过重定向，
        //    由 LiteBans 自己拒绝并显示封禁屏幕。
        if (plugin.getConfig().isBanRedirectEnabled()
                && fromServer.equalsIgnoreCase(plugin.getConfig().getBanRedirectServer())) {
            plugin.getLogger().info("玩家 {} 从小黑屋 {} 被踢出（原因: {}）→ 交给默认处理，不回大厅",
                    player.getUsername(), fromServer, reasonPlain.isBlank() ? "无" : reasonPlain);
            return;
        }

        // 1. 封禁玩家（LiteBans 在子服把人踢出）：
        //    游戏内被踢 → 不拦截，原样显示封禁屏幕；
        //    重进时登录阶段被拒 → 拦截，送进小黑屋（ban-redirect）
        if (plugin.getConfig().isBanRedirectEnabled()
                && plugin.getConfig().isBanKickReason(reasonPlain)
                && handleBanKick(player, event, fromServer, reason)) {
            return;
        }

        // 1. 黑名单服务器 → 踢代理 + title
        if (plugin.getConfig().isInKickBlacklist(fromServer)) {
            handleKickProxy(player, fromServer, reasonPlain);

            // 断开界面上要显示的内容 = 子服原样给出的踢出原因。
            // （原先这里传的是 Component.text(" ")，等于把插件写的真实原因覆盖成空白，
            //   玩家断开后只看到一片空白，看不到"你已被封禁 / 不在白名单 / 服务器内部错误"等说明。
            //   只有子服压根没给原因时才退回配置的 kick-message.title。）
            Component disconnectReason = reason
                    .filter(r -> !PlainTextComponentSerializer.plainText().serialize(r).isBlank())
                    .orElseGet(() -> deserialize(plugin.getConfig().getKickTitle()));
            event.setResult(KickedFromServerEvent.DisconnectPlayer.create(disconnectReason));
            return;
        }

        // 2. 普通子服 → 自动回 hub
        handleAutoHub(player, event, fromServer, reasonPlain);
    }

    /**
     * 处理"被 LiteBans 踢出"的玩家。
     *
     * <p>两种时机要区别对待（{@link KickedFromServerEvent#kickedDuringServerConnect()}）：
     * <ul>
     *   <li>{@code false} —— 玩家已经在服务器里玩着被封禁：<b>不拦截</b>，
     *       用子服原样给出的原因踢出代理，玩家看到的就是 LiteBans 的封禁屏幕；</li>
     *   <li>{@code true} —— 玩家重进时子服在登录阶段就拒绝了：<b>拦截</b>，
     *       把他重定向到配置的小黑屋服务器，而不是再次断开。</li>
     * </ul>
     *
     * @return true 表示本方法已经接管了这个事件，调用方不要再走原有逻辑
     */
    private boolean handleBanKick(Player player, KickedFromServerEvent event,
                                  String fromServer, Optional<Component> reason) {
        String banServer = plugin.getConfig().getBanRedirectServer();

        // ① 游戏内被踢：不拦截，原样展示封禁屏幕
        if (!event.kickedDuringServerConnect()) {
            Component screen = reason
                    .filter(r -> !PlainTextComponentSerializer.plainText().serialize(r).isBlank())
                    .orElseGet(() -> deserialize("§c你已被封禁"));
            event.setResult(KickedFromServerEvent.DisconnectPlayer.create(screen));
            plugin.getLogger().info("玩家 {} 在 {} 内被封禁踢出 → 不拦截，显示封禁屏幕（原因: {}）",
                    player.getUsername(), fromServer, plain(reason));
            return true;
        }

        // ② 重进时登录阶段被拒 → 送进小黑屋
        Optional<RegisteredServer> target = plugin.getServer().getServer(banServer);
        if (target.isEmpty() || !plugin.isBanServerAvailable()) {
            // 小黑屋没注册/离线：直接断开，界面内容就是 LiteBans 给的封禁原因。
            // 不能交给后面的普通踢出逻辑（否则会被送回大厅，再被大厅的 LiteBans 拒绝，
            // 在大厅之间来回弹几次才停）。
            Component screen = reason
                    .filter(r -> !PlainTextComponentSerializer.plainText().serialize(r).isBlank())
                    .orElseGet(() -> deserialize("§c你已被封禁"));
            event.setResult(KickedFromServerEvent.DisconnectPlayer.create(screen));
            plugin.getLogger().warn("被封禁玩家 {} 需要送往小黑屋，但服务器 {} 不可用"
                    + "（未注册或已离线）→ 直接断开并显示 LiteBans 的封禁屏幕",
                    player.getUsername(), banServer);
            return true;
        }

        String notice = plugin.getConfig().getBanRedirectMessage();
        if (notice != null && !notice.isBlank() && plugin.markBanNotice(player.getUniqueId())) {
            // 配置里写的是 & 颜色代码，统一转成 § 再解析
            player.sendMessage(deserialize(notice.replace('&', '§')));
        }

        // 加白名单，让 ServerGuardListener 放行这次重定向
        plugin.getMatchManager().markAllowTransfer(player.getUniqueId());
        event.setResult(KickedFromServerEvent.RedirectPlayer.create(target.get()));

        plugin.getServer().getScheduler()
                .buildTask(plugin, () ->
                        plugin.getMatchManager().unmarkAllowTransfer(player.getUniqueId()))
                .delay(3, java.util.concurrent.TimeUnit.SECONDS)
                .schedule();

        plugin.getLogger().info("玩家 {} 重进时被封禁拒绝（{}）→ 送往小黑屋 {}",
                player.getUsername(), fromServer, banServer);
        return true;
    }

    private String plain(Optional<Component> reason) {
        return reason.map(r -> PlainTextComponentSerializer.plainText().serialize(r)).orElse("");
    }

    private void handleKickProxy(Player player, String fromServer, String reasonPlain) {
        Component title = deserialize(plugin.getConfig().getKickTitle());
        String sub = plugin.getConfig().getKickSubtitle()
                .replace("%reason%", reasonPlain.isBlank() ? "无" : reasonPlain);
        Component subtitle = deserialize(sub);

        player.showTitle(net.kyori.adventure.title.Title.title(
                title,
                subtitle,
                net.kyori.adventure.title.Title.Times.times(
                        Duration.ofMillis(0),
                        Duration.ofMillis(1800),
                        Duration.ofMillis(400)
                )
        ));

        plugin.getLogger().info("玩家 {} 从黑名单服务器 {} 被踢出 → 踢代理（原因: {}）",
                player.getUsername(), fromServer, reasonPlain);
    }

    private void handleAutoHub(Player player, KickedFromServerEvent event,
                               String fromServer, String reasonPlain) {
        HubCommand hub = plugin.getHubCommand();
        // 永远排除"刚把玩家踢出来的那个服务器"：
        //   kickedDuringServerConnect() == true  → 玩家还在原来的服上，getServer() 是这次连不进去的目标服；
        //   kickedDuringServerConnect() == false → 玩家就是从 getServer() 上被踢下来的。
        // 无论哪种情况，把他再送回同一台服都会变成
        // "被踢 → 返回大厅 → 又是这台 → 再被踢" 的死循环。
        // （原先在 == true 时传 null，等于允许挑中同一台，这正是玩家一直往 lobby2 送的成因。）
        String targetName = hub.pickBestHub(fromServer);
        if (targetName == null) {
            handleNoHub(player, event, fromServer, reasonPlain);
            return;
        }

        Optional<RegisteredServer> target = plugin.getServer().getServer(targetName);
        if (target.isEmpty()) {
            handleNoHub(player, event, fromServer, reasonPlain);
            return;
        }

        // 挑到了可用大厅：清掉等待统计
        retryWindow.remove(player.getUniqueId());
        lastWaitLog.remove(player.getUniqueId());

        // 控制台输出完整信息：原始原因、翻译结果、是否属于"连接阶段被拒"
        String friendly = translateKickReason(reasonPlain);
        plugin.getLogger().info("玩家 {} 从 {} 被踢回大厅 {}｜原因: {}｜归类: {}｜连接阶段踢出: {}",
                player.getUsername(), fromServer, targetName,
                reasonPlain.isBlank() ? "（子服未提供）" : reasonPlain,
                friendly, event.kickedDuringServerConnect());

        // 加白名单，让 ServerGuardListener 放行
        plugin.getMatchManager().markAllowTransfer(player.getUniqueId());

        // 连接阶段被拒 = /pp 匹配 / /go 跨服没连进去，玩家本来就在大厅：
        // 只安静地送回大厅，不展示踢出原因（那不是"被踢"，是他自己发起的跨服失败了）。
        // 只有玩家已经在子服里玩着被踢下来（kickedDuringServerConnect == false）才提示原因。
        boolean joinFailed = event.kickedDuringServerConnect();
        event.setResult(KickedFromServerEvent.RedirectPlayer.create(
                target.get(),
                deserialize(joinFailed
                        ? "§c正在返回大厅 §e" + targetName
                        : "§c你被踢出了 §e" + fromServer + "§c，正在返回大厅 §e" + targetName)
        ));

        // 3 秒后清理本次重定向的跨服白名单（连接阶段失败也要清理，不能因为提前 return 漏掉）
        plugin.getServer().getScheduler()
                .buildTask(plugin, () ->
                        plugin.getMatchManager().unmarkAllowTransfer(player.getUniqueId()))
                .delay(3, java.util.concurrent.TimeUnit.SECONDS)
                .schedule();

        if (joinFailed) {
            return;
        }

        // 到大厅后再发聊天栏提示（切服过程中的消息会被客户端丢掉，所以延迟并确认已到位）
        String notice = "§c你被踢出了 §e" + fromServer + "§c：§f" + friendly;
        plugin.getServer().getScheduler()
                .buildTask(plugin, () -> {
                    if (!player.isActive()) {
                        return;
                    }
                    boolean arrived = player.getCurrentServer()
                            .map(conn -> conn.getServerInfo().getName().equalsIgnoreCase(targetName))
                            .orElse(false);
                    if (arrived) {
                        player.sendMessage(deserialize(notice));
                    }
                })
                .delay(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
                .schedule();
    }

    /**
     * 没有可用大厅：把玩家重定向到"等待画面"（一个永远连不通的虚拟地址）。
     *
     * <p>客户端会停留在"正在加入世界"的地狱门加载画面；连接超时后又会回到这里，
     * 每次都会重新检查大厅是否恢复，直到成功送回大厅为止。
     * 若目标地址被立即拒绝导致重试过于频繁，则断开兜底，避免死循环空转。
     */
    private void handleNoHub(Player player, KickedFromServerEvent event,
                             String fromServer, String reasonPlain) {
        UUID uuid = player.getUniqueId();
        long now = System.currentTimeMillis();
        long[] window = retryWindow.computeIfAbsent(uuid, key -> new long[]{now, 0});
        synchronized (window) {
            if (now - window[0] > 10_000L) {
                window[0] = now;
                window[1] = 0;
            }
            window[1]++;
            if (window[1] > 20) {
                retryWindow.remove(uuid);
                plugin.getLogger().warn("玩家 {} 等待大厅重试过于频繁（10 秒内 {} 次）→ 断开（原因: {}）",
                        player.getUsername(), window[1],
                        reasonPlain.isBlank() ? "无" : reasonPlain);
                event.setResult(KickedFromServerEvent.DisconnectPlayer.create(
                        deserialize(WAITING_TITLE + "\n" + WAITING_SUBTITLE)));
                return;
            }
        }

        long last = lastWaitLog.getOrDefault(uuid, 0L);
        if (now - last > 10_000L) {
            lastWaitLog.put(uuid, now);
            plugin.getLogger().warn("玩家 {} 从 {} 被踢出，但当前没有可用大厅 → 显示等待画面并持续重试（原因: {}）",
                    player.getUsername(), fromServer, reasonPlain.isBlank() ? "无" : reasonPlain);
        }

        // 尽力显示标题（加载画面期间可能看不到，但连接失败回到代理的瞬间会短暂出现）
        player.showTitle(net.kyori.adventure.title.Title.title(
                deserialize(WAITING_TITLE),
                deserialize(WAITING_SUBTITLE),
                net.kyori.adventure.title.Title.Times.times(
                        Duration.ZERO, Duration.ofMillis(3000), Duration.ofMillis(500))));
        player.sendMessage(deserialize(WAITING_TITLE));
        player.sendMessage(deserialize(WAITING_SUBTITLE));

        plugin.getMatchManager().markAllowTransfer(uuid);
        RegisteredServer wait = waitingServer();
        if (wait == null) {
            // 当前代理不支持虚拟服务器：退化为断开，至少把两行说明显示在断线界面
            plugin.getLogger().warn("玩家 {} 无法建立等待画面（createRawRegisteredServer 不可用）→ 断开",
                    player.getUsername());
            event.setResult(KickedFromServerEvent.DisconnectPlayer.create(
                    deserialize(WAITING_TITLE + "\n" + WAITING_SUBTITLE)));
            return;
        }
        event.setResult(KickedFromServerEvent.RedirectPlayer.create(
                wait,
                deserialize(WAITING_TITLE + "\n" + WAITING_SUBTITLE)));
        plugin.getServer().getScheduler()
                .buildTask(plugin, () -> plugin.getMatchManager().unmarkAllowTransfer(uuid))
                .delay(6, java.util.concurrent.TimeUnit.SECONDS)
                .schedule();
    }

    /** 懒加载"等待画面"虚拟服务器（不注册到代理，避免被人数统计 ping） */
    private RegisteredServer waitingServer() {
        RegisteredServer server = waitingServer;
        if (server == null) {
            try {
                server = plugin.getServer().createRawRegisteredServer(WAITING_SERVER);
                waitingServer = server;
            } catch (RuntimeException e) {
                plugin.getLogger().warn("创建等待画面虚拟服务器失败：{}", e.getMessage());
                return null;
            }
        }
        return server;
    }

    /**
     * 把子服给出的踢出原因归类成玩家能看懂的短句。
     * 只认得常见的几类，其余（包括空原因、子服自定义文案）统一显示"网络异常"。
     */
    private static String translateKickReason(String raw) {
        if (raw == null || raw.isBlank()) {
            return "网络异常";
        }
        String lower = raw.toLowerCase(java.util.Locale.ROOT);
        if (containsAny(lower, "server closed", "server is closed", "服务器已关闭", "服务器关闭")) {
            return "服务器已关闭";
        }
        if (containsAny(lower, "timed out", "timeout", "超时")) {
            return "连接超时";
        }
        if (containsAny(lower, "server is full", "server full", "满员", "已满")) {
            return "服务器已满";
        }
        if (containsAny(lower, "restart", "shutting down", "shutdown", "重启", "关服")) {
            return "服务器正在重启";
        }
        if (containsAny(lower, "whitelist", "not allowed", "白名单")) {
            return "不在服务器白名单中";
        }
        if (containsAny(lower, "internal server error", "internal error", "内部错误")) {
            return "服务器内部错误";
        }
        if (containsAny(lower, "connection reset", "reset by peer", "连接被重置", "连接重置")) {
            return "连接被重置";
        }
        if (containsAny(lower, "flying", "flight", "飞行")) {
            return "飞行检测";
        }
        if (containsAny(lower, "spam", "刷屏")) {
            return "发送消息过快";
        }
        if (containsAny(lower, "afk", "idle", "挂机", "未操作")) {
            return "长时间未操作";
        }
        return "网络异常";
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private Component deserialize(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
