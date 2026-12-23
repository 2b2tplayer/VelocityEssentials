package com.bladehonor.ve.party;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.form.FormSupport;
import com.bladehonor.ve.match.MatchManager;
import com.velocitypowered.api.proxy.Player;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.cumulus.form.Form;
import org.geysermc.cumulus.form.ModalForm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 基岩版玩家的组队原生表单（Floodgate + Cumulus）界面。
 *
 * <p><b>为什么单独一层：</b>基岩版看不到 Java 的聊天栏按钮体验，但它有原生的 JSON-UI 表单
 * （下拉选择 / CustomForm / ModalForm）。探测、发送与文本清洗都在
 * {@link FormSupport}；<b>代理上没装 Floodgate 时这里所有方法都返回 false</b>，
 * 调用方（{@link com.bladehonor.ve.command.PartyCommand}）随之退回聊天栏界面。
 *
 * <p><b>按钮不重复实现业务逻辑</b>：表单按钮统一转成对应的 {@code /zd ...} 命令，
 * 以玩家自己的身份执行 —— 权限校验、队长判定、队伍状态检查全部复用
 * {@link com.bladehonor.ve.command.PartyCommand} 那一份逻辑。
 */
public final class PartyForms {

    private PartyForms() {
    }

    /** 该玩家是不是基岩版（转发到 {@link FormSupport}，便于本类内部随手调用） */
    public static boolean isBedrock(VelocityEssentials plugin, Player player) {
        return FormSupport.isBedrock(plugin, player);
    }

    /** 发送表单；失败时返回 false，由调用方退回聊天栏界面 */
    private static boolean send(Player player, Form form) {
        return FormSupport.send(player, form);
    }

    /** 文本清洗：去掉颜色代码 */
    private static String plain(String legacy) {
        return FormSupport.plain(legacy);
    }

