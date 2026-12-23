package com.bladehonor.ve.paper;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 封禁信息的本地缓存（子服侧）。
 *
 * <p>数据<b>不在这里查库</b>：代理（VelocityEssentials）统一读 LiteBans 数据库，
 * 通过 {@code ve:ban} 通道把结果推过来，这里只负责存下来给 {@link BanExpansion} 读。
 * 这样每台子服都不需要配置数据库，PPBridge 也不用打包 MySQL 驱动。
 *
 * <p>读取永远只碰内存，PlaceholderAPI 变量不会产生任何 IO。
 * 缓存条目由代理推送刷新（每次玩家连上/子服主动查询时更新），没有过期逻辑。
 */
public class BanStore {

    /** 一条封禁记录（时间单位：毫秒 epoch） */
    public record BanInfo(long id, String uuid, String reason, String operatorName, String operatorUuid,
                          long time, long until, boolean ipban, String scope) {

        /** 是否永久封禁（LiteBans 用 until <= 0 表示永久） */
        public boolean permanent() {
            return until <= 0;
        }

        /** 是否仍然生效（永久或未到期） */
        public boolean active(long now) {
            return permanent() || until > now;
        }
    }

    private final Map<UUID, BanInfo> cache = new ConcurrentHashMap<>();

    /** 今日封禁人数（由代理定时推送；-1 = 还没收到过） */
    private volatile int todayCount = -1;

    /** 接收代理推送的今日封禁人数 */
    public void acceptToday(int count) {
        todayCount = Math.max(0, count);
    }

    /** 今日封禁人数；还没收到代理数据时返回 0 */
    public int todayCount() {
        return Math.max(0, todayCount);
    }

    /**
     * 接收代理推送的封禁信息。
     *
     * @param info {@code null} 表示该玩家当前没有生效封禁（会清掉旧数据）
     */
    public void accept(UUID uuid, BanInfo info) {
        if (uuid == null) {
            return;
        }
        if (info == null) {
            cache.remove(uuid);
        } else {
            cache.put(uuid, info);
        }
    }

    /** 取缓存的封禁记录；没有则返回 null（永不阻塞） */
    public BanInfo get(UUID uuid) {
        return uuid == null ? null : cache.get(uuid);
    }

    /** 玩家退出时清理，避免内存里堆积离线玩家 */
    public void remove(UUID uuid) {
        if (uuid != null) {
            cache.remove(uuid);
        }
    }

    public void clear() {
        cache.clear();
    }
}
