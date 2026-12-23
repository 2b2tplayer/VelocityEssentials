package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.SimpleCommand;

/**
 * /ve hwid reset &lt;玩家&gt; —— 撤销该玩家的设备信息采集同意，下次进大厅重新弹窗。
 *
 * <p>与原来的 {@code /pp hwid reset} 行为完全一致（共用同一套实现与权限节点
 * {@code admin.velocityessentials.hwid}），只是迁到 /ve 根指令下并移除 /pp 入口。
 */
public class VeHwidCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public VeHwidCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(VeCommand.HWID_PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        plugin.getVeCommand().hwid(invocation.source(), invocation.arguments());
    }
}
