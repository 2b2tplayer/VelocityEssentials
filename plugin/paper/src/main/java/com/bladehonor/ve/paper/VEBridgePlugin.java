package com.bladehonor.ve.paper;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import net.kyori.adventure.text.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 大厅(Paper)桥接插件：
 * 1) 把玩家输入的 /pp &lt;玩法&gt; 通过 ve:match 通道转发给 Velocity 代理；
 * 2) 把玩家输入的 /go &lt;别名&gt; 通过 ve:go 通道转发给 Velocity 代理；
 * 3) 接收代理定时推送的各子服在线人数，并以 %subserver_online:&lt;服务器名&gt;%
 *    暴露给 PlaceholderAPI。
 *
 * 注意：Velocity 默认会拦截已在其命令管理器注册的 /pp、/go，因此多数情况下命令会
 * 直接被代理处理，转发只是"命令未在代理侧生效"时的兜底路径。
 */
public class VEBridgePlugin extends JavaPlugin implements PluginMessageListener, TabCompleter {

    /**
     * 箱子边框玻璃板：灰色，悬浮文字显示对应界面名（如"澜屿-好友菜单"）。
     *
     * <p>这里必须每个界面单独创建：不同页面的名字不一样，共用一个静态 ItemStack
     * 会在多区域线程并发时互相覆盖名字。
     */
    public static ItemStack namedPane(String name) {
        ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = pane.getItemMeta();
        if (meta != null) {
            meta.displayName(net.kyori.adventure.text.Component.text(name == null ? " " : name)
                    .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            pane.setItemMeta(meta);
        }
        return pane;
    }

    /** 与 Velocity 端 VelocityEssentials.CHANNEL 保持一致 */
    public static final String MATCH_CHANNEL = "ve:match";
    /** 与 Velocity 端 VelocityEssentials.GO_CHANNEL 保持一致 */
    public static final String GO_CHANNEL = "ve:go";
    /** 与 Velocity 端 VelocityEssentials.STATS_CHANNEL 保持一致 */
    public static final String STATS_CHANNEL = "ve:stats";
    /** 与 Velocity 端 VelocityEssentials.SYNC_CHANNEL 保持一致 */
    public static final String SYNC_CHANNEL = "ve:sync";
    /** 与 Velocity 端 VelocityEssentials.HUB_CHANNEL 保持一致（/hub 回大厅的转发通道） */
    public static final String HUB_CHANNEL = "ve:hub";
    /** 与 Velocity 端 VelocityEssentials.BACKLOGIN_CHANNEL 保持一致（/backlogin、/bl 回登录服） */
    public static final String BACKLOGIN_CHANNEL = "ve:backlogin";
    /** 与 Velocity 端 VelocityEssentials.VANISH_CHANNEL 保持一致（代理 -> 子服：管理员隐身传送） */
    public static final String VANISH_CHANNEL = "ve:vanish";
    /** 与 Velocity 端 VelocityEssentials.TP_HERE_CHANNEL 保持一致（代理 -> 子服：把玩家传到执行人位置） */
    public static final String TP_HERE_CHANNEL = "ve:tp-here";
    /** 与 Velocity 端 VelocityEssentials.REPORT_GUI_CHANNEL 保持一致（代理 -> 子服：打开举报界面） */
    public static final String REPORT_GUI_CHANNEL = "ve:report-gui";
    /** 与 Velocity 端 VelocityEssentials.GUI_CHANNEL 保持一致（子服 -> 代理：打开总台 / 执行总台动作） */
    public static final String GUI_CHANNEL = MenuGui.GUI_CHANNEL;
    /** 与 Velocity 端 VelocityEssentials.GUI_OPEN_CHANNEL 保持一致（代理 -> 子服：打开总台箱子） */
    public static final String GUI_OPEN_CHANNEL = MenuGui.GUI_OPEN_CHANNEL;
    /** 与 Velocity 端 VelocityEssentials.GM_CHANNEL 保持一致（子服 -> 代理：举报管理台动作） */
    public static final String GM_CHANNEL = GmGui.GM_CHANNEL;
    /** 与 Velocity 端 VelocityEssentials.GM_OPEN_CHANNEL 保持一致（代理 -> 子服：打开举报管理台） */
    public static final String GM_OPEN_CHANNEL = GmGui.GM_OPEN_CHANNEL;
    /** 与 Velocity 端 VelocityEssentials.GM_PUNISH_CHANNEL 保持一致（代理 -> 子服：执行处罚指令） */
    public static final String GM_PUNISH_CHANNEL = GmGui.GM_PUNISH_CHANNEL;
    /** 与 Velocity 端 VelocityEssentials.BAN_CHANNEL 保持一致（双向：子服查询 / 代理回推封禁信息） */
    public static final String BAN_CHANNEL = "ve:ban";

    /**
     * 箱子界面标题：配置里的前缀 + 界面名（如"澜屿-好友菜单"）。
     * 公开版只要把 config.yml 的 {@code gui.title-prefix} 改成 VelocityEssentials- 即可。
     */
    public String title(String name) {
        // 老配置文件没有该键时按内部版前缀兜底；公开版源码里这里是 VelocityEssentials-
        return getConfig().getString("gui.title-prefix", "澜屿-") + name;
    }

    /** 单次推送最多接受的子服数量，防止异常数据导致内存分配 */
    private static final int MAX_SERVERS = 1024;
    /** 单次推送最多接受的玩法数量 */
    private static final int MAX_MODES = 512;
    /** 单次推送最多接受的 /go 别名数量 */
    private static final int MAX_ALIASES = 512;

    /** 单个子服的缓存条目；max = 人数上限（-1 或 Integer.MAX_VALUE 表示未知/不限） */
    public record ServerEntry(int online, int max, boolean onlineFlag) {
    }

    /**
     * 单个玩法的聚合缓存。
     *
     * @param availableServers 当前在线且未满的服务器数量
     * @param totalOnline      该玩法全部服务器的在线人数总和
     */
    public record ModeEntry(int availableServers, int totalOnline) {
    }

    /** 子服名 -> 缓存条目；onlineFlag = true 表示 Velocity 真正 ping 通了（服务器在线） */
    private final Map<String, ServerEntry> servers = new ConcurrentHashMap<>();

    /** 玩法名 -> 聚合缓存 */
    private final Map<String, ModeEntry> modes = new ConcurrentHashMap<>();
    /** 玩法名小写 -> 原玩法名，用于大小写不敏感查找 */
    private final Map<String, String> modeIndex = new ConcurrentHashMap<>();

    /** /go 别名（小写） -> Velocity 注册名，供变量按别名查询 */
    private final Map<String, String> aliasIndex = new ConcurrentHashMap<>();
    /** 玩法名 -> 该玩法包含的服务器注册名，供状态变量统计在线/满员分布 */
    private final Map<String, List<String>> modeServers = new ConcurrentHashMap<>();
    /** 玩法名 -> 该玩法的黑屋池服务器，供 %subserver_blackroomstate:<玩法>% 使用 */
    private final Map<String, List<String>> blackModeServers = new ConcurrentHashMap<>();
    /** 拥挤阈值（百分比 1-100）：由代理下发，在线人数达到上限的该比例即视为拥挤；<=0 关闭"拥挤"判定 */
    private volatile int crowdedPercent = 85;
    /** 代理上报的整个代理在线人数（Velocity 的 getPlayerCount，不是子服求和） */
    private volatile int proxyOnline = 0;
    /** 黑屋匹配池的在线玩家数（个人设置开启或被系统强制），由代理随快照下发 */
    private volatile int blackroomOnline = 0;
    /** 正常匹配池的在线玩家数（代理在线总人数 - 黑屋池），由代理随快照下发 */
    private volatile int normalOnline = 0;

    /** 状态变量返回值：0 离线 / 1 正常 / 2 拥挤 / 3 满员 / -1 目标未知 */
    public static final int STATE_OFFLINE = 0;
    public static final int STATE_NORMAL = 1;
    public static final int STATE_CROWDED = 2;
    public static final int STATE_FULL = 3;

    /** 最近一次成功收到 ve:stats 推送的时间戳（毫秒）；0 = 从未收到 */
    private volatile long lastStatsMillis = 0L;
    /** /go 别名列表（由代理推送，用于 Tab 补全） */
    private volatile List<String> goAliases = List.of();
    /** PlaceholderAPI 是否已挂载（决定 PAPI 变量是否可用） */
    private boolean placeholderApiMounted;

    /** 被隐身传送过的管理员 -> 他原来的游戏模式，供 /ppbridge vanish off 恢复 */
    private final Map<UUID, GameMode> previousGameMode = new ConcurrentHashMap<>();

    /** 举报系统：/report 的箱子 HUD 与聊天输入都归它管 */
    private ReportGui reportGui;

    /** 总台：/gui 的箱子界面（Java 版）归它管 */
    private MenuGui menuGui;

    /** 好友 / 组队箱子界面（PAF 风格） */
    private PafGui pafGui;

    /** 处罚流程：/gm1 和 /report（管理员点头像）共用的箱子界面 */
    private PunishGui punishGui;

    /** 举报管理台：/gm1 的「举报列表」箱子（Java 版管理员） */
    private GmGui gmGui;

    /** 封禁信息（子服侧只做缓存，数据由代理查 LiteBans 数据库后推送） */
    private BanStore banStore;

    @Override
    public void onEnable() {
        // 本插件以前没有配置文件；封禁变量需要数据库连接，所以从这里起才有 config.yml
        saveDefaultConfig();
        getServer().getMessenger().registerOutgoingPluginChannel(this, MATCH_CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, GO_CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, HUB_CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, BACKLOGIN_CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, SYNC_CHANNEL);
        // 子服 -> 代理：玩家举报（由代理广播给全服管理员，带可点击的隐身传送）
        getServer().getMessenger().registerOutgoingPluginChannel(this, ReportGui.REPORT_CHANNEL);
        // 子服 -> 代理：基岩版举报用的"当前世界玩家"名单（表单由代理侧弹出）
        getServer().getMessenger().registerOutgoingPluginChannel(this, ReportGui.REPORT_LIST_CHANNEL);
        // 子服 -> 代理：总台请求（打开总台 / 箱子界面里点了某个按钮）
        getServer().getMessenger().registerOutgoingPluginChannel(this, GUI_CHANNEL);
        // 子服 -> 代理：举报管理台动作（点被举报人头像 = 隐身传送；处罚完成 = 标记已处理）
        getServer().getMessenger().registerOutgoingPluginChannel(this, GM_CHANNEL);
        getServer().getMessenger().registerIncomingPluginChannel(this, STATS_CHANNEL, this);
        // 代理 -> 子服：管理员隐身传送请求（把管理员设为旁观模式并传送到目标玩家处）
        getServer().getMessenger().registerIncomingPluginChannel(this, VANISH_CHANNEL, this);
        // 代理 -> 子服：把指定玩家传送到执行人所在位置（/pptp）
        getServer().getMessenger().registerIncomingPluginChannel(this, TP_HERE_CHANNEL, this);
        // 代理 -> 子服：打开举报界面请求（/report 由代理接收，界面在子服画）
        getServer().getMessenger().registerIncomingPluginChannel(this, REPORT_GUI_CHANNEL, this);
        // 代理 -> 子服：打开总台箱子请求（/gui 由代理接收，Java 版界面在子服画）
        getServer().getMessenger().registerIncomingPluginChannel(this, GUI_OPEN_CHANNEL, this);
        // 代理 -> 子服：举报管理台（/gm1 由代理接收，Java 版箱子界面在子服画）
        getServer().getMessenger().registerIncomingPluginChannel(this, GM_OPEN_CHANNEL, this);
        // 代理 -> 子服：执行处罚指令（基岩版管理员选完原因/时长后由代理下发，子服以控制台身份执行）
        getServer().getMessenger().registerIncomingPluginChannel(this, GM_PUNISH_CHANNEL, this);
        // 子服 -> 代理：查询某玩家的封禁信息（代理读 LiteBans 数据库后回推）
        getServer().getMessenger().registerOutgoingPluginChannel(this, BAN_CHANNEL);
        // 代理 -> 子服：封禁信息（%ban_xxx% 变量的数据源）
        getServer().getMessenger().registerIncomingPluginChannel(this, BAN_CHANNEL, this);

        this.banStore = new BanStore();
        getServer().getPluginManager().registerEvents(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler
            public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
                var joined = event.getPlayer();
                // 进服瞬间直接发插件消息会被登录阶段的连接初始化吞掉（ve:sync 也是因此延迟 1 tick），
                // 这里延后 1 tick 再向代理查询。Paper/Leaf 上就是普通的 runTaskLater，
                // 真 Folia 上由 FoliaScheduler 投递到玩家所属区域线程。
                FoliaScheduler.runLaterFor(VEBridgePlugin.this, joined, () -> {
                    if (joined.isOnline()) {
                        requestBanInfo(joined);
                    }
                }, 1L);
            }

            @org.bukkit.event.EventHandler
            public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
                banStore.remove(event.getPlayer().getUniqueId());
            }
        }, this);

        // 玩家进服时立即向代理请求一份最新快照，避免刚进服那几秒看到"离线"
        getServer().getPluginManager().registerEvents(new JoinSyncListener(this), this);
        // 处罚流程界面：/gm1 和 /report（管理员点头像）共用的箱子
        this.punishGui = new PunishGui(this);
        getServer().getPluginManager().registerEvents(punishGui, this);
        // 举报系统界面（点击事件 / 关界面 / 聊天输入）
        this.reportGui = new ReportGui(this, punishGui);
        getServer().getPluginManager().registerEvents(reportGui, this);
        // 总台箱子界面（点击三个按钮即回传代理执行对应命令）
        this.menuGui = new MenuGui(this);
        getServer().getPluginManager().registerEvents(menuGui, this);
        // 好友 / 组队箱子界面（PAF 风格）：子服只按代理下发的快照画界面
        this.pafGui = new PafGui(this, menuGui);
        getServer().getPluginManager().registerEvents(pafGui, this);
        // 举报管理台：/gm1 的「举报列表」箱子（点击某条目 → PunishGui 开处罚界面）
        this.gmGui = new GmGui(this, punishGui);
        getServer().getPluginManager().registerEvents(gmGui, this);

        for (String name : new String[]{"pp", "go", "hub", "gui", "gm1", "ppbridge"}) {
            var command = getCommand(name);
            if (command != null) {
                command.setExecutor(this);
                command.setTabCompleter(this);
            }
        }
        // 子服自己不知道别的大厅有多少人，所以 /hub 必须转发给代理去挑。
        // 若某台服已有别的插件声明了 /hub（例如 DeluxeHub），以先注册者为准，
        // 那种情况用 /ppbridge hub [编号] 兜底。
        getLogger().info("转发命令已就绪：/pp、/go、/hub（含别名 /lobby）、/gui（含别名 /menu）、/ppbridge（兜底入口 /ppbridge hub）");
        getLogger().info("举报系统已就绪：/report（别名 /r、/jb），提交后经 ve:report 转交代理广播");
        getLogger().info("总台已就绪：/gui（别名 /menu）—— 基岩版由代理直接发原生表单，"
                + "Java 版由本插件画箱子总台（组队 / 举报 / 返回大厅）");

        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            new SubServerExpansion(this).register();
            placeholderApiMounted = true;
            getLogger().info("已注册 PlaceholderAPI 变量 %subserver_online:<服务器名>%");

            // 封禁变量：ban 服（小黑屋）用它显示封禁原因 / 倒计时 / 操作人等信息
            new BanExpansion(this, banStore).register();
            getLogger().info("已注册 PlaceholderAPI 变量 %ban_xxx%（数据由代理推送到 ve:ban）");
        } else {
            getLogger().warning("未检测到 PlaceholderAPI，%subserver_online:<服务器名>% 变量不可用");
        }

        getLogger().info("VelocityEssentialsBridge 已启用");
    }

    @Override
    public void onDisable() {
        banStore.clear();
        getServer().getMessenger().unregisterOutgoingPluginChannel(this);
        getServer().getMessenger().unregisterIncomingPluginChannel(this);
    }

    // -------------------------------------------------------------- 封禁信息

    /** 向代理请求某玩家的封禁信息（异步，代理查库后经 ve:ban 回推） */
    private void requestBanInfo(Player player) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF("query");
            out.writeUTF(player.getUniqueId().toString());
            out.flush();
            player.sendPluginMessage(this, BAN_CHANNEL, buffer.toByteArray());
            getLogger().info("已向代理查询封禁信息：" + player.getName());
        } catch (Exception e) {
            getLogger().warning("请求封禁信息失败（" + BAN_CHANNEL + "）：" + e);
        }
    }

    /** 解析代理推来的封禁信息 */
    private void handleBanInfo(byte[] message) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            String action = in.readUTF();
            if ("today".equals(action)) {
                banStore.acceptToday(in.readInt());
                return;
            }
            if (!"data".equals(action)) {
                return;
            }
            UUID uuid = UUID.fromString(in.readUTF());
            if (!in.readBoolean()) {
                banStore.accept(uuid, null);
                getLogger().info("收到封禁信息：" + uuid + " → 无生效封禁");
                return;
            }
            banStore.accept(uuid, new BanStore.BanInfo(
                    in.readLong(),
                    uuid.toString(),
                    in.readUTF(),
                    in.readUTF(),
                    in.readUTF(),
                    in.readLong(),
                    in.readLong(),
                    in.readBoolean(),
                    in.readUTF()));
            getLogger().info("收到封禁信息：" + uuid + " → 已缓存");
        } catch (Exception e) {
            getLogger().warning("解析封禁信息失败（" + BAN_CHANNEL + "）：" + e);
        }
    }

    /** 接收代理推送的在线人数快照 / 管理员隐身传送请求 / 打开举报界面请求 / 打开总台请求 */
    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (channel.equals(VANISH_CHANNEL)) {
            handleVanish(message);
            return;
        }
        if (channel.equals(TP_HERE_CHANNEL)) {
            handleTeleportHere(message);
            return;
        }
        if (channel.equals(REPORT_GUI_CHANNEL)) {
            reportGui.handleOpenRequest(message);
            return;
        }
        if (channel.equals(GUI_OPEN_CHANNEL)) {
            pafGui.handleOpenRequest(message);
            return;
        }
        if (channel.equals(GM_OPEN_CHANNEL)) {
            gmGui.handleOpenRequest(message);
            return;
        }
        if (channel.equals(GM_PUNISH_CHANNEL)) {
            gmGui.handlePunishRequest(message);
            return;
        }
        if (channel.equals(BAN_CHANNEL)) {
            handleBanInfo(message);
            return;
        }
        if (!channel.equals(STATS_CHANNEL)) {
            return;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            int count = in.readInt();
            if (count < 0 || count > MAX_SERVERS) {
                getLogger().warning("收到异常的在线人数数据包，已忽略");
                return;
            }
            Map<String, ServerEntry> fresh = new HashMap<>(count);
            for (int i = 0; i < count; i++) {
                String server = in.readUTF();
                int online = in.readInt();
                int max = in.readInt(); // 人数上限（代理已按 config 覆盖值解析，-1 / 超大值表示不限）
                int pingSuccess;
                try {
                    // 新增的 pingSuccess 字段（1=在线 0=离线）；旧版 Velocity 没这个字段时抛 EOF → 默认 false
                    pingSuccess = in.readInt();
                } catch (java.io.EOFException eof) {
                    pingSuccess = 0;
                }
                fresh.put(server, new ServerEntry(online, max, pingSuccess == 1));
            }
            servers.clear();
            servers.putAll(fresh);

            // 玩法聚合段（Velocity 版本较新时才有；旧版推送没有这段 → EOF → 跳过）
            Map<String, ModeEntry> freshModes = new HashMap<>();
            Map<String, String> freshIndex = new HashMap<>();
            try {
                int modeCount = in.readInt();
                if (modeCount > 0 && modeCount <= MAX_MODES) {
                    for (int i = 0; i < modeCount; i++) {
                        String modeName = in.readUTF();
                        int availableServers = in.readInt();
                        int totalOnline = in.readInt();
                        freshModes.put(modeName, new ModeEntry(availableServers, totalOnline));
                        freshIndex.put(modeName.toLowerCase(Locale.ROOT), modeName);
                    }
                }
            } catch (java.io.EOFException eof) {
                // 旧版 Velocity 没有玩法聚合段，保持空即可
            }
            modes.clear();
            modes.putAll(freshModes);
            modeIndex.clear();
            modeIndex.putAll(freshIndex);

            // 补全数据段：/go 别名列表（Velocity 版本较新才有；旧版没这段 → EOF → 保持空）
            List<String> freshAliases = new ArrayList<>();
            try {
                int aliasCount = in.readInt();
                if (aliasCount > 0 && aliasCount <= MAX_ALIASES) {
                    for (int i = 0; i < aliasCount; i++) {
                        freshAliases.add(in.readUTF());
                    }
                }
            } catch (java.io.EOFException eof) {
                // 旧版 Velocity 没有别名段，保持空即可
            }
            goAliases = freshAliases;

            // 别名 → 注册名映射（新代理才有；旧代理读完别名列表就结束 → EOF → 保持空）
            Map<String, String> freshAliasIndex = new HashMap<>();
            try {
                int mapCount = in.readInt();
                if (mapCount > 0 && mapCount <= MAX_ALIASES) {
                    for (int i = 0; i < mapCount; i++) {
                        String alias = in.readUTF();
                        String server = in.readUTF();
                        freshAliasIndex.put(alias.toLowerCase(Locale.ROOT), server);
                    }
                }
            } catch (java.io.EOFException eof) {
                // 旧版代理没有该段
            }
            aliasIndex.clear();
            aliasIndex.putAll(freshAliasIndex);

            // 玩法 → 服务器列表（新代理才有；旧代理同样 EOF 跳过）
            Map<String, List<String>> freshModeServers = new HashMap<>();
            try {
                int modeServerCount = in.readInt();
                if (modeServerCount > 0 && modeServerCount <= MAX_MODES) {
                    for (int i = 0; i < modeServerCount; i++) {
                        String modeName = in.readUTF();
                        int serverCount = in.readInt();
                        if (serverCount < 0 || serverCount > MAX_SERVERS) {
                            break;   // 数据异常，放弃剩余部分
                        }
                        List<String> names = new ArrayList<>(serverCount);
                        for (int j = 0; j < serverCount; j++) {
                            names.add(in.readUTF());
                        }
                        freshModeServers.put(modeName, names);
                    }
                }
            } catch (java.io.EOFException eof) {
                // 旧版代理没有该段
            }
            modeServers.clear();
            modeServers.putAll(freshModeServers);

            // 拥挤阈值（由代理 match.yml 的 stats.crowded-percent 下发；旧代理没有该字段 → 保持默认）
            try {
                int percent = in.readInt();
                crowdedPercent = Math.max(0, Math.min(100, percent));
            } catch (java.io.EOFException eof) {
                crowdedPercent = 85;
            }

            // 整个代理在线人数（代理直接用 Velocity 的玩家计数，不求和；旧代理没有该字段 → 保持原值）
            try {
                int proxyCount = in.readInt();
                if (proxyCount >= 0) {
                    proxyOnline = proxyCount;
                }
            } catch (java.io.EOFException eof) {
                proxyOnline = 0;
            }

            // 匹配池人数：黑屋池 / 正常池（旧代理没有该段 → 保持 0，人数变量显示 0）
            try {
                int black = in.readInt();
                int normal = in.readInt();
                blackroomOnline = Math.max(0, black);
                normalOnline = Math.max(0, normal);
            } catch (java.io.EOFException eof) {
                blackroomOnline = 0;
                normalOnline = 0;
            }

            // 每个玩法的黑屋池服务器列表（旧代理没有该段 → 保持空，变量显示离线）
            Map<String, List<String>> freshBlackModeServers = new HashMap<>();
            try {
                int blackModeCount = in.readInt();
                if (blackModeCount > 0 && blackModeCount <= MAX_MODES) {
                    for (int i = 0; i < blackModeCount; i++) {
                        String modeName = in.readUTF();
                        int serverCount = in.readInt();
                        if (serverCount < 0 || serverCount > MAX_SERVERS) {
                            break;   // 数据异常，放弃剩余部分
                        }
                        List<String> names = new ArrayList<>(serverCount);
                        for (int j = 0; j < serverCount; j++) {
                            names.add(in.readUTF());
                        }
                        freshBlackModeServers.put(modeName, names);
                    }
                }
            } catch (java.io.EOFException eof) {
                // 旧版代理没有该段
            }
            blackModeServers.clear();
            blackModeServers.putAll(freshBlackModeServers);

            lastStatsMillis = System.currentTimeMillis();
        } catch (Exception e) {
            getLogger().warning("解析在线人数数据失败: " + e.getMessage());
        }
    }

    /** 指定子服的在线人数；还没有收到数据时返回 0（支持 /go 别名与 Velocity 注册名） */
    public int getOnline(String server) {
        String resolved = resolveServer(server);
        ServerEntry entry = resolved == null ? null : servers.get(resolved);
        return entry == null ? 0 : entry.online();
    }

    /**
     * 指定子服是否在线（Velocity 真正 ping 通）。
     * <ul>
     *   <li>{@code true} = 服务器在线，online 数字可信</li>
     *   <li>{@code false} = 服务器离线 / 网络不通 / 还没收到任何推送</li>
     * </ul>
     */
    public boolean isOnline(String server) {
        String resolved = resolveServer(server);
        ServerEntry entry = resolved == null ? null : servers.get(resolved);
        return entry != null && entry.onlineFlag();
    }

    /** 把变量里的目标解析成 Velocity 注册名：先按 /go 别名（大小写不敏感），再按注册名精确匹配 */
    private String resolveServer(String target) {
        if (target == null || target.isEmpty()) {
            return null;
        }
        String byAlias = aliasIndex.get(target.toLowerCase(Locale.ROOT));
        return byAlias != null ? byAlias : (servers.containsKey(target) ? target : null);
    }

    /**
     * 状态变量的取值（自动识别注册名、/go 别名、玩法名；注册名/别名优先于玩法名）。
     *
     * @return {@link #STATE_OFFLINE} / {@link #STATE_NORMAL} / {@link #STATE_CROWDED} /
     *         {@link #STATE_FULL}；目标未知时返回 -1
     */
    public int getState(String target) {
        String server = resolveServer(target);
        if (server != null) {
            return serverState(server);
        }
        int state = modeState(target);
        return state >= 0 ? state : -1;
    }

    /** 单个子服状态：离线 / 满员 / 拥挤 / 正常 */
    private int serverState(String server) {
        ServerEntry entry = servers.get(server);
        if (entry == null || !entry.onlineFlag()) {
            return STATE_OFFLINE;
        }
        int max = entry.max();
        if (max > 0 && max != Integer.MAX_VALUE) {
            if (entry.online() >= max) {
                return STATE_FULL;
            }
            if (crowdedPercent > 0 && entry.online() * 100L >= (long) max * crowdedPercent) {
                return STATE_CROWDED;
            }
        }
        return STATE_NORMAL;
    }

    /**
     * 玩法状态：
     * <ul>
     *   <li>全部服务器都离线 → 离线（部分离线不影响，仍按其余在线服务器判断）</li>
     *   <li>在线服务器里有未满且不拥挤的 → 正常</li>
     *   <li>在线服务器都满员 → 满员</li>
     *   <li>其余（有未满但全部达到拥挤阈值） → 拥挤</li>
     * </ul>
     *
     * @return 状态码；玩法名未知时返回 -1
     */
    private int modeState(String mode) {
        String real = realModeName(mode);
        List<String> names = real == null ? null : modeServers.get(real);
        if (names == null) {
            // 旧版代理没推服务器列表：退化为聚合段（只能区分"有可用服"与"没有"）
            ModeEntry aggregate = findMode(mode);
            if (aggregate == null) {
                return -1;
            }
            return aggregate.availableServers() > 0 ? STATE_NORMAL : STATE_FULL;
        }
        return stateOf(names);
    }

    /**
     * 玩法黑屋池状态：只看该玩法配置的黑屋服（Java 黑屋 + 基岩黑屋）。
     * <p>全部离线 / 没有配置黑屋服 / 目标不是 pp 玩法名 → 离线。
     *
     * @param mode pp 玩法名（大小写不敏感）
     */
    public int getBlackroomState(String mode) {
        String real = realModeName(mode);
        List<String> names = real == null ? null : blackModeServers.get(real);
        if (names == null || names.isEmpty()) {
            return STATE_OFFLINE;
        }
        return stateOf(names);
    }

    /**
     * 一组服务器的整体状态：
     * 全部离线 → 离线；有未满且不拥挤的 → 正常；全部满员 → 满员；其余 → 拥挤。
     */
    private int stateOf(List<String> names) {
        int onlineServers = 0;
        int normal = 0;
        int crowded = 0;
        for (String name : names) {
            int state = serverState(name);
            if (state == STATE_OFFLINE) {
                continue;
            }
            onlineServers++;
            if (state == STATE_NORMAL) {
                normal++;
            } else if (state == STATE_CROWDED) {
                crowded++;
            }
        }
        if (onlineServers == 0) {
            return STATE_OFFLINE;
        }
        if (normal > 0) {
            return STATE_NORMAL;
        }
        return crowded > 0 ? STATE_CROWDED : STATE_FULL;
    }

    /** 玩法名大小写不敏感解析成配置里的原写法；找不到返回 null */
    private String realModeName(String mode) {
        if (mode == null || mode.isEmpty()) {
            return null;
        }
        if (modeServers.containsKey(mode)) {
            return mode;
        }
        for (String name : modeServers.keySet()) {
            if (name.equalsIgnoreCase(mode)) {
                return name;
            }
        }
        String indexed = modeIndex.get(mode.toLowerCase(Locale.ROOT));
        return indexed != null && modeServers.containsKey(indexed) ? indexed : null;
    }

    /** 按玩法名查聚合缓存（大小写不敏感）；找不到返回 null */
    private ModeEntry findMode(String mode) {
        if (mode == null || mode.isEmpty()) {
            return null;
        }
        ModeEntry entry = modes.get(mode);
        if (entry != null) {
            return entry;
        }
        String real = modeIndex.get(mode.toLowerCase(Locale.ROOT));
        return real == null ? null : modes.get(real);
    }

    /** 该玩法当前<b>在线且未满</b>的服务器数量；未知时返回 0（也接受 /go 别名 / 注册名，按单服计算） */
    public int getModeServerCount(String mode) {
        ModeEntry entry = findMode(mode);
        if (entry != null) {
            return entry.availableServers();
        }
        String server = resolveServer(mode);
        ServerEntry single = server == null ? null : servers.get(server);
        if (single == null || !single.onlineFlag()) {
            return 0;
        }
        int max = single.max();
        return max > 0 && max != Integer.MAX_VALUE && single.online() >= max ? 0 : 1;
    }

    /** 该玩法当前的总在线人数；未知时返回 0（也接受 /go 别名 / 注册名，查该服人数） */
    public int getModeOnline(String mode) {
        ModeEntry entry = findMode(mode);
        if (entry != null) {
            return entry.totalOnline();
        }
        String server = resolveServer(mode);
        return server == null ? 0 : getOnline(server);
    }

    /** target 是否能解析成玩法名 / /go 别名 / Velocity 注册名（无法解析时给玩家显示"✖离线"而不是 0） */
    public boolean isKnownMode(String target) {
        return findMode(target) != null || resolveServer(target) != null;
    }

    /** target 是否是 pp 玩法名（大小写不敏感），用于"只认玩法名"的变量 */
    public boolean isMode(String target) {
        return findMode(target) != null;
    }

    /** 整个代理的在线人数（由 Velocity 直接上报 getPlayerCount，未收到数据时为 0） */
    public int getProxyOnline() {
        return proxyOnline;
    }

    /** 黑屋匹配池的在线玩家数（0 表示当前没有黑屋池玩家 / 尚未收到数据） */
    public int getBlackroomOnline() {
        return blackroomOnline;
    }

    /** 正常匹配池的在线玩家数（0 表示当前没有正常池玩家 / 尚未收到数据） */
    public int getNormalOnline() {
        return normalOnline;
    }

    /**
     * 该玩法<b>黑屋服</b>的当前在线人数（只算黑屋池服务器）。
     *
     * @param mode pp 玩法名（大小写不敏感）
     * @return 在线人数（池在线但没人时为 0）；目标不是 pp 玩法名、没有配置黑屋服、
     *         或黑屋服全部离线时返回 -1（由变量显示"离线"）
     */
    public int getModeBlackroomOnline(String mode) {
        String real = realModeName(mode);
        if (real == null) {
            return -1;
        }
        List<String> names = blackModeServers.get(real);
        if (names == null || names.isEmpty() || !anyOnline(names)) {
            return -1;
        }
        return sumOnline(names);
    }

    /**
     * 该玩法<b>正常池</b>（Java 正常服 + 基岩正常服）的当前在线人数。
     * <p>算法：该玩法全部服务器的在线人数 - 黑屋服在线人数。
     *
     * @param mode pp 玩法名（大小写不敏感）
     * @return 在线人数（池在线但没人时为 0）；目标不是 pp 玩法名、没有配置正常服、
     *         或正常服全部离线时返回 -1（由变量显示"离线"）
     */
    public int getModeNormalOnline(String mode) {
        String real = realModeName(mode);
        if (real == null) {
            return -1;
        }
        List<String> all = modeServers.get(real);
        if (all == null || all.isEmpty()) {
            return -1;
        }
        List<String> black = blackModeServers.getOrDefault(real, List.of());
        List<String> normal = new ArrayList<>(all);
        normal.removeAll(black);
        if (normal.isEmpty() || !anyOnline(normal)) {
            return -1;
        }
        int total = sumOnline(normal);
        return Math.max(0, total);
    }

    /** 一组服务器里是否有任意一台 ping 通 */
    private boolean anyOnline(List<String> names) {
        for (String name : names) {
            if (isOnline(name)) {
                return true;
            }
        }
        return false;
    }

    /** 一组服务器的在线人数之和（只有 ping 通的服务器会贡献非 0 值） */
    private int sumOnline(List<String> names) {
        if (names == null) {
            return 0;
        }
        int sum = 0;
        for (String name : names) {
            sum += getOnline(name);
        }
        return sum;
    }

    /**
     * 目标是否离线（用于在线人数变量：离线时显示"离线"而不是 0）。
     * <ul>
     *   <li>注册名 / /go 别名 → 该服是否未 ping 通</li>
     *   <li>玩法名 → 该玩法是否<b>全部</b>服务器都离线（部分离线仍算在线）</li>
     * </ul>
     * 目标未知时返回 false（由调用方另行判断）。
     */
    public boolean isOffline(String target) {
        String server = resolveServer(target);
        if (server != null) {
            return !isOnline(server);
        }
        return modeState(target) == STATE_OFFLINE;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName();

        // /ppbridge status 自检：控制台也可执行
        if (name.equalsIgnoreCase("ppbridge")) {
            // /ppbridge vanish off —— 退出隐身并恢复原游戏模式
            if (args.length >= 1 && args[0].equalsIgnoreCase("vanish")) {
                if (args.length >= 2 && args[1].equalsIgnoreCase("off")) {
                    disableVanish(sender);
                } else {
                    sender.sendMessage("§7用法：§f/ppbridge vanish off §7—— 退出隐身并恢复原来的游戏模式");
                }
                return true;
            }
            // /ppbridge pp|match|go|hub|lobby <参数...> —— 无冲突转发入口：
            // ppbridge / ppb 这两个名字不会与其它插件撞车，
            // 所以即使本服的 /pp、/go、/hub 命令名被别的插件抢占，NPC 也能用它转发给代理
            if (args.length >= 1 && (args[0].equalsIgnoreCase("pp")
                    || args[0].equalsIgnoreCase("match")
                    || args[0].equalsIgnoreCase("go")
                    || args[0].equalsIgnoreCase("hub")
                    || args[0].equalsIgnoreCase("lobby")
                    || args[0].equalsIgnoreCase("gui")
                    || args[0].equalsIgnoreCase("menu"))) {
                // 参数（可空）：pp/go 空参数表示"列出玩法/别名"，hub 空参数表示"自动挑人少的大厅"
                String payload = args.length >= 2
                        ? String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)).trim()
                        : "";
                if (args[0].equalsIgnoreCase("hub") || args[0].equalsIgnoreCase("lobby")) {
                    return handleForward(sender, "hub", HUB_CHANNEL, payload);
                }
                if (args[0].equalsIgnoreCase("gui") || args[0].equalsIgnoreCase("menu")) {
                    // 总台不需要参数：打开总台即可（平台分流与画界面都由代理决定）
                    return handleForward(sender, "gui", GUI_CHANNEL, "");
                }
                boolean toGo = args[0].equalsIgnoreCase("go");
                return handleForward(sender, toGo ? "go" : "pp",
                        toGo ? GO_CHANNEL : MATCH_CHANNEL, payload);
            }
            return handleStatus(sender);
        }

        // /hub、/lobby：转发给代理，由代理侧按全局视角挑大厅（子服自己不知道别的大厅人数）
        if (name.equalsIgnoreCase("hub") || name.equalsIgnoreCase("lobby")) {
            getLogger().info("收到 /" + name + " 请求，将转发给代理挑选大厅");
            return handleForward(sender, "hub", HUB_CHANNEL, String.join(" ", args).trim());
        }

        // /backlogin（别名 /bl）：小黑屋子服注册了同名命令，但真正换服只有代理做得到，
        // 这里只把"要回登录服"转发上去，小黑屋/登录服/封禁状态全部由代理判断。
        if (name.equalsIgnoreCase("backlogin") || name.equalsIgnoreCase("bl")) {
            getLogger().info("收到 /" + name + " 请求，将转发给代理返回登录服");
            return handleForward(sender, "backlogin", BACKLOGIN_CHANNEL, "");
        }

        // /gui、/menu：总台。平台分流与"弹什么界面"都由代理决定 —— 基岩版由代理直接发原生表单，
        // Java 版由代理回请本服画箱子（代理画不了箱子）。所以这里只把"打开总台"这件事转给代理。
        if (name.equalsIgnoreCase("gui") || name.equalsIgnoreCase("menu")) {
            getLogger().info("收到 /" + name + " 请求，将转发给代理打开总台");
            return handleForward(sender, name.toLowerCase(Locale.ROOT), GUI_CHANNEL, "");
        }

        // /gm1：举报管理台。与 /gui 同理 —— 查库、聚合、平台分流全在代理侧，
        // 子服只负责 Java 版的箱子界面；正常路径下代理直接处理，这里是无冲突入口兜底。
        if (name.equalsIgnoreCase("gm1")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("§c该命令只能由玩家使用。");
                return true;
            }
            getLogger().info("收到 /gm1 请求（玩家 " + player.getName() + "），正在转发给代理打开举报管理台");
            gmGui.requestOpen(player);
            return true;
        }

        // /pp、/go：无参数时同样转发给代理，由代理侧统一处理（列出玩法 / 列出别名），
        // 保证与代理主路径行为一致
        boolean toGo = name.equalsIgnoreCase("go");
        return handleForward(sender, toGo ? "go" : "pp",
                toGo ? GO_CHANNEL : MATCH_CHANNEL, String.join(" ", args).trim());
    }

    /**
     * 处理代理发来的「管理员隐身传送」请求：把管理员设为旁观模式并传送到目标玩家处。
     *
     * <p>为什么这件事只能由子服做：Velocity 层不知道玩家在哪个世界，也无法改变
     * 玩家的游戏模式与隐身状态。子服这边直接传送到目标玩家身上，
     * 就自动落在目标<b>当前所在的世界与坐标</b> —— 不需要代理知道世界名。
     */
    private void handleVanish(byte[] message) {
        final String adminName;
        final String targetName;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            adminName = in.readUTF();
            targetName = in.readUTF();
        } catch (java.io.IOException e) {
            getLogger().warning("收到异常的隐身传送请求，已忽略：" + e.getMessage());
            return;
        }
        // 插件消息回调跑在 Netty 线程上，操作玩家 / 传送必须切回该管理员所属的线程上执行。
        // 不能直接用 Bukkit.getScheduler()（Folia 系服务端会抛 UnsupportedOperationException）；
        // 先在本线程把管理员解析出来再调度：解析不到（已离线 / 跨服）就只记日志跳过，
        // 避免在一个玩家已经不存在的情况下（或在错误的线程上）改玩家状态。
        Player admin = Bukkit.getPlayerExact(adminName);
        if (admin == null) {
            getLogger().info("隐身传送请求到达时管理员「" + adminName + "」已不在本服，忽略");
            return;
        }
        FoliaScheduler.runFor(this, admin, () -> applyVanish(adminName, targetName));
    }

    private void applyVanish(String adminName, String targetName) {
        Player admin = Bukkit.getPlayerExact(adminName);
        Player target = Bukkit.getPlayerExact(targetName);
        if (admin == null || target == null) {
            getLogger().warning("隐身传送失败：管理员「" + adminName + "」或目标「" + targetName
                    + "」不在本服（目标可能已跨服或离线，且本服需安装 VelocityEssentialsBridge）");
            if (admin != null) {
                admin.sendMessage("§c隐身传送失败：目标玩家已经不在本服了。");
            }
            return;
        }
        // 记住原游戏模式，供 /ppbridge vanish off 还原
        previousGameMode.put(admin.getUniqueId(), admin.getGameMode());
        admin.setGameMode(GameMode.SPECTATOR);
        admin.teleport(target);   // 传到目标身上 → 自动落在目标当前所在的世界与位置
        admin.sendMessage("§a已隐身传送到 §f" + target.getName() + "§a 所在的世界 §f"
                + target.getWorld().getName() + "§a。");
        admin.sendMessage("§7退出隐身：§f/ppbridge vanish off§7（或用 §f/gamemode <模式>§7）");
    }

    /**
     * /pptp：把指定玩家传送到执行人所在位置。
     *
     * <p>负载 = 执行人名 + 条数 + 每条玩家名（代理已先把这些人跨服送到本服）。
     * 插件消息回调跑在 Netty 线程，读取位置与传送都必须切回实体所在线程；
     * Folia 系服务端要求"改某个实体的状态"发生在其区域线程上，所以逐个用
     * {@link FoliaScheduler#runFor} 调度，而不是一次性在主线程里全办了。
     */
    private void handleTeleportHere(byte[] message) {
        final String executorName;
        final List<String> targets = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            executorName = in.readUTF();
            int count = in.readInt();
            if (count < 0 || count > 256) {
                getLogger().warning("收到异常的传送请求（条数 " + count + "），已忽略");
                return;
            }
            for (int i = 0; i < count; i++) {
                targets.add(in.readUTF());
            }
        } catch (java.io.IOException e) {
            getLogger().warning("收到异常的传送请求，已忽略：" + e.getMessage());
            return;
        }
        Player executor = Bukkit.getPlayerExact(executorName);
        if (executor == null) {
            getLogger().info("传送请求到达时执行人「" + executorName + "」已不在本服，忽略");
            return;
        }
        FoliaScheduler.runFor(this, executor, () -> {
            Player exec = Bukkit.getPlayerExact(executorName);
            if (exec == null) {
                return;
            }
            org.bukkit.Location dest = exec.getLocation().clone();
            for (String name : targets) {
                Player target = Bukkit.getPlayerExact(name);
                if (target == null) {
                    exec.sendMessage("§c玩家 " + name + " 已不在本服。");
                    continue;
                }
                FoliaScheduler.runFor(this, target, () -> {
                    target.teleport(dest);
                    target.sendMessage("§a你已被传送到 §f" + exec.getName() + "§a 的位置。");
                });
            }
        });
    }

    /** /ppbridge vanish off —— 恢复被隐身传送前的游戏模式 */
    private void disableVanish(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§c该命令只能由玩家使用。");
            return;
        }
        GameMode previous = previousGameMode.remove(player.getUniqueId());
        player.setGameMode(previous == null ? GameMode.SURVIVAL : previous);
        player.sendMessage("§a已退出隐身，游戏模式恢复为 §f" + player.getGameMode().name());
    }

    /**
     * 把一条转发请求发给代理（{@code /pp}、{@code /go} 与无冲突入口 {@code /ppbridge pp|go} 共用）。
     *
     * <p><b>这里的接收日志是有意加的：</b>NPC（Citizens {@code -p}）或插件"以玩家身份"执行的指令
     * 是<b>子服本地派发</b>的，只能靠本插件转发给代理。若点击 NPC 后本服控制台没有"收到"这行，
     * 说明命令根本没到本插件（本插件未启用，或 {@code /pp} 命令名被其它插件抢占），
     * 而不是"转发失败"——这两种原因的排查方向完全不同。
     */
    private boolean handleForward(CommandSender sender, String label, String channel, String payload) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§c该命令只能由玩家使用。");
            return true;
        }
        getLogger().info("收到 /" + label + " 请求（玩家 " + player.getName()
                + "，负载「" + payload + "」），正在转发给代理");
        forward(player, channel, payload);
        return true;
    }

    /**
     * /ppbridge status —— 自检命令，用于确认通道注册、推送接收与 PAPI 挂载情况。
     * 不需要权限（只读信息）。
     */
    private boolean handleStatus(CommandSender sender) {
        sender.sendMessage("§6======== VelocityEssentialsBridge 状态 ========");
        sender.sendMessage("§f出站通道: §ave:match§f, §ave:go§f, §ave:hub§f, §ave:sync§f, §ave:backlogin §7(/bl)§f, §ave:report §7(提交举报)§f, §ave:gui §7(总台请求)§f, §ave:gm §7(举报管理台动作)");
        sender.sendMessage("§f入站通道: §ave:stats §f(在线人数), §ave:vanish §f(管理员隐身传送), §ave:report-gui §f(打开举报界面), §ave:gui-open §f(打开总台箱子), §ave:gm-open §f(打开举报管理台), §ave:gm-punish §f(执行处罚指令)");
        sender.sendMessage("§f转发命令: §a/pp §f(§7含 settings/debug/reload 子命令§f), §a/go §f, §a/hub §7(代理侧)§f, §a/gui §7(总台)");
        sender.sendMessage("§f总台: §a/gui §7(别名 §a/menu§7) —— 一个入口打开「组队 / 举报 / 返回大厅」；"
                + "基岩版由代理发原生表单，Java 版由本插件画箱子（点击后回传代理执行 /zd、/report、/hub）");
        sender.sendMessage("§f举报系统: §a/report §7(别名 §a/r§7、§a/jb§7) §7命令在代理侧 —— "
                + "不带参数列出你当前世界的玩家，带玩家ID查全网在线；界面由本插件绘制");
        sender.sendMessage("§f举报界面: 选人 54 格箱子 / 选类别 27 格箱子；举报提交后由代理广播给在线管理员");
        sender.sendMessage("§f举报管理台: §a/gm1 §7(管理员) —— 第 1 格 = 正在观察的玩家(点击进处罚界面)，"
                + "其余格 = 全部有效举报(点击隐身传送)；处罚指令由本服以控制台身份执行");
        sender.sendMessage("§f处罚口径: §a/tempban <玩家> <时长> <原因>§7、§a/tempbanip§7、§a/ban§7(永久)、§a/tempmute <玩家> 30m 辱骂玩家§7（需本服已安装 LiteBans）");
        sender.sendMessage("§f无冲突转发: §a/ppbridge pp <玩法>§f, §a/ppbridge go <别名>§f, §a/ppbridge hub [编号] §7(命令名被抢占时用这个)");
        sender.sendMessage("§f查询/传送: §a/pplist <玩法>§f, §a/ppplayer <玩家>§f, §a/pptp <玩家> §7(代理侧；隐身传送需目标服装 PPBridge)");
        sender.sendMessage("§f退出隐身: §a/ppbridge vanish off");
        sender.sendMessage("§f即时同步: §a开启 §7(玩家进服时自动请求一次快照)");

        long last = lastStatsMillis;
        if (last == 0L) {
            sender.sendMessage("§f最后推送: §c从未收到"
                    + " §7→ 检查代理是否加载 VelocityEssentials、通道 ve:stats 是否注册、本服是否有玩家在线");
        } else {
            long agoSeconds = (System.currentTimeMillis() - last) / 1000L;
            sender.sendMessage("§f最后推送: §e" + agoSeconds + " 秒前");
        }

        int onlineServers = 0;
        for (ServerEntry entry : servers.values()) {
            if (entry.onlineFlag()) {
                onlineServers++;
            }
        }
        sender.sendMessage("§f子服缓存: §e" + servers.size() + " §f条（其中在线 §a" + onlineServers + "§f）");
        sender.sendMessage("§f玩法缓存: §e" + modes.size() + " §f个 §7" + modes.keySet());
        sender.sendMessage("§f补全数据: §e" + modes.size() + " §f个玩法 / §e" + goAliases.size() + " §f个 /go 别名");
        sender.sendMessage("§fPlaceholderAPI: " + (placeholderApiMounted
                ? "§a已挂载" : "§c未安装（变量不可用）"));
        sender.sendMessage("§6----------------------------------------");
        sender.sendMessage("§7变量没数据时：等一个刷新周期（默认 5s），或用 Velocity 端 §e/ve debug §7查看 ping 状态");
        return true;
    }

    /**
     * Tab 补全：补全数据（玩法名 / 别名）由代理周期性推送过来，见 {@code ve:stats} 负载。
     * <ul>
     *   <li>{@code /pp <玩法>}          → 玩法名（另有 settings / debug / reload 子命令）</li>
     *   <li>{@code /pp settings <key>}  → k</li>
     *   <li>{@code /pp settings k <值>} → on / off</li>
     *   <li>{@code /go <别名>}          → /go 别名</li>
     * </ul>
     * 未知的参数位置返回空列表（不干扰客户端本地补全）。
     */
    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);

        if (name.equals("go")) {
            if (args.length == 1) {
                return filterByPrefix(goAliases, args[0]);
            }
            return List.of();
        }

        if (name.equals("pp")) {
            if (args.length == 1) {
                List<String> options = new ArrayList<>();
                options.add("settings");
                // 管理员子命令只对持有对应权限的玩家可见
                if (sender.hasPermission("admin.velocityessentials.debug")) {
                    options.add("debug");
                }
                if (sender.hasPermission("admin.velocityessentials.reload")) {
                    options.add("reload");
                }
                options.addAll(modes.keySet());
                return filterByPrefix(options, args[0]);
            }
            if (args.length == 2 && isSettingsKeyword(args[0])) {
                return filterByPrefix(List.of("k", "blackroom", "br"), args[1]);
            }
            if (args.length == 3 && isSettingsKeyword(args[0]) && isSettingKey(args[1])) {
                return filterByPrefix(List.of("on", "off"), args[2]);
            }
            return List.of();
        }

        return List.of();
    }

    /** 大小写不敏感的前缀过滤 */
    private List<String> filterByPrefix(List<String> options, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(lower)) {
                result.add(option);
            }
        }
        return result;
    }

    /** 与 Velocity 端 VeCommand 保持一致：settings / sittings 两种拼写都算 */
    private boolean isSettingsKeyword(String arg) {
        return arg.equalsIgnoreCase("settings") || arg.equalsIgnoreCase("sittings");
    }

    /** 与 Velocity 端 VeCommand 保持一致：k / blackroom（简写 br） */
    private boolean isSettingKey(String arg) {
        return arg.equalsIgnoreCase("k") || arg.equalsIgnoreCase("blackroom")
                || arg.equalsIgnoreCase("br");
    }

    /** 把请求负载（负载 + 执行者 UUID）通过指定通道发给代理（总台箱子点击时也走这里） */
    public void forward(Player player, String channel, String payload) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            // 首字段：负载。这一位从始至终都在，旧版代理只读它，行为不受影响。
            out.writeUTF(payload);
            // 次字段：执行者 UUID。追加在末尾，旧版代理读不到这段会直接忽略，保持兼容。
            // 为什么必须由发送方带上身份：在 Velocity 里"来自子服"的插件消息
            // event.getSource() 是 ServerConnection 而不是 Player，代理光看 source
            // 无法知道是谁点的 NPC，会把整条消息丢掉（且不打任何日志，极难排查）。
            out.writeUTF(player.getUniqueId().toString());
            out.flush();
            player.sendPluginMessage(this, channel, buffer.toByteArray());
            getLogger().info("已通过 " + channel + " 转发给代理：玩家 " + player.getName()
                    + "（" + player.getUniqueId() + "），负载「" + payload + "」");
        } catch (Exception e) {
            // 转发失败必须吼出来：这条链路断掉时，玩家点击只会"什么都没发生"，
            // 且代理侧完全收不到任何东西，最难排查
            getLogger().warning("转发请求失败(" + channel + ")：" + e
                    + " —— 若为通道未注册，说明服务器未连代理或出站通道注册失败；"
                    + "玩家 " + player.getName() + "，负载「" + payload + "」");
            player.sendMessage("§c请求发送失败，请稍后再试。");
        }
    }

    /**
     * 向代理发送「即时同步」请求（无负载），让代理立刻回推一份最新快照。
     * 由 {@link JoinSyncListener} 在玩家进服时调用。
     */
    public void requestSync(Player player) {
        try {
            player.sendPluginMessage(this, SYNC_CHANNEL, new byte[0]);
        } catch (Exception e) {
            getLogger().warning("发送即时同步请求失败: " + e.getMessage());
        }
    }
}
