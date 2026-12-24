package suiyuan.lanyu.mod.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.network.chat.Component;
import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.client.gui.ConsentScreen;
import suiyuan.lanyu.mod.client.gui.LanyuPauseScreen;
import suiyuan.lanyu.mod.client.gui.MenuState;
import suiyuan.lanyu.mod.client.hud.MarqueeHud;
import suiyuan.lanyu.mod.client.hud.PvpHud;
import suiyuan.lanyu.mod.client.util.LegacyText;
import suiyuan.lanyu.mod.hwid.HwidCollector;
import suiyuan.lanyu.mod.net.AuthOkPayload;
import suiyuan.lanyu.mod.net.AuthRequestPayload;
import suiyuan.lanyu.mod.net.AuthResponsePayload;
import suiyuan.lanyu.mod.net.AuthSigner;
import suiyuan.lanyu.mod.net.ClientNetwork;
import suiyuan.lanyu.mod.net.ConsentPayload;
import suiyuan.lanyu.mod.net.ConsentReplyPayload;
import suiyuan.lanyu.mod.net.HwidPayload;
import suiyuan.lanyu.mod.net.ScanPayload;
import suiyuan.lanyu.mod.net.SocialPayload;
import suiyuan.lanyu.mod.net.TitlePayload;
import suiyuan.lanyu.mod.net.UpdateLogPayload;
import suiyuan.lanyu.mod.platform.Platform;
import suiyuan.lanyu.mod.scan.InjectionScanner;
import suiyuan.lanyu.mod.scan.LogWatcher;
import suiyuan.lanyu.mod.scan.RuntimeMonitor;
import suiyuan.lanyu.mod.scan.ScanReport;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端运行时：与加载器无关的那部分逻辑全在这里。
 *
 * <p>各加载器模块只负责三件事：注册报文类型、把收到的报文转给这里、每 tick 调 {@link #tick}。
 */
public final class ClientRuntime {

    /** jar 内是否带 native 核心资源：不带 = 纯 Java 版（只做基础注入检测） */
    private static final String NATIVE_RESOURCE = "/assets/velocityessentials/native/wutil_x64.dll";
    private static final boolean JAVA_ONLY = ClientRuntime.class.getResource(NATIVE_RESOURCE) == null;
    private static final boolean WINDOWS = System.getProperty("os.name", "")
            .toLowerCase().contains("win");

    /** 待展示的设备信息收集确认文本（按行拆分，等切服完成并且玩家移动后才真正弹窗） */
    private static List<Component> pendingConsent;
    /** 弹窗标题（与正文一起由服务端 config.yml 下发） */
    private static Component pendingConsentTitle = Component.empty();
    /** 就绪后的等待刻数（稳 2 秒再弹，避免正卡在切服瞬间） */
    private static int consentWait;
    /** 本次会话是否已上报过 HWID（切服不再重复上报） */
    private static boolean hwidSent;
    /** 进服后等验证挑战的刻数（等不到就兜底上报，兼容关掉 require-auth 的代理） */
    private static int waitAuthTicks;
    /** 本次代理会话下发的验证令牌（代理重启即失效，掉线重连时免重复挑战） */
    private static volatile String sessionToken;
    /** 兜底等待上限：6 秒 */
    private static final int AUTH_WAIT_TICKS = 120;

    /** 周期性环境复查间隔：60 秒（1200 刻） */
    private static final int SCAN_INTERVAL_TICKS = 1200;
    private static int scanTicks;
    /** 后台扫描完成后待发送的复查结果 */
    private static volatile ScanReport pendingScanUpdate;
    private static final java.util.concurrent.atomic.AtomicBoolean SCAN_RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.ExecutorService SCAN_POOL =
            java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "lanyu-scan");
                thread.setDaemon(true);
                return thread;
            });

    private ClientRuntime() {
    }

    /** jar 里是否带了 Windows 原生核心 */
    public static boolean nativeCore() {
        return !JAVA_ONLY;
    }

    // ------------------------------------------------------------------
    // 网络报文回调（由加载器模块转进来）
    // ------------------------------------------------------------------

    public static void onSocial(SocialPayload payload) {
        MarqueeHud.push(payload.text(), payload.color(), payload.durationMs());
    }

    public static void onUpdateLog(UpdateLogPayload payload) {
        MenuState.setLog(payload.text());
    }

    /** 代理下发的窗口标题内容（「VelocityEssentials-<内容>」） */
    public static void onTitle(TitlePayload payload) {
        ClientWindow.setContent(payload.text());
    }

    /**
     * 代理下发的模组验证挑战（专用通道 {@code lanyuservermods:auth_req}）。
     *
     * <p>用内置密钥对 {@code nonce|hwid|version} 签名后回过去，代理校验通过才会
     * 采信后续的 HWID / 环境快照报文。报文里的 HWID 可以被随便伪造，
     * 但签名伪造不出来 —— 这就堵住了"自定义客户端直接发假 hwid 冒充装模组"。
     */
    public static void onAuthRequest(AuthRequestPayload payload) {
        String nonce = payload.nonce();
        if (nonce == null || nonce.isEmpty()) {
            return;
        }
        // 还没真正进入游戏（配置/加载阶段）时发 play 阶段报文会失败，直接等代理下一次重发
        Minecraft client = Minecraft.getInstance();
        if (client.getConnection() == null) {
            return;
        }
        try {
            String hwid = HwidCollector.get();
            String version = Platform.modVersion();
            ClientNetwork.send(new AuthResponsePayload(nonce, hwid, version,
                    AuthSigner.sign(nonce, hwid, version),
                    "ec",
                    AuthSigner.devicePubKey(),
                    AuthSigner.deviceSign(nonce, hwid, version),
                    sessionToken == null ? "" : sessionToken));
            // 验证应答之后再发 HWID：同一条 TCP 连接按顺序到达，
            // 代理必然是"先验证通过、后收到 HWID"，不需要再靠暂存兜时序
            if (!hwidSent) {
                hwidSent = true;
                sendHwid(client);
            }
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("模组验证应答失败：{}", e);
        }
    }

    /** 代理下发本次会话令牌（{@code lanyuservermods:auth_ok}）：掉线重连时带上它免重复挑战 */
    public static void onAuthOk(AuthOkPayload payload) {
        String token = payload.token();
        if (token == null || token.isEmpty()) {
            return;
        }
        sessionToken = token;
    }

    public static void onConsent(ConsentPayload payload) {
        String[] raw = payload.text().split("\n", 2);
        List<Component> lines = new ArrayList<>();
        if (raw.length > 1) {
            for (String bodyLine : raw[1].split("\n")) {
                Component parsed = LegacyText.parse(bodyLine);
                if (!parsed.getString().isEmpty()) {
                    lines.add(parsed);
                }
            }
        }
        pendingConsentTitle = LegacyText.parse(raw[0]);
        pendingConsent = lines;
        consentWait = 40;
        LanyuMod.LOGGER.info("收到设备信息收集确认请求（{} 行），等待进入大厅后弹出", lines.size());
    }

    // ------------------------------------------------------------------
    // 每 tick 的客户端逻辑
    // ------------------------------------------------------------------

    /**
     * 任何界面即将打开时调用（NeoForge Opening / Fabric BEFORE_INIT）。
     * 负责在界面渲染之前：① 把原版 PauseScreen 换成澜屿菜单 ② 立刻修正窗口标题。
     */
    public static void onScreenOpening(Minecraft client, net.minecraft.client.gui.screens.Screen newScreen) {
        if (newScreen instanceof PauseScreen
                && !(newScreen instanceof suiyuan.lanyu.mod.client.gui.LanyuPauseScreen)) {
            client.gui.setScreen(new suiyuan.lanyu.mod.client.gui.LanyuPauseScreen());
            // 上面的 setScreen 会再次触发 Opening/BEFORE_INIT，但 newScreen 已经是 LanyuPauseScreen，直接返回
            return;
        }
        ClientWindow.fixTitleNow(client);
    }

    public static void tick(Minecraft client) {
        // 窗口图标 + 标题栏（主菜单也生效）
        ClientWindow.tick(client);

        // PvP HUD：I 键切换自动疾跑 + 保持疾跑状态
        PvpHud.tick(client);

        // 运行时检测（带 native 核心的版本才启用，纯 Java 版保持原行为）：
        // 主线程卡顿统计 + 后台日志监控（运行时 attach agent 的告警会写进 latest.log）
        if (nativeCore()) {
            RuntimeMonitor.tick(client.level != null && client.player != null);
            if (!LogWatcher.started()) {
                LogWatcher.start(Platform.gameDir().resolve("logs").resolve("latest.log"));
            }
        }

        // 把原版 ESC 暂停菜单替换为澜屿菜单：正常走 loader 级的 Opening 事件（NeoForge）
        // 或 BEFORE_INIT（Fabric），这是 tick 级的兜底，防止漏掉的情况
        if (client.gui.screen() instanceof PauseScreen
                && !(client.gui.screen() instanceof suiyuan.lanyu.mod.client.gui.LanyuPauseScreen)) {
            client.gui.setScreen(new suiyuan.lanyu.mod.client.gui.LanyuPauseScreen());
        }

        // 立刻重设窗口标题：原版/NeoForge 在打开任何界面时都会把标题改回 "Minecraft..."，
        // 之前依赖 tick 兜底导致标题栏闪一下 Minecraft 的默认标题
        ClientWindow.fixTitleNow(client);

        boolean connected = client.getConnection() != null;
        if (!connected) {
            if (hwidSent) {
                resetSession();
            }
            return;
        }

        if (!hwidSent) {
            // 先等代理下发验证挑战，收到后立刻应答并上报 HWID（顺序由同一条连接保证）：
            // 这样代理一定是"先验证通过、再收到 HWID"，不会出现 HWID 先到的情况。
            // 代理关闭了 hwid.require-auth 或版本较老时不会下发挑战，等够时间后兜底上报
            if (++waitAuthTicks >= AUTH_WAIT_TICKS) {
                hwidSent = true;
                HwidCollector.clearCache();
                sendHwid(client);
            }
        }

        // 进服后每 60 秒复查一次环境：作弊程序通常是在进入游戏之后才注入的，
        // 只在进服瞬间扫一次会漏掉；扫描放到后台线程，避免卡主线程。
        if (++scanTicks >= SCAN_INTERVAL_TICKS) {
            scanTicks = 0;
            scheduleScanUpdate();
        }
        ScanReport update = pendingScanUpdate;
        if (update != null) {
            pendingScanUpdate = null;
            sendScanUpdate(client, update);
        }

        if (pendingConsent == null) {
            return;
        }
        if (client.level == null || client.player == null) {
            consentWait = 0;
            return;
        }
        if (consentWait > 0) {
            consentWait--;
            return;
        }
        List<Component> lines = pendingConsent;
        pendingConsent = null;
        LanyuMod.LOGGER.info("玩家已进入大厅，弹出设备信息收集确认");
        try {
            client.gui.setScreen(new ConsentScreen(pendingConsentTitle, lines,
                    accepted -> ClientNetwork.send(
                            new ConsentReplyPayload(accepted ? "accept" : "deny"))));
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("打开设备信息收集弹窗失败：{}", e.getMessage());
        }
    }

    private static void resetSession() {
        hwidSent = false;
        waitAuthTicks = 0;
        // 令牌故意不清：同一局游戏内掉线重连可以继续带 token，省一次完整挑战；
        // 它只存在内存里，游戏进程退出或代理重启都会自然失效
        scanTicks = 0;
        pendingScanUpdate = null;
        pendingConsent = null;
        consentWait = 0;
        MarqueeHud.clear();
        MenuState.clear();
        RuntimeMonitor.reset();
        LogWatcher.reset();
    }

    // ------------------------------------------------------------------
    // 上报
    // ------------------------------------------------------------------

    private static void sendHwid(Minecraft client) {
        if (client.getConnection() == null) {
            return;
        }
        String version = Platform.modVersion();
        // 标记客户端版本与系统：代理据此拒绝「Windows + 纯 Java 版」的组合，
        // 非 Windows 继续走纯 Java 基础注入检测。
        String marker = (JAVA_ONLY ? "JAVA_VERSION" : "NATIVE_CORE")
                + (WINDOWS ? ",OS_WIN" : ",OS_NONWIN");
        try {
            // 先算 HWID：其中的 native 交叉校验会决定是否附带 HWID_MISMATCH
            String hwid = HwidCollector.get();
            // 随 HWID 一起上报本次会话的客户端环境快照（注入参数 / DLL / 进程 / 模组列表），
            // 代理侧落库后可用 /pp debug <玩家> 查看；举报时命中黑名单才作为封禁依据。
            ScanReport scan = InjectionScanner.scan();
            LanyuMod.LOGGER.info("环境快照已采集：{}", scan.summary());
            // 标记放在最前面，保证字段被截断时也一定保留；运行时标记次之，最后是扫描结果
            String runtime = runtimeFlags();
            String flags = marker
                    + (runtime.isEmpty() ? "" : "," + runtime)
                    + (scan.flags().isBlank() ? "" : "," + scan.flags());
            // 必须按 HwidPayload 各字段的 writeUtf 上限裁剪，否则编码失败会直接断线
            ClientNetwork.send(new HwidPayload(
                    limit(hwid, 128),
                    limit(version, 32),
                    limit(scan.mods(), 4096),
                    limit(scan.dlls(), 8192),
                    limit(scan.processes(), 8192),
                    limit(scan.agents(), 2048),
                    limit(flags, 16384)));
        } catch (Throwable e) {
            LanyuMod.LOGGER.debug("HWID 上报失败：{}", e.getMessage());
        }
    }

    /** 运行时监控（卡顿 / 日志 / 设备码校验）产生的标记 */
    private static String runtimeFlags() {
        StringBuilder out = new StringBuilder();
        if (HwidCollector.mismatch()) {
            appendFlags(out, "HWID_MISMATCH");
        }
        // 硬件指纹一个都没读到：不做兜底，代理据此直接把玩家限制到黑屋匹配
        if (HwidCollector.readFailed()) {
            appendFlags(out, "HWID_READ_FAILED");
        }
        appendFlags(out, RuntimeMonitor.flags());
        appendFlags(out, LogWatcher.flags());
        return out.toString();
    }

    private static void appendFlags(StringBuilder out, String flags) {
        if (flags == null || flags.isBlank()) {
            return;
        }
        if (out.length() > 0) {
            out.append(',');
        }
        out.append(flags);
    }

    /** 按网络层字段上限裁剪，避免 writeUtf 抛 EncoderException 导致掉线 */
    private static String limit(String value, int max) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /** 后台线程复查环境，结果留给下一 tick 在主线程发送 */
    private static void scheduleScanUpdate() {
        if (!SCAN_RUNNING.compareAndSet(false, true)) {
            return;
        }
        SCAN_POOL.submit(() -> {
            try {
                pendingScanUpdate = InjectionScanner.scan();
            } catch (Throwable e) {
                LanyuMod.LOGGER.debug("周期性环境复查失败：{}", e.getMessage());
            } finally {
                SCAN_RUNNING.set(false);
            }
        });
    }

    /** 把复查结果发给代理（代理命中规则时提醒在线管理员） */
    private static void sendScanUpdate(Minecraft client, ScanReport scan) {
        if (client.getConnection() == null) {
            return;
        }
        String marker = (JAVA_ONLY ? "JAVA_VERSION" : "NATIVE_CORE")
                + (WINDOWS ? ",OS_WIN" : ",OS_NONWIN");
        String runtime = runtimeFlags();
        String flags = marker
                + (runtime.isEmpty() ? "" : "," + runtime)
                + (scan.flags().isBlank() ? "" : "," + scan.flags());
        try {
            ClientNetwork.send(new ScanPayload(
                    limit(scan.mods(), 4096),
                    limit(scan.dlls(), 8192),
                    limit(scan.processes(), 8192),
                    limit(scan.agents(), 2048),
                    limit(flags, 16384)));
        } catch (Throwable e) {
            LanyuMod.LOGGER.debug("环境复查上报失败：{}", e.getMessage());
        }
    }
}
