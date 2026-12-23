package com.bladehonor.ve.gui;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.form.FormSupport;
import com.bladehonor.ve.friend.FriendManager;
import com.bladehonor.ve.party.Party;
import com.bladehonor.ve.party.PartyForms;
import com.bladehonor.ve.party.PartyManager;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.cumulus.form.Form;
import org.geysermc.cumulus.form.ModalForm;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * PartyAndFriends 风格的箱子界面（代理侧）。
 *
 * <p>Java 版：代理只负责"算数据"，通过 {@code ve:gui-open} 把一页快照发给子服，
 * 子服按快照画箱子；玩家点了哪个按钮经 {@code ve:gui} 回传动作码，本类再执行。
 *
 * <p>基岩版：代理直接发 Cumulus 原生表单（Floodgate），子服完全不参与。
 */
public final class PafGui {

    public static final String PAGE_MAIN = "paf-main";
    public static final String PAGE_FRIENDS = "paf-friends";
    public static final String PAGE_REQUESTS = "paf-requests";
    public static final String PAGE_PARTY = "paf-party";
    public static final String PAGE_PARTY_SETTINGS = "paf-party-settings";

    private PafGui() {
    }

    // ------------------------------------------------------------------ 入口

    /** 打开总界面（PAF 主菜单） */
    public static void open(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        if (!cfg.isPafGuiEnabled()) {
            plugin.getServer().getCommandManager().executeAsync(player, "zd");
            return;
        }
        if (FormSupport.isBedrock(plugin, player) && openBedrockMain(plugin, player)) {
            return;
        }
        openPage(plugin, player, PAGE_MAIN);
    }

    /** 打开某个页面：基岩版弹表单，Java 版请子服画箱子 */
    public static void openPage(VelocityEssentials plugin, Player player, String page) {
        if (FormSupport.isBedrock(plugin, player) && openBedrockPage(plugin, player, page)) {
            return;
        }
        sendChest(plugin, player, page);
    }

