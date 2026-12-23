package suiyuan.lanyu.mod.scan;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.platform.Platform;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 反作弊核心（native DLL）的加载与调用。
 *
 * <p>DLL 打包在模组 jar 的 {@code assets/lanyuservermods/native/} 里，
 * 首次使用时释放到 {@code <游戏目录>/lanyu/dll/} 再交给 JNA 调用。
 */
public final class NativeCore {

    /** 与 native/lanyu_ac.cpp 里的 lx1() 返回值保持一致 */
    private static final int CORE_VERSION = 8;
    private static final int BUFFER_SIZE = 512 * 1024;
    private static final int MAC_BUFFER_SIZE = 128;
    private static final int KEY_BUFFER_SIZE = 160;
    private static final String DLL_RESOURCE = "/assets/velocityessentials/native/wutil_x64.dll";

    /** 混淆后的导出名：lx0 = 扫描，lx1 = 版本，lx2 = 设备码采集，lx3 = 注册用 HMAC，
     *  lx4 = 设备公钥，lx5 = 设备签名，lx6 = 报文加密，lx7 = 报文解密 */
    private interface Lib extends Library {
        int lx0(Pointer out, int outSize);

        int lx2(Pointer out, int outSize);

        int lx3(String nonce, String hwid, String version, Pointer out, int outSize);

        int lx4(Pointer out, int outSize);

        int lx5(String nonce, String hwid, String version, Pointer out, int outSize);

        int lx6(byte[] channel, int channelLen, byte[] in, int inLen, Pointer out, int outSize);

        int lx7(byte[] channel, int channelLen, byte[] in, int inLen, Pointer out, int outSize);
    }

    /** native 侧独立采集的设备码部件（和 JVM 侧结果交叉校验） */
    public record NativeHwid(String guid, String volume, String smbios, String mac,
                             String cpu, String disk) {

        /** 组合指纹：即使 MachineGuid 被伪造，换掉主板/硬盘也会变（含 MAC，仅排查用） */
        public String composite() {
            return nullToEmpty(guid) + "|" + nullToEmpty(volume) + "|" + nullToEmpty(smbios)
                    + "|" + nullToEmpty(mac) + "|" + nullToEmpty(cpu) + "|" + nullToEmpty(disk);
        }

        /**
         * 计算最终 HWID 的原始串（和 native lx3/lx5 的复核算法完全一致）。
         *
         * <p>只用与系统安装无关的硬件级部件：主板 UUID + 物理磁盘序列号 + CPUID。
         * 重装系统、改注册表 MachineGuid、重建 Windows 用户都不会改变它们，
         * 封禁不会因为重装而失效。故意不含 MAC / 卷序列号（换网络、格式化就会变）。
         *
         * <p>主板 UUID 和磁盘序列号都读不到时<strong>不兜底</strong>，返回空串：
         * 单独 CPUID 所有同型号机器都一样，拿来当 HWID 只会大面积撞号，
         * 不如直接按未验证设备限制黑屋。
         */
        public String hardwareKey() {
            if (blank(smbios) && blank(disk)) {
                return "";
            }
            return nullToEmpty(smbios) + "|" + nullToEmpty(disk) + "|" + nullToEmpty(cpu);
        }

        private static boolean blank(String value) {
            return value == null || value.isBlank();
        }

        private static String nullToEmpty(String value) {
            return value == null ? "" : value;
        }
    }

    private static volatile Lib lib;
    private static volatile boolean failed;

    private NativeCore() {
    }

