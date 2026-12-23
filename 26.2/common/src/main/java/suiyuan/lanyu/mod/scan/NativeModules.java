package suiyuan.lanyu.mod.scan;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 枚举当前 javaw 进程已加载的 DLL（仅 Windows），JNA 调 psapi。
 */
public final class NativeModules {

    private static final int LIST_MODULES_ALL = 0x03;
    private static final int MAX_MODULES = 1024;
    private static final int MAX_PATH = 1024;

    private NativeModules() {
    }

    private interface Psapi extends Library {
        Psapi INSTANCE = Native.load("psapi", Psapi.class);

        boolean EnumProcessModulesEx(Pointer process, Memory modules, int size,
                                     IntByReference needed, int filter);

        int GetModuleFileNameExW(Pointer process, Pointer module, Memory name, int size);
    }

    private interface Kernel32 extends Library {
        Kernel32 INSTANCE = Native.load("kernel32", Kernel32.class);

        Pointer GetCurrentProcess();
    }

    public static List<String> listLoadedModules() {
        List<String> result = new ArrayList<>();
        if (!isWindows()) {
            return result;
        }
        try {
            Pointer process = Kernel32.INSTANCE.GetCurrentProcess();
            Memory modules = new Memory((long) MAX_MODULES * Native.POINTER_SIZE);
            IntByReference needed = new IntByReference();
            if (!Psapi.INSTANCE.EnumProcessModulesEx(process, modules,
                    MAX_MODULES * Native.POINTER_SIZE, needed, LIST_MODULES_ALL)) {
                return result;
            }
            int count = Math.min(MAX_MODULES, needed.getValue() / Native.POINTER_SIZE);
            Memory nameBuffer = new Memory((long) MAX_PATH * 2);
            for (int i = 0; i < count; i++) {
                Pointer module = modules.getPointer((long) i * Native.POINTER_SIZE);
                if (module == null) {
                    continue;
                }
                int length = Psapi.INSTANCE.GetModuleFileNameExW(process, module, nameBuffer, MAX_PATH);
                if (length > 0) {
                    result.add(nameBuffer.getWideString(0));
                }
            }
        } catch (Throwable ignored) {
            // 安全软件拦截 / JNA 加载失败：本次不上报 DLL
        }
        return result;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
