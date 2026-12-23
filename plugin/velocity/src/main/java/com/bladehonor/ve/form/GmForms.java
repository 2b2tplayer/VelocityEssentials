package com.bladehonor.ve.form;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.command.GmCommand;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.report.Punish;
import com.bladehonor.ve.report.ReportStore;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.geysermc.cumulus.form.CustomForm;

import java.util.ArrayList;
import java.util.List;

/**
 * 基岩版管理员的「处罚」界面（Floodgate + Cumulus 原生表单）。
 *
 * <p>入口分两处：
 * <ul>
 *   <li>{@code /gm1} 举报管理台列表里点"正在观察的玩家" / 点任何一个被举报人的头像；</li>
 *   <li>{@code /report} 里管理员点选人界面的玩家头像 —— 跳过普通玩家的「选类别 → 提交举报」，直接走这里。</li>
 * </ul>
 *
 * <p>本次改动后，三个界面不再是：
 * <pre> 原因 → 时长（封禁）  </pre>
 * 而变成：
 * <pre> 原因 → { 静言时长 | （其他：自定义原因输入）→ 封禁时长 | 封禁时长 }
 * </pre>
 * 具体规则见 {@link Punish.REASONS} 里每个原因的 {@link Punish.Reason#kind()}。
 */
public final class GmForms {

    private GmForms() {
    }

    // -------------------------------------------------------------- 举报列表（/gm1 专属）

