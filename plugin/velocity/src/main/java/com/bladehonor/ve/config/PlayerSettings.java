package com.bladehonor.ve.config;

import com.bladehonor.ve.VelocityEssentials;
import org.slf4j.Logger;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 玩家个人设置存储（MySQL，复用 {@code report.mysql} 的库与表前缀）。
 *
 * <ul>
 *   <li>{@code k} = 该玩家是否与其它平台（基岩版 / Java）共用匹配池</li>
 *   <li>{@code blackroom} = 该玩家是否只进黑屋匹配池（已认证玩家也去黑屋）</li>
 *   <li>全服邀请屏蔽（接收者 + 邀请者 + 到期时间）</li>
 * </ul>
 *
 * <p>读写都走内存缓存：事件线程只碰 Map，落库在单线程守护队列里异步执行。
 * 未配置数据库时自动降级为纯内存（重启后丢失），与 HWID / 举报等存储的降级方式一致。
 *
 * <p>旧版 {@code player-settings.properties} 会在首次启动时自动导入数据库，
 * 导入成功后删除该文件。
 */
public class PlayerSettings {

    private final Logger logger;
    private final String url;
    private final String user;
    private final String password;
    private final String table;
    private final String muteTable;
    /** 迁移标记表（记录一次性数据修正是否已执行） */
    private final String metaTable;
    /** 旧版属性文件；导入成功后删除 */
    private final Path legacyFile;

