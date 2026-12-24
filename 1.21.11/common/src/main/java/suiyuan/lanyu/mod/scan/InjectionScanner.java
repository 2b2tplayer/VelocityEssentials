package suiyuan.lanyu.mod.scan;

import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.platform.Platform;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 客户端环境自检：收集 JVM 注入参数、已加载 DLL、运行中的进程与模组列表。
 *
 * <p>这里只做<b>采集</b>，不做判定；黑名单匹配放在代理（scan.yml）。
 */
public final class InjectionScanner {

    private static final int MAX_PROCESSES = 400;
    private static final int MAX_FIELD_LENGTH = 16000;
    /**
     * 设备码伪装器特征（模块名 / 进程名 / javaagent 路径子串，不区分大小写）。
     *
     * <p>这类工具通过 inline hook / IAT hook 改写 WMI、注册表、网卡、OpenGL 的返回值来伪造 HWID，
     * 常见日志标记是 HardwareHook / ENVSDK / F3Hook / WMIHook。
     */
    private static final String[] SPOOFER_MARKERS = {
            "spoofer", "hwidspoof", "hardwarehook", "envsdk", "f3hook", "wmihook"
    };

    private InjectionScanner() {
    }

    public static ScanReport scan() {
        // native 核心优先：覆盖面和准确度都高于纯 Java，加载失败才回落
        ScanReport nativeReport = NativeCore.scan();
        if (nativeReport != null) {
            List<String> flags = new ArrayList<>();
            for (String flag : nativeReport.flags().split(",")) {
                addFlag(flags, flag.trim());
            }
            List<String> agents = new ArrayList<>();
            if (!nativeReport.agents().isEmpty()) {
                agents.add(nativeReport.agents());
            }
            String jvmAgents = collectAgents(flags);
            if (!jvmAgents.isEmpty()) {
                agents.add(jvmAgents);
            }
            collectJvmRuntime(flags);
            applyDllHeuristics(nativeReport.dlls(), flags);
            applySpooferHeuristics(nativeReport.dlls(), flags);
            applySpooferHeuristics(nativeReport.processes(), flags);
            applyFingerprintHeuristics(flags);
            ScanReport report = new ScanReport(Platform.modList(), nativeReport.dlls(),
                    nativeReport.processes(), join(agents), join(flags));
            LanyuMod.LOGGER.debug("环境自检完成（native 核心，加载器 {}）：{}",
                    Platform.loaderName(), report.summary());
            return report;
        }

        List<String> flags = new ArrayList<>();
        String agents = collectAgents(flags);
        List<String> modules = NativeModules.listLoadedModules();
        String dlls = join(modules);
        String processes = join(listProcesses());
        String mods = Platform.modList();
        applyDllHeuristics(new ArrayList<>(modules), flags);
        applySpooferHeuristics(dlls, flags);
        applySpooferHeuristics(processes, flags);
        applyFingerprintHeuristics(flags);
        ScanReport report = new ScanReport(mods, dlls, processes, agents, join(flags));
        LanyuMod.LOGGER.debug("环境自检完成（纯 Java 回落，加载器 {}）：{}",
                Platform.loaderName(), report.summary());
        return report;
    }

