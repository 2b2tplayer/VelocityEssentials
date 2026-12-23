package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 好友上下线 / 跨服通知。
 *
 * <p>玩家第一次进入某个子服时给在线好友发"上线"提示；之后的切服按配置决定是否通知。
 * 用内存集合区分"首次进入"与"跨服切换"，断开连接时清掉标记。
 */
public class FriendListener {

    private final VelocityEssentials plugin;
    /** 本次登录已经进入过子服的玩家 */
    private final Set<UUID> joined = ConcurrentHashMap.newKeySet();

    public FriendListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe(order = PostOrder.LATE)
    public void onServerConnected(ServerConnectedEvent event) {
        if (!plugin.getConfig().isModuleEnabled("party")) {
            return;
        }
        UUID id = event.getPlayer().getUniqueId();
        if (joined.add(id)) {
            plugin.getFriendManager().deliverPendingRequests(event.getPlayer());
            plugin.getFriendManager().notifyFriendsOnline(event.getPlayer());
        } else {
            plugin.getFriendManager().notifyFriendsSwitch(event.getPlayer());
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        joined.remove(event.getPlayer().getUniqueId());
    }
}