    /** 处理来自子服箱子界面的动作码 */
    public static void handle(VelocityEssentials plugin, Player player, String action) {
        VEConfig cfg = plugin.getConfig();
        FriendManager friends = plugin.getFriendManager();
        PartyManager parties = plugin.getPartyManager();
        String rest = action.startsWith("paf:") ? action.substring(4) : action;

        if (rest.equals("main")) {
            openPage(plugin, player, PAGE_MAIN);
            return;
        }
        if (rest.equals("friends")) {
            openPage(plugin, player, PAGE_FRIENDS);
            return;
        }
        if (rest.equals("requests")) {
            openPage(plugin, player, PAGE_REQUESTS);
            return;
        }
        if (rest.equals("party")) {
            openPage(plugin, player, PAGE_PARTY);
            return;
        }
        if (rest.equals("settings")) {
            openPage(plugin, player, PAGE_PARTY_SETTINGS);
            return;
        }
        if (rest.startsWith("input:")) {
            String[] parts = rest.split(":", 3);
            if (parts.length < 3) {
                return;
            }
            String page = parts[1];
            String command = parts[2].trim();
            if (command.isEmpty()) {
                return;
            }
            // 输入前缀带 "/"，CommandManager 需要不带斜杠的命令行
            if (command.startsWith("/")) {
                command = command.substring(1);
            }
            plugin.getServer().getCommandManager().executeAsync(player, command)
                    .thenRun(() -> {
                        if (!page.isEmpty()) {
                            openPage(plugin, player, page);
                        }
                    });
            return;
        }
        if (rest.equals("friend:add")) {
            if (FormSupport.isBedrock(plugin, player)) {
                com.bladehonor.ve.friend.FriendForms.openAddInput(plugin, player);
            } else {
                sendInput(plugin, player, PAGE_FRIENDS, "请输入玩家id", "/hy add ");
            }
            return;
        }
        if (rest.startsWith("friend:")) {
            String[] parts = rest.split(":", 3);
            if (parts.length < 3) {
                return;
            }
            switch (parts[1]) {
                case "invite" -> runThenOpen(plugin, player, "zd invite " + parts[2], PAGE_FRIENDS);
                case "msg" -> prompt(player, "/fmsg " + parts[2] + " ", "给好友发送私聊");
                case "jump" -> friends.teleport(player, parts[2]);
                case "remove" -> {
                    friends.remove(player, parts[2]);
                    openPage(plugin, player, PAGE_FRIENDS);
                }
                default -> {
                }
            }
            return;
        }
        if (rest.startsWith("request:")) {
            String[] parts = rest.split(":", 3);
            if (parts.length < 3) {
                return;
            }
            if ("accept".equals(parts[1])) {
                friends.accept(player, parts[2]);
            } else if ("deny".equals(parts[1])) {
                friends.deny(player, parts[2]);
            }
            openPage(plugin, player, PAGE_REQUESTS);
            return;
        }
        if (rest.equals("party:create")) {
            runThenOpen(plugin, player, "zd c", PAGE_PARTY);
            return;
        }
        if (rest.equals("party:join")) {
            if (FormSupport.isBedrock(plugin, player)) {
                PartyForms.openJoinInput(plugin, player);
            } else {
                sendInput(plugin, player, PAGE_PARTY, "请输入队伍号", "/zd j ");
            }
            return;
        }
        if (rest.equals("party:invite")) {
            prompt(player, "/zd invite ", "输入要邀请的玩家名");
            return;
        }
        if (rest.equals("party:chat")) {
            prompt(player, "/zd p ", "发送队伍消息");
            return;
        }
        if (rest.equals("party:gather")) {
            plugin.getServer().getCommandManager().executeAsync(player, "zd t");
            return;
        }
        if (rest.equals("party:leave")) {
            parties.leave(player);
            openPage(plugin, player, PAGE_PARTY);
            return;
        }
        if (rest.startsWith("party:kick:")) {
            parties.kick(player, rest.substring("party:kick:".length()));
            openPage(plugin, player, PAGE_PARTY);
            return;
        }
        if (rest.startsWith("party:transfer:")) {
            parties.transferLeader(player, rest.substring("party:transfer:".length()));
            openPage(plugin, player, PAGE_PARTY);
            return;
        }
        if (rest.startsWith("party:approve:")) {
            parties.approve(player, rest.substring("party:approve:".length()));
            openPage(plugin, player, PAGE_PARTY);
            return;
        }
        if (rest.startsWith("party:deny:")) {
            parties.deny(player, rest.substring("party:deny:".length()));
            openPage(plugin, player, PAGE_PARTY);
            return;
        }
        if (rest.equals("party:policy:cycle")) {
            Party party = parties.getParty(player.getUniqueId());
            if (party == null) {
                player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
                return;
            }
            // 只在自己平台能选的范围内循环：Java → Java/混合，基岩版 → 基岩版/混合
            boolean bedrock = com.bladehonor.ve.match.MatchManager.isBedrockPlayer(plugin, player);
            Party.JoinPolicy next = bedrock
                    ? (party.getJoinPolicy() == Party.JoinPolicy.BEDROCK
                            ? Party.JoinPolicy.MIXED : Party.JoinPolicy.BEDROCK)
                    : (party.getJoinPolicy() == Party.JoinPolicy.JAVA
                            ? Party.JoinPolicy.MIXED : Party.JoinPolicy.JAVA);
            runThenOpen(plugin, player,
                    "zd s policy " + next.name().toLowerCase(java.util.Locale.ROOT),
                    PAGE_PARTY_SETTINGS);
            return;
        }
        if (rest.startsWith("party:policy:")) {
            runThenOpen(plugin, player,
                    "zd s policy " + rest.substring("party:policy:".length()),
                    PAGE_PARTY_SETTINGS);
            return;
        }
        if (rest.equals("party:toggle:approve") || rest.equals("party:toggle:gather")) {
            Party party = parties.getParty(player.getUniqueId());
            if (party == null) {
                player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
                return;
            }
            boolean approve = rest.endsWith("approve");
            boolean current = approve ? party.isRequireApprove() : party.isAutoGather();
            runThenOpen(plugin, player,
                    "zd s " + (approve ? "approve" : "gather") + " " + (current ? "off" : "on"),
                    PAGE_PARTY_SETTINGS);
            return;
        }
        plugin.getLogger().debug("未识别的 PAF 界面动作：{}", action);
    }

    // ------------------------------------------------------------------ 下发箱子快照

    private static void sendChest(VelocityEssentials plugin, Player player, String page) {
        ServerConnection connection = player.getCurrentServer().orElse(null);
        if (connection == null) {
            player.sendMessage(PartyManager.msg(plugin.getConfig().getMessage("gui-chat-hint")));
            return;
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(player.getUsername());
            out.writeUTF(page);
            writePage(plugin, player, page, out);
            out.flush();
            connection.getServer().sendPluginMessage(
                    VelocityEssentials.GUI_OPEN_CHANNEL, buffer.toByteArray());
        } catch (Exception e) {
            plugin.getLogger().warn("下发 PAF 界面失败（玩家 {}，页面 {}）：{}",
                    player.getUsername(), page, e.getMessage());
        }
    }

