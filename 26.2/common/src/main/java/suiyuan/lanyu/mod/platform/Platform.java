package suiyuan.lanyu.mod.platform;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 共享核心访问加载器信息的唯一入口。
 *
 * <p>各加载器模块在入口里调用 {@link #set(PlatformProvider)} 注入实现，
 * 这样 common 里的扫描 / HWID / 上报逻辑完全不需要编译期依赖 Fabric 或 NeoForge。
 */
public final class Platform {

    private static volatile PlatformProvider provider;

    private Platform() {
    }

    public static void set(PlatformProvider value) {
        provider = value;
    }

    public static String loaderName() {
        PlatformProvider current = provider;
        return current == null ? "Unknown" : current.loaderName();
    }

    public static String modVersion() {
        PlatformProvider current = provider;
        return current == null ? "unknown" : current.modVersion();
    }

    public static String modList() {
        PlatformProvider current = provider;
        return current == null ? "" : current.modList();
    }

    public static Path gameDir() {
        PlatformProvider current = provider;
        if (current != null) {
            try {
                return current.gameDir();
            } catch (Throwable ignored) {
                // 取不到时回落到工作目录
            }
        }
        return Paths.get(System.getProperty("user.dir", "."));
    }
}
