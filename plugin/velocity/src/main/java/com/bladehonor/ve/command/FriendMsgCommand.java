package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * /fmsg（同 /msg）—— 好友私聊快捷指令。
 *
 * <p>等价于 {@code /hy msg &lt;玩家&gt; &lt;内容&gt;}，只允许发给好友（与 PartyAndFriends 一致）。
 */
public class FriendMsgCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public FriendMsgCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return true;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            source.sendMessage(com.bladehonor.ve.party.PartyManager.msg(
                    plugin.getConfig().getMessage("player-only")));
            return;
        }
        String[] args = invocation.arguments();
        if (args.length < 2) {
            player.sendMessage(com.bladehonor.ve.party.PartyManager.msg(
                    plugin.getConfig().getMessage("friend-msg-usage")));
            return;
        }
        StringBuilder text = new StringBuilder();
        for (int i = 1; i < args.length; i++) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(args[i]);
        }
        plugin.getFriendManager().msg(player, args[0], text.toString());
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (!(invocation.source() instanceof Player player)) {
            return List.of();
        }
        String[] args = invocation.arguments();
        if (args.length > 2) {
            return List.of();
        }
        String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
        List<String> names = new ArrayList<>();
        for (UUID id : plugin.getFriendManager().friendsOf(player.getUniqueId())) {
            String name = plugin.getFriendManager().nameOf(id);
            if (prefix.isEmpty() || name.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                names.add(name);
            }
        }
        return names;
    }
}
