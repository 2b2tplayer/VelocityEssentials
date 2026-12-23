package io.github.polang233.velocitytoolbox.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import io.github.polang233.velocitytoolbox.VelocityToolboxPlugin;

import java.util.List;
import java.util.Locale;

/**
 * 把 VelocityToolbox 的模块挂到 {@code /ve} 下的适配器。
 *
 * <p>例如 {@code /ve pack list} 实际执行 Toolbox 内部的 {@code vtoolbox pack list}。
 * 权限仍沿用 Toolbox 的节点（{@code velocitytoolbox.admin} /
 * {@code velocitytoolbox.command[.模块[.动作]]}），与并入前一致。
 */
public final class VeToolboxSubCommand implements SimpleCommand {

    private final VelocityToolboxPlugin toolbox;
    private final String module;

    public VeToolboxSubCommand(VelocityToolboxPlugin toolbox, String module) {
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
        return source.hasPermission("velocitytoolbox.admin")
                || source.hasPermission("velocitytoolbox.command");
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
