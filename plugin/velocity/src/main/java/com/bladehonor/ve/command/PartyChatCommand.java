package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.party.PartyManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.util.List;

/**
 * /partychat（别名 /pc）—— 向自己的队伍发一条消息，等价于 {@code /zd p &lt;内容&gt;}。
 */
public class PartyChatCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public PartyChatCommand(VelocityEssentials plugin) {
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
                    plugin.getConfig().getMessage("party-chat-usage")));
            return;
        }
        StringBuilder text = new StringBuilder();
        for (String arg : args) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(arg);
        }
        plugin.getPartyManager().chat(player, text.toString());
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        return List.of();
    }
}