    /** 数据库是否可用；不可用时全部退化为内存 */
    private volatile boolean available;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ve-player-settings");
        t.setDaemon(true);
        return t;
    });

    /** UUID -> 是否与其它平台共用匹配池（不存在 = 未设置） */
    private final Map<UUID, Boolean> poolShare = new ConcurrentHashMap<>();
    /** UUID -> 是否只进黑屋匹配池（不存在 = 未设置） */
    private final Map<UUID, Boolean> blackroom = new ConcurrentHashMap<>();
    /** 接收者 -> (邀请者 -> 屏蔽到期毫秒) */
    private final Map<UUID, Map<UUID, Long>> inviteMutes = new ConcurrentHashMap<>();

    public PlayerSettings(VelocityEssentials plugin) {
        this.logger = plugin.getLogger();
        this.legacyFile = plugin.getDataDirectory().resolve("player-settings.properties");

        VEConfig cfg = plugin.getConfig();
        String host = cfg.getReportMysqlHost();
        String prefix = cfg.getReportMysqlTablePrefix().isEmpty()
                ? "ve_" : cfg.getReportMysqlTablePrefix().toLowerCase(Locale.ROOT);
        this.table = prefix + "player_settings";
        this.muteTable = prefix + "invite_mute";
        this.metaTable = prefix + "meta";

        if (host == null || host.isEmpty()) {
            this.url = null;
            this.user = null;
            this.password = null;
            logger.warn("玩家设置存储：未配置 report.mysql.host，改为内存存储（重启后丢失）");
        } else {
            this.url = "jdbc:mysql://" + host + ":" + cfg.getReportMysqlPort()
                    + "/" + cfg.getReportMysqlDatabase()
                    + "?useSSL=" + cfg.isReportMysqlUseSsl()
                    + "&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                    + "&allowPublicKeyRetrieval=true&connectTimeout=5000";
            this.user = cfg.getReportMysqlUser();
            this.password = cfg.getReportMysqlPassword();
        }
    }

    /** 建表、载入缓存，并把旧版 player-settings.properties 导入数据库 */
    public void load() {
        if (url == null) {
            return;
        }
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + table + " ("
                    + "uuid VARCHAR(36) NOT NULL,"
                    + "pool_share TINYINT NULL,"
                    + "blackroom TINYINT NULL,"
                    + "updated_at BIGINT NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY (uuid)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + muteTable + " ("
                    + "receiver_uuid VARCHAR(36) NOT NULL,"
                    + "sender_uuid VARCHAR(36) NOT NULL,"
                    + "until_ms BIGINT NOT NULL,"
                    + "PRIMARY KEY (receiver_uuid, sender_uuid),"
                    + "KEY idx_until (until_ms)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            resetLegacyBlackroom(conn);
            loadRows(conn);
            importLegacy(conn);
            available = true;
            logger.info("玩家设置存储已就绪：表 {} / {}（{} 条设置，{} 条邀请屏蔽）",
                    table, muteTable, poolShare.size() + blackroom.size(), countMutes());
        } catch (Exception e) {
            logger.error("玩家设置存储初始化失败，改为内存存储：{}", e.getMessage());
        }
    }

    /**
     * 一次性数据修正：旧版本把「系统强制黑屋」也写进了 blackroom 列，
     * 导致玩家即使环境恢复正常，重进后仍一直匹配进黑屋池。
     *
     * <p>现在系统强制状态只存内存（退出即清），本列只保留玩家自己
     * {@code /pp settings blackroom on} 的偏好。这个迁移在首次启动新版时清空该列一次，
     * 用 {@code <前缀>meta} 表打标记，之后不再执行。
     */
    private void resetLegacyBlackroom(Connection conn) throws SQLException {
        final String key = "migrate_blackroom_mem_only";
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + metaTable + " ("
                    + "k VARCHAR(64) NOT NULL,"
                    + "v VARCHAR(255) NOT NULL,"
                    + "PRIMARY KEY (k)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT v FROM " + metaTable + " WHERE k = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return;
                }
            }
        }
        int cleared;
        try (Statement st = conn.createStatement()) {
            cleared = st.executeUpdate(
                    "UPDATE " + table + " SET blackroom = NULL WHERE blackroom IS NOT NULL");
            st.executeUpdate("INSERT INTO " + metaTable + " (k, v) VALUES ('" + key + "', '1')"
                    + " ON DUPLICATE KEY UPDATE v = '1'");
        }
        logger.info("玩家设置存储：已清空历史遗留的系统黑屋标记（{} 条），"
                + "黑屋现在只由玩家自己开关，系统强制仅在本会话内生效", cleared);
    }

    private void loadRows(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT uuid, pool_share, blackroom FROM " + table);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                UUID id = parseUuid(rs.getString(1));
                if (id == null) {
                    continue;
                }
                int share = rs.getInt(2);
                if (!rs.wasNull()) {
                    poolShare.put(id, share != 0);
                }
                int black = rs.getInt(3);
                if (!rs.wasNull()) {
                    blackroom.put(id, black != 0);
                }
            }
        }
        // 顺带清掉已到期的邀请屏蔽，避免表无限增长
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM " + muteTable + " WHERE until_ms <= ?")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT receiver_uuid, sender_uuid, until_ms FROM " + muteTable);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                UUID receiver = parseUuid(rs.getString(1));
                UUID sender = parseUuid(rs.getString(2));
                if (receiver == null || sender == null) {
                    continue;
                }
                inviteMutes.computeIfAbsent(receiver, k -> new ConcurrentHashMap<>())
                        .put(sender, rs.getLong(3));
            }
        }
    }

    /**
     * 把旧版 properties 导入数据库。
     *
     * <p>键格式：{@code <UUID>} = 匹配池开关，{@code <UUID>.blackroom} = 黑屋开关，
     * {@code <接收者>.invitemute.<邀请者>} = 屏蔽到期毫秒。
     */
    private void importLegacy(Connection conn) {
        if (!Files.exists(legacyFile)) {
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(legacyFile)) {
            props.load(in);
        } catch (Exception e) {
            logger.warn("读取旧版 player-settings.properties 失败，已跳过迁移：{}", e.getMessage());
            return;
        }
        int imported = 0;
        for (String key : props.stringPropertyNames()) {
            String value = props.getProperty(key, "").trim();
            try {
                int muteIndex = key.indexOf(".invitemute.");
                if (muteIndex > 0) {
                    UUID receiver = parseUuid(key.substring(0, muteIndex));
                    UUID sender = parseUuid(key.substring(muteIndex + ".invitemute.".length()));
                    if (receiver == null || sender == null) {
                        continue;
                    }
                    long until = Long.parseLong(value);
                    inviteMutes.computeIfAbsent(receiver, k -> new ConcurrentHashMap<>()).put(sender, until);
                    saveMute(conn, receiver, sender, until);
                    imported++;
                    continue;
                }
                UUID id;
                boolean black;
                if (key.endsWith(".blackroom")) {
                    id = parseUuid(key.substring(0, key.length() - ".blackroom".length()));
                    black = true;
                } else {
                    id = parseUuid(key);
                    black = false;
                }
                if (id == null) {
                    continue;
                }
                boolean enabled = Boolean.parseBoolean(value);
                if (black) {
                    blackroom.put(id, enabled);
                    saveBlackroom(conn, id, enabled);
                } else {
                    poolShare.put(id, enabled);
                    savePoolShare(conn, id, enabled);
                }
                imported++;
            } catch (Exception ignored) {
                // 单条脏数据不影响其它记录
            }
        }
        try {
            Files.delete(legacyFile);
            logger.info("已把旧版 player-settings.properties 导入数据库并删除（{} 项）", imported);
        } catch (Exception e) {
            logger.warn("旧版 player-settings.properties 导入完成（{} 项），但文件删除失败：{}",
                    imported, e.getMessage());
        }
    }

    // ---------------------------------------------------------------- 读写

    /** 跨服匹配池设置；从未设置过时返回 null（此时使用 config.yml 的默认值） */
    public Boolean get(UUID uuid) {
        return poolShare.get(uuid);
    }

    public void set(UUID uuid, boolean value) {
        poolShare.put(uuid, value);
        if (available) {
            runAsync(() -> {
                try (Connection conn = open()) {
                    savePoolShare(conn, uuid, value);
                } catch (SQLException e) {
                    logger.warn("保存玩家匹配池设置失败（{}）：{}", uuid, e.getMessage());
                }
            });
        }
    }

    /** 黑屋匹配设置；从未设置过时返回 null（视为关闭 = 正常匹配） */
    public Boolean getBlackroom(UUID uuid) {
        return blackroom.get(uuid);
    }

    public void setBlackroom(UUID uuid, boolean value) {
        blackroom.put(uuid, value);
        if (available) {
            runAsync(() -> {
                try (Connection conn = open()) {
                    saveBlackroom(conn, uuid, value);
                } catch (SQLException e) {
                    logger.warn("保存玩家黑屋设置失败（{}）：{}", uuid, e.getMessage());
                }
            });
        }
    }

    /** 全服邀请屏蔽是否仍在有效期内；过期会自动清除（内存 + 数据库） */
    public boolean isInviteMuted(UUID receiver, UUID sender) {
        Map<UUID, Long> mutes = inviteMutes.get(receiver);
        if (mutes == null) {
            return false;
        }
        Long until = mutes.get(sender);
        if (until == null) {
            return false;
        }
        if (until > System.currentTimeMillis()) {
            return true;
        }
        mutes.remove(sender);
        if (mutes.isEmpty()) {
            inviteMutes.remove(receiver, mutes);
        }
        if (available) {
            runAsync(() -> {
                try (Connection conn = open();
                     PreparedStatement ps = conn.prepareStatement(
                             "DELETE FROM " + muteTable
                                     + " WHERE receiver_uuid = ? AND sender_uuid = ?")) {
                    ps.setString(1, receiver.toString());
                    ps.setString(2, sender.toString());
                    ps.executeUpdate();
                } catch (SQLException e) {
                    logger.warn("清理过期邀请屏蔽失败：{}", e.getMessage());
                }
            });
        }
        return false;
    }

    /** 屏蔽某个玩家发来的全服邀请，直到 {@code untilEpochMs} */
    public void muteInvite(UUID receiver, UUID sender, long untilEpochMs) {
        inviteMutes.computeIfAbsent(receiver, k -> new ConcurrentHashMap<>()).put(sender, untilEpochMs);
        if (available) {
            runAsync(() -> {
                try (Connection conn = open()) {
                    saveMute(conn, receiver, sender, untilEpochMs);
                } catch (SQLException e) {
                    logger.warn("保存邀请屏蔽失败：{}", e.getMessage());
                }
            });
        }
    }

    /** 关服：等写入队列跑完 */
    public void close() {
        worker.shutdown();
        try {
            if (!worker.awaitTermination(3, TimeUnit.SECONDS)) {
                worker.shutdownNow();
            }
        } catch (InterruptedException e) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- SQL

    private void savePoolShare(Connection conn, UUID uuid, boolean value) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + table
                + " (uuid, pool_share, updated_at) VALUES (?,?,?)"
                + " ON DUPLICATE KEY UPDATE pool_share = VALUES(pool_share), updated_at = VALUES(updated_at)")) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, value ? 1 : 0);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    private void saveBlackroom(Connection conn, UUID uuid, boolean value) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + table
                + " (uuid, blackroom, updated_at) VALUES (?,?,?)"
                + " ON DUPLICATE KEY UPDATE blackroom = VALUES(blackroom), updated_at = VALUES(updated_at)")) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, value ? 1 : 0);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    private void saveMute(Connection conn, UUID receiver, UUID sender, long until) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + muteTable
                + " (receiver_uuid, sender_uuid, until_ms) VALUES (?,?,?)"
                + " ON DUPLICATE KEY UPDATE until_ms = VALUES(until_ms)")) {
            ps.setString(1, receiver.toString());
            ps.setString(2, sender.toString());
            ps.setLong(3, until);
            ps.executeUpdate();
        }
    }

    private Connection open() throws SQLException {
        return com.bladehonor.ve.util.MySql.open(url, user, password);
    }

    private void runAsync(Runnable task) {
        if (worker.isShutdown()) {
            return;
        }
        worker.execute(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                logger.warn("玩家设置后台任务出错：{}", t.toString());
            }
        });
    }

    private int countMutes() {
        int total = 0;
        for (Map<UUID, Long> mutes : inviteMutes.values()) {
            total += mutes.size();
        }
        return total;
    }

    private static UUID parseUuid(String text) {
        if (text == null) {
            return null;
        }
        try {
            return UUID.fromString(text.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
