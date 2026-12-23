package com.bladehonor.ve.report;

import java.util.List;

/**
 * {@code /gm1} 处罚界面以及管理员在 {@code /report} 箱子里点头像跳处罚时用的「原因 / 时长」定义，
 * 以及 LiteBans 指令的拼装。
 *
 * <p>处罚一律在<b>子服</b>以控制台身份执行（LiteBans 装在子服上）：
 * <ul>
 *   <li>{@code /tempban <玩家> <时长> <原因>} —— 限时封禁；</li>
 *   <li>{@code /ban <玩家> <原因>}          —— 永久封禁（LiteBans 的 /ban 不带时长）；</li>
 *   <li>{@code /tempbanip <玩家> <时长> <原因>} —— 封禁 IP（LiteBans 接受玩家名，自动解析其 IP）；</li>
 *   <li>{@code /tempmute <玩家> <时长> <原因>}  —— 限时禁言；</li>
 *   <li>{@code /mute <玩家> <原因>}             —— 永久禁言。</li>
 * </ul>
 *
 * <p>本次改动要点：
 * <ul>
 *   <li>「辱骂玩家」不再直接 30 分钟，而是进入<b>静言时长</b>界面；</li>
 *   <li>静言默认原因 = "违规发言"；</li>
 *   <li>封禁原因新增「其他」—— 让管理员自己在聊天框输入原因文案，作为 LiteBans 指令的原因参数；</li>
 *   <li>「管理员打开 report 箱子，点头像」也走这套处罚流程（跳过普通玩家的「选类别 → 提交举报」）。</li>
 * </ul>
 */
public final class Punish {

    /** 这个原因对应哪种后续流程 */
    public enum Kind {
        /** 走封禁时长界面（/tempban / /ban / /tempbanip） */
        BAN,
        /** 走静言时长界面（/tempmute / /mute） */
        MUTE,
        /** 先让管理员在聊天框输入自定义原因，再走封禁时长界面 */
        CUSTOM
    }

    /** 处罚原因 */
    public record Reason(String code, String label, String defaultCommandReason, Kind kind) {
    }

    /** 封禁时长；{@code permanent = true} 用 /ban（无时长），{@code ipBan = true} 用 /tempbanip */
    public record Duration(String code, String label, String timeArg, boolean ipBan, boolean permanent) {
    }

    /** 静言时长；{@code permanent = true} 用 /mute（无时长） */
    public record MuteDuration(String code, String label, String timeArg, boolean permanent) {
    }

    public static final List<Reason> REASONS = List.of(
            new Reason("cheat", "使用作弊程序", "使用作弊程序", Kind.BAN),
            new Reason("name", "昵称违规", "昵称违规", Kind.BAN),
            // 辱骂玩家：进入静言时长界面，默认原因 "违规发言"
            new Reason("abuse", "辱骂玩家", "违规发言", Kind.MUTE),
            new Reason("grief", "熊孩子", "熊孩子", Kind.BAN),
            new Reason("misconduct", "不正当游戏行为", "不正当游戏行为", Kind.BAN),
            // 让管理员自己在聊天框输原因，再进封禁时长界面
            new Reason("other", "其他", "违规行为", Kind.CUSTOM)
    );

    /** 封禁时长：与上次一样（30d / 90d / 永久 / banip 180d） */
    public static final List<Duration> DURATIONS = List.of(
            new Duration("d30", "封禁 30 天", "30d", false, false),
            new Duration("d90", "封禁 90 天", "90d", false, false),
            new Duration("forever", "永久封禁", "", false, true),
            new Duration("banip180", "封禁 IP 180 天", "180d", true, false)
    );

    /** 静言时长（用户定的：30分钟 / 1小时 / 6小时 / 1天 / 7天 / 30天） */
    public static final List<MuteDuration> MUTE_DURATIONS = List.of(
            new MuteDuration("m30", "静言 30 分钟", "30m", false),
            new MuteDuration("h1", "静言 1 小时", "1h", false),
            new MuteDuration("h6", "静言 6 小时", "6h", false),
            new MuteDuration("d1", "静言 1 天", "1d", false),
            new MuteDuration("d7", "静言 7 天", "7d", false),
            new MuteDuration("d30", "静言 30 天", "30d", false)
    );

    // -------------------------------------------------------------- 指令拼装

    /** 按 被处罚人 + 原因（管理员已自定义好的文案） + 封禁时长 拼 LiteBans 指令 */
    public static String banCommand(String target, String commandReason, Duration duration) {
        if (duration.permanent()) {
            return "ban " + target + " " + commandReason;
        }
        if (duration.ipBan()) {
            return "tempbanip " + target + " " + duration.timeArg() + " " + commandReason;
        }
        return "tempban " + target + " " + duration.timeArg() + " " + commandReason;
    }

    /** 按 被处罚人 + 原因 + 静言时长 拼 LiteBans 指令 */
    public static String muteCommand(String target, String commandReason, MuteDuration duration) {
        if (duration.permanent()) {
            return "mute " + target + " " + commandReason;
        }
        return "tempmute " + target + " " + duration.timeArg() + " " + commandReason;
    }

    // -------------------------------------------------------------- 查找

    public static Reason findReason(String code) {
        if (code == null) {
            return null;
        }
        for (Reason r : REASONS) {
            if (r.code().equals(code)) {
                return r;
            }
        }
        return null;
    }

    public static Duration findDuration(String code) {
        if (code == null) {
            return null;
        }
        for (Duration d : DURATIONS) {
            if (d.code().equals(code)) {
                return d;
            }
        }
        return null;
    }

    public static MuteDuration findMuteDuration(String code) {
        if (code == null) {
            return null;
        }
        for (MuteDuration d : MUTE_DURATIONS) {
            if (d.code().equals(code)) {
                return d;
            }
        }
        return null;
    }

    private Punish() {
    }
}
