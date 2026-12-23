package suiyuan.lanyu.mod.scan;

/**
 * 客户端卡顿监控。
 *
 * <p>作弊模块（外部 overlay、注入的渲染 / 线程钩子、内存读写驱动）普遍会在主线程制造异常停顿，
 * 正常游戏即使卡也极少出现"一秒以上连续多次"的停顿。这里按分钟统计 tick 间隔，
 * 只把明显异常的情况记成 {@code CLIENT_STALL(max=..ms,n=..)}，交给代理结合举报判断。
 *
 * <p>只做采集、不阻断游戏：阈值放得比较宽，避免区块加载 / GC 导致的正常掉帧误触。
 */
public final class RuntimeMonitor {

    /** 统计窗口：60 秒 */
    private static final long WINDOW_NANOS = 60_000_000_000L;
    /** 单次 tick 间隔超过 1 秒记为一次停顿 */
    private static final long STALL_MS = 1000;
    /** 一分钟内停顿 ≥2 次、且最长间隔 ≥1.5 秒才上报 */
    private static final int STALL_COUNT = 2;
    private static final long STALL_MAX_MS = 1500;

    private static long lastTick = -1;
    private static long windowStart;
    private static int stalls;
    private static long maxGapMs;
    private static String flag = "";

    private RuntimeMonitor() {
    }

    /** 每 tick 调用一次；inGame = false 时（加载地形 / 主菜单）重置基线，避免把加载耗时算成卡顿 */
    public static void tick(boolean inGame) {
        long now = System.nanoTime();
        if (!inGame) {
            lastTick = -1;
            windowStart = now;
            return;
        }
        if (lastTick < 0) {
            lastTick = now;
            windowStart = now;
            return;
        }
        long gapMs = (now - lastTick) / 1_000_000L;
        lastTick = now;
        if (gapMs >= STALL_MS) {
            stalls++;
        }
        if (gapMs > maxGapMs) {
            maxGapMs = gapMs;
        }
        if (now - windowStart < WINDOW_NANOS) {
            return;
        }
        if (stalls >= STALL_COUNT && maxGapMs >= STALL_MAX_MS) {
            flag = "CLIENT_STALL(max=" + maxGapMs + "ms,n=" + stalls + ")";
        }
        windowStart = now;
        stalls = 0;
        maxGapMs = 0;
    }

    /** 已检测到的卡顿标记（没有则为空串） */
    public static String flags() {
        return flag;
    }

    /** 断开连接时清空，避免上一局的卡顿带到下一局 */
    public static void reset() {
        lastTick = -1;
        windowStart = 0;
        stalls = 0;
        maxGapMs = 0;
        flag = "";
    }
}
