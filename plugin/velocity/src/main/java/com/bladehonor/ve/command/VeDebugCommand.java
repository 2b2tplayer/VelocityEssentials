package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.SimpleCommand;

/**
 * /ve debug —— 管理员调试：子服缓存快照 / 手动 ping 刷新 / 玩家环境快照。
 *
 * <p>与原来的 {@code /pp debug} 行为完全一致（共用同一套实现与权限节点
 * {@code admin.velocityessentials.debug}），只是迁到 /ve 根指令下并移除 /pp 入口。
 */
public class VeDebugCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public VeDebugCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(VeCommand.DEBUG_PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        plugin.getVeCommand().debug(invocation.source(), invocation.arguments());
    }
}
