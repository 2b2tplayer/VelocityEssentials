package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * /go &lt;别名&gt; 快速传送到指定服务器。
 * 别名和 Velocity 服务器名的映射在 servers.yml 的 go-servers 节配置。
 *
 * <p><b>只接受 go-servers 里配置过的别名</b>。不会把参数当成 Velocity 服务器名直接连，
 * 也不会当成玩法名转交 {@code /pp} 匹配 —— 想用 /go 跳一台服，必须先在配置里给它起个别名。
 * 好处是玩家无法靠 {@code /go survival-2} 之类猜出来的服名绕过玩法匹配（人数均衡、黑屋池），
 * 管理员也能随时禁用某台服的直达入口（删掉别名即可）。
 *
 * <p>别名可以标记为黑屋 go（写法：{@code 别名: "服务器名, true"}）：
 * <ul>
 *   <li>普通 go：仅允许当前不在黑屋匹配状态的玩家使用；黑屋状态玩家使用会直接提示不可用/已满。</li>
 *   <li>黑屋 go：所有人可进（包括正常玩家和黑屋匹配状态玩家）。</li>
 * </ul>
 *
 * <p>与 /pp（按玩法匹配）不同，配好别名时 /go 是直接传送，不做人数均衡。
 * /go 发起的跨服会加入 allowTransfer 白名单，被 ServerGuardListener 放行。
 */
