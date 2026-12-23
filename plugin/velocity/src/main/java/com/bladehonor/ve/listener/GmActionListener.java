package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.command.GmCommand;
import com.bladehonor.ve.report.ReportStore;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.UUID;

/**
 * 接收子服（PPBridge）发来的举报管理台动作（{@code ve:gm}）。
 *
 * <p>负载 = 动作码 + 动作参数 + 执行者 UUID：
 * <ul>
 *   <li>{@code open} —— 子服侧 {@code /gm1} 兜底转发（命令名被别的插件抢了时走这条），打开举报管理台；</li>
 *   <li>{@code tp &lt;玩家名&gt;} —— 管理员在箱子里点了某个被举报人的头像，
 *       以他本人的身份执行 {@code /pptp <玩家名>}（隐身传送过去）；</li>
 *   <li>{@code handled &lt;玩家名&gt;} —— 该被举报人已经被现场处罚，
 *       把记录标记为已处理，它就不再出现在 {@code /gm1} 列表里；</li>
 *   <li>{@code punished &lt;玩家名&gt;\t&lt;处罚档位&gt;} —— 子服箱子里点完时长按钮后回传，
 *       除了标记已处理，还会给当时在线的举报人发一条「处理结果反馈」。</li>
 * </ul>
 *
 * <p>身份同样靠负载里的 UUID 而不是 {@code event.getSource()}：来自子服的插件消息
 * source 是 {@code ServerConnection} 而不是 Player。
 */
public class GmActionListener {

    private final VelocityEssentials plugin;

    public GmActionListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!event.getIdentifier().getId().equals(VelocityEssentials.GM_CHANNEL.getId())) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(event.getData()))) {
            String action = in.readUTF();
            String payload = in.readUTF();
            UUID senderId = UUID.fromString(in.readUTF());

            Player admin = plugin.getServer().getPlayer(senderId).orElse(null);
            if (admin == null) {
                plugin.getLogger().warn("收到举报管理台动作，但执行者 {} 已不在线，忽略", senderId);
                return;
            }
            String trimmed = action == null ? "" : action.trim().toLowerCase();
            switch (trimmed) {
                case "open" -> {
                    plugin.getLogger().info("举报管理台：玩家 {} 打开 /gm1", admin.getUsername());
                    GmCommand.openFor(plugin, admin);
                }
                case "tp" -> {
                    plugin.getLogger().info("举报管理台：管理员 {} 请求隐身传送到 {}",
                            admin.getUsername(), payload);
                    plugin.getServer().getCommandManager().executeAsync(admin, "ve tp " + payload);
                }
                case "handled" -> {
                    ReportStore store = plugin.getReportStore();
                    if (store != null && store.isAvailable()) {
                        store.runAsync(() -> store.markHandled(payload));
                    }
                    plugin.getGmCommand().clearObserved(admin.getUniqueId());
                    plugin.getLogger().info("举报管理台：管理员 {} 已处理对 {} 的举报",
                            admin.getUsername(), payload);
                }
                case "punished" -> {
                    // 负载 = "<被处罚玩家>\t<处罚档位文案>"：子服点完箱子里的时长按钮后回传
                    String target = payload;
                    String label = "处罚";
                    int tab = payload.indexOf('\t');
                    if (tab >= 0) {
                        target = payload.substring(0, tab);
                        label = payload.substring(tab + 1);
                    }
                    GmCommand.notifyReporters(plugin, target, label);
                    plugin.getGmCommand().clearObserved(admin.getUniqueId());
                    plugin.getLogger().info("举报管理台：管理员 {} 已处罚 {}（{}），将通知在线举报人",
                            admin.getUsername(), target, label);
                }
                default -> plugin.getLogger().warn("收到无法识别的举报管理台动作「{}」（管理员 {}），忽略",
                        action, admin.getUsername());
            }
        } catch (Exception e) {
            plugin.getLogger().warn("解析举报管理台动作失败: {}", e.getMessage());
        }
    }
}
