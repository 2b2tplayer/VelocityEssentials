package com.bladehonor.ve.party;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;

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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 队伍的持久化存储（MySQL）。
 *
 * <p>目的只有一个：<b>代理意外重启时队伍不丢</b>。队伍本身仍是"在线期间一起玩"的临时组织，
 * 所以"队长离线 5 分钟自动解散"的规则完全不变 —— 重启后加载回来的队伍照样受这条规则约束。
 *
 * <p>两张表：
 * <ul>
 *   <li>{@code <前缀>parties}：一队一行（组队码、队长、三项设置、队长离线起始时间）；</li>
 *   <li>{@code <前缀>party_members}：一队多行（成员 UUID、名字、加入顺序）。</li>
 * </ul>
 *
 * <p>待审核的入队申请（60 秒自动作废）是纯瞬态数据，不落库。
 *
 * <p>数据库配置直接复用 {@code report.mysql.*}；没配置或连不上时整套持久化自动关闭，
 * 组队功能照常只在内存里工作（和以前一样）。
 *
 * <p>写入都在单线程后台线程上执行，代理事件线程不做阻塞 IO。
 */
public class PartyStore {

    private final VelocityEssentials plugin;
    private final String url;
    private final String user;
    private final String password;
    private final String partyTable;
    private final String memberTable;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PPPartyStore");
        t.setDaemon(true);
        return t;
    });

    /** 是否已成功建表；false 时所有方法退化为空操作 */
    private volatile boolean available;

    public PartyStore(VelocityEssentials plugin) {
        this.plugin = plugin;
        VEConfig cfg = plugin.getConfig();
        // partyandfriends.yml 里单独配了数据库就用它，否则回退到 report.mysql
        boolean own = cfg.getPafMysqlHost() != null && !cfg.getPafMysqlHost().isBlank();
        String host = own ? cfg.getPafMysqlHost() : cfg.getReportMysqlHost();
        int port = own ? cfg.getPafMysqlPort() : cfg.getReportMysqlPort();
        boolean ssl = own ? cfg.isPafMysqlUseSsl() : cfg.isReportMysqlUseSsl();
        String database = own ? cfg.getPafMysqlDatabase() : cfg.getReportMysqlDatabase();
        this.user = own ? cfg.getPafMysqlUser() : cfg.getReportMysqlUser();
        this.password = own ? cfg.getPafMysqlPassword() : cfg.getReportMysqlPassword();
        String prefix = own ? cfg.getPafMysqlTablePrefix() : cfg.getReportMysqlTablePrefix();
        this.partyTable = prefix + "parties";
        this.memberTable = prefix + "party_members";
        this.url = "jdbc:mysql://" + host + ":" + port
                + "/" + database
                + "?useSSL=" + ssl
                + "&allowPublicKeyRetrieval=true"
                + "&serverTimezone=Asia/Shanghai"
                + "&characterEncoding=utf8"
                + "&useUnicode=true";
        this.configuredHost = host == null ? "" : host;
    }

    /** 配置里有没有填主机（没填就整套持久化禁用） */
    private final String configuredHost;

    /** 建表并标记可用；未配置数据库或连接失败时静默降级 */
    public void start() {
        if (configuredHost.isEmpty()) {
            plugin.getLogger().info("未配置 MySQL，组队持久化已禁用"
                    + "（队伍仍可正常使用，只是代理重启后会丢失）");
            return;
        }
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + partyTable + " ("
                    + "code VARCHAR(16) NOT NULL,"
                    + "leader_uuid VARCHAR(36) NOT NULL,"
                    + "leader_name VARCHAR(32) NOT NULL DEFAULT '',"
                    + "join_policy VARCHAR(16) NOT NULL DEFAULT 'MIXED',"
                    + "require_approve TINYINT NOT NULL DEFAULT 1,"
                    + "auto_gather TINYINT NOT NULL DEFAULT 0,"
                    + "leader_offline_since BIGINT NOT NULL DEFAULT 0,"
                    + "updated_at BIGINT NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY (code)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + memberTable + " ("
                    + "code VARCHAR(16) NOT NULL,"
                    + "member_uuid VARCHAR(36) NOT NULL,"
                    + "member_name VARCHAR(32) NOT NULL DEFAULT '',"
                    + "join_order INT NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY (code, member_uuid)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            available = true;
        } catch (SQLException e) {
            plugin.getLogger().error("连接 MySQL 失败，组队持久化已禁用：{}", e.getMessage());
            return;
        }
        plugin.getLogger().info("组队持久化已就绪：表 {} / {}", partyTable, memberTable);
    }

    public boolean isAvailable() {
        return available;
    }

    /** 读出全部队伍（代理启动时调用一次；失败时返回空列表，不影响正常使用） */
    public List<Party> loadAll() {
        if (!available) {
            return List.of();
        }
        Map<String, Party> byCode = new LinkedHashMap<>();
        try (Connection conn = open()) {
            try (PreparedStatement ps = conn.prepareStatement("SELECT code, leader_uuid, leader_name,"
                    + " join_policy, require_approve, auto_gather, leader_offline_since FROM "
                    + partyTable);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String code = rs.getString(1);
                    UUID leader;
                    try {
                        leader = UUID.fromString(rs.getString(2));
                    } catch (IllegalArgumentException e) {
                        continue;   // 脏数据跳过
                    }
                    String leaderName = rs.getString(3);
                    Party party = new Party(code, leader,
                            leaderName == null || leaderName.isEmpty() ? "队长" : leaderName);
                    party.setJoinPolicy(parsePolicy(rs.getString(4)));
                    party.setRequireApprove(rs.getBoolean(5));
                    party.setAutoGather(rs.getBoolean(6));
                    long offlineSince = rs.getLong(7);
                    if (offlineSince > 0) {
                        party.markLeaderOffline(offlineSince);
                    }
                    byCode.put(code, party);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("SELECT code, member_uuid, member_name FROM "
                    + memberTable + " ORDER BY code, join_order");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Party party = byCode.get(rs.getString(1));
                    if (party == null) {
                        continue;
                    }
                    UUID id;
                    try {
                        id = UUID.fromString(rs.getString(2));
                    } catch (IllegalArgumentException e) {
                        continue;
                    }
                    if (party.isLeader(id)) {
                        continue;   // 队长已由构造器放进成员表
                    }
                    String name = rs.getString(3);
                    party.addMember(id, name == null || name.isEmpty() ? "玩家" : name);
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().warn("读取队伍数据失败（按空队伍启动）：{}", e.getMessage());
            return List.of();
        }
        return new ArrayList<>(byCode.values());
    }

    /** 保存 / 更新一个队伍（异步；成员表整体重写，保证顺序与内存一致） */
    public void save(Party party) {
        if (!available) {
            return;
        }
        UUID leader = party.getLeader();
        Map<UUID, String> members = party.members();
        String leaderName = members.getOrDefault(leader, "队长");
        long offlineSince = party.getLeaderOfflineSince();
        String policy = party.getJoinPolicy().name();
        boolean approve = party.isRequireApprove();
        boolean gather = party.isAutoGather();
        String code = party.getCode();
        long now = System.currentTimeMillis();

        worker.execute(() -> {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + partyTable
                        + " (code, leader_uuid, leader_name, join_policy, require_approve, auto_gather,"
                        + " leader_offline_since, updated_at) VALUES (?,?,?,?,?,?,?,?)"
                        + " ON DUPLICATE KEY UPDATE leader_uuid=VALUES(leader_uuid),"
                        + " leader_name=VALUES(leader_name), join_policy=VALUES(join_policy),"
                        + " require_approve=VALUES(require_approve), auto_gather=VALUES(auto_gather),"
                        + " leader_offline_since=VALUES(leader_offline_since),"
                        + " updated_at=VALUES(updated_at)")) {
                    ps.setString(1, code);
                    ps.setString(2, leader.toString());
                    ps.setString(3, cut(leaderName, 32));
                    ps.setString(4, policy);
                    ps.setBoolean(5, approve);
                    ps.setBoolean(6, gather);
                    ps.setLong(7, offlineSince);
                    ps.setLong(8, now);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM " + memberTable + " WHERE code = ?")) {
                    ps.setString(1, code);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + memberTable
                        + " (code, member_uuid, member_name, join_order) VALUES (?,?,?,?)")) {
                    int order = 0;
                    for (Map.Entry<UUID, String> entry : members.entrySet()) {
                        ps.setString(1, code);
                        ps.setString(2, entry.getKey().toString());
                        ps.setString(3, cut(entry.getValue(), 32));
                        ps.setInt(4, order++);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                conn.commit();
            } catch (SQLException e) {
                plugin.getLogger().warn("保存队伍 {} 失败：{}", code, e.getMessage());
            }
        });
    }

    /** 解散队伍时删除其记录（异步） */
    public void delete(String code) {
        if (!available) {
            return;
        }
        worker.execute(() -> {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM " + memberTable + " WHERE code = ?")) {
                    ps.setString(1, code);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM " + partyTable + " WHERE code = ?")) {
                    ps.setString(1, code);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException e) {
                plugin.getLogger().warn("删除队伍 {} 的记录失败：{}", code, e.getMessage());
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

    private Party.JoinPolicy parsePolicy(String raw) {
        if (raw == null) {
            return Party.JoinPolicy.MIXED;
        }
        try {
            return Party.JoinPolicy.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Party.JoinPolicy.MIXED;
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
