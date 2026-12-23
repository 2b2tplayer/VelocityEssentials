package com.bladehonor.ve.hwid;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.command.GmCommand;
import com.bladehonor.ve.config.ConsentConfig;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 客户端模组 / 硬件指纹（HWID）的核心逻辑。
 *
 * <ul>
 *   <li>客户端进服后上报 HWID → 记为"已装模组"，同时保存 UUID ↔ HWID；</li>
 *   <li>{@code hwid.mod-check-mode=3} 时，宽限期结束还没上报 → 踢出（提示见配置）；</li>
 *   <li>HWID 命中黑名单 → 拒绝进服、禁止执行绑定命令、禁止连接配置里列出的服务器；</li>
 *   <li>定时和 LiteBans 同步：有生效封禁 → 记 HWID；封禁解除 → 移除 HWID。</li>
 * </ul>
 */
public final class HwidManager {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();

    /** 被 HWID 封禁时的提示 */
    private static final String BANNED_MESSAGE = "&c你的设备（HWID）已被封禁，无法进入服务器。";

    /** 脱盒工具在握手 address 里追加的标记（与 exe 端保持一致） */
    private static final String BYPASS_MARKER = "\0LYBYPASS\0";

    private final VelocityEssentials plugin;
    private final HwidStore store;
    /** AuthMeVelocity 联动：只有确认已完成登录的玩家才会被自动封禁 */
    private final com.bladehonor.ve.hook.AuthMeHook authMe;

    /** UUID → 绑定记录 */
    private final Map<UUID, HwidStore.Link> links = new ConcurrentHashMap<>();
    /** 已上报过 HWID 的在线玩家（即"装了模组"） */
    private final Set<UUID> modded = ConcurrentHashMap.newKeySet();
    /** 窗口标题栏当前文案（由 title.yml 随机轮换，空串表示只显示「澜屿」） */
    private volatile String titleCurrent = "";
    /** 上一次轮换标题的时间戳 */
    private long titleLastRotateMillis = System.currentTimeMillis();
    /** HWID 黑名单（只由 LiteBans 下发的封禁同步产生） */
    private final Set<String> bannedHwids = ConcurrentHashMap.newKeySet();
    /** 手动解封后需要跳过同步的 HWID（避免 LiteBans 封禁仍在时下一轮同步又加回来） */
    private final Set<String> releasedHwids = ConcurrentHashMap.newKeySet();
    /** HWID 记录保留天数：到期自动清除，给玩家改过机会 */
    private static final int HWID_BAN_RETENTION_DAYS = 90;
    /** 上一次清理过期 HWID 的时间戳 */
    private long lastPurgeMillis = System.currentTimeMillis();
    /** 因封禁被强制进黑屋的玩家（解封后只回滚这些人的黑屋标记） */
    private final Set<UUID> banBlackroom = ConcurrentHashMap.newKeySet();
    /**
     * 环境命中打上的内存黑屋标记：只影响匹配池，仅本次会话有效。
     *
     * <p>与 {@link #banBlackroom} 完全独立：环境命中不写 HWID 黑名单，
     * 解封同步也不会碰到这里的标记。
     */
    private final Set<UUID> injectBlackroom = ConcurrentHashMap.newKeySet();
    /** 本次会话硬件指纹完全读取失败的玩家：不做兜底，直接限制黑屋 */
    private final Set<UUID> deviceUnreadable = ConcurrentHashMap.newKeySet();
    /** UUID → 上一次上报 HWID 时所在的子服（用来判断"已经切过服"） */
    private final Map<UUID, String> lastServer = new ConcurrentHashMap<>();
    /** UUID → 客户端模组版本（写同意记录时用） */
    private final Map<UUID, String> modVersions = new ConcurrentHashMap<>();
    /** 本次会话已弹过设备信息收集确认的玩家 */
    private final Set<UUID> consentAsked = ConcurrentHashMap.newKeySet();
    /** 已点「取消」的玩家：按黑名单处理，禁用绑定等命令 */
    private final Set<UUID> consentDenied = ConcurrentHashMap.newKeySet();
    /** 已同意过设备信息收集的玩家（持久化在 ve_hwid_consent，重启后不再弹窗） */
    private final Set<UUID> consented = ConcurrentHashMap.newKeySet();
    /** UUID → 本次会话的客户端环境快照（模组、DLL、进程、注入参数） */
    private final Map<UUID, HwidStore.Scan> scans = new ConcurrentHashMap<>();
    /** UUID → 上一次已提醒过的命中签名（避免同一结果反复刷屏） */
    private final Map<UUID, String> lastAlerts = new ConcurrentHashMap<>();
    /** UUID → 上一次已执行过自动封禁的命中签名（避免每 60s 扫描都重复发 ban 指令） */
    private final Map<UUID, String> lastBanAttempted = new ConcurrentHashMap<>();
    /** UUID → 本次登录下发的模组验证挑战（一次性随机数） */
    private final Map<UUID, String> authNonces = new ConcurrentHashMap<>();
    /** 已完成挑战应答校验的玩家：只有他们发来的 HWID / 环境快照才被采信 */
    private final Set<UUID> authVerified = ConcurrentHashMap.newKeySet();
    /** 验证通过前收到的 HWID 报文先缓存，验证一通过就补处理（避免时序不同导致数据丢失） */
    private final Map<UUID, PendingHwid> pendingHwid = new ConcurrentHashMap<>();
    /** 握手阶段发现来自脱盒工具的连接（远端地址 -> 发现时间） */
    private final Map<java.net.InetSocketAddress, Long> bypassPending = new ConcurrentHashMap<>();
    /** 本次会话通过脱盒工具进服的玩家 */
    private final Set<UUID> bypassClients = ConcurrentHashMap.newKeySet();
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    /** 环境快照读取等沿用既有存储；设备公钥单独一张表 */
    private final DeviceKeyStore deviceKeys;
    /** 本次代理会话有效的验证令牌（重启即失效） */
    private final SessionToken sessionTokens = new SessionToken();

    /** 验证通过前暂存的 HWID 报文内容 */
    private record PendingHwid(String hwid, String version, String mods, String dlls,
                               String processes, String agents, String flags) {
    }

    public HwidManager(VelocityEssentials plugin) {
        this.plugin = plugin;
        this.store = new HwidStore(plugin);
        this.deviceKeys = new DeviceKeyStore(plugin);
        this.authMe = new com.bladehonor.ve.hook.AuthMeHook(plugin.getServer());
    }

    /** 启动：建表、读缓存、起同步任务 */
    public void start() {
        if (!plugin.getConfig().isHwidEnabled()) {
            plugin.getLogger().info("HWID 功能已在配置中关闭");
            return;
        }
        store.initialize();
        deviceKeys.initialize();
        // HWID 记录只在本次会话内有效（退出即清除），所以不读取历史绑定，只载入黑名单
        bannedHwids.addAll(store.loadBans());
        // 超过 90 天的记录自动失效（给玩家悔改机会，不需要人工解封）
        purgeExpiredBans();
        // 同意记录是持久的：同意过的玩家之后不再弹 confirm
        consented.addAll(store.loadConsents());

        long syncSeconds = plugin.getConfig().getHwidSyncSeconds();
        if (syncSeconds > 0) {
            plugin.getServer().getScheduler()
                    .buildTask(plugin, this::syncBans)
                    .delay(Duration.ofSeconds(syncSeconds))
                    .repeat(Duration.ofSeconds(syncSeconds))
                    .schedule();
        }

        // 窗口标题栏：每 5 秒检查一次，到了 title.yml 里的 interval 就随机换一条推给在线模组玩家
        plugin.getServer().getScheduler()
                .buildTask(plugin, this::rotateTitle)
                .delay(Duration.ofSeconds(5))
                .repeat(Duration.ofSeconds(5))
                .schedule();

        // 玩家掉线时清掉本次会话的所有 HWID 状态（HWID 有效期仅限退出游戏前）
        plugin.getServer().getEventManager().register(plugin,
                com.velocitypowered.api.event.connection.DisconnectEvent.class,
                event -> {
                    UUID uuid = event.getPlayer().getUniqueId();
                    modded.remove(uuid);
                    links.remove(uuid);
                    lastServer.remove(uuid);
                    modVersions.remove(uuid);
                    consentAsked.remove(uuid);
                    consentDenied.remove(uuid);
                    deviceUnreadable.remove(uuid);
                    scans.remove(uuid);
                    lastAlerts.remove(uuid);
                    authNonces.remove(uuid);
                    authVerified.remove(uuid);
                    pendingHwid.remove(uuid);
                    bypassClients.remove(uuid);
                    sessionTokens.revoke(uuid);
                    // 系统强制的黑屋状态只在本会话有效：退出即清，
                    // 下次进服按 HWID 黑名单 / 模组上报情况重新判定，避免永久残留
                    banBlackroom.remove(uuid);
                    injectBlackroom.remove(uuid);
                });

        // 确认弹窗只在玩家进入大厅后推送：
        // ServerConnectedEvent 触发时客户端还处在「重新配置中」，此刻发载荷会把它卡死，
        // 所以延后 5 秒 —— 等配置阶段结束、玩家真正站在大厅里再发。
        plugin.getServer().getEventManager().register(plugin,
                com.velocitypowered.api.event.player.ServerConnectedEvent.class,
                event -> {
                    Player player = event.getPlayer();
                    // 客户端真正进入游戏（PLAY 阶段）才收得到 play 阶段的自定义报文：
                    // 登录事件里发的挑战会被丢掉，这里补发并重试几次，验证通过后自动停止
                    startAuth(player);
                    for (int seconds : new int[]{1, 2, 4, 7, 10}) {
                        plugin.getServer().getScheduler()
                                .buildTask(plugin, () -> {
                                    if (player.isActive()) {
                                        startAuth(player);
                                    }
                                })
                                .delay(Duration.ofSeconds(seconds))
                                .schedule();
                    }
                    String serverName = event.getServer().getServerInfo().getName();
                    // 更新日志 / 窗口标题不依赖 HWID 验证：一进子服就先推一次。
                    // 之前只在验证通过后的 applyHandshake 里推，玩家按 ESC 时日志还没到，面板是空的。
                    // 再补一次 1 秒后的推送，覆盖"报文在配置阶段被丢弃"的情况（客户端会重复设置，无害）。
                    pushUpdateLog(player);
                    pushTitle(player, titleCurrent);
                    plugin.getServer().getScheduler()
                            .buildTask(plugin, () -> {
                                if (player.isActive()) {
                                    pushUpdateLog(player);
                                }
                            })
                            .delay(Duration.ofSeconds(1))
                            .schedule();
                    if (!isLobbyServer(serverName)) {
                        return;
                    }
                    plugin.getServer().getScheduler()
                            .buildTask(plugin, () -> promptConsent(player))
                            .delay(Duration.ofSeconds(5))
                            .schedule();
                });
    }

