package com.bladehonor.ve.match;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.bridge.BindBridge;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.party.Party;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 匹配核心逻辑：选服 → 发标题 → （可选）查 bind 决定走正常池还是黑屋池 → 延迟连接 → 失败提示
 */
public class MatchManager {

    private final VelocityEssentials plugin;

    /** 正在匹配中的玩家，防止重复排队 */
    private final Set<UUID> matching =
            Collections.newSetFromMap(new ConcurrentHashMap<UUID, Boolean>());
    /** 匹配流程自己发起的跨服白名单，供 ServerGuardListener 放行 */
    private final Set<UUID> allowTransfer =
            Collections.newSetFromMap(new ConcurrentHashMap<UUID, Boolean>());

    public MatchManager(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /**
     * 处理一次匹配请求
     *
     * @param player  发起匹配的玩家
     * @param rawMode 玩法名称（大小写不限）
     */
    public void requestMatch(Player player, String rawMode) {
        requestMatch(player, rawMode, false);
    }

    /**
     * 处理一次匹配请求
     *
     * @param player        发起匹配的玩家
     * @param rawMode       玩法名称（大小写不限）
     * @param forceBlackroom 是否强制只匹配黑屋池（{@code /pp <玩法> blackroom}）
     */
    public void requestMatch(Player player, String rawMode, boolean forceBlackroom) {
        VEConfig cfg = plugin.getConfig();
        String mode = rawMode == null ? "" : rawMode.trim();

        // 无参数：列出全部玩法
        if (mode.isEmpty()) {
            player.sendMessage(msg(cfg.getMessage("mode-list",
                    "modes", String.join("、", cfg.getModeNames()))));
            return;
        }

        VEConfig.Mode modeConf = cfg.getMode(mode);
        if (modeConf == null) {
            player.sendMessage(msg(cfg.getMessage("mode-not-found", "mode", mode)));
            plugin.getLogger().warn("玩家 {} 请求匹配「{}」失败：config.yml 的 modes 里没有这个玩法（现有玩法：{}）",
                    player.getUsername(), mode, cfg.getModeNames());
            return;
        }

        // 平台可用性校验：分开匹配时，该玩法必须为当前玩家的平台配置了服务器
        boolean bedrock = isBedrockPlayer(plugin, player);
        UUID uuid = player.getUniqueId();
        Map<String, Integer> pool;
        if (forceBlackroom) {
            // 强制黑屋：只认黑屋池，配置里没有黑屋服就直接拒绝（不回退正常池）
            pool = blackPoolOrEmpty(modeConf, uuid, bedrock);
            if (pool.isEmpty()) {
                player.sendMessage(msg(cfg.getMessage(bedrock
                        ? "mode-unsupported-bedrock" : "mode-unsupported-java")));
                plugin.getLogger().warn("玩家 {} 请求黑屋匹配「{}」失败：该玩法没有为{}配置黑屋服务器",
                        player.getUsername(), mode, bedrock ? "基岩版" : "Java");
                return;
            }
        } else {
            pool = selectPool(modeConf, uuid, bedrock);
            if (pool == null) {
                player.sendMessage(msg(cfg.getMessage(bedrock
                        ? "mode-unsupported-bedrock" : "mode-unsupported-java")));
                plugin.getLogger().warn("玩家 {}（{}）请求匹配「{}」失败：该玩法没有为{}配置服务器",
                        player.getUsername(), bedrock ? "基岩版" : "Java", mode,
                        bedrock ? "基岩版" : "Java");
                return;
            }
        }

        // 已经在目标玩法的服务器里了：没必要再"匹配"一次（否则会因本服满员/无空位而报
        // "没有空闲房间"，让玩家误以为出错了）。直接告诉他已经在玩这个玩法了。
        String current = player.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName())
                .orElse(null);
        if (current != null && modeConf.containsServer(current)) {
            plugin.getLogger().info("玩家 {} 已在玩法「{}」的服务器 {} 内，跳过匹配",
                    player.getUsername(), mode, current);
            player.sendMessage(msg(cfg.getMessage("match-already-in-mode", "mode", mode)));
            return;
        }

        // 防重复排队
        if (!matching.add(uuid)) {
            player.sendMessage(msg(cfg.getMessage("already-matching")));
            plugin.getLogger().warn("玩家 {} 请求匹配「{}」被忽略：上一次匹配尚未结束（持续出现说明状态卡住，可让玩家重连）",
                    player.getUsername(), mode);
            return;
        }

        // 立即显示"正在匹配中"标题
        showTitle(player,
                cfg.getMessage("matching-title", "mode", mode),
                cfg.getMessage("matching-subtitle", "mode", mode));
        // 聊天栏同时提示一次：✔ 绿色、文字白色、玩法名黄色
        player.sendMessage(msg("§a✔§f正在为你匹配 §e" + mode + "§f......"));

        // 挑出"人数较多且未满"的候选服务器
        List<RegisteredServer> candidates = pickCandidates(pool);
        if (candidates.isEmpty()) {
            plugin.getLogger().warn("玩家 {} 请求匹配「{}」失败：候选池 {} 台服务器全部离线或已满 {}",
                    player.getUsername(), mode, pool.size(), pool.keySet());
            finishFail(player);
            return;
        }
        plugin.getLogger().info("玩家 {} 请求匹配「{}」：平台={}，候选 {} 台 {}",
                player.getUsername(), mode, bedrock ? "基岩版" : "Java", candidates.size(),
                candidates.stream().map(s -> s.getServerInfo().getName()).toList());

        // 指定 blackroom：直接进黑屋池（标题与聊天栏提示沿用普通匹配的样式）
        if (forceBlackroom) {
            plugin.getLogger().info("玩家 {} 指定黑屋匹配「{}」：候选 {} 台 {}",
                    player.getUsername(), mode, candidates.size(),
                    candidates.stream().map(s -> s.getServerInfo().getName()).toList());
            scheduleAttempt(player, candidates);
            return;
        }

        // blackroom 的来源有两个：
        // 1) 玩家自己 /pp settings blackroom on（持久化在个人设置里）
        // 2) 系统强制：未装模组 / HWID 黑名单 / 拒绝授权 / 注入命中（只在本会话内有效）
        // 两者都只进黑屋池，绝不回退正常池；但系统状态不会写成个人设置，重进后重新判定
        boolean blackroom = Boolean.TRUE.equals(plugin.getPlayerSettings().getBlackroom(uuid))
                || plugin.getHwidManager().isBlackroomForced(uuid);
        if (blackroom) {
            List<RegisteredServer> blackCandidates = pickCandidates(blackPoolOrEmpty(modeConf, uuid, bedrock));
            if (!blackCandidates.isEmpty()) {
                plugin.getLogger().info("玩家 {} 开启了黑屋匹配，转入玩法 {} 的黑屋池",
                        player.getUsername(), mode);
                scheduleAttempt(player, blackCandidates);
                return;
            }
            // 黑屋池为空或全满：玩家明确要求只进黑屋，就不回退正常池 ——
            // 直接按"没有空闲房间"处理，避免把他塞进一个他并不想去的房
            // （注意此时已在 matching 里，必须先释放，否则后续 /pp 会被当成重复匹配挡掉）
            matching.remove(uuid);
            plugin.getLogger().warn("玩家 {} 开启了黑屋匹配，但玩法「{}」的黑屋池为空或全满"
                    + "（java-black-servers={}，bedrock-black-servers={}）",
                    player.getUsername(), mode,
                    modeConf.getJavaBlackServers().keySet(),
                    modeConf.getBedrockBlackServers().keySet());
            chatNoRoom(player);
            showTitle(player, cfg.getMessage("failed-title"), cfg.getMessage("no-room-subtitle"));
            return;
        }

        // 玩法的匹配池里含有"需要认证才能加入"的服务器时：
        // 从 BindProvider 查询玩家的认证状态 —— 已认证走正常池，未认证转入黑屋池
        BindBridge bridge = plugin.getBindBridge();
        boolean needAuth = bridge != null && bridge.exists() && bridge.isEnabled()
                && poolContainsDenied(pool, bridge);
        if (!needAuth) {
            scheduleAttempt(player, candidates);
            return;
        }

        bridge.isBound(player).whenComplete((bound, ex) -> {
            if (ex != null) {
                plugin.getLogger().warn("绑定检查异常，按正常池匹配: {}", ex.getMessage());
                scheduleAttempt(player, candidates);
                return;
            }
            // 已认证 → 正常匹配
            if (Boolean.TRUE.equals(bound)) {
                scheduleAttempt(player, candidates);
                return;
            }
            // 未认证 → 切到本玩法的黑屋匹配池（同样分 Java / 基岩版）
            Map<String, Integer> blackPool = selectBlackPool(modeConf, uuid, bedrock);
            List<RegisteredServer> blackCandidates = blackPool == null
                    ? Collections.emptyList() : pickCandidates(blackPool);
            if (blackCandidates.isEmpty()) {
                // 未认证 + 黑屋池为空/全满（黑屋判定已交给 PP），
                // 若这里回退正常池，未认证玩家就会直接进正常服 —— 所以改为按"没有空闲房间"处理
                matching.remove(uuid);
                plugin.getLogger().warn("玩家 {} 未认证，且玩法「{}」的黑屋池为空或全满"
                        + "（java-black-servers={}，bedrock-black-servers={}），已拒绝",
                        player.getUsername(), mode,
                        modeConf.getJavaBlackServers().keySet(),
                        modeConf.getBedrockBlackServers().keySet());
                chatNoRoom(player);
                showTitle(player, cfg.getMessage("failed-title"),
                        cfg.getMessage("no-room-subtitle"));
                return;
            }
            plugin.getLogger().info("玩家 {} 未认证，转入玩法 {} 的黑屋匹配池",
                    player.getUsername(), mode);
            scheduleAttempt(player, blackCandidates);
        });
    }

