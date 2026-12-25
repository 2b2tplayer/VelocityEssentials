package com.bladehonor.ve.config;

import com.bladehonor.ve.VelocityEssentials;
import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 配置加载：玩法（modes）、消息（messages_xx.yml）、匹配参数与 Floodgate 匹配池设置
 */
public class VEConfig {

    /**
     * MOTD 的一条两行文本（每次 ping 从多条里随机选一条）。
     *
     * <p>{@code icon} 是这条 MOTD 专用的图标（文件名前缀 / {@code random}）；
     * 留空则沿用全局 {@code motd.icon}。
     */
    public record MotdEntry(String line1, String line2, String icon) {
    }

    /**
     * 一种玩法的服务器池：Java 池 + 基岩版（Floodgate）池 + 黑屋池（未绑定认证玩家用）。
     * <p>
     * 池是「服务器名 -&gt; 人数上限」的映射，此处的上限是<b>可选覆盖值</b>：
     * <ul>
     *   <li>配置了数字（映射写法）→ <b>覆盖</b>子服 ping 上报的上限</li>
     *   <li>没配置（列表写法，值为 null）→ 用子服 ping 上报的上限</li>
     * </ul>
     */
    public static class Mode {

        private final LinkedHashMap<String, Integer> javaServers = new LinkedHashMap<>();
        private final LinkedHashMap<String, Integer> bedrockServers = new LinkedHashMap<>();
        /** 黑屋匹配池（Java 版）：玩法的正常池里含需认证服务器、且玩家未绑定时使用 */
        private final LinkedHashMap<String, Integer> javaBlackServers = new LinkedHashMap<>();
        /** 黑屋匹配池（基岩版） */
        private final LinkedHashMap<String, Integer> bedrockBlackServers = new LinkedHashMap<>();

        public LinkedHashMap<String, Integer> getJavaServers() {
            return javaServers;
        }

        public LinkedHashMap<String, Integer> getBedrockServers() {
            return bedrockServers;
        }

        public LinkedHashMap<String, Integer> getJavaBlackServers() {
            return javaBlackServers;
        }

        public LinkedHashMap<String, Integer> getBedrockBlackServers() {
            return bedrockBlackServers;
        }

        /** 某个服务器名是否属于本玩法（四个池任一命中即可，用于"玩家已经在玩这个玩法了吗"的判断） */
        public boolean containsServer(String serverName) {
            return serverName != null && (javaServers.containsKey(serverName)
                    || bedrockServers.containsKey(serverName)
                    || javaBlackServers.containsKey(serverName)
                    || bedrockBlackServers.containsKey(serverName));
        }
    }

    private final VelocityEssentials plugin;
    private final Logger logger;
    /** 把新版本默认配置里新增的键自动补进服主那份旧文件（只增不改） */
    private final ConfigMerger merger;

    /**
     * 模块化配置文件：文件名 → 模块名。每个文件顶部都有 {@code enabled: true/false}，
     * 关掉后该模块的指令与功能不再注册/启动。
     */
    private static final Map<String, String> MODULE_FILES = new LinkedHashMap<>();

    static {
        MODULE_FILES.put("servers.yml", "servers");
        MODULE_FILES.put("match.yml", "match");
        MODULE_FILES.put("moderation.yml", "moderation");
        MODULE_FILES.put("social.yml", "social");
        MODULE_FILES.put("motd.yml", "motd");
        MODULE_FILES.put("hwid.yml", "hwid");
        MODULE_FILES.put("datastore.yml", "datastore");
        MODULE_FILES.put("partyandfriends.yml", "party");
    }

    /** 被 {@code enabled: false} 关掉的模块名 */
    private final Set<String> disabledModules = new LinkedHashSet<>();

    /** 玩法名 -> 服务器池，保持配置顺序 */
    private final Map<String, Mode> modes = new LinkedHashMap<>();
    /** 玩法名小写 -> 原玩法名，用于大小写不敏感匹配 */
    private final Map<String, String> modeIndex = new HashMap<>();
    /** /go 别名 -> Velocity 服务器名 */
    private final Map<String, String> goServers = new LinkedHashMap<>();
    /** /go 中标记为黑屋类型的别名（小写） */
    private final Set<String> goBlackroomAliases = new LinkedHashSet<>();
    /** /hub 大厅编号 -> Velocity 服务器名；例如 {1: lobby-main, 2: lobby-cn} */
    private final Map<String, String> hubs = new LinkedHashMap<>();
    /** 服务器黑名单：玩家从这些子服被踢时 → 直接踢出代理（不回 hub） */
    private final Set<String> kickBlacklist = new LinkedHashSet<>();
    /** 踢代理时显示的 title 主标题 */
    private String kickTitle = "&c你已被踢出服务器";
    /** 踢代理时显示的 subtitle；可用 %reason% 占位符 */
    private String kickSubtitle = "&7原因: %reason%";
    private final Map<String, String> messages = new HashMap<>();

    // ---------- 全服喊话 / 全服邀请 ----------
    private boolean shoutEnabled = true;
    private String shoutCommand = "hh";
    private List<String> shoutAliases = List.of();
    private String shoutPermission = "";
    private String shoutBypassPermission = "admin.velocityessentials.shout";
    private long shoutCooldownSeconds = 30;
    private int shoutMaxLength = 120;
    private String shoutFormat = "&e%player% &7> &f%message% &8(来自全服喊话)";

    private boolean inviteEnabled = true;
    private String inviteCommand = "yq";
    private List<String> inviteAliases = List.of();
    private String invitePermission = "";
    private String inviteBypassPermission = "admin.velocityessentials.invite";
    private long inviteCooldownSeconds = 60;
    private long inviteExpireSeconds = 120;
    private long inviteHideMinutes = 30;
    private String inviteFormat = "&e%player% &7> 玩家 &f%target% &7邀请加入 &b%mode%";
    private String inviteAcceptButton = "&a[同意]";
    private String inviteHideButton = "&7[30分钟不再显示该玩家邀请]";
    private String inviteExtraFormat = "&e%player% &7> &f%extra% &8(来自全服邀请)";
    private String inviteTitleMain = "&a已同意邀请";
    private String inviteTitleSub = "&7正在发送到 &b%mode%";

    private boolean ggEnabled = true;
    private String ggCommand = "gg";
    private List<String> ggAliases = List.of();
    private String ggPermission = "admin.velocityessentials.announce";
    private long ggCooldownSeconds = 5;
    private String ggFormat = "&c[公告] &f%content%";

    private boolean autoAnnounceEnabled = true;
    private long autoAnnounceIntervalSeconds = 300;
    private List<String> autoAnnounceMessages = List.of();

    // ---------- 称号（Playertitle 插件的 MySQL 库） ----------
    private boolean titleEnabled = true;
    private String titleMysqlHost = "127.0.0.1";
    private int titleMysqlPort = 3306;
    private String titleMysqlDatabase = "playertitle";
    private String titleMysqlUser = "root";
    private String titleMysqlPassword = "";
    private String titleTable = "title_player";
    private long titleCacheSeconds = 60;

    /** 最近一次 load() 是否成功；YAML 语法错误时为 false（此时保留旧配置） */
    private boolean lastLoadSuccess = true;

    private String lang = "zh_CN";
    private long matchDelayMs = 800;
    private long titleFadeIn = 200;
    private long titleStay = 1500;
    private long titleFadeOut = 400;
    private boolean blockPreConnect = true;
    /** 基岩版与 Java 版的默认匹配池策略（true = 分开）；玩家可用 /pp settings k 单独覆盖 */
    private boolean separatePools = true;
    /** 基岩版玩家名识别前缀，留空则只按 UUID 判定 */
    private String bedrockUsernamePrefix = ".";
    /** 子服在线人数刷新间隔（秒） */
    private long statsRefreshSeconds = 5;
    /** 单次 ping 超时（毫秒），超时则回退到代理内存计数 */
    private long statsPingTimeoutMs = 2000;
    /**
     * 【实验性】在线人数数据源：
     * <ul>
     *   <li>{@code ping}  —— 默认。取子服 ping 上报值，每 refresh-seconds 秒采样一次</li>
     *   <li>{@code proxy} —— 实验性。取代理内存实时计数（事件级精确），玩家跨服时立即广播</li>
     * </ul>
     * 注意：proxy 模式在多代理架构下只统计经由本代理的玩家，读数会偏低。
     */
    private boolean statsProxyOnlineSource = false;
    /** 【实验性】proxy 模式下，跨服广播的最小间隔（毫秒），防止高频切服时刷屏 */
    private long statsProxyBroadcastThrottleMs = 500;
    /** 拥挤阈值（百分比）：%subserver_state% 中在线达到上限的该比例即视为拥挤；0 = 关闭该档 */
    private int statsCrowdedPercent = 85;
    /** 命令补全白名单（这些命令名无论权限如何都显示给玩家补全） */
    private final Set<String> tabCompleteWhitelist = new LinkedHashSet<>();
    /** 命令补全免拦截服务器白名单：玩家在这些子服上时跳过补全过滤 */
    private final Set<String> tabCompleteServerWhitelist = new LinkedHashSet<>();
    /** 队长离线多少秒后自动解散队伍 */
    private long leaderOfflineDisbandSeconds = 300;

    // ---------- 组队 + 好友（partyandfriends.yml，结构仿 PartyAndFriends） ----------
    private int partyCodeMinLength = 4;
    private int partyCodeMaxLength = 6;
    private boolean partyDigitsOnly = true;
    private boolean partyRequireApproveDefault = true;
    private boolean partyAutoGatherDefault = true;
    private long partyInviteTimeoutSeconds = 60;
    private long partyJoinRequestTimeoutSeconds = 60;
    private boolean partyAutoJoinLeaderServer = true;
    /** 关掉"队长跨服自动拖动全队"（PAF: DisableAutomaticPartyServerSwitching） */
    private boolean partyDisableAutoLeaderSwitch = false;
    /** 入队后延迟多少秒再自动跟随队长（0 = 立即） */
    private long partyJoinDelaySeconds = 0;
    private int partyMaxPlayers = 0;
    private String partyNoLimitPermission = "";
    /** 权限节点 -> 额外人数（AddSlotsPermissions） */
    private final Map<String, Integer> partySlotPermissions = new LinkedHashMap<>();
    /** 队长进入这些服务器时不自动集合 */
    private final Set<String> partyNoAutoJoinServers = new LinkedHashSet<>();
    /** 在这些服务器上禁止使用组队 / 好友命令 */
    private final Set<String> partyDisabledServers = new LinkedHashSet<>();

