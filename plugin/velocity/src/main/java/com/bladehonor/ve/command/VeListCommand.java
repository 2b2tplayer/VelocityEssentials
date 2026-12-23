package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.form.FormSupport;
import com.bladehonor.ve.form.VeListForms;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * /pplist [玩法名 | /go 别名 | 子服名] —— 【管理员】查看在线玩家分布。
 *
 * <p>参数三种写法都可以：{@code /go} 的别名、config.yml 里的玩法名、Velocity 里注册的子服名；
 * 不填参数则查全服。每一行输出「子服名 (玩法名或 /go 别名) (人数) 玩家…」，
 * 玩家名后面跟着可点击的 {@code [隐身传送]}，点一下即以自己身份执行 {@code /ppvanish <玩家>}。
 *
 * <p>数据来源是 Velocity 的实时连接信息（{@code getPlayersConnected()}），
 * 而不是 ping 快照 —— 所以看到的就是当下真实的分布，没有采样延迟。
 */
public class VeListCommand implements SimpleCommand {

    /** 查询类命令共用权限节点（与 /ppplayer 一致） */
    public static final String PERMISSION = "admin.velocityessentials.list";

    private final VelocityEssentials plugin;

    public VeListCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        // 基岩版管理员：聊天栏点不了链接、也滚不开一长串分布，改走原生表单
        if (source instanceof Player admin && FormSupport.isBedrock(plugin, admin)
                && openBedrockForm(admin, args)) {
            return;
        }

        // 不带参数：全服（所有子服，不管属于哪个玩法）
        if (args.length == 0) {
            Map<String, List<Player>> all = new LinkedHashMap<>();
            for (RegisteredServer server : plugin.getServer().getAllServers()) {
                List<Player> players = new ArrayList<>(server.getPlayersConnected());
                if (!players.isEmpty()) {
                    all.put(server.getServerInfo().getName(), players);
                }
            }
            if (all.isEmpty()) {
                source.sendMessage(Component.text("当前没有任何玩家在线。").color(NamedTextColor.YELLOW));
                return;
            }
            print(source, "全服", all);
            return;
        }

        String input = String.join(" ", args).trim();

        // ① /go 别名 → 单台子服
        String aliasTarget = plugin.getConfig().resolveGoAlias(input);
        if (aliasTarget != null) {
            RegisteredServer server = findServer(aliasTarget);
            if (server == null) {
                source.sendMessage(Component.text("别名「" + input + "」指向的服务器 "
                        + aliasTarget + " 未在 Velocity 中注册。").color(NamedTextColor.RED));
                return;
            }
            printServers(source, "「" + input + "」", List.of(server));
            return;
        }

        // ② 玩法名 → 该玩法的所有池
        VEConfig.Mode mode = plugin.getConfig().getMode(input);
        if (mode != null) {
            List<RegisteredServer> servers = new ArrayList<>();
            for (RegisteredServer server : plugin.getServer().getAllServers()) {
                if (mode.containsServer(server.getServerInfo().getName())) {
                    servers.add(server);
                }
            }
            printServers(source, "玩法「" + plugin.getConfig().canonicalModeName(input) + "」", servers);
            return;
        }

        // ③ Velocity 里注册的子服名
        RegisteredServer server = findServer(input);
        if (server != null) {
            printServers(source, "「" + server.getServerInfo().getName() + "」", List.of(server));
            return;
        }

        source.sendMessage(Component.text("找不到「" + input + "」：既不是玩法名、/go 别名，"
                + "也不是已注册的子服名。").color(NamedTextColor.RED));
        listHelp(source);
    }

    /** 按服务器名查找（大小写不敏感） */
    private RegisteredServer findServer(String name) {
        if (name == null) {
            return null;
        }
        for (RegisteredServer server : plugin.getServer().getAllServers()) {
            if (server.getServerInfo().getName().equalsIgnoreCase(name)) {
                return server;
            }
        }
        return null;
    }

    /** 收集若干服务器上的玩家（只保留有人的） */
    private Map<String, List<Player>> collect(List<RegisteredServer> servers) {
        Map<String, List<Player>> byServer = new LinkedHashMap<>();
        for (RegisteredServer server : servers) {
            List<Player> players = new ArrayList<>(server.getPlayersConnected());
            if (!players.isEmpty()) {
                byServer.put(server.getServerInfo().getName(), players);
            }
        }
        return byServer;
    }

    private void printServers(CommandSource source, String title, List<RegisteredServer> servers) {
        Map<String, List<Player>> byServer = collect(servers);
        if (byServer.isEmpty()) {
            source.sendMessage(Component.text(title + " 当前没有玩家在线。").color(NamedTextColor.YELLOW));
            return;
        }
        print(source, title, byServer);
    }

    /** 统一输出：子服名 (玩法名或 /go 别名) (人数) 玩家… */
    private void print(CommandSource source, String title, Map<String, List<Player>> byServer) {
        int total = 0;
        for (List<Player> players : byServer.values()) {
            total += players.size();
        }
        source.sendMessage(Component.text(title + " 当前 ").color(NamedTextColor.GOLD)
                .append(Component.text(total + " 人").color(NamedTextColor.YELLOW))
                .append(Component.text("，分布于 " + byServer.size() + " 台服务器：").color(NamedTextColor.GOLD)));

        for (Map.Entry<String, List<Player>> entry : byServer.entrySet()) {
            Component line = Component.text("  " + entry.getKey()).color(NamedTextColor.AQUA);
            String label = labelOf(entry.getKey());
            if (label != null) {
                line = line.append(Component.text(" (" + label + ")").color(NamedTextColor.DARK_AQUA));
            }
            line = line.append(Component.text(" " + entry.getValue().size() + "人 ")
                    .color(NamedTextColor.GRAY));
            for (Player player : entry.getValue()) {
                line = line.append(Component.text(player.getUsername()).color(NamedTextColor.YELLOW))
                        .append(Component.text(" "))
                        .append(VeTeleportCommand.teleportLink(player.getUsername()))
                        .append(Component.text("  "));
            }
            source.sendMessage(line);
        }
    }

    /** 服务器对应的玩法名，没有玩法则退回 /go 别名；都没有返回 null */
    private String labelOf(String serverName) {
        String mode = plugin.getConfig().modeNameOfServer(serverName);
        if (mode != null) {
            return mode;
        }
        return plugin.getConfig().aliasOfServer(serverName);
    }

    /**
     * 基岩版分支：把同样的查询结果做成原生表单。
     *
     * @return true = 表单已弹出（调用方不要再走聊天栏输出）；
     *         false = 表单发不出去（代理没装 Floodgate / 玩法名不存在），退回聊天栏输出
     */
    private boolean openBedrockForm(Player admin, String[] args) {
        if (args.length == 0) {
            return VeListForms.openModes(plugin, admin);
        }
        String input = String.join(" ", args).trim();
        if (plugin.getConfig().getMode(input) == null) {
            return false;
        }
        return VeListForms.openMode(plugin, admin, input);
    }

    /** 参数找不到时给出可用写法 */
    private void listHelp(CommandSource source) {
        var modeNames = plugin.getConfig().getModeNames();
        if (!modeNames.isEmpty()) {
            source.sendMessage(Component.text("可用玩法：" + String.join("、", modeNames))
                    .color(NamedTextColor.GRAY));
        }
        var aliases = plugin.getConfig().getGoServers().keySet();
        if (!aliases.isEmpty()) {
            source.sendMessage(Component.text("可用 /go 别名：" + String.join("、", aliases))
                    .color(NamedTextColor.GRAY));
        }
    }
}