    /** 匹配池中是否存在任意一台"需要认证才能加入"的服务器 */
    private boolean poolContainsDenied(Map<String, Integer> pool, BindBridge bridge) {
        for (String name : pool.keySet()) {
            if (bridge.isDeniedServer(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 选择黑屋匹配池（给未认证玩家、以及开了 {@code /pp settings blackroom on} 的玩家用）：
     * - 队伍的平台设置优先（混合队伍强制合并两个黑屋池）
     * - 其次遵循 Java / 基岩版分开策略（受 /pp settings k 影响）
     * - 该平台未配置黑屋服务器时返回 null
     */
    private Map<String, Integer> selectBlackPool(VEConfig.Mode mode, UUID uuid, boolean bedrock) {
        LinkedHashMap<String, Integer> javaBlack = mode.getJavaBlackServers();
        LinkedHashMap<String, Integer> bedrockBlack = mode.getBedrockBlackServers();
        if (javaBlack.isEmpty() && bedrockBlack.isEmpty()) {
            return null;
        }

        Party party = plugin.getPartyManager().getParty(uuid);
        if (party != null) {
            Map<String, Integer> byPolicy = poolByPolicy(javaBlack, bedrockBlack, party.getJoinPolicy());
            if (byPolicy != null) {
                return byPolicy;
            }
        }

        Boolean override = plugin.getPlayerSettings().get(uuid);
        boolean separate = override != null ? override : plugin.getConfig().isSeparatePools();
        if (!separate) {
            LinkedHashMap<String, Integer> merged = new LinkedHashMap<>(javaBlack);
            merged.putAll(bedrockBlack);
            return merged.isEmpty() ? null : merged;
        }
        if (bedrock) {
            return bedrockBlack.isEmpty() ? null : bedrockBlack;
        }
        return javaBlack.isEmpty() ? null : javaBlack;
    }

    /** 黑屋池；该玩法未配置时返回空 Map，便于直接交给 {@link #pickCandidates} 得到空候选 */
    private Map<String, Integer> blackPoolOrEmpty(VEConfig.Mode mode, UUID uuid, boolean bedrock) {
        Map<String, Integer> blackPool = selectBlackPool(mode, uuid, bedrock);
        return blackPool == null ? Collections.emptyMap() : blackPool;
    }

    /** 延迟后开始尝试连接 */
    private void scheduleAttempt(Player player, List<RegisteredServer> candidates) {
        VEConfig cfg = plugin.getConfig();
        plugin.getServer().getScheduler()
                .buildTask(plugin, () -> attempt(player, candidates, 0))
                .delay(cfg.getMatchDelayMs(), TimeUnit.MILLISECONDS)
                .schedule();
    }

    /**
     * 选择匹配池：
     * - 玩家在队伍里时：队伍的平台设置优先 —— 混合队伍强制合并两个池（即使全局/个人开了分开匹配）
     * - 否则：玩家关闭"跨服匹配池"（k off）时两个池合并共用；开启时（默认）只用自己的平台的池
     * - 队伍要求的那个池为空时退回默认规则，避免整队因为一个设置而完全无法匹配
     *
     * @return null 表示该玩法没有为当前平台配置服务器
     */
    private Map<String, Integer> selectPool(VEConfig.Mode mode, UUID uuid, boolean bedrock) {
        LinkedHashMap<String, Integer> javaPool = mode.getJavaServers();
        LinkedHashMap<String, Integer> bedrockPool = mode.getBedrockServers();

        Party party = plugin.getPartyManager().getParty(uuid);
        if (party != null) {
            Map<String, Integer> byPolicy = poolByPolicy(javaPool, bedrockPool, party.getJoinPolicy());
            if (byPolicy != null) {
                return byPolicy;
            }
        }

        Boolean override = plugin.getPlayerSettings().get(uuid);
        boolean separate = override != null ? override : plugin.getConfig().isSeparatePools();
        if (!separate) {
            LinkedHashMap<String, Integer> merged = new LinkedHashMap<>(javaPool);
            merged.putAll(bedrockPool);
            return merged;
        }
        if (bedrock) {
            return bedrockPool.isEmpty() ? null : bedrockPool;
        }
        return javaPool.isEmpty() ? null : javaPool;
    }

    /**
     * 按队伍的平台设置从 Java 池 / 基岩版池里挑一个：
     * MIXED 合并两个池，JAVA / BEDROCK 只用各自的池。
     *
     * @return null 表示该策略对应的池是空的（调用方应退回默认规则）
     */
    private Map<String, Integer> poolByPolicy(Map<String, Integer> javaPool,
                                              Map<String, Integer> bedrockPool,
                                              Party.JoinPolicy policy) {
        return switch (policy) {
            case MIXED -> {
                LinkedHashMap<String, Integer> merged = new LinkedHashMap<>(javaPool);
                merged.putAll(bedrockPool);
                yield merged.isEmpty() ? null : merged;
            }
            case JAVA -> javaPool.isEmpty() ? null : javaPool;
            case BEDROCK -> bedrockPool.isEmpty() ? null : bedrockPool;
        };
    }

    /** 判定基岩版（Floodgate）玩家：UUID 高位为 0，或玩家名带 Floodgate 前缀 */
    public static boolean isBedrockPlayer(VelocityEssentials plugin, Player player) {
        if (player.getUniqueId().getMostSignificantBits() == 0L) {
            return true;
        }
        String prefix = plugin.getConfig().getBedrockUsernamePrefix();
        return !prefix.isEmpty() && player.getUsername().startsWith(prefix);
    }

    /**
     * 选出可用候选服务器：
     * - 在线人数优先取 ping 结果（子服真实人数），ping 不到时回退代理内存计数
     * - 人数上限：config.yml 里配置了则覆盖 ping 上报值，未配置则用 ping 上报值，
     *   都拿不到时视为不限人数
     * - 结果按在线人数降序，让玩家尽量集中
     */
    private List<RegisteredServer> pickCandidates(Map<String, Integer> servers) {
        ServerStats stats = plugin.getServerStats();
        List<Candidate> candidates = new ArrayList<>();

        for (Map.Entry<String, Integer> entry : servers.entrySet()) {
            String name = entry.getKey();
            Optional<RegisteredServer> registered = plugin.getServer().getServer(name);
            if (registered.isEmpty()) {
                continue;
            }
            RegisteredServer server = registered.get();

            // getOnline() 永不返回 -1（缓存 miss 时内部已回退代理内存计数）
            int online = stats.getOnline(name);
            int max = ServerStats.resolveMax(entry.getValue(), stats.getMax(name));
            if (online < max) {
                candidates.add(new Candidate(server, online));
            }
        }

        candidates.sort(Comparator.comparingInt((Candidate c) -> c.online()).reversed());
        List<RegisteredServer> result = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) {
            result.add(candidate.server());
        }
        return result;
    }

    /** 候选服务器及其在线人数 */
    private record Candidate(RegisteredServer server, int online) {
    }

    /** 依次尝试连接候选服务器，全部失败则提示匹配失败 */
    private void attempt(Player player, List<RegisteredServer> candidates, int index) {
        if (index >= candidates.size()) {
            finishFail(player);
            return;
        }
        RegisteredServer target = candidates.get(index);
        plugin.getLogger().info("玩家 {} 匹配尝试第 {}/{} 台：{}",
                player.getUsername(), index + 1, candidates.size(),
                target.getServerInfo().getName());

        // 标记白名单，让跨服守卫放行本次连接
        allowTransfer.add(player.getUniqueId());
        player.createConnectionRequest(target).connectWithIndication()
                .whenComplete((result, error) -> {
                    boolean ok = error == null && Boolean.TRUE.equals(result);
                    if (ok) {
                        allowTransfer.remove(player.getUniqueId());
                        matching.remove(player.getUniqueId());
                    } else {
                        // 该服不可用，继续尝试下一个
                        plugin.getLogger().warn("玩家 {} 连接 {} 失败（{}），继续尝试下一台",
                                player.getUsername(), target.getServerInfo().getName(),
                                error == null ? "服务端拒绝，可能已满或未启动" : String.valueOf(error));
                        attempt(player, candidates, index + 1);
                    }
                });
    }

    /** 匹配失败：清理状态并发送失败提示（标题 + 聊天栏，避免玩家只看到一闪而过的标题） */
    private void finishFail(Player player) {
        matching.remove(player.getUniqueId());
        allowTransfer.remove(player.getUniqueId());
        VEConfig cfg = plugin.getConfig();
        plugin.getLogger().warn("玩家 {} 匹配失败：没有可用房间", player.getUsername());
        chatNoRoom(player);
        showTitle(player, cfg.getMessage("failed-title"), cfg.getMessage("no-room-subtitle"));
    }

    /** 聊天栏失败提示：✖ 深红色、文字浅红色（省略号保留） */
    private void chatNoRoom(Player player) {
        player.sendMessage(msg("§4✖§c没有可用的房间，请稍后再试......"));
    }

    private void showTitle(Player player, String title, String subtitle) {
        VEConfig cfg = plugin.getConfig();
        player.showTitle(Title.title(
                msg(title),
                msg(subtitle),
                Title.Times.times(
                        Duration.ofMillis(cfg.getTitleFadeIn()),
                        Duration.ofMillis(cfg.getTitleStay()),
                        Duration.ofMillis(cfg.getTitleFadeOut()))));
    }

    /** 玩家掉线时清理匹配/白名单状态 */
    public void cleanup(UUID uuid) {
        matching.remove(uuid);
        allowTransfer.remove(uuid);
    }

    /** 该玩家当前是否处于匹配流程发起的跨服白名单中 */
    public boolean isAllowedTransfer(UUID uuid) {
        return allowTransfer.contains(uuid);
    }

    /** 手动标记跨服白名单（供 /go 等直接传送命令使用） */
    public void markAllowTransfer(UUID uuid) {
        allowTransfer.add(uuid);
    }

    /** 移除跨服白名单标记 */
    public void unmarkAllowTransfer(UUID uuid) {
        allowTransfer.remove(uuid);
    }

    private Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
