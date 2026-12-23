package com.bladehonor.ve.friend;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.form.FormSupport;
import com.velocitypowered.api.proxy.Player;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.cumulus.form.Form;
import org.geysermc.cumulus.form.ModalForm;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 基岩版玩家的好友原生表单（Floodgate + Cumulus）。
 *
 * <p>与 {@link com.bladehonor.ve.party.PartyForms} 相同的约定：按钮统一转成
 * {@code /hy ...} 命令，以玩家自己的身份执行；代理没装 Floodgate 时全部方法返回 false，
 * 调用方退回聊天栏界面。
 */
public final class FriendForms {

    private FriendForms() {
    }

    public static boolean isBedrock(VelocityEssentials plugin, Player player) {
        return FormSupport.isBedrock(plugin, player);
    }

    private static boolean send(Player player, Form form) {
        return FormSupport.send(player, form);
    }

    private static String plain(String legacy) {
        return FormSupport.plain(legacy);
    }

    /** 好友主菜单：加好友 / 好友列表 / 设置 */
    public static boolean openMenu(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        FriendManager friends = plugin.getFriendManager();
        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        options.add(plain(cfg.getMessage("friend-form-btn-add")));
        actions.add(() -> openAddInput(plugin, player));
        options.add(plain(cfg.getMessage("friend-form-btn-list",
                "count", String.valueOf(friends.friendsOf(player.getUniqueId()).size()))));
        actions.add(() -> openList(plugin, player));
        options.add(plain(cfg.getMessage("friend-form-btn-settings")));
        actions.add(() -> openSettings(plugin, player));

        return FormSupport.sendSelect(player,
                plain(cfg.getMessage("friend-form-menu-title")),
                plain(cfg.getMessage("friend-form-menu-content")),
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("party-form-btn-close")),
                index -> click(actions, index),
                null);
    }

    /** 加好友：一个只填玩家名的输入框 */
    public static boolean openAddInput(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        return send(player, CustomForm.builder()
                .title(plain(cfg.getMessage("friend-form-add-title")))
                .input(plain(cfg.getMessage("friend-form-add-input")),
                        plain(cfg.getMessage("friend-form-add-placeholder")))
                .validResultHandler(response -> {
                    String name = response.asInput(0);
                    if (name != null && !name.isBlank()) {
                        run(plugin, player, "hy add " + name.trim());
                    }
                })
                .build());
    }

    /** 好友列表（下拉框）：选中一个好友 → 传送 / 私聊 / 删除 */
    public static boolean openList(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        FriendManager friends = plugin.getFriendManager();
        List<UUID> ids = new ArrayList<>(friends.friendsOf(player.getUniqueId()));
        if (ids.isEmpty()) {
            player.sendMessage(com.bladehonor.ve.party.PartyManager.msg(
                    cfg.getMessage("friend-list-empty")));
            return false;
        }
        ids.sort((a, b) -> friends.nameOf(a).compareToIgnoreCase(friends.nameOf(b)));

        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (UUID id : ids) {
            boolean online = plugin.getServer().getPlayer(id).isPresent();
            options.add(plain(friends.nameOf(id) + (online ? "" : cfg.getMessage("friend-list-offline"))));
            actions.add(() -> openFriendActions(plugin, player, friends.nameOf(id)));
        }
        return FormSupport.sendSelect(player,
                plain(cfg.getMessage("friend-form-list-title")),
                plain(cfg.getMessage("friend-form-list-content")),
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("party-form-btn-back")),
                index -> click(actions, index),
                () -> openMenu(plugin, player));
    }

    private static void openFriendActions(VelocityEssentials plugin, Player player, String friendName) {
        VEConfig cfg = plugin.getConfig();
        send(player, ModalForm.builder()
                .title(plain(cfg.getMessage("friend-form-actions-title", "player", friendName)))
                .content(plain(cfg.getMessage("friend-form-actions-content", "player", friendName)))
                .button1(plain(cfg.getMessage("friend-form-btn-teleport")))
                .button2(plain(cfg.getMessage("friend-form-btn-remove")))
                .validResultHandler(response -> run(plugin, player,
                        response.clickedFirst()
                                ? "hy tp " + friendName
                                : "hy remove " + friendName))
                .build());
    }

    /** 私聊指定好友：只输入内容（好友选项菜单里点「私聊」时用） */
    public static boolean openMsgInput(VelocityEssentials plugin, Player player, String targetName) {
        VEConfig cfg = plugin.getConfig();
        return send(player, CustomForm.builder()
                .title(plain(cfg.getMessage("friend-form-msg-title")))
                .input(plain(cfg.getMessage("friend-form-msg-input")),
                        plain(cfg.getMessage("friend-form-msg-placeholder")))
                .validResultHandler(response -> {
                    String text = response.asInput(0);
                    if (text == null || text.isBlank()) {
                        return;
                    }
                    run(plugin, player, "hy msg " + targetName + " " + text.trim());
                })
                .build());
    }

    /** 私聊：下拉选好友 + 输入内容 */
    public static boolean openMsgInput(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        FriendManager friends = plugin.getFriendManager();
        List<UUID> ids = new ArrayList<>(friends.friendsOf(player.getUniqueId()));
        if (ids.isEmpty()) {
            player.sendMessage(com.bladehonor.ve.party.PartyManager.msg(
                    cfg.getMessage("friend-list-empty")));
            return false;
        }
        ids.sort((a, b) -> friends.nameOf(a).compareToIgnoreCase(friends.nameOf(b)));
        List<String> options = new ArrayList<>();
        for (UUID id : ids) {
            options.add(plain(friends.nameOf(id)));
        }
        return send(player, CustomForm.builder()
                .title(plain(cfg.getMessage("friend-form-msg-title")))
                .dropdown(plain(cfg.getMessage("friend-form-msg-target")), options, 0)
                .input(plain(cfg.getMessage("friend-form-msg-input")),
                        plain(cfg.getMessage("friend-form-msg-placeholder")))
                .validResultHandler(response -> {
                    int index = response.asDropdown(0);
                    String text = response.asInput(1);
                    if (index < 0 || index >= ids.size() || text == null || text.isBlank()) {
                        return;
                    }
                    run(plugin, player, "hy msg " + friends.nameOf(ids.get(index)) + " " + text.trim());
                })
                .build());
    }

    /** 好友设置：两个开关 */
    public static boolean openSettings(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        FriendManager friends = plugin.getFriendManager();
        return send(player, CustomForm.builder()
                .title(plain(cfg.getMessage("friend-form-settings-title")))
                .toggle(plain(cfg.getMessage("friend-form-settings-requests")),
                        friends.allowsRequests(player.getUniqueId()))
                .toggle(plain(cfg.getMessage("friend-form-settings-teleport")),
                        friends.allowsTeleport(player.getUniqueId()))
                .validResultHandler(response -> {
                    run(plugin, player, "hy settings requests "
                            + (response.asToggle(0) ? "on" : "off"));
                    run(plugin, player, "hy settings teleport "
                            + (response.asToggle(1) ? "on" : "off"));
                })
                .build());
    }

    private static void click(List<Runnable> actions, int index) {
        if (index < 0 || index >= actions.size()) {
            return;
        }
        Runnable action = actions.get(index);
        if (action != null) {
            action.run();
        }
    }

    private static void run(VelocityEssentials plugin, Player player, String commandLine) {
        plugin.getServer().getCommandManager().executeAsync(player, commandLine);
    }
}
