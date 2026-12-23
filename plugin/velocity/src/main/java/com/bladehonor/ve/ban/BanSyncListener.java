package com.bladehonor.ve.ban;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 把封禁信息从代理推送给子服（{@code ve:ban} 通道）。
 *
 * <p>两个触发点：
 * <ul>
 *   <li>玩家连上任意子服后（{@link ServerPostConnectEvent}）：主动推一次，
 *       这样 ban 服（小黑屋）一进来就能在计分板/标题里显示封禁详情；</li>
 *   <li>子服主动查询（玩家刚 join、变量还没数据时）：收到 {@code query} 立即回一份。</li>
 * </ul>
 *
 * <p>负载格式（UTF 指 {@code DataOutputStream.writeUTF}）：
 * <pre>
 * 代理 -> 子服: "data" + uuid + exists + id + reason + operator + operatorUuid
 *                + time + until + ipban + scope
 * 子服 -> 代理: "query" + uuid
 * </pre>
 */
public class BanSyncListener {

    /** 与 Paper 端 VEBridgePlugin.BAN_CHANNEL 保持一致 */
    public static final MinecraftChannelIdentifier BAN_CHANNEL = VelocityEssentials.BAN_CHANNEL;

    private final VelocityEssentials plugin;
    private final BanStore store;

    /** 今日封禁人数（-1 = 还没查到；0 是合法值） */
    private volatile int todayCount = -1;
    /** 今日封禁人数的刷新任务（每 30 秒查一次） */
    private com.velocitypowered.api.scheduler.ScheduledTask todayTask;

