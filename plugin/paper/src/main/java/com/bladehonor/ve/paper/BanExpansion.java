package com.bladehonor.ve.paper;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 封禁信息变量（以 {@code %ban_} 开头），给 ban 服（小黑屋）显示封禁详情用。
 *
 * <table>
 *   <tr><th>变量</th><th>含义</th><th>示例</th></tr>
 *   <tr><td>{@code %ban_id%}</td><td>封禁记录 ID</td><td>84</td></tr>
 *   <tr><td>{@code %ban_reason%}</td><td>封禁原因</td><td>使用作弊程序</td></tr>
 *   <tr><td>{@code %ban_operator%}</td><td>操作人名字</td><td>Console / Steve</td></tr>
 *   <tr><td>{@code %ban_operator_uuid%}</td><td>操作人 UUID</td><td>…</td></tr>
 *   <tr><td>{@code %ban_time%}</td><td>封禁时间</td><td>2026-10-18 21:05:06</td></tr>
 *   <tr><td>{@code %ban_until%}</td><td>解封时间（永久 → 配置文案）</td><td>2026-10-25 21:05:06</td></tr>
 *   <tr><td>{@code %ban_remaining%}</td><td>剩余时间（中文）</td><td>6天23小时5分</td></tr>
 *   <tr><td>{@code %ban_countdown%}</td><td>倒计时（可放进计分板每秒刷新）</td><td>6天 23:05:06</td></tr>
 *   <tr><td>{@code %ban_duration%}</td><td>本次封禁总时长</td><td>7天</td></tr>
 *   <tr><td>{@code %ban_active%}</td><td>是否处于封禁中</td><td>1 / 0</td></tr>
 *   <tr><td>{@code %ban_ipban%}</td><td>是否 IP 封禁</td><td>1 / 0</td></tr>
 *   <tr><td>{@code %ban_scope%}</td><td>生效范围（{@code *} 显示为"全服"）</td><td>全服</td></tr>
 *   <tr><td>{@code %ban_player%}</td><td>被封玩家名</td><td>Steve</td></tr>
 *   <tr><td>{@code %ban_exists%}</td><td>是否查到了封禁记录</td><td>1 / 0</td></tr>
 * </table>
 *
 * <p>默认查"当前玩家"；写成 {@code %ban_reason:Steve%} 可以查指定玩家。
 * 查不到记录时统一返回配置的 {@code ban-format.empty}（默认空字符串），
 * 这样计分板不会出现 "null" 或 "0秒" 之类的东西。
 */
public class BanExpansion extends PlaceholderExpansion {

    private final VEBridgePlugin plugin;
    private final BanStore store;

