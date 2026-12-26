package com.bladehonor.ve.tools.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.bladehonor.ve.tools.VeTools;

import java.util.List;
import java.util.Locale;

/**
 * 把 VE 工具模块挂到 {@code /ve} 下的适配器。
 *
 * <p>例如 {@code /ve pack list} 实际执行 VE 内部命令 {@code ve pack list}。
 * 权限节点统一为 VE 的节点（{@code ve.admin} /
 * {@code ve.command[.模块[.动作]]}），与并入前一致。
 */
public final class VeToolsSubCommand implements SimpleCommand {

    private final VeTools toolbox;
    private final String module;

    public VeToolsSubCommand(VeTools toolbox, String module) {
        this.toolbox = toolbox;
        this.module = module;
    }

    @Override
    public void execute(Invocation invocation) {
        toolbox.execute(invocation.source(), module, invocation.arguments());
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        CommandSource source = invocation.source();
        return source.hasPermission("ve.admin")
                || source.hasPermission("ve.command");
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (invocation.arguments().length > 1) {
            return List.of();
        }
        String prefix = invocation.arguments().length == 0
                ? "" : invocation.arguments()[0].toLowerCase(Locale.ROOT);
        List<String> options = switch (module) {
            case "pack" -> List.of("list", "check", "status", "resend", "remove");
            case "plugin" -> List.of("list", "inspect", "load", "unload", "reload");
            case "server" -> List.of("hosts");
            default -> List.of();
        };
        return options.stream().filter(o -> o.startsWith(prefix)).toList();
    }
}
