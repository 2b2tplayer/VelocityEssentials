package suiyuan.lanyu.mod.scan;

import suiyuan.lanyu.mod.LanyuMod;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 异常日志监控。
 *
 * <p>JDK 21（JEP 451）在 Java 代理被<b>运行时动态加载</b>时会往标准错误打印警告，
 * 而 Minecraft 的启动器会把游戏输出一并写进 {@code logs/latest.log}。
 * 因此只读日志文件就能抓到"运行中被 attach 注入 agent"的证据，不需要任何 JVM 权限：
 *
 * <pre>
 * WARNING: A {Java,JVM TI} agent has been loaded dynamically
 * WARNING: Dynamic loading of agents will be restricted in a future release
 * </pre>
 *
 * <p>同时监控日志爆量（一次性上千行往往意味着模组 / 外部程序在刷错误或刷数据）。
 * 只做采集，结果通过 flags 上报给代理。
 */
public final class LogWatcher {

    /** 轮询间隔 */
    private static final long POLL_MILLIS = 2000L;
    /** 单次轮询读到的行数超过这个值视为日志被刷爆 */
    private static final int FLOOD_LINES = 1200;

    private static final Set<String> FLAGS = ConcurrentHashMap.newKeySet();

    private static volatile Path file;
    private static volatile boolean started;
    /** 已读到的文件位置，-1 = 还没定位 */
    private static long offset = -1;

    private LogWatcher() {
    }

    /** 启动后台线程（可重复调用，只会启动一次） */
    public static synchronized void start(Path logFile) {
        if (started) {
            return;
        }
        started = true;
        file = logFile;
        Thread thread = new Thread(LogWatcher::loop, "lanyu-logwatch");
        thread.setDaemon(true);
        thread.start();
    }

    public static boolean started() {
        return started;
    }

    public static String flags() {
        return String.join(",", FLAGS);
    }

    /** 断开连接时只清标记，不重置读取位置（文件是整局共享的） */
    public static void reset() {
        FLAGS.clear();
    }

    private static void loop() {
        while (true) {
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException e) {
                return;
            }
            try {
                read();
            } catch (Throwable e) {
                LanyuMod.LOGGER.debug("日志监控读取失败：{}", e.getMessage());
            }
        }
    }

    private static void read() throws Exception {
        Path path = file;
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
            long length = raf.length();
            if (offset < 0 || length < offset) {
                // 首次启动 / 日志轮转：从文件末尾开始，避免把历史日志当成这次的证据
                offset = length;
                return;
            }
            if (length == offset) {
                return;
            }
            raf.seek(offset);
            int lines = 0;
            // 单次最多读 8MB，日志异常膨胀时不至于卡住后台线程
            long budget = 8L * 1024 * 1024;
            while (lines < 5000 && budget > 0) {
                String line = raf.readLine();
                if (line == null) {
                    break;
                }
                budget -= line.length() + 1L;
                lines++;
                inspect(line);
            }
            offset = raf.getFilePointer();
            if (lines >= FLOOD_LINES) {
                FLAGS.add("LOG_FLOOD");
            }
        }
    }

    private static void inspect(String line) {
        String lower = line.toLowerCase(Locale.ROOT);
        // JEP 451：运行中被 attach 加载了 Java / JVM TI 代理 —— JVM 自己明确说了
        if (lower.contains("has been loaded dynamically")
                || lower.contains("dynamic loading of agents")) {
            FLAGS.add("JVM_DYNAMIC_AGENT");
        }
        // 注意：以下子串不作为 flag 上报，只作为日志证据保留。
        // 原因：Fabric/NeoForge 启动器、性能监控工具、管理员用 jcmd 排查等正常流程
        // 都可能触发 "java.lang.instrument" / "attach listener" 等字样，噪声太大，
        // 误伤正常玩家。真正强信号只有上面那条 "loaded dynamically"。
    }
}
