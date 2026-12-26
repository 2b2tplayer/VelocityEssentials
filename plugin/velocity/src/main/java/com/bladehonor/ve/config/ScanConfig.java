package com.bladehonor.ve.config;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.hwid.HwidStore;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 客户端注入 / 作弊检测规则，单独放在 {@code scan.yml} 里。
 *
 * <p>模组只上报原始数据（模组列表、DLL、进程、JVM 注入参数），
 * 黑名单与封禁规则全部放这里：改规则不用重新发模组。
 *
 * <p>匹配方式：不区分大小写、子串匹配。
 *
 * <p>封禁判定只用"强证据"：注入参数、DLL 路径、模组 id、native 内存标记；
 * 进程名撞名太多，只作管理员提示，永远不作为封禁依据 ——
 * 早前按 {@code injector.exe} 这类名字封人导致过误封。
 */
public final class ScanConfig {

    private static final String FILE_NAME = "scan.yml";

    private static final String DEFAULT_FILE = """
            # 客户端注入 / 作弊检测
            # 模组上报的原始数据可用 /ve debug <玩家> 查看
            # 匹配规则：不区分大小写、子串匹配
            # 自动封禁开关：ban-on-report 开启后，命中任意"强证据"即自动按 ban-duration 下发
            #               /tempban，由控制台身份执行，不需要管理员在线。
            #               进程名（known-processes）只是提示，永远不参与封禁判定。

            enabled: true

            # 注入检测强度（对所有人生效，管理员没有特权）：
            #   1 = 不检测（只采集环境快照，不提示、不进黑屋、不封禁）
            #   2 = 检测到进黑屋（HWID 加入黑名单 + 匹配只进黑屋池，并写日志到下面的目录）
            #   3 = 检测到直接封禁（按 ban-duration / ban-reason 下发 /tempban）
            #   4 = 检测到先进黑屋，之后只有玩家被举报才封禁；
            #       举报时目标不在线或未登录则无效（不会补封）
            inject-mode: 3

            # 命中日志保存目录（相对插件目录，自动创建）；留空 = 不写文件
            inject-log-folder: "logs"

            # 允许的最低模组版本（低于它的客户端会被踢出，提示"请更新客户端版本"）
            # 发新版模组时改这里即可，不需要重新编译插件；留空表示不检查版本
            min-mod-version: "1.0.8"

            # 命中自动封禁（时长按 LiteBans 语法：3650d = 约十年）
            ban-on-report: true
            ban-duration: "3650d"
            ban-reason: "注入作弊程序"

            # 命中下列任意一项即视为"确证"
            # 注入参数（-javaagent / -agentlib 等原始参数）
            known-agents:
              - "vape"
              - "injector"

            # 已加载 DLL（按路径子串匹配）
            known-dlls:
              - "vape"
              - "injector"
              - "cheatengine"
              - "xenos"
              - "extremeinjector"
              - "frida"
              - "squalr"
              - "wemod"

            # 运行中的进程名
            # 注意：进程名撞名概率高（injector.exe / x64dbg 之类），只用于提示管理员，
            #      不参与自动封禁判定，删掉也不影响其它规则
            known-processes:
              - "vape"
              - "injector"
              - "cheatengine"
              - "x64dbg"
              - "x32dbg"
              - "ollydbg"
              - "ida64"
              - "ida32"
              - "processhacker"
              - "dnspy"
              - "frida"
              - "squalr"
              - "wemod"
              - "extremeinjector"
              - "xenos"

            # 已装模组（模组 id@version）
            known-mods:
              - "vape"
              - "wurst"
              - "meteor-client"
              - "aristois"
              - "impact"
              - "bleachhack"
              - "liquidbounce"
              - "novoline"
              - "sigma"

            # native 核心的内存标记（手动映射 / 无文件backing 的可执行模块）
            # UNSIGNED_MODULE / OBFUSCATED_MODULE 由客户端启发式判定上报
            # 注意：unsigned_module 只建议提示、不要自动封禁 ——
            # 很多正常模组会把 JNI 原生库解压到临时目录且没有数字签名（如 c2me）
            known-flags:
              - "memory_module"
              - "phantom_module"
              - "manual_map"
              - "injected"
              - "obfuscated_module"

            # 客户端模组指纹规则（不只看模组名/简介）：
            # 客户端从 mods 目录采集 jar/条目索引/元数据/包名/类字节码特征并上报 fp* 标记，
            # 例如 fpjar: / fpidx: / fpmeta: / fppkg: / fpstr:，可按新样本继续追加
            # 注意：fpstr 只放足够独特的作弊字符串，fullbright / disabler 等通用词容易误报，不要添加
            known-fingerprints:
              - "fpjar:4618a9dd2931d672"
              - "fpidx:0e675a6db260cd5c"
              - "fpmeta:4abfac95e73721ab"
              - "fppkg:newzkmjnic"
              - "fpstr:crystalaura"
              - "fpstr:chestesp"
              - "fpstr:scaffold"
              - "fpstr:nofall"
              - "fpstr:autoclicker"
              - "fpstr:killaura"
              - "fpjar:5edd8d80931738d9"
              - "fpidx:c6dd8e49f9c67baa"
              - "fpmeta:2c5a5b0702d8c923"
              - "fppkg:tech/naven"
              - "fpstr:fakeplayer"
              - "fpjar:a1f11aebec79d820"
              - "fpidx:5c9337a8101a739b"
              - "fppkg:dev/southside"
              - "fpstr:bedaura"
              - "fpstr:triggerbot"
              - "fpjar:5006a102af8e8832"
              - "fpidx:ef85539d1e53c671"
              - "fpmeta:b1f7cad35f4bb460"
              - "fppkg:yigdtlg8oq50x1fh"
              - "fpjar:f288a469e08487de"
              - "fpidx:9b411932c455ef0a"
              - "fpmeta:71ca60ed00984d05"
              - "fppkg:client/nilore"
              - "fpjar:cf82fa6df9b83fbe"
              - "fpidx:bd05dfca6e48a86a"
              - "fppkg:ujic6lbtsr64d6tr"
              - "fpstr:tracers"
              - "fpjar:74da9eabcf217aba"
              - "fpidx:85e8f8350e3734f1"
              - "fppkg:wtf/core"
              - "fppkg:wtf/zkm"
              - "fppkg:xyz/daikirai"

            # 模组白名单：开启后，白名单外的模组会被上报并联动"黑屋"处理
            # 关闭后只按 known-mods 黑名单判定
            mod-whitelist:
              enabled: true
              allow:
                - "velocityessentials"
                - "fabric-api"
                - "fabricloader"
                - "sodium"
                - "lithium"
                - "iris"
                - "indium"
                - "krypton"
                - "ferritecore"
                - "memoryleakfix"
                - "c2me"
                - "modernfix"
                - "noisium"
                - "entityculling"
                - "dynamic-fps"
                - "appleskin"
                - "modmenu"
                - "cloth-config"
            """;