    /** 调用 native 核心，返回 mods 之外的数据；核心不可用时返回 null 让上层回落 */
    public static ScanReport scan() {
        List<String> dlls = new ArrayList<>();
        List<String> processes = new ArrayList<>();
        List<String> agents = new ArrayList<>();
        List<String> flags = new ArrayList<>();

        String raw = invoke(0);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        for (String line : raw.split("\n")) {
            int split = line.indexOf('|');
            if (split < 0) {
                continue;
            }
            String kind = line.substring(0, split);
            String value = line.substring(split + 1);
            switch (kind) {
                case "MOD" -> dlls.add(value);
                case "PROC" -> processes.add(value);
                case "HOOK" -> {
                    agents.add("HOOK:" + value.replace('|', ':'));
                    addFlag(flags, "INLINE_HOOK");
                }
                case "THREAD" -> {
                    // 线程起始地址不在任何模块映像里：CreateRemoteThread / 反射式注入的典型特征
                    agents.add("THREAD:" + value);
                    addFlag(flags, "UNBACKED_THREAD");
                }
                case "IMAGE" -> {
                    // 私有内存里的 PE 映像却不在 PEB 模块链中：反射注入 / 手工映射 / 摘链
                    agents.add("IMAGE:" + value);
                    addFlag(flags, "HIDDEN_IMAGE");
                }
                case "IAT" -> {
                    // 导入表项与 GetProcAddress 解析结果不一致：有人改写了导入表
                    agents.add("IAT:" + value.replace('|', ':'));
                    addFlag(flags, "IAT_HOOK");
                }
                case "FLAG" -> addFlag(flags, value.trim());
                default -> {
                    // VER 等版本行忽略
                }
            }
        }
        return new ScanReport("", join(dlls), join(processes), join(agents), join(flags));
    }

    /** native 侧独立采集设备码；核心不可用或读取失败返回 null */
    public static NativeHwid hwid() {
        String raw = invoke(2);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String guid = null;
        String volume = null;
        String smbios = null;
        String mac = null;
        String cpu = null;
        String disk = null;
        for (String line : raw.split("\n")) {
            int split = line.indexOf('|');
            if (split < 0) {
                continue;
            }
            String kind = line.substring(0, split);
            String value = line.substring(split + 1).trim();
            if (value.isEmpty()) {
                continue;
            }
            switch (kind) {
                case "GUID" -> guid = value;
                case "VOL" -> volume = value;
                case "SMBIOS" -> smbios = value;
                case "MAC" -> mac = value;
                case "CPU" -> cpu = value;
                case "DISK" -> disk = value;
                default -> {
                    // FLAG / VER 等行忽略
                }
            }
        }
        if (guid == null && volume == null && smbios == null && mac == null
                && cpu == null && disk == null) {
            return null;
        }
        return new NativeHwid(guid, volume, smbios, mac, cpu, disk);
    }

    /** native 是否可用（只做加载判断，不触发完整扫描） */
    public static boolean isAvailable() {
        return load() != null;
    }

