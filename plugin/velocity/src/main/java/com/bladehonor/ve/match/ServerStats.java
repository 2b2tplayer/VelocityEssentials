package com.bladehonor.ve.match;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.velocitypowered.api.proxy.server.PingOptions;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 子服在线人数采集：异步 ping 全部子服并缓存，并把结果推送给大厅。
 *
 * <p>匹配选服与大厅的 PlaceholderAPI 变量都读这份缓存。
 *
 * <p><b>两种数据源（config.yml 的 {@code stats.online-source}）</b>：
 * <ul>
 *   <li>{@code ping}（默认）—— 在线人数取子服 ping 上报值，每 refresh-seconds 秒采样一次；
 *       ping 失败时回退代理内存计数。</li>
 *   <li>{@code proxy}（实验性）—— 在线人数取代理内存实时计数（事件级精确、无采样延迟、
 *       冷启动不为空），并在玩家跨服时立即广播。多代理架构下只统计本代理的玩家，读数会偏低。</li>
 * </ul>
 * 无论哪种模式，<b>在线/离线状态</b>始终由 ping 结果决定（代理内存无法判断服务端是否存活），
 * <b>人数上限</b>始终为 config 配置值优先、其次 ping 上报值。
 *
 * <p>调试：/ve debug 列出所有子服的缓存快照 + ping 状态；/ve debug refresh 手动触发一次。
 */
public class ServerStats {

    /** 单个子服的快照；max=-1 表示上限未知。 pingSuccess = 上次 refresh 是真正 ping 通了 */
    public record Snapshot(int online, int max, boolean pingSuccess) {
    }

    /**
     * 单个玩法的聚合统计：跨 Java 正常池 / 基岩版池 / Java 黑屋池 / 基岩版黑屋池。
     *
     * @param availableServers 当前<b>在线且未满</b>的服务器数量（ping 不通、或在线人数已达上限的不计入）
     * @param totalOnline      该玩法配置的全部服务器的在线人数总和（不去掉离线/满员服）
     */
    public record ModeAgg(int availableServers, int totalOnline) {
    }

    private final VelocityEssentials plugin;
    private final Map<String, Snapshot> cache = new ConcurrentHashMap<>();

    /** 定时刷新任务句柄，供配置重载时按新间隔重建 */
    private ScheduledTask refreshTask;
    /** 当前任务实际使用的刷新间隔（秒），用于判断重载后是否需要重建 */
    private long appliedRefreshSeconds = -1;

    /** 上次响应「即时同步」请求的时间（毫秒），用于节流，避免玩家批量进服时反复 ping */
    private final AtomicLong lastSyncMillis = new AtomicLong(0L);
    /** 两次即时同步之间的最小间隔（毫秒） */
    private static final long SYNC_MIN_INTERVAL_MS = 500L;

    /** 上次「跨服即时广播」的时间（毫秒），用于节流 */
    private final AtomicLong lastMovedBroadcastMillis = new AtomicLong(0L);
    /** 是否使用【实验性】代理内存数据源，由 config.yml 的 stats.online-source 决定 */
    private volatile boolean proxyOnlineSource = false;

    public ServerStats(VelocityEssentials plugin) {
        this.plugin = plugin;
        applyOnlineSource();
    }

    /** 启动定时刷新任务 */
    public void start() {
        rebuildTask();
    }

    /**
     * 配置重载后调用：同步 stats.online-source。
     *
     * @return true 表示数据源有变化
     */
    public boolean applyOnlineSource() {
        boolean target = plugin.getConfig().isStatsProxyOnlineSource();
        boolean changed = target != proxyOnlineSource;
        proxyOnlineSource = target;
        return changed;
    }

    /** 当前是否使用【实验性】代理内存数据源 */
    public boolean isProxyOnlineSource() {
        return proxyOnlineSource;
    }

    /** （重新）按 config.yml 的刷新间隔构建定时任务；旧任务会被取消 */
    private void rebuildTask() {
        if (refreshTask != null) {
            refreshTask.cancel();
            refreshTask = null;
        }
        long seconds = plugin.getConfig().getStatsRefreshSeconds();
        refreshTask = plugin.getServer().getScheduler()
                .buildTask(plugin, this::refresh)
                .delay(1, TimeUnit.SECONDS)
                .repeat(seconds, TimeUnit.SECONDS)
                .schedule();
        appliedRefreshSeconds = seconds;
    }

