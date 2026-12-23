package com.bladehonor.ve.title;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.proxy.Player;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 称号（PlayerTitle 插件数据）读取器：直接查它写的 MySQL 库 playertitle.title_player，
 * 把「正在使用（is_use=1）且未过期」的那一条称号缓存下来，供 /hh、/yq 里的 %playertitle% 变量使用。
 *
 * <p>数据库查询全部在 Velocity 的异步线程里执行，主线程只读缓存；
 * 缓存过期后先返回旧值，同时后台刷新，不会阻塞聊天发送。
 */
public final class TitleStore {

    private static final class Cached {
        String value;
        long expiresAt;
    }

    private final VelocityEssentials plugin;
    private final boolean enabled;
    private final String url;
    private final String user;
    private final String password;
    private final String table;
    private final long cacheMillis;
    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();

    private volatile boolean warned;

    public TitleStore(VelocityEssentials plugin) {
        this.plugin = plugin;
        var cfg = plugin.getConfig();
        this.enabled = cfg.isTitleEnabled();
        this.url = "jdbc:mysql://" + cfg.getTitleMysqlHost() + ":" + cfg.getTitleMysqlPort()
                + "/" + cfg.getTitleMysqlDatabase()
                + "?useSSL=false&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true";
        this.user = cfg.getTitleMysqlUser();
        this.password = cfg.getTitleMysqlPassword();
        this.table = cfg.getTitleTable();
        this.cacheMillis = Math.max(5, cfg.getTitleCacheSeconds()) * 1000L;
    }

    public boolean isEnabled() { return enabled; }

    /** 取缓存里的称号（可能为空）；缓存过期时返回旧值并触发后台刷新 */
    public String cached(UUID uuid, String playerName) {
        if (!enabled) return "";
        Cached entry = cache.get(uuid);
        if (entry != null) {
            if (entry.expiresAt <= System.currentTimeMillis()) {
                refreshAsync(uuid, playerName);
            }
            return entry.value == null ? "" : entry.value;
        }
        refreshAsync(uuid, playerName);
        return "";
    }

    /** 立即标记缓存过期并后台重新查询 */
    public void refreshAsync(UUID uuid, String playerName) {
        if (!enabled) return;
        Cached entry = cache.computeIfAbsent(uuid, k -> new Cached());
        synchronized (entry) {
            entry.expiresAt = System.currentTimeMillis() + cacheMillis;
        }
        plugin.getServer().getScheduler().buildTask(plugin, () -> load(uuid, playerName)).schedule();
    }

    /** 定期把在线玩家全部刷新一遍（玩家换称号后最多延迟一个缓存周期反映） */
    public void refreshOnline() {
        if (!enabled) return;
        for (Player player : plugin.getServer().getAllPlayers()) {
            refreshAsync(player.getUniqueId(), player.getUsername());
        }
    }

    private void load(UUID uuid, String playerName) {
        String title = query(uuid, playerName);
        Cached entry = cache.computeIfAbsent(uuid, k -> new Cached());
        synchronized (entry) {
            entry.value = title;
            entry.expiresAt = System.currentTimeMillis() + cacheMillis;
        }
    }

    private String query(UUID uuid, String playerName) {
        try (Connection conn = com.bladehonor.ve.util.MySql.open(url, user, password)) {
            String byUuid = select(conn, "player_uuid = ?", uuid.toString());
            if (byUuid != null) return byUuid;
            if (playerName != null && !playerName.isBlank()) {
                return select(conn, "player_name = ?", playerName);
            }
            return null;
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                plugin.getLogger().warn("称号数据库读取失败（%playertitle% 将显示为空）：{}", t.getMessage());
            }
            return null;
        }
    }

    private String select(Connection conn, String where, String value) throws Exception {
        String sql = "SELECT title_name FROM `" + table + "` WHERE " + where
                + " AND is_use = 1 AND expiration_time > NOW() ORDER BY id DESC LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, value);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String raw = rs.getString(1);
                    return raw == null ? null : raw.replace('§', '&').trim();
                }
            }
        }
        return null;
    }
}