    /** Java 版：让子服打开铁砧输入框；提交后子服回传 paf:input:页面:命令 */
    private static void sendInput(VelocityEssentials plugin, Player player,
                                  String page, String label, String commandPrefix) {
        ServerConnection connection = player.getCurrentServer().orElse(null);
        if (connection == null) {
            player.sendMessage(PartyManager.msg(plugin.getConfig().getMessage("gui-chat-hint")));
            return;
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(player.getUsername());
            out.writeUTF("paf-input");
            out.writeUTF(page);
            out.writeUTF(label);
            out.writeUTF(commandPrefix);
            out.flush();
            connection.getServer().sendPluginMessage(
                    VelocityEssentials.GUI_OPEN_CHANNEL, buffer.toByteArray());
        } catch (Exception e) {
            plugin.getLogger().warn("下发输入界面失败（玩家 {}）：{}",
                    player.getUsername(), e.getMessage());
        }
    }

    private static void writePage(VelocityEssentials plugin, Player player, String page,
                                  DataOutputStream out) throws Exception {
        VEConfig cfg = plugin.getConfig();
        FriendManager friends = plugin.getFriendManager();
        PartyManager parties = plugin.getPartyManager();
        switch (page) {
            case PAGE_FRIENDS -> {
                List<UUID> ids = new ArrayList<>(friends.friendsOf(player.getUniqueId()));
                ids.sort((a, b) -> friends.nameOf(a).compareToIgnoreCase(friends.nameOf(b)));
                out.writeInt(ids.size());
                for (UUID id : ids) {
                    Player online = plugin.getServer().getPlayer(id).orElse(null);
                    out.writeUTF(friends.nameOf(id));
                    out.writeBoolean(online != null);
                    out.writeUTF(online == null ? "" : online.getCurrentServer()
                            .map(conn -> conn.getServerInfo().getName()).orElse(""));
                }
            }
            case PAGE_REQUESTS -> {
                List<UUID> pending = friends.incomingRequests(player.getUniqueId());
                out.writeInt(pending.size());
                for (UUID id : pending) {
                    out.writeUTF(friends.nameOf(id));
                }
            }
            case PAGE_PARTY -> {
                Party party = parties.getParty(player.getUniqueId());
                if (party == null) {
                    out.writeBoolean(false);
                    return;
                }
                out.writeBoolean(true);
                out.writeUTF(party.getCode());
                String leaderName = party.nameOf(party.getLeader());
                out.writeUTF(leaderName == null ? "?" : leaderName);
                out.writeBoolean(party.isLeader(player.getUniqueId()));
                Map<UUID, String> members = party.members();
                out.writeInt(members.size());
                for (Map.Entry<UUID, String> entry : members.entrySet()) {
                    out.writeUTF(entry.getValue());
                    out.writeBoolean(plugin.getServer().getPlayer(entry.getKey()).isPresent());
                    out.writeBoolean(entry.getKey().equals(party.getLeader()));
                }
                Map<UUID, String> pending = party.pendingRequests();
                out.writeInt(pending.size());
                for (String name : pending.values()) {
                    out.writeUTF(name);
                }
                out.writeBoolean(party.isRequireApprove());
                out.writeBoolean(party.isAutoGather());
                out.writeUTF(PartyManager.policyName(cfg, party.getJoinPolicy()));
            }
            case PAGE_PARTY_SETTINGS -> {
                Party party = parties.getParty(player.getUniqueId());
                if (party == null) {
                    out.writeUTF(PartyManager.policyName(cfg, Party.JoinPolicy.MIXED));
                    out.writeBoolean(true);
                    out.writeBoolean(false);
                    return;
                }
                out.writeUTF(PartyManager.policyName(cfg, party.getJoinPolicy()));
                out.writeBoolean(party.isRequireApprove());
                out.writeBoolean(party.isAutoGather());
            }
            default -> {
                // paf-main：无额外数据
            }
        }
    }

    // ------------------------------------------------------------------ 基岩版表单

