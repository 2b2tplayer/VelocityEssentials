package com.bladehonor.ve.friend;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 好友关系的持久化存储（MySQL）。
 *
 * <p>好友关系是长期数据，必须落库；表结构与配置全部仿 PartyAndFriends：
 * <ul>
 *   <li>{@code <前缀>friends}：一行代表"某人的一个好友"（双向各存一行）；</li>
 *   <li>{@code <前缀>friend_settings}：好友设置（是否接收申请 / 是否允许好友传送）。</li>
 * </ul>
 *
 * <p>数据库优先读 {@code partyandfriends.yml} 的 {@code MySQL} 段，没填则回退 {@code report.mysql}。
 * 连不上库时整套持久化自动关闭，好友功能照常只在内存里工作。
 */
public class FriendStore {

    /** 启动时读出的一份快照 */
    public record Snapshot(Map<UUID, String> names,
                           Map<UUID, Set<UUID>> friends,
                           Map<UUID, Boolean> allowRequests,
                           Map<UUID, Boolean> allowTeleport) {
    }

    private final VelocityEssentials plugin;
    private final String url;
    private final String user;
    private final String password;
    private final String configuredHost;
    private final String friendTable;
    private final String settingsTable;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PPFriendStore");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean available;

    public FriendStore(VelocityEssentials plugin) {
        this.plugin = plugin;
        VEConfig cfg = plugin.getConfig();
        boolean own = cfg.getPafMysqlHost() != null && !cfg.getPafMysqlHost().isBlank();
        String host = own ? cfg.getPafMysqlHost() : cfg.getReportMysqlHost();
        int port = own ? cfg.getPafMysqlPort() : cfg.getReportMysqlPort();
        boolean ssl = own ? cfg.isPafMysqlUseSsl() : cfg.isReportMysqlUseSsl();
        String database = own ? cfg.getPafMysqlDatabase() : cfg.getReportMysqlDatabase();
        this.user = own ? cfg.getPafMysqlUser() : cfg.getReportMysqlUser();
        this.password = own ? cfg.getPafMysqlPassword() : cfg.getReportMysqlPassword();
        String prefix = own ? cfg.getPafMysqlTablePrefix() : cfg.getReportMysqlTablePrefix();
        this.friendTable = prefix + "friends";
        this.settingsTable = prefix + "friend_settings";
        this.configuredHost = host == null ? "" : host;
        this.url = "jdbc:mysql://" + host + ":" + port
                + "/" + database
                + "?useSSL=" + ssl
                + "&allowPublicKeyRetrieval=true"
                + "&serverTimezone=Asia/Shanghai"
                + "&characterEncoding=utf8"
                + "&useUnicode=true";
    }

    public void start() {
        if (configuredHost.isEmpty()) {
            plugin.getLogger().info("未配置 MySQL，好友关系将只在内存中保存");
            return;
        }
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + friendTable + " ("
                    + "owner_uuid VARCHAR(36) NOT NULL,"
                    + "owner_name VARCHAR(32) NOT NULL DEFAULT '',"
                    + "friend_uuid VARCHAR(36) NOT NULL,"
                    + "friend_name VARCHAR(32) NOT NULL DEFAULT '',"
                    + "created_at BIGINT NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY (owner_uuid, friend_uuid)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + settingsTable + " ("
                    + "player_uuid VARCHAR(36) NOT NULL,"
                    + "allow_requests TINYINT NOT NULL DEFAULT 1,"
                    + "allow_teleport TINYINT NOT NULL DEFAULT 1,"
                    + "PRIMARY KEY (player_uuid)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            available = true;
        } catch (SQLException e) {
            plugin.getLogger().error("连接 MySQL 失败，好友持久化已禁用：{}", e.getMessage());
            return;
        }
        plugin.getLogger().info("好友持久化已就绪：表 {} / {}", friendTable, settingsTable);
    }

    public boolean isAvailable() {
        return available;
    }