    public BanSyncListener(VelocityEssentials plugin, BanStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    /** 启动"今日封禁人数"的定时刷新：查 LiteBans 后推给所有子服，并供代理公告使用 */
    public void startTodayCounter() {
        if (!store.isEnabled()) {
            return;
        }
        todayTask = plugin.getServer().getScheduler()
                .buildTask(plugin, this::refreshToday)
                .delay(3, TimeUnit.SECONDS)
                .repeat(30, TimeUnit.SECONDS)
                .schedule();
    }

    /** 今日封禁人数（尚未查到或未启用时为 0） */
    public int todayCount() {
        return Math.max(0, todayCount);
    }

    /** 把公告 / MOTD 里的 %ban_today%（或 &lt;ban_today&gt;）替换成今日封禁人数 */
    public String replaceTodayPlaceholder(String text) {
        if (text == null) {
            return null;
        }
        String value = String.valueOf(todayCount());
        return text.replace("%ban_today%", value).replace("<ban_today>", value);
    }

    private void refreshToday() {
        store.todayBans().thenAccept(count -> {
            if (count < 0) {
                return;   // 查询失败：保留上一次的值
            }
            todayCount = count;
            broadcastToday(count);
        });
    }

    /** 把今日封禁人数推给所有子服（子服 PAPI 的 %ban_today% 读这份缓存） */
    private void broadcastToday(int count) {
        byte[] payload = todayPayload(count);
        for (var server : plugin.getServer().getAllServers()) {
            server.sendPluginMessage(BAN_CHANNEL, payload);
        }
    }

    private byte[] todayPayload() {
        return todayPayload(todayCount());
    }

    private byte[] todayPayload(int count) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF("today");
            out.writeInt(count);
            out.flush();
            return buffer.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    /** 只发给某个玩家当前所在子服 */
    private void sendTo(Player player, byte[] payload) {
        if (payload.length == 0) {
            return;
        }
        player.getCurrentServer().ifPresent(conn -> conn.sendPluginMessage(BAN_CHANNEL, payload));
    }

    /** 玩家连上子服 → 延迟 1 秒主动推送一次封禁信息（仅小黑屋） */
    @Subscribe(order = PostOrder.LAST)
    public void onServerPostConnect(ServerPostConnectEvent event) {
        if (!store.isEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (!isBanServer(player)) {
            return;
        }
        // ServerPostConnect 发生时子服侧玩家往往还没进入 PLAY 状态，
        // 此时推过去的插件消息会被子服丢弃（子服自己进服 1 tick 后也会主动查询，
        // 这里延迟 1 秒只是兜底再推一次）。
        plugin.getServer().getScheduler()
                .buildTask(plugin, () -> {
                    if (player.isActive() && isBanServer(player)) {
                        push(player);
                    }
                })
                .delay(1, TimeUnit.SECONDS)
                .schedule();
    }

    /** 子服发来的查询请求 */
    @Subscribe(order = PostOrder.NORMAL)
    public void onPluginMessage(PluginMessageEvent event) {
        if (!event.getIdentifier().equals(BAN_CHANNEL)) {
            return;
        }
        // 只接受子服 -> 代理方向，避免代理自己推出去的消息被再次处理
        if (!(event.getSource() instanceof ServerConnection)) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        if (!store.isEnabled() || !(event.getTarget() instanceof Player player)) {
            plugin.getLogger().warn("收到 ve:ban 消息，但目标不是玩家或封禁查询未启用（target={}）",
                    event.getTarget());
            return;
        }
        // 只有小黑屋（配置里的 ban-redirect.server）才需要封禁信息，其他子服一律不理
        if (!isBanServer(player)) {
            return;
        }

        try (DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(event.getData()))) {
            String action = in.readUTF();
            if (!"query".equals(action)) {
                return;
            }
            UUID uuid = UUID.fromString(in.readUTF());
            plugin.getLogger().info("收到封禁信息查询（{}）：{}", player.getUsername(), uuid);
            // 用消息里的 UUID 查（可能是本人，也可能不是），推送仍发给发送者所在服
            publish(player, uuid);
            // 顺手补一份今日封禁人数，避免子服刚启动还没等到定时刷新
            if (todayCount >= 0) {
                sendTo(player, todayPayload());
            }
        } catch (IOException | IllegalArgumentException e) {
            plugin.getLogger().warn("解析 ve:ban 查询请求失败：{}", e.toString());
        }
    }

    // -------------------------------------------------------------- 内部

    /** 查库后把结果推给玩家当前所在的子服 */
    private void push(Player player) {
        publish(player, player.getUniqueId());
    }

    /**
     * 异步查库 → 回到代理调度线程再推送（查库完成在 {@code PPBanStore} 线程上）。
     *
     * <p>推送刻意走 {@code ServerConnection#sendPluginMessage}：
     * Velocity 4 的 {@code Player#sendPluginMessage} 是发给客户端的方向，
     * 用它推给子服会被客户端当作未知 payload 直接丢弃（表现为子服收不到、{@code %ban_xxx%} 全空）。
     */
    private void publish(Player player, UUID uuid) {
        store.lookup(uuid, ipOf(player)).whenComplete((info, error) -> {
            if (error != null) {
                plugin.getLogger().warn("查询封禁信息失败（{}）：{}", player.getUsername(), error.toString());
                return;
            }
            plugin.getLogger().info("封禁信息推送（{}）：{}", player.getUsername(),
                    info == null ? "无生效封禁" : "banid=" + info.id() + "，原因=" + info.reason());
            plugin.getServer().getScheduler()
                    .buildTask(plugin, () -> send(player, uuid, info))
                    .schedule();
        });
    }

    private void send(Player player, UUID uuid, BanStore.BanInfo info) {
        Optional<ServerConnection> connection = player.getCurrentServer();
        if (connection.isEmpty()) {
            plugin.getLogger().warn("封禁信息无法推送给 {}：玩家已不在任何子服", player.getUsername());
            return;   // 已经断线 / 还在切换，推不了也没意义
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF("data");
            out.writeUTF(uuid.toString());
            out.writeBoolean(info != null);
            if (info != null) {
                out.writeLong(info.id());
                out.writeUTF(nullSafe(info.reason()));
                out.writeUTF(nullSafe(info.operatorName()));
                out.writeUTF(nullSafe(info.operatorUuid()));
                out.writeLong(info.time());
                out.writeLong(info.until());
                out.writeBoolean(info.ipban());
                out.writeUTF(nullSafe(info.scope()));
            }
            out.flush();
            // 必须走 ServerConnection 才能发到子服：
            // Player#sendPluginMessage 在 Velocity 4 里是"发给玩家（客户端）"，子服收不到。
            boolean ok = connection.get().sendPluginMessage(BAN_CHANNEL, buffer.toByteArray());
            plugin.getLogger().info("已把封禁信息推送到 {} 所在的子服 {}（结果: {}）",
                    player.getUsername(), connection.get().getServerInfo().getName(), ok);
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warn("推送封禁信息给 {} 失败：{}", player.getUsername(), e.toString());
        }
    }

    /**
     * 玩家当前是否就在配置的小黑屋里（{@code ban-redirect.server}）。
     * 封禁信息只往这一台服推，其他子服用不到 {@code %ban_xxx%}。
     */
    private boolean isBanServer(Player player) {
        String banServer = plugin.getConfig().getBanRedirectServer();
        if (banServer == null || banServer.isBlank()) {
            return false;
        }
        return player.getCurrentServer()
                .map(connection -> connection.getServerInfo().getName().equalsIgnoreCase(banServer))
                .orElse(false);
    }

    private static String ipOf(Player player) {
        if (player.getRemoteAddress() == null || player.getRemoteAddress().getAddress() == null) {
            return null;
        }
        return player.getRemoteAddress().getAddress().getHostAddress();
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }
}
