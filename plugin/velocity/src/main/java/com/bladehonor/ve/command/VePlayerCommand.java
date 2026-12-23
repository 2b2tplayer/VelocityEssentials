package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.form.FormSupport;
import com.bladehonor.ve.form.VeListForms;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

/**
 * /ppplayer &lt;玩家名&gt; —— 【管理员】查询该玩家当前在哪台服务器（Velocity 注册的名字）。
 *
 * <p>输出里带上该服务器所属的玩法，并附一个可点击的 {@code [隐身传送]}，
 * 点击即以自己身份执行 {@code /pptp <玩家名>}，隐身后落到该玩家所在的服务器与世界。
 *
 * <p>注意：Velocity 层只能知道"在哪台服务器"，<b>拿不到玩家在哪个世界</b> ——
 * 世界与坐标要等子服的 PPBridge 处理隐身传送时才解析出来。
 */
public class VePlayerCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public VePlayerCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        // 与 /pplist 共用查询权限
        return invocation.source().hasPermission(VeListCommand.PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        if (args.length == 0) {
            source.sendMessage(Component.text("用法：/ppplayer <玩家名>").color(NamedTextColor.RED));
            return;
        }

        String name = String.join(" ", args).trim();
        Player target = plugin.getServer().getPlayer(name).orElse(null);
        if (target == null) {
            source.sendMessage(Component.text("玩家「" + name + "」不在线。").color(NamedTextColor.RED));
            return;
        }

        String serverName = target.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName())
                .orElse(null);
        if (serverName == null) {
            source.sendMessage(Component.text("玩家「" + target.getUsername() + "」尚未连接到任何服务器。")
                    .color(NamedTextColor.YELLOW));
            return;
        }

        String modeName = plugin.getConfig().modeNameOfServer(serverName);

        // 基岩版管理员：同样的结论做成原生表单，一个按钮就能隐身传送过去
        // （Java 版一律保持下面的聊天栏输出，一个字都不改）
        if (source instanceof Player admin && FormSupport.isBedrock(plugin, admin)
                && VeListForms.openPlayer(plugin, admin, target.getUsername(), serverName, modeName)) {
            return;
        }

        Component line = Component.text("玩家 ").color(NamedTextColor.GOLD)
                .append(Component.text(target.getUsername()).color(NamedTextColor.YELLOW))
                .append(Component.text(" 当前在服务器 ").color(NamedTextColor.GOLD))
                .append(Component.text(serverName).color(NamedTextColor.AQUA));
        if (modeName != null) {
            line = line.append(Component.text("（玩法：" + modeName + "）").color(NamedTextColor.GRAY));
        }
        source.sendMessage(line.append(Component.text(" "))
                .append(VeTeleportCommand.teleportLink(target.getUsername())));
    }
}
