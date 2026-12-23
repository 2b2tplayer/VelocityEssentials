package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.command.VeTeleportCommand;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.report.ReportStore;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 玩家举报：接收子服 PPBridge 通过 {@code ve:report} 提交的举报，广播给全服在线管理员。
 *
 * <p>负载 = 被举报人名 + 类别代号 + 原因(可空) + 举报人 UUID（四个 UTF）。
 * 身份跟着负载走而不是靠 {@code event.getSource()}：来自子服的插件消息 source 是
 * {@link ServerConnection} 而非 {@link Player}，只看 source 认不出举报人。
 *
 * <p>广播消息里附带 {@link VeTeleportCommand#teleportLink(String)} —— 点一下就以管理员自己的
 * 身份执行 {@code /pptp <被举报人>}，隐身后直接落到对方所在的服务器与世界。
 * 点击需要管理员额外持有 {@code admin.velocityessentials.teleport} 权限。
 *
 * <p>报警只有落在"能看到的人"手里才有意义：所以只要有权限的在线管理员一个都没有，
 * 就把这件事写进控制台 WARN，避免举报被静默吞掉。
 *
 * <p>配置了数据库时，举报还会同时写入 {@link ReportStore}（{@code /gm1} 的列表与超时清理
 * 都建立在它上面）；一个举报人同时最多保留 3 个不同被举报人的进行中举报，超出的会被拒绝。
 */
public class ReportMessageListener {

    /** 能收到举报广播的权限节点 */
    public static final String PERMISSION = "admin.velocityessentials.report";

    private final VelocityEssentials plugin;

    public ReportMessageListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!event.getIdentifier().getId().equals(VelocityEssentials.REPORT_CHANNEL.getId())) {
            return;
        }
        // 标记已处理，避免这条消息再被转发出去
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        String targetName;
        String categoryCode;
        String detail;
        UUID reporterId;
        try (DataInputStream in =
                     new DataInputStream(new ByteArrayInputStream(event.getData()))) {
            targetName = in.readUTF();
            categoryCode = in.readUTF();
            detail = in.readUTF();
            reporterId = UUID.fromString(in.readUTF());
        } catch (Exception e) {
            plugin.getLogger().warn("解析举报数据失败：{}", e.getMessage());
            return;
        }

        Player reporter = plugin.getServer().getPlayer(reporterId).orElse(null);
        String reporterName = reporter == null ? "未知玩家" : reporter.getUsername();
        String serverName = event.getSource() instanceof ServerConnection conn
                ? conn.getServerInfo().getName()
                : "未知服务器";
        // 被举报人此刻在线时顺手带上 UUID，子服画头像时能拿到皮肤（不在线也没关系）
        String targetUuid = plugin.getServer().getPlayer(targetName)
                .map(Player::getUniqueId)
                .map(UUID::toString)
                .orElse("");

        submit(plugin, reporterId, reporterName, targetName, targetUuid,
                categoryCode, detail, serverName);
    }

    /**
     * 受理一条举报：先过存储与限额（每人同时最多 {@code report.max-active-per-reporter} 个不同被举报人），
     * 通过后再广播给在线管理员。
     *
     * <p>子服箱子界面（{@code ve:report}）与基岩版表单（{@link com.bladehonor.ve.form.ReportForms}）
     * 都走这里，所以两条入口的限额口径、管理员收到的消息完全一致。
     *
     * <p>没配置数据库（{@link ReportStore#isAvailable()} 为 false）时<b>不限额</b>，直接广播 ——
     * 存储只是增强，不能因为它没配起来就把举报功能一起关掉。
     */
    public static void submit(VelocityEssentials plugin, UUID reporterId, String reporterName, String targetName,
                              String targetUuid, String categoryCode, String detail, String serverName) {
        plugin.getLogger().info("举报受理：{} -> {}（{}）", reporterName, targetName, categoryCode);
        // 环境检测封禁与举报存储无关：先触发，避免存储限额/入库失败时把秒封逻辑吞掉
        autoBanByReport(plugin, targetName);
        ReportStore store = plugin.getReportStore();
        if (store == null || !store.isAvailable()) {
            broadcast(plugin, reporterName, targetName, categoryCode, detail, serverName);
            return;
        }
        // 查库放到后台线程：代理事件线程不做阻塞 IO
        store.runAsync(() -> {
            boolean accepted = store.record(reporterId, reporterName, targetName, targetUuid,
                    categoryCode, detail, serverName);
            if (!accepted) {
                Player reporter = plugin.getServer().getPlayer(reporterId).orElse(null);
                if (reporter != null) {
                    reporter.sendMessage(msg(plugin.getConfig().getMessage("report-limit-reached",
                            "limit", String.valueOf(plugin.getConfig().getReportMaxActivePerReporter()))));
                }
                plugin.getLogger().info("举报未受理：{} 进行中的举报已达上限（{} 个不同被举报人）",
                        reporterName, plugin.getConfig().getReportMaxActivePerReporter());
                return;
            }
            broadcast(plugin, reporterName, targetName, categoryCode, detail, serverName);
        });
    }

    /**
     * 举报即封禁（{@code hwid.ban-on-report} 开启时生效）：
     * 把被举报人的 HWID 加入黑名单并踢下线，换小号也进不来。
     */
    private static void autoBanByReport(VelocityEssentials plugin, String targetName) {
        if (plugin.getHwidManager() == null) {
            return;
        }
        plugin.getServer().getScheduler()
                .buildTask(plugin, () -> plugin.getHwidManager().onReport(targetName))
                .schedule();
    }

    /**
     * 把一条举报广播给所有持有 {@link #PERMISSION} 的在线管理员。
     *
     * <p>子服提交（{@code ve:report}）与基岩版表单提交（{@link com.bladehonor.ve.form.ReportForms}）
     * 共用这一份逻辑 —— 两条入口的玩家看到的管理员消息、可点击的 [隐身传送] 完全一致。
     *
     * @param categoryCode 类别代号（cheat/abuse/grief/other），文案在消息文件里翻译
     * @param detail       补充说明，可为空串
     * @param serverName   举报发生时举报人所在的子服名
     */
    public static void broadcast(VelocityEssentials plugin, String reporterName, String targetName,
                                 String categoryCode, String detail, String serverName) {
        VEConfig config = plugin.getConfig();
        // 类别代号在消息文件里翻译（report-category-cheat 等），改文案不用改代码
        String category = config.getMessage("report-category-" + categoryCode);
        Component line = msg(config.getMessage("report-broadcast",
                "reporter", reporterName, "target", targetName,
                "category", category, "server", serverName))
                .append(Component.text(" "))
                .append(VeTeleportCommand.teleportLink(targetName));

        List<Player> receivers = new ArrayList<>();
        for (Player online : plugin.getServer().getAllPlayers()) {
            if (online.hasPermission(PERMISSION)) {
                receivers.add(online);
            }
        }
        Component detailLine = detail == null || detail.isBlank()
                ? null
                : msg(config.getMessage("report-detail", "detail", detail));
        for (Player admin : receivers) {
            admin.sendMessage(line);
            if (detailLine != null) {
                admin.sendMessage(detailLine);
            }
        }

        plugin.getLogger().info("收到举报：{} 举报 {}（{}，服务器 {}）原因：{}",
                reporterName, targetName, category, serverName,
                detail == null || detail.isBlank() ? "无" : detail);
        if (receivers.isEmpty()) {
            plugin.getLogger().warn("当前没有在线管理员持有 {} 权限，这条举报只有控制台能看到："
                    + "{} 举报 {}（{}）", PERMISSION, reporterName, targetName, category);
        }
    }

    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