    private final VelocityEssentials plugin;

    private boolean enabled = true;
    /** 注入检测强度：1 不检测 / 2 命中进黑屋（HWID 黑名单 + 日志） / 3 命中直接封禁 */
    private int injectMode = 3;
    /** 命中日志目录（相对插件目录）；空串表示不写文件 */
    private String injectLogFolder = "logs";
    /** 允许的最低模组版本：配置里没写时沿用插件内置的版本号（发新版通常直接改 scan.yml） */
    private String minModVersion = VelocityEssentials.CLIENT_VERSION;
    private boolean banOnReport = true;
    private String banDuration = "3650d";
    private String banReason = "注入作弊程序";
    private List<String> knownAgents = new ArrayList<>();
    private List<String> knownDlls = new ArrayList<>();
    private List<String> knownProcesses = new ArrayList<>();
    private List<String> knownMods = new ArrayList<>();
    private List<String> knownFlags = new ArrayList<>(List.of(
            "memory_module", "phantom_module", "manual_map", "injected",
            "obfuscated_module"));
    /** 客户端指纹规则：默认内置从现有样本提取的 jar/包名/字节码特征，可在 scan.yml 覆盖 */
    private List<String> knownFingerprints = new ArrayList<>(List.of(
            "fpjar:4618a9dd2931d672", "fpidx:0e675a6db260cd5c", "fpmeta:4abfac95e73721ab", "fppkg:newzkmjnic", "fpstr:crystalaura", "fpstr:chestesp", "fpstr:scaffold", "fpstr:nofall", "fpstr:autoclicker", "fpstr:killaura", "fpjar:5edd8d80931738d9", "fpidx:c6dd8e49f9c67baa", "fpmeta:2c5a5b0702d8c923", "fppkg:tech/naven", "fpstr:fakeplayer", "fpjar:a1f11aebec79d820", "fpidx:5c9337a8101a739b", "fppkg:dev/southside", "fpstr:bedaura", "fpstr:triggerbot", "fpjar:5006a102af8e8832", "fpidx:ef85539d1e53c671", "fpmeta:b1f7cad35f4bb460", "fppkg:yigdtlg8oq50x1fh", "fpjar:f288a469e08487de", "fpidx:9b411932c455ef0a", "fpmeta:71ca60ed00984d05", "fppkg:client/nilore", "fpjar:cf82fa6df9b83fbe", "fpidx:bd05dfca6e48a86a", "fppkg:ujic6lbtsr64d6tr", "fpstr:tracers", "fpjar:74da9eabcf217aba", "fpidx:85e8f8350e3734f1", "fppkg:wtf/core", "fppkg:wtf/zkm", "fppkg:xyz/daikirai"));
    /** 模组白名单开关 + 允许的模组 id */
    private boolean modWhitelistEnabled = true;
    private List<String> modWhitelist = new ArrayList<>(List.of(
            "velocityessentials", "fabric-api", "fabricloader"));

