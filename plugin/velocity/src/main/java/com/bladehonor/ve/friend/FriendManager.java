package com.bladehonor.ve.friend;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.party.PartyManager;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 好友系统的核心：添加 / 接受 / 拒绝 / 列表 / 删除 / 私聊 / 传送 / 设置。
 *
 * <p>关系双向保存在内存 + MySQL（{@link FriendStore}）。好友申请只存在内存里，
 * 超过 {@code Friends.RequestTimeoutSeconds} 秒自动作废。
 *
 * <p>好友传送与组队集合走同一条跨服路径（{@link com.bladehonor.ve.match.MatchManager#markAllowTransfer}），
 * 所以不会被跨服守卫拦下。
 */
public class FriendManager {

    /** 离线好友申请的保留天数（对方上线后投递） */
    private static final long OFFLINE_REQUEST_DAYS = 7;

    private final VelocityEssentials plugin;
    private final FriendStore store;

    /** 玩家 UUID -> 好友 UUID 集合（双向） */
    private final Map<UUID, Set<UUID>> friends = new ConcurrentHashMap<>();
    /** 玩家 UUID -> 最近一次见到的名字（好友是离线时也要能显示名字） */
    private final Map<UUID, String> names = new ConcurrentHashMap<>();
    /** 目标玩家 UUID -> (申请人 UUID -> 过期时间毫秒) */
    private final Map<UUID, Map<UUID, Long>> requests = new ConcurrentHashMap<>();
    /** 玩家 UUID -> 是否接收好友申请 */
    private final Map<UUID, Boolean> allowRequests = new ConcurrentHashMap<>();
    /** 玩家 UUID -> 是否允许好友传送过来 */
    private final Map<UUID, Boolean> allowTeleport = new ConcurrentHashMap<>();
    /** 玩家 UUID -> 最近一次私聊对象（/reply 用） */
    private final Map<UUID, UUID> lastChatPartner = new ConcurrentHashMap<>();

    public FriendManager(VelocityEssentials plugin) {
        this.plugin = plugin;
        this.store = new FriendStore(plugin);
    }

    public void start() {
        store.start();
        FriendStore.Snapshot snapshot = store.loadAll();
        snapshot.names().forEach(names::put);
        snapshot.friends().forEach((owner, set) ->
                friends.computeIfAbsent(owner, k -> ConcurrentHashMap.newKeySet()).addAll(set));
        snapshot.allowRequests().forEach(allowRequests::put);
        snapshot.allowTeleport().forEach(allowTeleport::put);
        plugin.getServer().getScheduler()
                .buildTask(plugin, this::clearExpiredRequests)
                .repeat(5, TimeUnit.SECONDS)
                .schedule();
    }

    public void close() {
        store.close();
    }

    // ---------------------------------------------------------------- 查询

    public boolean isFriend(UUID a, UUID b) {
        Set<UUID> set = friends.get(a);
        return set != null && set.contains(b);
    }

    public Set<UUID> friendsOf(UUID uuid) {
        Set<UUID> set = friends.get(uuid);
        return set == null ? Set.of() : new LinkedHashSet<>(set);
    }

    /** 好友的显示名（离线也能显示） */
    public String nameOf(UUID uuid) {
        String name = names.get(uuid);
        if (name != null) {
            return name;
        }
        return plugin.getServer().getPlayer(uuid).map(Player::getUsername).orElse("未知玩家");
    }

    public boolean allowsRequests(UUID uuid) {
        return allowRequests.getOrDefault(uuid, true);
    }

    public boolean allowsTeleport(UUID uuid) {
        return allowTeleport.getOrDefault(uuid, true);
    }

    /** 别人发给该玩家的、仍在有效期内的好友申请（申请人 UUID 列表） */
    public List<UUID> incomingRequests(UUID target) {
        Map<UUID, Long> pending = requests.get(target);
        if (pending == null) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        return pending.entrySet().stream()
                .filter(entry -> entry.getValue() >= now)
                .map(Map.Entry::getKey)
                .toList();
    }

    /**
     * 玩家上线时投递离线期间收到的好友申请。
     * 离线申请按名字算出的 UUID 记录，这里一并迁移到真实 UUID（兼容基岩版 UUID）。
     */
    public void deliverPendingRequests(Player player) {
        UUID id = player.getUniqueId();
        UUID byName = offlineUuid(player.getUsername());
        if (!byName.equals(id)) {
            Map<UUID, Long> alias = requests.remove(byName);
            if (alias != null && !alias.isEmpty()) {
                requests.computeIfAbsent(id, k -> new ConcurrentHashMap<>()).putAll(alias);
            }
        }
        Map<UUID, Long> pending = requests.get(id);
        if (pending == null || pending.isEmpty()) {
            return;
        }
        VEConfig cfg = plugin.getConfig();
        long now = System.currentTimeMillis();
        // 先清掉过期的申请，再只提示数量：上线时不逐个列出申请人（列表在 /hy 里看）
        pending.entrySet().removeIf(entry -> entry.getValue() < now);
        int count = pending.size();
        if (count <= 0) {
            return;
        }
        player.sendMessage(msg(cfg.getMessage("friend-request-pending-on-join",
                "count", String.valueOf(count))));
    }

    /** 好友申请通知（带同意 / 拒绝按钮） */
    private Component receivedMessage(VEConfig cfg, String requesterName, long seconds) {
        return msg(cfg.getMessage("friend-request-received",
                "player", requesterName,
                "seconds", String.valueOf(seconds)))
                .append(Component.text("  "))
                .append(button(cfg.getMessage("friend-request-accept-button"),
                        NamedTextColor.GREEN, "/hy accept " + requesterName,
                        "同意 " + requesterName + " 的好友申请"))
                .append(Component.text(" "))
                .append(button(cfg.getMessage("friend-request-deny-button"),
                        NamedTextColor.RED, "/hy deny " + requesterName,
                        "拒绝 " + requesterName + " 的好友申请"));
    }

    /** 离线模式下的玩家 UUID（与代理离线 UUID 算法一致） */
    private static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- 添加 / 接受 / 拒绝

    /** 发送好友申请（目标离线也可以，等对方上线后投递） */
    public void add(Player player, String targetName) {
        VEConfig cfg = plugin.getConfig();
        if (targetName == null || targetName.isBlank()) {
            player.sendMessage(msg(cfg.getMessage("friend-add-usage")));
            return;
        }
        String name = targetName.trim();
        Player target = plugin.getServer().getPlayer(name).orElse(null);
        boolean offline = target == null;
        UUID targetId = offline ? offlineUuid(name) : target.getUniqueId();
        String display = offline ? name : target.getUsername();
        // 记住名字：离线申请上线后才能正常显示 / 同意
        names.put(player.getUniqueId(), player.getUsername());
        if (offline) {
            names.putIfAbsent(targetId, name);
        }
        if (targetId.equals(player.getUniqueId())) {
            player.sendMessage(msg(cfg.getMessage("friend-add-self")));
            return;
        }
        if (isFriend(player.getUniqueId(), targetId)) {
            player.sendMessage(msg(cfg.getMessage("friend-already-friend",
                    "player", display)));
            return;
        }
        if (!allowsRequests(targetId)) {
            player.sendMessage(msg(cfg.getMessage("friend-target-requests-disabled",
                    "player", display)));
            return;
        }
        int max = cfg.getFriendMaxFriends();
        if (max > 0 && friendsOf(player.getUniqueId()).size() >= max) {
            player.sendMessage(msg(cfg.getMessage("friend-max", "max", String.valueOf(max))));
            return;
        }
        long timeout = offline
                ? OFFLINE_REQUEST_DAYS * 24L * 60L * 60L
                : cfg.getFriendRequestTimeoutSeconds();
        long expiresAt = System.currentTimeMillis() + timeout * 1000L;
        requests.computeIfAbsent(targetId, k -> new ConcurrentHashMap<>())
                .put(player.getUniqueId(), expiresAt);

        Component sent = msg(cfg.getMessage("friend-request-sent",
                "player", display,
                "seconds", String.valueOf(timeout)));
        if (offline) {
            sent = sent.append(Component.text(" §7（对方当前不在线，上线后会收到）"));
        }
        player.sendMessage(sent);
        if (target != null) {
            target.sendMessage(receivedMessage(cfg, player.getUsername(), timeout));
        }
    }

    /** 接受好友申请（申请人离线也可以，关系会直接落库） */
    public void accept(Player player, String requesterName) {
        VEConfig cfg = plugin.getConfig();
        String name = requesterName == null ? "" : requesterName.trim();
        Player requester = plugin.getServer().getPlayer(name).orElse(null);
        UUID requesterId = requester != null ? requester.getUniqueId() : nameIndex(name);
        Map<UUID, Long> pending = requests.get(player.getUniqueId());
        Long expiresAt = requesterId == null || pending == null ? null : pending.get(requesterId);
        if (expiresAt == null || expiresAt < System.currentTimeMillis()) {
            if (pending != null && requesterId != null) {
                pending.remove(requesterId);
            }
            player.sendMessage(msg(cfg.getMessage("friend-request-none",
                    "player", requesterId == null ? name : nameOf(requesterId))));
            return;
        }
        pending.remove(requesterId);
        String requesterDisplay = requester != null ? requester.getUsername() : nameOf(requesterId);
        link(player.getUniqueId(), player.getUsername(), requesterId, requesterDisplay);
        player.sendMessage(msg(cfg.getMessage("friend-accept-ok",
                "player", requesterDisplay)));
        if (requester != null) {
            requester.sendMessage(msg(cfg.getMessage("friend-accept-notify",
                    "player", player.getUsername())));
        }
    }

    /** 拒绝好友申请 */
    public void deny(Player player, String requesterName) {
        VEConfig cfg = plugin.getConfig();
        Player requester = plugin.getServer().getPlayer(requesterName == null ? "" : requesterName.trim())
                .orElse(null);
        UUID requesterId = requester != null ? requester.getUniqueId() : nameIndex(requesterName);
        Map<UUID, Long> pending = requests.get(player.getUniqueId());
        if (requesterId == null || pending == null || pending.remove(requesterId) == null) {
            player.sendMessage(msg(cfg.getMessage("friend-request-none",
                    "player", String.valueOf(requesterName))));
            return;
        }
        player.sendMessage(msg(cfg.getMessage("friend-deny-ok",
                "player", requester == null ? String.valueOf(requesterName) : requester.getUsername())));
        if (requester != null) {
            requester.sendMessage(msg(cfg.getMessage("friend-deny-notify",
                    "player", player.getUsername())));
        }
    }

    /** 删除好友（双向） */
    public void remove(Player player, String friendName) {
        VEConfig cfg = plugin.getConfig();
        UUID target = resolveFriend(player.getUniqueId(), friendName);
        if (target == null) {
            player.sendMessage(msg(cfg.getMessage("friend-not-friend",
                    "player", String.valueOf(friendName))));
            return;
        }
        String display = nameOf(target);
        unlink(player.getUniqueId(), target);
        player.sendMessage(msg(cfg.getMessage("friend-remove-ok", "player", display)));
        plugin.getServer().getPlayer(target).ifPresent(other ->
                other.sendMessage(msg(cfg.getMessage("friend-remove-notify",
                        "player", player.getUsername()))));
    }

    /** 好友列表（分页） */
    public void list(Player player, int page) {
        VEConfig cfg = plugin.getConfig();
        List<UUID> all = new ArrayList<>(friendsOf(player.getUniqueId()));
        all.sort((a, b) -> nameOf(a).compareToIgnoreCase(nameOf(b)));
        if (all.isEmpty()) {
            player.sendMessage(msg(cfg.getMessage("friend-list-empty")));
            return;
        }
        int pageSize = Math.max(1, cfg.getFriendListPageSize());
        int pages = (all.size() + pageSize - 1) / pageSize;
        int current = Math.min(Math.max(1, page), pages);
        player.sendMessage(msg(cfg.getMessage("friend-list-header",
                "count", String.valueOf(all.size()),
                "page", String.valueOf(current),
                "pages", String.valueOf(pages))));

        int from = (current - 1) * pageSize;
        int to = Math.min(from + pageSize, all.size());
        for (UUID id : all.subList(from, to)) {
            Player online = plugin.getServer().getPlayer(id).orElse(null);
            String server = online == null ? null : online.getCurrentServer()
                    .map(conn -> conn.getServerInfo().getName()).orElse(null);
            String state = online == null
                    ? cfg.getMessage("friend-list-offline")
                    : cfg.getMessage("friend-list-online",
                    "server", cfg.isFriendShowServer() && server != null ? server : "-");

            Component line = Component.text("  - ").color(NamedTextColor.GRAY)
                    .append(Component.text(nameOf(id)).color(online == null
                            ? NamedTextColor.DARK_GRAY : NamedTextColor.GREEN))
                    .append(Component.text("  " + state));
            line = line.append(Component.text("  "))
                    .append(button("[私聊]", NamedTextColor.AQUA,
                            "/fmsg " + nameOf(id) + " ", "给 " + nameOf(id) + " 发私聊"))
                    .append(Component.text(" "));
            if (online != null) {
                line = line.append(button("[传送]", NamedTextColor.LIGHT_PURPLE,
                                "/hy tp " + nameOf(id), "传送到 " + nameOf(id) + " 所在服务器"))
                        .append(Component.text(" "));
            }
            line = line.append(button("[删除]", NamedTextColor.RED,
                    "/hy remove " + nameOf(id), "把 " + nameOf(id) + " 从好友里移除"));
            player.sendMessage(line);
        }
        if (pages > 1) {
            Component nav = Component.text("");
            if (current > 1) {
                nav = nav.append(button("[上一页]", NamedTextColor.AQUA,
                        "/hy list " + (current - 1), "第 " + (current - 1) + " 页"));
            }
            if (current < pages) {
                nav = nav.append(Component.text(" ")).append(button("[下一页]",
                        NamedTextColor.AQUA, "/hy list " + (current + 1), "第 " + (current + 1) + " 页"));
            }
            player.sendMessage(nav);
        }
    }

    // ---------------------------------------------------------------- 私聊

    /** 好友私聊：/msg &lt;好友&gt; &lt;内容&gt; */
    public void msg(Player player, String targetName, String text) {
        VEConfig cfg = plugin.getConfig();
        if (targetName == null || targetName.isBlank() || text == null || text.isBlank()) {
            player.sendMessage(msg(cfg.getMessage("friend-msg-usage")));
            return;
        }
        UUID target = resolveFriend(player.getUniqueId(), targetName);
        if (target == null) {
            player.sendMessage(msg(cfg.getMessage("friend-not-friend", "player", targetName)));
            return;
        }
        Player receiver = plugin.getServer().getPlayer(target).orElse(null);
        if (receiver == null) {
            player.sendMessage(msg(cfg.getMessage("friend-target-offline", "player", targetName)));
            return;
        }
        lastChatPartner.put(player.getUniqueId(), target);
        lastChatPartner.put(target, player.getUniqueId());
        player.sendMessage(msg(cfg.getMessage("friend-msg-sent",
                "player", receiver.getUsername(), "message", text)));
        receiver.sendMessage(msg(cfg.getMessage("friend-msg-received",
                "player", player.getUsername(), "message", text)));
    }

    /** 回复最近一个私聊对象：/reply &lt;内容&gt; */
    public void reply(Player player, String text) {
        VEConfig cfg = plugin.getConfig();
        if (text == null || text.isBlank()) {
            player.sendMessage(msg(cfg.getMessage("friend-reply-usage")));
            return;
        }
        UUID target = lastChatPartner.get(player.getUniqueId());
        if (target == null) {
            player.sendMessage(msg(cfg.getMessage("friend-reply-none")));
            return;
        }
        msg(player, nameOf(target), text);
    }

    // ---------------------------------------------------------------- 传送

    /** 传送到好友所在服务器（好友必须在线且允许被传送） */
    public void teleport(Player player, String friendName) {
        VEConfig cfg = plugin.getConfig();
        UUID target = resolveFriend(player.getUniqueId(), friendName);
        if (target == null) {
            player.sendMessage(msg(cfg.getMessage("friend-not-friend",
                    "player", String.valueOf(friendName))));
            return;
        }
        if (!allowsTeleport(target)) {
            player.sendMessage(msg(cfg.getMessage("friend-tp-denied",
                    "player", nameOf(target))));
            return;
        }
        Player friend = plugin.getServer().getPlayer(target).orElse(null);
        if (friend == null) {
            player.sendMessage(msg(cfg.getMessage("friend-target-offline",
                    "player", nameOf(target))));
            return;
        }
        String targetServer = friend.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName()).orElse(null);
        String current = player.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName()).orElse(null);
        if (targetServer == null) {
            player.sendMessage(msg(cfg.getMessage("friend-tp-denied",
                    "player", friend.getUsername())));
            return;
        }
        if (targetServer.equals(current)) {
            player.sendMessage(msg(cfg.getMessage("friend-tp-same-server",
                    "player", friend.getUsername())));
            return;
        }
        RegisteredServer server = friend.getCurrentServer()
                .map(ServerConnection::getServer).orElse(null);
        if (server == null) {
            player.sendMessage(msg(cfg.getMessage("friend-tp-fail")));
            return;
        }
        UUID id = player.getUniqueId();
        plugin.getMatchManager().markAllowTransfer(id);
        player.createConnectionRequest(server).connectWithIndication()
                .whenComplete((ok, error) -> {
                    plugin.getMatchManager().unmarkAllowTransfer(id);
                    boolean success = error == null && Boolean.TRUE.equals(ok);
                    if (success) {
                        player.sendMessage(msg(cfg.getMessage("friend-tp-ok",
                                "player", friend.getUsername())));
                    } else {
                        player.sendMessage(msg(cfg.getMessage("friend-tp-fail")));
                    }
                });
    }

    // ---------------------------------------------------------------- 设置

    public void settings(Player player, String key, String value) {
        VEConfig cfg = plugin.getConfig();
        boolean requests = allowsRequests(player.getUniqueId());
        boolean teleport = allowsTeleport(player.getUniqueId());
        if (key == null) {
            player.sendMessage(msg(cfg.getMessage("friend-settings-header")));
            player.sendMessage(msg(cfg.getMessage("friend-settings-allow-requests",
                    "state", cfg.getMessage(requests ? "party-state-on" : "party-state-off")))
                    .append(Component.text("  "))
                    .append(button("[开启]", NamedTextColor.GREEN,
                            "/hy settings requests on", "允许别人加你好友"))
                    .append(Component.text(" "))
                    .append(button("[关闭]", NamedTextColor.RED,
                            "/hy settings requests off", "不接收好友申请")));
            player.sendMessage(msg(cfg.getMessage("friend-settings-allow-teleport",
                    "state", cfg.getMessage(teleport ? "party-state-on" : "party-state-off")))
                    .append(Component.text("  "))
                    .append(button("[开启]", NamedTextColor.GREEN,
                            "/hy settings teleport on", "允许好友传送到你身边"))
                    .append(Component.text(" "))
                    .append(button("[关闭]", NamedTextColor.RED,
                            "/hy settings teleport off", "禁止好友传送到你身边")));
            return;
        }
        Boolean on = switch (String.valueOf(value).toLowerCase(java.util.Locale.ROOT)) {
            case "on", "true", "yes", "1", "开", "开启" -> Boolean.TRUE;
            case "off", "false", "no", "0", "关", "关闭" -> Boolean.FALSE;
            default -> null;
        };
        if (on == null) {
            player.sendMessage(msg(cfg.getMessage("friend-settings-usage")));
            return;
        }
        switch (key) {
            case "requests" -> requests = on;
            case "teleport" -> teleport = on;
            default -> {
                player.sendMessage(msg(cfg.getMessage("friend-settings-usage")));
                return;
            }
        }
        allowRequests.put(player.getUniqueId(), requests);
        allowTeleport.put(player.getUniqueId(), teleport);
        store.saveSettings(player.getUniqueId(), requests, teleport);
        player.sendMessage(msg(cfg.getMessage("friend-settings-changed",
                "requests", cfg.getMessage(requests ? "party-state-on" : "party-state-off"),
                "teleport", cfg.getMessage(teleport ? "party-state-on" : "party-state-off"))));
    }

    // ---------------------------------------------------------------- 上线下线通知

    /** 好友上线时通知其在线好友 */
    public void notifyFriendsOnline(Player player) {
        VEConfig cfg = plugin.getConfig();
        if (!cfg.isFriendNotifyOnJoin()) {
            return;
        }
        String server = player.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName()).orElse(null);
        for (UUID id : friendsOf(player.getUniqueId())) {
            Player friend = plugin.getServer().getPlayer(id).orElse(null);
            if (friend == null) {
                continue;
            }
            friend.sendMessage(msg(cfg.getMessage("friend-notify-join",
                    "player", player.getUsername(),
                    "server", cfg.isFriendShowServer() && server != null ? server : "-")));
        }
    }

    /** 好友跨服时通知其在线好友 */
    public void notifyFriendsSwitch(Player player) {
        VEConfig cfg = plugin.getConfig();
        if (!cfg.isFriendNotifyOnServerSwitch()) {
            return;
        }
        String server = player.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName()).orElse(null);
        if (server == null) {
            return;
        }
        for (UUID id : friendsOf(player.getUniqueId())) {
            Player friend = plugin.getServer().getPlayer(id).orElse(null);
            if (friend != null) {
                friend.sendMessage(msg(cfg.getMessage("friend-notify-switch",
                        "player", player.getUsername(), "server", server)));
            }
        }
    }

    // ---------------------------------------------------------------- 内部

    private void link(UUID a, String aName, UUID b, String bName) {
        names.put(a, aName);
        names.put(b, bName);
        friends.computeIfAbsent(a, k -> ConcurrentHashMap.newKeySet()).add(b);
        friends.computeIfAbsent(b, k -> ConcurrentHashMap.newKeySet()).add(a);
        store.add(a, aName, b, bName);
    }

    private void unlink(UUID a, UUID b) {
        Set<UUID> aSet = friends.get(a);
        if (aSet != null) {
            aSet.remove(b);
        }
        Set<UUID> bSet = friends.get(b);
        if (bSet != null) {
            bSet.remove(a);
        }
        store.remove(a, b);
    }

    /** 按名字在好友列表里找：先精确匹配、再忽略大小写 */
    private UUID resolveFriend(UUID owner, String name) {
        if (name == null) {
            return null;
        }
        String target = name.trim();
        UUID fallback = null;
        for (UUID id : friendsOf(owner)) {
            String display = nameOf(id);
            if (display.equals(target)) {
                return id;
            }
            if (display.equalsIgnoreCase(target)) {
                fallback = id;
            }
        }
        return fallback;
    }

    /** 已经断开连接的玩家名 -> UUID（从内存名字表里找） */
    private UUID nameIndex(String name) {
        if (name == null) {
            return null;
        }
        for (Map.Entry<UUID, String> entry : names.entrySet()) {
            if (entry.getValue().equalsIgnoreCase(name.trim())) {
                return entry.getKey();
            }
        }
        return null;
    }

    private void clearExpiredRequests() {
        long now = System.currentTimeMillis();
        for (Map<UUID, Long> pending : requests.values()) {
            pending.entrySet().removeIf(entry -> entry.getValue() < now);
        }
        requests.entrySet().removeIf(entry -> entry.getValue().isEmpty());
    }

    private Component button(String label, NamedTextColor color, String command, String hover) {
        return Component.text(label).color(color)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover).color(NamedTextColor.GRAY)));
    }

    private static Component msg(String legacy) {
        return PartyManager.msg(legacy);
    }

    /** 给 UI 层用的只读快照：玩家 UUID -> 名字 */
    public Map<UUID, String> nameSnapshot() {
        return Collections.unmodifiableMap(new HashMap<>(names));
    }
}