    /** 服务器名是否算作大厅（lobby1 / lobby2 / lobby-pvp 等，按前缀匹配） */
    private static boolean isLobbyServer(String serverName) {
        return serverName != null && serverName.toLowerCase(java.util.Locale.ROOT).startsWith("lobby");
    }

    // ------------------------------------------------------------------
    // 进服校验
    // ------------------------------------------------------------------

    /** 玩家通过代理登录：没装模组的宽限期后踢出（可通过配置关闭） */
    public void onLogin(Player player) {
        var cfg = plugin.getConfig();
        if (!cfg.isHwidEnabled()) {
            return;
        }
        // 验证挑战不在这里发：此刻客户端还处在配置阶段，play 阶段的报文会被直接丢弃，
        // 统一在 ServerConnectedEvent（真正进入子服之后）下发并重试，见 start();
        // 1 = 不检测；2 / 3 才需要在宽限期后判定
        if (cfg.getHwidModCheckMode() <= 1) {
            return;
        }
        // 已经装了模组，或走脱盒且仍有权限：按正常玩家处理，不校验其它权限
        if (modded.contains(player.getUniqueId())
                || (bypassClients.contains(player.getUniqueId()) && hasBypassToolPermission(player))) {
            plugin.getLogger().info("玩家 {} 已装模组或走脱盒，跳过模组检查", player.getUsername());
            return;
        }
        plugin.getLogger().info("正在等待 {} 玩家上报 HWID（最多 {} 秒）",
                player.getUsername(), cfg.getHwidGraceSeconds());
        plugin.getServer().getScheduler()
                .buildTask(plugin, () -> checkModInstalled(player))
                .delay(Duration.ofSeconds(cfg.getHwidGraceSeconds()))
                .schedule();
    }

    /**
     * 握手阶段：看 server address 里有没有脱盒工具追加的标记。
     *
     * <p>标记格式：{@code 原地址 + \0LYBYPASS\0 + 密钥}，密钥与 exe 内置的一致，
     * 对不上就当普通连接处理（只记一条警告）。
     */
    public void onBypassHandshake(com.velocitypowered.api.proxy.InboundConnection connection) {
        var cfg = plugin.getConfig();
        if (!cfg.isHwidBypassToolEnabled()) {
            return;
        }
        String raw = connection.getRawVirtualHost().orElse("");
        int index = raw.indexOf(BYPASS_MARKER);
        if (index < 0) {
            return;
        }
        String token = raw.substring(index + BYPASS_MARKER.length()).trim();
        if (!token.equalsIgnoreCase(cfg.getHwidBypassToolToken())) {
            plugin.getLogger().warn("来自 {} 的连接带脱盒标记，但密钥不匹配，按普通连接处理",
                    connection.getRemoteAddress());
            return;
        }
        long now = System.currentTimeMillis();
        // 顺手清理 60 秒前没完成登录的记录，避免半路断开时堆积
        bypassPending.entrySet().removeIf(entry -> now - entry.getValue() > 60_000L);
        bypassPending.put(connection.getRemoteAddress(), now);
        plugin.getLogger().info("检测到脱盒工具连接：{}", connection.getRemoteAddress());
    }

    /**
     * 登录完成后校验脱盒工具的使用权限：没有权限直接踢出，提示"不要使用脱盒"。
     *
     * <p>权限只在登录后才有（ LuckPerms 在 LoginEvent 阶段才注入），
     * 所以握手阶段只记录，真正的判断放在这里。
     */
    public void onBypassLogin(Player player) {
        var cfg = plugin.getConfig();
        if (!cfg.isHwidBypassToolEnabled()) {
            return;
        }
        Long detectedAt = bypassPending.remove(player.getRemoteAddress());
        if (detectedAt == null || System.currentTimeMillis() - detectedAt > 60_000L) {
            return;
        }
        UUID uuid = player.getUniqueId();
        // 配置里统一关掉脱盒入口：谁都不许进（有权限的也一样）
        if (cfg.isHwidBypassToolDenyAll()) {
            plugin.getLogger().warn("玩家 {} 使用脱盒工具，但脱盒入口已关闭（deny-all），已踢出",
                    player.getUsername());
            player.disconnect(LEGACY.deserialize(cfg.getHwidBypassToolKickMessage()));
            return;
        }
        bypassClients.add(uuid);
        String permission = cfg.getHwidBypassToolPermission();
        if (!permission.isEmpty() && !player.hasPermission(permission)) {
            plugin.getLogger().warn("玩家 {} 使用脱盒工具但没有权限 {}，已踢出",
                    player.getUsername(), permission);
            bypassClients.remove(uuid);
            player.disconnect(LEGACY.deserialize(cfg.getHwidBypassToolKickMessage()));
            return;
        }
        plugin.getLogger().info("玩家 {} 通过脱盒工具进服（权限校验通过）", player.getUsername());
    }

    /**
     * 模组校验：
     * <ol>
     *   <li>装了模组 / 走脱盒 → 正常放行，不校验权限；</li>
     *   <li>都没有 → 校验权限（受模组检测等级、脱盒开关约束）：</li>
     *   <li>没权限 → 等级 3 踢出；等级 2 静默限到黑屋匹配池。</li>
     * </ol>
     */
    private void checkModInstalled(Player player) {
        if (!player.isActive()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        var cfg = plugin.getConfig();
        int mode = cfg.getHwidModCheckMode();

        // ① 有模组或走脱盒：正常放行，不再校验权限
        if (modded.contains(uuid)) {
            plugin.getLogger().info("玩家 {} 已上报 HWID，跳过模组检查", player.getUsername());
            return;
        }
        if (bypassClients.contains(uuid)) {
            // 走脱盒仍然要校验权限：权限被撤销后立即踢出
            if (hasBypassToolPermission(player)) {
                plugin.getLogger().info("玩家 {} 通过脱盒工具进服（权限校验通过），跳过模组检查", player.getUsername());
                return;
            }
            plugin.getLogger().warn("玩家 {} 使用脱盒工具但没有权限 {}，已踢出",
                    player.getUsername(), cfg.getHwidBypassToolPermission());
            player.disconnect(LEGACY.deserialize(cfg.getHwidBypassToolKickMessage()));
            return;
        }
        // ② 检测等级 1：不做任何限制
        if (mode <= 1) {
            plugin.getLogger().info("玩家 {} 未上报 HWID，但检测等级为 1，放行", player.getUsername());
            return;
        }
        // 基岩版（Floodgate）客户端不可能装 Java 模组，永远等不到 HWID，不能踢
        if (isBedrock(player)) {
            plugin.getLogger().info("玩家 {} 是基岩版（Floodgate），跳过模组检查", player.getUsername());
            return;
        }
        // ③ 没有模组/脱盒：校验权限；等级 3 且脱盒开启时，权限也必须走脱盒
        String reason = modPermissionReason(player);
        boolean mustUseBypassTool = mode >= 3 && cfg.isHwidBypassToolEnabled();
        if (reason != null && !mustUseBypassTool) {
            plugin.getLogger().info("玩家 {} 未上报 HWID，但{}，放行", player.getUsername(), reason);
            return;
        }
        // ④ 没有可用权限：等级 3 踢出；等级 2 仍进黑屋匹配池
        if (mode >= 3) {
            plugin.getLogger().info("玩家 {} 未上报 HWID（未装模组 / 未走脱盒），已踢出", player.getUsername());
            player.disconnect(LEGACY.deserialize(cfg.getHwidKickMessage()));
            return;
        }
        plugin.getLogger().info("玩家 {} 未上报 HWID（未安装模组），限制为黑屋匹配", player.getUsername());
        banBlackroom.add(uuid);
    }

    /** 是否启用模组挑战应答（hwid.require-auth，默认开） */
    private boolean authRequired() {
        return plugin.getConfig().isHwidEnabled() && plugin.getConfig().isHwidRequireAuth();
    }

    /** 是否持有脱盒工具权限（permission 留空 = 不校验） */
    private boolean hasBypassToolPermission(Player player) {
        String permission = plugin.getConfig().getHwidBypassToolPermission();
        return permission.isEmpty() || player.hasPermission(permission);
    }

    /**
     * 下发模组验证挑战（通道 {@code velocityessentials:auth_req}）。
     *
     * <p>随机数一次性、每次登录重新生成：伪造者拿不到内置密钥算不出签名，
     * 抓包重放上一次的应答也会因为 nonce 不匹配而失败。
     *
     * <p>可以重复调用：已通过验证的直接跳过，未通过的复用同一个随机数重发。
     * 登录阶段（客户端还在配置阶段）发的报文会被客户端丢弃，所以进入子服后要再补几次。
     */
    public void startAuth(Player player) {
        if (!authRequired() || authVerified.contains(player.getUniqueId())) {
            return;
        }
        String value = authNonces.computeIfAbsent(player.getUniqueId(), key -> {
            byte[] raw = new byte[16];
            RANDOM.nextBytes(raw);
            StringBuilder nonce = new StringBuilder(32);
            for (byte b : raw) {
                nonce.append(Character.forDigit((b >> 4) & 0xF, 16));
                nonce.append(Character.forDigit(b & 0xF, 16));
            }
            return nonce.toString();
        });
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(40);
            DataOutputStream out = new DataOutputStream(buffer);
            writeUtf(out, value);
            out.flush();
            player.sendPluginMessage(VelocityEssentials.AUTH_CHANNEL, buffer.toByteArray());
        } catch (IOException e) {
            plugin.getLogger().warn("向 {} 下发模组验证挑战失败：{}", player.getUsername(), e.getMessage());
        }
    }

