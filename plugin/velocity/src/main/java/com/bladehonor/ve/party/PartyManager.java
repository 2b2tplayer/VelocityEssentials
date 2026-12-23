package com.bladehonor.ve.party;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.match.MatchManager;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 队伍（组队）系统的核心：建队 / 凭组队码入队 / 审核 / 集合（跨服传送）/ 自动集合 /
 * 队伍设置 / 踢人 / 转让队长 / 队长离线超时自动解散。
 *
 * <p>队伍数据在内存里，同时落库到 MySQL（{@link PartyStore}）：代理意外重启后队伍会被自动恢复，
 * 不会出现"重启一次全队解散"。数据库不可用时自动降级为纯内存（与以前行为一致）。
 *
 * <p>「队长离线 5 分钟自动解散」的规则不受持久化影响：恢复回来的队伍照样按离线计时解散，
 * 所以重启不会留下永久僵尸队伍。
 *
 * <p>集合（跨服传送）走的是和 {@code /go}、匹配完全相同的路径：
 * {@link MatchManager#markAllowTransfer(UUID)} 加白名单绕过跨服守卫 → {@code connectWithIndication()}
 * → 回调里取消白名单。所以队伍传送不会被 {@code ServerGuardListener} 拦下来。
 */
public class PartyManager {

    /** 组队码字符集：默认只用 0-9 数字，方便手机端和聊天栏手动输入 */
    private static final String CODE_DIGITS = "0123456789";
    /** JoinCode.DigitsOnly=false 时追加的字母（去掉容易混淆的 l / o） */
    private static final String CODE_LETTERS = "abcdefghijkmnpqrstuvwxyz";
    /** 扫描间隔（秒）：队伍定时任务同时负责"队长离线解散"与"入队申请超时作废" */
    private static final long SCAN_INTERVAL_SECONDS = 5L;
    /** 入队申请的有效期（秒）：超过这个时间队长没点同意，申请自动作废，申请人可重新申请 */
    public static final long JOIN_REQUEST_TIMEOUT_SECONDS = 60L;

    /** 离线解散的默认秒数（config.yml 可改） */
    public static final long DEFAULT_OFFLINE_DISBAND_SECONDS = 300L;

    private final VelocityEssentials plugin;
    private final SecureRandom random = new SecureRandom();
    /** 队伍持久化（MySQL）；数据库不可用时所有方法空转 */
    private final PartyStore store;

    /** 组队码（大写） -> 队伍 */
    private final Map<String, Party> parties = new ConcurrentHashMap<>();
    /** 玩家 UUID -> 所属队伍 */
    private final Map<UUID, Party> partyOf = new ConcurrentHashMap<>();

    public PartyManager(VelocityEssentials plugin) {
        this.plugin = plugin;
        this.store = new PartyStore(plugin);
    }

    /**
     * 启动：建表 → 恢复上次运行留下的队伍 → 起定时任务
     * （队长离线超时解散 + 入队申请超时作废，每 {@value #SCAN_INTERVAL_SECONDS} 秒一次）。
     */
    public void start() {
        store.start();
        restore();
        plugin.getServer().getScheduler()
                .buildTask(plugin, () -> {
                    checkOfflineLeaders();
                    checkExpiredJoinRequests();
                    checkExpiredInvites();
                })
                .repeat(SCAN_INTERVAL_SECONDS, TimeUnit.SECONDS)
                .schedule();
    }

    /**
     * 从数据库恢复队伍。
     *
     * <p>队长离线计时<b>从重启这一刻重新算</b>，不沿用重启前的计时：否则停机几分钟再开机，
     * 恢复出来的队伍会在第一次扫描时被瞬间解散，"防丢"就失去意义了。
     * 队长启动时在线的队伍则直接清空离线计时。
     */
    private void restore() {
        List<Party> loaded = store.loadAll();
        if (loaded.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Party party : loaded) {
            parties.put(party.getCode(), party);
            for (UUID id : party.memberIds()) {
                partyOf.put(id, party);
            }
            if (plugin.getServer().getPlayer(party.getLeader()).isPresent()) {
                party.markLeaderOnline();
            } else {
                party.markLeaderOffline(now);
            }
            save(party);
        }
        plugin.getLogger().info("已从数据库恢复 {} 个队伍（队长离线的仍按 {} 分钟规则解散）",
                loaded.size(), offlineDisbandSeconds() / 60);
    }

    /** 持久化一个队伍（异步写库；数据库不可用时空转） */
    public void save(Party party) {
        if (store.isAvailable() && party != null) {
            store.save(party);
        }
    }

    /** 关闭持久化（代理关服时调用，等队列里的写入跑完） */
    public void close() {
        store.close();
    }

    // ---------------------------------------------------------------- 查询

    public Party getParty(UUID uuid) {
        return partyOf.get(uuid);
    }

    public Party getParty(Player player) {
        return partyOf.get(player.getUniqueId());
    }

    /** 按组队码查队伍（大小写不敏感） */
    public Party findByCode(String code) {
        if (code == null) {
            return null;
        }
        return parties.get(code.trim().toUpperCase(java.util.Locale.ROOT));
    }

    public int partyCount() {
        return parties.size();
    }

    // ---------------------------------------------------------------- 建队 / 入队

    /**
     * 建队并生成组队码。队伍"允许加入的玩家"默认跟着建队者自己的客户端：
     * Java 版玩家建的队只收 Java 玩家，基岩版（Floodgate）玩家建的队只收基岩版玩家 ——
     * 队长之后可以用 {@code /zd s p} 改成 mixed 等其它模式。
     *
     * @return 新队伍；玩家已经在别的队伍里时返回 null
     */
    public Party create(Player leader) {
        if (getParty(leader.getUniqueId()) != null) {
            return null;
        }
        Party party = new Party(generateCode(), leader.getUniqueId(), leader.getUsername());
        VEConfig cfg = plugin.getConfig();
        party.setJoinPolicy(MatchManager.isBedrockPlayer(plugin, leader)
                ? Party.JoinPolicy.BEDROCK : Party.JoinPolicy.JAVA);
        party.setRequireApprove(cfg.isPartyRequireApproveDefault());
        party.setAutoGather(cfg.isPartyAutoGatherDefault());
        parties.put(party.getCode(), party);
        partyOf.put(leader.getUniqueId(), party);
        save(party);
        plugin.getLogger().info("玩家 {} 创建队伍 {}，组队码 {}，允许加入：{}",
                leader.getUsername(), party.getCode(), party.getCode(),
                policyName(plugin.getConfig(), party.getJoinPolicy()));
        return party;
    }

    /**
     * 凭组队码申请入队：队伍开了审核就只登记申请（队长收到整条可点的通知，点一下即同意），
     * 没开审核则直接进队。
     */
    public void joinWithCode(Player player, String rawCode) {
        VEConfig cfg = plugin.getConfig();
        if (rawCode == null || rawCode.isBlank()) {
            player.sendMessage(msg(cfg.getMessage("party-join-usage")));
            return;
        }
        String target = rawCode.trim();
        Party party = findByCode(target);
        if (party == null) {
            // 也支持直接写队长名入队（PAF: /party join <玩家>）
            Player leader = plugin.getServer().getPlayer(target).orElse(null);
            if (leader != null) {
                party = getParty(leader.getUniqueId());
            }
        }
        if (party == null) {
            player.sendMessage(msg(cfg.getMessage("party-code-invalid", "code", target)));
            return;
        }
        if (getParty(player.getUniqueId()) != null) {
            player.sendMessage(msg(cfg.getMessage("party-already-in-party",
                    "code", getParty(player.getUniqueId()).getCode())));
            return;
        }
        if (!policyAllows(party, player)) {
            player.sendMessage(msg(cfg.getMessage("party-join-policy-denied",
                    "policy", policyName(cfg, party.getJoinPolicy()))));
            return;
        }
        boolean invited = party.isInvited(player.getUniqueId());
        if (!party.isRequireApprove() || invited) {
            if (isPartyFull(party)) {
                player.sendMessage(msg(cfg.getMessage("party-full",
                        "max", String.valueOf(maxPlayersFor(party)))));
                return;
            }
            party.removeInvite(player.getUniqueId());
            addMember(party, player, false);
            if (cfg.isPartyAutoJoinLeaderServer()) {
                long delay = cfg.getPartyJoinDelaySeconds();
                if (delay > 0) {
                    plugin.getServer().getScheduler()
                            .buildTask(plugin, () -> followLeader(player))
                            .delay(delay, TimeUnit.SECONDS)
                            .schedule();
                } else {
                    followLeader(player);
                }
            }
            return;
        }
        long timeout = joinRequestTimeoutSeconds();
        if (party.hasPending(player.getUniqueId())) {
            // 申请还在有效期内：不允许重复提交（避免刷屏，也让队长那边不会出现两条同名通知）
            long left = Math.max(1, timeout
                    - (System.currentTimeMillis() - party.pendingSince(player.getUniqueId())) / 1000L);
            player.sendMessage(msg(cfg.getMessage("party-join-pending-wait",
                    "seconds", String.valueOf(left))));
            return;
        }
        if (isPartyFull(party)) {
            player.sendMessage(msg(cfg.getMessage("party-full",
                    "max", String.valueOf(maxPlayersFor(party)))));
            return;
        }
        party.addPending(player.getUniqueId(), player.getUsername());
        player.sendMessage(msg(cfg.getMessage("party-join-pending",
                "leader", nameOr(party.getLeader(), "队长"),
                "seconds", String.valueOf(timeout))));

        Player leader = plugin.getServer().getPlayer(party.getLeader()).orElse(null);
        if (leader == null) {
            // 队长不在线：申请先挂着（超时后自动作废），等他回来会在列表里看到
            plugin.getLogger().info("玩家 {} 申请加入队伍 {}（队长离线，申请暂存，{} 秒后自动过期）",
                    player.getUsername(), party.getCode(), timeout);
            return;
        }
        notifyJoinRequest(party, leader, player.getUsername());
    }

    /**
     * 邀请一名在线玩家入队（PAF: /party invite）。队长还没有队伍时会先自动建队。
     */
    public void invite(Player player, String targetName) {
        VEConfig cfg = plugin.getConfig();
        if (targetName == null || targetName.isBlank()) {
            player.sendMessage(msg(cfg.getMessage("party-invite-usage")));
            return;
        }
        Player target = plugin.getServer().getPlayer(targetName.trim()).orElse(null);
        if (target == null) {
            player.sendMessage(msg(cfg.getMessage("party-target-offline",
                    "player", targetName.trim())));
            return;
        }
        if (target.getUniqueId().equals(player.getUniqueId())) {
            player.sendMessage(msg(cfg.getMessage("party-invite-self")));
            return;
        }
        Party party = getParty(player.getUniqueId());
        if (party == null) {
            party = create(player);
        }
        if (party == null) {
            player.sendMessage(msg(cfg.getMessage("party-already-in-party", "code", "?")));
            return;
        }
        if (!party.isLeader(player.getUniqueId())) {
            player.sendMessage(msg(cfg.getMessage("party-not-leader")));
            return;
        }
        if (getParty(target.getUniqueId()) != null) {
            player.sendMessage(msg(cfg.getMessage("party-target-already-in-party",
                    "player", target.getUsername())));
            return;
        }
        if (party.isInvited(target.getUniqueId())) {
            player.sendMessage(msg(cfg.getMessage("party-invite-already",
                    "player", target.getUsername())));
            return;
        }
        if (isPartyFull(party)) {
            player.sendMessage(msg(cfg.getMessage("party-full",
                    "max", String.valueOf(maxPlayersFor(party)))));
            return;
        }
        long timeout = cfg.getPartyInviteTimeoutSeconds();
        party.invite(target.getUniqueId(), System.currentTimeMillis() + timeout * 1000L);
        player.sendMessage(msg(cfg.getMessage("party-invite-ok",
                "player", target.getUsername())));

        String joinCommand = "/zd j " + party.getCode();
        target.sendMessage(msg(cfg.getMessage("party-invited-by",
                        "leader", player.getUsername(),
                        "code", party.getCode(),
                        "seconds", String.valueOf(timeout)))
                .clickEvent(ClickEvent.runCommand(joinCommand))
                .hoverEvent(HoverEvent.showText(Component.text("点击加入队伍 " + party.getCode())))
                .append(Component.text("  "))
                .append(button("[加入队伍]", NamedTextColor.GREEN, joinCommand,
                        "加入 " + player.getUsername() + " 的队伍")));
    }

    /** 拒绝一条入队申请（PAF: /party deny） */
    public void deny(Player leader, String targetName) {
        VEConfig cfg = plugin.getConfig();
        Party party = getParty(leader.getUniqueId());
        if (party == null) {
            leader.sendMessage(msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        if (!party.isLeader(leader.getUniqueId())) {
            leader.sendMessage(msg(cfg.getMessage("party-not-leader")));
            return;
        }
        UUID targetId = party.pendingOf(targetName);
        if (targetId == null) {
            leader.sendMessage(msg(cfg.getMessage("party-approve-none", "player", targetName)));
            return;
        }
        party.removePending(targetId);
        leader.sendMessage(msg(cfg.getMessage("party-deny-ok", "player", targetName)));
        Player applicant = plugin.getServer().getPlayer(targetId).orElse(null);
        if (applicant != null) {
            applicant.sendMessage(msg(cfg.getMessage("party-denied",
                    "code", party.getCode(), "leader", leader.getUsername())));
        }
    }

    /** 队伍聊天（PAF: /party chat）：只发给队伍里的在线成员 */
    public void chat(Player player, String message) {
        VEConfig cfg = plugin.getConfig();
        Party party = getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        if (message == null || message.isBlank()) {
            player.sendMessage(msg(cfg.getMessage("party-chat-usage")));
            return;
        }
        String text = cfg.getMessage("party-chat-format",
                "player", player.getUsername(), "message", message.trim());
        for (UUID uuid : party.memberIds()) {
            Player member = plugin.getServer().getPlayer(uuid).orElse(null);
            if (member != null) {
                member.sendMessage(msg(text));
            }
        }
    }

    /** 在队长的聊天栏弹一条入队申请通知：整条消息都可点（点击 = 同意） */
    private void notifyJoinRequest(Party party, Player leader, String applicant) {
        VEConfig cfg = plugin.getConfig();
        long timeout = joinRequestTimeoutSeconds();
        leader.sendMessage(msg(cfg.getMessage("party-join-request",
                        "player", applicant,
                        "code", party.getCode(),
                        "seconds", String.valueOf(timeout)))
                .clickEvent(ClickEvent.runCommand("/zd approve " + applicant))
                .hoverEvent(HoverEvent.showText(Component.text("点击同意 " + applicant + " 加入队伍")))
                .append(Component.text(" "))
                .append(button("[同意]", NamedTextColor.GREEN,
                        "/zd approve " + applicant,
                        "让 " + applicant + " 加入队伍")));
    }

    /**
     * 一条入队申请行：**整条消息都可点**（点击 = 同意申请），尾部再跟一个 [同意]。
     * 没有"拒绝"：队长不想同意就不点，申请超过 {@value #JOIN_REQUEST_TIMEOUT_SECONDS} 秒自动作废。
     */
    public static Component approvalLine(VEConfig cfg, String name) {
        return msg(cfg.getMessage("party-approve-entry", "player", name))
                .clickEvent(ClickEvent.runCommand("/zd approve " + name))
                .hoverEvent(HoverEvent.showText(Component.text("点击同意 " + name + " 加入队伍")))
                .append(Component.text("  "))
                .append(button("[同意]", NamedTextColor.GREEN,
                        "/zd approve " + name, "让 " + name + " 加入队伍"));
    }

    /**
     * 把队伍里积压的入队申请推给队长（每行整条可点）。
     * 用于队长不在线时攒下的申请：他一上线就能看到并直接点同意。
     */
    private void pushPendingToLeader(Party party, Player leader) {
        VEConfig cfg = plugin.getConfig();
        Map<UUID, String> pending = party.pendingRequests();
        if (pending.isEmpty()) {
            return;
        }
        leader.sendMessage(msg(cfg.getMessage("party-approve-header",
                "count", String.valueOf(pending.size()))));
        for (String name : pending.values()) {
            leader.sendMessage(approvalLine(cfg, name));
        }
    }

    /** 审核通过：把申请人拉进队伍 */
    public void approve(Player leader, String targetName) {
        VEConfig cfg = plugin.getConfig();
        Party party = getParty(leader.getUniqueId());
        if (party == null) {
            leader.sendMessage(msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        if (!party.isLeader(leader.getUniqueId())) {
            leader.sendMessage(msg(cfg.getMessage("party-not-leader")));
            return;
        }
        UUID targetId = party.pendingOf(targetName);
        if (targetId == null) {
            leader.sendMessage(msg(cfg.getMessage("party-approve-none", "player", targetName)));
            return;
        }
        party.removePending(targetId);
        if (isPartyFull(party)) {
            leader.sendMessage(msg(cfg.getMessage("party-full",
                    "max", String.valueOf(maxPlayersFor(party)))));
            return;
        }
        Player member = plugin.getServer().getPlayer(targetId).orElse(null);
        if (member == null) {
            leader.sendMessage(msg(cfg.getMessage("party-target-offline", "player", targetName)));
            return;
        }
        addMember(party, member, true);
        if (cfg.isPartyAutoJoinLeaderServer()) {
            long delay = cfg.getPartyJoinDelaySeconds();
            if (delay > 0) {
                plugin.getServer().getScheduler()
                        .buildTask(plugin, () -> followLeader(member))
                        .delay(delay, TimeUnit.SECONDS)
                        .schedule();
            } else {
                followLeader(member);
            }
        }
    }

    /** 真正把玩家加进队伍（{@code approved} = 走审核进来的，只有他会收到"队长同意了"） */
    private void addMember(Party party, Player player, boolean approved) {
        VEConfig cfg = plugin.getConfig();
        party.addMember(player.getUniqueId(), player.getUsername());
        party.removePending(player.getUniqueId());
        partyOf.put(player.getUniqueId(), party);
        save(party);

        player.sendMessage(msg(cfg.getMessage("party-join-ok",
                "code", party.getCode(), "leader", nameOr(party.getLeader(), "队长"))));
        if (approved) {
            Player leader = plugin.getServer().getPlayer(party.getLeader()).orElse(null);
            if (leader != null) {
                leader.sendMessage(msg(cfg.getMessage("party-approve-ok", "player", player.getUsername())));
            }
        }
        broadcast(party, "party-join-broadcast", "player", player.getUsername());
        plugin.getLogger().info("玩家 {} 加入队伍 {}（成员 {} 人）",
                player.getUsername(), party.getCode(), party.size());
    }

    // ---------------------------------------------------------------- 退出 / 解散 / 踢人 / 转让

    /** 退出队伍：队长退出即解散整队 */
    public void leave(Player player) {
        VEConfig cfg = plugin.getConfig();
        Party party = getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        if (party.isLeader(player.getUniqueId())) {
            // 队长退出 = 解散（队伍没有"无主"状态）
            disband(party, "party-disbanded-leader-left");
            plugin.getLogger().info("队伍 {} 因队长 {} 退出而解散",
                    party.getCode(), player.getUsername());
            return;
        }
        party.removeMember(player.getUniqueId());
        partyOf.remove(player.getUniqueId(), party);
        save(party);
        player.sendMessage(msg(cfg.getMessage("party-leave-ok")));
        broadcast(party, "party-leave-broadcast", "player", player.getUsername());
    }

    /** 踢出成员（仅队长） */
    public void kick(Player leader, String targetName) {
        VEConfig cfg = plugin.getConfig();
        Party party = getParty(leader.getUniqueId());
        if (party == null) {
            leader.sendMessage(msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        if (!party.isLeader(leader.getUniqueId())) {
            leader.sendMessage(msg(cfg.getMessage("party-not-leader")));
            return;
        }
        UUID targetId = memberIdByName(party, targetName);
        if (targetId == null) {
            leader.sendMessage(msg(cfg.getMessage("party-target-not-member", "player", targetName)));
            return;
        }
        String name = party.nameOf(targetId);
        party.removeMember(targetId);
        partyOf.remove(targetId, party);
        save(party);
        leader.sendMessage(msg(cfg.getMessage("party-kick-ok", "player", name)));
        Player member = plugin.getServer().getPlayer(targetId).orElse(null);
        if (member != null) {
            member.sendMessage(msg(cfg.getMessage("party-kicked", "code", party.getCode())));
        }
        broadcast(party, "party-kick-broadcast", "player", name);
        plugin.getLogger().info("队长 {} 把 {} 踢出队伍 {}",
                leader.getUsername(), name, party.getCode());
    }

    /** 转让队长（仅队长） */
    public void transferLeader(Player leader, String targetName) {
        VEConfig cfg = plugin.getConfig();
        Party party = getParty(leader.getUniqueId());
        if (party == null) {
            leader.sendMessage(msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        if (!party.isLeader(leader.getUniqueId())) {
            leader.sendMessage(msg(cfg.getMessage("party-not-leader")));
            return;
        }
        UUID targetId = memberIdByName(party, targetName);
        if (targetId == null) {
            leader.sendMessage(msg(cfg.getMessage("party-target-not-member", "player", targetName)));
            return;
        }
        if (targetId.equals(leader.getUniqueId())) {
            leader.sendMessage(msg(cfg.getMessage("party-transfer-self")));
            return;
        }
        String name = party.nameOf(targetId);
        party.setLeader(targetId);
        party.markLeaderOnline();
        save(party);
        // 新队长不在线也不要紧：离线计时从"他离线那一刻"开始，这里先清掉
        broadcast(party, "party-transfer-broadcast", "player", name);
        leader.sendMessage(msg(cfg.getMessage("party-transfer-ok", "player", name)));
        Player member = plugin.getServer().getPlayer(targetId).orElse(null);
        if (member != null) {
            member.sendMessage(msg(cfg.getMessage("party-transfer-you",
                    "player", leader.getUsername())));
        }
        plugin.getLogger().info("队伍 {} 队长由 {} 转让给 {}", party.getCode(),
                leader.getUsername(), name);
    }

    /** 解散队伍并把消息发给所有在线成员；{@code messageKey} 是解散原因对应的消息键 */
    public void disband(Party party, String messageKey, String... kv) {
        parties.remove(party.getCode(), party);
        store.delete(party.getCode());
        String text = plugin.getConfig().getMessage(messageKey, kv);
        for (Map.Entry<UUID, String> entry : party.members().entrySet()) {
            partyOf.remove(entry.getKey(), party);
            Player member = plugin.getServer().getPlayer(entry.getKey()).orElse(null);
            if (member != null) {
                member.sendMessage(msg(text));
            }
        }
        plugin.getLogger().info("队伍 {} 已解散（{}）", party.getCode(), messageKey);
    }

    // ---------------------------------------------------------------- 集合（跨服传送）

    /**
     * 把队伍集合到 {@code leader} 当前所在服务器。
     *
     * @param onlyName 非 null 时只移动这一名成员（队长用来"拉"某一个人）
     * @param auto     true = 由自动集合触发（队长去大厅时跳过，避免把全队拉进大厅）
     */
    public void gather(Party party, Player leader, String onlyName, boolean auto) {
        VEConfig cfg = plugin.getConfig();
        String targetName = leader.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName())
                .orElse(null);
        if (targetName == null) {
            if (!auto) {
                leader.sendMessage(msg(cfg.getMessage("party-tp-no-leader-server")));
            }
            return;
        }
        if (auto && isHub(targetName)) {
            plugin.getLogger().info("队长 {} 进入了大厅 {}，自动集合跳过（大厅不含在集合范围内）",
                    leader.getUsername(), targetName);
            return;
        }
        RegisteredServer target = leader.getCurrentServer()
                .map(ServerConnection::getServer)
                .orElse(null);
        if (target == null) {
            return;
        }

        List<Player> movers = new ArrayList<>();
        for (Map.Entry<UUID, String> entry : party.members().entrySet()) {
            if (entry.getKey().equals(leader.getUniqueId())) {
                continue;
            }
            if (onlyName != null && !entry.getValue().equalsIgnoreCase(onlyName)) {
                continue;
            }
            Player member = plugin.getServer().getPlayer(entry.getKey()).orElse(null);
            if (member == null) {
                continue;   // 离线成员没法移动，留在队伍里等他回来
            }
            String current = member.getCurrentServer()
                    .map(conn -> conn.getServerInfo().getName())
                    .orElse(null);
            if (targetName.equals(current)) {
                continue;   // 已经在这台服了，不用动
            }
            movers.add(member);
        }

        if (movers.isEmpty()) {
            if (!auto) {
                leader.sendMessage(msg(cfg.getMessage("party-tp-none-to-move", "server", targetName)));
            }
            return;
        }

        plugin.getLogger().info("队伍 {} 集合到 {}：{} 人（发起者 {}，自动={}）",
                party.getCode(), targetName, movers.size(), leader.getUsername(), auto);
        if (!auto) {
            leader.sendMessage(msg(cfg.getMessage("party-tp-start",
                    "server", targetName, "count", String.valueOf(movers.size()))));
        }

        WarpBatch batch = new WarpBatch(party, leader, targetName, movers.size());
        for (Player member : movers) {
            batch.transfer(member, target);
        }
    }

    /**
     * 队员自己在队长所在服务器上"跟上队长"（{@code /zd t} 不带参数）。
     * 只移动自己，不发集合汇总 —— 汇总那条消息是给发起集合的队长看的。
     */
    public void followLeader(Player member) {
        VEConfig cfg = plugin.getConfig();
        Party party = getParty(member.getUniqueId());
        if (party == null) {
            member.sendMessage(msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        Player leader = plugin.getServer().getPlayer(party.getLeader()).orElse(null);
        if (leader == null) {
            member.sendMessage(msg(cfg.getMessage("party-leader-offline")));
            return;
        }
        String targetName = leader.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName())
                .orElse(null);
        RegisteredServer target = leader.getCurrentServer()
                .map(ServerConnection::getServer)
                .orElse(null);
        if (target == null || targetName == null) {
            member.sendMessage(msg(cfg.getMessage("party-tp-no-leader-server")));
            return;
        }
        String current = member.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName())
                .orElse(null);
        if (targetName.equals(current)) {
            member.sendMessage(msg(cfg.getMessage("party-tp-already-there", "server", targetName)));
            return;
        }
        member.sendMessage(msg(cfg.getMessage("party-tp-follow-start", "server", targetName)));
        new WarpBatch(party, null, targetName, 1).transfer(member, target);
    }

    /**
     * 一次集合（跨服传送）批次：负责把若干成员搬到同一台服务器，
     * 全部搬完后把"成功 / 失败"汇总发给发起者。
     *
     * <p>本来这只是一堆传给 {@code transferMember} 的参数，集中成一个对象后
     * 回调里的状态（还剩几个没搬完）就有了明确归宿，无需再往每个方法里穿 8 个参数。
     */
    private final class WarpBatch {

        private final Party party;
        /** 汇总接收者；null = 不发汇总（队员自己跟上队长时） */
        private final Player reporter;
        private final String targetName;
        private final AtomicInteger moved = new AtomicInteger();
        private final AtomicInteger failed = new AtomicInteger();
        private final AtomicInteger remaining;

        private WarpBatch(Party party, Player reporter, String targetName, int count) {
            this.party = party;
            this.reporter = reporter;
            this.targetName = targetName;
            this.remaining = new AtomicInteger(count);
        }

        /** 把单个成员跨服搬到目标服 */
        private void transfer(Player member, RegisteredServer target) {
            VEConfig cfg = plugin.getConfig();
            UUID uuid = member.getUniqueId();

            // 受限设备（HWID 黑名单 / 拒绝收集）只能待在黑屋：不参与队伍集合，
            // 否则会被队友一句话直接拉进正式服，绕过 /pp 的黑屋限制
            var hwid = plugin.getHwidManager();
            if (hwid != null && hwid.isRestricted(member)) {
                member.sendMessage(msg("&c你的设备受限，无法参与队伍集合传送。"));
                failed.incrementAndGet();
                if (remaining.decrementAndGet() == 0 && reporter != null) {
                    reporter.sendMessage(msg(cfg.getMessage("party-tp-result",
                            "ok", String.valueOf(moved.get()),
                            "fail", String.valueOf(failed.get()))));
                }
                return;
            }

            // 标记跨服白名单，让 ServerGuardListener 放行本次连接
            plugin.getMatchManager().markAllowTransfer(uuid);
            member.showTitle(Title.title(
                    msg(cfg.getMessage("party-tp-title", "server", targetName)),
                    msg(cfg.getMessage("party-tp-subtitle"))));

            member.createConnectionRequest(target).connectWithIndication()
                    .whenComplete((result, error) -> {
                        plugin.getMatchManager().unmarkAllowTransfer(uuid);
                        if (error == null && Boolean.TRUE.equals(result)) {
                            moved.incrementAndGet();
                        } else {
                            failed.incrementAndGet();
                            plugin.getLogger().warn("队伍 {} 集合失败：{} → {}（{}）", party.getCode(),
                                    member.getUsername(), targetName,
                                    error == null ? "服务端拒绝，可能已满或未启动" : String.valueOf(error));
                            member.sendMessage(msg(cfg.getMessage("party-tp-member-failed",
                                    "server", targetName)));
                        }
                        if (remaining.decrementAndGet() == 0 && reporter != null) {
                            reporter.sendMessage(msg(cfg.getMessage("party-tp-result",
                                    "ok", String.valueOf(moved.get()),
                                    "fail", String.valueOf(failed.get()))));
                        }
                    });
        }
    }

    // ---------------------------------------------------------------- 事件钩子

    /** 队长跨服（含匹配进服）→ 自动集合 */
    public void onLeaderServerChange(Player player, String serverName) {
        Party party = getParty(player.getUniqueId());
        if (party == null || !party.isLeader(player.getUniqueId())) {
            return;
        }
        party.markLeaderOnline();
        // 配置里可以用 DisableAutomaticPartyServerSwitching 关掉"队长跨服拖动全队"
        if (plugin.getConfig().isPartyDisableAutoLeaderSwitch()) {
            return;
        }
        if (!party.isAutoGather()) {
            return;
        }
        gather(party, player, null, true);
    }

    public void onDisconnect(Player player) {
        UUID uuid = player.getUniqueId();
        // 申请人自己离线了：把他在各队伍里的申请作废（不然队长点同意时会发现人不见了）
        for (Party party : parties.values()) {
            if (party.hasPending(uuid)) {
                party.removePending(uuid);
            }
        }
        Party party = getParty(uuid);
        if (party == null || !party.isLeader(uuid)) {
            return;
        }
        party.markLeaderOffline(System.currentTimeMillis());
        save(party);
        plugin.getLogger().info("队长 {} 离线，队伍 {} 若 {} 分钟内无人接管将自动解散",
                player.getUsername(), party.getCode(), offlineDisbandSeconds() / 60);
    }

    public void onReconnect(Player player) {
        Party party = getParty(player.getUniqueId());
        if (party != null && party.isLeader(player.getUniqueId())) {
            party.markLeaderOnline();
            save(party);
            // 他离线期间攒下的入队申请：一上线就推给他（整行可点，60 秒计时照旧）
            pushPendingToLeader(party, player);
        }
    }

    /**
     * 定时扫描：入队申请超过 {@value #JOIN_REQUEST_TIMEOUT_SECONDS} 秒没人处理 → 自动作废。
     *
     * <p>作废时两边都提示一下：队长那边告知"谁的申请已过期"（他看到的可点通知就失效了），
     * 申请人那边告知"可以重新申请"（也可能是队长不在线导致的）。
     */
    private void checkExpiredJoinRequests() {
        VEConfig cfg = plugin.getConfig();
        long now = System.currentTimeMillis();
        long timeout = joinRequestTimeoutSeconds();
        long limit = timeout * 1000L;
        for (Party party : parties.values()) {
            for (Map.Entry<UUID, String> entry : party.pendingRequests().entrySet()) {
                UUID applicantId = entry.getKey();
                if (now - party.pendingSince(applicantId) < limit) {
                    continue;
                }
                party.removePending(applicantId);
                Player leader = plugin.getServer().getPlayer(party.getLeader()).orElse(null);
                if (leader != null) {
                    leader.sendMessage(msg(cfg.getMessage("party-join-expired-leader",
                            "player", entry.getValue(),
                            "seconds", String.valueOf(timeout))));
                }
                Player applicant = plugin.getServer().getPlayer(applicantId).orElse(null);
                if (applicant != null) {
                    applicant.sendMessage(msg(cfg.getMessage("party-join-expired-applicant",
                            "code", party.getCode(),
                            "seconds", String.valueOf(timeout))));
                }
                plugin.getLogger().info("玩家 {} 加入队伍 {} 的申请超过 {} 秒未处理，已自动作废",
                        entry.getValue(), party.getCode(), timeout);
            }
        }
    }

    /** 定时扫描：清理过期的入队邀请 */
    private void checkExpiredInvites() {
        long now = System.currentTimeMillis();
        for (Party party : parties.values()) {
            party.clearExpiredInvites(now);
        }
    }

    /** 定时扫描：队长离线超过 config 里的时限 → 解散 */
    private void checkOfflineLeaders() {
        long now = System.currentTimeMillis();
        long limit = offlineDisbandSeconds() * 1000L;
        for (Party party : new ArrayList<>(parties.values())) {
            long since = party.getLeaderOfflineSince();
            if (since <= 0 || now - since < limit) {
                continue;
            }
            if (plugin.getServer().getPlayer(party.getLeader()).isPresent()) {
                party.markLeaderOnline();   // 保险：其实人已经回来了
                continue;
            }
            disband(party, "party-disbanded-leader-offline",
                    "minutes", String.valueOf(limit / 60_000L));
        }
    }

    // ---------------------------------------------------------------- 工具

    /** 平台是否允许加入该队伍 */
    private boolean policyAllows(Party party, Player player) {
        boolean bedrock = MatchManager.isBedrockPlayer(plugin, player);
        return switch (party.getJoinPolicy()) {
            case JAVA -> !bedrock;
            case BEDROCK -> bedrock;
            case MIXED -> true;
        };
    }

    /** 该服务器是否属于 config.yml 配置的大厅（自动集合时跳过大厅），或 partyandfriends.yml 的跳过列表 */
    public boolean isHub(String serverName) {
        if (serverName == null) {
            return false;
        }
        if (plugin.getConfig().isPartyNoAutoJoinServer(serverName)) {
            return true;
        }
        for (String hub : plugin.getConfig().getHubs().values()) {
            if (hub.equalsIgnoreCase(serverName)) {
                return true;
            }
        }
        return false;
    }

    private long offlineDisbandSeconds() {
        return plugin.getConfig().getLeaderOfflineDisbandSeconds();
    }

    /** 入队申请有效期（秒），来自 partyandfriends.yml（默认 60） */
    public long joinRequestTimeoutSeconds() {
        return plugin.getConfig().getPartyJoinRequestTimeoutSeconds();
    }

    /**
     * 队伍人数上限：0 = 不限。拥有 NoLimitPermission 的队长不限；
     * AddSlotsPermissions 里每个命中的权限都会追加人数。
     */
    public int maxPlayersFor(Party party) {
        VEConfig cfg = plugin.getConfig();
        int base = cfg.getPartyMaxPlayers();
        if (base <= 0) {
            return 0;
        }
        Player leader = plugin.getServer().getPlayer(party.getLeader()).orElse(null);
        if (leader == null) {
            return base;
        }
        String noLimit = cfg.getPartyNoLimitPermission();
        if (!noLimit.isEmpty() && leader.hasPermission(noLimit)) {
            return 0;
        }
        for (Map.Entry<String, Integer> entry : cfg.getPartySlotPermissions().entrySet()) {
            if (leader.hasPermission(entry.getKey())) {
                base += entry.getValue();
            }
        }
        return base;
    }

    /** 队伍是否已达人数上限（0 = 不限） */
    public boolean isPartyFull(Party party) {
        int max = maxPlayersFor(party);
        return max > 0 && party.size() >= max;
    }

    /** 按名字在队伍成员里找 UUID（大小写不敏感；找不到返回 null） */
    private UUID memberIdByName(Party party, String name) {
        if (name == null) {
            return null;
        }
        for (Map.Entry<UUID, String> entry : party.members().entrySet()) {
            if (entry.getValue().equalsIgnoreCase(name)) {
                return entry.getKey();
            }
        }
        return null;
    }

    private String nameOr(UUID uuid, String fallback) {
        Player player = plugin.getServer().getPlayer(uuid).orElse(null);
        return player == null ? fallback : player.getUsername();
    }

    /** 给队伍里所有在线成员发同一条消息 */
    public void broadcast(Party party, String messageKey, String... kv) {
        String text = plugin.getConfig().getMessage(messageKey, kv);
        for (UUID uuid : party.memberIds()) {
            Player member = plugin.getServer().getPlayer(uuid).orElse(null);
            if (member != null) {
                member.sendMessage(msg(text));
            }
        }
    }

    /** 生成一个未被占用的组队码（默认 4-6 位纯数字，可由 partyandfriends.yml 调整） */
    private String generateCode() {
        VEConfig cfg = plugin.getConfig();
        int min = Math.max(2, cfg.getPartyCodeMinLength());
        int max = Math.max(min, cfg.getPartyCodeMaxLength());
        String chars = cfg.isPartyDigitsOnly() ? CODE_DIGITS : CODE_DIGITS + CODE_LETTERS;
        for (int attempt = 0; attempt < 500; attempt++) {
            int len = min + random.nextInt(max - min + 1);
            StringBuilder sb = new StringBuilder(len);
            for (int i = 0; i < len; i++) {
                sb.append(chars.charAt(random.nextInt(chars.length())));
            }
            String code = sb.toString();
            if (!parties.containsKey(code)) {
                return code;
            }
        }
        // 理论上到不了这里（即使 4 位也有 1 万种）
        return String.valueOf(System.currentTimeMillis() % 1000000);
    }

    /** 平台设置的名字（java / 基岩版 / 混合），在消息文件里翻译 */
    public static String policyName(VEConfig cfg, Party.JoinPolicy policy) {
        return cfg.getMessage(switch (policy) {
            case JAVA -> "party-policy-java";
            case BEDROCK -> "party-policy-bedrock";
            case MIXED -> "party-policy-mixed";
        });
    }

    /** 可点击按钮（点击即以点击者自己的身份执行 {@code command}） */
    public static Component button(String label, NamedTextColor color, String command, String hover) {
        return Component.text(label).color(color)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover)));
    }

    /** 把 & 颜色代码文本转成 Component（与项目其它命令一致的做法） */
    public static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
