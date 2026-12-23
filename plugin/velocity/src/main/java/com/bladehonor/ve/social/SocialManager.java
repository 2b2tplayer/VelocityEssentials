package com.bladehonor.ve.social;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 全服喊话 / 全服邀请的共享状态：
 * <ul>
 *   <li>邀请记录（谁在什么时候、在哪个服务器、哪个玩法邀请全服）</li>
 *   <li>喊话 / 邀请的冷却</li>
 *   <li>把子服名翻译成玩家可见的「模式名称」（玩法名 → /go 别名 → 服名）</li>
 * </ul>
 */
public final class SocialManager {

    /** 一条还在有效期内的全服邀请（按邀请者 UUID 唯一） */
    public record Pending(UUID senderId, String senderName, String mode,
                          String serverName, long expireAt) {
        public boolean expired() {
            return System.currentTimeMillis() >= expireAt;
        }
    }

    private final VelocityEssentials plugin;
    private final Map<UUID, Pending> invites = new ConcurrentHashMap<>();
    private final Map<UUID, Long> shoutCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> inviteCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> ggCooldownUntil = new ConcurrentHashMap<>();

    public SocialManager(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------
    // 冷却
    // ------------------------------------------------------------------

    public long shoutCooldownRemaining(UUID uuid) {
        Long until = shoutCooldownUntil.get(uuid);
        if (until == null) return 0;
        long left = until - System.currentTimeMillis();
        if (left <= 0) {
            shoutCooldownUntil.remove(uuid);
            return 0;
        }
        return left;
    }

    public void markShout(UUID uuid) {
        long seconds = plugin.getConfig().getShoutCooldownSeconds();
        if (seconds > 0) shoutCooldownUntil.put(uuid, System.currentTimeMillis() + seconds * 1000L);
    }

    public long inviteCooldownRemaining(UUID uuid) {
        Long until = inviteCooldownUntil.get(uuid);
        if (until == null) return 0;
        long left = until - System.currentTimeMillis();
        if (left <= 0) {
            inviteCooldownUntil.remove(uuid);
            return 0;
        }
        return left;
    }

    public void markInvite(UUID uuid) {
        long seconds = plugin.getConfig().getInviteCooldownSeconds();
        if (seconds > 0) inviteCooldownUntil.put(uuid, System.currentTimeMillis() + seconds * 1000L);
    }

    public long ggCooldownRemaining(UUID uuid) {
        Long until = ggCooldownUntil.get(uuid);
        if (until == null) return 0;
        long left = until - System.currentTimeMillis();
        if (left <= 0) {
            ggCooldownUntil.remove(uuid);
            return 0;
        }
        return left;
    }

    public void markGg(UUID uuid) {
        long seconds = plugin.getConfig().getGgCooldownSeconds();
        if (seconds > 0) ggCooldownUntil.put(uuid, System.currentTimeMillis() + seconds * 1000L);
    }

    // ------------------------------------------------------------------
    // 广播过滤：kick-blacklist 里的服务器（登录服 / 小黑屋等）不接收全服消息
    // ------------------------------------------------------------------

    /** 玩家当前所在服务器是否在 kick-blacklist 里（这类服务器不接收全服喊话/公告/邀请） */
    public boolean isBroadcastExcluded(Player player) {
        return player.getCurrentServer()
                .map(server -> plugin.getConfig()
                        .isInKickBlacklist(server.getServerInfo().getName()))
                .orElse(true);
    }

    /** 玩家当前佩戴的称号（legacy & 颜色代码，末尾带一个空格）；没有称号时返回空串 */
    public String titleOf(Player player) {
        if (plugin.getTitleStore() == null) return "";
        String title = plugin.getTitleStore().cached(player.getUniqueId(), player.getUsername());
        if (title == null || title.isBlank()) return "";
        return title + " ";
    }

    /**
     * 把称号套进格式：格式里有 %playertitle% 就替换；没有就自动加在行首，
     * 这样老的 config.yml（没写变量）升级后也能直接显示称号。
     */
    public String applyTitle(Player player, String format) {
        String title = titleOf(player);
        if (title.isEmpty()) return format;
        if (format.contains("%playertitle%")) return format.replace("%playertitle%", title);
        return title + format;
    }

    /** 给所有「未被排除」的在线玩家发送一条消息 */
    public int broadcast(Component message) {
        return broadcast(message, null, -1);
    }

    /**
     * 给所有「未被排除」的在线玩家发送一条消息。
     *
     * @param marqueeText  推给客户端跑马灯的纯文本；为 null 则只发聊天栏
     * @param marqueeColor 跑马灯颜色；{@code marqueeText} 为 null 时忽略
     */
    public int broadcast(Component message, String marqueeText, int marqueeColor) {
        int count = 0;
        for (Player player : plugin.getServer().getAllPlayers()) {
            if (isBroadcastExcluded(player)) continue;
            player.sendMessage(message);
            if (marqueeText != null && marqueeColor >= 0) marquee(player, marqueeText, marqueeColor);
            count++;
        }
        return count;
    }

    /** 单独给某个玩家推一条跑马灯（没装模组 / 功能关闭时自动跳过） */
    public void marquee(Player player, String text, int color) {
        if (plugin.getHwidManager() == null) return;
        plugin.getHwidManager().pushMarquee(player, text, color);
    }

    /**
     * 把带 &amp; 颜色码的文本转成客户端可解析的 § 格式（跑马灯保留全部颜色，
     * 不会用一种颜色覆盖称号 / 名字 / 内容的颜色）。
     */
    public String styled(String legacy) {
        return LegacyComponentSerializer.legacySection()
                .serialize(LegacyComponentSerializer.legacyAmpersand().deserialize(legacy));
    }

    // ------------------------------------------------------------------
    // 邀请记录
    // ------------------------------------------------------------------

    public void createInvite(Player sender, String mode, String serverName) {
        long expireAt = System.currentTimeMillis() + plugin.getConfig().getInviteExpireSeconds() * 1000L;
        invites.put(sender.getUniqueId(),
                new Pending(sender.getUniqueId(), sender.getUsername(), mode, serverName, expireAt));
        // 顺手清掉过期记录，避免 map 越来越大
        invites.values().removeIf(Pending::expired);
    }

    /** 按邀请者名字找还在有效期内的邀请；找不到返回 null */
    public Pending findInvite(String senderName) {
        if (senderName == null) return null;
        for (Pending pending : invites.values()) {
            if (pending.expired()) {
                invites.remove(pending.senderId());
                continue;
            }
            if (pending.senderName().equalsIgnoreCase(senderName)) return pending;
        }
        return null;
    }

    public void removeInvite(UUID senderId) {
        invites.remove(senderId);
    }

    // ------------------------------------------------------------------
    // 模式名称
    // ------------------------------------------------------------------

    /** 子服名 → 玩家看到的模式名：玩法名优先，其次大厅编号，再是 /go 别名，最后退回服务器名 */
    public String modeLabel(String serverName) {
        if (serverName == null || serverName.isBlank()) return "";
        String mode = plugin.getConfig().modeNameOfServer(serverName);
        if (mode != null) return mode;
        // hubs: 编号 → 服务器名，显示成「大厅1」而不是「lobby1」
        for (Map.Entry<String, String> entry : plugin.getConfig().getHubs().entrySet()) {
            if (entry.getValue().equalsIgnoreCase(serverName)) return "大厅" + entry.getKey();
        }
        for (Map.Entry<String, String> entry : plugin.getConfig().getGoServers().entrySet()) {
            if (entry.getValue().equalsIgnoreCase(serverName)) return entry.getKey();
        }
        return serverName;
    }
}
