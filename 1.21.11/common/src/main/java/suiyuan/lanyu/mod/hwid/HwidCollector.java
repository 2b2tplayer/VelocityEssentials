package suiyuan.lanyu.mod.hwid;

import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.scan.NativeCore;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 本机硬件指纹采集。
 *
 * <p>Final HWID = {@code sha256(主板 UUID|物理磁盘序列号|CPUID)} 的小写十六进制前 32 位（128 bit）。
 * 三个部件全部来自固件 / 硬盘 / CPU 本身，重装系统、修改注册表 MachineGuid、清掉游戏目录
 * 都不会改变，所以同一台设备的封禁记录重装后依然有效。
 *
 * <p>为什么不用 MachineGuid：盗版 / 克隆系统镜像里它经常一模一样（不同设备撞号），
 * 而且重装系统或手动改注册表就能变出一个"新设备"。
 *
 * <p>读不到任何硬件部件时<b>不做兜底</b>：直接上报空 HWID + {@code HWID_READ_FAILED}，
 * 由代理按未验证设备限制到黑屋匹配，避免靠删 DLL / 精简系统绕过封禁。
 *
 * <p>防绕过：JVM 侧是通过 {@code reg.exe} 读 MachineGuid 的，作弊程序只要 hook 子进程就能改结果。
 * 带 native 核心时由 DLL 直接调注册表 / 固件表 / IOCTL 采集全部部件，JVM 侧只做展示用的
 * 交叉校验（不一致标记 {@code HWID_MISMATCH}）；DLL 在签名前还会用自己读到的部件重算一遍
 * HWID，对不上就拒绝签名，改包伪造的 HWID 拿不到签名也就无法通过代理验证。
 */
public final class HwidCollector {

    private static volatile String cached;
    /** JVM 与 native 两次读取不一致（JVM 侧结果被篡改） */
    private static volatile boolean mismatch;
    /** native 硬件组合指纹的哈希（排查用，不影响最终 HWID） */
    private static volatile String nativeId;
    /** 是否真的和 native 比对过（纯 Java 版 / 非 Windows 为 false） */
    private static volatile boolean crossChecked;
    /** 硬件部件一个都没读到：不做兜底，交给代理按黑屋处理 */
    private static volatile boolean readFailed;

    private HwidCollector() {
    }

    /** 清掉缓存：每次上线都重新采集一次 */
    public static void clearCache() {
        cached = null;
        mismatch = false;
        nativeId = null;
        crossChecked = false;
        readFailed = false;
    }

    /** 本次会话 JVM 与 native 读取的设备码是否不一致 */
    public static boolean mismatch() {
        return mismatch;
    }

    /** 本次会话是否完全读不到硬件部件（无 HWID，代理会限制黑屋） */
    public static boolean readFailed() {
        return readFailed;
    }

    /** native 侧组合指纹（不可用时为空） */
    public static String nativeId() {
        return nativeId == null ? "" : nativeId;
    }

    /** 取本机 HWID（结果在进程内缓存） */
    public static String get() {
        String value = cached;
        if (value != null) {
            return value;
        }
        // JVM 侧先读一次 MachineGuid，只用于校验 native 结果有没有被 hook 改掉
        String jvmGuid = isWindows() ? readMachineGuid() : null;
        boolean jvmRead = jvmGuid != null && !jvmGuid.isBlank();

        String raw = null;
        // native 直接读固件表 / IOCTL / CPUID（不经过 reg.exe / 子进程），以它为准
        NativeCore.NativeHwid hwid = NativeCore.hwid();
        if (hwid != null) {
            String guid = hwid.guid();
            if (guid != null && !guid.isBlank()) {
                crossChecked = true;
                if (jvmRead && !guid.trim().equalsIgnoreCase(jvmGuid.trim())) {
                    mismatch = true;
                }
            }
            // 只用硬件级部件：重装系统 / 改注册表 / 清游戏目录都不会改变
            String hardware = hwid.hardwareKey();
            if (!hardware.isEmpty()) {
                raw = hardware;
                nativeId = sha256(hardware);
            }
        }

        if (raw == null || raw.isBlank()) {
            // 不做兜底：没有硬件指纹就不上报 HWID，代理按 HWID_READ_FAILED 限制黑屋
            readFailed = true;
            cached = "";
            LanyuMod.LOGGER.warn("未能读取任何硬件指纹（主板 UUID / 磁盘序列号 / CPUID），按未验证设备处理");
            return "";
        }
        value = sha256(raw);
        cached = value;
        if (crossChecked && mismatch) {
            LanyuMod.LOGGER.warn("设备码交叉校验不一致：JVM 侧读取结果与 native 侧不同");
        }
        return value;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** reg query HKLM\SOFTWARE\Microsoft\Cryptography /v MachineGuid */
    private static String readMachineGuid() {
        try {
            Process process = new ProcessBuilder(
                    "reg", "query", "HKLM\\SOFTWARE\\Microsoft\\Cryptography", "/v", "MachineGuid")
                    .redirectErrorStream(true)
                    .start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
            String text = out.toString();
            int index = text.toUpperCase(Locale.ROOT).indexOf("MACHINEGUID");
            if (index < 0) {
                return null;
            }
            String tail = text.substring(index);
            String[] parts = tail.split("\\s+");
            if (parts.length < 2) {
                return null;
            }
            return parts[parts.length - 1].trim();
        } catch (Exception e) {
            LanyuMod.LOGGER.debug("读取 MachineGuid 失败：{}", e.getMessage());
            return null;
        }
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(String.format("%02x", b));
            }
            return hex.substring(0, 32);
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
