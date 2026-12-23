package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.match.ServerStats;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * /hub [大厅号] 回大厅。
 *
 * - 有编号参数 → 跳到 config.yml hubs 节里对应编号的大厅；**编号不存在、或该大厅没注册／已离线时不传送，只提示玩家**
 * - 无参数 → 自动挑一个"在线且人数最少"的大厅（从 hubs 配置里选）
 *
 * 命令本体：玩家直接输入 /hub
 * 兜底路径：大厅 Paper 端注册同名命令时通过插件消息转发到代理
 * 被踢自动回 hub：KickHandler 复用 pickBestHub() 逻辑
 */
public class HubCommand implements SimpleCommand {

    /** 面向玩家的通用失败提示：不暴露 config.yml / velocity.toml 等内部细节，具体原因只写代理控制台 */
    private static final String GENERIC_FAIL = "§c该功能暂时不可用，请联系管理员。";

    /** 玩家已经在大厅、且没有别的大厅可用时的提示 */
    private static final String ONLY_CURRENT_HUB = "§b澜屿»§f当前只有你所在的大厅可用，请稍后再试......";

    private final VelocityEssentials plugin;

    /** 正在切服的玩家：快速重复输入 /hub 时直接忽略，避免 Velocity 抛"正在连接中" */
    private final java.util.Set<UUID> switching = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public HubCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            source.sendMessage(msg("§b澜屿»§c该命令只能由玩家使用。"));
            return;
        }
        executeFor(player, String.join(" ", invocation.arguments()).trim());
    }

    /**
     * 以玩家身份执行一次 /hub（命令本体 + 桥接转发 + 被踢回 hub 共用）。
     *
     * @param number 大厅编号（空字符串/null → 自动挑最少人数）
     */
    public void executeFor(Player player, String number) {
        // 快速重复输入 /hub：上一次切服还没结束，直接忽略（否则 Velocity 会报"正在连接"，
        // 玩家看到的却是"功能暂时不可用"）
        if (switching.contains(player.getUniqueId())) {
            return;
        }

        String currentName = player.getCurrentServer()
                .map(s -> s.getServerInfo().getName())
                .orElse(null);
        String targetName;

        if (number != null && !number.isBlank()) {
            // 有指定编号 → 解析
            targetName = plugin.getConfig().resolveHub(number);
            if (targetName == null) {
                // 配置细节只写控制台，玩家侧统一给通用提示
                plugin.getLogger().warn("玩家 {} 请求大厅编号「{}」失败：config.yml 的 hubs 里没有这一项（现有编号 {}）",
                        player.getUsername(), number, plugin.getConfig().getHubs().keySet());
                player.sendMessage(msg(GENERIC_FAIL));
                return;
            }
        } else {
            // 无参数 → 自动挑最少人数的（排除玩家当前所在的大厅，避免原地重连）
            targetName = pickBestHub(currentName);
            if (targetName == null) {
                plugin.getLogger().warn("玩家 {} 请求回大厅失败：没有可用的大厅"
                                + "（hubs 编号 {} 全部离线或已满，已排除 {}）",
                        player.getUsername(), plugin.getConfig().getHubs().keySet(), currentName);
                player.sendMessage(msg(isInHub(currentName) ? ONLY_CURRENT_HUB : GENERIC_FAIL));
                return;
            }
        }

        // 目标就是当前所在的大厅（例如带编号指定了自己那台）：换另一台；没有另一台就提示
        if (targetName.equalsIgnoreCase(currentName)) {
            String other = pickBestHub(currentName);
            if (other == null) {
                player.sendMessage(msg(ONLY_CURRENT_HUB));
                return;
            }
            targetName = other;
        }

        connectPlayer(player, targetName);
    }

    /** 当前所在服务器是否属于配置里的大厅 */
    private boolean isInHub(String serverName) {
        if (serverName == null) {
            return false;
        }
        return plugin.getConfig().getHubs().values().stream()
                .anyMatch(hub -> hub.equalsIgnoreCase(serverName));
    }

    /**
     * 从 hubs 配置里挑一个"在线且人数最少"的大厅服务器。
     *
     * <p><b>已知离线的大厅会被跳过</b>：velocity.toml 里注册了 lobby2 但没启动它时，
     * 它的人数永远是 0，会被"挑人数最少"的规则选中，玩家一进去就掉线。
     * 缓存尚未建立（代理刚启动）时不算离线，此时保持宽松。
     *
     * @param excludeServerName 需要排除的服务器名（玩家当前所在的服、或刚把玩家踢出来的服）；不需要排除时传 null
     * @return Velocity 服务器名；没有可用候选时返回 null
     */
    public String pickBestHub(String excludeServerName) {
        Map<String, String> hubs = plugin.getConfig().getHubs();
        if (hubs.isEmpty()) {
            return null;
        }

        ServerStats stats = plugin.getServerStats();
        Optional<String> best = Optional.empty();
        int bestOnline = Integer.MAX_VALUE;

        for (String serverName : hubs.values()) {
            // 排除指定服务器（避免"原地重连"或"回到刚把你踢出来的那台服"）
            if (excludeServerName != null
                    && excludeServerName.equalsIgnoreCase(serverName)) {
                continue;
            }
            // 必须在 Velocity 里注册
            Optional<RegisteredServer> registered = plugin.getServer().getServer(serverName);
            if (registered.isEmpty()) {
                continue;
            }
            // 已知离线（上次 ping 没通）→ 跳过。否则它 0 人的假象会被当成"最空的大厅"
            if (stats.isKnownOffline(serverName)) {
                continue;
            }
            // 在线人数（ping 缓存优先，未知时回退代理内存计数；永不返回负数）
            int online = stats.getOnline(serverName);
            if (online < bestOnline) {
                bestOnline = online;
                best = Optional.of(serverName);
            }
        }

        return best.orElse(null);
    }

    /** 把玩家连到指定 Velocity 服务器（标记跨服白名单） */
    public void connectPlayer(Player player, String targetName) {
        // 先校验可用性：注册了但没启动的大厅，直接连会掉线（玩家看到"连接已丢失"），
        // 所以这里先给一句能看懂的提示，而不是让他掉线后再由被踢逻辑兜底
        String problem = describeHubProblem(targetName);
        if (problem != null) {
            plugin.getLogger().warn("玩家 {} 请求前往大厅 {} 失败：{}",
                    player.getUsername(), targetName, problem);
            player.sendMessage(msg(GENERIC_FAIL));
            return;
        }

        UUID uuid = player.getUniqueId();
        // 防止并发切服（快速连按 /hub）：Velocity 同一时间只允许一个连接请求
        if (!switching.add(uuid)) {
            return;
        }
        plugin.getMatchManager().markAllowTransfer(uuid);

        try {
            player.createConnectionRequest(plugin.getServer().getServer(targetName).orElseThrow())
                    .connectWithIndication()
                    .whenComplete((ok, error) -> {
                        switching.remove(uuid);
                        plugin.getMatchManager().unmarkAllowTransfer(uuid);
                        if (error != null || !Boolean.TRUE.equals(ok)) {
                            plugin.getLogger().warn("玩家 {} 前往大厅 {} 的连接被拒：{}",
                                    player.getUsername(), targetName,
                                    error == null ? "服务端拒绝（可能已满或未启动）" : String.valueOf(error));
                            player.sendMessage(msg(GENERIC_FAIL));
                        }
                    });
        } catch (IllegalStateException alreadyConnecting) {
            // 玩家恰好在被别的流程切服：静默放弃本次 /hub，不报"功能不可用"
            switching.remove(uuid);
            plugin.getMatchManager().unmarkAllowTransfer(uuid);
            plugin.getLogger().info("玩家 {} 正在切服，忽略本次 /hub", player.getUsername());
        }
    }

    /**
     * 校验某个大厅是否可以传送。
     *
     * @param serverName Velocity 服务器名
     * @return null 表示可用；否则返回不可用的原因（可直接接在提示语后面）
     */
    private String describeHubProblem(String serverName) {
        if (plugin.getServer().getServer(serverName).isEmpty()) {
            return "不存在的服务器：§fvelocity.toml 里没有注册这台服务器";
        }
        // 判定"确实没在跑"需要两个证据同时成立：ping 没通 + 代理内存里也没人。
        // 只看 ping 的话，一次偶发的网络抖动就会把正常在线的大厅判成离线；
        // 反过来若代理这边还有人连着，就说明它活着，不该拦。
        ServerStats stats = plugin.getServerStats();
        if (stats.isKnownOffline(serverName) && stats.getOnline(serverName) <= 0) {
            return "当前不可用（离线）：§f服务器未启动或无法连接，请稍后重试";
        }
        return null;
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return plugin.getConfig().getHubs().keySet().stream()
                .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                .toList();
    }

    private net.kyori.adventure.text.Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
