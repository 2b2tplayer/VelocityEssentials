package com.bladehonor.ve.ban;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import org.slf4j.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * LiteBans 封禁记录的只读查询（代理侧统一查库）。
 *
 * <p>数据源是 LiteBans 自己的表（默认前缀 {@code litebans_}，主表 {@code litebans_bans}）：
 * <ul>
 *   <li>{@code time} / {@code until} 是<b>毫秒</b>时间戳，{@code until <= 0} 表示永久；</li>
 *   <li>{@code active} 是 {@code bit(1)}，1 表示仍然生效；</li>
 *   <li>{@code uuid} 是 36 字符带横杠的字符串，IP 封禁时该列可能为 NULL；</li>
 *   <li>{@code banned_by_name} 是操作人显示名（控制台为 "Console"）。</li>
 * </ul>
 *
 * <p><b>为什么放在代理：</b>这样只需要在代理配一次数据库，子服既不用各配一份连接信息，
 * 也不用把 MySQL 驱动打进 PPBridge。查询结果通过 {@code ve:ban} 通道推送给子服，
 * 子服只在本地缓存里读，PlaceholderAPI 变量永远不会碰到 IO。
 *
 * <p>查询是异步的（{@link CompletableFuture}），绝不阻塞代理事件线程。
 */
public class BanStore {

    /** 一条封禁记录（时间单位：毫秒 epoch） */
    public record BanInfo(long id, String uuid, String reason, String operatorName, String operatorUuid,
                          long time, long until, boolean ipban, String scope) {

        public boolean permanent() {
            return until <= 0;
        }

        public boolean active(long now) {
            return permanent() || until > now;
        }
    }

    /** 一条新封禁：封禁 id + 封禁发生时的 IP */
    public record BanEvent(long id, String ip) {
    }

    private record Cached(BanInfo info, long expiresAt) {
    }