    public BanExpansion(VEBridgePlugin plugin, BanStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    @Override
    public String getIdentifier() {
        return "ban";
    }

    @Override
    public String getAuthor() {
        return "bladehonor";
    }

    @Override
    public String getVersion() {
        return "1.0.0";
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        if (params == null || params.isEmpty()) {
            return null;
        }
        // key 或 key:玩家名
        String key;
        String nameArg = null;
        int split = params.indexOf(':');
        if (split < 0) {
            key = params.toLowerCase(Locale.ROOT);
        } else {
            key = params.substring(0, split).toLowerCase(Locale.ROOT);
            nameArg = params.substring(split + 1).trim();
        }

        UUID uuid;
        String playerName;
        if (nameArg != null && !nameArg.isEmpty()) {
            OfflinePlayer target = Bukkit.getOfflinePlayer(nameArg);
            if (target == null || target.getUniqueId() == null) {
                return empty();
            }
            uuid = target.getUniqueId();
            playerName = nameArg;
        } else {
            if (player == null || player.getUniqueId() == null) {
                return empty();
            }
            uuid = player.getUniqueId();
            playerName = player.getName();
        }

        // 数据由代理查库后推送过来，这里只读本地缓存（IP 匹配已在代理侧完成）
        BanStore.BanInfo info = store.get(uuid);
        long now = System.currentTimeMillis();

        // 今日封禁人数：与玩家无关，直接读代理推送的缓存
        if (key.equals("today") || key.equals("today_count") || key.equals("bantoday")) {
            return String.valueOf(store.todayCount());
        }

        return switch (key) {
            case "exists" -> info != null ? "1" : "0";
            case "id" -> info == null ? empty() : String.valueOf(info.id());
            case "reason" -> info == null ? empty() : nullToEmpty(info.reason());
            case "operator", "banned_by", "by" -> info == null ? empty() : nullToEmpty(info.operatorName());
            case "operator_uuid", "banned_by_uuid" -> info == null ? empty() : nullToEmpty(info.operatorUuid());
            case "player", "name" -> playerName == null ? empty() : playerName;
            case "active" -> info == null ? "0" : (info.active(now) ? "1" : "0");
            case "ipban" -> info == null ? "0" : (info.ipban() ? "1" : "0");
            case "scope" -> info == null ? empty() : scopeText(info.scope());
            case "time" -> info == null ? empty() : formatTime(info.time());
            case "until" -> {
                if (info == null) {
                    yield empty();
                }
                yield info.permanent() ? permanentText() : formatTime(info.until());
            }
            case "duration" -> info == null ? empty() : durationText(info.time(), info.until());
            case "remaining" -> info == null ? empty() : remainingText(info.until(), now);
            case "countdown" -> info == null ? empty() : countdownText(info.until(), now);
            default -> null;
        };
    }

    // -------------------------------------------------------------- 格式化

    private String empty() {
        return plugin.getConfig().getString("ban-format.empty", "");
    }

    private String permanentText() {
        return plugin.getConfig().getString("ban-format.permanent", "永久");
    }

    private String datePattern() {
        return plugin.getConfig().getString("ban-format.date-pattern", "yyyy-MM-dd HH:mm:ss");
    }

    private String formatTime(long millis) {
        if (millis <= 0) {
            return empty();
        }
        ZoneId zone = ZoneId.of(plugin.getConfig().getString("ban-format.timezone", "Asia/Shanghai"));
        return DateTimeFormatter.ofPattern(datePattern()).withZone(zone)
                .format(Instant.ofEpochMilli(millis));
    }

    private String scopeText(String scope) {
        if (scope == null || scope.isBlank() || "*".equals(scope.trim())) {
            return "全服";
        }
        return scope;
    }

    /** 中文剩余时间：6天23小时5分；不足 1 分钟显示秒 */
    private String remainingText(long until, long now) {
        if (until <= 0) {
            return permanentText();
        }
        long ms = until - now;
        if (ms <= 0) {
            return "已到期";
        }
        long sec = ms / 1000;
        long days = sec / 86400;
        long hours = (sec % 86400) / 3600;
        long minutes = (sec % 3600) / 60;
        long seconds = sec % 60;

        StringBuilder sb = new StringBuilder();
        if (days > 0) {
            sb.append(days).append('天');
        }
        if (hours > 0) {
            sb.append(hours).append('小');
            sb.append('时');
        }
        if (minutes > 0) {
            sb.append(minutes).append('分');
        }
        if (sb.isEmpty() || seconds > 0) {
            sb.append(seconds).append('秒');
        }
        return sb.toString();
    }

    /** 倒计时：6天 23:05:06 / 23:05:06（适合放计分板，宽度相对稳定） */
    private String countdownText(long until, long now) {
        if (until <= 0) {
            return permanentText();
        }
        long ms = until - now;
        if (ms <= 0) {
            return "00:00:00";
        }
        long sec = ms / 1000;
        long days = sec / 86400;
        long hours = (sec % 86400) / 3600;
        long minutes = (sec % 3600) / 60;
        long seconds = sec % 60;
        String clock = String.format("%02d:%02d:%02d", hours, minutes, seconds);
        return days > 0 ? days + "天 " + clock : clock;
    }

    /** 本次封禁总时长 */
    private String durationText(long time, long until) {
        if (until <= 0) {
            return permanentText();
        }
        long ms = until - time;
        if (ms <= 0) {
            return empty();
        }
        long days = TimeUnit.MILLISECONDS.toDays(ms);
        long hours = TimeUnit.MILLISECONDS.toHours(ms) % 24;
        long minutes = TimeUnit.MILLISECONDS.toMinutes(ms) % 60;
        StringBuilder sb = new StringBuilder();
        if (days > 0) {
            sb.append(days).append('天');
        }
        if (hours > 0) {
            sb.append(hours).append("小时");
        }
        if (minutes > 0 && days == 0) {
            sb.append(minutes).append('分');
        }
        return sb.isEmpty() ? empty() : sb.toString();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