    public ScanConfig(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    public void load() {
        Path file = plugin.getDataDirectory().resolve(FILE_NAME);
        try {
            if (Files.notExists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, DEFAULT_FILE, StandardCharsets.UTF_8);
            }
            Object root = new Yaml().load(ConfigMerger.readUtf8(file));
            if (root instanceof Map<?, ?> map) {
                enabled = readBool(map.get("enabled"), enabled);
                banOnReport = readBool(map.get("ban-on-report"), banOnReport);
                // 老配置没有 inject-mode 时，按原来的 ban-on-report 推导：开 = 封禁，关 = 黑屋
                Integer mode = readInt(map.get("inject-mode"));
                injectMode = mode == null
                        ? (banOnReport ? 3 : 2)
                        : Math.max(1, Math.min(4, mode));
                injectLogFolder = readRawString(map.get("inject-log-folder"), injectLogFolder);
                minModVersion = readRawString(map.get("min-mod-version"), minModVersion);
                banDuration = readString(map.get("ban-duration"), banDuration);
                banReason = readString(map.get("ban-reason"), banReason);
                knownAgents = readList(map.get("known-agents"));
                knownDlls = readList(map.get("known-dlls"));
                knownProcesses = readList(map.get("known-processes"));
                knownMods = readList(map.get("known-mods"));
                knownFlags = readListOrDefault(map.get("known-flags"), knownFlags);
                knownFingerprints = readListOrDefault(map.get("known-fingerprints"), knownFingerprints);
                // 旧规则里的 fullbright / disabler 属于通用词，正常模组也会包含，直接忽略避免误判
                knownFingerprints.removeIf("fpstr:fullbright"::equals);
                knownFingerprints.removeIf("fpstr:disabler"::equals);
                if (map.get("mod-whitelist") instanceof Map<?, ?> whitelist) {
                    modWhitelistEnabled = readBool(whitelist.get("enabled"), modWhitelistEnabled);
                    modWhitelist = readListOrDefault(whitelist.get("allow"), modWhitelist);
                }
            }
            plugin.getLogger().info("注入检测规则已从 {} 载入：模式 {}（{}），DLL 关键字 {} 个，进程 {} 个，模组 {} 个，指纹 {} 个，白名单 {} 个（{}）",
                    FILE_NAME, injectMode, injectModeName(), knownDlls.size(), knownProcesses.size(),
                    knownMods.size(), modWhitelist.size(), modWhitelistEnabled ? "启用" : "关闭");
        } catch (IOException e) {
            plugin.getLogger().warn("读取 {} 失败，使用内置规则：{}", FILE_NAME, e.getMessage());
        }
    }

    /**
     * 计算一条扫描记录命中了哪些黑名单项（强证据，可直接作为封禁依据）。
     *
     * <p>进程名故意<b>不</b>参与这里：Windows 上进程名很容易撞车
     * （比如正常的 {@code injector.exe}、{@code x64dbg} 的残留进程），
     * 按名字封人是误封的主要来源，进程名只走 {@link #processHits} 做提醒。
     *
     * @return 命中描述列表（例如"DLL:cheatengine.dll"），空列表表示未命中
     */
    public List<String> hits(HwidStore.Scan scan) {
        List<String> result = new ArrayList<>();
        if (scan == null || !enabled) {
            return result;
        }
        match(result, "注入参数", scan.agents(), knownAgents);
        match(result, "DLL", scan.dlls(), knownDlls);
        match(result, "模组", scan.mods(), knownMods);
        // native 核心的内存标记：手动映射注入的模块不会出现在 DLL 列表里，只能靠标记发现
        match(result, "标记", scan.flags(), knownFlags);
        // 模组指纹：jar/条目/元数据/包名/字节码特征，不依赖可伪装的模组名和简介
        match(result, "指纹", scan.flags(), knownFingerprints);
        if (modWhitelistEnabled) {
            checkModWhitelist(result, scan.mods());
        }
        return result;
    }