    private final Logger logger;
    private final boolean enabled;
    private final String url;
    private final String user;
    private final String password;
    private final String banTable;
    private final String muteTable;
    private final long cacheMillis;
    /** 统计"今日封禁"用的时区（与数据库连接时区一致） */
    private final String timezone;

    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();
    /** 连接失败只告警一次，避免连不上库时把日志刷满 */
    private final java.util.concurrent.atomic.AtomicBoolean failureLogged = new java.util.concurrent.atomic.AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PPBanStore");
        t.setDaemon(true);
        return t;
    });

    public BanStore(VelocityEssentials plugin) {
        this.logger = plugin.getLogger();
        VEConfig cfg = plugin.getConfig();
        this.enabled = cfg.isLitebansMysqlEnabled();
        this.user = cfg.getLitebansMysqlUser();
        this.password = cfg.getLitebansMysqlPassword();
        this.banTable = cfg.getLitebansMysqlTablePrefix() + "bans";
        this.muteTable = cfg.getLitebansMysqlTablePrefix() + "mutes";
        this.cacheMillis = Math.max(0L, cfg.getLitebansMysqlCacheSeconds() * 1000L);
        this.timezone = cfg.getLitebansMysqlTimezone();
        this.url = "jdbc:mysql://" + cfg.getLitebansMysqlHost() + ":" + cfg.getLitebansMysqlPort()
                + "/" + cfg.getLitebansMysqlDatabase()
                + "?useSSL=false&allowPublicKeyRetrieval=true"
                + "&serverTimezone=" + urlEncode(cfg.getLitebansMysqlTimezone())
                + "&characterEncoding=utf8&useUnicode=true";

        if (enabled) {
            logger.info("封禁信息查询已启用：{}/{}（结果推送给子服的 %ban_xxx% 变量）",
                    cfg.getLitebansMysqlDatabase(), banTable);
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 查询某个玩家的生效封禁（异步）。
     *
     * <p>{@code null} 表示没有封禁。缓存有效期内的重复请求直接复用结果，
     * 避免大量变量解析把数据库打满。
     *
     * @param ip 玩家 IP，用于匹配 IP 封禁（{@code litebans_bans.uuid} 可能为 NULL）；可为 null
     */
    public CompletableFuture<BanInfo> lookup(UUID uuid, String ip) {
        if (!enabled || uuid == null) {
            return CompletableFuture.completedFuture(null);
        }
        Cached cached = cache.get(uuid);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expiresAt() > now) {
            return CompletableFuture.completedFuture(cached.info());
        }
        return CompletableFuture.supplyAsync(() -> {
            BanInfo info = query(uuid, ip);
            cache.put(uuid, new Cached(info, System.currentTimeMillis() + cacheMillis));
            return info;
        }, worker);
    }

    /** 玩家解封/被封后主动失效，让下一次查询立刻反映最新状态 */
    public void invalidate(UUID uuid) {
        if (uuid != null) {
            cache.remove(uuid);
        }
    }

    /**
     * 当前最大封禁 id（启动时建立基线，历史封禁不计入）。
     * 查询失败或未启用时返回 {@code -1}，调用方据此跳过本轮。
     */
    public CompletableFuture<Long> latestBanId() {
        if (!enabled) {
            return CompletableFuture.completedFuture(-1L);
        }
        return CompletableFuture.supplyAsync(this::queryLatestBanId, worker);
    }

    /**
     * 拉取 id 大于 {@code afterId} 的新封禁（按 id 升序，最多 {@code limit} 条）。
     * 查询失败返回 {@code null}，调用方不要推进基线。
     */
    public CompletableFuture<List<BanEvent>> bansAfter(long afterId, int limit) {
        if (!enabled) {
            return CompletableFuture.completedFuture(List.of());
        }
        return CompletableFuture.supplyAsync(() -> queryBansAfter(afterId, limit), worker);
    }

    /**
     * 今日封禁人数：统计 {@code time} 落在配置时区"今天 0 点之后"的封禁记录条数。
     * 查询失败返回 {@code -1}（调用方保留上一次的值，不把 0 推到变量/公告里）。
     */
    public CompletableFuture<Integer> todayBans() {
        if (!enabled) {
            return CompletableFuture.completedFuture(-1);
        }
        return CompletableFuture.supplyAsync(this::queryTodayBans, worker);
    }

    /**
     * 查询玩家当前是否被 LiteBans 禁言（{@code litebans_mutes}）。
     *
     * <p>同步查询，供命令执行前的拦截使用；失败时按"未禁言"放行，避免数据库抖动误伤玩家。
     */
    public boolean isMuted(UUID uuid) {
        if (!enabled || uuid == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        String sql = "SELECT 1 FROM " + muteTable
                + " WHERE active = 1 AND uuid = ? AND (until <= 0 OR until > ?)"
                + " ORDER BY id DESC LIMIT 1";
        try (Connection conn = com.bladehonor.ve.util.MySql.open(url, user, password);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setLong(2, now);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            if (failureLogged.compareAndSet(false, true)) {
                logger.warn("查询 LiteBans 禁言失败（后续不再重复告警）：{}", e.getMessage());
            }
            return false;
        }
    }

    public void close() {
        worker.shutdown();
        try {
            worker.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // -------------------------------------------------------------- 内部

    /**
     * 查询该玩家当前生效的封禁：优先按 UUID，其次只对<b>真正的 IP 封禁</b>
     * （{@code ipban = 1}，uuid 可能为 NULL）才按 IP 匹配。
     *
     * <p>不能对所有封禁记录都比 IP：LiteBans 的每条封禁都会带 ip 字段，
     * 同一台机器上的另一个账号（如 2b2t_player 与 2b2t_players）会被误判成
     * "自己被封了"，从而把人家的封禁理由推到这个账号上。
     *
     * <p>多条命中时取最新的一条（id 最大）。
     */
    private BanInfo query(UUID uuid, String ip) {
        String sql = "SELECT id, uuid, reason, banned_by_name, banned_by_uuid, time, until, ipban, server_scope"
                + " FROM " + banTable
                + " WHERE active = 1 AND (uuid = ? OR (ipban = 1 AND ip IS NOT NULL AND ip = ?))"
                + " ORDER BY id DESC LIMIT 1";
        try (Connection conn = com.bladehonor.ve.util.MySql.open(url, user, password);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, ip == null ? "" : ip);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new BanInfo(
                        rs.getLong("id"),
                        rs.getString("uuid"),
                        rs.getString("reason"),
                        rs.getString("banned_by_name"),
                        rs.getString("banned_by_uuid"),
                        rs.getLong("time"),
                        rs.getLong("until"),
                        rs.getBoolean("ipban"),
                        rs.getString("server_scope"));
            }
        } catch (SQLException e) {
            if (failureLogged.compareAndSet(false, true)) {
                logger.warn("查询 LiteBans 封禁记录失败，%ban_xxx% 变量将为空（后续同类错误不再提示）：{}",
                        e.getMessage());
            } else {
                logger.debug("查询 LiteBans 封禁记录失败：{}", e.getMessage());
            }
            return null;
        }
    }

    private int queryTodayBans() {
        long start = java.time.LocalDate.now(java.time.ZoneId.of(timezone))
                .atStartOfDay(java.time.ZoneId.of(timezone))
                .toInstant()
                .toEpochMilli();
        String sql = "SELECT COUNT(*) FROM " + banTable + " WHERE time >= ?";
        try (Connection conn = com.bladehonor.ve.util.MySql.open(url, user, password);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, start);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            logger.debug("查询今日封禁人数失败：{}", e.getMessage());
            return -1;
        }
    }

    private long queryLatestBanId() {
        try (Connection conn = com.bladehonor.ve.util.MySql.open(url, user, password);
             PreparedStatement ps = conn.prepareStatement("SELECT COALESCE(MAX(id), 0) FROM " + banTable);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (SQLException e) {
            logger.debug("查询 LiteBans 最大封禁 id 失败：{}", e.getMessage());
            return -1L;
        }
    }

    private List<BanEvent> queryBansAfter(long afterId, int limit) {
        String sql = "SELECT id, ip FROM " + banTable + " WHERE id > ? ORDER BY id ASC LIMIT ?";
        List<BanEvent> events = new ArrayList<>();
        try (Connection conn = com.bladehonor.ve.util.MySql.open(url, user, password);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, afterId);
            ps.setInt(2, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    events.add(new BanEvent(rs.getLong("id"), rs.getString("ip")));
                }
            }
            return events;
        } catch (SQLException e) {
            logger.debug("轮询 LiteBans 新封禁失败：{}", e.getMessage());
            return null;
        }
    }

    private static String urlEncode(String value) {
        return java.net.URLEncoder.encode(value == null ? "Asia/Shanghai" : value,
                java.nio.charset.StandardCharsets.UTF_8);
    }
}
