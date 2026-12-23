package com.bladehonor.ve.report;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.velocitypowered.api.proxy.Player;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 举报的持久化存储（MySQL）。
 *
 * <p>插件自带一套「举报记录」的存储与生命周期管理：
 * <ul>
 *   <li><b>写入</b>：每条举报落一行（谁举报了谁、类别、原因、发生所在的子服、时间）；</li>
 *   <li><b>限额</b>：一个举报人同时最多保留 {@code max-active-per-reporter} 个<b>不同</b>被举报人
 *       （已处理或过期的会自动腾出名额）；</li>
 *   <li><b>清理</b>：被举报人 {@code target-expire-seconds} 秒内没收到新举报 → 清除其记录；
 *       举报人离线满 {@code reporter-offline-expire-seconds} 秒 → 删除其记录。</li>
 * </ul>
 *
 * <p><b>没有配置数据库时整套功能自动关闭</b>（举报照常广播给管理员，只是 {@code /gm1} 列表与
 * 超时清理不可用）：数据库连不上绝不能让举报这条链路断掉，所以任何 SQL 异常都只记日志，
 * 写入失败时按"允许举报"处理。
 *
 * <p>所有 JDBC 调用都跑在自己的单线程守护线程上（{@link #runAsync}），
 * 避免慢查询把代理的事件线程卡住。
 */
public class ReportStore {

    /** 一条聚合后的有效举报（一个被举报人一条，count = 收到的举报条数） */
    public record Entry(String targetName, String targetUuid, int count,
                        String categoryCode, String detail, String serverName, long lastAt) {
    }

    /** 单次列表查询最多取多少行原始记录（聚合后按被举报人去重） */
    private static final int RAW_LIMIT = 300;

    private final VelocityEssentials plugin;
    private final String url;
    private final String user;
    private final String password;
    private final String table;
    private final long targetExpireSeconds;
    private final long reporterOfflineExpireSeconds;
    private final int maxActivePerReporter;

    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "PPReportStore");
        t.setDaemon(true);
        return t;
    });

    /** 是否已成功连上数据库并建好表；false 时所有功能降级为"不拦截、不列表" */
    private volatile boolean available;

    public ReportStore(VelocityEssentials plugin) {
        this.plugin = plugin;
        VEConfig cfg = plugin.getConfig();
        this.user = cfg.getReportMysqlUser();
        this.password = cfg.getReportMysqlPassword();
        this.table = cfg.getReportMysqlTablePrefix() + "reports";
        this.targetExpireSeconds = cfg.getReportTargetExpireSeconds();
        this.reporterOfflineExpireSeconds = cfg.getReportReporterOfflineExpireSeconds();
        this.maxActivePerReporter = cfg.getReportMaxActivePerReporter();
        this.url = "jdbc:mysql://" + cfg.getReportMysqlHost() + ":" + cfg.getReportMysqlPort()
                + "/" + cfg.getReportMysqlDatabase()
                + "?useSSL=" + cfg.isReportMysqlUseSsl()
                + "&allowPublicKeyRetrieval=true"
                + "&serverTimezone=Asia/Shanghai"
                + "&characterEncoding=utf8"
                + "&useUnicode=true";
    }

    /** 建立连接、建表并启动清理任务；未配置数据库或连接失败时自动降级（不影响举报广播） */
    public void start() {
        if (plugin.getConfig().getReportMysqlHost().isEmpty()) {
            plugin.getLogger().info("未配置 report.mysql.host，举报持久化存储与 /gm1 已禁用"
                    + "（举报仍会广播给在线管理员）");
            return;
        }
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + table + " ("
                    + "id BIGINT NOT NULL AUTO_INCREMENT,"
                    + "reporter_uuid VARCHAR(36) NOT NULL,"
                    + "reporter_name VARCHAR(32) NOT NULL,"
                    + "target_name VARCHAR(32) NOT NULL,"
                    + "target_uuid VARCHAR(36) NOT NULL DEFAULT '',"
                    + "category VARCHAR(24) NOT NULL DEFAULT '',"
                    + "detail VARCHAR(190) NOT NULL DEFAULT '',"
                    + "server_name VARCHAR(64) NOT NULL DEFAULT '',"
                    + "created_at BIGINT NOT NULL,"
                    + "reporter_seen_at BIGINT NOT NULL DEFAULT 0,"
                    + "handled TINYINT NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY (id),"
                    + "KEY idx_target (target_name),"
                    + "KEY idx_reporter (reporter_uuid),"
                    + "KEY idx_handled (handled)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            available = true;
        } catch (SQLException e) {
            plugin.getLogger().error("连接 MySQL 失败，举报持久化与 /gm1 已禁用：{}", e.getMessage());
            return;
        }

        long interval = plugin.getConfig().getReportCleanupIntervalSeconds();
        worker.scheduleWithFixedDelay(this::cleanupQuietly, interval, interval, TimeUnit.SECONDS);
        plugin.getLogger().info("举报存储已就绪：表 {}，每 {} 秒清理一次"
                        + "（被举报人 {}s 无新举报清除，举报人离线 {}s 清除，单人上限 {} 人）",
                table, interval, targetExpireSeconds, reporterOfflineExpireSeconds, maxActivePerReporter);
    }

    /** 存储是否可用（未配置数据库 / 连不上时为 false） */
    public boolean isAvailable() {
        return available;
    }

    /** 把一段数据库操作丢到后台线程执行（代理事件线程不做阻塞 IO） */
    public void runAsync(Runnable task) {
        worker.execute(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                plugin.getLogger().warn("举报存储后台任务出错：{}", t.toString());
            }
        });
    }

    public void close() {
        worker.shutdownNow();
    }

    /**
     * 写入一条举报，并检查举报限额。
     *
     * @return true = 已记录（或存储不可用时的降级放行）；false = 该举报人已达上限，应拒绝这条举报
     */
    public boolean record(UUID reporterId, String reporterName, String targetName, String targetUuid,
                          String category, String detail, String serverName) {
        if (!available) {
            return true;
        }
        String reporter = reporterId.toString();
        try (Connection conn = open()) {
            boolean alreadyReported = hasActiveTarget(conn, reporter, targetName);
            if (!alreadyReported && countActiveTargets(conn, reporter) >= maxActivePerReporter) {
                return false;
            }
            long now = System.currentTimeMillis();
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + table
                    + " (reporter_uuid, reporter_name, target_name, target_uuid, category, detail,"
                    + " server_name, created_at, reporter_seen_at, handled)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,0)")) {
                ps.setString(1, reporter);
                ps.setString(2, cut(reporterName, 32));
                ps.setString(3, cut(targetName, 32));
                ps.setString(4, cut(targetUuid == null ? "" : targetUuid, 36));
                ps.setString(5, cut(category, 24));
                ps.setString(6, cut(detail == null ? "" : detail, 190));
                ps.setString(7, cut(serverName == null ? "" : serverName, 64));
                ps.setLong(8, now);
                ps.setLong(9, now);
                ps.executeUpdate();
            }
            return true;
        } catch (SQLException e) {
            plugin.getLogger().warn("写入举报记录失败（本次举报仍会广播）：{}", e.getMessage());
            return true;
        }
    }

    /**
     * 全部有效举报（已按被举报人聚合：一个被举报人一条，附带收到次数与最近一次的信息）。
     * 按最近一次举报时间倒序。存储不可用时返回空列表。
     */
    public List<Entry> listActive() {
        if (!available) {
            return List.of();
        }
        // 原始记录按时间倒序取一批，然后在内存里聚合：同一个被举报人只保留"最近的那条"
        Map<String, Entry> byTarget = new LinkedHashMap<>();
        try (Connection conn = open();
             PreparedStatement ps = conn.prepareStatement("SELECT target_name, target_uuid,"
                     + " category, detail, server_name, created_at FROM " + table
                     + " WHERE handled = 0 ORDER BY created_at DESC LIMIT " + RAW_LIMIT);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String target = rs.getString(1);
                Entry old = byTarget.get(target);
                if (old == null) {
                    byTarget.put(target, new Entry(target, rs.getString(2), 1, rs.getString(3),
                            rs.getString(4), rs.getString(5), rs.getLong(6)));
                } else {
                    byTarget.put(target, new Entry(old.targetName(), old.targetUuid(),
                            old.count() + 1, old.categoryCode(), old.detail(), old.serverName(),
                            old.lastAt()));
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().warn("查询举报列表失败：{}", e.getMessage());
            return List.of();
        }
        return new ArrayList<>(byTarget.values());
    }

    /** 把某个被举报人的全部有效举报标记为已处理（处罚后 / 管理员手动处理） */
    public void markHandled(String targetName) {
        if (!available || targetName == null || targetName.isEmpty()) {
            return;
        }
        try (Connection conn = open();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE " + table + " SET handled = 1 WHERE handled = 0 AND target_name = ?")) {
            ps.setString(1, targetName);
            ps.executeUpdate();
        } catch (SQLException e) {
            plugin.getLogger().warn("标记举报已处理失败：{}", e.getMessage());
        }
    }

    /**
     * 该被举报人当前所有未处理举报的举报人 UUID（去重）。
     *
     * <p>用于处罚后给举报人发"处理结果反馈"。必须在 {@link #markHandled(String)} <b>之前</b>调用，
     * 否则记录已被置为已处理，查不到人。
     */
    public List<UUID> reportersOf(String targetName) {
        if (!available || targetName == null || targetName.isEmpty()) {
            return List.of();
        }
        List<UUID> result = new ArrayList<>();
        try (Connection conn = open();
             PreparedStatement ps = conn.prepareStatement("SELECT DISTINCT reporter_uuid FROM " + table
                     + " WHERE handled = 0 AND target_name = ?")) {
            ps.setString(1, targetName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        result.add(UUID.fromString(rs.getString(1)));
                    } catch (IllegalArgumentException ignored) {
                        // 脏数据跳过
                    }
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().warn("查询举报人失败：{}", e.getMessage());
        }
        return result;
    }

    // -------------------------------------------------------------- 清理

    private void cleanupQuietly() {
        try {
            cleanup();
        } catch (SQLException e) {
            plugin.getLogger().warn("举报清理任务出错：{}", e.getMessage());
        } catch (Throwable t) {
            plugin.getLogger().warn("举报清理任务异常：{}", t.toString());
        }
    }

    /**
     * 一次清理：
     * <ol>
     *   <li>在线举报人的记录 → 刷新"最后在线时间"（举报人只要还在线，记录就不会因离线超时被删）；</li>
     *   <li>被举报人超时无新举报 → 删除其全部未处理记录；</li>
     *   <li>举报人离线超时 → 删除其全部未处理记录。</li>
     * </ol>
     */
    private void cleanup() throws SQLException {
        if (!available) {
            return;
        }
        long now = System.currentTimeMillis();
        List<String> online = new ArrayList<>();
        for (Player player : plugin.getServer().getAllPlayers()) {
            online.add(player.getUniqueId().toString());
        }
        try (Connection conn = open()) {
            if (!online.isEmpty()) {
                StringBuilder in = new StringBuilder();
                for (int i = 0; i < online.size(); i++) {
                    in.append(i == 0 ? "?" : ",?");
                }
                try (PreparedStatement ps = conn.prepareStatement("UPDATE " + table
                        + " SET reporter_seen_at = ? WHERE handled = 0 AND reporter_uuid IN (" + in + ")")) {
                    ps.setLong(1, now);
                    for (int i = 0; i < online.size(); i++) {
                        ps.setString(i + 2, online.get(i));
                    }
                    ps.executeUpdate();
                }
            }
            // 被举报人超时：用派生表包一层，绕开"不能在子查询里引用同一张表"的限制
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + table
                    + " WHERE handled = 0 AND target_name IN (SELECT target_name FROM (SELECT target_name"
                    + " FROM " + table + " WHERE handled = 0 GROUP BY target_name HAVING MAX(created_at) < ?)"
                    + " AS t)")) {
                ps.setLong(1, now - targetExpireSeconds * 1000L);
                int removed = ps.executeUpdate();
                if (removed > 0) {
                    plugin.getLogger().info("举报清理：{} 条记录因被举报人 {} 分钟内无新举报被清除",
                            removed, targetExpireSeconds / 60);
                }
            }
            // 举报人离线超时
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + table
                    + " WHERE handled = 0 AND reporter_seen_at < ? AND reporter_seen_at > 0")) {
                ps.setLong(1, now - reporterOfflineExpireSeconds * 1000L);
                int removed = ps.executeUpdate();
                if (removed > 0) {
                    plugin.getLogger().info("举报清理：{} 条记录因举报人离线满 {} 分钟被删除",
                            removed, reporterOfflineExpireSeconds / 60);
                }
            }
        }
    }

    // -------------------------------------------------------------- 限额查询

    /** 该举报人当前有举报记录的不同被举报人数量 */
    private int countActiveTargets(Connection conn, String reporter) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(DISTINCT target_name) FROM "
                + table + " WHERE handled = 0 AND reporter_uuid = ?")) {
            ps.setString(1, reporter);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** 该举报人对这个被举报人是否已经有进行中的举报（同一个被举报人重复举报不算新增名额） */
    private boolean hasActiveTarget(Connection conn, String reporter, String targetName) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM " + table
                + " WHERE handled = 0 AND reporter_uuid = ? AND target_name = ? LIMIT 1")) {
            ps.setString(1, reporter);
            ps.setString(2, targetName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private Connection open() throws SQLException {
        return com.bladehonor.ve.util.MySql.open(url, user, password);
    }

    private static String cut(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
