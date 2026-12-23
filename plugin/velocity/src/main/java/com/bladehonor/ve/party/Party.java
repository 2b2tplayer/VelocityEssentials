package com.bladehonor.ve.party;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 一个队伍的数据：组队码、队长、成员表、待审核申请，以及三项队长可改的设置。
 *
 * <p>所有读写都加锁（{@code synchronized}）：成员表既会被玩家命令（事件线程）改动，
 * 也会被"队长离线超时解散"的定时任务（调度线程）读取，不加锁会出现遍历时被并发写坏的情况。
 *
 * <p>成员表是 {@code UUID -> 名字} 的 LinkedHashMap：<b>名字在加入时就记下来</b>，
 * 因为离线成员拿不到 {@code Player} 对象，列表里还要能显示他叫什么。
 */
public class Party {

    /** 允许加入的玩家平台。也决定匹配时用哪个池（见 MatchManager） */
    public enum JoinPolicy {
        /** 只允许 Java 版玩家加入；匹配用 Java 池 */
        JAVA,
        /** 只允许基岩版玩家加入；匹配用基岩版池 */
        BEDROCK,
        /** 都允许；匹配用 Java + 基岩版合并池（即使全局开了"分开匹配"也不例外） */
        MIXED
    }

    private final String code;
    private UUID leader;

    /** 成员 UUID -> 名字（含离线成员），保持加入顺序 */
    private final LinkedHashMap<UUID, String> memberNames = new LinkedHashMap<>();
    /** 待审核申请：申请人 UUID -> 名字 */
    private final LinkedHashMap<UUID, String> pending = new LinkedHashMap<>();
    /** 待审核申请的提交时间（毫秒）：超过时限没人处理就自动作废（见 PartyManager 的申请超时扫描） */
    private final Map<UUID, Long> pendingSince = new HashMap<>();
    /** 已邀请的玩家：UUID -> 邀请过期时间（毫秒）。被邀请者可直接 /zd j */
    private final Map<UUID, Long> invites = new HashMap<>();

    private JoinPolicy joinPolicy = JoinPolicy.MIXED;
    /** 进队是否需要队长审核（默认开启：拿到组队码的人要先申请，队长同意后才进队） */
    private boolean requireApprove = true;
    /** 自动集合：队员加入时自动把他送到队长所在服务器（默认开；队长可手动关） */
    private boolean autoGather = true;
    /** 队长离线起始时间戳（毫秒）；0 = 队长在线（或从未离线） */
    private long leaderOfflineSince = 0L;

    public Party(String code, UUID leader, String leaderName) {
        this.code = code;
        this.leader = leader;
        memberNames.put(leader, leaderName);
    }

    public String getCode() {
        return code;
    }

    public synchronized UUID getLeader() {
        return leader;
    }

    public synchronized void setLeader(UUID uuid) {
        this.leader = uuid;
    }

    public synchronized boolean isLeader(UUID uuid) {
        return leader.equals(uuid);
    }

    public synchronized boolean contains(UUID uuid) {
        return memberNames.containsKey(uuid);
    }

    public synchronized int size() {
        return memberNames.size();
    }

    public synchronized String nameOf(UUID uuid) {
        return memberNames.get(uuid);
    }

    /** 成员 UUID 列表（按加入顺序，含离线成员） */
    public synchronized List<UUID> memberIds() {
        return new ArrayList<>(memberNames.keySet());
    }

    /** 成员 UUID -> 名字（按加入顺序的副本） */
    public synchronized Map<UUID, String> members() {
        return new LinkedHashMap<>(memberNames);
    }

    public synchronized void addMember(UUID uuid, String name) {
        memberNames.put(uuid, name);
    }

    public synchronized boolean removeMember(UUID uuid) {
        return memberNames.remove(uuid) != null;
    }

    /** 待审核申请：申请人 UUID -> 名字 */
    public synchronized Map<UUID, String> pendingRequests() {
        return new LinkedHashMap<>(pending);
    }

    public synchronized UUID pendingOf(String name) {
        for (Map.Entry<UUID, String> entry : pending.entrySet()) {
            if (entry.getValue().equalsIgnoreCase(name)) {
                return entry.getKey();
            }
        }
        return null;
    }

    public synchronized void addPending(UUID uuid, String name) {
        pending.put(uuid, name);
        pendingSince.put(uuid, System.currentTimeMillis());
    }

    public synchronized void removePending(UUID uuid) {
        pending.remove(uuid);
        pendingSince.remove(uuid);
    }

    /**
     * 该申请提交的时间（毫秒）；没有这条申请时返回 0。
     * 申请超时由 {@code PartyManager} 的定时扫描负责清理，这里只提供时间戳。
     */
    public synchronized long pendingSince(UUID uuid) {
        return pendingSince.getOrDefault(uuid, 0L);
    }

    public synchronized boolean hasPending(UUID uuid) {
        return pending.containsKey(uuid);
    }

    /** 邀请某玩家入队（{@code expiresAt} = 过期时间戳，毫秒） */
    public synchronized void invite(UUID uuid, long expiresAt) {
        invites.put(uuid, expiresAt);
    }

    /** 该玩家是否在邀请有效期内（过期会自动移除） */
    public synchronized boolean isInvited(UUID uuid) {
        Long expiresAt = invites.get(uuid);
        if (expiresAt == null) {
            return false;
        }
        if (expiresAt < System.currentTimeMillis()) {
            invites.remove(uuid);
            return false;
        }
        return true;
    }

    public synchronized void removeInvite(UUID uuid) {
        invites.remove(uuid);
    }

    /** 清理已过期的邀请 */
    public synchronized void clearExpiredInvites(long now) {
        invites.entrySet().removeIf(entry -> entry.getValue() < now);
    }

    /** 当前仍有效的被邀请者 UUID -> 过期时间（副本） */
    public synchronized Map<UUID, Long> invites() {
        return new LinkedHashMap<>(invites);
    }

    public JoinPolicy getJoinPolicy() {
        return joinPolicy;
    }

    public void setJoinPolicy(JoinPolicy joinPolicy) {
        this.joinPolicy = joinPolicy;
    }

    public boolean isRequireApprove() {
        return requireApprove;
    }

    public void setRequireApprove(boolean requireApprove) {
        this.requireApprove = requireApprove;
    }

    public boolean isAutoGather() {
        return autoGather;
    }

    public void setAutoGather(boolean autoGather) {
        this.autoGather = autoGather;
    }

    public synchronized long getLeaderOfflineSince() {
        return leaderOfflineSince;
    }

    public synchronized void markLeaderOffline(long timestamp) {
        this.leaderOfflineSince = timestamp;
    }

    public synchronized void markLeaderOnline() {
        this.leaderOfflineSince = 0L;
    }
}
