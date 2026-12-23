package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.maintenance.MaintenanceManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.List;

/**
 * /maintenance —— 维护模式开关与白名单管理。
 *
 * <pre>
 * /maintenance on            开启维护：MOTD 换维护文案，只有白名单玩家能进
 * /maintenance off           关闭维护
 * /maintenance status        查看当前状态与白名单
 * /maintenance add &lt;玩家&gt;    加入白名单（可一次写多个名字）
 * /maintenance remove &lt;玩家&gt; 移出白名单
 * /maintenance list          列出白名单
 * </pre>
 *
 * <p>状态与白名单写在 {@code plugins/VelocityEssentials/maintenance.yml}，重启后保持；
 * 不受 {@code /pp reload} 影响。
 */
public class MaintenanceCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public MaintenanceCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();
        MaintenanceManager manager = plugin.getMaintenanceManager();
        if (manager == null) {
            source.sendMessage(msg("&c维护模块未初始化。"));
            return;
        }
        if (args.length == 0) {
            sendUsage(source);
            return;
        }

        String action = args[0].toLowerCase();
        switch (action) {
            case "on" -> {
                if (manager.isEnabled()) {
                    source.sendMessage(msg("&e维护模式已经是开启状态。"));
                    return;
                }
                manager.setEnabled(true);
                plugin.getLogger().info("维护模式已开启（操作者：{}）", source);
                source.sendMessage(msg("&a维护模式已开启§7：MOTD 已切换为维护文案，只有白名单玩家可以进入。"));
            }
            case "off" -> {
                if (!manager.isEnabled()) {
                    source.sendMessage(msg("&e维护模式已经是关闭状态。"));
                    return;
                }
                manager.setEnabled(false);
                plugin.getLogger().info("维护模式已关闭（操作者：{}）", source);
                source.sendMessage(msg("&a维护模式已关闭§7：MOTD 恢复正常，所有玩家可以进入。"));
            }
            case "status" -> {
                source.sendMessage(msg("&b维护模式§7："
                        + (manager.isEnabled() ? "&a已开启" : "&c已关闭")));
                source.sendMessage(msg("&b白名单&7（" + manager.names().size() + " 人）：&f"
                        + String.join("&7, &f", manager.names())));
            }
            case "list" -> {
                List<String> names = manager.names();
                if (names.isEmpty()) {
                    source.sendMessage(msg("&7白名单为空。"));
                    return;
                }
                source.sendMessage(msg("&b白名单&7（" + names.size() + " 人）："));
                for (String name : names) {
                    source.sendMessage(msg("&7- &f" + name));
                }
            }
            case "add" -> {
                if (args.length < 2) {
                    source.sendMessage(msg("&c用法：/maintenance add <玩家名> [玩家名...]"));
                    return;
                }
                int added = 0;
                for (int i = 1; i < args.length; i++) {
                    if (manager.add(args[i])) {
                        added++;
                    } else {
                        source.sendMessage(msg("&e" + args[i] + " 已经在白名单里。"));
                    }
                }
                if (added > 0) {
                    plugin.getLogger().info("维护白名单新增 {} 人（操作者：{}）", added, source);
                    source.sendMessage(msg("&a已加入白名单 §f" + added + " &a人。"));
                }
            }
            case "remove", "del" -> {
                if (args.length < 2) {
                    source.sendMessage(msg("&c用法：/maintenance remove <玩家名> [玩家名...]"));
                    return;
                }
                int removed = 0;
                for (int i = 1; i < args.length; i++) {
                    if (manager.remove(args[i])) {
                        removed++;
                    } else {
                        source.sendMessage(msg("&e" + args[i] + " 不在白名单里。"));
                    }
                }
                if (removed > 0) {
                    plugin.getLogger().info("维护白名单移除 {} 人（操作者：{}）", removed, source);
                    source.sendMessage(msg("&a已移出白名单 §f" + removed + " &a人。"));
                }
            }
            default -> sendUsage(source);
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase() : "";
            return List.of("on", "off", "status", "list", "add", "remove").stream()
                    .filter(s -> s.startsWith(prefix))
                    .toList();
        }
        if (args[0].equalsIgnoreCase("remove") || args[0].equalsIgnoreCase("del")) {
            String prefix = args[args.length - 1].toLowerCase();
            MaintenanceManager manager = plugin.getMaintenanceManager();
            if (manager == null) {
                return List.of();
            }
            return manager.names().stream()
                    .filter(n -> n.toLowerCase().startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission("admin.velocityessentials.maintenance");
    }

    private void sendUsage(CommandSource source) {
        source.sendMessage(msg("&b/maintenance on§7 —— 开启维护（只有白名单能进）"));
        source.sendMessage(msg("&b/maintenance off§7 —— 关闭维护"));
        source.sendMessage(msg("&b/maintenance status§7 —— 查看状态与白名单"));
        source.sendMessage(msg("&b/maintenance add|remove <玩家>§7 —— 管理白名单"));
    }

    private static Component msg(String text) {
        return LegacyComponentSerializer.legacySection().deserialize(text.replace('&', '§'));
    }
}
