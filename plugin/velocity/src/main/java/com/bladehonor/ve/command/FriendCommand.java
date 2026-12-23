package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.friend.FriendForms;
import com.bladehonor.ve.friend.FriendManager;
import com.bladehonor.ve.party.PartyManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * /hy（同 /friend）—— 好友系统。
 *
 * <pre>
 *   /hy                    好友界面（基岩版原生表单 / Java 版聊天栏列表）
 *   /hy add &lt;玩家&gt;         发送好友申请
 *   /hy accept &lt;玩家&gt;      同意好友申请
 *   /hy deny &lt;玩家&gt;        拒绝好友申请
 *   /hy list [页码]         好友列表
 *   /hy remove &lt;玩家&gt;      删除好友
 *   /hy msg &lt;玩家&gt; &lt;内容&gt;  好友私聊（也可用 /fmsg）
 *   /hy tp &lt;玩家&gt;          传送到好友所在服务器
 *   /hy settings ...       好友设置（是否接收申请 / 是否允许传送）
 * </pre>
 */
public class FriendCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public FriendCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return true;
    }

    private enum Sub {
        ADD, ACCEPT, DENY, LIST, REMOVE, MSG, TP, SETTINGS, HELP
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        VEConfig cfg = plugin.getConfig();
        if (!(source instanceof Player player)) {
            source.sendMessage(PartyManager.msg(cfg.getMessage("player-only")));
            return;
        }
        String[] args = invocation.arguments();
        if (args.length == 0) {
            if (FriendForms.isBedrock(plugin, player) && FriendForms.openMenu(plugin, player)) {
                return;
            }
            if (cfg.isPafGuiEnabled()) {
                com.bladehonor.ve.gui.PafGui.open(plugin, player);
                return;
            }
            plugin.getFriendManager().list(player, 1);
            showUsage(player);
            return;
        }
        Sub sub = parseSub(args[0]);
        if (sub == null) {
            player.sendMessage(PartyManager.msg(
                    cfg.getMessage("friend-unknown-subcommand", "sub", args[0])));
            showUsage(player);
            return;
        }
        FriendManager friends = plugin.getFriendManager();
        switch (sub) {
            case ADD -> {
                if (args.length < 2) {
                    if (FriendForms.isBedrock(plugin, player)
                            && FriendForms.openAddInput(plugin, player)) {
                        return;
                    }
                    player.sendMessage(PartyManager.msg(cfg.getMessage("friend-add-usage")));
                    return;
                }
                friends.add(player, args[1]);
            }
            case ACCEPT -> {
                if (args.length < 2) {
                    usageHint(player, "/hy accept <玩家>");
                    return;
                }
                friends.accept(player, args[1]);
            }
            case DENY -> {
                if (args.length < 2) {
                    usageHint(player, "/hy deny <玩家>");
                    return;
                }
                friends.deny(player, args[1]);
            }
            case LIST -> {
                if (FriendForms.isBedrock(plugin, player) && FriendForms.openList(plugin, player)) {
                    return;
                }
                int page = args.length >= 2 ? parseInt(args[1], 1) : 1;
                friends.list(player, page);
            }
            case REMOVE -> {
                if (args.length < 2) {
                    usageHint(player, "/hy remove <玩家>");
                    return;
                }
                friends.remove(player, args[1]);
            }
            case MSG -> {
                if (args.length < 3) {
                    if (FriendForms.isBedrock(plugin, player)
                            && FriendForms.openMsgInput(plugin, player)) {
                        return;
                    }
                    player.sendMessage(PartyManager.msg(cfg.getMessage("friend-msg-usage")));
                    return;
                }
                friends.msg(player, args[1], join(args, 2));
            }
            case TP -> {
                if (args.length < 2) {
                    usageHint(player, "/hy tp <玩家>");
                    return;
                }
                friends.teleport(player, args[1]);
            }
            case SETTINGS -> {
                if (args.length < 3) {
                    if (FriendForms.isBedrock(plugin, player)
                            && FriendForms.openSettings(plugin, player)) {
                        return;
                    }
                    friends.settings(player, null, null);
                    return;
                }
                friends.settings(player, normalizeKey(args[1]), args[2]);
            }
            case HELP -> {
                if (FriendForms.isBedrock(plugin, player) && FriendForms.openMenu(plugin, player)) {
                    return;
                }
                showUsage(player);
            }
        }
    }

    private void showUsage(Player player) {
        VEConfig cfg = plugin.getConfig();
        for (String line : cfg.getMessage("friend-usage").split("\\\\n")) {
            player.sendMessage(PartyManager.msg(line));
        }
    }

    private void usageHint(Player player, String usage) {
        player.sendMessage(PartyManager.msg(
                plugin.getConfig().getMessage("friend-usage-hint", "usage", usage)));
    }

    private Sub parseSub(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "add", "a", "invite", "yq", "j" -> Sub.ADD;
            case "accept", "ok", "yes", "y", "agree" -> Sub.ACCEPT;
            case "deny", "no", "reject", "decline", "n" -> Sub.DENY;
            case "list", "l", "ls", "friends", "all" -> Sub.LIST;
            case "remove", "del", "delete", "rm", "d" -> Sub.REMOVE;
            case "msg", "m", "pm", "tell", "chat", "p" -> Sub.MSG;
            case "tp", "t", "jump", "go", "teleport" -> Sub.TP;
            case "settings", "s", "set", "option" -> Sub.SETTINGS;
            case "help", "h", "?" -> Sub.HELP;
            default -> null;
        };
    }

    private String normalizeKey(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "requests", "request", "req", "r", "apply" -> "requests";
            case "teleport", "tp", "t", "jump" -> "teleport";
            default -> raw.toLowerCase(Locale.ROOT);
        };
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            List<String> subs = List.of("add", "accept", "deny", "list", "remove",
                    "msg", "tp", "settings");
            return subs.stream().filter(s -> s.startsWith(prefix)).toList();
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        String prefix = args[1].toLowerCase(Locale.ROOT);
        if (args.length == 2 && List.of("settings", "s", "set", "option").contains(sub)) {
            return filter(List.of("requests", "teleport"), prefix);
        }
        if (args.length == 3 && List.of("settings", "s", "set", "option").contains(sub)) {
            return filter(List.of("on", "off"), prefix);
        }
        return switch (sub) {
            case "add", "a", "invite", "yq", "j" -> onlineNames(invocation, prefix);
            case "remove", "del", "delete", "rm", "d", "tp", "t", "jump", "go", "teleport",
                 "msg", "m", "pm", "tell", "chat", "p" -> friendNames(invocation, prefix);
            default -> List.of();
        };
    }

    private List<String> onlineNames(Invocation invocation, String prefix) {
        UUID self = invocation.source() instanceof Player p ? p.getUniqueId() : null;
        List<String> names = new ArrayList<>();
        for (Player online : plugin.getServer().getAllPlayers()) {
            if (self != null && online.getUniqueId().equals(self)) {
                continue;
            }
            names.add(online.getUsername());
        }
        return filter(names, prefix);
    }

    private List<String> friendNames(Invocation invocation, String prefix) {
        if (!(invocation.source() instanceof Player player)) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (UUID id : plugin.getFriendManager().friendsOf(player.getUniqueId())) {
            names.add(plugin.getFriendManager().nameOf(id));
        }
        return filter(names, prefix);
    }

    private List<String> filter(List<String> options, String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return options;
        }
        return options.stream()
                .filter(o -> o.toLowerCase(Locale.ROOT).startsWith(prefix))
                .toList();
    }

    private static String join(String[] args, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(args[i]);
        }
        return sb.toString();
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
