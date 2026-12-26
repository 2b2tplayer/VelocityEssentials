package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * /pp &lt;玩法&gt;              匹配；不带参数时列出全部可用玩法
 * /pp settings [k|blackroom|br] on|off  个人匹配设置（跨服匹配池 / 只进黑屋池）
 * /pp i [玩家]              查看本人（管理员可查他人）当前是黑屋还是正常
 *
 * <p>管理员子命令（reload / debug / hwid）已迁移到 /ve 根指令下，/pp 不再处理。
 */
public class VeCommand implements SimpleCommand {

    public static final String HWID_PERMISSION = "admin.velocityessentials.hwid";

    private final VelocityEssentials plugin;

    public VeCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        // 所有玩家都可用 /pp
        return true;
    }

    @Override
    public void execute(Invocation invocation) {
        dispatch(invocation.source(), invocation.arguments());
    }

    /**
     * 统一分发入口：代理命令本体（{@link #execute}）与大厅 Paper 桥接转发（{@code ve:match} 通道）
     * 共用这一份逻辑，保证两条路径的子命令行为完全一致
     * （settings / debug / reload / 无参数列玩法 / 按玩法匹配）。
     *
     * @param args 已按空白拆分好的参数；长度为 0 表示无参数
     */
    public void dispatch(CommandSource source, String[] args) {
        VEConfig cfg = plugin.getConfig();

        // /pp help 全部命令总览
        if (args.length > 0 && args[0].equalsIgnoreCase("help")) {
            sendHelp(source, cfg);
            return;
        }

        // /pp settings [k|blackroom|br] [on|off] 个人匹配设置
        if (args.length > 0 && args[0].equalsIgnoreCase("settings")) {
            handleSettings(source, cfg, args);
            return;
        }

        // /pp i [玩家] 查看当前是黑屋还是正常（查他人需要管理员权限）
        if (args.length > 0 && (args[0].equalsIgnoreCase("i") || args[0].equalsIgnoreCase("info"))) {
            handleStatus(source, cfg, args);
            return;
        }

        if (!(source instanceof Player player)) {
            source.sendMessage(msg(cfg.getMessage("player-only")));
            return;
        }

        if (args.length == 0) {
            source.sendMessage(msg(cfg.getMessage("mode-list",
                    "modes", String.join("、", cfg.getModeNames()))));
            return;
        }

        // /pp <玩法> blackroom|br：只匹配该玩法的黑屋池
        boolean forceBlackroom = false;
        if (args.length >= 2) {
            String tail = args[args.length - 1].toLowerCase(Locale.ROOT);
            if (tail.equals("blackroom") || tail.equals("br")) {
                forceBlackroom = true;
                args = java.util.Arrays.copyOf(args, args.length - 1);
            }
        }
        plugin.getMatchManager().requestMatch(player, String.join(" ", args).trim(), forceBlackroom);
    }

    private void handleSettings(CommandSource source, VEConfig cfg, String[] args) {
        // 个人设置，需要玩家身份
        if (!(source instanceof Player player)) {
            source.sendMessage(msg(cfg.getMessage("settings-player-only")));
            return;
        }

        // /pp settings ：显示用法与本人各项设置的当前状态（下方给可点击的开关，点一下直接设置）
        if (args.length == 1) {
            source.sendMessage(msg(cfg.getMessage("settings-usage")));
            source.sendMessage(msg(kStatus(cfg, player)));
            source.sendMessage(msg(blackroomStatus(cfg, player)));
            sendToggleHint(source, "跨服匹配池", "k");
            sendToggleHint(source, "黑屋匹配", "blackroom");
            return;
        }

        String key = args[1].toLowerCase(Locale.ROOT);
        boolean isK = key.equals("k");
        boolean isBlackroom = key.equals("blackroom") || key.equals("br");   // br = blackroom 简写
        if (!isK && !isBlackroom) {
            source.sendMessage(msg(cfg.getMessage("settings-unknown-key", "key", args[1])));
            return;
        }

        // 只写了设置项名：显示该项当前状态（同样给可点击开关）
        if (args.length == 2) {
            source.sendMessage(msg(isK ? kStatus(cfg, player) : blackroomStatus(cfg, player)));
            sendToggleHint(source, isK ? "跨服匹配池" : "黑屋匹配", isK ? "k" : "blackroom");
            return;
        }

        // /pp settings <k|blackroom> on|off
        Boolean target = parseToggle(args[2]);
        if (target == null) {
            source.sendMessage(msg(cfg.getMessage(isK
                    ? "settings-k-usage" : "settings-blackroom-usage")));
            sendToggleHint(source, isK ? "跨服匹配池" : "黑屋匹配", isK ? "k" : "blackroom");
            return;
        }

        if (isK) {
            plugin.getPlayerSettings().set(player.getUniqueId(), target);
            source.sendMessage(msg(cfg.getMessage(target ? "settings-k-on" : "settings-k-off")));
        } else {
            plugin.getPlayerSettings().setBlackroom(player.getUniqueId(), target);
            source.sendMessage(msg(cfg.getMessage(target
                    ? "settings-blackroom-on" : "settings-blackroom-off")));
        }
    }

    /**
     * /pp i [玩家]：查看当前是黑屋还是正常匹配。
     *
     * <p>不带玩家名时只能查本人；带玩家名需要 {@link #DEBUG_PERMISSION}。
     * 离线玩家按已存记录判断（系统强制黑屋只保存在内存，离线必然显示为正常）。
     */
    private void handleStatus(CommandSource source, VEConfig cfg, String[] args) {
        if (args.length == 1) {
            if (!(source instanceof Player player)) {
                source.sendMessage(msg(cfg.getMessage("player-only")));
                return;
            }
            sendStatus(source, cfg, player.getUsername(), player.getUniqueId(), true, player);
            return;
        }

        if (!source.hasPermission(DEBUG_PERMISSION)) {
            source.sendMessage(msg(cfg.getMessage("pp-state-no-permission",
                    "permission", DEBUG_PERMISSION)));
            return;
        }

        String targetName = args[1];
        Player online = plugin.getServer().getPlayer(targetName).orElse(null);
        UUID uuid = online != null ? online.getUniqueId() : resolveUuid(targetName);
        if (uuid == null) {
            source.sendMessage(msg(cfg.getMessage("pp-state-unknown-player", "player", targetName)));
            return;
        }
        sendStatus(source, cfg, online != null ? online.getUsername() : targetName,
                uuid, false, online);
    }

    /** 离线玩家名 → UUID（在线优先，其次 HWID 绑定 / 采集同意记录） */
    private UUID resolveUuid(String name) {
        var manager = plugin.getHwidManager();
        return manager == null ? null : manager.resolveUuidByName(name);
    }

    private void sendStatus(CommandSource source, VEConfig cfg, String name, UUID uuid,
                            boolean self, Player onlinePlayer) {
        boolean personal = Boolean.TRUE.equals(plugin.getPlayerSettings().getBlackroom(uuid));
        boolean forced = plugin.getHwidManager() != null
                && plugin.getHwidManager().isBlackroomForced(uuid);
        // 人已经在黑屋服里，即使个人设置是正常，也算此刻在黑屋
        boolean inBlackroomServer = isInBlackroomServer(onlinePlayer);
        List<String> reasons = new ArrayList<>(3);
        if (personal) {
            reasons.add(cfg.getMessage("pp-state-reason-personal"));
        }
        if (forced) {
            reasons.add(cfg.getMessage("pp-state-reason-forced"));
        }
        if (inBlackroomServer) {
            reasons.add(cfg.getMessage("pp-state-reason-server"));
        }
        boolean blackroom = !reasons.isEmpty();
        String reason = String.join(" + ", reasons);
        String key;
        if (self) {
            key = blackroom ? "pp-state-self-blackroom" : "pp-state-self-normal";
        } else {
            key = blackroom ? "pp-state-target-blackroom" : "pp-state-target-normal";
        }
        source.sendMessage(msg(blackroom
                ? cfg.getMessage(key, "player", name, "reason", reason)
                : cfg.getMessage(key, "player", name)));
        if (onlinePlayer == null) {
            source.sendMessage(msg(cfg.getMessage("pp-state-offline-note")));
        }
    }

    /**
     * 玩家当前是否在黑屋服里。
     *
     * <p>只认"专属黑屋服"（在黑屋池、但不在正常池）。有些玩法把黑屋服和正常服配成同一组
     * （例如搭路练习 / 无规则），这种共享服无法只按服务器名判断，仍以个人设置 / 系统强制为准。
     */
    private boolean isInBlackroomServer(Player player) {
        if (player == null) {
            return false;
        }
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

    /**
     * 发送"可点击直接设置"的开关行：玩家不用记参数写法，点一下就以自己身份执行对应命令。
     *
     * @param label 显示名，如"跨服匹配池"
     * @param key   设置项名，如 {@code k} / {@code blackroom}
     */
    private void sendToggleHint(CommandSource source, String label, String key) {
        String base = "/pp settings " + key;
        source.sendMessage(Component.text(label + "：").color(NamedTextColor.YELLOW)
                .append(Component.text("[ 开启 ]").color(NamedTextColor.GREEN)
                        .clickEvent(ClickEvent.runCommand(base + " on"))
                        .hoverEvent(HoverEvent.showText(
                                Component.text("点击执行 " + base + " on"))))
                .append(Component.text("   ").color(NamedTextColor.GRAY))
                .append(Component.text("[ 关闭 ]").color(NamedTextColor.RED)
                        .clickEvent(ClickEvent.runCommand(base + " off"))
                        .hoverEvent(HoverEvent.showText(
                                Component.text("点击执行 " + base + " off")))));
    }

    /** 黑屋匹配设置：从未设置过视为关闭（已认证玩家走正常池），没有 config 默认值 */
    private String blackroomStatus(VEConfig cfg, Player player) {
        boolean on = Boolean.TRUE.equals(plugin.getPlayerSettings().getBlackroom(player.getUniqueId()));
        String state = cfg.getMessage(on ? "state-blackroom-on" : "state-blackroom-off");
        return cfg.getMessage("settings-blackroom-status", "state", state);
    }

    /** 个人设置优先；从未设置过则用 config.yml 的默认值 */
    private String kStatus(VEConfig cfg, Player player) {
        Boolean override = plugin.getPlayerSettings().get(player.getUniqueId());
        boolean separate = override != null ? override : cfg.isSeparatePools();
        String state = cfg.getMessage(separate ? "state-on" : "state-off");
        return cfg.getMessage("settings-k-status", "state", state);
    }

    /** on/true/yes/1/开 -> 开启；off/false/no/0/关 -> 关闭；其余返回 null */
    private Boolean parseToggle(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "on", "true", "yes", "1", "开" -> Boolean.TRUE;
            case "off", "false", "no", "0", "关" -> Boolean.FALSE;
            default -> null;
        };
    }

    /** 重载配置权限节点 */
    public static final String RELOAD_PERMISSION = "admin.velocityessentials.reload";

    /**
     * 对外暴露的重载入口（/ve reload）。
     * 权限校验在 {@link #handleReload(CommandSource)} 内完成。
     */
    public void reload(CommandSource source) {
        handleReload(source);
    }

    /** 对外暴露的调试入口（/ve debug [refresh|<玩家>]）；子参数不含 "debug" 本身 */
    public void debug(CommandSource source, String[] subArgs) {
        String[] full = new String[subArgs.length + 1];
        full[0] = "debug";
        System.arraycopy(subArgs, 0, full, 1, subArgs.length);
        handleDebug(source, full);
    }

    /** 对外暴露的 hwid 入口（/ve hwid reset <玩家>）；子参数不含 "hwid" 本身 */
    public void hwid(CommandSource source, String[] subArgs) {
        String[] full = new String[subArgs.length + 1];
        full[0] = "hwid";
        System.arraycopy(subArgs, 0, full, 1, subArgs.length);
        handleHwid(source, full);
    }

    /**
     * /ve reload —— 需要 admin.velocityessentials.reload 权限。
     * 重新读取 config.yml + messages_xx.yml；若在线人数刷新间隔有变化则重建定时任务。
     * 玩家个人设置（/pp settings k）不受影响。
     */
    private void handleReload(CommandSource source) {
        if (!source.hasPermission(RELOAD_PERMISSION)) {
            source.sendMessage(msg("§c你没有执行该命令的权限（需要 §e" + RELOAD_PERMISSION + "§c）"));
            return;
        }

        VEConfig cfg = plugin.getConfig();
        cfg.load();
        if (!cfg.isLastLoadSuccess()) {
            source.sendMessage(msg("§c配置重载失败：config.yml 有语法错误，仍在使用旧配置（详见代理控制台）"));
            return;
        }

        boolean intervalChanged = plugin.getServerStats().applyRefreshInterval();
        boolean sourceChanged = plugin.getServerStats().applyOnlineSource();
        if (plugin.getScanConfig() != null) {
            plugin.getScanConfig().load();
            source.sendMessage(msg("§a注入检测规则 scan.yml 已重载"));
        }
        if (plugin.getTitleText() != null) {
            plugin.getTitleText().load();
            source.sendMessage(msg("§a窗口标题 title.yml 已重载"));
        }
        if (plugin.getLobbyTitles() != null) {
            plugin.getLobbyTitles().load();
            source.sendMessage(msg("§a大厅欢迎 Title title.yml(lobby-entry) 已重载"));
        }
        // 运维工具箱（VE 工具模块）：config.yml、语言、资源包与子服版本规则
        if (plugin.getToolbox() != null) {
            boolean ok = plugin.getToolbox().reloadAll();
            source.sendMessage(msg(ok ? "§aVE 工具模块 config.yml 已重载"
                    : "§cVE 工具模块重载失败，详见代理控制台"));
        }
        source.sendMessage(msg("§a配置已重载：§e" + cfg.getModeNames().size() + "§a 个玩法 §7"
                + cfg.getModeNames()));
        if (intervalChanged) {
            source.sendMessage(msg("§7在线人数刷新间隔已改为 §e" + cfg.getStatsRefreshSeconds()
                    + "s§7，定时任务已重建"));
        }
        if (sourceChanged) {
            source.sendMessage(msg("§7在线人数数据源已切换为 §e"
                    + (cfg.isStatsProxyOnlineSource() ? "proxy（实验性，代理内存实时计数）" : "ping（子服上报）")));
        }
        source.sendMessage(msg("§7玩家个人设置不受影响；改 messages 语言也需重载才生效"));
        plugin.getLogger().info("配置已被 {} 重载", source);
    }

    /** 调试命令权限节点 */
    public static final String DEBUG_PERMISSION = "admin.velocityessentials.debug";

    /** /pp debug [refresh|<玩家>] —— 需要 admin.velocityessentials.debug 权限。查看子服缓存或玩家环境快照。 */
    private void handleDebug(CommandSource source, String[] args) {
        if (!source.hasPermission(DEBUG_PERMISSION)) {
            source.sendMessage(msg("§c你没有执行该命令的权限（需要 §e" + DEBUG_PERMISSION + "§c）"));
            return;
        }

        if (args.length >= 2 && args[1].equalsIgnoreCase("list")) {
            showAbnormalPlayers(source);
            return;
        }

        if (args.length >= 2 && args[1].equalsIgnoreCase("refresh")) {
            plugin.getServerStats().debugRefresh();
            source.sendMessage(msg("§a已触发一次手动 ping 刷新（异步执行中，等几秒后再运行 /ve debug 查看结果）"));
            return;
        }

        // /pp debug <玩家>：设备码 + 模组 / DLL / 进程 / 注入参数 + 命中结果
        if (args.length >= 2) {
            showPlayerScan(source, args[1]);
            return;
        }

        // /pp debug ：列出全部子服缓存
        var cache = plugin.getServerStats().debugCache();
        source.sendMessage(msg("§6======== VelocityEssentials 子服缓存快照 ========"));
        var stats = plugin.getServerStats();
        source.sendMessage(msg("§f配置刷新间隔: §e" + plugin.getConfig().getStatsRefreshSeconds() + "s §fping 超时: §e"
                + plugin.getConfig().getStatsPingTimeoutMs() + "ms"));
        source.sendMessage(msg("§f在线人数数据源: "
                + (stats.isProxyOnlineSource()
                        ? "§dproxy（实验性，代理内存实时计数）"
                        : "§aping（子服上报值）")));
        source.sendMessage(msg("§7服务器名                 在线/上限         Ping状态"));

        // 先按 Velocity 注册顺序列，再补那些"已注册但还没缓存"的
        int pingOk = 0, pingFail = 0;
        for (var registered : plugin.getServer().getAllServers()) {
            String name = registered.getServerInfo().getName();
            var snap = cache.get(name);
            String onlineStr;
            String pingTag;
            if (snap == null) {
                onlineStr = "§7未采集";
                pingTag = "§7-";
            } else {
                String maxStr = snap.max() < 0 ? "?" : String.valueOf(snap.max());
                onlineStr = "§a" + snap.online() + "§f/§e" + maxStr;
                if (snap.pingSuccess()) {
                    pingTag = "§a✔ 真正 ping 通";
                    pingOk++;
                } else {
                    pingTag = "§c✖ 回退代理内存";
                    pingFail++;
                }
            }
            // 右对齐服务器名：凑 20 字符
            String padded = padRight(name, 20);
            source.sendMessage(msg("§f  " + padded + " " + onlineStr + "       " + pingTag));
        }
        source.sendMessage(msg("§6----------------------------------------"));
        source.sendMessage(msg("§f合计 §e" + cache.size() + "§f 条缓存: §a✔ " + pingOk + " §c✖ " + pingFail));
        source.sendMessage(msg("§7提示: §e/ve debug refresh §7手动触发一次 ping"));
    }

    /** /ve debug list：列出当前在线且环境检测有异常的玩家及具体问题 */
    private void showAbnormalPlayers(CommandSource source) {
        var manager = plugin.getHwidManager();
        if (manager == null) {
            source.sendMessage(msg("§cHWID 功能未启用。"));
            return;
        }
        var abnormal = new java.util.TreeMap<String, java.util.List<String>>();
        for (Player player : plugin.getServer().getAllPlayers()) {
            var scan = manager.getMemoryScan(player.getUniqueId());
            if (scan == null) {
                continue;
            }
            var issues = manager.scanIssues(scan);
            if (!issues.isEmpty()) {
                abnormal.put(player.getUsername(), issues);
            }
        }
        source.sendMessage(msg("§6======== 当前环境异常玩家 ========"));
        if (abnormal.isEmpty()) {
            source.sendMessage(msg("§a当前没有环境检测异常的在线玩家。"));
            return;
        }
        for (var entry : abnormal.entrySet()) {
            String issues = String.join("§7, §c", entry.getValue());
            source.sendMessage(msg("§e" + entry.getKey() + " §7: §c" + issues));
        }
        source.sendMessage(msg("§7共 §c" + abnormal.size() + " §7名玩家环境异常；§e/ve debug <玩家> §7查看完整快照"));
    }

    /** /pp debug &lt;玩家&gt;：查看设备码 / 模组 / DLL / 进程 / 注入参数 / 检测命中 */
    private void showPlayerScan(CommandSource source, String targetName) {
        var manager = plugin.getHwidManager();
        if (manager == null) {
            source.sendMessage(msg("§cHWID 功能未启用。"));
            return;
        }
        var scan = manager.getScan(targetName);
        if (scan == null) {
            source.sendMessage(msg("§c没有 §f" + targetName
                    + " §c的环境快照：该玩家未安装模组，或未同意设备信息许可"
                    + "§7（拒绝授权后已采集的数据会立即清除）§c。"));
            return;
        }
        var hits = manager.scanIssues(scan);
        source.sendMessage(msg("§6======== §f" + scan.name() + " §6的客户端环境 ========"));
        source.sendMessage(msg("§f设备码: §e" + scan.hwid()));
        source.sendMessage(msg("§f上报时间: §e" + formatTime(scan.recordedAt()) + " §7(" + ago(scan.recordedAt()) + ")"));
        source.sendMessage(msg("§f检测结果: " + (hits.isEmpty()
                ? "§a未命中 scan.yml 规则"
                : "§c命中 §e" + hits.size() + " §c项")));
        for (String hit : hits) {
            source.sendMessage(msg("§c  ! §f" + hit));
        }
        printScanList(source, "已装模组", scan.mods(), "未采集");
        printScanList(source, "已加载 DLL", scan.dlls(), "未采集");
        printScanList(source, "运行中进程", scan.processes(), "未采集");
        printScanList(source, "JVM 注入参数", scan.agents(), "无");
        source.sendMessage(msg("§f标记: §e" + (scan.flags().isBlank() ? "无" : scan.flags())));
        source.sendMessage(msg("§7提示: §e/ve debug refresh §7= 子服缓存，§e/ve debug <玩家> §7= 环境快照"));
    }

    /** 列表按行打印：最多 12 条，避免刷屏 */
    private void printScanList(CommandSource source, String label, String joined, String emptyText) {
        String[] items = joined == null || joined.isBlank() ? new String[0] : joined.split(",");
        source.sendMessage(msg("§f" + label + " §7(" + items.length + ")"));
        if (items.length == 0) {
            source.sendMessage(msg("  §8" + emptyText));
            return;
        }
        int shown = Math.min(items.length, 12);
        for (int i = 0; i < shown; i++) {
            String item = items[i].trim();
            if (item.length() > 120) {
                item = item.substring(0, 117) + "...";
            }
            source.sendMessage(msg("  §7- §f" + item));
        }
        if (items.length > shown) {
            source.sendMessage(msg("  §7... 其余 " + (items.length - shown) + " 项未显示"));
        }
    }

    private static String formatTime(long millis) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(java.time.ZoneId.systemDefault())
                .format(java.time.Instant.ofEpochMilli(millis));
    }

    private static String ago(long millis) {
        long seconds = Math.max(0, (System.currentTimeMillis() - millis) / 1000);
        if (seconds < 60) {
            return seconds + " 秒前";
        }
        if (seconds < 3600) {
            return (seconds / 60) + " 分钟前";
        }
        if (seconds < 86400) {
            return (seconds / 3600) + " 小时前";
        }
        return (seconds / 86400) + " 天前";
    }

    /** /pp hwid reset &lt;玩家&gt;：撤销设备信息收集同意，下次进大厅重新弹确认窗 */
    private void handleHwid(CommandSource source, String[] args) {
        if (!source.hasPermission(HWID_PERMISSION)) {
            source.sendMessage(msg("§c你没有权限管理设备信息收集（需要 " + HWID_PERMISSION + "）。"));
            return;
        }
        if (args.length < 3 || !args[1].equalsIgnoreCase("reset")) {
            source.sendMessage(msg("§c用法：§f/ve hwid reset <玩家名>"));
            return;
        }
        if (plugin.getHwidManager() == null) {
            source.sendMessage(msg("§cHWID 功能未启用。"));
            return;
        }
        String target = args[2];
        boolean consent = plugin.getHwidManager().revokeConsent(target);
        boolean device = plugin.getHwidManager().revokeDeviceKey(target);
        if (!consent && !device) {
            source.sendMessage(msg("§c没有找到玩家 §f" + target
                    + "§c（需在线，或该玩家有过 HWID 上报记录）。"));
            return;
        }
        source.sendMessage(msg("§a已重置 §f" + target + "§a 的设备记录："
                + "§7设备密钥登记已撤销（下次进服重新登记）"
                + (consent ? "、§7采集同意已撤销（下次进大厅重新弹窗）" : "")));
    }

    /** /ve unbanhwid &lt;hwid&gt;：把设备从 HWID 黑名单移除（只解设备，不动 LiteBans 的玩家封禁） */
    public void unbanHwid(CommandSource source, String[] args) {
        if (!source.hasPermission(HWID_PERMISSION)) {
            source.sendMessage(msg("§c你没有权限管理设备信息收集（需要 " + HWID_PERMISSION + "）。"));
            return;
        }
        if (args.length < 1 || args[0].isBlank()) {
            source.sendMessage(msg("§e/ve unbanhwid <hwid> §7- 把设备从 HWID 黑名单移除"));
            return;
        }
        String hwid = args[0].trim();
        boolean banned = plugin.getHwidManager() != null && plugin.getHwidManager().isHwidBanned(hwid);
        if (plugin.getHwidManager() != null) {
            plugin.getHwidManager().unbanHwid(hwid);
        }
        source.sendMessage(msg(banned
                ? "§a已解除 HWID 限制：§f" + hwid + "§7（下次进服不再走黑屋匹配）"
                : "§e该 HWID 原本不在黑名单中，已记录解除：§f" + hwid));
    }

    /** /pp help：列出全部命令（玩家 + 管理员） */
    private void sendHelp(CommandSource source, VEConfig cfg) {
        source.sendMessage(msg("§6======== 澜屿命令总览 ========"));
        source.sendMessage(msg("§b【玩家】"));
        source.sendMessage(msg("§e/pp <玩法> §7- 匹配指定玩法（不带参数列出全部玩法）"));
        source.sendMessage(msg("§e/pp settings k|blackroom|br on|off §7- 个人设置（跨服匹配 / 只进黑屋池）"));
        source.sendMessage(msg("§e/pp i §7- 查看你当前是黑屋还是正常匹配"));
        source.sendMessage(msg("§e/go <玩法> §7- 前往玩法服务器"));
        source.sendMessage(msg("§e/hub [编号] §7(/lobby) - 返回大厅"));
        source.sendMessage(msg("§e/party §7(/zd) - 组队系统：建队 / 入队 / 集合 / 设置 / 转让 / 踢出"));
        source.sendMessage(msg("§e/gui §7(/menu) - 总台菜单：组队 / 举报 / 返回大厅"));
        source.sendMessage(msg("§e/report §7(/r /jb) - 举报玩家"));
        source.sendMessage(msg("§e/" + cfg.getShoutCommand() + " <内容> §7- 全服喊话（别名见配置）"));
        source.sendMessage(msg("§e/" + cfg.getInviteCommand() + " <玩法> §7- 全服邀请"));
        source.sendMessage(msg("§e/bd <绑定码> §7- 绑定账号；§e/unbd §7- 解绑；§e/bdinfo §7- 查询绑定"));
        source.sendMessage(msg("§e/unbdqq §7- 解绑 QQ；§e/bdon §7 / §e/bdoff §7- 开关绑定校验"));
        source.sendMessage(msg("§e/backlogin §7(/bl) - 仅小黑屋可用，直接回登录服"));
        source.sendMessage(msg("§b【管理员】"));
        source.sendMessage(msg("§c/pp i <玩家> §7- 查看某玩家当前是黑屋还是正常 §8(admin.velocityessentials.debug)"));
        source.sendMessage(msg("§c/ve debug <玩家> §7- 查看设备码 / 模组 / DLL / 进程 / 检测结果 §8(admin.velocityessentials.debug)"));
        source.sendMessage(msg("§c/ve debug §7- 子服缓存快照；§e/ve debug refresh §7- 手动 ping §8(admin.velocityessentials.debug)"));
        source.sendMessage(msg("§c/ve debug list §7- 查看当前环境检测异常的玩家及问题 §8(admin.velocityessentials.debug)"));
        source.sendMessage(msg("§c/ve reload §7- 重载 config.yml §8(admin.velocityessentials.reload)"));
        source.sendMessage(msg("§c/ve hwid reset <玩家> §7- 撤销设备密钥登记 + 采集同意 §8(admin.velocityessentials.hwid)"));
        source.sendMessage(msg("§c/ve unbanhwid <hwid> §7- 解除该设备的 HWID 限制 §8(admin.velocityessentials.hwid)"));
        source.sendMessage(msg("§c/ve info §7- 查看插件版本与作者"));
        source.sendMessage(msg("§c/ve list [玩法 | /go别名 | 子服名] §7- 查看在线分布（不填=全服）"));
        source.sendMessage(msg("§c/ve player <玩家> §7- 查询玩家所在子服"));
        source.sendMessage(msg("§c/ve tphere <玩家…> §7- 把玩家传送到你所在位置 §8(admin.velocityessentials.teleport)"));
        source.sendMessage(msg("§c/ve tp <玩家> §7- 隐身传送至玩家所在处 §8(admin.velocityessentials.teleport)"));
        source.sendMessage(msg("§c/gm1 §7- 举报管理台：查看举报 / 隐身传送 / 处罚"));
        source.sendMessage(msg("§c/" + cfg.getGgCommand() + " <内容> §7- 全服公告"));
        source.sendMessage(msg("§c/maintenance §7- 切换维护模式"));
        source.sendMessage(msg("§6----------------------------------------"));
        source.sendMessage(msg("§7绑定相关命令的完整说明：§e/bd help"));
    }

    private static String padRight(String s, int width) {
        if (s.length() >= width) return s;
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < width) sb.append(' ');
        return sb.toString();
    }

    private Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
