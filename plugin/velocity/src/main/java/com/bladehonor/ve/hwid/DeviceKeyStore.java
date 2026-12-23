package com.bladehonor.ve.hwid;

import com.bladehonor.ve.VelocityEssentials;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 每设备公钥登记表（{@code ve_device_key}）。
 *
 * <p>客户端每台设备生成自己的 P-256 密钥对，代理只保存公钥，登录时校验签名。
 * 公钥的作用是证明"本机装了我们的模组"，<b>不是</b>设备身份：同一 HWID 换了公钥
 * （重装模组 / 重装系统）会自动覆盖登记。全局注册密钥只用于"首次登记"，
 * 即使注册密钥泄露也无法凭空伪造已登记设备的签名。
 *
 * <p>表结构在插件启动时自动建好（{@code CREATE TABLE IF NOT EXISTS}），不需要手工执行 SQL。
 */
public final class DeviceKeyStore {

    /** 一条设备登记记录 */
    public record DeviceKey(String hwid, String pubkey, String uuid, String name,
                            long createdAt, long lastSeen) {
    }

    private final VelocityEssentials plugin;
    private final boolean available;
    private final String url;
    private final String username;
    private final String password;
    private final String table;

    /** hwid → 登记记录（数据库可用时作为缓存，避免每次登录都查库） */
    private final Map<String, DeviceKey> cache = new ConcurrentHashMap<>();

    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "ve-device-key");
        thread.setDaemon(true);
        return thread;
    });

    public DeviceKeyStore(VelocityEssentials plugin) {
        this.plugin = plugin;
        var cfg = plugin.getConfig();
        String host = cfg.getReportMysqlHost();
        String prefix = cfg.getReportMysqlTablePrefix().isEmpty()
                ? "ve_" : cfg.getReportMysqlTablePrefix().toLowerCase(Locale.ROOT);
        this.table = prefix + "device_key";

        if (host == null || host.isEmpty()) {
            this.available = false;
            this.url = null;
            this.username = null;
            this.password = null;
            plugin.getLogger().info("设备密钥存储：未配置 report.mysql.host，使用内存记录（重启后需要重新登记）");
        } else {
            this.available = true;
            this.url = "jdbc:mysql://" + host + ":" + cfg.getReportMysqlPort()
                    + "/" + cfg.getReportMysqlDatabase()
                    + "?useSSL=" + cfg.isReportMysqlUseSsl()
                    + "&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                    + "&allowPublicKeyRetrieval=true&connectTimeout=5000";
            this.username = cfg.getReportMysqlUser();
            this.password = cfg.getReportMysqlPassword();
        }
    }

    /** 建表并预热缓存；启动时调用一次 */
    public void initialize() {
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open()) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "CREATE TABLE IF NOT EXISTS `" + table + "` ("
                                + "`hwid` VARCHAR(64) NOT NULL PRIMARY KEY,"
                                + "`pubkey` CHAR(128) NOT NULL,"
                                + "`uuid` CHAR(36) NOT NULL,"
                                + "`name` VARCHAR(32) NOT NULL,"
                                + "`created_at` BIGINT NOT NULL,"
                                + "`last_seen` BIGINT NOT NULL,"
                                + "KEY `idx_device_name` (`name`)"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4")) {
                    statement.executeUpdate();
                }
                loadAll(connection);
                plugin.getLogger().info("设备密钥存储已就绪：表 {}（{} 台设备已登记）",
                        table, cache.size());
            } catch (Exception e) {
                plugin.getLogger().warn("设备密钥表初始化失败：{}", e.getMessage());
            }
        });
    }

    private void loadAll(Connection connection) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT `hwid`, `pubkey`, `uuid`, `name`, `created_at`, `last_seen` FROM `" + table + "`");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                DeviceKey key = new DeviceKey(rows.getString(1), rows.getString(2),
                        rows.getString(3), rows.getString(4), rows.getLong(5), rows.getLong(6));
                cache.put(key.hwid(), key);
            }
        }
    }

    /**
     * 查询某个 HWID 的登记记录。
     *
     * @return 未登记返回 {@code null}；数据库异常直接抛出，由调用方按"验证失败"处理
     *         （不能把查询失败当成"未登记"，否则可以换一把公钥绕开一致性校验）
     */
    public DeviceKey get(String hwid) throws Exception {
        if (hwid == null || hwid.isBlank()) {
            return null;
        }
        DeviceKey cached = cache.get(hwid);
        if (cached != null) {
            return cached;
        }
        if (!available) {
            return null;
        }
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT `hwid`, `pubkey`, `uuid`, `name`, `created_at`, `last_seen`"
                             + " FROM `" + table + "` WHERE `hwid` = ?")) {
            statement.setString(1, hwid);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                DeviceKey key = new DeviceKey(rows.getString(1), rows.getString(2),
                        rows.getString(3), rows.getString(4), rows.getLong(5), rows.getLong(6));
                cache.put(key.hwid(), key);
                return key;
            }
        }
    }

    /** 首次登记：写入公钥并绑定 HWID（已存在则忽略，避免并发覆盖） */
    public void register(String hwid, String pubkey, UUID uuid, String name) {
        long now = System.currentTimeMillis();
        String uuidText = uuid == null ? "" : uuid.toString();
        String nameText = name == null ? "" : name;
        cache.put(hwid, new DeviceKey(hwid, pubkey, uuidText, nameText, now, now));
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "INSERT INTO `" + table + "`"
                                 + " (`hwid`, `pubkey`, `uuid`, `name`, `created_at`, `last_seen`)"
                                 + " VALUES (?, ?, ?, ?, ?, ?)"
                                 + " ON DUPLICATE KEY UPDATE `last_seen` = VALUES(`last_seen`)")) {
                statement.setString(1, hwid);
                statement.setString(2, pubkey);
                statement.setString(3, uuidText);
                statement.setString(4, nameText);
                statement.setLong(5, now);
                statement.setLong(6, now);
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("设备密钥登记写入失败（{}）：{}", hwid, e.getMessage());
            }
        });
    }

    /**
     * 同一 HWID 更换设备密钥（重装模组 / 重装系统 / 密钥丢失）。
     *
     * <p>公钥只用于证明"本机装了我们的模组"，不再作为设备身份绑定：
     * 同一 HWID 下收到新公钥时直接覆盖，保留首次登记时间。
     */
    public void rebind(String hwid, String pubkey, UUID uuid, String name) {
        long now = System.currentTimeMillis();
        String uuidText = uuid == null ? "" : uuid.toString();
        String nameText = name == null ? "" : name;
        DeviceKey existing = cache.get(hwid);
        long created = existing == null ? now : existing.createdAt();
        cache.put(hwid, new DeviceKey(hwid, pubkey, uuidText, nameText, created, now));
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "INSERT INTO `" + table + "`"
                                 + " (`hwid`, `pubkey`, `uuid`, `name`, `created_at`, `last_seen`)"
                                 + " VALUES (?, ?, ?, ?, ?, ?)"
                                 + " ON DUPLICATE KEY UPDATE `pubkey` = VALUES(`pubkey`),"
                                 + " `uuid` = VALUES(`uuid`), `name` = VALUES(`name`),"
                                 + " `last_seen` = VALUES(`last_seen`)")) {
                statement.setString(1, hwid);
                statement.setString(2, pubkey);
                statement.setString(3, uuidText);
                statement.setString(4, nameText);
                statement.setLong(5, created);
                statement.setLong(6, now);
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("设备密钥更新失败（{}）：{}", hwid, e.getMessage());
            }
        });
    }

    /** 更新最近一次验证时间 */
    public void touch(String hwid) {
        long now = System.currentTimeMillis();
        DeviceKey existing = cache.get(hwid);
        if (existing != null) {
            cache.put(hwid, new DeviceKey(existing.hwid(), existing.pubkey(), existing.uuid(),
                    existing.name(), existing.createdAt(), now));
        }
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "UPDATE `" + table + "` SET `last_seen` = ? WHERE `hwid` = ?")) {
                statement.setLong(1, now);
                statement.setString(2, hwid);
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("设备密钥时间戳更新失败（{}）：{}", hwid, e.getMessage());
            }
        });
    }

    /** 撤销某台设备的登记（封禁 / 管理员重置时调用），下次登录需要重新登记 */
    public void deleteByHwid(String hwid) {
        if (hwid == null || hwid.isBlank()) {
            return;
        }
        cache.remove(hwid);
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection connection = open();
                 PreparedStatement statement = connection.prepareStatement(
                         "DELETE FROM `" + table + "` WHERE `hwid` = ?")) {
                statement.setString(1, hwid);
                statement.executeUpdate();
            } catch (Exception e) {
                plugin.getLogger().warn("设备密钥撤销失败（{}）：{}", hwid, e.getMessage());
            }
        });
    }

    /**
     * 按 UUID 或玩家名撤销登记（{@code /ve hwid reset <玩家>}）。
     *
     * @return 是否真的删掉了记录（含内存缓存命中）
     */
    public boolean deleteByPlayer(UUID uuid, String name) {
        String uuidText = uuid == null ? "" : uuid.toString();
        String nameText = name == null ? "" : name;
        boolean removed = cache.values().removeIf(key ->
                (!uuidText.isEmpty() && uuidText.equalsIgnoreCase(key.uuid()))
                        || (!nameText.isEmpty() && nameText.equalsIgnoreCase(key.name())));
        if (!available) {
            return removed;
        }
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "DELETE FROM `" + table + "` WHERE `uuid` = ? OR LOWER(`name`) = LOWER(?)")) {
            statement.setString(1, uuidText);
            statement.setString(2, nameText);
            return statement.executeUpdate() > 0 || removed;
        } catch (Exception e) {
            plugin.getLogger().warn("设备密钥撤销失败（{}）：{}", nameText, e.getMessage());
            return removed;
        }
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

    private Connection open() throws Exception {
        return com.bladehonor.ve.util.MySql.open(url, username, password);
    }
}
