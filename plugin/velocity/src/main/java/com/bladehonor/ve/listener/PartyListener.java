package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;

/**
 * 组队系统的事件接入：
 * <ol>
 *   <li>玩家"换服成功之后"（跨服 / 匹配进服）→ 若他是队长且开了自动集合，把全队拉过来</li>
 *   <li>玩家断开连接 → 队长开始离线计时，他提交的入队申请作废</li>
 *   <li>玩家刚连上代理（还没有前一台服务器）→ 队长离线计时清零（他回来了）</li>
 * </ol>
 *
 * <p>用 {@link ServerPostConnectEvent} 而不是 ServerPreConnectEvent：只有连接真正成功之后
 * 才知道他"现在在哪台服务器"，而自动集合需要的就是这个目标服务器。
 */
public class PartyListener {

    private final VelocityEssentials plugin;

    public PartyListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        String serverName = player.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName())
                .orElse(null);
        if (serverName == null) {
            return;
        }
        if (event.getPreviousServer() == null) {
            // 首次连上代理（或重新连上）：只把"队长离线"计时清零，不做自动集合
            plugin.getPartyManager().onReconnect(player);
            return;
        }
        plugin.getPartyManager().onLeaderServerChange(player, serverName);
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        plugin.getPartyManager().onDisconnect(event.getPlayer());
    }
}
