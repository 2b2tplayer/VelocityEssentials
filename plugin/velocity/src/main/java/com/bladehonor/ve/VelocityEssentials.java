package com.bladehonor.ve;

import com.bladehonor.ve.bridge.BindBridge;
import com.bladehonor.ve.command.BackLoginCommand;
import com.bladehonor.ve.command.GoCommand;
import com.bladehonor.ve.command.GmCommand;
import com.bladehonor.ve.command.GuiCommand;
import com.bladehonor.ve.command.HubCommand;
import com.bladehonor.ve.command.VeCommand;
import com.bladehonor.ve.command.VeDebugCommand;
import com.bladehonor.ve.command.VeHwidCommand;
import com.bladehonor.ve.command.VeInfoCommand;
import com.bladehonor.ve.command.VeListCommand;
import com.bladehonor.ve.command.VePlayerCommand;
import com.bladehonor.ve.command.VeReloadCommand;
import com.bladehonor.ve.command.VeRootCommand;
import com.bladehonor.ve.command.VeTeleportCommand;
import com.bladehonor.ve.command.VeTpHereCommand;
import com.bladehonor.ve.command.PartyCommand;
import com.bladehonor.ve.command.PartyChatCommand;
import com.bladehonor.ve.command.FriendCommand;
import com.bladehonor.ve.command.FriendMsgCommand;
import com.bladehonor.ve.command.FriendReplyCommand;
import com.bladehonor.ve.command.ReportCommand;
import com.bladehonor.ve.command.ShoutCommand;
import com.bladehonor.ve.command.InviteCommand;
import com.bladehonor.ve.command.GgCommand;
import com.bladehonor.ve.config.ConsentConfig;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.config.PlayerSettings;
import com.bladehonor.ve.config.ScanConfig;
import com.bladehonor.ve.config.TitleText;
import com.bladehonor.ve.config.UpdateLog;
import com.bladehonor.ve.ban.BanStore;
import com.bladehonor.ve.ban.IpBanTracker;
import com.bladehonor.ve.ban.BanSyncListener;
import com.bladehonor.ve.hwid.HwidManager;
import com.bladehonor.ve.listener.ConsentMessageListener;
import com.bladehonor.ve.listener.HwidGuardListener;
import com.bladehonor.ve.listener.HwidMessageListener;
import com.bladehonor.ve.listener.BrandListener;
import com.bladehonor.ve.listener.MaintenanceLoginListener;
import com.bladehonor.ve.listener.MotdListener;
import com.bladehonor.ve.command.MaintenanceCommand;
import com.bladehonor.ve.maintenance.MaintenanceManager;
import com.bladehonor.ve.listener.BanRedirectListener;
import com.bladehonor.ve.listener.InitialBanRedirectListener;
import com.bladehonor.ve.listener.CommandTabCompleteGuard;
import com.bladehonor.ve.listener.GmActionListener;
import com.bladehonor.ve.listener.GuiActionListener;
import com.bladehonor.ve.listener.KickHandler;
import com.bladehonor.ve.listener.MatchMessageListener;
import com.bladehonor.ve.listener.PartyListener;
import com.bladehonor.ve.listener.FriendListener;
import com.bladehonor.ve.listener.ProxyOnlineTracker;
import com.bladehonor.ve.listener.ReportListListener;
import com.bladehonor.ve.listener.ReportMessageListener;
import com.bladehonor.ve.listener.ServerGuardListener;
import com.bladehonor.ve.match.MatchManager;
import com.bladehonor.ve.match.ServerStats;
import com.bladehonor.ve.party.PartyManager;
import com.bladehonor.ve.report.ReportStore;
import com.bladehonor.ve.social.SocialManager;
import com.bladehonor.ve.social.AnnouncementManager;
import com.bladehonor.ve.title.TitleStore;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPreShutdownEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.slf4j.Logger;

import java.time.Duration;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 玩法匹配插件主类
 *
 * 功能：
 * 1. /pp &lt;玩法&gt;  按玩法匹配，并优先把玩家送到人数较多的服务器
 * 2. 匹配中 / 匹配失败 发送 Adventure 标题提示
 * 3. 除拥有 admin.velocityessentials.server 权限者外，禁止使用 /server 跨服
 */
@Plugin(
        id = "velocityessentials",
        name = "VelocityEssentials",
        version = "1.0.0",
        description = "玩法匹配插件 - /pp 匹配并优先分配到人数较多的服务器",
        authors = {"2b2t_player"}
)
public class VelocityEssentials {

    /** 大厅(Paper) -> 代理 的匹配请求通道，与 Paper 端保持一致 */
    public static final MinecraftChannelIdentifier CHANNEL =
            MinecraftChannelIdentifier.create("ve", "match");