    /**
     * 进程名命中（软证据）：只用来提示管理员，<b>永远不作为封禁依据</b>。
     *
     * <p>原因：进程名只有短短几个字符，撞名概率远高于 DLL 路径 / 注入参数 / 内存标记，
     * 按它封人等于把"名字里带 injector 的正常软件"全判成外挂。
     */
    public List<String> processHits(HwidStore.Scan scan) {
        List<String> result = new ArrayList<>();
        if (scan == null || !enabled) {
            return result;
        }
        match(result, "进程", scan.processes(), knownProcesses);
        return result;
    }

    /** 白名单外模组 + 随机名模组（每次换名的可疑模组）都会命中 */
    private void checkModWhitelist(List<String> hits, String mods) {
        if (mods == null || mods.isBlank() || modWhitelist.isEmpty()) {
            return;
        }
        for (String entry : mods.split(",")) {
            String text = entry.trim();
            if (text.isEmpty()) {
                continue;
            }
            int at = text.lastIndexOf('@');
            String id = (at > 0 ? text.substring(0, at) : text).toLowerCase(Locale.ROOT);
            if (randomLike(id)) {
                hits.add("随机名模组:" + id);
            } else if (!modWhitelist.contains(id)) {
                hits.add("白名单外模组:" + id);
            }
        }
    }

    /** 模组 id 是否像随机串（无元音、字母数字混排） */
    private static boolean randomLike(String id) {
        if (id.length() < 8 || id.startsWith("jna")) {
            return false;
        }
        long letters = id.chars().filter(c -> c >= 'a' && c <= 'z').count();
        long digits = id.chars().filter(c -> c >= '0' && c <= '9').count();
        if (letters < 4 || digits < 2) {
            return false;
        }
        long vowels = id.chars().filter(c -> "aeiouy".indexOf(c) >= 0).count();
        return vowels == 0;
    }

    private static void match(List<String> hits, String category, String joined, List<String> keywords) {
        if (joined == null || joined.isBlank() || keywords == null || keywords.isEmpty()) {
            return;
        }
        for (String item : joined.split(",")) {
            String lower = item.toLowerCase(Locale.ROOT);
            for (String keyword : keywords) {
                if (!keyword.isBlank() && lower.contains(keyword)) {
                    hits.add(category + ":" + shortName(item));
                    break;
                }
            }
        }
    }

    private static String shortName(String path) {
        int slash = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static Integer readInt(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(value.toString().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean readBool(Object value, boolean fallback) {
        if (value == null) {
            return fallback;
        }
        String text = value.toString().trim().toLowerCase(Locale.ROOT);
        return "true".equals(text) || "on".equals(text) || "yes".equals(text);
    }

    private static String readString(Object value, String fallback) {
        return value == null || value.toString().isBlank() ? fallback : value.toString().trim();
    }

    /** 允许空串的读法：配置里显式留空表示"关闭该功能"，只有键缺失才用默认值 */
    private static String readRawString(Object value, String fallback) {
        return value == null ? fallback : value.toString().trim();
    }

    private static List<String> readList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                String text = item.toString().trim().toLowerCase(Locale.ROOT);
                if (!text.isEmpty()) {
                    result.add(text);
                }
            }
        }
        return result;
    }

    /** 配置里没写这个键时保留内置默认值（新增字段不会因为老 scan.yml 而失效） */
    private static List<String> readListOrDefault(Object value, List<String> fallback) {
        if (!(value instanceof List<?>)) {
            return new ArrayList<>(fallback);
        }
        List<String> parsed = readList(value);
        return parsed.isEmpty() ? new ArrayList<>(fallback) : parsed;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** 注入检测强度：1 不检测 / 2 命中进黑屋 / 3 命中直接封禁 */
    public int getInjectMode() {
        return injectMode;
    }

    /** 模式的中文说明，只用于日志 */
    public String injectModeName() {
        return switch (injectMode) {
            case 1 -> "不检测";
            case 2 -> "命中进黑屋";
            case 4 -> "命中进黑屋，举报后封禁";
            default -> "命中封禁";
        };
    }

    /** 命中日志目录（相对插件目录）；空串表示不写文件 */
    public String getInjectLogFolder() {
        return injectLogFolder;
    }

    /** 允许的最低模组版本；空串表示不检查版本 */
    public String getMinModVersion() {
        return minModVersion;
    }

    public boolean isBanOnReport() {
        return banOnReport;
    }

    public String getBanDuration() {
        return banDuration;
    }

    public String getBanReason() {
        return banReason;
    }
}