    private long friendRequestTimeoutSeconds = 60;
    private int friendMaxFriends = 0;
    private int friendListPageSize = 10;
    private boolean friendShowServer = true;
    private boolean friendNotifyOnJoin = true;
    private boolean friendNotifyOnServerSwitch = false;

    private boolean pafGuiEnabled = true;
    private int pafFriendMenuSize = 54;
    private int pafPartyMenuLines = 5;
    private int pafSettingsMenuSize = 27;

    /** PAF 独立数据库配置；Host 为空时整体回退到 report.mysql */
    private String pafMysqlHost = "";
    private int pafMysqlPort = 3306;
    private boolean pafMysqlUseSsl = false;
    private String pafMysqlUser = "";
    private String pafMysqlPassword = "";
    private String pafMysqlDatabase = "";
    private String pafMysqlTablePrefix = "";

    private List<String> partyCommandNames = List.of("party", "zd");
    private List<String> friendCommandNames = List.of("friend", "hy");
    private List<String> replyCommandNames = List.of("reply", "r");
    private List<String> msgCommandNames = List.of("msg", "fmsg");

    // ---------- 封禁玩家重定向（小黑屋） ----------
    /** 是否启用"重进时被 LiteBans 拒绝 → 送进小黑屋" */
    private boolean banRedirectEnabled = false;
    /** 小黑屋服务器名（velocity.toml 里注册的名字） */
    private String banRedirectServer = "ban";
    /** 判定"这是封禁踢出"的关键词（小写，命中任意一个即可） */
    private final Set<String> banRedirectKeywords =
            new LinkedHashSet<>(java.util.List.of("封禁", "banned"));
    /** 送进小黑屋时给玩家的聊天栏提示（legacy & 颜色码，空字符串 = 不提示） */
    private String banRedirectMessage = "&c你已被封禁，正在送往封禁区…";
    /** 登录服名（velocity.toml 里注册的名字），供 /backlogin 从小黑屋返回 */
    private String banRedirectLoginServer = "login";

    // ---------- F3 服务器品牌 ----------
    /** 是否接管 minecraft:brand（F3 里显示的服务器品牌） */
    private boolean serverBrandEnabled = true;
    /** 品牌文本（legacy & 颜色码）；留空则不接管 */
    private String serverBrandText = "&b&l澜屿群组服务器！3.0";

    // ---------- MOTD（服务器列表的两行描述） ----------
    private boolean motdEnabled = true;
    /** 多条 MOTD，每次 ping 随机选一条 */
    private final List<MotdEntry> motdEntries = new ArrayList<>();
    /** 图标：空 = 不接管；random = 从 icons 目录随机；其它 = 图标文件名（不含 .png） */
    private String motdIcon = "";
    /** 图标目录（相对 plugins/VelocityEssentials） */
    private String motdIconsFolder = "motd-icons";
    /** 显示的最大人数；<= 0 表示沿用代理实际值 */
    private int motdMaxPlayers = 0;
    /** 玩家数显示为 ??? */
    private boolean motdHidePlayerCount = false;
    /** 不在悬停列表里显示在线玩家名 */
    private boolean motdDisablePlayerListHover = true;
    /** &lt;center&gt; 的居中宽度（像素）；客户端 MOTD 区域约 320px */
    private int motdCenterWidth = 320;

    // ---------- 维护模式 ----------
    /** 首次生成 maintenance.yml 时的初始开关 */
    private boolean maintenanceEnabledOnStart = false;
    /** 首次生成 maintenance.yml 时的初始白名单 */
    private final List<String> maintenanceWhitelist = new ArrayList<>();
    /** 维护时 MOTD 两行文案（MiniMessage） */
    private String maintenanceLine1 = "";
    private String maintenanceLine2 = "";
    /** 维护时使用的图标（文件名，不含 .png）；空则沿用 motd.icon */
    private String maintenanceIcon = "maintenance";
    /** 被挡在门外时玩家看到的提示（& 颜色码） */
    private String maintenanceKickMessage = "&b澜屿»&c服务器正在维护，暂时无法进入，请稍后再试。";

    // ---------- LiteBans 数据库（只读，供 %ban_xxx% 变量） ----------
    private boolean litebansMysqlEnabled = false;
    private String litebansMysqlHost = "";
    private int litebansMysqlPort = 3306;
    private String litebansMysqlDatabase = "ban";
    private String litebansMysqlUser = "";
    private String litebansMysqlPassword = "";
    private String litebansMysqlTablePrefix = "litebans_";
    private long litebansMysqlCacheSeconds = 5;
    private String litebansMysqlTimezone = "Asia/Shanghai";

    // ---------- IP 累计封禁自动联动 ----------
    /** 同一 IP 累计被封禁多少次后自动下发 /tempbanip（默认 10） */
    private int ipBanThreshold = 10;

    // ---------- 举报存储（MySQL）与 /gm1 举报管理 ----------
    /** MySQL 主机；留空 = 不启用持久化存储（举报仍会广播，但 /gm1 列表与超时清理不可用） */
    private String reportMysqlHost = "";
    private int reportMysqlPort = 3306;
    private String reportMysqlDatabase = "minecraft";
    private String reportMysqlUser = "root";
    private String reportMysqlPassword = "";
    private String reportMysqlTablePrefix = "ve_";
    private boolean reportMysqlUseSsl = false;
    /** 被举报人多少秒内没有收到新举报 → 自动清除其举报记录 */
    private long reportTargetExpireSeconds = 1800;
    /** 举报人离线满多少秒 → 删除其举报记录 */
    private long reportReporterOfflineExpireSeconds = 3600;
    /** 一个举报人同时最多保留几条有效举报（不同被举报人） */
    private int reportMaxActivePerReporter = 3;
    /** 清理任务执行间隔（秒） */
    private long reportCleanupIntervalSeconds = 60;

    // ---------- 客户端模组 / 硬件指纹（HWID） ----------
    /** 总开关：关掉后不校验模组、不记录 HWID */
    private boolean hwidEnabled = true;
    /**
     * 未检测到模组的处理方式：
     * <ul>
     *   <li>1 = 不检测</li>
     *   <li>2 = 静默限到黑屋匹配（与 HWID 黑名单一致，不踢出）</li>
     *   <li>3 = 直接踢出</li>
     * </ul>
     * 白名单与豁免权限在所有模式下都不受影响，基岩版玩家始终跳过。
     */
    private int hwidModCheckMode = 1;
    /** 是否要求客户端通过专用通道的挑战应答（防止伪造报文冒充装模组） */
    private boolean hwidRequireAuth = true;
    /** 等待客户端上报 HWID 的宽限秒数 */
    private long hwidGraceSeconds = 12;
    /** 没装模组被踢时的提示 */
    private String hwidKickMessage = "&b澜屿&7»&c 请先安装澜屿客户端模组再进入服务器。";
    /** 免检玩家名（小写） */
    private final Set<String> hwidBypassPlayers = new LinkedHashSet<>();
    /** 免检权限节点；空 = 不启用 */
    private String hwidBypassPermission = "admin.velocityessentials.hwid";
    /** 基岩版玩家跳过检查 */
    private boolean hwidSkipBedrock = true;
    /** HWID 被封禁时禁止执行的命令（小写）；跨服限制走"只进黑屋 + /go 不可用"，不按服务器拦 */
    private final Set<String> hwidBlockedCommands = new LinkedHashSet<>();
    /** 举报联动：仅当被举报人 HWID 已在黑名单时才下发 tempban */
    private boolean hwidBanOnReport = true;
    /** 举报联动封禁时长（LiteBans 写法，如 30d） */
    private String hwidBanOnReportDuration = "30d";
    /** 举报联动封禁理由 */
    private String hwidBanOnReportReason = "不安全的账户";
    /** 进入正式子服时是否弹设备信息收集确认 */
    private boolean hwidConsentPrompt = true;
    /** 与 LiteBans 同步封禁状态的间隔（秒）；0 = 关闭 */
    private long hwidSyncSeconds = 60;
    // HWID 落库复用 report.mysql（举报 / 队伍同一套库），只新增两张表，不再单独配库
    /** 跑马灯推送 */
    private boolean hwidMarqueeEnabled = true;
    private long hwidMarqueeDurationMs = 8000;
    private int hwidMarqueeShoutColor = 0xFFFF55;
    private int hwidMarqueeInviteColor = 0x55FFFF;
    private int hwidMarqueeAnnounceColor = 0xFF5555;