    /** 列表表单：下拉框里第 1 项是"正在观察的玩家"（选了进处罚），其余是全部有效举报（选了隐身传送） */
    public static boolean openList(VelocityEssentials plugin, Player admin, String observedName,
                                   List<ReportStore.Entry> entries) {
        VEConfig cfg = plugin.getConfig();
        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (observedName != null && !observedName.isEmpty()) {
            options.add(plain(cfg.getMessage("gm-form-btn-observed", "target", observedName)));
            actions.add(() -> openReason(plugin, admin, observedName));
        }
        for (ReportStore.Entry entry : entries) {
            options.add(plain(cfg.getMessage("gm-form-btn-entry",
                    "target", entry.targetName(),
                    "count", String.valueOf(entry.count()),
                    "category", cfg.getMessage("report-category-" + entry.categoryCode()))));
            actions.add(() -> teleport(plugin, admin, entry.targetName()));
        }

        String content = entries.isEmpty()
                ? plain(cfg.getMessage("gm-form-empty"))
                : plain(cfg.getMessage("gm-form-content", "count", String.valueOf(entries.size())));

        return FormSupport.sendSelect(admin,
                plain(cfg.getMessage("gm-form-title")),
                content,
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("gm-form-btn-close")),
                index -> {
                    Runnable action = actions.get(index);
                    if (action != null) {
                        action.run();
                    }
                },
                null);
    }

    // -------------------------------------------------------------- 原因（处罚流程共用）

    /** 处罚原因表单：进入后根据 {@link Punish.Reason#kind()} 分流到静言 / 自定义 / 封禁时长 */
    public static void openReason(VelocityEssentials plugin, Player admin, String targetName) {
        openReason(plugin, admin, targetName, false);
    }

    /**
     * @param adminJumpFromReport true = 从 /report 界面跳过来的，处罚后顺便把举报记录标记为已处理
     *                            （/gm1 路径下 apply 里已经做了，这里不传即可避免重复标记）
     */
    public static void openReason(VelocityEssentials plugin, Player admin, String targetName, boolean adminJumpFromReport) {
        VEConfig cfg = plugin.getConfig();
        List<String> options = new ArrayList<>();
        for (Punish.Reason reason : Punish.REASONS) {
            options.add(plain(reason.label()));
        }
        FormSupport.sendSelect(admin,
                plain(cfg.getMessage("gm-form-reason-title", "target", targetName)),
                plain(cfg.getMessage("gm-form-reason-content", "target", targetName)),
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("gm-form-btn-back")),
                index -> branchByKind(plugin, admin, targetName, Punish.REASONS.get(index),
                        adminJumpFromReport),
                () -> {
                    // 从 /gm1 来的回到 /gm1 列表；从 /report 来的就关闭（调用方会自己处理后续）
                    if (!adminJumpFromReport) {
                        GmCommand.openFor(plugin, admin);
                    }
                });
    }

    /** 按原因的 kind 分流到后续界面 */
    private static void branchByKind(VelocityEssentials plugin, Player admin, String targetName,
                                     Punish.Reason reason, boolean fromReport) {
        switch (reason.kind()) {
            case MUTE -> openMuteDuration(plugin, admin, targetName, reason, fromReport);
            case CUSTOM -> openCustomReasonInput(plugin, admin, targetName, reason, fromReport);
            case BAN -> openDuration(plugin, admin, targetName, reason.defaultCommandReason(), reason, fromReport);
        }
    }

    // -------------------------------------------------------------- 静言时长

    /** 静言时长表单；默认原因 "违规发言"（见 {@link Punish.Reason#defaultCommandReason()}） */
    private static void openMuteDuration(VelocityEssentials plugin, Player admin, String targetName,
                                         Punish.Reason reason, boolean fromReport) {
        VEConfig cfg = plugin.getConfig();
        List<String> options = new ArrayList<>();
        for (Punish.MuteDuration md : Punish.MUTE_DURATIONS) {
            options.add(plain(md.label()));
        }
        FormSupport.sendSelect(admin,
                plain(cfg.getMessage("gm-form-mute-title", "target", targetName)),
                plain(cfg.getMessage("gm-form-mute-content",
                        "target", targetName, "reason", reason.defaultCommandReason())),
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("gm-form-btn-back")),
                index -> {
                    Punish.MuteDuration md = Punish.MUTE_DURATIONS.get(index);
                    String cmd = Punish.muteCommand(targetName, reason.defaultCommandReason(), md);
                    dispatch(plugin, admin, targetName, cmd, reason.defaultCommandReason(),
                            md.label(), fromReport);
                },
                () -> openReason(plugin, admin, targetName, fromReport));
    }

    // -------------------------------------------------------------- "其他"：自定义原因输入

    /** 让管理员用基岩版表单的 CustomForm 输入框写具体原因（比去聊天栏舒服） */
    private static void openCustomReasonInput(VelocityEssentials plugin, Player admin, String targetName,
                                               Punish.Reason reason, boolean fromReport) {
        VEConfig cfg = plugin.getConfig();
        FormSupport.send(admin, CustomForm.builder()
                .title(plain(cfg.getMessage("gm-form-custom-title", "target", targetName)))
                .input(plain(cfg.getMessage("gm-form-custom-input")),
                        plain(cfg.getMessage("gm-form-custom-placeholder")),
                        plain(reason.defaultCommandReason())) // 预填个默认，管理员可以改
                .validResultHandler(response -> {
                    String text = response.asInput(0);
                    if (text == null || text.isBlank()) {
                        text = reason.defaultCommandReason();
                    }
                    openDuration(plugin, admin, targetName, text.trim(), reason, fromReport);
                })
                .build());
    }

    // -------------------------------------------------------------- 封禁时长

    /** 封禁时长表单；选完把指令下发给子服执行 */
    private static void openDuration(VelocityEssentials plugin, Player admin, String targetName,
                                     String commandReason, Punish.Reason reason, boolean fromReport) {
        VEConfig cfg = plugin.getConfig();
        List<String> options = new ArrayList<>();
        for (Punish.Duration duration : Punish.DURATIONS) {
            options.add(plain(duration.label()));
        }
        FormSupport.sendSelect(admin,
                plain(cfg.getMessage("gm-form-duration-title", "target", targetName)),
                plain(cfg.getMessage("gm-form-duration-content",
                        "target", targetName, "reason", commandReason)),
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("gm-form-btn-back")),
                index -> {
                    Punish.Duration duration = Punish.DURATIONS.get(index);
                    String cmd = Punish.banCommand(targetName, commandReason, duration);
                    dispatch(plugin, admin, targetName, cmd, commandReason, duration.label(), fromReport);
                },
                // 返回 = 回到处罚原因界面（不是重新走一遍 custom 输入，因为 custom 只是原因界面里的一个分支）
                () -> openReason(plugin, admin, targetName, fromReport));
    }

    // -------------------------------------------------------------- 工具

    /**
     * 下发指令 + 提示 + 视情况标记举报已处理。
     *
     * @param commandReason 实际下发给 LiteBans 的原因（可能是 "违规发言"、可能是管理员自定义的）
     * @param durationLabel 用于拼接聊天栏提示（封禁/静言）
     */
    private static void dispatch(VelocityEssentials plugin, Player admin, String targetName, String command,
                                 String commandReason, String durationLabel, boolean fromReport) {
        GmCommand.dispatchPunish(plugin, admin, command);
        String reason = commandReason == null ? "" : commandReason;
        String msg = plugin.getConfig().getMessage("gm-form-punished",
                "target", targetName, "command", "/" + command,
                "reason", reason, "duration", durationLabel);
        admin.sendMessage(LegacyComponentSerializer.legacySection().deserialize(msg));

        // /gm1 正常流程下 apply() 会清 observed + markHandled；
        // 从 /report 跳过来也要把这次的举报记成已处理（以免下次还出现在列表里），
        // 同时给在线举报人发"处理结果反馈"（2026 新增）
        GmCommand.notifyReporters(plugin, targetName, durationLabel);
        plugin.getGmCommand().clearObserved(admin.getUniqueId());
    }

    /** 隐身传送：直接以该管理员自己的身份执行 /pptp（权限、跨服白名单都由它自己处理） */
    private static void teleport(VelocityEssentials plugin, Player admin, String targetName) {
        plugin.getServer().getCommandManager().executeAsync(admin, "ve tp " + targetName);
    }

    private static String plain(String legacy) {
        return FormSupport.plain(legacy);
    }
}
