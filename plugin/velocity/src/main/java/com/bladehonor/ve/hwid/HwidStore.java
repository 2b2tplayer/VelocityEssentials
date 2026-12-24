package com.bladehonor.ve.hwid;

import com.bladehonor.ve.VelocityEssentials;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * HWID 落库（MySQL）。
 *
 * <p>直接复用举报 / 队伍持久化用的同一个库（{@code report.mysql}）与同一个表前缀，
 * 只是额外建两张表：
 * <ul>
 *   <li>{@code <prefix>hwid}：玩家 UUID ↔ HWID 的对应关系；</li>
 *   <li>{@code <prefix>hwid_ban}：HWID 黑名单，有记录即为封禁中。</li>
 * </ul>
 *
 * <p>没有配置数据库时（{@code report.mysql.host} 为空）
 * 自动退化为内存存储，代理重启后数据丢失，但功能照常可用。
 */
public class HwidStore {

    /** 一条 UUID → HWID 的绑定记录 */
    public record Link(String uuid, String name, String hwid) {
    }

    /**
     * 一条客户端环境快照（模组上报）。
     *
     * <p>各列表字段都是逗号分隔的原始数据，不做判定；
     * 黑名单匹配在 {@code ScanConfig} 里做，方便运营随时改规则。
     */
    public record Scan(String name, String hwid, String mods, String dlls, String processes,
                       String agents, String flags, long recordedAt) {
    }

    private final VelocityEssentials plugin;
    private final ExecutorService worker;
    private final boolean available;
    private final String url;
    private final String username;
    private final String password;
    private final String linkTable;
    private final String banTable;
    private final String consentTable;
    private final String scanTable;
    /** 自动记录的环境异常命中（追加写入，供事后追溯） */
    private final String hitTable;

    /** 内存兜底：数据库不可用时的存储 */
    private final Map<String, Link> memoryLinks = new HashMap<>();
    private final Set<String> memoryBans = new HashSet<>();
    private final Set<String> memoryConsents = new HashSet<>();
    private final Map<String, Scan> memoryScans = new HashMap<>();
    /** 旧表在线升级失败时按 VARCHAR(255) 截断，避免持续报 Data too long */
    private volatile int flagsColumnLimit = 16384;