    private static boolean openBedrockMain(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        options.add(FormSupport.plain(cfg.getMessage("paf-form-btn-friends")));
        actions.add(() -> openBedrockPage(plugin, player, PAGE_FRIENDS));
        options.add(FormSupport.plain(cfg.getMessage("paf-form-btn-add-friend")));
        actions.add(() -> com.bladehonor.ve.friend.FriendForms.openAddInput(plugin, player));
        options.add(FormSupport.plain(cfg.getMessage("paf-form-btn-party")));
        actions.add(() -> openBedrockPage(plugin, player, PAGE_PARTY));
        options.add(FormSupport.plain(cfg.getMessage("gui-form-btn-hub")));
        actions.add(() -> plugin.getServer().getCommandManager().executeAsync(player, "hub"));

        return FormSupport.sendSelect(player,
                FormSupport.plain(cfg.getMessage("paf-form-title")),
                FormSupport.plain(cfg.getMessage("paf-form-content")),
                FormSupport.plain(cfg.getMessage("form-select-label")),
                options,
                FormSupport.plain(cfg.getMessage("gui-form-btn-close")),
                index -> actions.get(index).run(),
                null);
    }

    private static boolean openBedrockPage(VelocityEssentials plugin, Player player, String page) {
        return switch (page) {
            case PAGE_FRIENDS -> openBedrockFriends(plugin, player);
            case PAGE_PARTY -> PartyForms.isBedrock(plugin, player)
                    && PartyForms.openMenu(plugin, player);
            default -> openBedrockMain(plugin, player);
        };
    }

    private static boolean openBedrockFriends(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();
        FriendManager friends = plugin.getFriendManager();
        List<UUID> ids = new ArrayList<>(friends.friendsOf(player.getUniqueId()));
        if (ids.isEmpty()) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("friend-list-empty")));
            return openBedrockMain(plugin, player);
        }
        ids.sort((a, b) -> friends.nameOf(a).compareToIgnoreCase(friends.nameOf(b)));
        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (UUID id : ids) {
            boolean online = plugin.getServer().getPlayer(id).isPresent();
            options.add(FormSupport.plain(friends.nameOf(id)
                    + (online ? "" : cfg.getMessage("friend-list-offline"))));
            actions.add(() -> openBedrockFriend(plugin, player, friends.nameOf(id), online));
        }
        return FormSupport.sendSelect(player,
                FormSupport.plain(cfg.getMessage("friend-form-list-title")),
                FormSupport.plain(cfg.getMessage("friend-form-list-content")),
                FormSupport.plain(cfg.getMessage("form-select-label")),
                options,
                FormSupport.plain(cfg.getMessage("party-form-btn-back")),
                index -> actions.get(index).run(),
                () -> openBedrockMain(plugin, player));
    }

    /** 基岩版好友选项：邀请入队 / 私聊 / 删除好友（与 Java 版箱子菜单一致） */
    private static void openBedrockFriend(VelocityEssentials plugin, Player player,
                                          String name, boolean online) {
        FormSupport.sendSelect(player,
                FormSupport.plain(name),
                FormSupport.plain((online ? "在线" : "离线") + " · 选择要执行的操作"),
                FormSupport.plain("请选择"),
                List.of(FormSupport.plain("邀请入队"),
                        FormSupport.plain("私聊"),
                        FormSupport.plain("删除好友")),
                FormSupport.plain("返回好友列表"),
                index -> {
                    switch (index) {
                        case 0 -> plugin.getServer().getCommandManager()
                                .executeAsync(player, "zd invite " + name);
                        case 1 -> com.bladehonor.ve.friend.FriendForms.openMsgInput(plugin, player, name);
                        case 2 -> plugin.getServer().getCommandManager()
                                .executeAsync(player, "hy remove " + name);
                        default -> {
                        }
                    }
                },
                () -> openBedrockFriends(plugin, player));
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 执行一条命令，等它真正改完状态后再重新打开界面。
     *
     * <p>之前是先开界面再执行命令（或者执行完立即开），快照里还是旧数据，
     * 表现出来就是"创建队伍后没有跳转"、"点了开关颜色不变"。
     */
    private static void runThenOpen(VelocityEssentials plugin, Player player,
                                    String command, String page) {
        plugin.getServer().getCommandManager().executeAsync(player, command)
                .thenRun(() -> openPage(plugin, player, page));
    }

    private static void prompt(Player player, String command, String hover) {
        player.sendMessage(Component.text("点击这里继续：").color(NamedTextColor.GRAY)
                .append(Component.text("[" + hover + "]").color(NamedTextColor.AQUA)
                        .clickEvent(ClickEvent.suggestCommand(command))
                        .hoverEvent(HoverEvent.showText(
                                Component.text(command).color(NamedTextColor.GRAY)))));
    }
}
