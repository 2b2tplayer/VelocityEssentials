package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.party.PartyManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.util.List;

/**
 * /reply（别名 /r）—— 回复最近一个和你私聊的好友。
 */
public class FriendReplyCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public FriendReplyCommand(VelocityEssentials plugin) {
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
            source.sendMessage(PartyManager.msg(plugin.getConfig().getMessage("player-only")));
            return;
        }
        String[] args = invocation.arguments();
        if (args.length == 0) {
            player.sendMessage(PartyManager.msg(
                    plugin.getConfig().getMessage("friend-reply-usage")));
            return;
        }
        StringBuilder text = new StringBuilder();
        for (String arg : args) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(arg);
        }
        plugin.getFriendManager().reply(player, text.toString());
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        return List.of();
    }
}