    public HwidStore(VelocityEssentials plugin) {
        this.plugin = plugin;
        this.worker = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "pp-hwid");
            thread.setDaemon(true);
            return thread;
        });

        var cfg = plugin.getConfig();
        // 复用举报 / 队伍的持久化库，只新增两张表，不再单独配数据库
        String host = cfg.getReportMysqlHost();
        int port = cfg.getReportMysqlPort();
        String database = cfg.getReportMysqlDatabase();
        String user = cfg.getReportMysqlUser();
        String pass = cfg.getReportMysqlPassword();
        boolean useSsl = cfg.isReportMysqlUseSsl();

        String prefix = cfg.getReportMysqlTablePrefix().isEmpty() ? "ve_" : cfg.getReportMysqlTablePrefix();
        this.linkTable = prefix.toLowerCase(Locale.ROOT) + "hwid";
        this.banTable = prefix.toLowerCase(Locale.ROOT) + "hwid_ban";
        this.consentTable = prefix.toLowerCase(Locale.ROOT) + "hwid_consent";
        this.scanTable = prefix.toLowerCase(Locale.ROOT) + "scan";
        this.hitTable = prefix.toLowerCase(Locale.ROOT) + "scan_hit";

        if (host == null || host.isEmpty()) {
            this.available = false;
            this.url = null;
            this.username = null;
            this.password = null;
            plugin.getLogger().info("HWID 存储：未配置 report.mysql.host，使用内存记录（重启后丢失）");
        } else {
            this.available = true;
            this.url = "jdbc:mysql://" + host + ":" + port + "/" + database
                    + "?useSSL=" + useSsl + "&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                    + "&allowPublicKeyRetrieval=true&connectTimeout=5000";
            this.username = user;
            this.password = pass;
            plugin.getLogger().info("HWID 存储：复用举报库 {}:{}/{}，表 {}/{}",
                    host, port, database, linkTable, banTable);
        }
    }

    public boolean isAvailable() {
        return available;
    }

    /** 建表（异步，启动时调用一次） */
    public void initialize() {
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open()) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "CREATE TABLE IF NOT EXISTS `" + linkTable + "` ("
                                + "`uuid` CHAR(36) NOT NULL PRIMARY KEY,"
                                + "`name` VARCHAR(32) NOT NULL,"
                                + "`hwid` VARCHAR(64) NOT NULL,"
                                + "`updated_at` BIGINT NOT NULL,"
                                + "KEY `idx_hwid` (`hwid`)"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4")) {
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "CREATE TABLE IF NOT EXISTS `" + banTable + "` ("
                                + "`hwid` VARCHAR(64) NOT NULL PRIMARY KEY,"
                                + "`reason` VARCHAR(255) NOT NULL,"
                                + "`created_at` BIGINT NOT NULL"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4")) {
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "CREATE TABLE IF NOT EXISTS `" + consentTable + "` ("
                                + "`id` BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,"
                                + "`uuid` CHAR(36) NOT NULL,"
                                + "`name` VARCHAR(32) NOT NULL,"
                                + "`hwid` VARCHAR(64) NOT NULL,"
                                + "`mod_version` VARCHAR(32) NOT NULL,"
                                + "`agreed_at` BIGINT NOT NULL,"
                                + "KEY `idx_consent_uuid` (`uuid`)"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4")) {
                    statement.executeUpdate();
                }
                // 环境快照：每个 UUID 只保留最新一条（重启后 /pp debug 仍可查）
                try (PreparedStatement statement = connection.prepareStatement(
                        "CREATE TABLE IF NOT EXISTS `" + scanTable + "` ("
                                + "`uuid` CHAR(36) NOT NULL PRIMARY KEY,"
                                + "`name` VARCHAR(32) NOT NULL,"
                                + "`hwid` VARCHAR(64) NOT NULL,"
                                + "`mods` TEXT NOT NULL,"
                                + "`dlls` MEDIUMTEXT NOT NULL,"
                                + "`processes` MEDIUMTEXT NOT NULL,"
                                + "`agents` TEXT NOT NULL,"
                                + "`flags` MEDIUMTEXT NOT NULL,"
                                + "`recorded_at` BIGINT NOT NULL,"
                                + "KEY `idx_scan_name` (`name`)"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4")) {
                    statement.executeUpdate();
                }
                // 环境异常命中流水：每次命中追加一条，供事后审计 / 定位
                try (PreparedStatement statement = connection.prepareStatement(
                        "CREATE TABLE IF NOT EXISTS `" + hitTable + "` ("
                                + "`id` BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,"
                                + "`uuid` CHAR(36) NOT NULL,"
                                + "`name` VARCHAR(32) NOT NULL,"
                                + "`hits` TEXT NOT NULL,"
                                + "`flags` MEDIUMTEXT NOT NULL,"
                                + "`recorded_at` BIGINT NOT NULL,"
                                + "KEY `idx_hit_uuid` (`uuid`),"
                                + "KEY `idx_hit_time` (`recorded_at`)"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4")) {
                    statement.executeUpdate();
                }
                boolean scanWide = false;
                boolean hitWide = false;
                try (PreparedStatement migrate = connection.prepareStatement(
                        "ALTER TABLE `" + scanTable + "` MODIFY COLUMN `flags` MEDIUMTEXT NOT NULL")) {
                    migrate.executeUpdate();
                    scanWide = true;
                } catch (Exception e) {
                    plugin.getLogger().warn("环境快照 flags 列扩容失败（{}）：{}", scanTable, e.getMessage());
                }
                try (PreparedStatement migrate = connection.prepareStatement(
                        "ALTER TABLE `" + hitTable + "` MODIFY COLUMN `flags` MEDIUMTEXT NOT NULL")) {
                    migrate.executeUpdate();
                    hitWide = true;
                } catch (Exception e) {
                    plugin.getLogger().warn("环境异常流水 flags 列扩容失败（{}）：{}", hitTable, e.getMessage());
                }
                if (!scanWide || !hitWide) {
                    flagsColumnLimit = 255;
                }
            } catch (Exception e) {
                plugin.getLogger().warn("HWID 表创建失败：{}", e.getMessage());
            }
        });
    }

    /** 读取全部 UUID → HWID 记录 */
    public Map<UUID, Link> loadLinks() {
        Map<UUID, Link> result = new HashMap<>();
        if (!available) {
            for (Link link : memoryLinks.values()) {
                try {
                    result.put(UUID.fromString(link.uuid()), link);
                } catch (IllegalArgumentException ignored) {
                    // 脏数据直接跳过
                }
            }
            return result;
        }
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT `uuid`, `name`, `hwid` FROM `" + linkTable + "`");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                String uuid = rows.getString(1);
                try {
                    result.put(UUID.fromString(uuid),
                            new Link(uuid, rows.getString(2), rows.getString(3)));
                } catch (IllegalArgumentException ignored) {
                    // 脏数据直接跳过
                }
            }
        } catch (Exception e) {
            plugin.getLogger().warn("HWID 读取失败：{}", e.getMessage());
        }
        return result;
    }

    /** 读取 HWID 黑名单 */
    public Set<String> loadBans() {
        if (!available) {
            synchronized (memoryBans) {
                return new HashSet<>(memoryBans);
            }
        }
        Set<String> result = new HashSet<>();
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT `hwid` FROM `" + banTable + "`");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                result.add(rows.getString(1));
            }
        } catch (Exception e) {
            plugin.getLogger().warn("HWID 黑名单读取失败：{}", e.getMessage());
        }
        return result;
    }

    /**
     * 清理超过指定天数的 HWID 黑名单记录。
     *
     * <p>即使玩家没有申诉，也自动给一次改过机会：90 天后设备记录自动失效，
     * 下次进服不再走黑屋匹配。
     *
     * @return 实际删除的记录数
     */
    public int purgeBansOlderThan(int days) {
        if (!available || days <= 0) {
            return 0;
        }
        long cutoff = System.currentTimeMillis() - days * 24L * 60L * 60L * 1000L;
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "DELETE FROM `" + banTable + "` WHERE `created_at` < ?")) {
            statement.setLong(1, cutoff);
            return statement.executeUpdate();
        } catch (Exception e) {
            plugin.getLogger().warn("HWID 黑名单清理失败：{}", e.getMessage());
            return 0;
        }
    }

    /** 记录一条 UUID ↔ HWID 绑定 */
    public void saveLink(UUID uuid, String name, String hwid) {
        String key = uuid.toString();
        if (!available) {
            synchronized (memoryLinks) {
                memoryLinks.put(key, new Link(key, name, hwid));
            }
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "INSERT INTO `" + linkTable + "` (`uuid`, `name`, `hwid`, `updated_at`)"
                                 + " VALUES (?, ?, ?, ?)"
                                 + " ON DUPLICATE KEY UPDATE `name` = VALUES(`name`),"
                                 + " `hwid` = VALUES(`hwid`), `updated_at` = VALUES(`updated_at`)")) {
                statement.setString(1, key);
                statement.setString(2, name);
                statement.setString(3, hwid);
                statement.setLong(4, System.currentTimeMillis());
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("HWID 写入失败：{}", e.getMessage());
            }
        });
    }

    /** 读取"已同意设备信息收集"的 UUID 集合 */
    public Set<UUID> loadConsents() {
        Set<UUID> result = new HashSet<>();
        if (!available) {
            for (String key : memoryConsents) {
                try {
                    result.add(UUID.fromString(key));
                } catch (IllegalArgumentException ignored) {
                    // 脏数据直接跳过
                }
            }
            return result;
        }
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT DISTINCT `uuid` FROM `" + consentTable + "`");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                try {
                    result.add(UUID.fromString(rows.getString(1)));
                } catch (IllegalArgumentException ignored) {
                    // 脏数据直接跳过
                }
            }
        } catch (Exception e) {
            plugin.getLogger().warn("读取设备信息同意记录失败：{}", e.getMessage());
        }
        return result;
    }

    /** 按玩家名在同意记录里查 UUID（用于撤销离线玩家） */
    public UUID findConsentUuidByName(String name) {
        if (name == null || name.isBlank() || !available) {
            return null;
        }
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT `uuid` FROM `" + consentTable + "` WHERE LOWER(`name`) = LOWER(?) LIMIT 1")) {
            statement.setString(1, name);
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) {
                    return UUID.fromString(rows.getString(1));
                }
            }
        } catch (Exception e) {
            plugin.getLogger().warn("查询设备信息同意记录失败：{}", e.getMessage());
        }
        return null;
    }

    /** 撤销某个玩家的同意记录（管理员命令用）：删掉该 uuid 的全部审计行 */
    public void deleteConsent(UUID uuid) {
        String key = uuid.toString();
        if (!available) {
            memoryConsents.remove(key);
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "DELETE FROM `" + consentTable + "` WHERE `uuid` = ?")) {
                statement.setString(1, key);
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("撤销设备信息同意记录失败：{}", e.getMessage());
            }
        });
    }

    /**
     * 清除某个玩家已采集到的全部数据：环境快照 + 环境异常流水。
     *
     * <p>玩家拒绝设备信息授权时立刻调用。这里同步执行（不走 worker），
     * 保证管理员紧接着执行 {@code /pp debug <玩家>} 时已经查不到任何数据。
     */
    public void deletePlayerData(UUID uuid, String name) {
        String key = uuid.toString();
        synchronized (memoryScans) {
            memoryScans.remove(key);
            if (name != null && !name.isBlank()) {
                memoryScans.values().removeIf(scan -> scan.name() != null
                        && scan.name().equalsIgnoreCase(name));
            }
        }
        if (!available) {
            return;
        }
        try (Connection connection = open()) {
            deletePlayerRows(connection, scanTable, key, name);
            deletePlayerRows(connection, hitTable, key, name);
        } catch (Exception e) {
            plugin.getLogger().warn("清除玩家采集数据失败（{}）：{}", name, e.getMessage());
        }
    }

    /** 按 uuid 或玩家名删除某张表里的记录 */
    private void deletePlayerRows(Connection connection, String table, String uuid, String name)
            throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM `" + table + "` WHERE `uuid` = ? OR LOWER(`name`) = LOWER(?)")) {
            statement.setString(1, uuid);
            statement.setString(2, name == null ? "" : name);
            statement.executeUpdate();
        }
    }

    /** 记录一条"同意收集设备信息"的审计记录 */
    public void saveConsent(UUID uuid, String name, String hwid, String modVersion) {
        String key = uuid.toString();
        if (!available) {
            memoryConsents.add(key);
            return;
        }
        String version = modVersion == null || modVersion.isBlank() ? "unknown" : modVersion;
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "INSERT INTO `" + consentTable + "`"
                                 + " (`uuid`, `name`, `hwid`, `mod_version`, `agreed_at`)"
                                 + " VALUES (?, ?, ?, ?, ?)")) {
                statement.setString(1, key);
                statement.setString(2, name);
                statement.setString(3, hwid == null ? "" : hwid);
                statement.setString(4, version);
                statement.setLong(5, System.currentTimeMillis());
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("设备信息同意记录写入失败：{}", e.getMessage());
            }
        });
    }

    /** 把某个 HWID 加入黑名单 */
    public void ban(String hwid, String reason) {
        if (hwid == null || hwid.isBlank()) {
            return;
        }
        if (!available) {
            synchronized (memoryBans) {
                memoryBans.add(hwid);
            }
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "INSERT INTO `" + banTable + "` (`hwid`, `reason`, `created_at`)"
                                 + " VALUES (?, ?, ?)"
                                 + " ON DUPLICATE KEY UPDATE `reason` = VALUES(`reason`),"
                                 + " `created_at` = VALUES(`created_at`)")) {
                statement.setString(1, hwid);
                statement.setString(2, reason == null ? "" : reason);
                statement.setLong(3, System.currentTimeMillis());
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("HWID 封禁写入失败：{}", e.getMessage());
            }
        });
    }

    /** 解除某个 HWID 的封禁 */
    public void unban(String hwid) {
        if (hwid == null || hwid.isBlank()) {
            return;
        }
        if (!available) {
            synchronized (memoryBans) {
                memoryBans.remove(hwid);
            }
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "DELETE FROM `" + banTable + "` WHERE `hwid` = ?")) {
                statement.setString(1, hwid);
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("HWID 解封写入失败：{}", e.getMessage());
            }
        });
    }

    /** 保存一条环境快照（按 UUID 覆盖，只留最新一次） */
    public void saveScan(UUID uuid, Scan scan) {
        if (uuid == null || scan == null) {
            return;
        }
        String key = uuid.toString();
        if (!available) {
            synchronized (memoryScans) {
                memoryScans.put(key, scan);
            }
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "INSERT INTO `" + scanTable + "`"
                                 + " (`uuid`, `name`, `hwid`, `mods`, `dlls`, `processes`,"
                                 + " `agents`, `flags`, `recorded_at`)"
                                 + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
                                 + " ON DUPLICATE KEY UPDATE `name` = VALUES(`name`),"
                                 + " `hwid` = VALUES(`hwid`), `mods` = VALUES(`mods`),"
                                 + " `dlls` = VALUES(`dlls`), `processes` = VALUES(`processes`),"
                                 + " `agents` = VALUES(`agents`), `flags` = VALUES(`flags`),"
                                 + " `recorded_at` = VALUES(`recorded_at`)")) {
                statement.setString(1, key);
                statement.setString(2, scan.name());
                statement.setString(3, scan.hwid());
                statement.setString(4, nullToEmpty(scan.mods()));
                statement.setString(5, nullToEmpty(scan.dlls()));
                statement.setString(6, nullToEmpty(scan.processes()));
                statement.setString(7, nullToEmpty(scan.agents()));
                statement.setString(8, truncate(nullToEmpty(scan.flags()), flagsColumnLimit));
                statement.setLong(9, scan.recordedAt());
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("环境快照写入失败：{}", e.getMessage());
            }
        });
    }

    /** 自动记录一条环境异常命中（追加写入，数据库不可用时忽略） */
    public void saveHit(UUID uuid, String name, java.util.List<String> hits, String flags) {
        if (uuid == null || hits == null || hits.isEmpty()) {
            return;
        }
        String key = uuid.toString();
        String joined = String.join("、", hits);
        long now = System.currentTimeMillis();
        plugin.getLogger().warn("环境异常已记录：{} -> {}", name, joined);
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "INSERT INTO `" + hitTable + "`"
                                 + " (`uuid`, `name`, `hits`, `flags`, `recorded_at`)"
                                 + " VALUES (?, ?, ?, ?, ?)")) {
                statement.setString(1, key);
                statement.setString(2, name == null ? "" : name);
                statement.setString(3, joined);
                statement.setString(4, truncate(nullToEmpty(flags), flagsColumnLimit));
                statement.setLong(5, now);
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("环境异常流水写入失败：{}", e.getMessage());
            }
        });
    }

    /** 按玩家名查最近一次环境快照（玩家离线后 /pp debug 用） */
    public Scan loadScanByName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        if (!available) {
            synchronized (memoryScans) {
                Scan latest = null;
                for (Scan scan : memoryScans.values()) {
                    if (scan.name() != null && scan.name().equalsIgnoreCase(name)
                            && (latest == null || scan.recordedAt() > latest.recordedAt())) {
                        latest = scan;
                    }
                }
                return latest;
            }
        }
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT `name`, `hwid`, `mods`, `dlls`, `processes`, `agents`, `flags`,"
                             + " `recorded_at` FROM `" + scanTable + "`"
                             + " WHERE LOWER(`name`) = LOWER(?) ORDER BY `recorded_at` DESC LIMIT 1")) {
            statement.setString(1, name);
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) {
                    return new Scan(rows.getString(1), rows.getString(2), rows.getString(3),
                            rows.getString(4), rows.getString(5), rows.getString(6),
                            rows.getString(7), rows.getLong(8));
                }
            }
        } catch (Exception e) {
            plugin.getLogger().warn("环境快照读取失败：{}", e.getMessage());
        }
        return null;
    }

    private static String truncate(String value, int max) {
        if (value == null || max <= 0) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private Connection open() throws Exception {
        return com.bladehonor.ve.util.MySql.open(url, username, password);
    }

    public void close() {
        worker.shutdown();
        try {
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
                worker.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            worker.shutdownNow();
        }
    }
}