    /** JVM 启动参数里的注入项：-javaagent / -agentlib / -agentpath / -Xbootclasspath */
    private static String collectAgents(List<String> flags) {
        List<String> agents = new ArrayList<>();
        try {
            for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
                if (arg == null) {
                    continue;
                }
                String lower = arg.toLowerCase(Locale.ROOT);
                if (lower.startsWith("-javaagent:") || lower.startsWith("-agentlib:")
                        || lower.startsWith("-agentpath:")) {
                    agents.add(arg);
                    addFlag(flags, "JAVA_AGENT");
                    // agent 的 jar/路径里带伪装器特征：明确是设备码伪装程序的 JVM 入口
                    if (hasSpooferMarker(lower)) {
                        addFlag(flags, "HWID_SPOOFER");
                    }
                } else if (lower.startsWith("-xbootclasspath")) {
                    agents.add(arg);
                    addFlag(flags, "BOOTCLASSPATH");
                }
            }
        } catch (Throwable ignored) {
            // 取不到 JVM 参数不算致命问题
        }
        return join(agents);
    }

    /**
     * 运行时热注入痕迹（只在带 native 核心时执行，纯 Java 版保持原行为）。
     *
     * <p>1. 环境变量注入：{@code _JAVA_OPTIONS / JAVA_TOOL_OPTIONS / JDK_JAVA_OPTIONS}
     * 会被 JVM 自动追加成启动参数，启动器自己不会设置，出现在这里基本都是外挂启动器加的；
     * <p>2. 线程名：{@code RMI TCP Accept* / JMX server*} —— 正常客户端不开 JMX，
     * 这两个线程基本只会在有外挂/管理工具开启 JMX 时出现。
     * {@code Attach Listener} 线程名**千万不能检查**：JDK 安装的机器上任何 Java 进程启动就有，
     * 它是 attach API 的服务器端，正常玩家 100% 都会被误报。
     * <p>3. {@code jdk.attach.allowAttachSelf}：开启自附加同样是为了运行时注入。
     */
    private static void collectJvmRuntime(List<String> flags) {
        try {
            for (String key : new String[]{"_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS"}) {
                String value = System.getenv(key);
                if (value == null) {
                    continue;
                }
                String lower = value.toLowerCase(Locale.ROOT);
                if (lower.contains("-javaagent") || lower.contains("-agentlib")
                        || lower.contains("-agentpath")) {
                    addFlag(flags, "JAVA_AGENT_ENV");
                }
            }
        } catch (Throwable ignored) {
            // 受限环境读不到环境变量
        }
        try {
            for (Thread thread : Thread.getAllStackTraces().keySet()) {
                String name = thread.getName();
                if (name.startsWith("RMI TCP Accept") || name.startsWith("JMX server")) {
                    addFlag(flags, "JMX_AGENT");
                }
            }
        } catch (Throwable ignored) {
            // 取不到线程列表不算致命问题
        }
        try {
            if (System.getProperty("jdk.attach.allowAttachSelf") != null) {
                addFlag(flags, "JVM_ATTACH_PROP");
            }
        } catch (Throwable ignored) {
            // 安全管理器拒绝读取属性时忽略
        }
    }

    /** 当前运行中的进程名（纯 Java，无需 JNA） */
    private static List<String> listProcesses() {
        List<String> names = new ArrayList<>();
        try (Stream<ProcessHandle> stream = ProcessHandle.allProcesses()) {
            stream.limit(MAX_PROCESSES).forEach(handle -> handle.info().command()
                    .ifPresent(command -> names.add(fileName(command))));
        } catch (Throwable ignored) {
            // 受限环境取不到进程列表时留空
        }
        return names;
    }

    private static String fileName(String path) {
        int slash = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    /** 本模组自己释放的 native DLL，不算第三方可疑模块 */
    private static boolean isOwnNativeFile(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.startsWith("wutil_") && lower.endsWith(".dll");
    }

    private static void addFlag(List<String> flags, String flag) {
        if (!flag.isEmpty() && !flags.contains(flag)) {
            flags.add(flag);
        }
    }

    /** DLL 启发式判定：随机名（高度可疑）/ 未签名，结果写进 flags 供代理匹配 */
    private static void applyDllHeuristics(String dlls, List<String> flags) {
        if (dlls == null || dlls.isEmpty()) {
            return;
        }
        for (String entry : dlls.split(",")) {
            String path = entry.trim();
            if (path.isEmpty()) {
                continue;
            }
            // 系统目录 / 运行库 / 游戏自带原生库一律跳过：这些标记会被代理当作"确证"，
            // 误报会导致正常玩家被举报后直接封禁
            if (Heuristics.isTrusted(path)) {
                continue;
            }
            String name = fileName(path);
            if (isOwnNativeFile(name)) {
                continue;
            }
            // 标记里带上模块名，代理日志和 /pp debug 能直接看出是哪个 DLL 触发的
            if (Heuristics.randomLike(name)) {
                addFlag(flags, "OBFUSCATED_MODULE(" + name + ")");
            }
            if (Heuristics.isUnsigned(path)) {
                addFlag(flags, "UNSIGNED_MODULE(" + name + ")");
            }
        }
    }

    private static void applyDllHeuristics(List<String> modules, List<String> flags) {
        applyDllHeuristics(String.join(",", modules), flags);
    }

    /** 模块 / 进程名里出现伪装器特征 → 标记 HWID_SPOOFER（代理侧确证后自动处理） */
    private static void applySpooferHeuristics(String entries, List<String> flags) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        for (String entry : entries.split(",")) {
            String path = entry.trim();
            if (path.isEmpty()) {
                continue;
            }
            String name = fileName(path);
            if (hasSpooferMarker(name.toLowerCase(Locale.ROOT))) {
                addFlag(flags, "HWID_SPOOFER(" + name + ")");
            }
        }
    }

    /** 模组 jar / 字节码指纹：不依赖模组名和简介，交给代理 known-fingerprints 判定 */
    private static void applyFingerprintHeuristics(List<String> flags) {
        String fingerprints = FingerprintScanner.scan();
        if (fingerprints == null || fingerprints.isEmpty()) {
            return;
        }
        for (String token : fingerprints.split(",")) {
            addFlag(flags, token.trim());
        }
    }

    private static boolean hasSpooferMarker(String lower) {
        for (String marker : SPOOFER_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static String join(List<String> values) {
        if (values.isEmpty()) {
            return "";
        }
        String joined = String.join(",", values);
        return joined.length() > MAX_FIELD_LENGTH
                ? joined.substring(0, MAX_FIELD_LENGTH)
                : joined;
    }
}
