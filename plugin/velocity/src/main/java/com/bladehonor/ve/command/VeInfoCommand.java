package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/**
 * {@code /ve info} —— 显示插件版本与作者。
 */
public class VeInfoCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public VeInfoCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String version = plugin.getServer().getPluginManager()
                .getPlugin("velocityessentials")
                .flatMap(container -> container.getDescription().getVersion())
                .orElse("1.0.0");
        source.sendMessage(msg("§6======== VelocityEssentials ========"));
        source.sendMessage(msg("§7插件版本：§f" + version));
        source.sendMessage(msg("§7作者：§f2b2t_player"));
        if (plugin.getToolbox() != null) {
            plugin.getToolbox().showStatus(source, false);
        }
        source.sendMessage(msg("§6-----------------------------------"));
    }

    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