    public Snapshot loadAll() {
        Map<UUID, String> names = new HashMap<>();
        Map<UUID, Set<UUID>> friends = new HashMap<>();
        Map<UUID, Boolean> allowRequests = new HashMap<>();
        Map<UUID, Boolean> allowTeleport = new HashMap<>();
        if (!available) {
            return new Snapshot(names, friends, allowRequests, allowTeleport);
        }
        try (Connection conn = open()) {
            try (PreparedStatement ps = conn.prepareStatement("SELECT owner_uuid, owner_name,"
                    + " friend_uuid, friend_name FROM " + friendTable);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID owner = parseUuid(rs.getString(1));
                    UUID friend = parseUuid(rs.getString(3));
                    if (owner == null || friend == null) {
                        continue;
                    }
                    rememberName(names, owner, rs.getString(2));
                    rememberName(names, friend, rs.getString(4));
                    friends.computeIfAbsent(owner, k -> new LinkedHashSet<>()).add(friend);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("SELECT player_uuid,"
                    + " allow_requests, allow_teleport FROM " + settingsTable);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = parseUuid(rs.getString(1));
                    if (id == null) {
                        continue;
                    }
                    allowRequests.put(id, rs.getBoolean(2));
                    allowTeleport.put(id, rs.getBoolean(3));
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().warn("读取好友数据失败（按空数据启动）：{}", e.getMessage());
            return new Snapshot(new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>());
        }
        return new Snapshot(names, friends, allowRequests, allowTeleport);
    }

    /** 新增一条好友关系（双向各一行，异步落库） */
    public void add(UUID owner, String ownerName, UUID friend, String friendName) {
        if (!available) {
            return;
        }
        long now = System.currentTimeMillis();
        worker.execute(() -> {
            try (Connection conn = open();
                 PreparedStatement ps = conn.prepareStatement("INSERT INTO " + friendTable
                         + " (owner_uuid, owner_name, friend_uuid, friend_name, created_at)"
                         + " VALUES (?,?,?,?,?) ON DUPLICATE KEY UPDATE"
                         + " owner_name=VALUES(owner_name), friend_name=VALUES(friend_name)")) {
                ps.setString(1, owner.toString());
                ps.setString(2, cut(ownerName, 32));
                ps.setString(3, friend.toString());
                ps.setString(4, cut(friendName, 32));
                ps.setLong(5, now);
                ps.executeUpdate();

                ps.setString(1, friend.toString());
                ps.setString(2, cut(friendName, 32));
                ps.setString(3, owner.toString());
                ps.setString(4, cut(ownerName, 32));
                ps.setLong(5, now);
                ps.executeUpdate();
            } catch (SQLException e) {
                plugin.getLogger().warn("保存好友关系失败：{}", e.getMessage());
            }
        });
    }

    /** 删除一条好友关系（双向，异步落库） */
    public void remove(UUID owner, UUID friend) {
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection conn = open();
                 PreparedStatement ps = conn.prepareStatement("DELETE FROM " + friendTable
                         + " WHERE (owner_uuid=? AND friend_uuid=?)"
                         + " OR (owner_uuid=? AND friend_uuid=?)")) {
                ps.setString(1, owner.toString());
                ps.setString(2, friend.toString());
                ps.setString(3, friend.toString());
                ps.setString(4, owner.toString());
                ps.executeUpdate();
            } catch (SQLException e) {
                plugin.getLogger().warn("删除好友关系失败：{}", e.getMessage());
            }
        });
    }

    /** 保存好友设置（异步落库） */
    public void saveSettings(UUID player, boolean allowRequests, boolean allowTeleport) {
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection conn = open();
                 PreparedStatement ps = conn.prepareStatement("INSERT INTO " + settingsTable
                         + " (player_uuid, allow_requests, allow_teleport) VALUES (?,?,?)"
                         + " ON DUPLICATE KEY UPDATE allow_requests=VALUES(allow_requests),"
                         + " allow_teleport=VALUES(allow_teleport)")) {
                ps.setString(1, player.toString());
                ps.setBoolean(2, allowRequests);
                ps.setBoolean(3, allowTeleport);
                ps.executeUpdate();
            } catch (SQLException e) {
                plugin.getLogger().warn("保存好友设置失败：{}", e.getMessage());
            }
        });
    }

    public void close() {
        worker.shutdown();
        try {
            worker.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // -------------------------------------------------------------- 工具

    private Connection open() throws SQLException {
        return com.bladehonor.ve.util.MySql.open(url, user, password);
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void rememberName(Map<UUID, String> names, UUID id, String name) {
        if (name != null && !name.isEmpty()) {
            names.put(id, name);
        }
    }

    private static String cut(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
