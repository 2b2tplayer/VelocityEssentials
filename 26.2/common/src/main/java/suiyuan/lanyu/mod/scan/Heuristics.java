package suiyuan.lanyu.mod.scan;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 启发式判定：不依赖具体名字，专门对付"每次注入都随机改名"的作弊模块。
 *
 * <p>宁漏报不误报：这里给出的标记会被代理当作"确证"，玩家被举报后可能直接封禁，
 * 所以系统目录、运行库和游戏自带原生库一律跳过判定。
 */
public final class Heuristics {

    /** 签名结果缓存，避免每轮复查重复校验同一批 DLL */
    private static final Map<String, Boolean> SIGNED_CACHE = new ConcurrentHashMap<>();

    /** 系统 / 运行时目录：这些位置不可能被注入器写入 */
    private static final String[] TRUSTED_DIRS = {
            "\\windows\\", "/windows/",
            "\\winsxs\\", "/winsxs/",
            "\\system32\\", "/system32/",
            "\\syswow64\\", "/syswow64/",
            "\\program files", "/program files",
            "\\programdata\\", "/programdata/",
            "\\zulu", "/zulu",
            "\\jdk", "/jdk",
            "\\jre", "/jre",
            "\\java", "/java"
    };

    /**
     * 正常原生库的文件名前缀。
     *
     * <p>游戏 / 运行库的 DLL 名字常常"不像英文单词"（{@code lwjgl_glfw}、{@code msvcp140}
     * 都没有元音），单靠名字特征会把它们误判成随机名注入模块，所以先按前缀放行。
     */
    private static final String[] TRUSTED_NAMES = {
            // Minecraft / NeoForge / Fabric 解压的原生库：native-<纯数字>.dll
            "native-", "native_",
            "lwjgl", "glfw", "openal", "jemalloc", "tinyfd", "stb_", "nfd",
            "jna", "jnidispatch", "jinput", "gluegen",
            "msvcp", "msvcr", "vcruntime", "ucrtbase", "api-ms-win", "concrt", "vcomp",
            "d3d", "dxgi", "dxcore", "opengl", "vulkan", "shaderc", "glslang",
            "nv", "amdxc", "amf", "ig", "igd", "atio", "atig", "renderdoc",
            "sspi", "sechost", "wintrust", "crypt", "bcrypt", "ncrypt",
            "gameoverlayrenderer", "discord", "overlay", "steam_api",
            // 常见模组 / 启动器自带原生库
            "javafx", "jfx", "prism", "glass", "optifine", "sodium", "embeddium",
            "oculus", "iris", "soundengine", "voicechat", "opus", "rnnoise"
    };

    /**
     * 出现在文件名中间也算正常的片段：模组从 jar 里解压出来的原生库名字形如
     * {@code windows-x86_64-c2me-opts-natives-math.dll}，模组名不在开头。
     */
    private static final String[] TRUSTED_SUBSTRINGS = {
            "c2me", "-natives-", "natives-", "krypton", "modernfix", "ferritecore",
            "zstd", "lz4", "tcnative", "sqlite", "leveldb", "rocksdb"
    };

    private Heuristics() {
    }

