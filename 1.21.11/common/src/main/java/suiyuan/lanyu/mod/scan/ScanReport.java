package suiyuan.lanyu.mod.scan;

/**
 * 一次客户端环境自检的结果快照。
 *
 * <p>所有字段都是"逗号分隔的列表字符串"，直接随 {@code velocityessentials:hwid} 报文上报给代理。
 */
public record ScanReport(String mods, String dlls, String processes, String agents, String flags) {

    public static final ScanReport EMPTY = new ScanReport("", "", "", "", "");

    public String summary() {
        return "模组 " + count(mods) + " 个, DLL " + count(dlls) + " 个, 进程 "
                + count(processes) + " 个, 注入参数 " + count(agents) + " 条, 标记 " + flags;
    }

    private static int count(String joined) {
        if (joined == null || joined.isBlank()) {
            return 0;
        }
        return joined.split(",").length;
    }
}

