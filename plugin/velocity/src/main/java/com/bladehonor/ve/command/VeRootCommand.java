package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * /ve（别名 /velocityessentials）根指令：把功能类指令收进二级子指令。
 *
 * <p>不带参数或 {@code help} 时列出所有子指令（按执行者权限过滤）。
 * 子指令本体仍是原来的 Command 实现，这里只做转发，所以权限、行为完全一致。
 */
public class VeRootCommand implements SimpleCommand {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();

    private final VelocityEssentials plugin;
    /** 子指令名 -> 实现与说明（保持注册顺序，help 按此顺序输出） */
    private final Map<String, Entry> subs = new LinkedHashMap<>();

    private record Entry(String description, SimpleCommand command) {
    }

    public VeRootCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 注册一个子指令；名字统一转小写 */
    public void register(String name, String description, SimpleCommand command) {
        subs.put(name.toLowerCase(Locale.ROOT), new Entry(description, command));
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sendHelp(source);
            return;
        }
        Entry entry = subs.get(args[0].toLowerCase(Locale.ROOT));
        if (entry == null) {
            source.sendMessage(msg("&c未知子指令 &f/ve " + args[0] + "&c，输入 &f/ve help&c 查看全部"));
            return;
        }
        Invocation forwarded = new SubInvocation(source, Arrays.copyOfRange(args, 1, args.length));
        if (!entry.command().hasPermission(forwarded)) {
            source.sendMessage(msg("&c你没有执行该命令的权限。"));
            return;
        }
        entry.command().execute(forwarded);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length > 1) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        if (args.length == 0) {
            names.add("help");
        }
        for (Map.Entry<String, Entry> e : subs.entrySet()) {
            if (e.getValue().command().hasPermission(
                    new SubInvocation(invocation.source(), new String[0]))) {
                names.add(e.getKey());
            }
        }
        return names;
    }

    /** 权限过滤后的指令总览 */
    private void sendHelp(CommandSource source) {
        source.sendMessage(msg("&b===== VelocityEssentials 指令 ====="));
        source.sendMessage(msg("&f/pp <玩法>&7 —— 按玩法匹配进入（别名 /match）"));
        source.sendMessage(msg("&f/go <别名>&7 —— 快速进入指定子服"));
        source.sendMessage(msg("&f/party &7(/zd) —— 组队系统，个人设置：&f/pp settings blackroom|br <on|off>"));
        source.sendMessage(msg("&f/hub &7(/lobby) —— 返回大厅；&f/gui &7(/menu) —— 总台"));
        source.sendMessage(msg("&f/report &7(/r /jb) —— 举报；&f/gm1 —— 举报管理台"));
        source.sendMessage(msg("&f/backlogin &7(/bl) —— 小黑屋返回登录服"));
        for (Map.Entry<String, Entry> e : subs.entrySet()) {
            SimpleCommand command = e.getValue().command();
            if (!command.hasPermission(new SubInvocation(source, new String[0]))) {
                continue;
            }
            source.sendMessage(msg("&f/ve " + e.getKey() + "&7 —— " + e.getValue().description()));
        }
        source.sendMessage(msg("&f/ve help&7 —— 显示这份列表"));
    }

    private static Component msg(String legacy) {
        return LEGACY.deserialize(legacy);
    }

    /** 把"/ve 子指令 参数…"适配成子指令自己看到的"/子指令 参数…" */
    private record SubInvocation(CommandSource source, String[] arguments)
            implements SimpleCommand.Invocation {

        @Override
        public String alias() {
            return "ve";
        }
    }
}