    /** 路径是否属于系统 / 运行时目录 */
    public static boolean isTrustedPath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        for (String dir : TRUSTED_DIRS) {
            if (lower.contains(dir)) {
                return true;
            }
        }
        return false;
    }

    /** 文件名是否属于已知正常原生库 */
    public static boolean isTrustedName(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return false;
        }
        String name = fileName.toLowerCase(Locale.ROOT);
        for (String prefix : TRUSTED_NAMES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        for (String part : TRUSTED_SUBSTRINGS) {
            if (name.contains(part)) {
                return true;
            }
        }
        return false;
    }

    /** 模块是否整体跳过启发式判定（系统目录 / 已知原生库） */
    public static boolean isTrusted(String path) {
        return isTrustedPath(path) || isTrustedName(fileName(path));
    }

    /** 文件名主干看起来像随机串（无元音 + 带多位数字） */
    public static boolean randomLike(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return false;
        }
        String name = fileName.toLowerCase(Locale.ROOT);
        if (isTrustedName(name)) {
            return false;
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        int letters = 0;
        int digits = 0;
        for (char c : name.toCharArray()) {
            if (c >= 'a' && c <= 'z') {
                letters++;
            } else if (c >= '0' && c <= '9') {
                digits++;
            }
        }
        // 注入器释放的文件名基本都是"字母 + 多位数字"的随机串；
        // 只有"没有元音"不够（lwjgl_glfw、msvcp140 这类正常库也没有元音），必须带数字
        if (letters < 4 || digits < 2 || name.length() < 8) {
            return false;
        }
        long vowels = name.chars().filter(c -> "aeiouy".indexOf(c) >= 0).count();
        return vowels == 0 || (digits >= 6 && letters <= digits);
    }

    /** DLL 是否没有数字签名（系统目录 / JDK / 已知原生库不检查，避免误报与性能损耗） */
    public static boolean isUnsigned(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String name = fileName(path).toLowerCase(Locale.ROOT);
        if (isTrustedPath(path) || isTrustedName(name)) {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        // 只有"临时目录里的未签名 DLL"才算可疑：注入器普遍把 DLL 释放到 %TEMP% 再注入。
        // 启动器也会把游戏原生库解压到临时目录，这类库已在上面按名字放行。
        if (!lower.contains("\\temp\\") && !lower.contains("/temp/")
                && !lower.contains("\\tmp\\") && !lower.contains("/tmp/")) {
            return false;
        }
        File file = new File(path);
        // 拿不到真实文件就不判定：模块上报的字符串偶尔带前缀（如 "id|文件名"），
        // 这类既不是合法路径、也无法校验签名，直接当作正常，避免"没读成文件=未签名"的误封
        if (!file.isFile()) {
            return false;
        }
        return SIGNED_CACHE.computeIfAbsent(path, p -> !hasSignature(file));
    }

    /**
     * 直接读 PE 头里的证书表（Data Directory 第 5 项，Security）。
     */
    private static boolean hasSignature(File file) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            if (raf.length() < 128) {
                return false;
            }
            raf.seek(0x3C);
            int peOffset = readIntLE(raf);
            if (peOffset <= 0 || peOffset + 24 > raf.length()) {
                return false;
            }
            raf.seek(peOffset);
            if (readIntLE(raf) != 0x00004550) { // "PE\0\0"
                return false;
            }
            raf.seek(peOffset + 24); // 跳过 COFF Header
            int magic = readShortLE(raf);
            int dataDirectory;
            if (magic == 0x010B) {          // PE32
                dataDirectory = peOffset + 24 + 96;
            } else if (magic == 0x020B) {   // PE32+
                dataDirectory = peOffset + 24 + 112;
            } else {
                return false;
            }
            raf.seek(dataDirectory + 4 * 8); // 第 5 个目录：Security / Certificate Table
            int virtualAddress = readIntLE(raf);
            int size = readIntLE(raf);
            return virtualAddress != 0 && size != 0;
        } catch (Throwable e) {
            return false;
        }
    }

    private static int readIntLE(RandomAccessFile raf) throws java.io.IOException {
        byte[] bytes = new byte[4];
        raf.readFully(bytes);
        return (bytes[0] & 0xFF) | ((bytes[1] & 0xFF) << 8)
                | ((bytes[2] & 0xFF) << 16) | ((bytes[3] & 0xFF) << 24);
    }

    private static int readShortLE(RandomAccessFile raf) throws java.io.IOException {
        byte[] bytes = new byte[2];
        raf.readFully(bytes);
        return (bytes[0] & 0xFF) | ((bytes[1] & 0xFF) << 8);
    }

    /** 取文件名：模块上报串可能是 {@code 数字|文件名} 这种带前缀的形式，按 | 再切一刀 */
    private static String fileName(String path) {
        int slash = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int bar = name.lastIndexOf('|');
        return bar >= 0 ? name.substring(bar + 1) : name;
    }
}
