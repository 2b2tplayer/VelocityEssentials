package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;

/**
 * 追踪玩家跨服动作，触发在线人数的即时广播。
 *
 * <p>仅在 config.yml 的 {@code stats.online-source: proxy}（实验性）下才真正广播，
 * 见 {@link com.bladehonor.ve.match.ServerStats#onPlayerMoved()}。
 *
 * <p>目的：代理内存计数在玩家切服的那一刻就已经变了，此时立刻推送一份快照，
 * 让大厅记分板跟着实时跳动，而不必等下一个 refresh-seconds 周期。
 */
public class ProxyOnlineTracker {

    private final VelocityEssentials plugin;

    public ProxyOnlineTracker(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 玩家连接到某个子服之后（含首次连接与跨服切换） */
    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        plugin.getServerStats().onPlayerMoved();
    }

    /** 玩家离开代理（人数减少同样需要即时反映） */
    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        plugin.getServerStats().onPlayerMoved();
    }
}