    /**
     * 客户端回传验证应答（通道 {@code velocityessentials:auth_resp}）。
     *
     * <p>1.2.0 起按三种情况判定：
     * <ol>
     *   <li>带了本次会话令牌且校验通过 → 直接放行（掉线重连的快速通道）；</li>
     *   <li>该 HWID 已登记设备公钥 → 校验 P-256 设备签名；公钥变了说明重装过模组/系统，
     *       自动覆盖登记（密钥只负责证明"装了我们的模组"，不再和设备身份绑定）；</li>
     *   <li>该 HWID 未登记 → 必须同时通过设备签名和注册密钥的 HMAC，才写入登记。
     *       换设备会得到全新 HWID，走这条首次登记。</li>
     * </ol>
     * 只有 HMAC、没有设备签名的旧客户端一律不通过。失败只记日志，后续 HWID 报文继续被丢弃，
     * 宽限期到期按"没装模组"处理。
     */
    public void onAuthResponse(Player player, String nonce, String hwid, String version, String mac,
                               String alg, String pubkey, String sig, String token) {
        if (!authRequired()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        // 重发挑战时客户端可能应答多次，验证通过后的重复应答直接忽略
        if (authVerified.contains(uuid)) {
            return;
        }
        String deviceId = nullToEmpty(hwid);

        // 1) 本次会话令牌：同一局游戏内重连可以直接放行
        if (token != null && !token.isBlank() && sessionTokens.verify(uuid, deviceId, token)) {
            completeAuth(player, deviceId, version, "会话令牌");
            return;
        }

        String expected = authNonces.get(uuid);
        if (expected == null || !expected.equals(nonce)) {
            plugin.getLogger().warn("玩家 {} 的模组验证随机数不匹配（重放或伪造报文），已忽略",
                    player.getUsername());
            return;
        }
        if (!"ec".equalsIgnoreCase(nullToEmpty(alg))
                || nullToEmpty(pubkey).isEmpty() || nullToEmpty(sig).isEmpty()) {
            plugin.getLogger().warn("玩家 {} 未提供设备签名（旧版客户端），请更新到 {} 后再进服",
                    player.getUsername(), VelocityEssentials.CLIENT_VERSION);
            return;
        }
        if (!DeviceAuth.verify(pubkey, expected + "|" + deviceId + "|" + nullToEmpty(version), sig)) {
            plugin.getLogger().warn("玩家 {} 的设备签名错误（hwid={}），已忽略", player.getUsername(), deviceId);
            return;
        }

        DeviceKeyStore.DeviceKey registered;
        try {
            registered = deviceKeys.get(deviceId);
        } catch (Exception e) {
            // 查询失败必须 fail-closed：当成验证失败，避免换一把公钥绕过一致性检查
            plugin.getLogger().warn("玩家 {} 的设备登记查询失败，本次验证按失败处理：{}",
                    player.getUsername(), e.getMessage());
            return;
        }

        String pubkeyLower = pubkey.toLowerCase(java.util.Locale.ROOT);
        if (registered == null) {
            if (!ModAuth.verify(nonce, deviceId, nullToEmpty(version), mac)) {
                plugin.getLogger().warn("玩家 {} 首次登记设备失败：注册密钥校验不通过（版本 {}）",
                        player.getUsername(), version);
                return;
            }
            deviceKeys.register(deviceId, pubkeyLower, uuid, player.getUsername());
            plugin.getLogger().info("玩家 {} 的设备已登记（hwid={}，版本 {}）",
                    player.getUsername(), deviceId, version);
        } else if (!registered.pubkey().equalsIgnoreCase(nullToEmpty(pubkey))) {
            // 公钥只用来证明"本机装了我们的模组"，不再和 HWID 绑定：
            // 重装模组 / 重装系统 / 设备密钥丢失后，同一 HWID 的新公钥自动覆盖登记。
            // 换设备会算出一个全新的 HWID，走上面的首次登记流程。
            deviceKeys.rebind(deviceId, pubkeyLower, uuid, player.getUsername());
            plugin.getLogger().info("玩家 {} 的设备公钥已更新（hwid={}，旧公钥 {}…，新公钥 {}…，版本 {}）",
                    player.getUsername(), deviceId,
                    registered.pubkey().substring(0, Math.min(12, registered.pubkey().length())),
                    pubkeyLower.substring(0, Math.min(12, pubkeyLower.length())), version);
        } else {
            deviceKeys.touch(deviceId);
        }

        completeAuth(player, deviceId, version, "设备密钥");
    }

    /** 验证通过后的统一收尾：标记、发令牌、补处理暂存的 HWID 报文 */
    private void completeAuth(Player player, String hwid, String version, String via) {
        UUID uuid = player.getUniqueId();
        authNonces.remove(uuid);
        authVerified.add(uuid);
        plugin.getLogger().info("玩家 {} 通过模组验证（{}，版本 {}）",
                player.getUsername(), via, version);

        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(40);
            DataOutputStream out = new DataOutputStream(buffer);
            writeUtf(out, sessionTokens.issue(uuid, hwid));
            out.flush();
            player.sendPluginMessage(VelocityEssentials.AUTH_OK_CHANNEL, buffer.toByteArray());
        } catch (IOException e) {
            plugin.getLogger().warn("向 {} 下发会话令牌失败：{}", player.getUsername(), e.getMessage());
        }

        PendingHwid pending = pendingHwid.remove(uuid);
        if (pending != null) {
            applyHandshake(player, pending.hwid(), pending.version(), pending.mods(),
                    pending.dlls(), pending.processes(), pending.agents(), pending.flags());
        }
    }