public class GoCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public GoCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();

        if (!(source instanceof Player player)) {
            source.sendMessage(msg("§b澜屿»§c该命令只能由玩家使用。"));
            return;
        }

        executeFor(player, String.join(" ", invocation.arguments()).trim());
    }

    /**
     * 以玩家身份执行一次 /go（供命令本身与大厅 Paper 桥接的转发路径共用）。
     *
     * @param alias 完整别名（多词别名已用空格拼接）；空字符串表示列出全部别名
     */
    public void executeFor(Player player, String alias) {
        VEConfig cfg = plugin.getConfig();
        // 无参数：列出全部可用别名
        if (alias == null || alias.isBlank()) {
            listAliases(player);
            return;
        }

        String targetName = cfg.resolveGoAlias(alias);

        // 只认真配置过的别名：不会回退到「Velocity 注册服务器名直接连」或「玩法名转匹配」，
        // 否则任何子服都能靠 /go <服务器名> 绕过别名管理和玩法匹配的池限制
        if (targetName == null) {
            // 具体排查信息（别名表）只写控制台，玩家侧不暴露 go-servers
            plugin.getLogger().warn("玩家 {} 执行 /go {} 失败：go-servers 里没有这个别名（现有别名 {}）",
                    player.getUsername(), alias, cfg.getGoServers().keySet());
            player.sendMessage(msg("§b澜屿»§c未知的传送目标：§f" + alias
                    + "§c。输入 §f/go §c可查看全部可用别名。"));
            return;
        }

        boolean blackroomAlias = cfg.isGoBlackroom(alias);
        // 普通 go：黑屋匹配状态玩家不可加入，直接按不可用/已满提示
        if (!blackroomAlias && isBlackroomState(player)) {
            plugin.getLogger().info("玩家 {} 当前处于黑屋匹配状态，普通 /go {} 不可用",
                    player.getUsername(), alias);
            failGo(player, alias);
            return;
        }

        Optional<RegisteredServer> target = plugin.getServer().getServer(targetName);
        if (target.isEmpty()) {
            plugin.getLogger().warn("玩家 {} 执行 /go {} 失败：目标服务器 {} 未在 velocity.toml 注册",
                    player.getUsername(), alias, targetName);
            failGo(player, alias);
            return;
        }

        final String resolved = targetName;

        // 聊天栏提示：✔ 绿色、文字白色、别名黄色（标题停留短，聊天栏再提示一次）
        player.sendMessage(msg("§a✔§f正在发送到 §e" + alias + "§f......"));

        // 标记跨服白名单，让 ServerGuardListener 放行本次连接
        UUID uuid = player.getUniqueId();
        plugin.getMatchManager().markAllowTransfer(uuid);
        plugin.getLogger().info("玩家 {} 执行 /go {} → {}（由 {} 发起，类型={}）",
                player.getUsername(), alias, resolved,
                player.getCurrentServer().isPresent()
                        ? player.getCurrentServer().get().getServerInfo().getName()
                        : "代理",
                blackroomAlias ? "黑屋go" : "普通go");

        // 传送前的标题提示：让玩家知道正在被送往哪里（连接过程本身在客户端是无反馈的）。
        // 这里显示玩家输入的别名（而非解析后的真实服名），玩家看到的名字和他输入的一致才不会困惑。
        player.showTitle(Title.title(
                msg(cfg.getMessage("go-sending-title", "server", alias)),
                msg(cfg.getMessage("go-sending-subtitle"))));

        player.createConnectionRequest(target.get()).connectWithIndication()
                .whenComplete((ok, error) -> {
                    plugin.getMatchManager().unmarkAllowTransfer(uuid);
                    if (error != null || !Boolean.TRUE.equals(ok)) {
                        failGo(player, alias);
                        plugin.getLogger().warn("玩家 {} 执行 /go {} → {} 传送失败：{}",
                                player.getUsername(), alias, resolved,
                                error == null ? "服务端拒绝（可能已满）" : String.valueOf(error));
                    }
                });
    }

    /** 玩家当前是否处于黑屋匹配状态（个人设置 / 系统强制 / 当前位于专属黑屋服） */
    private boolean isBlackroomState(Player player) {
        UUID uuid = player.getUniqueId();
        if (Boolean.TRUE.equals(plugin.getPlayerSettings().getBlackroom(uuid))) {
            return true;
        }
        var hwidManager = plugin.getHwidManager();
        if (hwidManager != null
                && (hwidManager.isBlackroomForced(uuid) || hwidManager.isRestricted(player))) {
            return true;
        }
        return isInBlackroomServer(player);
    }

    /** 当前是否在专属黑屋服里（在黑屋池且不在正常池的服务器） */
    private boolean isInBlackroomServer(Player player) {
        String serverName = player.getCurrentServer()
                .map(connection -> connection.getServerInfo().getName())
                .orElse(null);
        if (serverName == null) {
            return false;
        }
        VEConfig cfg = plugin.getConfig();
        String modeName = cfg.modeNameOfServer(serverName);
        if (modeName == null) {
            return false;
        }
        VEConfig.Mode mode = cfg.getMode(modeName);
        if (mode == null) {
            return false;
        }
        boolean inBlackPool = mode.getJavaBlackServers().containsKey(serverName)
                || mode.getBedrockBlackServers().containsKey(serverName);
        if (!inBlackPool) {
            return false;
        }
        boolean inNormalPool = mode.getJavaServers().containsKey(serverName)
                || mode.getBedrockServers().containsKey(serverName);
        return !inNormalPool;
    }

    /** 发送失败：聊天栏 + 标题同步改为“发送失败 / 房间已满或不可用” */
    private void failGo(Player player, String alias) {
        VEConfig cfg = plugin.getConfig();
        player.sendMessage(msg(failLine(alias)));
        String title = cfg.getMessage("go-failed-title");
        if ("go-failed-title".equals(title)) {
            title = "§c发送失败";
        }
        String subtitle = cfg.getMessage("go-failed-subtitle");
        if ("go-failed-subtitle".equals(subtitle)) {
            subtitle = "§7房间已满或不可用";
        }
        player.showTitle(Title.title(
                msg(title),
                msg(subtitle),
                Title.Times.times(
                        Duration.ofMillis(cfg.getTitleFadeIn()),
                        Duration.ofMillis(cfg.getTitleStay()),
                        Duration.ofMillis(cfg.getTitleFadeOut()))));
    }

    /** 聊天栏失败提示：✖ 深红色、文字浅红色、别名黄色（省略号保留） */
    private String failLine(String alias) {
        return "§4✖§c" + alias + " 房间已满或不可用，请稍后再试......";
    }

    private void listAliases(Player player) {
        var cfg = plugin.getConfig();
        var aliases = cfg.getGoServers();
        if (aliases.isEmpty()) {
            player.sendMessage(msg("§b澜屿»§e/go §c未配置任何别名（servers.yml 的 go-servers 节为空）"));
            return;
        }
        StringBuilder sb = new StringBuilder("§a可用的 /go 别名：§f\n");
        for (var entry : aliases.entrySet()) {
            sb.append("  §e").append(entry.getKey())
                    .append(cfg.isGoBlackroom(entry.getKey()) ? " §c[黑屋]" : "")
                    .append(" §7→ §f").append(entry.getValue()).append('\n');
        }
        player.sendMessage(msg(sb.toString().trim()));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        String prefix = args.length > 0 ? args[0].toLowerCase() : "";
        return plugin.getConfig().getGoServers().keySet().stream()
                .filter(s -> s.toLowerCase().startsWith(prefix))
                .toList();
    }

    private net.kyori.adventure.text.Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
