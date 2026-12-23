package com.bladehonor.ve.paper;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * 玩家进服时立即向代理请求一份最新快照。
 *
 * <p>背景：代理默认每 5s 才推送一次在线人数，且推送必须借助「子服上的玩家连接」投递。
 * 若大厅刚启动（或本服长期无人），缓存可能是空的，玩家进来后会先看到"离线"，
 * 直到下一个刷新周期才正确。此监听器让玩家自己的连接充当载体，
 * 进服瞬间就触发一次同步，把这段空白窗口压到毫秒级。
 */
public class JoinSyncListener implements Listener {

    private final VEBridgePlugin plugin;

    public JoinSyncListener(VEBridgePlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * 用 MONITOR 级别，确保在其他插件的进服逻辑之后执行；
     * 延迟 1 tick 发送，避免与登录阶段的连接初始化竞争。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        // 用 FoliaScheduler 而非 Bukkit.getScheduler()：Folia 系服务端上后者会抛
        // UnsupportedOperationException，必须把任务投递到该玩家实体所属的区域线程
        FoliaScheduler.runLaterFor(plugin, player, () -> {
            if (player.isOnline()) {
                plugin.requestSync(player);
            }
        }, 1L);
    }
}