    /**
     * 用 native 核心内置的密钥算 {@code nonce|hwid|version} 的 HMAC-SHA256（64 位小写 hex）。
     *
     * <p>native 版模组的密钥只存在于 DLL 里，Java 侧拿不到密钥本身；
     * 签名前 DLL 还会用自己读到的硬件部件重算 HWID 复核，对不上（伪造 / 改包）就直接拒绝。
     * 核心不可用（纯 Java 版模组）时返回空串，由调用方回落到 Java 侧密钥。
     */
    public static String sign(String nonce, String hwid, String version) {
        Lib library = load();
        if (library == null) {
            return "";
        }
        try {
            Memory buffer = new Memory(MAC_BUFFER_SIZE);
            int length = library.lx3(nonce, hwid, version, buffer, MAC_BUFFER_SIZE);
            if (length != 64) {
                return "";
            }
            return new String(buffer.getByteArray(0, length), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("native 签名失败：{}", e.getMessage());
            return "";
        }
    }

    /**
     * 本机设备公钥（X||Y，128 位小写 hex）。
     *
     * <p>私钥由 DLL 用 DPAPI 加密后保存在 {@code lanyu/dll/device.blob}，Java 侧拿不到私钥本身。
     * 核心不可用（纯 Java 版）时返回空串，由 {@code DeviceKey} 回落到 Java 自己的密钥文件。
     */
    public static String devicePublicKey() {
        Lib library = load();
        if (library == null) {
            return "";
        }
        try {
            Memory buffer = new Memory(KEY_BUFFER_SIZE);
            int length = library.lx4(buffer, KEY_BUFFER_SIZE);
            if (length != 128) {
                return "";
            }
            return new String(buffer.getByteArray(0, length), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("native 设备公钥读取失败：{}", e.getMessage());
            return "";
        }
    }

    /**
     * 用本机设备私钥对 {@code nonce|hwid|version} 做 ECDSA P-256 签名（r||s，128 位小写 hex）。
     *
     * <p>与 {@link #sign} 一样，DLL 会先用自己读到的硬件部件重算 HWID 复核，对不上直接拒绝。
     */
    public static String deviceSign(String nonce, String hwid, String version) {
        Lib library = load();
        if (library == null) {
            return "";
        }
        try {
            // lx5 会写 128 位 hex + 结束符（129 字节），缓冲区必须按 KEY_BUFFER_SIZE 申请，
            // 否则 DLL 直接返回 0，客户端会误落到 Java 密钥导致公钥与签名不是同一把
            Memory buffer = new Memory(KEY_BUFFER_SIZE);
            int length = library.lx5(nonce, hwid, version, buffer, KEY_BUFFER_SIZE);
            if (length != 128) {
                return "";
            }
            return new String(buffer.getByteArray(0, length), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("native 设备签名失败：{}", e.getMessage());
            return "";
        }
    }

    /**
     * 加密一条模组↔代理报文（AES-256-GCM，密钥派生与信封都在 DLL 内完成）。
     *
     * <p>native 核心不可用（纯 Java 版 / 非 Windows）时返回 null，由调用方回落到 Java 实现。
     */
    public static byte[] seal(String channel, byte[] plain) {
        return cipher(true, channel, plain);
    }

    /** 解密一条模组↔代理报文；失败或核心不可用返回 null */
    public static byte[] open(String channel, byte[] data) {
        return cipher(false, channel, data);
    }

    private static byte[] cipher(boolean encryptMode, String channel, byte[] input) {
        Lib library = load();
        if (library == null || channel == null || channel.isEmpty() || input == null) {
            return null;
        }
        try {
            byte[] channelBytes = channel.getBytes(StandardCharsets.UTF_8);
            int capacity = input.length + 64;
            Memory buffer = new Memory(capacity);
            int length = encryptMode
                    ? library.lx6(channelBytes, channelBytes.length, input, input.length,
                            buffer, capacity)
                    : library.lx7(channelBytes, channelBytes.length, input, input.length,
                            buffer, capacity);
            if (length <= 0 || length > capacity) {
                return null;
            }
            return buffer.getByteArray(0, length);
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("native 报文{}失败：{}", encryptMode ? "加密" : "解密", e.getMessage());
            return null;
        }
    }

    /** selector：0 = 环境扫描 lx0，2 = 设备码采集 lx2 */
    private static String invoke(int selector) {
        Lib library = load();
        if (library == null) {
            return "";
        }
        try {
            Memory buffer = new Memory(BUFFER_SIZE);
            int length = selector == 2
                    ? library.lx2(buffer, BUFFER_SIZE)
                    : library.lx0(buffer, BUFFER_SIZE);
            if (length <= 0 || length > BUFFER_SIZE) {
                return "";
            }
            byte[] bytes = buffer.getByteArray(0, length);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("反作弊核心调用失败：{}", e.getMessage());
            failed = true;
            return "";
        }
    }

    private static Lib load() {
        if (lib != null) {
            return lib;
        }
        if (failed) {
            return null;
        }
        if (!isWindows()) {
            failed = true;
            return null;
        }
        try {
            Path directory = Platform.gameDir().resolve("lanyu").resolve("dll");
            Files.createDirectories(directory);
            Path target = directory.resolve("wutil_" + CORE_VERSION + "_x64.dll");
            if (Files.notExists(target)) {
                try (InputStream in = NativeCore.class.getResourceAsStream(DLL_RESOURCE)) {
                    if (in == null) {
                        LanyuMod.LOGGER.warn("模组内未找到反作弊核心 DLL");
                        failed = true;
                        return null;
                    }
                    Path temp = directory.resolve("wutil_" + CORE_VERSION + "_x64.tmp");
                    Files.write(temp, in.readAllBytes());
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            lib = Native.load(target.toAbsolutePath().toString(), Lib.class);
            LanyuMod.LOGGER.info("反作弊核心已加载：{}", target);
            return lib;
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("反作弊核心加载失败，回落到纯 Java 采集：{}", e.getMessage());
            failed = true;
            return null;
        }
    }

    private static void addFlag(List<String> flags, String flag) {
        if (!flag.isEmpty() && !flags.contains(flag)) {
            flags.add(flag);
        }
    }

    private static String join(List<String> values) {
        return values.isEmpty() ? "" : String.join(",", values);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }
}
