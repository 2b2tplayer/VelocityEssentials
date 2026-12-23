package com.bladehonor.ve.ban;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.command.GmCommand;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * IP 累计封禁自动联动。
 *
 * <p>只读轮询 LiteBans 的封禁表，按封禁记录里的 IP 在<b>内存</b>里各记一次；
 * 同一个 IP 累计达到配置的阈值（默认 10 次）后，自动以控制台身份下发
 * {@code /tempbanip <ip> 30d 不安全的账户}，下发成功后立即把该 IP 的计数清零
 * （之后由管理员在 LiteBans 里手动解封 IP）。
 *
 * <p>计数不落库、玩家进小黑屋也不算次数；代理重启后基线取当前最大封禁 id，
 * 历史封禁不会补算。
 */
public class IpBanTracker {

    /** 下发 IP 封禁的时长与理由 */
    public static final String DURATION = "30d";
    public static final String REASON = "不安全的账户";

    /** 轮询间隔（秒） */
    private static final long POLL_SECONDS = 10;
    /** 单次最多处理多少条新封禁，防止长时间停机后一次性拉爆 */
    private static final int PAGE_SIZE = 200;

    private final VelocityEssentials plugin;
    /** IP -> 累计次数（只存内存；触发后清零） */
    private final Map<String, Integer> counts = new ConcurrentHashMap<>();
    /** 已安排下发的 IP，避免同一次累计重复触发 */
    private final Set<String> pending = ConcurrentHashMap.newKeySet();
    /** 已处理到的最大封禁 id（内存基线） */
    private volatile long lastBanId = -1L;
    private volatile boolean started;

    public IpBanTracker(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 启动轮询（LiteBans 只读查询未启用时自动跳过） */
    public void start() {
        BanStore store = plugin.getBanStore();
        if (store == null || !store.isEnabled()) {
            plugin.getLogger().info("LiteBans 查询未启用，IP 累计封禁联动已关闭");
            return;
        }
        if (started) {
            return;
        }
        started = true;
        plugin.getServer().getScheduler()
                .buildTask(plugin, this::poll)
                .repeat(Duration.ofSeconds(POLL_SECONDS))
                .schedule();
        plugin.getLogger().info("IP 累计封禁联动已启动：同一 IP 累计封禁 {} 次后自动 /tempbanip",
                plugin.getConfig().getIpBanThreshold());
    }

    private void poll() {
        if (lastBanId < 0) {
            // 首次运行：以当前最大封禁 id 为基线，历史封禁不计入
            plugin.getBanStore().latestBanId().whenComplete((max, error) -> {
                if (error == null && max != null && max >= 0) {
                    lastBanId = max;
                    plugin.getLogger().info("IP 累计封禁联动已就绪，基线 ban id = {}", max);
                }
            });
            return;
        }
        long after = lastBanId;
        plugin.getBanStore().bansAfter(after, PAGE_SIZE).whenComplete((events, error) -> {
            if (error != null || events == null) {
                return;
            }
            int threshold = Math.max(1, plugin.getConfig().getIpBanThreshold());
            for (BanStore.BanEvent event : events) {
                if (event.id() > lastBanId) {
                    lastBanId = event.id();
                }
                String ip = event.ip();
                if (ip == null || ip.isBlank()) {
                    continue;
                }
                int count = counts.merge(ip.trim(), 1, Integer::sum);
                if (count >= threshold && pending.add(ip.trim())) {
                    String targetIp = ip.trim();
                    plugin.getServer().getScheduler()
                            .buildTask(plugin, () -> dispatch(targetIp, threshold))
                            .schedule();
                }
            }
        });
    }

    private void dispatch(String ip, int threshold) {
        RegisteredServer server = resolveTarget();
        if (server == null) {
            pending.remove(ip);
            plugin.getLogger().warn("IP {} 累计封禁达到 {} 次，但当前没有可执行 /tempbanip 的子服，稍后重试",
                    ip, threshold);
            return;
        }
        String command = "tempbanip " + ip + " " + DURATION + " " + REASON;
        GmCommand.dispatchConsolePunish(plugin, server, command);
        // 下发后立即清零，之后由管理员手动解封 IP
        counts.remove(ip);
        pending.remove(ip);
        plugin.getLogger().warn("IP {} 累计封禁达到 {} 次，已自动下发 /{}", ip, threshold, command);
    }

    /**
     * 找一个装了 LiteBans 的子服执行处罚：优先配置的登录服，
     * 退而求其次找任意有玩家、且不是小黑屋的子服。
     */
    private RegisteredServer resolveTarget() {
        RegisteredServer login = plugin.getServer()
                .getServer(plugin.getConfig().getBanRedirectLoginServer())
                .orElse(null);
        if (login != null) {
            return login;
        }
        String blackroom = plugin.getConfig().getBanRedirectServer();
        return plugin.getServer().getAllServers().stream()
                .filter(server -> !server.getPlayersConnected().isEmpty())
                .filter(server -> blackroom == null || blackroom.isBlank()
                        || !server.getServerInfo().getName().equalsIgnoreCase(blackroom))
                .findFirst()
                .orElse(null);
    }
}