    /** 大厅(Paper) -> 代理 的 /go 传送请求通道，与 Paper 端保持一致 */
    public static final MinecraftChannelIdentifier GO_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "go");

    /** 代理 -> 大厅(Paper) 的在线人数通道，与 Paper 端保持一致 */
    public static final MinecraftChannelIdentifier STATS_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "stats");

    /**
     * 大厅(Paper) -> 代理 的「即时同步」请求通道，与 Paper 端保持一致。
     * 玩家进服时大厅发一次，代理收到后立即推送一份最新快照（缓存冷时先补一次 ping），
     * 避免玩家刚进服那几秒看到"离线"。无负载。
     */
    public static final MinecraftChannelIdentifier SYNC_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "sync");

    /** 大厅(Paper) -> 代理 的 /hub 回大厅请求通道，与 Paper 端保持一致 */
    public static final MinecraftChannelIdentifier HUB_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "hub");

    /**
     * 子服(Paper) -> 代理 的 /backlogin（别名 /bl）请求通道，与 Paper 端保持一致。
     * 小黑屋子服注册了同名命令，但真正"换到登录服"只有代理做得到，
     * 所以子服只把"我要回登录服"这件事发上来，权限/封禁检查仍在代理执行。
     */
    public static final MinecraftChannelIdentifier BACKLOGIN_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "backlogin");

    /**
     * 代理 -> 子服(Paper) 的「管理员隐身传送」通道，与 Paper 端保持一致。
     * 负载 = 管理员名 + 目标玩家名（两个 UTF）。子服的 PPBridge 收到后
     * 把管理员设为旁观模式并传送到目标玩家处 —— 世界与坐标只有子服才知道。
     */
    public static final MinecraftChannelIdentifier VANISH_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "vanish");

    /**
     * 代理 -> 子服(Paper) 的「把玩家传送到执行人位置」通道，与 Paper 端保持一致。
     * 负载 = 执行人名 + 条数 + 每条玩家名。子服把这些人传送到执行人脚下
     * （只有子服知道世界与坐标，所以必须联动 VelocityEssentialsBridge）。
     */
    public static final MinecraftChannelIdentifier TP_HERE_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "tp-here");

    /**
     * 子服(Paper) -> 代理 的「玩家举报」通道，与 Paper 端保持一致。
     * 负载 = 被举报人 + 类别代号 + 原因(可空) + 举报人 UUID（四个 UTF）。
     * 代理收到后广播给所有在线管理员，消息里附可点击的 [隐身传送]。
     */
    public static final MinecraftChannelIdentifier REPORT_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "report");

    /**
     * 代理 -> 子服(Paper) 的「打开举报界面」通道，与 Paper 端保持一致。
     * 负载 = 举报人名 + 是否有指定目标(boolean) + 目标名 + 目标 UUID + 目标所在服务器名。
     * 查询"手输 ID 的那个人在不在线"必须由代理做（只有代理看得到全网在线列表），
     * 而界面与"当前世界玩家"列表只有子服能做，于是分成这条下行通道与 {@link #REPORT_CHANNEL} 上行通道。
     */
    public static final MinecraftChannelIdentifier REPORT_GUI_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "report-gui");

    /**
     * 子服(Paper) -> 代理 的「当前世界玩家名单」通道，与 Paper 端保持一致。
     * 专供基岩版举报用：表单必须由装了 Floodgate 的代理来发，而"当前世界玩家"只有子服知道，
     * 于是子服把名单回传给代理。负载 = 举报人名 + 世界名 + 条数 + 每条（名字、UUID）。
     */
    public static final MinecraftChannelIdentifier REPORT_LIST_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "report-list");

    /**
     * 子服(Paper) -> 代理 的「总台」通道，与 Paper 端保持一致。
     * 负载 = 动作码（空 = 打开总台；party/report/hub = 箱子总台里点了某个按钮）+ 执行者 UUID。
     * 命令与权限判定都在代理，子服只负责"点了什么"。
     */
    public static final MinecraftChannelIdentifier GUI_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "gui");

    /**
     * 代理 -> 子服(Paper) 的「打开总台箱子」通道，与 Paper 端保持一致。
     * 负载 = 玩家名（UTF）。Java 版画不了原生表单，箱子界面只有子服能做，
     * 所以 /gui 命中 Java 玩家时由代理发这条消息请子服把界面画出来。
     */
    public static final MinecraftChannelIdentifier GUI_OPEN_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "gui-open");

    /**
     * 代理 -> 子服(Paper) 的「打开举报管理台」通道，与 Paper 端保持一致。
     * 负载 = 管理员名 + 正在观察的玩家名 + 条数 + 每条（被举报人、UUID、次数、类别文案、
     * 原因、来源服务器、最近举报时间）。{@code /gm1} 命中 Java 版管理员时由代理发下去，
     * 子服据此画出举报列表箱子。
     */
    public static final MinecraftChannelIdentifier GM_OPEN_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "gm-open");

    /**
     * 子服(Paper) -> 代理 的「举报管理台动作」通道，与 Paper 端保持一致。
     * 负载 = 动作码（tp / handled）+ 参数（被举报人名字）+ 执行者 UUID。
     */
    public static final MinecraftChannelIdentifier GM_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "gm");

    /**
     * 代理 -> 子服(Paper) 的「执行处罚指令」通道，与 Paper 端保持一致。
     * 负载 = 管理员名 + 指令（如 {@code tempban Steve 30d 使用作弊程序}）。
     * 处罚指令必须在子服执行（LiteBans 装在子服上），基岩版管理员选完原因/时长后走这条通道下发。
     */
    public static final MinecraftChannelIdentifier GM_PUNISH_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "gm-punish");

    /**
     * 封禁信息通道（双向）：
     * <ul>
     *   <li>子服 → 代理：{@code query + uuid} 请求某个玩家的封禁信息；</li>
     *   <li>代理 → 子服：{@code data + uuid + ...} 回推封禁详情，供 {@code %ban_xxx%} 变量使用。</li>
     * </ul>
     * 数据库只在代理配置一次，子服不连库、也不需要 MySQL 驱动。
     */
    public static final MinecraftChannelIdentifier BAN_CHANNEL =
            MinecraftChannelIdentifier.create("ve", "ban");

    /** 客户端模组 → 代理：上报 HWID（含模组版本） */
    public static final MinecraftChannelIdentifier HWID_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "hwid");
    /** 客户端每分钟复查环境后上报的快照通道 */
    public static final MinecraftChannelIdentifier SCAN_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "scan");

    /**
     * 模组验证专用通道（代理 → 客户端）：下发一次性随机数挑战。
     *
     * <p>HWID / 环境快照都是明文自定义报文，自定义客户端或中间代理可以照着格式伪造，
     * 从而"冒充装了模组"。这条通道要求客户端用内置密钥对 {@code nonce|hwid|version}
     * 做 HMAC-SHA256 签名，没有密钥就算不出应答，代理就不会采信后续报文。
     */
    public static final MinecraftChannelIdentifier AUTH_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "auth_req");

    /** 模组验证专用通道（客户端 → 代理）：签名应答 */
    public static final MinecraftChannelIdentifier AUTH_REPLY_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "auth_resp");

    /** 模组验证专用通道（代理 → 客户端）：设备验证通过后下发本次会话令牌 */
    public static final MinecraftChannelIdentifier AUTH_OK_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "auth_ok");

    /** 代理 → 客户端模组：全服喊话 / 邀请 / 公告，客户端渲染成屏幕跑马灯 */
    public static final MinecraftChannelIdentifier MARQUEE_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "social");

    /** 代理 ⇄ 客户端模组：设备信息收集确认（代理弹窗，客户端回「同意 / 取消」） */
    public static final MinecraftChannelIdentifier CONSENT_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "consent");

    /**
     * 代理 ⇄ 客户端模组：设备信息收集确认的答复通道。
     *
     * <p>NeoForge 的报文注册表按 id 唯一，同一个 id 不能既注册上行又注册下行，
     * 所以客户端改用这条通道答复；老的 {@link #CONSENT_CHANNEL} 仍然接受，老客户端不受影响。
     */
    public static final MinecraftChannelIdentifier CONSENT_REPLY_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "consent_reply");

    /** 代理 → 客户端模组：主菜单右侧的更新日志（内容来自 update-log.txt） */
    public static final MinecraftChannelIdentifier UPDATE_LOG_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "updatelog");

    /** 代理 → 客户端模组：游戏窗口标题栏内容（显示为「澜屿-<内容>」，内容来自 title.yml） */
    public static final MinecraftChannelIdentifier TITLE_CHANNEL =
            MinecraftChannelIdentifier.create("velocityessentials", "title");

    /**
     * 默认的最低客户端版本，仅在 scan.yml 没有配置 {@code min-mod-version} 时生效。
     * 正常情况下改 scan.yml 即可，不需要重新编译插件。
     */
    public static final String CLIENT_VERSION = "1.2.0";

    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;

    private VEConfig config;
    /** 是否已通过改写控制台关服命令应用自定义提示（避免 PreShutdown 重复断开） */
    private volatile boolean customShutdownMessageApplied;
    private ConsentConfig consentConfig;
    /** 注入 / 作弊检测规则（scan.yml） */
    private ScanConfig scanConfig;
    /** 更新日志（update-log.txt） */
    private UpdateLog updateLog;
    /** 客户端窗口标题内容（title.yml，支持随机轮换） */
    private TitleText titleText;
    /** 进入大厅后的欢迎 Title（title.yml 的 lobby-entry 节） */
    private com.bladehonor.ve.title.LobbyTitles lobbyTitles;
    private PlayerSettings playerSettings;
    private PartyManager partyManager;
    /** 好友系统（关系落库，好友申请只在内存里短期有效） */
    private com.bladehonor.ve.friend.FriendManager friendManager;
    private MatchManager matchManager;
    private SocialManager socialManager;
    private TitleStore titleStore;
    private AnnouncementManager announcementManager;
    private ServerStats serverStats;
    private BindBridge bindBridge;
    /** 客户端模组 / HWID：模组校验、封禁同步、跑马灯推送 */
    private HwidManager hwidManager;
    private VeCommand ppCommand;
    private GoCommand goCommand;
    private HubCommand hubCommand;
    /** 举报的 MySQL 持久化存储（未配置数据库时为 null / 不可用，举报仍照常广播） */
    private ReportStore reportStore;
    /** /gm1 举报管理台（同时记住"每个管理员正在观察谁"） */
    private GmCommand gmCommand;
    /** LiteBans 封禁信息查询（代理统一查库，结果推给子服的 %ban_xxx% 变量） */
    private BanStore banStore;
    /** 封禁信息同步（同时维护 %ban_today% 的代理侧缓存） */
    private BanSyncListener banSyncListener;
    /** 运维工具箱（VE 工具模块，已并入 /ve pack|plugin） */
    private com.bladehonor.ve.tools.VeTools toolbox;
    /** IP 累计封禁联动（纯内存计数） */
    private IpBanTracker ipBanTracker;
    private MaintenanceManager maintenanceManager;
    /** 刚提示过"正在送往封禁区"的玩家，用于两条重定向路径之间的提示去重 */
    private final Set<UUID> banNoticeSent = ConcurrentHashMap.newKeySet();

    @Inject
    public VelocityEssentials(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInit(ProxyInitializeEvent event) {
        this.config = new VEConfig(this);
        config.load();
        this.consentConfig = new ConsentConfig(this);
        consentConfig.load();
        this.scanConfig = new ScanConfig(this);
        scanConfig.load();
        this.updateLog = new UpdateLog(this);
        updateLog.load();
        this.titleText = new TitleText(this);
        titleText.load();
        this.lobbyTitles = new com.bladehonor.ve.title.LobbyTitles(this);
        lobbyTitles.load();
        lobbyTitles.register();
        this.playerSettings = new PlayerSettings(this);
        playerSettings.load();

        // 组队系统：队伍落库到 MySQL（重启不丢），同时起定时任务扫描"队长离线超时"（默认 5 分钟自动解散）
        this.partyManager = new PartyManager(this);
        if (config.isModuleEnabled("party")) {
            partyManager.start();
        }

        // 好友系统：关系落库，好友申请只在内存里短期有效
        this.friendManager = new com.bladehonor.ve.friend.FriendManager(this);
        if (config.isModuleEnabled("party")) {
            friendManager.start();
        }

        this.matchManager = new MatchManager(this);

        // 称号（PlayerTitle 的 MySQL 库）：给 %playertitle% 提供缓存，异步刷新
        this.titleStore = new TitleStore(this);
        server.getEventManager().register(this, PostLoginEvent.class,
                login -> titleStore.refreshAsync(login.getPlayer().getUniqueId(),
                        login.getPlayer().getUsername()));
        server.getScheduler().buildTask(this, titleStore::refreshOnline)
                .delay(Duration.ofSeconds(60))
                .repeat(Duration.ofSeconds(60))
                .schedule();

        // 子服在线人数采集（异步 ping + 缓存 + 推送给大厅）
        this.serverStats = new ServerStats(this);
        serverStats.start();

        // 认证状态扩展点：第三方插件注册 BindProvider 后，未认证玩家可转入黑屋池
        this.bindBridge = new BindBridge();

        // 客户端模组 / 硬件指纹：上报 HWID、模组校验、封禁同步与跑马灯推送
        this.hwidManager = new HwidManager(this);
        if (config.isModuleEnabled("hwid")) {
            // 每 5 分钟与 LiteBans 核对一次：封禁到期/解封后清除残留 HWID 记录
            server.getScheduler().buildTask(this, () -> hwidManager.syncBans())
                    .delay(5, java.util.concurrent.TimeUnit.MINUTES)
                    .repeat(5, java.util.concurrent.TimeUnit.MINUTES)
                    .schedule();
            hwidManager.start();
        }

        server.getChannelRegistrar().register(HWID_CHANNEL);
        server.getChannelRegistrar().register(SCAN_CHANNEL);
        server.getChannelRegistrar().register(MARQUEE_CHANNEL);
        server.getChannelRegistrar().register(CONSENT_CHANNEL);
        server.getChannelRegistrar().register(CONSENT_REPLY_CHANNEL);
        server.getChannelRegistrar().register(UPDATE_LOG_CHANNEL);
        server.getChannelRegistrar().register(TITLE_CHANNEL);
        server.getChannelRegistrar().register(AUTH_CHANNEL);
        server.getChannelRegistrar().register(AUTH_REPLY_CHANNEL);
        server.getChannelRegistrar().register(AUTH_OK_CHANNEL);
        server.getChannelRegistrar().register(TP_HERE_CHANNEL);
        if (config.isModuleEnabled("hwid")) {
            server.getEventManager().register(this, new HwidMessageListener(this));
            server.getEventManager().register(this, new ConsentMessageListener(this));
            server.getEventManager().register(this, new HwidGuardListener(this));
            server.getEventManager().register(this, PostLoginEvent.class,
                    login -> hwidManager.onLogin(login.getPlayer()));
        }

        // 举报持久化存储（MySQL）：未配置数据库时自动关闭，举报照常广播
        this.reportStore = new ReportStore(this);
        if (config.isModuleEnabled("datastore")) {
            reportStore.start();
        }

        // 注册 /pp 命令：Velocity 会拦截来自任意后端服务器的该命令，大厅可直接使用
        this.ppCommand = new VeCommand(this);
        if (config.isModuleEnabled("match")) {
            server.getCommandManager().register(
                    server.getCommandManager().metaBuilder("pp").aliases("match").build(),
                    ppCommand
            );

            // 注册 /go 命令：config.yml 的 go-servers 节配置别名 -> Velocity 服务器名
            this.goCommand = new GoCommand(this);
            server.getCommandManager().register(
                    server.getCommandManager().metaBuilder("go").build(),
                    goCommand
            );
        }

        // /ve 根指令（别名 /velocityessentials）：只收管理员查询/传送类子指令；
        // 玩家常用指令（/hub、/report、/gui、/gm1、/backlogin）保持原名。
        this.hubCommand = new HubCommand(this);
        this.gmCommand = new GmCommand(this);
        // 运维工具箱（VE 工具模块）：插件热管理 / 资源包托管与下发 / 入口域名 / 子服版本限制
        String version = server.getPluginManager().getPlugin("velocityessentials")
                .flatMap(container -> container.getDescription().getVersion())
                .orElse("1.0.0");
        this.toolbox = new com.bladehonor.ve.tools.VeTools(
                this, server, logger, dataDirectory, config, version);
        toolbox.start();

        VeRootCommand veRoot = new VeRootCommand(this);
        veRoot.register("pack", "资源包：查看 / 检查 / 重发 / 撤下（/ve pack help）",
                new com.bladehonor.ve.tools.command.VeToolsSubCommand(toolbox, "pack"));
        veRoot.register("plugin", "插件热管理：查看 / 加载 / 卸载 / 重载（/ve plugin help）",
                new com.bladehonor.ve.tools.command.VeToolsSubCommand(toolbox, "plugin"));
        veRoot.register("list", "按玩法查看玩家分布", new VeListCommand(this));
        veRoot.register("player", "查询玩家所在子服", new VePlayerCommand(this));
        veRoot.register("tp", "隐身传送到指定玩家", new VeTeleportCommand(this));
        veRoot.register("tphere", "把玩家传送到你所在位置", new VeTpHereCommand(this));
        veRoot.register("reload", "重载 config.yml 与消息文件", new VeReloadCommand(this));
        veRoot.register("debug", "查看子服缓存 / 手动 ping / 玩家环境快照", new VeDebugCommand(this));
        veRoot.register("hwid", "撤销玩家的设备信息采集同意（hwid reset <玩家>）", new VeHwidCommand(this));
        veRoot.register("unbanhwid", "解除该设备的 HWID 限制（unbanhwid <hwid>）",
                new com.velocitypowered.api.command.SimpleCommand() {
            @Override
            public void execute(com.velocitypowered.api.command.SimpleCommand.Invocation invocation) {
                ppCommand.unbanHwid(invocation.source(), invocation.arguments());
            }

            @Override
            public boolean hasPermission(com.velocitypowered.api.command.SimpleCommand.Invocation invocation) {
                return invocation.source().hasPermission(VeCommand.HWID_PERMISSION);
            }
        });
        veRoot.register("info", "查看插件版本与作者", new VeInfoCommand(this));
        server.getCommandManager().register(
                server.getCommandManager().metaBuilder("ve").aliases("velocityessentials").build(),
                veRoot
        );

        // /hub（别名 /lobby）：回大厅
        if (config.isModuleEnabled("servers")) {
            server.getCommandManager().register(
                    server.getCommandManager().metaBuilder("hub").aliases("lobby").build(),
                    hubCommand
            );
        }

        // /report（别名 /r、/jb）：举报入口；/gm1：举报管理台
        if (config.isModuleEnabled("datastore")) {
            server.getCommandManager().register(
                    server.getCommandManager().metaBuilder("report").aliases("r", "jb").build(),
                    new ReportCommand(this)
            );
            server.getCommandManager().register(
                    server.getCommandManager().metaBuilder("gm1").build(),
                    gmCommand
            );
        }

        // /gui（别名 /menu）：总台入口
        server.getCommandManager().register(
                server.getCommandManager().metaBuilder("gui").aliases("menu").build(),
                new GuiCommand(this)
        );

        // /backlogin（别名 /bl）：小黑屋返回登录服
        server.getCommandManager().register(
                server.getCommandManager().metaBuilder("backlogin").aliases("bl").build(),
                new BackLoginCommand(this)
        );

        // 全服喊话 / 全服邀请 / 定时公告：social 模块
        this.socialManager = new SocialManager(this);
        if (config.isModuleEnabled("social")) {
            registerSocialCommands(config);
            this.announcementManager = new AnnouncementManager(this);
            announcementManager.start();
        }

        // 注册 /party（别名 /zd）与 /friend（别名 /hy）：组队 + 好友（命令名以 partyandfriends.yml 为准）
        if (config.isModuleEnabled("party")) {
            registerOrWarn(config.getPartyCommandName(), config.getPartyCommandAliases(),
                    new PartyCommand(this));
            registerOrWarn("partychat", new String[]{"pc"}, new PartyChatCommand(this));
            registerOrWarn(config.getFriendCommandName(), config.getFriendCommandAliases(),
                    new FriendCommand(this));
            // /msg、/reply 可能与已有命令（/report 的别名 r）冲突：冲突时自动只保留主命令名
            registerOrWarn(config.getMsgCommandName(), config.getMsgCommandAliases(),
                    new FriendMsgCommand(this));
            registerOrWarn(config.getReplyCommandName(), config.getReplyCommandAliases(),
                    new FriendReplyCommand(this));
        }

        // 注册 /maintenance：维护模式开关（状态存 maintenance.yml）
        this.maintenanceManager = new MaintenanceManager(this);
        maintenanceManager.load();
        server.getCommandManager().register(
                server.getCommandManager().metaBuilder("maintenance").build(),
                new MaintenanceCommand(this)
        );
        server.getEventManager().register(this, new MaintenanceLoginListener(this));

        // F3 服务器品牌：拦下子服发来的 minecraft:brand，换成配置里的文本再发给玩家
        if (config.isServerBrandEnabled()) {
            server.getChannelRegistrar().register(BrandListener.channel());
            server.getEventManager().register(this, new BrandListener(this));
            logger.info("F3 服务器品牌已接管：{}", config.getServerBrandText());
        }

        // MOTD：接管服务器列表的两行描述 / 图标 / 人数显示（替代 MiniMOTD）
        // 模块关闭时不注册；enabled 判定放在 ping 时做，这样 /pp reload 改动开关也能即时生效
        if (config.isModuleEnabled("motd")) {
            server.getEventManager().register(this, new MotdListener(this));
        }
        if (config.isMotdEnabled()) {
            logger.info("MOTD 已接管：{} 条文案，图标 = {}",
                    config.getMotdEntries().size(),
                    config.getMotdIcon().isEmpty() ? "不接管" : config.getMotdIcon());
        }

        // 注册插件消息通道：接收大厅转发的匹配/传送请求（兜底路径），并向大厅推送在线人数
        server.getChannelRegistrar().register(CHANNEL);
        server.getChannelRegistrar().register(GO_CHANNEL);
        server.getChannelRegistrar().register(HUB_CHANNEL);
        server.getChannelRegistrar().register(BACKLOGIN_CHANNEL);
        server.getChannelRegistrar().register(STATS_CHANNEL);
        server.getChannelRegistrar().register(SYNC_CHANNEL);
        server.getChannelRegistrar().register(VANISH_CHANNEL);
        server.getChannelRegistrar().register(REPORT_CHANNEL);
        server.getChannelRegistrar().register(REPORT_GUI_CHANNEL);
        server.getChannelRegistrar().register(REPORT_LIST_CHANNEL);
        server.getChannelRegistrar().register(GUI_CHANNEL);
        server.getChannelRegistrar().register(GUI_OPEN_CHANNEL);
        server.getChannelRegistrar().register(GM_OPEN_CHANNEL);
        server.getChannelRegistrar().register(GM_CHANNEL);
        server.getChannelRegistrar().register(GM_PUNISH_CHANNEL);
        server.getChannelRegistrar().register(BAN_CHANNEL);
        if (config.isModuleEnabled("match")) {
            server.getEventManager().register(this, new MatchMessageListener(this));
        }

        if (config.isModuleEnabled("datastore")) {
            // 玩家举报：子服提交后广播给所有在线管理员（带可点击的隐身传送）
            server.getEventManager().register(this, new ReportMessageListener(this));

            // 基岩版举报：子服回报"当前世界玩家"名单，由代理渲染成原生表单
            server.getEventManager().register(this, new ReportListListener(this));

            // 举报管理台（/gm1）：子服箱子界面里点了"隐身传送 / 已处理"，都经 ve:gm 回到这里
            server.getEventManager().register(this, new GmActionListener(this));
        }

        // 总台：子服箱子界面点了按钮 / Java 版玩家请求开界面，都经 ve:gui 回到这里
        server.getEventManager().register(this, new GuiActionListener(this));

        // 举报管理台（/gm1）：子服箱子界面里点了"隐身传送 / 已处理"，都经 ve:gm 回到这里
        server.getEventManager().register(this, new GmActionListener(this));

        // 【实验性】proxy 数据源下：玩家跨服/离线时即时广播最新人数
        server.getEventManager().register(this, new ProxyOnlineTracker(this));

        // 跨服守卫：拦截 /server 命令
        server.getEventManager().register(this, new ServerGuardListener(this));

        // 封禁重定向（首次入服 / 跨服切换）：moderation 模块
        if (config.isModuleEnabled("moderation")) {
            // 先对 login 做 deny + player.disconnect 这条路径（后者在任何 ServerPreConnectEvent 监听器
            // 里都拦不住，所以必须从"连 login 服"这件事本身绕开）
            server.getEventManager().register(this, new InitialBanRedirectListener(this));
            server.getEventManager().register(this, new BanRedirectListener(this));
        }

        // 封禁信息：代理统一查 LiteBans 数据库，通过 ve:ban 推给子服（%ban_xxx% 变量用）
        this.banStore = new BanStore(this);
        this.banSyncListener = new BanSyncListener(this, banStore);
        server.getEventManager().register(this, banSyncListener);
        banSyncListener.startTodayCounter();
        // IP 累计封禁联动：只读轮询 LiteBans 新封禁，达到阈值自动 /tempbanip
        this.ipBanTracker = new IpBanTracker(this);
        this.ipBanTracker.start();

        // 命令补全守卫：无 admin.command.tabcomplete 权限的玩家看不到任何命令补全（白名单除外）
        server.getEventManager().register(this, new CommandTabCompleteGuard(this));

        // 子服踢人处理：普通子服被踢 → 自动回 hub；黑名单服务器被踢 → 直接踢代理
        server.getEventManager().register(this, new KickHandler(this));

        // 组队事件：队长跨服 → 自动集合；断开 → 队长离线计时；重连 → 计时清零
        server.getEventManager().register(this, new PartyListener(this));

        // 好友事件：上线 / 跨服时通知在线好友
        if (config.isModuleEnabled("party")) {
            server.getEventManager().register(this, new FriendListener(this));
        }

        logger.info("=============================================");
        logger.info("VelocityEssentials 已加载，共 {} 个玩法：{}", config.getModeNames().size(), config.getModeNames());
        logger.info("跨服权限节点: {}", ServerGuardListener.PERMISSION);
        logger.info("=============================================");
    }

    /**
     * 注册全服喊话 / 全服邀请命令。
     * 命令名与别名都来自 config.yml 的 {@code social} 节，改配置后重启代理生效。
     */
    private void registerSocialCommands(VEConfig config) {
        if (config.isShoutEnabled() && !config.getShoutCommand().isEmpty()) {
            try {
                var meta = server.getCommandManager()
                        .metaBuilder(config.getShoutCommand())
                        .aliases(config.getShoutAliases().toArray(String[]::new))
                        .build();
                server.getCommandManager().register(meta, new ShoutCommand(this));
                logger.info("全服喊话命令已注册：/{}{}", config.getShoutCommand(),
                        config.getShoutAliases().isEmpty() ? ""
                                : "（别名 " + String.join(", ", config.getShoutAliases()) + "）");
            } catch (Throwable t) {
                logger.warn("注册全服喊话命令失败：{}", t.getMessage());
            }
        }
        if (config.isInviteEnabled() && !config.getInviteCommand().isEmpty()) {
            try {
                var meta = server.getCommandManager()
                        .metaBuilder(config.getInviteCommand())
                        .aliases(config.getInviteAliases().toArray(String[]::new))
                        .build();
                server.getCommandManager().register(meta, new InviteCommand(this));
                logger.info("全服邀请命令已注册：/{}{}", config.getInviteCommand(),
                        config.getInviteAliases().isEmpty() ? ""
                                : "（别名 " + String.join(", ", config.getInviteAliases()) + "）");
            } catch (Throwable t) {
                logger.warn("注册全服邀请命令失败：{}", t.getMessage());
            }
        }
        if (config.isGgEnabled() && !config.getGgCommand().isEmpty()) {
            try {
                var meta = server.getCommandManager()
                        .metaBuilder(config.getGgCommand())
                        .aliases(config.getGgAliases().toArray(String[]::new))
                        .build();
                server.getCommandManager().register(meta, new GgCommand(this));
                logger.info("全服公告命令已注册：/{}{}", config.getGgCommand(),
                        config.getGgAliases().isEmpty() ? ""
                                : "（别名 " + String.join(", ", config.getGgAliases()) + "）");
            } catch (Throwable t) {
                logger.warn("注册全服公告命令失败：{}", t.getMessage());
            }
        }
    }

    /**
     * 注册一条命令；别名与已有命令冲突时自动退化为"只注册主命令名"。
     * 组队 / 好友的命令名都来自 partyandfriends.yml，冲突时不能让整个代理启动失败。
     */
    private void registerOrWarn(String name, String[] aliases,
                                com.velocitypowered.api.command.SimpleCommand command) {
        if (name == null || name.isBlank()) {
            return;
        }
        try {
            server.getCommandManager().register(
                    server.getCommandManager().metaBuilder(name).aliases(aliases).build(), command);
            return;
        } catch (Throwable t) {
            logger.warn("注册命令 /{} 失败（别名 {}）：{}，将只注册主命令名",
                    name, String.join(", ", aliases), t.getMessage());
        }
        try {
            server.getCommandManager().register(
                    server.getCommandManager().metaBuilder(name).build(), command);
        } catch (Throwable t) {
            logger.warn("注册命令 /{} 仍然失败，跳过：{}", name, t.getMessage());
        }
    }

    /** 解析配置的关服断开提示（支持 & 颜色码与多行）；留空返回 null */
    private Component proxyShutdownComponent() {
        String shutdownMessage = config != null ? config.getProxyShutdownMessage() : "";
        if (shutdownMessage == null || shutdownMessage.isBlank()) {
            return null;
        }
        return LegacyComponentSerializer.legacyAmpersand()
                .deserialize(shutdownMessage.replace("\\n", "\n"));
    }

    /**
     * 控制台关服命令拦截：Velocity 官方 /shutdown [reason] 支持传入断开原因，
     * 官方 stop/end/shutdown 默认会使用 “Proxy shutting down.”；这里改写为带配置提示的 shutdown。
     */
    @Subscribe
    public void onConsoleShutdownCommand(CommandExecuteEvent event) {
        if (!(event.getCommandSource() instanceof ConsoleCommandSource)) {
            return;
        }
        String raw = event.getCommand();
        if (raw == null) {
            return;
        }
        String command = raw.trim();
        while (command.startsWith("/")) {
            command = command.substring(1).trim();
        }
        if (command.isEmpty()) {
            return;
        }
        String[] parts = command.split("\\s+", 2);
        String root = parts[0].toLowerCase(java.util.Locale.ROOT);
        if (!(root.equals("stop") || root.equals("end") || root.equals("shutdown"))) {
            return;
        }
        // 官方 /shutdown <reason> 显式传入原因时保留管理员的理由
        if (root.equals("shutdown") && parts.length > 1 && !parts[1].isBlank()) {
            return;
        }
        Component reason = proxyShutdownComponent();
        if (reason == null) {
            return;
        }
        String json = GsonComponentSerializer.gson().serialize(reason);
        event.setResult(CommandExecuteEvent.CommandResult.command("shutdown " + json));
        customShutdownMessageApplied = true;
        logger.info("正在关闭代理，已应用自定义关服提示");
    }

    /**
     * 非控制台命令触发的关服（如 SIGTERM/外部调用）兜底：
     * ProxyShutdownEvent 触发时玩家已经断开，必须用官方 ProxyPreShutdownEvent（玩家断开前触发）。
     */
    @Subscribe
    public void onProxyPreShutdown(ProxyPreShutdownEvent event) {
        if (customShutdownMessageApplied) {
            return;
        }
        Component reason = proxyShutdownComponent();
        if (reason == null) {
            return;
        }
        int notified = 0;
        for (Player player : server.getAllPlayers()) {
            player.disconnect(reason);
            notified++;
        }
        if (notified > 0) {
            logger.info("正在关闭代理，已向 {} 名在线玩家发送关服提示", notified);
        }
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (announcementManager != null) {
            announcementManager.stop();
        }
        if (toolbox != null) {
            toolbox.stop();
        }
        // 关服前等写入队列跑完，避免"刚建的队伍没来得及落库"
        if (partyManager != null) {
            partyManager.close();
        }
        if (friendManager != null) {
            friendManager.close();
        }
        if (banStore != null) {
            banStore.close();
        }
        if (reportStore != null) {
            reportStore.close();
        }
        if (hwidManager != null) {
            hwidManager.close();
        }
        if (playerSettings != null) {
            playerSettings.close();
        }
        logger.info("VelocityEssentials 已卸载");
    }

    public ProxyServer getServer() {
        return server;
    }

    /** LiteBans 封禁信息查询（未配置 litebans-mysql 时为 null） */
    public BanStore getBanStore() {
        return banStore;
    }

    /** 封禁信息同步（同时维护今日封禁人数缓存） */
    public BanSyncListener getBanSyncListener() {
        return banSyncListener;
    }

    /** 运维工具箱（VE 工具模块） */
    public com.bladehonor.ve.tools.VeTools getToolbox() {
        return toolbox;
    }

    /** IP 累计封禁联动 */
    public IpBanTracker getIpBanTracker() {
        return ipBanTracker;
    }

    /** 客户端模组 / HWID 管理器 */
    public HwidManager getHwidManager() {
        return hwidManager;
    }

    /**
     * 小黑屋现在能不能用来接收封禁玩家。
     *
     * <p>「不可用」= 没在 velocity.toml 注册，或者已经被 ping 判定为离线。
     * 这种情况下一律<b>不重定向</b>，让代理版 LiteBans 自己拒绝连接并显示封禁屏幕 ——
     * 硬送到一台没开的服只会让玩家看到"连接超时/无法连接"，还不如直接看到封禁原因。
     */
    public boolean isBanServerAvailable() {
        String name = config.getBanRedirectServer();
        if (server.getServer(name).isEmpty()) {
            return false;
        }
        // 代理刚启动、还没有 ping 快照时 isKnownOffline 返回 false（"还不知道"），保持宽松
        return !serverStats.isKnownOffline(name);
    }

    /** 维护模式（开关 + 白名单） */
    public MaintenanceManager getMaintenanceManager() {
        return maintenanceManager;
    }

    /**
     * 标记"已经给这名玩家提示过正在送往封禁区"。
     *
     * <p>首次入服时有两条路径会同时命中：{@link InitialBanRedirectListener} 改初始服务器、
     * {@link BanRedirectListener} 把 LiteBans 的拒绝改成放行。两条都会调本方法，
     * 只有第一次返回 true，避免玩家聊天栏出现两条一模一样的提示。
     */
    public boolean markBanNotice(UUID playerId) {
        if (!banNoticeSent.add(playerId)) {
            return false;
        }
        server.getScheduler()
                .buildTask(this, () -> banNoticeSent.remove(playerId))
                .delay(5, TimeUnit.SECONDS)
                .schedule();
        return true;
    }

    public Logger getLogger() {
        return logger;
    }

    public Path getDataDirectory() {
        return dataDirectory;
    }

    public VEConfig getConfig() {
        return config;
    }

    public ConsentConfig getConsentConfig() {
        return consentConfig;
    }

    /** 注入 / 作弊检测规则（scan.yml） */
    public ScanConfig getScanConfig() {
        return scanConfig;
    }

    /** 客户端主菜单更新日志（update-log.txt） */
    public UpdateLog getUpdateLog() {
        return updateLog;
    }

    /** 客户端窗口标题内容（title.yml，支持随机轮换） */
    public TitleText getTitleText() {
        return titleText;
    }

    /** 进入大厅后的欢迎 Title（title.yml 的 lobby-entry 节） */
    public com.bladehonor.ve.title.LobbyTitles getLobbyTitles() {
        return lobbyTitles;
    }

    public PlayerSettings getPlayerSettings() {
        return playerSettings;
    }

    public ServerStats getServerStats() {
        return serverStats;
    }

    public MatchManager getMatchManager() {
        return matchManager;
    }

    public SocialManager getSocialManager() {
        return socialManager;
    }

    public TitleStore getTitleStore() {
        return titleStore;
    }

    public PartyManager getPartyManager() {
        return partyManager;
    }

    /** 好友系统 */
    public com.bladehonor.ve.friend.FriendManager getFriendManager() {
        return friendManager;
    }

    public BindBridge getBindBridge() {
        return bindBridge;
    }

    public VeCommand getVeCommand() {
        return ppCommand;
    }

    public GoCommand getGoCommand() {
        return goCommand;
    }

    public HubCommand getHubCommand() {
        return hubCommand;
    }

    /** 举报的 MySQL 持久化存储；未启用时为 null（调用方需判 null / {@code isAvailable()}） */
    public ReportStore getReportStore() {
        return reportStore;
    }

    /** /gm1 举报管理台 */
    public GmCommand getGmCommand() {
        return gmCommand;
    }
}

