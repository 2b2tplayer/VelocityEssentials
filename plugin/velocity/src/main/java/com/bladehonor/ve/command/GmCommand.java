package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.form.FormSupport;
import com.bladehonor.ve.form.GmForms;
import com.bladehonor.ve.report.ReportStore;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /gm1} —— 【管理员】举报管理台。
 *
 * <p>一个界面里做完「看举报 → 隐身传送去抓人 → 现场处罚」这条链路：
 * <ul>
 *   <li><b>第 1 格</b> = 当前正在观察的那个玩家的头像（管理员用 {@code /pptp} 传过去之后就被记为"观察中"），
 *       点它打开<b>处罚界面</b>；</li>
 *   <li><b>其余格</b> = 当前全部有效举报（一个被举报人一个头像，附带收到次数与最近一次的信息），
 *       点头像直接 <b>隐身传送</b> 到那个人身上。</li>
 * </ul>
 *
 * <p>按平台分流：基岩版由代理直接发原生表单（{@link GmForms}），Java 版由代理把举报数据
 * 通过 {@code ve:gm-open} 发给你所在的子服，由子服的 PPBridge 画箱子界面（{@code GmGui}）。
 * 处罚指令最终都由<b>子服</b>以控制台身份执行（LiteBans 的 /tempban、/tempbanip、/tempmute、/ban）。
 *
 * <p>查看权限与举报广播一致（{@link com.bladehonor.ve.listener.ReportMessageListener#PERMISSION}）：
 * 能看到举报的人，就是能处理举报的人。
 */
public class GmCommand implements SimpleCommand {

    /** 与举报广播共用：能看到举报的人才能进管理台 */
    public static final String PERMISSION = "admin.velocityessentials.report";

    private final VelocityEssentials plugin;
    /** 管理员 UUID -> 他正在观察（隐身传送过去）的玩家名；第一格头像就是它 */
    private final Map<UUID, String> observed = new ConcurrentHashMap<>();

    public GmCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 记下"某管理员正在观察某玩家"（{@code /pptp} 传送成功时调用） */
    public void markObserved(UUID adminId, String targetName) {
        if (adminId == null || targetName == null || targetName.isEmpty()) {
            return;
        }
        observed.put(adminId, targetName);
    }

    /** 该管理员正在观察的玩家名；没有则返回空串 */
    public String observedOf(UUID adminId) {
        String name = observed.get(adminId);
        return name == null ? "" : name;
    }

    public void clearObserved(UUID adminId) {
        observed.remove(adminId);
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player admin)) {
            source.sendMessage(msg("§c该命令只能由玩家使用。"));
            return;
        }
        openFor(plugin, admin);
    }

    /** 查库+开界面（子服转发 / 代理命令两条入口共用） */
    public static void openFor(VelocityEssentials plugin, Player admin) {
        ReportStore store = plugin.getReportStore();
        if (store == null || !store.isAvailable()) {
            admin.sendMessage(msg(plugin.getConfig().getMessage("gm-store-off")));
            return;
        }
        // 查库放到后台线程，免得慢查询卡住代理事件线程
        store.runAsync(() -> openGui(plugin, admin, store.listActive()));
    }

    /**
     * 打开举报管理台。
     *
     * @param entries 已聚合的有效举报（一个被举报人一条），来自 {@link ReportStore#listActive()}
     */
    private static void openGui(VelocityEssentials plugin, Player admin, List<ReportStore.Entry> entries) {
        String observedName = plugin.getGmCommand().observedOf(admin.getUniqueId());
        if (FormSupport.isBedrock(plugin, admin)
                && GmForms.openList(plugin, admin, observedName, entries)) {
            plugin.getLogger().info("基岩版管理员 {} 打开举报管理台，已在代理侧弹出原生表单",
                    admin.getUsername());
            return;
        }
        if (requestChestGui(plugin, admin, observedName, entries)) {
            return;
        }
        sendChatList(plugin, admin, observedName, entries);
    }

    /** 请管理员所在的子服画举报管理台箱子（Java 版） */
    private static boolean requestChestGui(VelocityEssentials plugin, Player admin, String observedName,
                                           List<ReportStore.Entry> entries) {
        ServerConnection connection = admin.getCurrentServer().orElse(null);
        if (connection == null) {
            return false;
        }
        RegisteredServer server = connection.getServer();
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(admin.getUsername());
            out.writeUTF(observedName);
            out.writeInt(entries.size());
            for (ReportStore.Entry entry : entries) {
                out.writeUTF(entry.targetName());
                out.writeUTF(entry.targetUuid() == null ? "" : entry.targetUuid());
                out.writeInt(entry.count());
                out.writeUTF(plugin.getConfig().getMessage("report-category-" + entry.categoryCode()));
                out.writeUTF(entry.detail() == null ? "" : entry.detail());
                out.writeUTF(entry.serverName() == null ? "" : entry.serverName());
                out.writeLong(entry.lastAt());
            }
            out.flush();
            server.sendPluginMessage(VelocityEssentials.GM_OPEN_CHANNEL, buffer.toByteArray());
            plugin.getLogger().info("管理员 {} 打开举报管理台，已请求子服 {} 绘制界面（{} 条有效举报）",
                    admin.getUsername(), server.getServerInfo().getName(), entries.size());
            return true;
        } catch (Exception e) {
            plugin.getLogger().warn("请求子服打开举报管理台失败（管理员 {}）：{}",
                    admin.getUsername(), e.getMessage());
            return false;
        }
    }

    /** 兜底：管理员还没进任何子服（画不了箱子）时，直接在聊天栏列出举报 */
    private static void sendChatList(VelocityEssentials plugin, Player admin, String observedName,
                                     List<ReportStore.Entry> entries) {
        admin.sendMessage(msg(plugin.getConfig().getMessage("gm-chat-header",
                "count", String.valueOf(entries.size()))));
        if (!observedName.isEmpty()) {
            admin.sendMessage(Component.text("§e正在观察：§f" + observedName + "§7（点下方进入处罚界面）")
                    .append(teleportLink("§7[隐身传送]", observedName)));
        }
        if (entries.isEmpty()) {
            admin.sendMessage(msg(plugin.getConfig().getMessage("gm-chat-empty")));
            return;
        }
        for (ReportStore.Entry entry : entries) {
            admin.sendMessage(Component.text("§c" + entry.targetName() + " §7被举报 §f"
                            + entry.count() + " §7次 · §7最近：§f"
                            + plugin.getConfig().getMessage("report-category-" + entry.categoryCode()))
                    .append(teleportLink(" §a[隐身传送]", entry.targetName())));
        }
    }

    /** 可点击的隐身传送链接（复用 {@code /pptp}） */
    private static Component teleportLink(String label, String targetName) {
        return Component.text(label)
                .clickEvent(ClickEvent.runCommand("/pptp " + targetName))
                .hoverEvent(HoverEvent.showText(Component.text("隐身传送到 " + targetName)));
    }

    /**
     * 把一条处罚指令（LiteBans 的 /tempban 等，不带斜杠）发给管理员所在的子服，
     * 由子服以控制台身份执行 —— 基岩版表单选完原因/时长后走这里。
     */
    public static void dispatchPunish(VelocityEssentials plugin, Player admin, String commandLine) {
        ServerConnection connection = admin.getCurrentServer().orElse(null);
        if (connection == null) {
            admin.sendMessage(msg(plugin.getConfig().getMessage("gm-punish-no-server")));
            return;
        }
        RegisteredServer server = connection.getServer();
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(admin.getUsername());
            out.writeUTF(commandLine);
            out.flush();
            server.sendPluginMessage(VelocityEssentials.GM_PUNISH_CHANNEL, buffer.toByteArray());
            plugin.getLogger().info("管理员 {} 下发处罚指令到子服 {}：{}",
                    admin.getUsername(), server.getServerInfo().getName(), commandLine);
        } catch (Exception e) {
            plugin.getLogger().warn("下发处罚指令失败（管理员 {}，服务器 {}）：{}",
                    admin.getUsername(), server.getServerInfo().getName(), e.getMessage());
            admin.sendMessage(msg(plugin.getConfig().getMessage("gm-punish-failed")));
        }
    }

    /**
     * 以<b>控制台</b>身份把一条处罚指令发给指定子服（举报联动等没有管理员在场的场景）。
     *
     * <p>负载和 {@link #dispatchPunish} 一样是「管理员名 + 指令」，这里管理员名传空串，
     * 子服侧识别为空即改用控制台身份执行。
     */
    public static void dispatchConsolePunish(VelocityEssentials plugin, RegisteredServer server, String commandLine) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF("");
            out.writeUTF(commandLine);
            out.flush();
            server.sendPluginMessage(VelocityEssentials.GM_PUNISH_CHANNEL, buffer.toByteArray());
            plugin.getLogger().info("向子服 {} 下发控制台处罚指令：/{}",
                    server.getServerInfo().getName(), commandLine);
        } catch (Exception e) {
            plugin.getLogger().warn("控制台处罚指令下发失败（服务器 {}）：{}",
                    server.getServerInfo().getName(), e.getMessage());
        }
    }

    /**
     * 处罚执行完的「处理结果反馈」：把该被举报人标记为已处理，并给<b>在线</b>的举报人发一条感谢消息。
     *
     * <p>顺序很关键：先在数据库里取出举报人名单，再把记录标记为已处理（标记后名单就查不到了）。
     * 这两步都跑在 {@link ReportStore} 的单线程后台线程上，天然按提交顺序执行。
     *
     * @param targetName 被处罚的玩家名
     * @param punishLabel 处罚档位文案（如 "封禁 30 天"、"静言 1 小时"），会填进消息里的 %punish%
     */
    public static void notifyReporters(VelocityEssentials plugin, String targetName, String punishLabel) {
        ReportStore store = plugin.getReportStore();
        if (store == null || !store.isAvailable() || targetName == null || targetName.isEmpty()) {
            return;
        }
        String label = punishLabel == null || punishLabel.isEmpty() ? "处罚" : punishLabel;
        store.runAsync(() -> {
            List<UUID> reporters = store.reportersOf(targetName);
            store.markHandled(targetName);
            if (reporters.isEmpty()) {
                return;
            }
            String raw = plugin.getConfig().getMessage("report-thanked",
                    "target", targetName, "punish", label);
            Component message = msg(raw);
            int sent = 0;
            for (UUID id : reporters) {
                Player reporter = plugin.getServer().getPlayer(id).orElse(null);
                if (reporter != null) {
                    reporter.sendMessage(message);
                    sent++;
                }
            }
            plugin.getLogger().info("处罚反馈：{}, {} 名举报人中有 {} 人在线并已收到通知",
                    targetName, reporters.size(), sent);
        });
    }

    private static Component msg(String legacy) {
        if (legacy == null) {
            return Component.empty();
        }
        // 消息文件里找不到键时 getMessage 会原样返回键名；这里统一按 § 颜色码解析
        return LegacyComponentSerializer.legacySection().deserialize(
                legacy.indexOf('\u00A7') >= 0 ? legacy : "§e" + legacy);
    }
}
