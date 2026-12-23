package com.bladehonor.ve.social;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.ban.BanSyncListener;
import com.velocitypowered.api.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.time.Duration;
import java.util.List;

/**
 * 定时全服公告（原 SimpleAnnouncement 的等价实现）。
 *
 * <p>配置在 config.yml 的 {@code social.auto-announce}：
 * {@code interval-seconds} 是每条公告的间隔，{@code messages} 按顺序循环发送；
 * 每条都按 MiniMessage 解析（不含 &lt; 标签时退回 &amp; 颜色代码）。
 * 与全服喊话/邀请一致，<b>kick-blacklist 里的服务器不接收</b>。
 */
public final class AnnouncementManager {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();

    private final VelocityEssentials plugin;
    private ScheduledTask task;
    private int nextIndex;

    public AnnouncementManager(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 启动（或重载后重启）定时任务 */
    public void start() {
        stop();
        var cfg = plugin.getConfig();
        List<String> messages = cfg.getAutoAnnounceMessages();
        if (!cfg.isAutoAnnounceEnabled() || messages.isEmpty()) {
            plugin.getLogger().info("定时公告未启用（enabled={}，条数={}）",
                    cfg.isAutoAnnounceEnabled(), messages.size());
            return;
        }
        long interval = cfg.getAutoAnnounceIntervalSeconds();
        nextIndex = 0;
        task = plugin.getServer().getScheduler()
                .buildTask(plugin, this::sendNext)
                .delay(Duration.ofSeconds(interval))
                .repeat(Duration.ofSeconds(interval))
                .schedule();
        plugin.getLogger().info("定时公告已启动：{} 条，每 {} 秒一条", messages.size(), interval);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    private void sendNext() {
        List<String> messages = plugin.getConfig().getAutoAnnounceMessages();
        if (messages.isEmpty()) return;
        String raw = messages.get(nextIndex % messages.size());
        nextIndex++;
        // 代理侧变量：%ban_today% = 今日封禁人数（数据由 BanSyncListener 定时查 LiteBans 维护）
        BanSyncListener ban = plugin.getBanSyncListener();
        if (ban != null) {
            raw = ban.replaceTodayPlaceholder(raw);
        }
        Component component = raw.indexOf('<') >= 0
                ? MINI.deserialize(raw)
                : LEGACY.deserialize(raw);
        plugin.getSocialManager().broadcast(component);
    }
}