    /**
     * 客户端上报 HWID + 环境快照（模组、DLL、进程、注入参数）。
     *
     * <p>没通过 {@link #onAuthResponse} 挑战应答的连接，这里只会缓存不采信 ——
     * 明文报文谁都能照着发，只有签名能证明这条连接真的跑着我们的模组。
     */
    public void onHandshake(Player player, String hwid, String version,
                            String mods, String dlls, String processes, String agents, String flags) {
        if (!plugin.getConfig().isHwidEnabled()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        // 硬件指纹完全读不到（删了 native 核心 / 精简系统）：不做任何兜底，
        // 直接限制到黑屋匹配。报文尚未通过挑战也不要紧 —— 伪造"我读不到"只会坑自己。
        String flagsUpper = nullToEmpty(flags).toUpperCase(java.util.Locale.ROOT);
        if (nullToEmpty(hwid).isBlank() || flagsUpper.contains("HWID_READ_FAILED")) {
            if (deviceUnreadable.add(uuid)) {
                plugin.getLogger().warn("玩家 {} 未能读取硬件指纹（hwid 为空 / HWID_READ_FAILED），"
                        + "已限制为黑屋匹配", player.getUsername());
            }
            HwidStore.Scan scan = new HwidStore.Scan(player.getUsername(), "",
                    nullToEmpty(mods), nullToEmpty(dlls), nullToEmpty(processes),
                    nullToEmpty(agents), nullToEmpty(flags), System.currentTimeMillis());
            scans.put(uuid, scan);
            store.saveScan(uuid, scan);
            return;
        }
        if (authRequired() && !authVerified.contains(uuid)) {
            pendingHwid.put(uuid, new PendingHwid(hwid, version, mods, dlls, processes, agents, flags));
            plugin.getLogger().info("玩家 {} 的 HWID 报文早于模组验证到达，已暂存待验证后处理",
                    player.getUsername());
            return;
        }
        applyHandshake(player, hwid, version, mods, dlls, processes, agents, flags);
    }

    private void applyHandshake(Player player, String hwid, String version,
                                String mods, String dlls, String processes, String agents, String flags) {
        UUID uuid = player.getUniqueId();
        modded.add(uuid);
        modVersions.put(uuid, version == null ? "unknown" : version);
        HwidStore.Link link = new HwidStore.Link(uuid.toString(), player.getUsername(), hwid);
        links.put(uuid, link);

        // 环境快照：落库（每个 UUID 只留最新一条），同时留在内存供 /ve debug 即时查看
        HwidStore.Scan scan = new HwidStore.Scan(player.getUsername(), hwid,
                nullToEmpty(mods), nullToEmpty(dlls), nullToEmpty(processes),
                nullToEmpty(agents), nullToEmpty(flags), System.currentTimeMillis());
        scans.put(uuid, scan);
        store.saveScan(uuid, scan);

        // 版本组合校验：纯 Java 版只给非 Windows 用（Linux/Android 加载不了 DLL）；
        // Windows 玩家必须使用带 native 核心的正式版，否则直接踢。
        String flagsUpper = nullToEmpty(scan.flags()).toUpperCase(java.util.Locale.ROOT);
        plugin.getLogger().info("玩家 {} 环境标记：{}", player.getUsername(),
                flagsUpper.length() > 120 ? flagsUpper.substring(0, 120) : flagsUpper);
        if (flagsUpper.contains("JAVA_VERSION") && flagsUpper.contains("OS_WIN")) {
            plugin.getLogger().warn("玩家 {} 在 Windows 上使用纯 Java 模组，已踢出（要求使用 Windows 版本模组）",
                    player.getUsername());
            player.disconnect(LEGACY.deserialize("&c请使用 Windows 版本模组"));
            return;
        }
        // 客户端版本核对：低于代理要求的最低版本 → 直接踢出，提示更新（版本号在 scan.yml 里配置）
        if (isOutdated(version)) {
            plugin.getLogger().warn("玩家 {} 的客户端版本 {} 低于要求的 {}，已踢出",
                    player.getUsername(), version, plugin.getScanConfig().getMinModVersion());
            player.disconnect(LEGACY.deserialize("&c请更新客户端版本"));
            return;
        }

        // 不落库：HWID 只在本次会话有效，退出游戏即失效
        plugin.getLogger().info("获取 HWID 成功！玩家 {}，Hwid：{}（有效期仅限退出游戏前，模组 {}）",
                player.getUsername(), hwid, version == null ? "?" : version);

        // 封禁玩家不再无限踢出：只记录 HWID + 静默分配黑屋匹配 + 禁止 /go 跨服。
        // 具体分配走 /pp 匹配时的黑屋池，玩家侧没有任何"你被限制到黑屋"的提示。
        if (bannedHwids.contains(hwid) && !isExempt(player)) {
            plugin.getLogger().info("玩家 {} 的 HWID 在黑名单中，限制为黑屋匹配", player.getUsername());
            banBlackroom.add(uuid);
        } else {
            // 未被封禁的玩家（含已解封）核对一次 LiteBans，解除残留的 HWID 记录。
            // 注意：不能在这里顺手清掉黑屋标记 —— 模式 2 / 4 的标记是内存态，
            // 只能在扫描到"环境恢复正常"时解除（见 clearInjectBlackroom）。
            reconcileBan(player, hwid);
        }

        // 主菜单右侧更新日志（内容来自 update-log.txt）
        pushUpdateLog(player);

        // 窗口标题栏（内容来自 title.yml，随机轮换）
        if (titleCurrent.isEmpty()) {
            titleCurrent = plugin.getTitleText() == null ? "" : plugin.getTitleText().pickRandom();
        }
        pushTitle(player, titleCurrent);

        // 命中立刻提醒在线管理员，同时按注入检测强度处理（模式 3 会自动封禁）。
        // 之前进服这次快照只记录不封，注入的人要等 60 秒周期扫描才会被封，中间能自由活动。
        // 登录状态 / 协议确认统一由 autoBanIfHit 把关，不满足时会跳过并安排一次延迟复查。
        java.util.List<String> joinHits = scanHits(scan);
        if (joinHits.isEmpty()) {
            lastAlerts.remove(uuid);
            clearInjectBlackroom(player, "进服扫描环境正常");
            notifyProcessHints(player, scan);
        } else {
            int mode = injectMode();
            if (mode >= 2) {
                recordInjectHits(player, joinHits, scan);
                if (mode == 2 || mode == 4) {
                    // 模式 2 / 4：只打内存黑屋标记（4 等玩家被举报才封，见 scanAutoBan）
                    applyInjectBlackroom(player, scan);
                    if (mode == 4) {
                        kickNormalGameToLobby(player);
                    }
                } else if (!autoBanIfHit(uuid, player.getUsername(), joinHits, scan, "进服检测：注入作弊程序")) {
                    scheduleBanRetry(player);
                }
            }
        }
    }

    /**
     * 进服时命中但还不满足封禁条件（没登录完 / 还没同意协议）→ 15 秒后带最新快照再判一次。
     *
     * <p>只排一次，避免重复任务；周期扫描（60 秒）仍是最终兜底。
     */
    private void scheduleBanRetry(Player player) {
        UUID uuid = player.getUniqueId();
        plugin.getServer().getScheduler()
                .buildTask(plugin, () -> {
                    if (!player.isActive()) {
                        return;
                    }
                    HwidStore.Scan latest = scans.get(uuid);
                    if (latest == null) {
                        return;
                    }
                    java.util.List<String> hits = scanHits(latest);
                    if (!hits.isEmpty()) {
                        autoBanIfHit(uuid, player.getUsername(), hits, latest, "进服复查：注入作弊程序");
                    }
                })
                .delay(Duration.ofSeconds(15))
                .schedule();
    }

    /** 客户端版本是否低于代理要求的最低版本（无法解析时按"过低"处理；scan.yml 留空表示不检查） */
    private boolean isOutdated(String clientVersion) {
        if (clientVersion == null || clientVersion.isBlank()
                || "unknown".equalsIgnoreCase(clientVersion)) {
            return true;
        }
        String required = plugin.getScanConfig().getMinModVersion();
        if (required == null || required.isBlank()) {
            return false;
        }
        return compareVersion(clientVersion, required) < 0;
    }

    /** 按点号分段比较版本号（非数字段按 0 处理） */
    private static int compareVersion(String left, String right) {
        String[] a = left.split("[.\\-+_]");
        String[] b = right.split("[.\\-+_]");
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            int x = i < a.length ? parseInt(a[i]) : 0;
            int y = i < b.length ? parseInt(b[i]) : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        return 0;
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 客户端周期性复查上报（进服后才注入的作弊程序靠它发现）。
     * 命中规则时除了 alertAdmins 外，ban-on-report 开启的话直接自动封禁 ——
     * 不再依赖"被举报"这一步触发，扫描检测本身就是证据。
     */
    public void onScanUpdate(Player player, String mods, String dlls, String processes,
                             String agents, String flags) {
        if (!plugin.getConfig().isHwidEnabled()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        if (consentDenied.contains(uuid)) {
            return;
        }
        // 没通过挑战应答的连接，环境数据不可信，直接丢弃
        if (authRequired() && !authVerified.contains(uuid)) {
            return;
        }
        HwidStore.Link link = links.get(uuid);
        HwidStore.Scan scan = new HwidStore.Scan(player.getUsername(),
                link == null ? "" : nullToEmpty(link.hwid()),
                nullToEmpty(mods), nullToEmpty(dlls), nullToEmpty(processes),
                nullToEmpty(agents), nullToEmpty(flags), System.currentTimeMillis());
        scans.put(uuid, scan);
        store.saveScan(uuid, scan);
        java.util.List<String> hits = scanHits(scan);
        if (hits.isEmpty()) {
            lastAlerts.remove(uuid);
            // 环境已恢复正常：解除本次会话的黑屋标记（HWID 黑名单产生的仍然有效）
            clearInjectBlackroom(player, "环境恢复正常");
            // 进程名只是软证据（撞名太多），只私聊管理员看一眼，不进黑屋也不封禁
            notifyProcessHints(player, scan);
            return;
        }
        int mode = injectMode();
        if (mode >= 2) {
            recordInjectHits(player, hits, scan);
            if (mode == 2 || mode == 4) {
                applyInjectBlackroom(player, scan);
                if (mode == 4) {
                    kickNormalGameToLobby(player);
                }
            } else {
                autoBanIfHit(player.getUniqueId(), player.getUsername(), hits, scan,
                        "扫描检测：注入作弊程序");
            }
        }
    }

    /** 进程名命中：仅提示管理员，不写命中记录、不进黑屋、不触发封禁 */
    private void notifyProcessHints(Player player, HwidStore.Scan scan) {
        var scanCfg = plugin.getScanConfig();
        if (scanCfg == null) {
            return;
        }
        java.util.List<String> hints = scanCfg.processHits(scan);
        if (hints.isEmpty()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        String signature = "proc:" + String.join("|", hints);
        if (signature.equals(lastAlerts.get(uuid))) {
            return;
        }
        lastAlerts.put(uuid, signature);
        plugin.getLogger().info("玩家 {} 进程名疑似命中（仅提示，不封禁）：{}",
                player.getUsername(), String.join("、", hints));
        String text = "&7[提示] &e" + player.getUsername() + " &f进程名疑似：&7"
                + String.join("&7, &7", hints)
                + " &8（仅提示，不作封禁依据；详情 /ve debug " + player.getUsername() + "）";
        for (Player online : plugin.getServer().getAllPlayers()) {
            if (online.hasPermission("admin.velocityessentials.debug")) {
                online.sendMessage(LEGACY.deserialize(text));
            }
        }
    }

    /**
     * 命中 scan.yml 规则即自动封禁（ban-on-report 开启时生效，控制台身份下发）。
     *
     * <p>在 scan update 回调和举报回调两条路径都会走到这里 —— 扫描命中是证据，
     * 举报只是额外的双保险，管理员在不在都不该影响封禁判定。
     */
    private boolean autoBanIfHit(UUID uuid, String targetName,
                                  java.util.List<String> hits, HwidStore.Scan scan,
                                  String logPrefix) {
        var scanCfg = plugin.getScanConfig();
        if (scanCfg == null || !scanCfg.isEnabled() || scanCfg.getInjectMode() < 3) {
            return false;
        }
        // 自动封禁前必须同时确认三件事，任一不满足就只告警、不处理：
        //   1) 玩家在线；
        //   2) 已完成 AuthMe 登录 —— 同名伪造账号（例如随手起个 2b2t_player）根本没登录，
        //      照封会连带真实玩家一起封掉；
        //   3) 已同意设备信息收集协议 —— 没同意就不采信客户端上报的环境数据。
        Player online = plugin.getServer().getPlayer(uuid).orElse(null);
        if (online == null) {
            plugin.getLogger().info("{}：{} 已离线，无法确认登录与协议状态，跳过自动封禁",
                    logPrefix, targetName);
            return false;
        }
        if (!authMe.available()) {
            plugin.getLogger().warn("{}：{} 环境命中，但未检测到 AuthMeVelocity，"
                    + "无法确认登录状态，跳过自动封禁", logPrefix, targetName);
            return false;
        }
        if (!authMe.isLogged(online)) {
            plugin.getLogger().info("{}：{} 环境命中，但玩家尚未完成登录，"
                    + "跳过自动封禁（疑似伪造同名账号）", logPrefix, targetName);
            return false;
        }
        if (plugin.getConfig().isHwidConsentPrompt() && !consented.contains(uuid)) {
            plugin.getLogger().info("{}：{} 环境命中，但尚未同意设备信息收集协议，跳过自动封禁",
                    logPrefix, targetName);
            return false;
        }
        // 同一个会话里命中项没变就不重复发 ban —— LiteBans 对同一玩家重复 tempban 会覆盖，
        // 但没必要每 60s 扫都发一次
        String signature = String.join("|", hits);
        String previous = lastBanAttempted.put(uuid, signature);
        if (signature.equals(previous)) {
            return true;
        }
        // HWID 封禁不在这里写：由 LiteBans 的封禁同步产生，保证"只有 LiteBans 下发封禁才封 HWID"
        String command = "tempban " + targetName + " "
                + scanCfg.getBanDuration() + " " + scanCfg.getBanReason();
        Optional<Player> target = plugin.getServer().getPlayer(targetName);
        var server = target.flatMap(p -> p.getCurrentServer().map(c -> c.getServer())).orElse(null);
        if (server == null) {
            server = plugin.getServer().getAllServers().stream()
                    .filter(s -> s.getPlayersConnected().size() > 0)
                    .findFirst()
                    .orElse(null);
        }
        if (server == null) {
            plugin.getLogger().warn("{}：{} 命中 {}，但没有可用子服执行 /{}",
                    logPrefix, targetName, String.join("、", hits), command);
            return true;
        }
        GmCommand.dispatchConsolePunish(plugin, server, command);
        plugin.getLogger().warn("{}：{} 命中 {}，下发封禁 /{}",
                logPrefix, targetName, String.join("、", hits), command);
        return true;
    }

    /** 当前注入检测强度：1 不检测 / 2 命中进黑屋 / 3 命中直接封禁（规则没加载时按不检测处理） */
    private int injectMode() {
        var scanCfg = plugin.getScanConfig();
        return scanCfg == null ? 1 : scanCfg.getInjectMode();
    }

    /**
     * 记录一次环境命中：控制台警告 + 数据库命中记录 + {@code logs} 目录日志 + 私聊在线管理员。
     *
     * <p>同一会话里命中内容没变就不重复处理，返回 false。
     */
    private boolean recordInjectHits(Player player, java.util.List<String> hits, HwidStore.Scan scan) {
        UUID uuid = player.getUniqueId();
        String signature = String.join("|", hits);
        String previous = lastAlerts.put(uuid, signature);
        if (signature.equals(previous)) {
            return false;
        }
        plugin.getLogger().warn("玩家 {} 环境异常命中：{}（详情 /ve debug {}）",
                player.getUsername(), String.join("、", hits), player.getUsername());
        // 自动记录异常内容（含现场快照里的标记），无需人工触发
        store.saveHit(uuid, player.getUsername(), hits, scan == null ? "" : scan.flags());
        writeInjectLog(uuid.toString(), player.getUsername(), hits, scan);
        String text = "&c[反作弊] &e" + player.getUsername() + " &f环境异常：&c"
                + String.join("&7, &c", hits.size() > 5
                        ? hits.subList(0, 5) : hits)
                + (hits.size() > 5 ? "&7 等 " + hits.size() + " 项" : "")
                + " &7(/ve debug " + player.getUsername() + ")";
        for (Player online : plugin.getServer().getAllPlayers()) {
            if (online.hasPermission("admin.velocityessentials.debug")) {
                online.sendMessage(LEGACY.deserialize(text));
            }
        }
        return true;
    }

    /**
     * 模式 2 / 4 的处理：只给玩家打上"本次会话黑屋"标记，让他只进黑屋匹配池。
     *
     * <p>这里<b>不写 HWID 黑名单</b>：HWID 封禁只由 LiteBans 下发的封禁同步产生；
     * 也不判断豁免：管理员检测到注入也一样处理，没有特权。
     */
    private void applyInjectBlackroom(Player player, HwidStore.Scan scan) {
        UUID uuid = player.getUniqueId();
        if (injectBlackroom.add(uuid)) {
            plugin.getLogger().warn("玩家 {} 环境命中，已标记为内存黑屋（仅本次会话，不写 HWID 黑名单）",
                    player.getUsername());
        }
    }

    /**
     * 环境恢复正常：解除本次会话的黑屋标记。
     *
     * <p>设备本身还在 HWID 黑名单里（LiteBans 封禁未解除）的不受影响，
     * {@link #isBlackroomForced(UUID)} 会按黑名单继续判定为黑屋。
     */
    private void clearInjectBlackroom(Player player, String why) {
        UUID uuid = player.getUniqueId();
        if (!injectBlackroom.remove(uuid)) {
            return;
        }
        if (isBlackroomForced(uuid)) {
            return;
        }
        plugin.getLogger().info("玩家 {} {}，已解除黑屋匹配", player.getUsername(), why);
    }

    /**
     * 模式 4 的附加处理：玩家正在正常对局（非大厅、非黑屋服）中命中时，
     * 直接踢回大厅，并显示一条网络错误提示，避免作弊者察觉是反作弊所为。
     *
     * <p>黑屋标记已经由 {@link #applyInjectBlackroom(Player, HwidStore.Scan)} 打好，
     * 玩家重新匹配时会只进黑屋池；只有在被举报后才会封禁（见 {@code scanAutoBan}）。
     */
    private void kickNormalGameToLobby(Player player) {
        String serverName = player.getCurrentServer()
                .map(connection -> connection.getServerInfo().getName())
                .orElse(null);
        if (serverName == null || isLobbyServer(serverName)) {
            return;
        }
        var cfg = plugin.getConfig();
        String modeName = cfg.modeNameOfServer(serverName);
        if (modeName == null) {
            return;
        }
        com.bladehonor.ve.config.VEConfig.Mode modeConf = cfg.getMode(modeName);
        if (modeConf == null) {
            return;
        }
        // 只处理正常池：黑屋服里的命中不再反复踢
        boolean normalPool = modeConf.getJavaServers().containsKey(serverName)
                || modeConf.getBedrockServers().containsKey(serverName);
        if (!normalPool) {
            return;
        }
        player.sendMessage(LegacyComponentSerializer.legacySection()
                .deserialize(cfg.getMessage("inject-mode4-kick")));
        plugin.getLogger().info("玩家 {} 在正常对局 {} 中环境命中，已按模式 4 踢回大厅",
                player.getUsername(), serverName);
        plugin.getHubCommand().executeFor(player, "");
    }

    /**
     * 把命中详情写进 {@code <插件目录>/logs/inject-YYYY-MM-DD.log}，供事后分析。
     * 目录在 scan.yml 的 {@code inject-log-folder} 配置，留空则不写文件。
     */
    private void writeInjectLog(String uuid, String playerName,
                                java.util.List<String> hits, HwidStore.Scan scan) {
        var scanCfg = plugin.getScanConfig();
        if (scanCfg == null) {
            return;
        }
        String folder = scanCfg.getInjectLogFolder();
        if (folder == null || folder.isBlank()) {
            return;
        }
        try {
            java.nio.file.Path directory = plugin.getDataDirectory().resolve(folder.trim());
            java.nio.file.Files.createDirectories(directory);
            String fileName = "inject-" + java.time.LocalDate.now() + ".log";
            StringBuilder line = new StringBuilder(256);
            line.append('[')
                    .append(java.time.LocalDateTime.now()
                            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                    .append("] 模式=").append(scanCfg.injectModeName())
                    .append(" 玩家=").append(playerName)
                    .append(" UUID=").append(uuid)
                    .append(" HWID=").append(scan == null ? "" : nullToEmpty(scan.hwid()))
                    .append(" 命中=").append(String.join(", ", hits))
                    .append(System.lineSeparator());
            if (scan != null) {
                line.append("    agents=").append(nullToEmpty(scan.agents()))
                        .append(" | dlls=").append(nullToEmpty(scan.dlls()))
                        .append(" | mods=").append(nullToEmpty(scan.mods()))
                        .append(" | processes=").append(nullToEmpty(scan.processes()))
                        .append(" | flags=").append(nullToEmpty(scan.flags()))
                        .append(System.lineSeparator());
            }
            java.nio.file.Files.writeString(directory.resolve(fileName), line.toString(),
                    java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Exception e) {
            plugin.getLogger().warn("写入注入检测日志失败：{}", e.getMessage());
        }
    }

    /** 取玩家最近一次环境快照：优先内存（在线），其次数据库（离线也能查） */
    public HwidStore.Scan getScan(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        UUID online = plugin.getServer().getPlayer(name)
                .map(Player::getUniqueId)
                .orElse(null);
        if (online != null) {
            HwidStore.Scan scan = scans.get(online);
            if (scan != null) {
                return scan;
            }
        }
        return store.loadScanByName(name);
    }

    /** 计算一条快照命中了 scan.yml 的哪些规则 */
    public java.util.List<String> scanHits(HwidStore.Scan scan) {
        var cfg = plugin.getScanConfig();
        return cfg == null ? java.util.List.of() : cfg.hits(scan);
    }

    /**
     * 举报联动（环境检测）：玩家被举报且环境命中 scan.yml 规则时，
     * 在其所在子服下发 {@code /tempban <玩家> <时长> <理由>}。
     *
     * @return 是否已下发封禁指令
     */
    /**
     * 举报联动（环境检测）：优先用内存快照（onScanUpdate 已经采集过），
     * 拿不到就回落到数据库（玩家刚进服/刚离线时的兜底）。
     * 拿到快照后统一走 {@link #autoBanIfHit} —— 扫描检测和举报两条路径合流。
     */
    private boolean scanAutoBan(String targetName) {
        var scanCfg = plugin.getScanConfig();
        if (scanCfg == null) {
            plugin.getLogger().info("举报 {}：scan.yml 未加载，跳过注入检测封禁", targetName);
            return false;
        }
        int mode = scanCfg.getInjectMode();
        if (!scanCfg.isEnabled() || mode <= 1) {
            plugin.getLogger().info("举报 {}：注入检测未开启（enabled={}, inject-mode={}），跳过",
                    targetName, scanCfg.isEnabled(), mode);
            return false;
        }
        Optional<Player> target = plugin.getServer().getPlayer(targetName);
        HwidStore.Scan scan = target.map(p -> scans.get(p.getUniqueId()))
                .orElseGet(() -> store.loadScanByName(targetName));
        if (scan == null) {
            plugin.getLogger().info("举报 {}：没有环境快照，跳过注入检测封禁", targetName);
            return false;
        }
        java.util.List<String> hits = scanCfg.hits(scan);
        if (hits.isEmpty()) {
            plugin.getLogger().info("举报 {}：环境未命中检测规则，不自动封禁", targetName);
            return false;
        }
        UUID uuid = target.map(Player::getUniqueId).orElse(null);
        if (uuid == null) {
            // 离线举报：loadScanByName 可能命中多个账号，取最新那个
            uuid = scans.keySet().stream()
                    .filter(u -> targetName.equalsIgnoreCase(scans.get(u).name()))
                    .findFirst().orElse(null);
        }
        if (mode == 4) {
            // 模式 4：检测只进黑屋，封禁必须由举报触发；
            // 目标不在线或未登录时无效，不补封（避免同名伪造 / 离线误判）
            Optional<Player> online = target.filter(Player::isActive);
            if (online.isEmpty()) {
                plugin.getLogger().info("举报 {}：目标不在线，模式 4 下不封禁", targetName);
                return false;
            }
            if (!authMe.isLogged(online.get())) {
                plugin.getLogger().info("举报 {}：目标尚未登录，模式 4 下不封禁", targetName);
                return false;
            }
        }
        if (mode == 2) {
            // 模式 2：只进内存黑屋，不封禁（管理员同样处理，没有特权）
            if (uuid != null) {
                injectBlackroom.add(uuid);
            }
            writeInjectLog(uuid == null ? "" : uuid.toString(), targetName, hits, scan);
            plugin.getLogger().warn("举报 {}：环境命中，已按黑屋模式处理（{}）",
                    targetName, String.join("、", hits));
            return true;
        }
        return autoBanIfHit(uuid, targetName, hits, scan, "举报联动：注入作弊程序");
    }

    // ------------------------------------------------------------------
    // 拦截
    // ------------------------------------------------------------------

    /**
     * 是否基岩版（Floodgate）玩家。
     *
     * <p>优先反射 FloodgateApi（不编译期依赖：没装 Floodgate 就是普通 Java 服）；
     * 取不到时再按 config 里的基岩版名字前缀兜底。
     */
    private boolean isBedrock(Player player) {
        try {
            Class<?> api = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            Object instance = api.getMethod("getInstance").invoke(null);
            Object result = api.getMethod("isFloodgatePlayer", UUID.class)
                    .invoke(instance, player.getUniqueId());
            if (result instanceof Boolean value && value) {
                return true;
            }
        } catch (Throwable ignored) {
            // 未安装 Floodgate / API 版本不同，走前缀兜底
        }
        var cfg = plugin.getConfig();
        if (cfg.isHwidSkipBedrock()) {
            String prefix = cfg.getBedrockUsernamePrefix();
            return !prefix.isEmpty() && player.getUsername().startsWith(prefix);
        }
        return false;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** 玩家当前设备是否被封禁 */
    public boolean isBanned(UUID uuid) {
        HwidStore.Link link = links.get(uuid);
        return link != null && bannedHwids.contains(link.hwid());
    }

    /**
     * 系统是否强制该玩家只进黑屋匹配池（未装模组 / HWID 黑名单 / 拒绝授权 / 注入命中）。
     *
     * <p>只保存在内存里，退出即清，下次进服重新判定；
     * 不再写入玩家的个人设置，避免"被系统转过一次后永久保持黑屋"。
     */
    public boolean isBlackroomForced(UUID uuid) {
        if (banBlackroom.contains(uuid) || injectBlackroom.contains(uuid)
                || deviceUnreadable.contains(uuid)) {
            return true;
        }
        // 重启后 banBlackroom 是空的，但 HWID 黑名单是持久的：
        // 只要当前会话上报的设备仍在黑名单里，就按强制黑屋处理
        HwidStore.Link link = links.get(uuid);
        return link != null && link.hwid() != null && bannedHwids.contains(link.hwid());
    }

    /** 玩家是否免检（名单 / 权限 / 基岩版） */
    public boolean isExempt(Player player) {
        var cfg = plugin.getConfig();
        if (cfg.getHwidBypassPlayers().contains(player.getUsername().toLowerCase(java.util.Locale.ROOT))) {
            return true;
        }
        String permission = cfg.getHwidBypassPermission();
        if (!permission.isEmpty() && player.hasPermission(permission)) {
            return true;
        }
        if (cfg.isHwidSkipBedrock()) {
            String prefix = plugin.getConfig().getBedrockUsernamePrefix();
            if (!prefix.isEmpty() && player.getUsername().startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 没装模组 / 没走脱盒时可用的权限：
     * 脱盒权限、hwid 豁免权限、bypass-players 名单。
     *
     * @return 放行原因；null = 没有可用权限
     */
    private String modPermissionReason(Player player) {
        var cfg = plugin.getConfig();
        String toolPermission = cfg.getHwidBypassToolPermission();
        if (!toolPermission.isEmpty() && player.hasPermission(toolPermission)) {
            return "持有脱盒权限 " + toolPermission;
        }
        return exemptReason(player);
    }

    /** 免检的具体原因，只用于日志排查（返回 null 表示不免检） */
    private String exemptReason(Player player) {
        var cfg = plugin.getConfig();
        if (cfg.getHwidBypassPlayers().contains(player.getUsername().toLowerCase(java.util.Locale.ROOT))) {
            return "在 bypass-players 名单里";
        }
        String permission = cfg.getHwidBypassPermission();
        if (!permission.isEmpty() && player.hasPermission(permission)) {
            return "持有豁免权限 " + permission;
        }
        if (cfg.isHwidSkipBedrock()) {
            String prefix = cfg.getBedrockUsernamePrefix();
            if (!prefix.isEmpty() && player.getUsername().startsWith(prefix)) {
                return "基岩版前缀 " + prefix;
            }
        }
        return "未知";
    }

    // ------------------------------------------------------------------
    // 设备信息收集确认
    // ------------------------------------------------------------------

    /**
     * 进入正式子服时弹一次确认（客户端弹窗，只有「同意 / 取消」两个按钮）。
     *
     * <p>点「取消」后不会记住已询问：下次再进入大厅会重新弹窗，
     * 期间按 HWID 黑名单处理（禁用绑定等命令）。
     */
    public void promptConsent(Player player) {
        var cfg = plugin.getConfig();
        if (!cfg.isHwidEnabled() || !cfg.isHwidConsentPrompt()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        // 没装模组就没有弹窗能力（mod-check-mode=3 时会直接踢出）
        if (!modded.contains(uuid)) {
            plugin.getLogger().info("玩家 {} 未上报 HWID，跳过设备信息收集弹窗", player.getUsername());
            return;
        }
        // 已经同意过的玩家不再重复弹窗（撤销用 /pp hwid reset <玩家>）
        if (consented.contains(uuid)) {
            return;
        }
        if (consentAsked.contains(uuid)) {
            return;
        }
        consentAsked.add(uuid);
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            // 第一行是标题（客户端画成对话框的标题栏），后面是正文
            // 文案来自独立的 consent.yml
            ConsentConfig consent = plugin.getConsentConfig();
            String consentTitle = consent == null ? "设备信息收集确认" : consent.getTitle();
            String consentMessage = consent == null
                    ? "为保障服务器安全，需要收集你的设备信息生成设备码。"
                    : consent.getMessage();
            writeUtf(out, section(consentTitle) + "\n" + section(consentMessage));
            out.flush();
            player.sendPluginMessage(VelocityEssentials.CONSENT_CHANNEL, buffer.toByteArray());
            plugin.getLogger().info("已向 {} 弹出设备信息收集确认（等待选择）", player.getUsername());
        } catch (IOException e) {
            plugin.getLogger().warn("设备信息收集确认推送失败（{}）：{}",
                    player.getUsername(), e.getMessage());
        }
    }

    /** 客户端点了「同意」 */
    public void acceptConsent(Player player) {
        if (!consentAsked.contains(player.getUniqueId())) {
            return;
        }
        UUID uuid = player.getUniqueId();
        consentDenied.remove(uuid);
        consented.add(uuid);
        // 写一条审计记录：谁、在哪台设备、什么时候同意了设备信息收集
        HwidStore.Link link = links.get(uuid);
        store.saveConsent(uuid, player.getUsername(),
                link == null ? "" : link.hwid(),
                modVersions.getOrDefault(uuid, "unknown"));
        player.sendMessage(LEGACY.deserialize("&a已同意设备信息收集，感谢配合。"));
        plugin.getLogger().info("玩家 {} 已同意设备信息收集（已写入审计记录）", player.getUsername());
    }

    /** 客户端点了「取消」：立即清除已采集的数据，按 HWID 黑名单处理，下次进大厅还会再弹 */
    public void denyConsent(Player player) {
        if (!consentAsked.contains(player.getUniqueId())) {
            return;
        }
        UUID uuid = player.getUniqueId();
        consentDenied.add(uuid);
        consentAsked.remove(uuid);
        links.remove(uuid);
        // 拒绝授权 = 不留任何采集数据：内存快照、提醒缓存、数据库里的快照与异常流水全部删掉，
        // 之后 /ve debug <玩家> 只能看到"未安装模组或未同意许可"
        scans.remove(uuid);
        lastAlerts.remove(uuid);
        store.deletePlayerData(uuid, player.getUsername());
        player.sendMessage(LEGACY.deserialize(
                "&c已取消：未授权收集设备信息，已采集的数据已删除，绑定 / 解绑等命令将不可用。"));
        // 拒绝设备码收集同样联动黑屋：只进黑屋匹配池（仅本次会话有效）
        banBlackroom.add(uuid);
        plugin.getLogger().info("玩家 {} 拒绝收集设备信息：已清除其采集数据，按黑名单处理（禁用绑定等命令）",
                player.getUsername());
        notifyAdminsNoData(player);
    }

    /** 拒绝授权后提示在线管理员：该玩家之后查不到环境快照 */
    private void notifyAdminsNoData(Player player) {
        String text = "&c[反作弊] &e" + player.getUsername()
                + " &f拒绝了设备信息授权，已清除其采集数据（&7/ve debug " + player.getUsername()
                + " &f只会显示未安装模组或未同意许可）";
        for (Player online : plugin.getServer().getAllPlayers()) {
            if (online.hasPermission("admin.velocityessentials.debug")) {
                online.sendMessage(LEGACY.deserialize(text));
            }
        }
    }

    /**
     * 玩家名 → UUID：在线优先，其次 HWID 绑定记录，最后查采集同意表。
     *
     * @return 找不到时返回 {@code null}
     */
    public UUID resolveUuidByName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        var online = plugin.getServer().getPlayer(name);
        if (online.isPresent()) {
            return online.get().getUniqueId();
        }
        UUID fromLink = links.values().stream()
                .filter(link -> link.name() != null && link.name().equalsIgnoreCase(name))
                .map(link -> {
                    try {
                        return UUID.fromString(link.uuid());
                    } catch (IllegalArgumentException e) {
                        return null;
                    }
                })
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
        return fromLink != null ? fromLink : store.findConsentUuidByName(name);
    }

    /**
     * 管理员撤销某个玩家的同意记录：删掉数据库里的审计行、清掉内存标记，
     * 下次该玩家进入大厅会重新弹出确认窗。
     *
     * @return 是否找到了这个玩家（在线优先，不在线时按已有的 HWID 绑定记录匹配名字）
     */
    public boolean revokeConsent(String targetName) {
        UUID uuid = plugin.getServer().getPlayer(targetName)
                .map(Player::getUniqueId)
                .orElseGet(() -> links.values().stream()
                        .filter(link -> link.name() != null
                                && link.name().equalsIgnoreCase(targetName))
                        .map(link -> {
                            try {
                                return UUID.fromString(link.uuid());
                            } catch (IllegalArgumentException e) {
                                return null;
                            }
                        })
                        .filter(java.util.Objects::nonNull)
                        .findFirst()
                        .orElseGet(() -> store.findConsentUuidByName(targetName)));
        if (uuid == null) {
            return false;
        }
        consented.remove(uuid);
        consentAsked.remove(uuid);
        consentDenied.remove(uuid);
        store.deleteConsent(uuid);
        plugin.getLogger().info("已撤销玩家 {} 的设备信息收集同意记录", targetName);
        return true;
    }

    /**
     * 撤销某个玩家的设备密钥登记（{@code /ve hwid reset <玩家>}）。
     *
     * <p>换机器、重装系统、设备密钥文件丢失时，客户端会带着一把新公钥来登记，
     * 与库里旧公钥不一致而被拒绝；管理员执行一次重置后即可重新登记。
     * 同时吊销该玩家本次会话的令牌。
     */
    public boolean revokeDeviceKey(String targetName) {
        if (targetName == null || targetName.isBlank()) {
            return false;
        }
        UUID uuid = plugin.getServer().getPlayer(targetName)
                .map(Player::getUniqueId)
                .orElse(null);
        boolean removed = deviceKeys.deleteByPlayer(uuid, targetName);
        if (uuid != null) {
            sessionTokens.revoke(uuid);
        }
        if (removed) {
            plugin.getLogger().info("已撤销玩家 {} 的设备密钥登记，下次进服会重新登记", targetName);
        }
        return removed;
    }

    /** 把 &amp; 颜色代码转成 Minecraft 客户端可解析的 § 格式（跑马灯 / 弹窗用） */
    private static String section(String legacy) {
        return net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
                .legacySection()
                .serialize(LEGACY.deserialize(legacy));
    }

    /**
     * 该玩家是否处于"受限"状态（HWID 黑名单 / 拒绝设备信息收集）。
     *
     * <p>受限玩家的处理链路固定为两条，<b>不会</b>被拒绝进入服务器：
     * <ol>
     *   <li>{@code /pp} 匹配只进对应玩法的黑屋池（见 MatchManager）；</li>
     *   <li>{@code /go} 等主动跨服入口直接提示无法使用；</li>
     *   <li>配置里 {@code blocked-commands} 列出的命令（绑定类）禁止执行。</li>
     * </ol>
     */
    public boolean isRestricted(Player player) {
        if (!plugin.getConfig().isHwidEnabled()) {
            return false;
        }
        boolean restricted = isBanned(player.getUniqueId())
                || consentDenied.contains(player.getUniqueId())
                || deviceUnreadable.contains(player.getUniqueId());
        return restricted && !isExempt(player);
    }

    /** 该玩家能否执行这条命令（HWID 封禁 / 拒绝收集设备信息时拦配置里的命令） */
    public boolean isCommandAllowed(Player player, String command) {
        if (!isRestricted(player)) {
            return true;
        }
        String name = command.toLowerCase(java.util.Locale.ROOT);
        int space = name.indexOf(' ');
        if (space >= 0) {
            name = name.substring(0, space);
        }
        return !plugin.getConfig().getHwidBlockedCommands().contains(name);
    }

    // ------------------------------------------------------------------
    // 封禁 / 解封
    // ------------------------------------------------------------------

    /** 直接封禁某个玩家的设备（举报即封禁走这里） */
    public void banPlayer(UUID uuid, String reason) {
        HwidStore.Link link = links.get(uuid);
        if (link == null) {
            return;
        }
        banHwid(link.hwid(), reason);
        Optional<Player> online = plugin.getServer().getPlayer(uuid);
        online.ifPresent(player -> player.disconnect(LEGACY.deserialize(BANNED_MESSAGE)));
    }

    /** 写入 HWID 黑名单（仅供 LiteBans 封禁同步调用） */
    public void banHwid(String hwid, String reason) {
        if (hwid == null || hwid.isBlank()) {
            return;
        }
        store.ban(hwid, reason == null ? "" : reason);
        if (!bannedHwids.add(hwid)) {
            return;
        }
        // 封禁同时作废该设备的登记与令牌：解封后必须重新登记，不能靠旧公钥直接回来
        deviceKeys.deleteByHwid(hwid);
        sessionTokens.revokeHwid(hwid);
        plugin.getLogger().info("HWID 已加入黑名单：{}（{}）", hwid, reason == null ? "" : reason);
    }

    /** 把设备从 HWID 黑名单移除（只解 HWID，不动 LiteBans 的玩家封禁） */
    public boolean unbanHwid(String hwid) {
        if (hwid == null || hwid.isBlank()) {
            return false;
        }
        boolean known = bannedHwids.remove(hwid);
        store.unban(hwid);
        // 记下"已人工解封"，避免 LiteBans 封禁还在时被同步任务立刻加回来
        releasedHwids.add(hwid);
        plugin.getLogger().info("HWID 已解除封禁：{}", hwid);
        return known;
    }

    /** 是否在黑名单里（用于 /ve unbanhwid 的反馈） */
    public boolean isHwidBanned(String hwid) {
        return hwid != null && bannedHwids.contains(hwid);
    }

    /**
     * 清理超过 90 天的 HWID 记录：即使玩家没主动解封，也自动解除黑屋，给一次悔改机会。
     */
    public void purgeExpiredBans() {
        if (!store.isAvailable()) {
            return;
        }
        int removed = store.purgeBansOlderThan(HWID_BAN_RETENTION_DAYS);
        if (removed <= 0) {
            return;
        }
        // 以数据库为准重建内存黑名单，避免已过期记录继续生效
        Set<String> before = new HashSet<>(bannedHwids);
        bannedHwids.clear();
        bannedHwids.addAll(store.loadBans());
        for (String hwid : before) {
            if (!bannedHwids.contains(hwid)) {
                // 刚被清理掉的记录本会话内也不再让同步任务加回来
                releasedHwids.add(hwid);
            }
        }
        plugin.getLogger().info("已清理 {} 条超过 {} 天的 HWID 记录", removed, HWID_BAN_RETENTION_DAYS);
    }

    /**
     * 举报联动：只有当被举报人的 HWID <b>已经在本黑名单里</b>时，
     * 才在他所在的子服以控制台身份下发 {@code /tempban <玩家> <时长> <理由>}
     * （默认 30 天 / 不安全的账户，可在 config.yml 改）。
     *
     * <p>普通玩家被举报<b>不会</b>自动封禁 —— 举报只负责把信息给管理员，
     * 封禁与否由管理员判断，避免误报误伤。
     */
    public void onReport(String targetName) {
        var cfg = plugin.getConfig();
        plugin.getLogger().info("收到举报：被举报人 {}，开始核对环境检测", targetName);
        // 注入检测优先级最高，且不受 hwid.ban-on-report 开关影响：
        // 只要被举报人的环境快照命中 scan.yml，就直接按 scan.yml 的时长（3650d）秒封。
        if (scanAutoBan(targetName)) {
            return;
        }
        if (!cfg.isHwidEnabled() || !cfg.isHwidBanOnReport()) {
            plugin.getLogger().info("举报 {}：环境未命中，且 HWID 举报补偿封禁未开启，不自动封禁", targetName);
            return;
        }
        Optional<Player> target = plugin.getServer().getPlayer(targetName);
        if (target.isEmpty()) {
            plugin.getLogger().info("举报 {}：玩家不在线，跳过举报联动封禁", targetName);
            return;
        }
        Player player = target.get();
        HwidStore.Link link = links.get(player.getUniqueId());
        if (link == null || !bannedHwids.contains(link.hwid())) {
            plugin.getLogger().info("举报 {}：HWID 不在黑名单，不自动封禁", targetName);
            return;
        }
        var connection = player.getCurrentServer().orElse(null);
        if (connection == null) {
            plugin.getLogger().info("举报 {}：取不到所在服务器，跳过举报联动封禁", targetName);
            return;
        }
        String command = "tempban " + player.getUsername() + " "
                + cfg.getHwidBanOnReportDuration() + " " + cfg.getHwidBanOnReportReason();
        GmCommand.dispatchConsolePunish(plugin, connection.getServer(), command);
        plugin.getLogger().info("举报联动：{} 的设备已在黑名单，下发封禁 /{}",
                player.getUsername(), command);
    }

    /** 与 LiteBans 同步：有生效封禁 → 记 HWID，解除 → 清 HWID */
    public void syncBans() {
        // 每天顺带清理一次超过 90 天的记录（不需要人工解封，给玩家悔改机会）
        if (System.currentTimeMillis() - lastPurgeMillis > 24L * 60L * 60L * 1000L) {
            lastPurgeMillis = System.currentTimeMillis();
            purgeExpiredBans();
        }
        var banStore = plugin.getBanStore();
        if (banStore == null || !banStore.isEnabled()) {
            return;
        }
        // 以数据库里的全部绑定关系为准（含离线玩家），否则只在线的 link 永远清不掉残留
        Map<UUID, HwidStore.Link> all = new HashMap<>(store.loadLinks());
        all.putAll(links);
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, HwidStore.Link> entry : all.entrySet()) {
            UUID uuid = entry.getKey();
            HwidStore.Link link = entry.getValue();
            banStore.invalidate(uuid);
            banStore.lookup(uuid, null).whenComplete((info, error) -> {
                if (error != null) {
                    return;
                }
                boolean active = info != null && info.active(now);
                String reason = info == null ? "" : info.reason();
                // 回到代理线程再改玩家状态（lookup 的回调在查库线程上）
                plugin.getServer().getScheduler()
                        .buildTask(plugin, () -> applyBanState(uuid, link, active, reason))
                        .schedule();
            });
        }
    }

    /** 每次连接时用数据库核对：封禁中→登记 HWID；已解除→清除残留 HWID 并回滚黑屋标记 */
    private void reconcileBan(Player player, String hwid) {
        var banStore = plugin.getBanStore();
        if (banStore == null || !banStore.isEnabled() || hwid == null || hwid.isBlank()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        banStore.invalidate(uuid);
        banStore.lookup(uuid, null).whenComplete((info, error) -> {
            if (error != null) {
                return;
            }
            boolean active = info != null && info.active(System.currentTimeMillis());
            plugin.getServer().getScheduler().buildTask(plugin, () -> {
                if (active) {
                    banHwid(hwid, info.reason());
                    banBlackroom.add(uuid);
                } else {
                    clearBanHwid(uuid, hwid);
                }
            }).schedule();
        });
    }

    /** 统一的封禁状态落地：active=true 登记 HWID，false 清理记录 */
    private void applyBanState(UUID uuid, HwidStore.Link link, boolean active, String reason) {
        if (!active) {
            if (link == null || link.hwid() == null || link.hwid().isBlank()) {
                return;
            }
            // LiteBans 里已经没有封禁了：之前的"手动解封"记录可以作废，之后的新封禁照常生效
            releasedHwids.remove(link.hwid());
            clearBanHwid(uuid, link.hwid());
            return;
        }
        // HWID 只在本次会话（进服到离线）内有效：必须等玩家这次进服重新上报，
        // 数据库里的旧绑定只能当记录，不能据此把玩家拉进黑屋 / 重新登记设备
        HwidStore.Link session = links.get(uuid);
        if (session == null || session.hwid() == null || session.hwid().isBlank()) {
            return;
        }
        String hwid = session.hwid();
        // 管理员手动解封过（或超过 90 天自动清除）的设备不再由同步任务加回黑名单
        if (releasedHwids.contains(hwid)) {
            return;
        }
        if (bannedHwids.add(hwid)) {
            store.ban(hwid, reason);
            deviceKeys.deleteByHwid(hwid);
            sessionTokens.revokeHwid(hwid);
            plugin.getLogger().info("LiteBans 同步：{} 的 HWID 已加入黑名单", session.name());
        }
        banBlackroom.add(uuid);
    }

    /** 清除某个玩家的 HWID 残留记录（解封 / 封禁到期后调用） */
    private void clearBanHwid(UUID uuid, String hwid) {
        if (hwid == null || hwid.isBlank()) {
            return;
        }
        boolean unbanned = bannedHwids.remove(hwid);
        if (unbanned) {
            store.unban(hwid);
            plugin.getLogger().info("检测到封禁已解除，HWID 记录已清除：{}（{}）", hwid, uuid);
        }
        // 只有真正解除过 HWID 封禁才撤掉黑屋标记。
        // 定期 LiteBans 同步对“未封禁”的玩家也会走到这里，若无条件 remove，
        // 会把环境命中打上的黑屋标记清掉，导致每次扫描都重新命中、重复告警。
        if (unbanned && banBlackroom.remove(uuid)) {
            plugin.getServer().getPlayer(uuid).ifPresent(player ->
                    player.sendMessage(LEGACY.deserialize("§a你的封禁已解除，设备记录已清除。")));
        }
    }

    // ------------------------------------------------------------------
    // 跑马灯
    // ------------------------------------------------------------------

    /** 把一条消息推给装了模组的客户端（屏幕跑马灯）。没装的客户端会忽略这个通道 */
    public void pushMarquee(Player player, String text, int color) {
        var cfg = plugin.getConfig();
        if (!cfg.isHwidEnabled() || !cfg.isHwidMarqueeEnabled()) {
            return;
        }
        if (!modded.contains(player.getUniqueId())) {
            return;
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            // 调用方可能传 & 颜色码（如公告配置直写 &c），统一转成 § 让客户端正确渲染，
            // 否则整条跑马灯会退化成单一备用颜色（看起来像"内容颜色被覆盖"）
            writeUtf(out, toSectionCodes(text));
            out.writeInt(color);
            out.writeInt((int) cfg.getHwidMarqueeDurationMs());
            player.sendPluginMessage(VelocityEssentials.MARQUEE_CHANNEL, buffer.toByteArray());
        } catch (IOException ignored) {
            // 单条推送失败不影响正常聊天栏消息
        }
    }

    /** 下发主菜单右侧的更新日志（内容来自 pp-plugin/update-log.txt） */
    private void pushUpdateLog(Player player) {
        var updateLog = plugin.getUpdateLog();
        if (updateLog == null || updateLog.text().isBlank()) {
            return;
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            writeUtf(out, toSectionCodes(updateLog.text()));
            player.sendPluginMessage(VelocityEssentials.UPDATE_LOG_CHANNEL, buffer.toByteArray());
        } catch (IOException ignored) {
            // 更新日志下发失败不影响进服
        }
    }

    /** 下发窗口标题栏内容（空串表示只显示「澜屿」） */
    private void pushTitle(Player player, String text) {
        if (!modded.contains(player.getUniqueId())) {
            return;
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            // 客户端按 64 字符上限解码，超长会抛异常导致报文丢弃
            String content = text == null ? "" : text;
            writeUtf(out, content.length() > 64 ? content.substring(0, 64) : content);
            player.sendPluginMessage(VelocityEssentials.TITLE_CHANNEL, buffer.toByteArray());
        } catch (IOException ignored) {
            // 标题下发失败不影响进服
        }
    }

    /** 到 title.yml 里的间隔后随机换一条窗口标题，推给所有在线模组玩家 */
    private void rotateTitle() {
        var title = plugin.getTitleText();
        if (title == null) {
            return;
        }
        long interval = Math.max(1, title.intervalSeconds()) * 1000L;
        long now = System.currentTimeMillis();
        if (now - titleLastRotateMillis < interval) {
            return;
        }
        titleLastRotateMillis = now;
        String text = title.pickRandom();
        titleCurrent = text;
        for (Player online : plugin.getServer().getAllPlayers()) {
            pushTitle(online, text);
        }
    }

    /** 把 & 颜色码转为 § 颜色码（已含 § 的文本原样返回） */
    private static String toSectionCodes(String text) {
        if (text == null) {
            return "";
        }
        // 必须用 legacySection 输出 §，legacyAmpersand 输出的是 &，客户端会原样显示
        return text.indexOf('&') >= 0 ? section(text) : text;
    }

    /** 按 Minecraft 的 FriendlyByteBuf 格式写字符串：VarInt 长度 + UTF-8 */
    private static void writeUtf(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        int length = bytes.length;
        while ((length & ~0x7F) != 0) {
            out.writeByte((length & 0x7F) | 0x80);
            length >>>= 7;
        }
        out.writeByte(length);
        out.write(bytes);
    }

    public void close() {
        store.close();
        deviceKeys.close();
    }
}

