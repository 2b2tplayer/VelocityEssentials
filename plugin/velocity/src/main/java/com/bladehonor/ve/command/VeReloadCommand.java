package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.SimpleCommand;

/**
 * /ve reload —— 重载 config.yml、messages_xx.yml、scan.yml、title.yml。
 *
 * <p>与 {@code /pp reload} 完全等价（共用同一套重载逻辑与权限节点
 * {@code admin.velocityessentials.reload}），只是收进 /ve 根指令下。
 */
public class VeReloadCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public VeReloadCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(VeCommand.RELOAD_PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        plugin.getVeCommand().reload(invocation.source());
    }
}