    public VEConfig(VelocityEssentials plugin) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.merger = new ConfigMerger(this.logger);
    }

    /** 加载配置文件与语言文件 */
    public void load() {
        Path dir = plugin.getDataDirectory();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            logger.error("无法创建配置目录: {}", e.getMessage());
        }

        Path configFile = dir.resolve("config.yml");
        copyDefault(configFile, "config.yml");
        mergeMissing(configFile, "config.yml");

        lastLoadSuccess = true;
        try {
            // 模块化配置：每个模块一个文件，加载时合并成同一棵根 map，解析逻辑保持不变。
            // 排在后面的文件会覆盖同名顶层键（正常拆分不会重复，重复时记一条警告）。
            Map<String, Object> root = new LinkedHashMap<>();
            readInto(root, configFile, true);
            for (String module : MODULE_FILES.keySet()) {
                Path file = dir.resolve(module);
                copyDefault(file, module);
                mergeMissing(file, module);
                if (!readModuleEnabled(file)) {
                    disabledModules.add(MODULE_FILES.get(module));
                    logger.info("模块 {} 已关闭（enabled: false），相关指令与功能不会启用", module);
                }
                readInto(root, file, false);
            }

            this.lang = String.valueOf(root.getOrDefault("lang", "zh_CN"));

            // 匹配参数
            if (root.get("match") instanceof Map<?, ?> match) {
                this.matchDelayMs = getLong(match, "match-delay-ms", matchDelayMs);
                this.titleFadeIn = getLong(match, "title-fade-in", titleFadeIn);
                this.titleStay = getLong(match, "title-stay", titleStay);
                this.titleFadeOut = getLong(match, "title-fade-out", titleFadeOut);
            }

            // 跨服兜底拦截开关
            if (root.get("server-guard") instanceof Map<?, ?> guard
                    && guard.get("block-preconnect") instanceof Boolean b) {
                this.blockPreConnect = b;
            }

            // Floodgate 匹配池设置
            if (root.get("floodgate") instanceof Map<?, ?> fg) {
                if (fg.get("separate-pools") instanceof Boolean b) {
                    this.separatePools = b;
                }
                if (fg.get("username-prefix") instanceof String s) {
                    this.bedrockUsernamePrefix = s;
                }
            }

            // 在线人数采集
            if (root.get("stats") instanceof Map<?, ?> stats) {
                this.statsRefreshSeconds =
                        Math.max(1, getLong(stats, "refresh-seconds", statsRefreshSeconds));
                this.statsPingTimeoutMs =
                        Math.max(100, getLong(stats, "ping-timeout-ms", statsPingTimeoutMs));
                // 【实验性】在线人数数据源：ping（默认）/ proxy
                Object source = stats.get("online-source");
                if (source instanceof String s) {
                    this.statsProxyOnlineSource = s.trim().equalsIgnoreCase("proxy");
                }
                this.statsProxyBroadcastThrottleMs = Math.max(0, getLong(stats,
                        "proxy-broadcast-throttle-ms", statsProxyBroadcastThrottleMs));
                this.statsCrowdedPercent = (int) Math.max(0, Math.min(100, getLong(stats,
                        "crowded-percent", statsCrowdedPercent)));
            }

            // 玩法列表
            parseModes(root.get("modes"));

            // /go 快速传送别名
            parseGoServers(root.get("go-servers"));
            parseGoBlackroomAliases(root.get("go-blackroom-aliases"));
            parseGoBlackroomAliases(root.get("go-blackroom"));

            // /hub 大厅编号映射
            parseHubs(root.get("hubs"));

            // 全服喊话 / 全服邀请 / 公告
            parseSocial(root.get("social"));

            // 称号（PlayerTitle 的 MySQL 库）
            parsePlayertitle(root.get("playertitle"));

            // 客户端模组 / 硬件指纹（HWID）
            parseHwid(root.get("hwid"));

            // 组队 + 好友（partyandfriends.yml）
            parsePartyAndFriends(root);

            // 举报存储（MySQL）与超时清理
            if (root.get("report") instanceof Map<?, ?> report) {
                if (report.get("mysql") instanceof Map<?, ?> my) {
                    this.reportMysqlHost = getString(my, "host", reportMysqlHost).trim();
                    this.reportMysqlPort = (int) getLong(my, "port", reportMysqlPort);
                    this.reportMysqlDatabase = getString(my, "database", reportMysqlDatabase).trim();
                    this.reportMysqlUser = getString(my, "user", reportMysqlUser).trim();
                    this.reportMysqlPassword = getString(my, "password", reportMysqlPassword);
                    this.reportMysqlTablePrefix = getString(my, "table-prefix",
                            reportMysqlTablePrefix).trim().toLowerCase(Locale.ROOT);
                    if (my.get("use-ssl") instanceof Boolean b) {
                        this.reportMysqlUseSsl = b;
                    }
                }
                this.reportTargetExpireSeconds = Math.max(60, getLong(report,
                        "target-expire-seconds", reportTargetExpireSeconds));
                this.reportReporterOfflineExpireSeconds = Math.max(60, getLong(report,
                        "reporter-offline-expire-seconds", reportReporterOfflineExpireSeconds));
                this.reportMaxActivePerReporter = (int) Math.max(1, getLong(report,
                        "max-active-per-reporter", reportMaxActivePerReporter));
                this.reportCleanupIntervalSeconds = Math.max(10, getLong(report,
                        "cleanup-interval-seconds", reportCleanupIntervalSeconds));
                logger.info("举报存储: host={}, database={}, 被举报人超时={}s, 举报人离线超时={}s, 单人上限={}",
                        reportMysqlHost.isEmpty() ? "（未配置，持久化关闭）" : reportMysqlHost,
                        reportMysqlDatabase, reportTargetExpireSeconds,
                        reportReporterOfflineExpireSeconds, reportMaxActivePerReporter);
            }

            // 服务器黑名单（被踢时直接踢代理）
            parseKickBlacklist(root.get("kick-blacklist"));
            // 踢代理显示的标题/副标题
            if (root.get("kick-message") instanceof Map<?, ?> km) {
                if (km.get("title") instanceof String s && !s.isBlank()) {
                    this.kickTitle = s;
                }
                if (km.get("subtitle") instanceof String s && !s.isBlank()) {
                    this.kickSubtitle = s;
                }
            }

            // IP 累计封禁自动联动：同一 IP 累计封禁达到阈值 → 自动 /tempbanip
            if (root.get("ip-ban") instanceof Map<?, ?> ib) {
                this.ipBanThreshold = (int) Math.max(1, getLong(ib, "threshold", ipBanThreshold));
            }

            // 封禁玩家重定向（小黑屋）
            if (root.get("ban-redirect") instanceof Map<?, ?> br) {
                if (br.get("enabled") instanceof Boolean b) {
                    this.banRedirectEnabled = b;
                }
                if (br.get("server") instanceof String s && !s.isBlank()) {
                    this.banRedirectServer = s.trim();
                }
                if (br.get("keywords") instanceof List<?> list && !list.isEmpty()) {
                    banRedirectKeywords.clear();
                    for (Object item : list) {
                        String kw = String.valueOf(item).trim();
                        if (!kw.isEmpty()) {
                            banRedirectKeywords.add(kw.toLowerCase(Locale.ROOT));
                        }
                    }
                }
                if (br.get("message") instanceof String s) {
                    this.banRedirectMessage = s;
                }
                if (br.get("login-server") instanceof String s && !s.isBlank()) {
                    this.banRedirectLoginServer = s.trim();
                }
                if (banRedirectEnabled) {
                    logger.info("封禁重定向已启用：小黑屋 = {}，判定关键词 = {}",
                            banRedirectServer, banRedirectKeywords);
                }
            }

            // LiteBans 数据库（只读）：封禁信息由代理统一查询后推送给子服，
            // 子服不再各自配数据库，也不需要打包 MySQL 驱动。
            if (root.get("litebans-mysql") instanceof Map<?, ?> lb) {
                if (lb.get("enabled") instanceof Boolean b) {
                    this.litebansMysqlEnabled = b;
                }
                if (lb.get("host") instanceof String s) {
                    this.litebansMysqlHost = s.trim();
                }
                if (lb.get("port") instanceof Number n) {
                    this.litebansMysqlPort = n.intValue();
                }
                if (lb.get("database") instanceof String s && !s.isBlank()) {
                    this.litebansMysqlDatabase = s.trim();
                }
                if (lb.get("user") instanceof String s) {
                    this.litebansMysqlUser = s;
                }
                if (lb.get("password") instanceof String s) {
                    this.litebansMysqlPassword = s;
                }
                if (lb.get("table-prefix") instanceof String s) {
                    this.litebansMysqlTablePrefix = s;
                }
                if (lb.get("cache-seconds") instanceof Number n) {
                    this.litebansMysqlCacheSeconds = n.longValue();
                }
                if (lb.get("timezone") instanceof String s && !s.isBlank()) {
                    this.litebansMysqlTimezone = s.trim();
                }
                if (litebansMysqlEnabled && litebansMysqlHost.isEmpty()) {
                    logger.warn("litebans-mysql.enabled = true 但 host 为空，封禁变量将不可用");
                }
            }

            // F3 服务器品牌（minecraft:brand）
            if (root.get("server-brand") instanceof Map<?, ?> sb) {
                if (sb.get("enabled") instanceof Boolean b) {
                    this.serverBrandEnabled = b;
                }
                if (sb.get("text") instanceof String s) {
                    this.serverBrandText = s;
                }
            }
            if (serverBrandEnabled && serverBrandText.isBlank()) {
                logger.info("server-brand.text 为空，不接管 F3 品牌（沿用于子服自带品牌）");
            }

            // MOTD（服务器列表两行描述 / 图标 / 人数显示）
            parseMotd(root.get("motd"));

            // 维护模式（开关与白名单以 maintenance.yml 为准，这里的值只在首次生成时使用）
            parseMaintenance(root.get("maintenance"));

            // 命令补全白名单
            tabCompleteWhitelist.clear();
            tabCompleteServerWhitelist.clear();
            Object tcNode = root.get("command-tabcomplete");
            if (tcNode instanceof Map<?, ?> tcMap) {
                if (tcMap.get("whitelist") instanceof List<?> list) {
                    for (Object item : list) {
                        tabCompleteWhitelist.add(String.valueOf(item).toLowerCase(Locale.ROOT));
                    }
                }
                if (tcMap.get("server-whitelist") instanceof List<?> list) {
                    for (Object item : list) {
                        tabCompleteServerWhitelist.add(String.valueOf(item).toLowerCase(Locale.ROOT));
                    }
                }
            }
            if (!tabCompleteWhitelist.isEmpty()) {
                logger.info("命令补全白名单: {}", tabCompleteWhitelist);
            }
            if (!tabCompleteServerWhitelist.isEmpty()) {
                logger.info("命令补全免拦截服务器: {}", tabCompleteServerWhitelist);
            }

            if (modes.isEmpty()) {
                logger.warn("config.yml 中未配置任何玩法（modes 为空），请先配置再使用 /pp");
            }

            // 模块总开关：enabled: false 的模块，其内部功能标志一并关闭
            if (!isModuleEnabled("social")) {
                shoutEnabled = false;
                inviteEnabled = false;
                ggEnabled = false;
                autoAnnounceEnabled = false;
            }
            if (!isModuleEnabled("motd")) {
                motdEnabled = false;
            }
            if (!isModuleEnabled("hwid")) {
                hwidEnabled = false;
            }
            if (!isModuleEnabled("moderation")) {
                banRedirectEnabled = false;
                kickBlacklist.clear();
            }
        } catch (Exception e) {
            lastLoadSuccess = false;
            logger.error("读取 config.yml 失败（保留原有配置，请检查 YAML 语法）: {}", e.getMessage());
        }

        loadMessages();
    }

    /**
     * 解析玩法列表，支持两种写法：
     * 1) 嵌套（推荐）：
     *    modes:
     *      生存:
     *        servers: {survival-1: 100}                # Java 正常池
     *        bedrock-servers: {survival-be-1: 100}     # 基岩版正常池
     *        black-servers: {survival-black-1: 100}    # Java 黑屋池（未绑定玩家）
     *        bedrock-black-servers: {survival-black-be-1: 100}  # 基岩版黑屋池
     * 2) 扁平（旧格式，等同于只配置 servers/Java 池）：
     *    modes:
     *      生存:
     *        survival-1: 100
     */
    private void parseModes(Object rawModesNode) {
        // 先解析到临时结构，最后整体替换；解析中途抛异常时旧玩法配置不受影响
        Map<String, Mode> parsed = new LinkedHashMap<>();
        Map<String, String> parsedIndex = new HashMap<>();
        if (!(rawModesNode instanceof Map<?, ?> rawModes)) {
            swapModes(parsed, parsedIndex);
            return;
        }
        for (Map.Entry<?, ?> entry : rawModes.entrySet()) {
            String modeName = String.valueOf(entry.getKey());
            Mode mode = new Mode();

            if (entry.getValue() instanceof List<?> list) {
                // 玩法直接写成服务器列表：生存: [survival-1, survival-2]
                readServers(list, mode.javaServers);
            } else if (entry.getValue() instanceof Map<?, ?> raw) {
                // 出现子节点（Map 或 List）说明是嵌套写法（servers / bedrock-servers / ...）
                boolean nested = false;
                for (Object value : raw.values()) {
                    if (value instanceof Map || value instanceof List) {
                        nested = true;
                        break;
                    }
                }
                if (nested) {
                    readServers(raw.get("servers"), mode.javaServers);
                    readServers(raw.get("bedrock-servers"), mode.bedrockServers);
                    readServers(raw.get("black-servers"), mode.javaBlackServers);
                    readServers(raw.get("bedrock-black-servers"), mode.bedrockBlackServers);
                } else {
                    // 旧扁平写法：生存: {survival-1: 100}，全部当作 Java 正常池
                    readServers(raw, mode.javaServers);
                }
            }

            parsed.put(modeName, mode);
            parsedIndex.put(modeName.toLowerCase(Locale.ROOT), modeName);
        }
        swapModes(parsed, parsedIndex);
    }

    /** 原子替换玩法表：解析成功才整体替换，失败时保留旧配置 */
    private void swapModes(Map<String, Mode> parsed, Map<String, String> parsedIndex) {
        modes.clear();
        modes.putAll(parsed);
        modeIndex.clear();
        modeIndex.putAll(parsedIndex);
    }

    /**
     * 读取服务器池，支持两种写法：
     * <pre>
     * servers:              # 列表写法（推荐）：不写人数，上限直接用子服 ping 上报的值
     *   - survival-1
     *   - survival-2
     *
     * servers:              # 映射写法：数字为该服人数上限，会覆盖子服 ping 上报的值
     *   survival-1: 100
     * </pre>
     */
    private void readServers(Object node, Map<String, Integer> target) {
        if (node instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    target.put(String.valueOf(item), null);   // null = 未配置上限，用子服上报值
                }
            }
            return;
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                int max = e.getValue() instanceof Number n ? n.intValue() : 100;
                target.put(String.valueOf(e.getKey()), max);
            }
        }
    }

    /**
     * 解析 /go 别名映射：alias -> velocity server name。
     *
     * <p>支持两种写法：
     * <pre>
     * go-servers:
     *   1:
     *     server: "blackroom-1"
     *     blackroom: true
     *   2: "normal-1"
     * </pre>
     * 也兼容旧写法 {@code alias: "server"}；没有标记 blackroom 的别名都是普通 go。
     */
    private void parseGoServers(Object raw) {
        goServers.clear();
        goBlackroomAliases.clear();
        if (!(raw instanceof Map<?, ?> map)) {
            return;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String alias = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            String target = "";
            boolean blackroom = false;
            if (value instanceof Map<?, ?> detail) {
                Object server = detail.containsKey("server") ? detail.get("server")
                        : detail.containsKey("target") ? detail.get("target") : detail.get("name");
                target = server == null ? "" : String.valueOf(server).trim();
                Object br = detail.get("blackroom");
                if (br instanceof Boolean b) {
                    blackroom = b;
                } else if (br instanceof String s) {
                    blackroom = s.equalsIgnoreCase("true") || s.equalsIgnoreCase("yes") || s.equals("黑屋");
                }
                Object type = detail.containsKey("type") ? detail.get("type") : detail.get("kind");
                if (type instanceof String s
                        && (s.equalsIgnoreCase("blackroom") || s.equalsIgnoreCase("br") || s.equals("黑屋"))) {
                    blackroom = true;
                }
            } else if (value != null) {
                target = String.valueOf(value).trim();
            }
            if (!target.isEmpty()) {
                goServers.put(alias, target);
                if (blackroom) {
                    goBlackroomAliases.add(alias.toLowerCase(Locale.ROOT));
                }
            }
        }
        if (!goServers.isEmpty()) {
            logger.info("已加载 {} 条 /go 快速传送别名: {}（黑屋别名: {}）",
                    goServers.size(), goServers.keySet(), goBlackroomAliases);
        }
    }

    /** 额外标记黑屋 go 别名：兼容列表 [1, 2] 或映射 {1: true} */
    private void parseGoBlackroomAliases(Object raw) {
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    goBlackroomAliases.add(String.valueOf(item).trim().toLowerCase(Locale.ROOT));
                }
            }
        } else if (raw instanceof Map<?, ?> map) {
            for (Object key : map.keySet()) {
                goBlackroomAliases.add(String.valueOf(key).trim().toLowerCase(Locale.ROOT));
            }
        }
        if (!goBlackroomAliases.isEmpty()) {
            logger.info("已加载 {} 个黑屋 /go 别名: {}", goBlackroomAliases.size(), goBlackroomAliases);
        }
    }

    /** 解析 /hub 大厅编号映射：number(string) -> velocity server name */
    private void parseHubs(Object raw) {
        hubs.clear();
        if (!(raw instanceof Map<?, ?> map)) {
            return;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String num = String.valueOf(entry.getKey());
            String target = entry.getValue() == null ? "" : String.valueOf(entry.getValue());
            if (!target.isEmpty()) {
                hubs.put(num, target);
            }
        }
        if (!hubs.isEmpty()) {
            logger.info("已加载 {} 个大厅编号: {}", hubs.size(), hubs);
        }
    }

    /** 解析服务器黑名单（被踢时直接踢代理的服务器名列表） */
    private void parseKickBlacklist(Object raw) {
        kickBlacklist.clear();
        if (!(raw instanceof List<?> list)) {
            return;
        }
        for (Object item : list) {
            kickBlacklist.add(String.valueOf(item).toLowerCase(Locale.ROOT));
        }
        if (!kickBlacklist.isEmpty()) {
            logger.info("服务器踢代理黑名单: {}", kickBlacklist);
        }
    }

    /**
     * 解析 motd 节。
     *
     * <p>两种写法都支持：
     * <ul>
     *   <li>{@code entries} 是字符串列表 —— 用 {@code \n} 分成两行；</li>
     *   <li>{@code entries} 是映射列表 —— 每项写 {@code line1} / {@code line2}。</li>
     * </ul>
     */
    private void parseMotd(Object raw) {
        motdEntries.clear();
        motdEnabled = true;
        motdIcon = "";
        motdMaxPlayers = 0;
        motdHidePlayerCount = false;
        motdDisablePlayerListHover = true;
        if (!(raw instanceof Map<?, ?> map)) {
            return;
        }
        if (map.get("enabled") instanceof Boolean b) {
            motdEnabled = b;
        }
        motdIcon = getString(map, "icon", "").trim();
        motdIconsFolder = getString(map, "icons-folder", "motd-icons").trim();
        if (map.get("max-players") instanceof Number n) {
            motdMaxPlayers = n.intValue();
        }
        if (map.get("hide-player-count") instanceof Boolean b) {
            motdHidePlayerCount = b;
        }
        if (map.get("disable-player-list-hover") instanceof Boolean b) {
            motdDisablePlayerListHover = b;
        }
        if (map.get("center-width") instanceof Number n) {
            motdCenterWidth = Math.max(40, Math.min(1000, n.intValue()));
        }
        if (!(map.get("entries") instanceof List<?> list)) {
            return;
        }
        for (Object item : list) {
            if (item instanceof Map<?, ?> entry) {
                String l1 = getString(entry, "line1", "");
                String l2 = getString(entry, "line2", "");
                // 单条图标：留空沿用全局；可写 random 或图标文件名
                String icon = getString(entry, "icon", "").trim();
                if (!l1.isBlank() || !l2.isBlank()) {
                    motdEntries.add(new MotdEntry(l1, l2, icon));
                }
                continue;
            }
            if (item instanceof String s) {
                String[] parts = s.split("\n", 2);
                String l1 = parts[0];
                String l2 = parts.length > 1 ? parts[1] : "";
                if (!l1.isBlank() || !l2.isBlank()) {
                    motdEntries.add(new MotdEntry(l1, l2, ""));
                }
            }
        }
        if (motdEnabled && motdEntries.isEmpty()) {
            logger.warn("motd.entries 为空，MOTD 保持原样（沿用子服 / 代理默认）");
        }
    }

    /** 解析 maintenance 节（开关与白名单仅作为首次生成 maintenance.yml 的初始值） */
    private void parseMaintenance(Object raw) {
        maintenanceWhitelist.clear();
        if (!(raw instanceof Map<?, ?> map)) {
            return;
        }
        if (map.get("enabled") instanceof Boolean b) {
            maintenanceEnabledOnStart = b;
        }
        if (map.get("whitelist") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s && !s.isBlank()) {
                    maintenanceWhitelist.add(s.trim());
                }
            }
        }
        if (map.get("motd") instanceof Map<?, ?> motd) {
            maintenanceLine1 = getString(motd, "line1", "");
            maintenanceLine2 = getString(motd, "line2", "");
        }
        maintenanceIcon = getString(map, "icon", "maintenance");
        maintenanceKickMessage = getString(map, "kick-message", maintenanceKickMessage);
    }

    /** 解析 social 节：全服喊话 / 全服邀请 */
    private void parseSocial(Object raw) {
        if (!(raw instanceof Map<?, ?> social)) {
            return;
        }
        if (social.get("shout") instanceof Map<?, ?> shout) {
            if (shout.get("enabled") instanceof Boolean b) shoutEnabled = b;
            shoutCommand = getString(shout, "command", shoutCommand).trim();
            shoutAliases = readStringList(shout.get("aliases"));
            shoutPermission = getString(shout, "permission", shoutPermission).trim();
            shoutBypassPermission = getString(shout, "bypass-cooldown-permission",
                    shoutBypassPermission).trim();
            shoutCooldownSeconds = Math.max(0, getLong(shout, "cooldown-seconds", shoutCooldownSeconds));
            shoutMaxLength = (int) Math.max(1, getLong(shout, "max-length", shoutMaxLength));
            shoutFormat = getString(shout, "format", shoutFormat);
        }
        if (social.get("invite") instanceof Map<?, ?> invite) {
            if (invite.get("enabled") instanceof Boolean b) inviteEnabled = b;
            inviteCommand = getString(invite, "command", inviteCommand).trim();
            inviteAliases = readStringList(invite.get("aliases"));
            invitePermission = getString(invite, "permission", invitePermission).trim();
            inviteBypassPermission = getString(invite, "bypass-cooldown-permission",
                    inviteBypassPermission).trim();
            inviteCooldownSeconds = Math.max(0, getLong(invite, "cooldown-seconds", inviteCooldownSeconds));
            inviteExpireSeconds = Math.max(5, getLong(invite, "expire-seconds", inviteExpireSeconds));
            inviteHideMinutes = Math.max(1, getLong(invite, "hide-minutes", inviteHideMinutes));
            inviteFormat = getString(invite, "format", inviteFormat);
            inviteAcceptButton = getString(invite, "button-accept", inviteAcceptButton);
            inviteHideButton = getString(invite, "button-hide", inviteHideButton);
            inviteExtraFormat = getString(invite, "extra-format", inviteExtraFormat);
            inviteTitleMain = getString(invite, "title-main", inviteTitleMain);
            inviteTitleSub = getString(invite, "title-sub", inviteTitleSub);
        }
        if (social.get("gg") instanceof Map<?, ?> gg) {
            if (gg.get("enabled") instanceof Boolean b) ggEnabled = b;
            ggCommand = getString(gg, "command", ggCommand).trim();
            ggAliases = readStringList(gg.get("aliases"));
            ggPermission = getString(gg, "permission", ggPermission).trim();
            ggCooldownSeconds = Math.max(0, getLong(gg, "cooldown-seconds", ggCooldownSeconds));
            ggFormat = getString(gg, "format", ggFormat);
        }
        if (social.get("auto-announce") instanceof Map<?, ?> auto) {
            if (auto.get("enabled") instanceof Boolean b) autoAnnounceEnabled = b;
            autoAnnounceIntervalSeconds =
                    Math.max(5, getLong(auto, "interval-seconds", autoAnnounceIntervalSeconds));
            autoAnnounceMessages = readStringList(auto.get("messages"));
        }
    }

    /** 解析 playertitle 节：称号数据库连接 */
    private void parsePlayertitle(Object raw) {
        if (!(raw instanceof Map<?, ?> title)) return;
        if (title.get("enabled") instanceof Boolean b) titleEnabled = b;
        titleMysqlHost = getString(title, "host", titleMysqlHost).trim();
        titleMysqlPort = (int) getLong(title, "port", titleMysqlPort);
        titleMysqlDatabase = getString(title, "database", titleMysqlDatabase).trim();
        titleMysqlUser = getString(title, "user", titleMysqlUser).trim();
        titleMysqlPassword = getString(title, "password", titleMysqlPassword);
        titleTable = getString(title, "table", titleTable).trim();
        titleCacheSeconds = Math.max(5, getLong(title, "cache-seconds", titleCacheSeconds));
    }

    public boolean isTitleEnabled() { return titleEnabled; }
    public String getTitleMysqlHost() { return titleMysqlHost; }
    public int getTitleMysqlPort() { return titleMysqlPort; }
    public String getTitleMysqlDatabase() { return titleMysqlDatabase; }
    public String getTitleMysqlUser() { return titleMysqlUser; }
    public String getTitleMysqlPassword() { return titleMysqlPassword; }
    public String getTitleTable() { return titleTable; }
    public long getTitleCacheSeconds() { return titleCacheSeconds; }

    /** 解析 hwid 节：模组校验开关、HWID 黑名单拦截范围与落库连接 */
    private void parseHwid(Object raw) {
        if (!(raw instanceof Map<?, ?> hwid)) {
            return;
        }
        if (hwid.get("enabled") instanceof Boolean b) {
            hwidEnabled = b;
        }
        // require-mod 已废弃：不再读取，仅提示改用 mod-check-mode
        if (hwid.containsKey("require-mod")) {
            logger.warn("hwid.yml 的 require-mod 已废弃并被忽略，请改用 mod-check-mode（1 不检测 / 2 黑屋 / 3 踢出）");
        }
        int mode = (int) getLong(hwid, "mod-check-mode", hwidModCheckMode);
        hwidModCheckMode = Math.max(1, Math.min(3, mode));
        if (hwid.get("require-auth") instanceof Boolean b) {
            hwidRequireAuth = b;
        }
        hwidGraceSeconds = Math.max(3, getLong(hwid, "grace-seconds", hwidGraceSeconds));
        hwidKickMessage = getString(hwid, "kick-message", hwidKickMessage);
        hwidBypassPlayers.clear();
        for (String name : readStringList(hwid.get("bypass-players"))) {
            hwidBypassPlayers.add(name.toLowerCase(Locale.ROOT));
        }
        hwidBypassPermission = getString(hwid, "bypass-permission", hwidBypassPermission).trim();
        if (hwid.get("skip-bedrock") instanceof Boolean b) {
            hwidSkipBedrock = b;
        }
        hwidBlockedCommands.clear();
        for (String command : readStringList(hwid.get("blocked-commands"))) {
            hwidBlockedCommands.add(command.toLowerCase(Locale.ROOT));
        }
        if (hwid.get("ban-on-report") instanceof Boolean b) {
            hwidBanOnReport = b;
        }
        hwidBanOnReportDuration = getString(hwid, "ban-on-report-duration", hwidBanOnReportDuration).trim();
        hwidBanOnReportReason = getString(hwid, "ban-on-report-reason", hwidBanOnReportReason).trim();
        if (hwid.get("consent-prompt") instanceof Boolean b) {
            hwidConsentPrompt = b;
        }

        hwidSyncSeconds = Math.max(0, getLong(hwid, "sync-seconds", hwidSyncSeconds));
        if (hwid.get("marquee") instanceof Map<?, ?> mq) {
            if (mq.get("enabled") instanceof Boolean b) {
                hwidMarqueeEnabled = b;
            }
            hwidMarqueeDurationMs = Math.max(1000, getLong(mq, "duration-ms", hwidMarqueeDurationMs));
            if (mq.get("shout-color") instanceof Number n) hwidMarqueeShoutColor = n.intValue();
            if (mq.get("invite-color") instanceof Number n) hwidMarqueeInviteColor = n.intValue();
            if (mq.get("announce-color") instanceof Number n) hwidMarqueeAnnounceColor = n.intValue();
        }
    }

    public boolean isHwidEnabled() { return hwidEnabled; }
    /** 模组检测模式：1 不检测 / 2 黑屋匹配 / 3 踢出 */
    public int getHwidModCheckMode() { return hwidModCheckMode; }
    public boolean isHwidRequireAuth() { return hwidRequireAuth; }
    public long getHwidGraceSeconds() { return hwidGraceSeconds; }
    public String getHwidKickMessage() { return hwidKickMessage; }
    public Set<String> getHwidBypassPlayers() { return hwidBypassPlayers; }
    public String getHwidBypassPermission() { return hwidBypassPermission; }
    public boolean isHwidSkipBedrock() { return hwidSkipBedrock; }
    public Set<String> getHwidBlockedCommands() { return hwidBlockedCommands; }
    public boolean isHwidBanOnReport() { return hwidBanOnReport; }
    public String getHwidBanOnReportDuration() { return hwidBanOnReportDuration; }
    public String getHwidBanOnReportReason() { return hwidBanOnReportReason; }
    public boolean isHwidConsentPrompt() { return hwidConsentPrompt; }
    public long getHwidSyncSeconds() { return hwidSyncSeconds; }
    public boolean isHwidMarqueeEnabled() { return hwidMarqueeEnabled; }
    public long getHwidMarqueeDurationMs() { return hwidMarqueeDurationMs; }
    public int getHwidMarqueeShoutColor() { return hwidMarqueeShoutColor; }
    public int getHwidMarqueeInviteColor() { return hwidMarqueeInviteColor; }
    public int getHwidMarqueeAnnounceColor() { return hwidMarqueeAnnounceColor; }

    /** 解析组队 + 好友配置（partyandfriends.yml，结构仿 PartyAndFriends） */
    private void parsePartyAndFriends(Map<String, Object> root) {
        if (root.get("General") instanceof Map<?, ?> general) {
            this.friendNotifyOnJoin = getBoolean(general,
                    "SendFriendRequestNotificationOnJoin", friendNotifyOnJoin);
            this.friendNotifyOnServerSwitch = getBoolean(general,
                    "SendMessageToFriendsOnServerSwitch", friendNotifyOnServerSwitch);
            this.partyDisableAutoLeaderSwitch = getBoolean(general,
                    "DisableAutomaticPartyServerSwitching", partyDisableAutoLeaderSwitch);
            this.partyJoinDelaySeconds = Math.max(0,
                    getLong(general, "PartyJoinDelayInSeconds", partyJoinDelaySeconds));
            if (general.get("PartyDoNotJoinTheseServers") instanceof List<?> list) {
                partyNoAutoJoinServers.clear();
                for (Object item : list) {
                    if (item instanceof String s && !s.isBlank()) {
                        partyNoAutoJoinServers.add(s.trim());
                    }
                }
            }
            if (general.get("DisabledServers") instanceof List<?> list) {
                partyDisabledServers.clear();
                for (Object item : list) {
                    if (item instanceof String s && !s.isBlank()) {
                        partyDisabledServers.add(s.trim());
                    }
                }
            }
        }

        if (root.get("Party") instanceof Map<?, ?> party) {
            this.leaderOfflineDisbandSeconds = Math.max(10,
                    getLong(party, "LeaderOfflineDisbandSeconds", leaderOfflineDisbandSeconds));
            this.partyRequireApproveDefault = getBoolean(party,
                    "RequireApproveByDefault", partyRequireApproveDefault);
            this.partyAutoGatherDefault = getBoolean(party,
                    "AutoGatherByDefault", partyAutoGatherDefault);
            this.partyInviteTimeoutSeconds = Math.max(5,
                    getLong(party, "InvitationTimeoutSeconds", partyInviteTimeoutSeconds));
            this.partyJoinRequestTimeoutSeconds = Math.max(5,
                    getLong(party, "JoinRequestTimeoutSeconds", partyJoinRequestTimeoutSeconds));

            if (party.get("JoinCode") instanceof Map<?, ?> code) {
                this.partyCodeMinLength = (int) Math.max(2,
                        Math.min(8, getLong(code, "MinLength", partyCodeMinLength)));
                this.partyCodeMaxLength = (int) Math.max(partyCodeMinLength,
                        Math.min(8, getLong(code, "MaxLength", partyCodeMaxLength)));
                this.partyDigitsOnly = getBoolean(code, "DigitsOnly", partyDigitsOnly);
            }
            if (party.get("Join") instanceof Map<?, ?> join) {
                this.partyAutoJoinLeaderServer = getBoolean(join,
                        "AutoJoinLeaderServer", partyAutoJoinLeaderServer);
            }
            if (party.get("MaxPlayersPerParty") instanceof Map<?, ?> max) {
                this.partyMaxPlayers = (int) Math.max(0, getLong(max, "Default", partyMaxPlayers));
                this.partyNoLimitPermission = getString(max, "NoLimitPermission",
                        partyNoLimitPermission).trim();
                partySlotPermissions.clear();
                if (max.get("AddSlotsPermissions") instanceof Map<?, ?> slots) {
                    for (Object value : slots.values()) {
                        if (value instanceof Map<?, ?> entry) {
                            String permission = getString(entry, "Permission", "").trim();
                            int add = (int) getLong(entry, "SlotsToAdd", 0);
                            if (!permission.isEmpty() && add > 0) {
                                partySlotPermissions.put(permission, add);
                            }
                        }
                    }
                }
            }
        }

        if (root.get("Friends") instanceof Map<?, ?> friends) {
            this.friendRequestTimeoutSeconds = Math.max(5,
                    getLong(friends, "RequestTimeoutSeconds", friendRequestTimeoutSeconds));
            this.friendMaxFriends = (int) Math.max(0,
                    getLong(friends, "MaxFriends", friendMaxFriends));
            this.friendListPageSize = (int) Math.max(1,
                    getLong(friends, "ListEntriesPerPage", friendListPageSize));
            this.friendShowServer = getBoolean(friends, "ShowServer", friendShowServer);
        }

        if (root.get("Commands") instanceof Map<?, ?> commands) {
            this.partyCommandNames = readCommandNames(commands,
                    "Party", "TopCommands", "Party", partyCommandNames);
            this.friendCommandNames = readCommandNames(commands,
                    "Friends", "TopCommands", "Friend", friendCommandNames);
            this.replyCommandNames = readCommandNames(commands,
                    "Friends", "TopCommands", "Reply", replyCommandNames);
            this.msgCommandNames = readCommandNames(commands,
                    "Friends", "TopCommands", "MSG", msgCommandNames);
        }

        if (root.get("GUI") instanceof Map<?, ?> gui) {
            this.pafGuiEnabled = getBoolean(gui, "Enabled", pafGuiEnabled);
            if (gui.get("FriendMenu") instanceof Map<?, ?> fm) {
                this.pafFriendMenuSize = (int) Math.max(9,
                        Math.min(54, getLong(fm, "Size", pafFriendMenuSize)));
                this.friendListPageSize = (int) Math.max(1,
                        getLong(fm, "EntriesPerPage", friendListPageSize));
                this.friendShowServer = getBoolean(fm, "ShowServer", friendShowServer);
            }
            if (gui.get("PartyMenu") instanceof Map<?, ?> pm) {
                this.pafPartyMenuLines = (int) Math.max(1,
                        Math.min(6, getLong(pm, "MinimumLines", pafPartyMenuLines)));
            }
            if (gui.get("SettingsMenu") instanceof Map<?, ?> sm) {
                this.pafSettingsMenuSize = (int) Math.max(9,
                        Math.min(54, getLong(sm, "Size", pafSettingsMenuSize)));
            }
        }

        if (root.get("MySQL") instanceof Map<?, ?> mysql) {
            this.pafMysqlHost = getString(mysql, "Host", pafMysqlHost).trim();
            this.pafMysqlPort = (int) getLong(mysql, "Port", pafMysqlPort);
            this.pafMysqlUseSsl = getBoolean(mysql, "UseSSL", pafMysqlUseSsl);
            this.pafMysqlUser = getString(mysql, "Username", pafMysqlUser).trim();
            this.pafMysqlPassword = getString(mysql, "Password", pafMysqlPassword);
            this.pafMysqlDatabase = getString(mysql, "Database", pafMysqlDatabase).trim();
            this.pafMysqlTablePrefix = getString(mysql, "TablePrefix",
                    pafMysqlTablePrefix).trim().toLowerCase(Locale.ROOT);
        }
    }

    /** 读取 Commands.&lt;父&gt;.&lt;组&gt;.&lt;命令&gt;.Names；缺失时保留默认值 */
    private List<String> readCommandNames(Map<?, ?> commands, String section,
                                          String group, String command, List<String> def) {
        if (!(commands.get(section) instanceof Map<?, ?> sec)
                || !(sec.get(group) instanceof Map<?, ?> grp)
                || !(grp.get(command) instanceof Map<?, ?> cmd)) {
            return def;
        }
        List<String> names = readStringList(cmd.get("Names"));
        return names.isEmpty() ? def : names;
    }

    private boolean getBoolean(Map<?, ?> map, String key, boolean def) {
        return map.get(key) instanceof Boolean b ? b : def;
    }

    private List<String> readStringList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof String s && !s.isBlank()) out.add(s.trim());
        }
        return out;
    }

    private long getLong(Map<?, ?> map, String key, long def) {
        return map.get(key) instanceof Number n ? n.longValue() : def;
    }

    private String getString(Map<?, ?> map, String key, String def) {
        return map.get(key) instanceof String s ? s : def;
    }

    /** 读取某个模块文件顶部的 {@code enabled} 开关（缺省视为开启） */
    private boolean readModuleEnabled(Path file) {
        if (!Files.exists(file)) {
            return true;
        }
        try {
            Map<String, Object> data = new Yaml().load(ConfigMerger.readUtf8(file));
            if (data == null) {
                return true;
            }
            Object value = data.get("enabled");
            return value == null || Boolean.parseBoolean(String.valueOf(value).trim());
        } catch (Exception e) {
            logger.warn("读取 {} 的 enabled 开关失败，按开启处理: {}", file.getFileName(), e.getMessage());
            return true;
        }
    }

    /** 模块是否启用（对应模块文件顶部的 enabled: true/false） */
    public boolean isModuleEnabled(String module) {
        return !disabledModules.contains(module);
    }

    /** 读取一个 YAML 文件并合并进根 map：config.yml 先读，模块文件覆盖同名顶层键 */
    private void readInto(Map<String, Object> root, Path file, boolean primary) {
        if (!Files.exists(file)) {
            return;
        }
        try {
            Map<String, Object> data = new Yaml().load(ConfigMerger.readUtf8(file));
            if (data == null) {
                return;
            }
            data.forEach((key, value) -> {
                if (!primary && root.containsKey(key)) {
                    logger.warn("配置键 {} 同时出现在 config.yml 和 {} 中，以 {} 为准",
                            key, file.getFileName(), file.getFileName());
                }
                root.put(key, value);
            });
        } catch (Exception e) {
            logger.error("读取 {} 失败（该模块配置未生效）: {}", file.getFileName(), e.getMessage());
            lastLoadSuccess = false;
        }
    }

    /**
     * 把新版本默认文件里新增的键补进服主手上那份旧文件（值取自默认文件）。
     *
     * <p>只增不改：已有键的值、顺序、注释全部保持原样，用户数据节（modes / hubs / go-servers /
     * kick-blacklist）不参与补全。变更前会备份成 {@code *.bak}。
     * 目的是让升级插件后，新的配置项与新增的消息文案能自动出现在文件里，
     * 而不是只能靠插件内部的硬编码兜底、服主完全看不到。
     */
    private void mergeMissing(Path diskFile, String resource) {
        try {
            List<String> added = merger.merge(diskFile, resource);
            if (!added.isEmpty()) {
                logger.info("{} 已自动补充 {} 项新配置（原文已备份为 {}.bak）: {}",
                        diskFile.getFileName(), added.size(), diskFile.getFileName(), added);
            }
        } catch (Exception e) {
            // 补全只是便利功能，任何异常都不能影响正常加载
            logger.warn("自动补全 {} 时出错（已跳过，不影响加载）: {}", diskFile.getFileName(), e.getMessage());
        }
    }

    /** 从 jar 复制默认资源到数据目录（已存在则跳过） */
    private void copyDefault(Path diskFile, String resource) {
        if (Files.exists(diskFile)) {
            return;
        }
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                logger.warn("jar 内缺少默认资源: {}", resource);
                return;
            }
            Files.copy(in, diskFile);
            logger.info("已生成默认文件: {}", diskFile);
        } catch (IOException e) {
            logger.error("生成默认文件 {} 失败: {}", resource, e.getMessage());
        }
    }

    private void loadMessages() {
        messages.clear();
        Path langFile = plugin.getDataDirectory().resolve("messages_" + lang + ".yml");
        copyDefault(langFile, "messages_" + lang + ".yml");
        mergeMissing(langFile, "messages_" + lang + ".yml");
        if (!Files.exists(langFile)) {
            return;
        }
        try {
            Map<String, Object> root = new Yaml().load(ConfigMerger.readUtf8(langFile));
            if (root != null) {
                root.forEach((k, v) -> {
                    if (v instanceof String s) {
                        messages.put(k, s);
                    }
                });
            }
        } catch (IOException e) {
            logger.error("读取语言文件失败: {}", e.getMessage());
        }
    }

    /** 大小写不敏感地查找玩法；找不到返回 null */
    public Mode getMode(String mode) {
        if (mode == null) {
            return null;
        }
        String real = modeIndex.get(mode.toLowerCase(Locale.ROOT));
        return real == null ? null : modes.get(real);
    }

    /** 全部玩法名（保持配置顺序） */
    public Set<String> getModeNames() {
        return modes.keySet();
    }

    /** 把大小写不敏感的输入还原成 config.yml 里的玩法名（找不到时原样返回） */
    public String canonicalModeName(String input) {
        if (input == null) {
            return null;
        }
        for (String name : modes.keySet()) {
            if (name.equalsIgnoreCase(input)) {
                return name;
            }
        }
        return input;
    }

    /** 某台服务器属于哪个玩法（四个池任一命中即可）；不属于任何玩法时返回 null */
    public String modeNameOfServer(String serverName) {
        if (serverName == null) {
            return null;
        }
        for (Map.Entry<String, Mode> entry : modes.entrySet()) {
            if (entry.getValue().containsServer(serverName)) {
                return entry.getKey();
            }
        }
        return null;
    }

    /** 取消息并替换 %key% 占位符，同时把 & 颜色代码转成 § */
    public String getMessage(String key, String... kv) {
        String msg = messages.getOrDefault(key, key);
        for (int i = 0; i + 1 < kv.length; i += 2) {
            msg = msg.replace("%" + kv[i] + "%", kv[i + 1]);
        }
        return msg.replace('&', '\u00A7');
    }

    public long getMatchDelayMs() {
        return matchDelayMs;
    }

    // ---------- 全服喊话 ----------

    public boolean isShoutEnabled() { return shoutEnabled; }
    public String getShoutCommand() { return shoutCommand; }
    public List<String> getShoutAliases() { return shoutAliases; }
    public String getShoutPermission() { return shoutPermission; }
    public String getShoutBypassPermission() { return shoutBypassPermission; }
    public long getShoutCooldownSeconds() { return shoutCooldownSeconds; }
    public int getShoutMaxLength() { return shoutMaxLength; }
    public String getShoutFormat() { return shoutFormat; }

    // ---------- 全服邀请 ----------

    public boolean isInviteEnabled() { return inviteEnabled; }
    public String getInviteCommand() { return inviteCommand; }
    public List<String> getInviteAliases() { return inviteAliases; }
    public String getInvitePermission() { return invitePermission; }
    public String getInviteBypassPermission() { return inviteBypassPermission; }
    public long getInviteCooldownSeconds() { return inviteCooldownSeconds; }
    public long getInviteExpireSeconds() { return inviteExpireSeconds; }
    public long getInviteHideMinutes() { return inviteHideMinutes; }
    public String getInviteFormat() { return inviteFormat; }
    public String getInviteAcceptButton() { return inviteAcceptButton; }
    public String getInviteHideButton() { return inviteHideButton; }
    public String getInviteExtraFormat() { return inviteExtraFormat; }
    public String getInviteTitleMain() { return inviteTitleMain; }
    public String getInviteTitleSub() { return inviteTitleSub; }

    // ---------- /gg 全服公告 ----------

    public boolean isGgEnabled() { return ggEnabled; }
    public String getGgCommand() { return ggCommand; }
    public List<String> getGgAliases() { return ggAliases; }
    public String getGgPermission() { return ggPermission; }
    public long getGgCooldownSeconds() { return ggCooldownSeconds; }
    public String getGgFormat() { return ggFormat; }

    // ---------- 定时公告 ----------

    public boolean isAutoAnnounceEnabled() { return autoAnnounceEnabled; }
    public long getAutoAnnounceIntervalSeconds() { return autoAnnounceIntervalSeconds; }
    public List<String> getAutoAnnounceMessages() { return autoAnnounceMessages; }

    public long getTitleFadeIn() {
        return titleFadeIn;
    }

    public long getTitleStay() {
        return titleStay;
    }

    public long getTitleFadeOut() {
        return titleFadeOut;
    }

    public boolean isBlockPreConnect() {
        return blockPreConnect;
    }

    /** 基岩版与 Java 版是否分开匹配池 */
    public boolean isSeparatePools() {
        return separatePools;
    }

    /** 基岩版玩家名识别前缀 */
    public String getBedrockUsernamePrefix() {
        return bedrockUsernamePrefix;
    }

    /** 子服在线人数刷新间隔（秒） */
    public long getStatsRefreshSeconds() {
        return statsRefreshSeconds;
    }

    /** 单次 ping 超时（毫秒） */
    public long getStatsPingTimeoutMs() {
        return statsPingTimeoutMs;
    }

    /**
     * 【实验性】在线人数数据源是否为「代理内存实时计数」。
     * true = proxy 模式（players-online 取代理内存 + 跨服事件即时广播）；
     * false = 默认 ping 模式（取子服 ping 上报值，定时采样）。
     */
    public boolean isStatsProxyOnlineSource() {
        return statsProxyOnlineSource;
    }

    /** 【实验性】proxy 模式下跨服广播的最小间隔（毫秒） */
    public long getStatsProxyBroadcastThrottleMs() {
        return statsProxyBroadcastThrottleMs;
    }

    /** 拥挤阈值（百分比）：%subserver_state% 用；0 = 关闭"拥挤"档 */
    public int getStatsCrowdedPercent() {
        return statsCrowdedPercent;
    }

    /** /go 别名 -> Velocity 服务器名 */
    public Map<String, String> getGoServers() {
        return goServers;
    }

    /** 某 /go 别名是否被配置为黑屋 go（大小写不敏感） */
    public boolean isGoBlackroom(String alias) {
        return alias != null && goBlackroomAliases.contains(alias.trim().toLowerCase(Locale.ROOT));
    }

    /** 当前配置的黑屋 /go 别名（小写） */
    public Set<String> getGoBlackroomAliases() {
        return goBlackroomAliases;
    }

    /** 大小写不敏感地解析 /go 别名；找不到返回 null */
    public String resolveGoAlias(String alias) {
        if (alias == null) return null;
        // 先精确匹配
        if (goServers.containsKey(alias)) {
            return goServers.get(alias);
        }
        // 再大小写不敏感
        for (Map.Entry<String, String> entry : goServers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(alias)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 某台服务器对应的 /go 别名（多个别名指向同一台时取配置里第一个）；没有则返回 null。
     * 供 /pplist 在输出里标注"这台服怎么用 /go 过去"。
     */
    public String aliasOfServer(String serverName) {
        if (serverName == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : goServers.entrySet()) {
            if (serverName.equalsIgnoreCase(entry.getValue())) {
                return entry.getKey();
            }
        }
        return null;
    }

    /** 命令补全白名单（小写集合）；无权限的玩家也会保留这些命令的补全 */
    public Set<String> getTabCompleteWhitelist() {
        return tabCompleteWhitelist;
    }

    /** 命令补全免拦截服务器白名单（小写集合）；玩家当前连接在这些服务器上时跳过补全过滤 */
    public Set<String> getTabCompleteServerWhitelist() {
        return tabCompleteServerWhitelist;
    }

    /** /hub 大厅编号 -> Velocity 服务器名 */
    public Map<String, String> getHubs() {
        return hubs;
    }

    /** 大小写不敏感地解析 /hub 编号；找不到返回 null */
    public String resolveHub(String number) {
        if (number == null) return null;
        if (hubs.containsKey(number)) {
            return hubs.get(number);
        }
        // 也允许用数字字符串作为 key，YAML 里写 1: lobby 会被解析成 Integer key
        for (Map.Entry<String, String> entry : hubs.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(number)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** 服务器踢代理黑名单（小写） */
    public Set<String> getKickBlacklist() {
        return kickBlacklist;
    }

    /** 队长离线多少秒后自动解散队伍（默认 300 = 5 分钟） */
    public long getLeaderOfflineDisbandSeconds() {
        return leaderOfflineDisbandSeconds;
    }

    // ---------- 组队 + 好友（partyandfriends.yml） ----------

    public int getPartyCodeMinLength() {
        return partyCodeMinLength;
    }

    public int getPartyCodeMaxLength() {
        return partyCodeMaxLength;
    }

    public boolean isPartyDigitsOnly() {
        return partyDigitsOnly;
    }

    public boolean isPartyRequireApproveDefault() {
        return partyRequireApproveDefault;
    }

    public boolean isPartyAutoGatherDefault() {
        return partyAutoGatherDefault;
    }

    public long getPartyInviteTimeoutSeconds() {
        return partyInviteTimeoutSeconds;
    }

    public long getPartyJoinRequestTimeoutSeconds() {
        return partyJoinRequestTimeoutSeconds;
    }

    public boolean isPartyAutoJoinLeaderServer() {
        return partyAutoJoinLeaderServer;
    }

    public boolean isPartyDisableAutoLeaderSwitch() {
        return partyDisableAutoLeaderSwitch;
    }

    public long getPartyJoinDelaySeconds() {
        return partyJoinDelaySeconds;
    }

    public int getPartyMaxPlayers() {
        return partyMaxPlayers;
    }

    public String getPartyNoLimitPermission() {
        return partyNoLimitPermission;
    }

    /** 权限节点 -> 额外队伍人数（只读副本） */
    public Map<String, Integer> getPartySlotPermissions() {
        return Map.copyOf(partySlotPermissions);
    }

    /** 该服务器是否设置为"队长进入时不自动集合" */
    public boolean isPartyNoAutoJoinServer(String serverName) {
        return serverName != null && partyNoAutoJoinServers.contains(serverName);
    }

    /** 该服务器是否禁止使用组队 / 好友命令 */
    public boolean isPartyCommandDisabledServer(String serverName) {
        return serverName != null && partyDisabledServers.contains(serverName);
    }

    public long getFriendRequestTimeoutSeconds() {
        return friendRequestTimeoutSeconds;
    }

    public int getFriendMaxFriends() {
        return friendMaxFriends;
    }

    public int getFriendListPageSize() {
        return friendListPageSize;
    }

    public boolean isFriendShowServer() {
        return friendShowServer;
    }

    public boolean isFriendNotifyOnJoin() {
        return friendNotifyOnJoin;
    }

    public boolean isFriendNotifyOnServerSwitch() {
        return friendNotifyOnServerSwitch;
    }

    public boolean isPafGuiEnabled() {
        return pafGuiEnabled;
    }

    public int getPafFriendMenuSize() {
        return pafFriendMenuSize;
    }

    public int getPafPartyMenuLines() {
        return pafPartyMenuLines;
    }

    public int getPafSettingsMenuSize() {
        return pafSettingsMenuSize;
    }

    /** 命令主名（Names 的第一项） */
    public String getPartyCommandName() {
        return partyCommandNames.get(0);
    }

    public String[] getPartyCommandAliases() {
        return partyCommandNames.subList(1, partyCommandNames.size()).toArray(String[]::new);
    }

    public String getFriendCommandName() {
        return friendCommandNames.get(0);
    }

    public String[] getFriendCommandAliases() {
        return friendCommandNames.subList(1, friendCommandNames.size()).toArray(String[]::new);
    }

    public String getReplyCommandName() {
        return replyCommandNames.get(0);
    }

    public String[] getReplyCommandAliases() {
        return replyCommandNames.subList(1, replyCommandNames.size()).toArray(String[]::new);
    }

    public String getMsgCommandName() {
        return msgCommandNames.get(0);
    }

    public String[] getMsgCommandAliases() {
        return msgCommandNames.subList(1, msgCommandNames.size()).toArray(String[]::new);
    }

    // ---------- PAF 数据库（空则回退 report.mysql） ----------

    public String getPafMysqlHost() {
        return pafMysqlHost.isEmpty() ? getReportMysqlHost() : pafMysqlHost;
    }

    public int getPafMysqlPort() {
        return pafMysqlHost.isEmpty() ? getReportMysqlPort() : pafMysqlPort;
    }

    public boolean isPafMysqlUseSsl() {
        return pafMysqlHost.isEmpty() ? isReportMysqlUseSsl() : pafMysqlUseSsl;
    }

    public String getPafMysqlUser() {
        return pafMysqlHost.isEmpty() ? getReportMysqlUser() : pafMysqlUser;
    }

    public String getPafMysqlPassword() {
        return pafMysqlHost.isEmpty() ? getReportMysqlPassword() : pafMysqlPassword;
    }

    public String getPafMysqlDatabase() {
        return pafMysqlHost.isEmpty() ? getReportMysqlDatabase() : pafMysqlDatabase;
    }

    public String getPafMysqlTablePrefix() {
        if (!pafMysqlHost.isEmpty() && !pafMysqlTablePrefix.isEmpty()) {
            return pafMysqlTablePrefix;
        }
        return getReportMysqlTablePrefix();
    }

    /** 是否在踢代理黑名单里（大小写不敏感） */
    public boolean isInKickBlacklist(String serverName) {
        if (serverName == null) return false;
        return kickBlacklist.contains(serverName.toLowerCase(Locale.ROOT));
    }

    /** 踢代理时显示的 title 主标题 */
    public String getKickTitle() {
        return kickTitle;
    }

    /** 踢代理时显示的 subtitle；可用 %reason% 占位符 */
    public String getKickSubtitle() {
        return kickSubtitle;
    }

    // ---------- 封禁重定向（小黑屋） ----------

    /** 是否启用"重进时被拒绝 → 送进小黑屋" */
    public boolean isBanRedirectEnabled() {
        return banRedirectEnabled;
    }

    /** 小黑屋服务器名 */
    public String getBanRedirectServer() {
        return banRedirectServer;
    }

    /** 送进小黑屋时给玩家的提示（可能为空字符串） */
    public String getBanRedirectMessage() {
        return banRedirectMessage;
    }

    /** 登录服名（/backlogin 的目标） */
    public String getBanRedirectLoginServer() {
        return banRedirectLoginServer;
    }

    /** 是否接管 F3 品牌（enabled 且 text 非空） */
    public boolean isServerBrandEnabled() {
        return serverBrandEnabled && !serverBrandText.isBlank();
    }

    /** F3 品牌文本（原始 & 颜色码） */
    public String getServerBrandText() {
        return serverBrandText;
    }

    /** 是否接管 MOTD（enabled 且有至少一条 entries） */
    public boolean isMotdEnabled() {
        return motdEnabled && !motdEntries.isEmpty();
    }

    /** 全部 MOTD 候选（只读） */
    public List<MotdEntry> getMotdEntries() {
        return motdEntries;
    }

    /** MOTD 图标：空 = 不接管；random = 随机；其它 = 文件名（不含 .png） */
    public String getMotdIcon() {
        return motdIcon;
    }

    /** MOTD 图标目录（相对插件数据目录） */
    public String getMotdIconsFolder() {
        return motdIconsFolder;
    }

    /** 显示的最大人数；<=0 表示沿用代理实际值 */
    public int getMotdMaxPlayers() {
        return motdMaxPlayers;
    }

    /** 玩家数显示为 ??? */
    public boolean isMotdHidePlayerCount() {
        return motdHidePlayerCount;
    }

    /** 不在悬停列表里显示在线玩家名 */
    public boolean isMotdDisablePlayerListHover() {
        return motdDisablePlayerListHover;
    }

    /** &lt;center&gt; 标记的居中宽度（像素） */
    public int getMotdCenterWidth() {
        return motdCenterWidth;
    }

    // ---------- 维护模式 ----------

    /** 首次生成 maintenance.yml 时的初始开关 */
    public boolean isMaintenanceEnabledOnStart() {
        return maintenanceEnabledOnStart;
    }

    /** 首次生成 maintenance.yml 时的初始白名单 */
    public List<String> getMaintenanceWhitelist() {
        return maintenanceWhitelist;
    }

    /** 维护时 MOTD 第一行（MiniMessage，可含占位符） */
    public String getMaintenanceLine1() {
        return maintenanceLine1;
    }

    /** 维护时 MOTD 第二行（MiniMessage，可含占位符） */
    public String getMaintenanceLine2() {
        return maintenanceLine2;
    }

    /** 维护时使用的图标；空则沿用 motd.icon */
    public String getMaintenanceIcon() {
        return maintenanceIcon;
    }

    /** 维护时拒绝进入的提示（& 颜色码） */
    public String getMaintenanceKickMessage() {
        return maintenanceKickMessage;
    }

    /**
     * 判断一条踢出原因是否属于"封禁"。
     *
     * <p>按关键词做大小写不敏感的子串匹配，用来把「被封禁」与
     * 「服务器重启 / 满员 / 维护中」等普通踢出区分开。
     */
    public boolean isBanKickReason(String plainReason) {
        if (plainReason == null || plainReason.isBlank()) {
            return false;
        }
        String lower = plainReason.toLowerCase(Locale.ROOT);
        for (String keyword : banRedirectKeywords) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /** 最近一次 load() 是否成功；false 表示 config.yml 有 YAML 语法错误（旧配置仍生效） */
    public boolean isLastLoadSuccess() {
        return lastLoadSuccess;
    }

    // ---------- LiteBans 数据库（只读） ----------

    /** 是否启用封禁信息查询（代理查库后推给子服供 %ban_xxx% 使用） */
    public boolean isLitebansMysqlEnabled() {
        return litebansMysqlEnabled && !litebansMysqlHost.isEmpty();
    }

    public String getLitebansMysqlHost() {
        return litebansMysqlHost;
    }

    public int getLitebansMysqlPort() {
        return litebansMysqlPort;
    }

    public String getLitebansMysqlDatabase() {
        return litebansMysqlDatabase;
    }

    public String getLitebansMysqlUser() {
        return litebansMysqlUser;
    }

    public String getLitebansMysqlPassword() {
        return litebansMysqlPassword;
    }

    public String getLitebansMysqlTablePrefix() {
        return litebansMysqlTablePrefix;
    }

    public long getLitebansMysqlCacheSeconds() {
        return litebansMysqlCacheSeconds;
    }

    public String getLitebansMysqlTimezone() {
        return litebansMysqlTimezone;
    }

    /** 同一 IP 累计被封禁多少次后自动下发 /tempbanip */
    public int getIpBanThreshold() {
        return ipBanThreshold;
    }

    // ---------- 举报存储（MySQL） ----------

    /** 举报 MySQL 主机；为空表示不启用持久化存储 */
    public String getReportMysqlHost() {
        return reportMysqlHost;
    }

    public int getReportMysqlPort() {
        return reportMysqlPort;
    }

    public String getReportMysqlDatabase() {
        return reportMysqlDatabase;
    }

    public String getReportMysqlUser() {
        return reportMysqlUser;
    }

    public String getReportMysqlPassword() {
        return reportMysqlPassword;
    }

    /** 表名前缀（已转小写） */
    public String getReportMysqlTablePrefix() {
        return reportMysqlTablePrefix;
    }

    public boolean isReportMysqlUseSsl() {
        return reportMysqlUseSsl;
    }

    /** 被举报人多少秒内没有收到新举报 → 自动清除其举报记录 */
    public long getReportTargetExpireSeconds() {
        return reportTargetExpireSeconds;
    }

    /** 举报人离线满多少秒 → 删除其举报记录 */
    public long getReportReporterOfflineExpireSeconds() {
        return reportReporterOfflineExpireSeconds;
    }

    /** 一个举报人同时最多保留几条有效举报（不同被举报人） */
    public int getReportMaxActivePerReporter() {
        return reportMaxActivePerReporter;
    }

    /** 举报清理任务执行间隔（秒） */
    public long getReportCleanupIntervalSeconds() {
        return reportCleanupIntervalSeconds;
    }
}