    /**
     * 主菜单（下拉框选一个操作）：没队伍时给"创建 / 加入"，有队伍时给成员列表、集合、信息、退出，
     * 队长额外多出"队伍设置"与"入队申请"。
     */
    public static boolean openMenu(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        Party party = plugin.getPartyManager().getParty(player.getUniqueId());

        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        final String content;

        if (party == null) {
            content = plain(cfg.getMessage("party-form-menu-content-none"));
            options.add(plain(cfg.getMessage("party-form-btn-create")));
            actions.add(() -> run(plugin, player, "zd c"));
            options.add(plain(cfg.getMessage("party-form-btn-join")));
            actions.add(() -> openJoinInput(plugin, player));

            options.add(plain(cfg.getMessage("party-form-btn-invite")));
            actions.add(() -> openInviteInput(plugin, player));
        } else {
            boolean leader = party.isLeader(player.getUniqueId());
            content = plain(cfg.getMessage("party-form-menu-content",
                    "code", party.getCode(),
                    "leader", party.nameOf(party.getLeader()),
                    "count", String.valueOf(party.size()),
                    "policy", PartyManager.policyName(cfg, party.getJoinPolicy()),
                    "approve", cfg.getMessage(party.isRequireApprove()
                            ? "party-state-on" : "party-state-off").trim(),
                    "gather", cfg.getMessage(party.isAutoGather()
                            ? "party-state-on" : "party-state-off").trim()));

            options.add(plain(cfg.getMessage("party-form-btn-members")));
            actions.add(() -> openMembers(plugin, player));

            options.add(plain(cfg.getMessage("party-form-btn-gather")));
            actions.add(() -> run(plugin, player, "zd t"));

            options.add(plain(cfg.getMessage("party-form-btn-invite")));
            actions.add(() -> openInviteInput(plugin, player));

            options.add(plain(cfg.getMessage("party-form-btn-chat")));
            actions.add(() -> openChatInput(plugin, player));

            if (leader) {
                options.add(plain(cfg.getMessage("party-form-btn-settings")));
                actions.add(() -> openSettings(plugin, player));

                Map<UUID, String> pending = party.pendingRequests();
                if (!pending.isEmpty()) {
                    options.add(plain(cfg.getMessage("party-form-btn-pending",
                            "count", String.valueOf(pending.size()))));
                    actions.add(() -> openPending(plugin, player));
                }
            }

            options.add(plain(cfg.getMessage("party-form-btn-info")));
            actions.add(() -> openInfo(plugin, player));

            options.add(plain(cfg.getMessage("party-form-btn-leave")));
            actions.add(() -> run(plugin, player, "zd q"));
        }

        return FormSupport.sendSelect(player,
                plain(cfg.getMessage("party-form-menu-title")),
                content,
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("party-form-btn-close")),
                index -> click(actions, index),
                null);
    }

    /** 加入队伍：一个只填组队码的输入框 */
    public static boolean openJoinInput(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        return send(player, CustomForm.builder()
                .title(plain(cfg.getMessage("party-form-join-title")))
                .input(plain(cfg.getMessage("party-form-join-input")),
                        plain(cfg.getMessage("party-form-join-placeholder")))
                .validResultHandler(response -> {
                    String code = response.asInput(0);
                    if (code == null || code.isBlank()) {
                        return;
                    }
                    run(plugin, player, "zd j " + code.trim());
                })
                .build());
    }

    /** 邀请玩家：一个只填玩家名的输入框 */
    public static boolean openInviteInput(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        return send(player, CustomForm.builder()
                .title(plain(cfg.getMessage("party-form-invite-title")))
                .input(plain(cfg.getMessage("party-form-invite-input")),
                        plain(cfg.getMessage("party-form-invite-placeholder")))
                .validResultHandler(response -> {
                    String name = response.asInput(0);
                    if (name == null || name.isBlank()) {
                        return;
                    }
                    run(plugin, player, "zd invite " + name.trim());
                })
                .build());
    }

    /** 队伍聊天：一个只填内容的输入框 */
    public static boolean openChatInput(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        if (plugin.getPartyManager().getParty(player.getUniqueId()) == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return false;
        }
        return send(player, CustomForm.builder()
                .title(plain(cfg.getMessage("party-form-chat-title")))
                .input(plain(cfg.getMessage("party-form-chat-input")),
                        plain(cfg.getMessage("party-form-chat-placeholder")))
                .validResultHandler(response -> {
                    String text = response.asInput(0);
                    if (text == null || text.isBlank()) {
                        return;
                    }
                    run(plugin, player, "zd p " + text.trim());
                })
                .build());
    }

    /** 成员列表（下拉框）：队长选中某个成员 → 弹出"转让队长 / 踢出"的二选一框 */
    public static boolean openMembers(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        Party party = plugin.getPartyManager().getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return false;
        }
        boolean leader = party.isLeader(player.getUniqueId());

        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (Map.Entry<UUID, String> entry : party.members().entrySet()) {
            UUID id = entry.getKey();
            boolean isLeader = party.isLeader(id);
            boolean online = plugin.getServer().getPlayer(id).isPresent();
            options.add(plain(entry.getValue()
                    + (isLeader ? cfg.getMessage("party-list-tag-leader") : "")
                    + (online ? "" : cfg.getMessage("party-list-tag-offline"))));

            if (leader && !isLeader) {
                actions.add(() -> openMemberActions(plugin, player, entry.getValue()));
            } else {
                actions.add(null);  // 只读项：选了不做事
            }
        }

        return FormSupport.sendSelect(player,
                plain(cfg.getMessage("party-form-members-title")),
                plain(cfg.getMessage(leader
                                ? "party-form-members-content-leader"
                                : "party-form-members-content",
                        "code", party.getCode(),
                        "leader", party.nameOf(party.getLeader()),
                        "count", String.valueOf(party.size()))),
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("party-form-btn-back")),
                index -> click(actions, index),
                () -> openMenu(plugin, player));
    }

    /** 队长对某个成员的操作：转让队长 / 踢出（ModalForm 只有两个按钮，正好用得上） */
    private static void openMemberActions(VelocityEssentials plugin, Player player, String memberName) {
        VEConfig cfg = plugin.getConfig();
        send(player, ModalForm.builder()
                .title(plain(cfg.getMessage("party-form-member-actions-title",
                        "player", memberName)))
                .content(plain(cfg.getMessage("party-form-member-actions-content",
                        "player", memberName)))
                .button1(plain(cfg.getMessage("party-form-btn-transfer")))
                .button2(plain(cfg.getMessage("party-form-btn-kick")))
                .validResultHandler(response -> run(plugin, player,
                        response.clickedFirst()
                                ? "zd o " + memberName
                                : "zd k " + memberName))
                .build());
    }

    /**
     * 队伍设置：一个下拉框（允许加入的平台，只列出队长自己平台能选的选项）+ 两个开关。
     * 提交后逐项转成 {@code /zd s ...} 命令，与聊天栏点按钮改设置走同一条路径。
     */
    public static boolean openSettings(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        Party party = plugin.getPartyManager().getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return false;
        }
        if (!party.isLeader(player.getUniqueId())) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-settings-not-leader")));
            return false;
        }

        // 下拉框的候选与当前选中项：基岩版队长只有 基岩版 / 混合，Java 版队长只有 Java / 混合
        List<String> options = new ArrayList<>();
        List<Party.JoinPolicy> policies = new ArrayList<>();
        if (MatchManager.isBedrockPlayer(plugin, player)) {
            policies.add(Party.JoinPolicy.BEDROCK);
            policies.add(Party.JoinPolicy.MIXED);
        } else {
            policies.add(Party.JoinPolicy.JAVA);
            policies.add(Party.JoinPolicy.MIXED);
        }
        for (Party.JoinPolicy policy : policies) {
            options.add(plain(PartyManager.policyName(cfg, policy)));
        }
        int current = Math.max(0, policies.indexOf(party.getJoinPolicy()));

        return send(player, CustomForm.builder()
                .title(plain(cfg.getMessage("party-form-settings-title")))
                .dropdown(plain(cfg.getMessage("party-form-settings-policy")), options, current)
                .toggle(plain(cfg.getMessage("party-form-settings-approve")), party.isRequireApprove())
                .toggle(plain(cfg.getMessage("party-form-settings-gather")), party.isAutoGather())
                .validResultHandler(response -> {
                    Party.JoinPolicy policy = policies.get(response.asDropdown(0));
                    run(plugin, player, "zd s p " + policy.name().toLowerCase(Locale.ROOT));
                    run(plugin, player, "zd s ap " + (response.asToggle(1) ? "on" : "off"));
                    run(plugin, player, "zd s g " + (response.asToggle(2) ? "on" : "off"));
                })
                .build());
    }

    /** 待审核申请列表（下拉框）：选中一个申请人 → 弹"同意 / 取消" */
    public static boolean openPending(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        Party party = plugin.getPartyManager().getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return false;
        }
        if (!party.isLeader(player.getUniqueId())) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-settings-not-leader")));
            return false;
        }
        Map<UUID, String> pending = party.pendingRequests();
        if (pending.isEmpty()) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-approve-no-pending")));
            return false;
        }

        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (String name : pending.values()) {
            options.add(plain(name));
            actions.add(() -> openApproveConfirm(plugin, player, name));
        }

        return FormSupport.sendSelect(player,
                plain(cfg.getMessage("party-form-pending-title")),
                plain(cfg.getMessage("party-form-pending-content")),
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("party-form-btn-back")),
                index -> click(actions, index),
                () -> openMenu(plugin, player));
    }

    /** 同意某个申请人入队：二选一确认框 */
    private static void openApproveConfirm(VelocityEssentials plugin, Player player, String applicant) {
        VEConfig cfg = plugin.getConfig();
        send(player, ModalForm.builder()
                .title(plain(cfg.getMessage("party-form-approve-title", "player", applicant)))
                .content(plain(cfg.getMessage("party-form-approve-content", "player", applicant)))
                .button1(plain(cfg.getMessage("party-form-btn-approve")))
                .button2(plain(cfg.getMessage("party-form-btn-cancel")))
                .validResultHandler(response -> {
                    if (response.clickedFirst()) {
                        run(plugin, player, "zd a " + applicant);
                    }
                })
                .build());
    }

    /** 队伍信息（只读，下拉框里只有一个"返回"） */
    public static boolean openInfo(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        Party party = plugin.getPartyManager().getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return false;
        }
        return FormSupport.sendSelect(player,
                plain(cfg.getMessage("party-form-info-title")),
                plain(cfg.getMessage("party-info",
                        "code", party.getCode(),
                        "leader", party.nameOf(party.getLeader()),
                        "count", String.valueOf(party.size()),
                        "policy", PartyManager.policyName(cfg, party.getJoinPolicy()),
                        "approve", cfg.getMessage(party.isRequireApprove()
                                ? "party-state-on" : "party-state-off"),
                        "gather", cfg.getMessage(party.isAutoGather()
                                ? "party-state-on" : "party-state-off"))),
                plain(cfg.getMessage("form-select-label")),
                List.of(),
                plain(cfg.getMessage("party-form-btn-back")),
                index -> { },
                () -> openMenu(plugin, player));
    }

    // ------------------------------------------------------------------ 内部工具

    /** 把选中的下拉项序号翻译成对应动作；越界或只读项（null）直接忽略 */
    private static void click(List<Runnable> actions, int buttonId) {
        if (buttonId < 0 || buttonId >= actions.size()) {
            return;
        }
        Runnable action = actions.get(buttonId);
        if (action != null) {
            action.run();
        }
    }

    /** 以玩家自己的身份执行一条代理命令 */
    private static void run(VelocityEssentials plugin, Player player, String commandLine) {
        plugin.getServer().getCommandManager().executeAsync(player, commandLine);
    }
}