    /**
     * 配置重载后调用：把定时任务的间隔同步成 config.yml 里的最新值。
     *
     * @return true 表示间隔有变化，任务已重建；false 表示间隔没变，无需重建
     */
    public boolean applyRefreshInterval() {
        if (plugin.getConfig().getStatsRefreshSeconds() == appliedRefreshSeconds) {
            return false;
        }
        rebuildTask();
        return true;
    }

    /** 刷新全部子服，全部 ping 完成后把结果推送给各子服 */
    public void refresh() {
        PingOptions options = PingOptions.builder()
                .timeout(plugin.getConfig().getStatsPingTimeoutMs(), TimeUnit.MILLISECONDS)
                .build();

        List<CompletableFuture<?>> futures = new ArrayList<>();
        for (RegisteredServer server : plugin.getServer().getAllServers()) {
            futures.add(pingOne(server, options));
        }
        if (futures.isEmpty()) {
            return;
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .whenComplete((ignored, error) -> plugin.getServer().getScheduler()
                        .buildTask(plugin, this::broadcast)
                        .schedule());
    }

    /** 调试用：手动触发一次完整的 ping → 刷新 → 推送。立即返回，异步执行。 */
    public void debugRefresh() {
        refresh();
    }

    /**
     * 响应大厅的「即时同步」请求（玩家进服时触发），让该玩家不用等下一个刷新周期。
     * <ul>
     *   <li>缓存为空（代理刚启动、首次 ping 还没跑完）→ <b>立即补一次完整 ping</b>，ping 完自动推送</li>
     *   <li>缓存已有数据 → 直接把当前快照推送给所有子服（不重新 ping，毫秒级）</li>
     * </ul>
     * 带节流，玩家批量进服时最多每 {@link #SYNC_MIN_INTERVAL_MS} 毫秒响应一次。
     */
    public void syncNow() {
        long now = System.currentTimeMillis();
        long last = lastSyncMillis.get();
        if (now - last < SYNC_MIN_INTERVAL_MS) {
            return;   // 刚刚同步过，跳过
        }
        if (!lastSyncMillis.compareAndSet(last, now)) {
            return;   // 并发请求，让先到的那个处理
        }
        if (cache.isEmpty()) {
            refresh();      // 冷启动：先 ping 一轮，完成后自动推送
        } else {
            broadcast();    // 已有缓存：直接推送
        }
    }

    /**
     * 玩家跨服 / 离开代理时调用（事件驱动）。
     *
     * <p>仅在【实验性】的 proxy 数据源下生效：人数以代理内存为准，因此玩家一切换服务器，
     * 数字就已经变了，此时立即广播让大厅的记分板跟着实时跳动，而不是等下一个 refresh-seconds 周期。
     * 带节流（{@code stats.proxy-broadcast-throttle-ms}），防止高峰切服时刷屏。
     */
    public void onPlayerMoved() {
        if (!proxyOnlineSource) {
            return;
        }
        long throttle = plugin.getConfig().getStatsProxyBroadcastThrottleMs();
        long now = System.currentTimeMillis();
        long last = lastMovedBroadcastMillis.get();
        if (now - last < throttle) {
            return;   // 刚广播过，跳过
        }
        if (!lastMovedBroadcastMillis.compareAndSet(last, now)) {
            return;   // 并发事件，让先到的那个处理
        }
        broadcast();
    }

    private CompletableFuture<?> pingOne(RegisteredServer server, PingOptions options) {
        String name = server.getServerInfo().getName();
        return server.ping(options).handle((ping, error) -> {
            ServerPing.Players players = error == null && ping != null
                    ? ping.getPlayers().orElse(null)
                    : null;
            if (players == null) {
                // ping 不到：回退到代理内存计数，上限未知
                cache.put(name, new Snapshot(server.getPlayersConnected().size(), -1, false));
            } else {
                cache.put(name, new Snapshot(players.getOnline(), players.getMax(), true));
            }
            return null;
        });
    }

    /** 把缓存推送给所有子服（大厅收到后供 %subserver_online:&lt;服务器名&gt;% 使用） */
    private void broadcast() {
        byte[] payload = encode();
        if (payload == null) {
            return;
        }
        for (RegisteredServer server : plugin.getServer().getAllServers()) {
            try {
                server.sendPluginMessage(VelocityEssentials.STATS_CHANNEL, payload);
            } catch (Exception ignored) {
                // 该子服暂时没有在线玩家时无法投递，忽略即可
            }
        }
    }

    private byte[] encode() {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            // 以 Velocity 已注册的服务器列表为准（而非缓存），这样冷启动时也能把
            // 全部服务器带上（人数按数据源取值、状态按 ping 结果）。
            Collection<RegisteredServer> servers = plugin.getServer().getAllServers();
            Map<String, Integer> configuredMax = configuredMaxMap();
            out.writeInt(servers.size());
            for (RegisteredServer registered : servers) {
                String name = registered.getServerInfo().getName();
                Snapshot snapshot = cache.get(name);
                out.writeUTF(name);
                out.writeInt(getOnline(name));
                // 上限与选服口径一致：config.yml 配置值优先，其次子服 ping 上报值
                out.writeInt(resolveMax(configuredMax.get(name), snapshot == null ? -1 : snapshot.max()));
                // 1 = 真正 ping 通（服务器在线）；0 = 离线 / 网络不通 / 尚未采集
                out.writeInt(snapshot != null && snapshot.pingSuccess() ? 1 : 0);
            }
            // 玩法聚合段：附加在子服列表之后。旧版大厅端不读这段，多出来的字节会被忽略。
            Map<String, ModeAgg> aggregates = buildModeAggregates();
            out.writeInt(aggregates.size());
            for (Map.Entry<String, ModeAgg> entry : aggregates.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeInt(entry.getValue().availableServers());
                out.writeInt(entry.getValue().totalOnline());
            }
            // 补全数据段：/go 别名列表，供大厅 Paper 端做 Tab 补全。
            // 玩法名复用上面的聚合段（其 key 就是全部玩法名），这里只需补别名。
            // 同样挂在末尾，旧版大厅端会直接忽略。
            Map<String, String> goAliases = plugin.getConfig().getGoServers();
            out.writeInt(goAliases.size());
            for (String alias : goAliases.keySet()) {
                out.writeUTF(alias);
            }
            // 别名 → Velocity 注册名：供 %subserver_online:<别名>% / %subserver_status:<别名>%
            // 等变量按 /go 别名查询。旧版大厅端读完别名列表就停止，会忽略这段。
            out.writeInt(goAliases.size());
            for (Map.Entry<String, String> entry : goAliases.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeUTF(entry.getValue());
            }
            // 玩法 → 服务器列表：供状态变量判断"全部离线 / 有满员 / 拥挤"。
            Map<String, List<String>> modeServers = buildModeServerLists();
            out.writeInt(modeServers.size());
            for (Map.Entry<String, List<String>> entry : modeServers.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeInt(entry.getValue().size());
                for (String server : entry.getValue()) {
                    out.writeUTF(server);
                }
            }
            // 拥挤阈值（百分比）：由代理统一配置，子服只负责显示。
            out.writeInt(plugin.getConfig().getStatsCrowdedPercent());
            // 整个代理在线人数：直接取 Velocity 的玩家计数（多代理时只含本代理）。
            out.writeInt(plugin.getServer().getPlayerCount());
            // 匹配池人数：黑屋池 = 个人设置开启黑屋、或被系统强制黑屋的在线玩家；
            // 正常池 = 其余在线玩家。两段追加在末尾，旧版大厅端会直接忽略。
            int blackroom = 0;
            int poolTotal = 0;
            for (com.velocitypowered.api.proxy.Player online : plugin.getServer().getAllPlayers()) {
                poolTotal++;
                UUID id = online.getUniqueId();
                if (Boolean.TRUE.equals(plugin.getPlayerSettings().getBlackroom(id))
                        || plugin.getHwidManager().isBlackroomForced(id)) {
                    blackroom++;
                }
            }
            out.writeInt(blackroom);
            out.writeInt(poolTotal - blackroom);
            // 每个玩法的黑屋池服务器列表：供 %subserver_blackroomstate:<玩法>% 单独计算黑屋池状态。
            // 旧版大厅端读完上面两段就停止，会忽略这段。
            Map<String, List<String>> blackServers = buildBlackServerLists();
            out.writeInt(blackServers.size());
            for (Map.Entry<String, List<String>> entry : blackServers.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeInt(entry.getValue().size());
                for (String server : entry.getValue()) {
                    out.writeUTF(server);
                }
            }
            out.flush();
            return buffer.toByteArray();
        } catch (IOException e) {
            plugin.getLogger().warn("打包在线人数数据失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 按玩法聚合：把每个玩法四个服务器池（Java 正常 / 基岩正常 / Java 黑屋 / 基岩黑屋）
     * 里的服务器名去重后：
     * <ul>
     *   <li>累加全部服务器的在线人数 → totalOnline</li>
     *   <li>统计<b>在线且未满</b>的服务器数量 → availableServers
     *       （在线 = 上次 ping 成功；未满 = online &lt; max）</li>
     * </ul>
     * 上限取值：config.yml 里配置了数字则<b>覆盖</b>；未配置（列表写法）则用子服 ping 上报的上限；
     * 两者都没有时视为不限人数。与 {@link MatchManager} 的选服口径一致。
     */
    private Map<String, ModeAgg> buildModeAggregates() {
        VEConfig config = plugin.getConfig();
        Map<String, ModeAgg> result = new LinkedHashMap<>();
        for (String modeName : config.getModeNames()) {
            VEConfig.Mode mode = config.getMode(modeName);
            if (mode == null) {
                continue;
            }
            // 服务器名 -> config 里配置的人数上限（null = 未配置）；同一台服出现在多个池时取先出现的
            Map<String, Integer> namesToMax = new LinkedHashMap<>();
            collect(mode.getJavaServers(), namesToMax);
            collect(mode.getBedrockServers(), namesToMax);
            collect(mode.getJavaBlackServers(), namesToMax);
            collect(mode.getBedrockBlackServers(), namesToMax);

            int totalOnline = 0;
            int availableServers = 0;
            for (Map.Entry<String, Integer> entry : namesToMax.entrySet()) {
                String name = entry.getKey();
                int online = getOnline(name);
                totalOnline += online;

                Snapshot snapshot = cache.get(name);
                if (snapshot == null || !snapshot.pingSuccess()) {
                    continue;   // 服务器不在线 → 不计入可用数
                }
                int max = resolveMax(entry.getValue(), snapshot.max());
                if (online < max) {
                    availableServers++;
                }
            }
            result.put(modeName, new ModeAgg(availableServers, totalOnline));
        }
        return result;
    }

    /**
     * 每个玩法包含哪些服务器（四个池去重，保持配置顺序）。
     * <p>只用于状态变量的分布统计，不参与选服。
     */
    private Map<String, List<String>> buildModeServerLists() {
        VEConfig config = plugin.getConfig();
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (String modeName : config.getModeNames()) {
            VEConfig.Mode mode = config.getMode(modeName);
            if (mode == null) {
                continue;
            }
            Map<String, Integer> namesToMax = new LinkedHashMap<>();
            collect(mode.getJavaServers(), namesToMax);
            collect(mode.getBedrockServers(), namesToMax);
            collect(mode.getJavaBlackServers(), namesToMax);
            collect(mode.getBedrockBlackServers(), namesToMax);
            result.put(modeName, new ArrayList<>(namesToMax.keySet()));
        }
        return result;
    }

    /**
     * 每个玩法的黑屋池服务器（Java 黑屋服 + 基岩版黑屋服，去重后保持配置顺序）。
     * <p>只用于 {@code %subserver_blackroomstate:<玩法>%}，不参与匹配选服。
     */
    private Map<String, List<String>> buildBlackServerLists() {
        VEConfig config = plugin.getConfig();
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (String modeName : config.getModeNames()) {
            VEConfig.Mode mode = config.getMode(modeName);
            if (mode == null) {
                continue;
            }
            Map<String, Integer> namesToMax = new LinkedHashMap<>();
            collect(mode.getJavaBlackServers(), namesToMax);
            collect(mode.getBedrockBlackServers(), namesToMax);
            result.put(modeName, new ArrayList<>(namesToMax.keySet()));
        }
        return result;
    }

    /**
     * 服务器 -> 玩法里配置的人数上限（同一台服出现在多个玩法/池时，取第一个非空值）。
     * <p>用于把"配置覆盖值"一并推送给大厅，让状态变量与匹配选服的上限口径一致。
     */
    private Map<String, Integer> configuredMaxMap() {
        VEConfig config = plugin.getConfig();
        Map<String, Integer> result = new HashMap<>();
        for (String modeName : config.getModeNames()) {
            VEConfig.Mode mode = config.getMode(modeName);
            if (mode == null) {
                continue;
            }
            putConfiguredMax(mode.getJavaServers(), result);
            putConfiguredMax(mode.getBedrockServers(), result);
            putConfiguredMax(mode.getJavaBlackServers(), result);
            putConfiguredMax(mode.getBedrockBlackServers(), result);
        }
        return result;
    }

    private void putConfiguredMax(Map<String, Integer> pool, Map<String, Integer> target) {
        for (Map.Entry<String, Integer> entry : pool.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            target.putIfAbsent(entry.getKey(), entry.getValue());
        }
    }

    /**
     * 解析人数上限：config.yml 配置值优先（可覆盖子服上报值），未配置则用子服上报值，
     * 都拿不到时返回 {@link Integer#MAX_VALUE}（视为不限人数，不会误判为满员）。
     *
     * @param configured config.yml 里配置的上限，null 表示未配置
     * @param pingMax    子服 ping 上报的上限，-1 表示未知
     */
    public static int resolveMax(Integer configured, int pingMax) {
        if (configured != null && configured > 0) {
            return configured;
        }
        return pingMax > 0 ? pingMax : Integer.MAX_VALUE;
    }

    /** 把池里的 服务器名 -> 上限 合并进 target（只做去重，已存在的键不覆盖） */
    private void collect(Map<String, Integer> pool, Map<String, Integer> target) {
        for (Map.Entry<String, Integer> entry : pool.entrySet()) {
            if (!target.containsKey(entry.getKey())) {
                target.put(entry.getKey(), entry.getValue());
            }
        }
    }

    /**
     * 该子服的在线人数。
     * <p>
     * 取值随 {@code stats.online-source} 变化：
     * <ul>
     *   <li>{@code ping}（默认）—— 缓存里 ping 上报的人数；缓存缺失时回退代理内存计数</li>
     *   <li>{@code proxy}（实验性）—— 直接取 {@link RegisteredServer#getPlayersConnected()} 的实时计数</li>
     * </ul>
     * <b>本方法永不返回 -1</b>：这样 MatchManager / HubCommand 不会因为缓存冷启动阶段
     * 拿到负数而误判"最空服务器"。该服务器在 Velocity 里完全没注册时返回 0。
     */
    public int getOnline(String server) {
        if (proxyOnlineSource) {
            return proxyCount(server);
        }
        Snapshot snapshot = cache.get(server);
        if (snapshot != null) {
            return snapshot.online();
        }
        // 缓存缺失 → 回退代理内存计数
        return proxyCount(server);
    }

    /** 代理内存里的实时在线人数（Velocity 自己维护，事件级精确） */
    private int proxyCount(String server) {
        return plugin.getServer().getServer(server)
                .map(rs -> rs.getPlayersConnected().size())
                .orElse(0);
    }

    /**
     * 该子服的人数上限；未知（缓存里没这个服务器，或 ping 失败且上限未知）时返回 -1。
     * 调用方应该判断 {@code < 0} 后用 config.yml 里配置的 max 或安全默认值兜底。
     */
    public int getMax(String server) {
        Snapshot snapshot = cache.get(server);
        return snapshot == null ? -1 : snapshot.max();
    }

    /** 该子服上次是否 ping 成功（false 表示回退到了代理内存计数）；缓存里没有时返回 false */
    public boolean isPingSuccess(String server) {
        Snapshot snapshot = cache.get(server);
        return snapshot != null && snapshot.pingSuccess();
    }

    /**
     * 该子服是否<b>已知离线</b>：缓存里已有快照，且上次 ping 没通。
     *
     * <p>与 {@link #isPingSuccess(String)} 的区别：缓存还没建立（代理刚启动、首次 ping 尚未跑完）时
     * 返回 false，表示「还不知道」而不是「离线」。选服逻辑据此把「确定没开」的服务器排除掉，
     * 同时在冷启动阶段保持宽松、不至于把全部服务器都排除。
     *
     * <p>典型场景：velocity.toml 里注册了 lobby2 但没启动它 —— 它的人数永远是 0，
     * 会被"挑人数最少"的逻辑误判成最空的大厅，导致玩家被送过去。
     */
    public boolean isKnownOffline(String server) {
        Snapshot snapshot = cache.get(server);
        return snapshot != null && !snapshot.pingSuccess();
    }

    /** 调试用：返回当前全部子服的缓存快照（只读） */
    public Map<String, Snapshot> debugCache() {
        return Map.copyOf(cache);
    }
}
