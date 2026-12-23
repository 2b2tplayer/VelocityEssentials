package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.form.ReportForms;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 基岩版举报的"当前世界玩家"名单回传通道（{@code ve:report-list}）：子服 -&gt; 代理。
 *
 * <p>Java 版玩家的"选人界面"是子服直接画的箱子 HUD，代理不参与。
 * 基岩版要的是原生表单，而表单必须由装了 Floodgate 的<b>代理</b>来发（子服一般没有 Floodgate），
 * 于是这一轮绕行：代理请求名单 → 子服把（世界名 + 玩家名 + UUID）发回来 → 代理渲染成表单。
 * 世界玩家列表这份数据仍然只有子服拿得到，所以数据源没有变，变的只是界面载体。
 *
 * <p>负载 = 举报人名 + 世界名 + 玩家条数 + 每条（名字、UUID 两个 UTF）。
 */
public class ReportListListener {

    private final VelocityEssentials plugin;

    public ReportListListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!event.getIdentifier().getId().equals(VelocityEssentials.REPORT_LIST_CHANNEL.getId())) {
            return;
        }
        // 标记已处理，避免这条消息再被转发出去
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        String reporterName;
        String worldName;
        List<ReportForms.Entry> entries = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(event.getData()))) {
            reporterName = in.readUTF();
            worldName = in.readUTF();
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                UUID uuid;
                try {
                    uuid = UUID.fromString(in.readUTF());
                } catch (IllegalArgumentException e) {
                    uuid = null;
                }
                entries.add(new ReportForms.Entry(name, uuid));
            }
        } catch (Exception e) {
            plugin.getLogger().warn("解析举报玩家名单失败：{}", e.getMessage());
            return;
        }

        Player reporter = plugin.getServer().getPlayer(reporterName).orElse(null);
        if (reporter == null) {
            // 名单回来时举报人已经离线或跨服了，表单没必要再弹
            plugin.getLogger().info("举报名单到达时玩家 {} 已不在线，忽略", reporterName);
            return;
        }

        String serverName = event.getSource() instanceof ServerConnection conn
                ? conn.getServerInfo().getName()
                : "未知服务器";
        plugin.getLogger().info("收到子服 {} 回报的世界玩家名单（{}，{} 人），准备给基岩版玩家 {} 弹选人表单",
                serverName, worldName, entries.size(), reporterName);

        ReportForms.openTargetSelect(plugin, reporter, worldName, entries);
    }
}
