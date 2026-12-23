package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.match.MatchManager;
import com.bladehonor.ve.party.Party;
import com.bladehonor.ve.party.PartyForms;
import com.bladehonor.ve.party.PartyManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * /zd（同 /party）—— 组队系统。
 *
 * <p>子命令与首字母简写（首字母一律可用）：
 * <pre>
 *   /zd                用法与全部子命令
 *   /zd create | c     建队并生成组队码
 *   /zd join | j &lt;码&gt;  凭组队码入队（队伍开了审核则提交申请）
 *   /zd list | l       队伍成员列表（队长可见 [转让队伍] / [踢出]）
 *   /zd leave | q      退出队伍（队长退出 = 解散）
 *   /zd tp | t [成员]  集合：把队伍（或指定成员）拉到队长所在服务器；
 *                      队员不带参数执行 = 自己跟上队长
 *   /zd settings | s   队伍设置（点文本直接改）：允许加入的玩家 / 进队审核 / 自动集合
 *   /zd kick | k &lt;人&gt;  踢出成员（队长）
 *   /zd approve | a &lt;人&gt;  同意入队申请（队长；不带参数列出待审核申请）
 *   /zd transfer | o &lt;人&gt;  转让队长（队长）
 *   /zd info | i       队伍信息（组队码 / 队长 / 人数 / 三项设置）
 * </pre>
 *
 * <p>入队申请没有"拒绝"：队长不想同意就不点，申请超过
 * {@link PartyManager#JOIN_REQUEST_TIMEOUT_SECONDS} 秒自动作废（申请人与队长都会收到过期提示），
 * 这期间申请人不能向同一支队伍重复提交申请。
 *
 * <p>所有可点的地方都是"点击即以点击者自己的身份执行那条命令"，
 * 所以点按钮的实际权限仍由命令本身校验（例如只有队长点得动 [踢出]）。
 */
public class PartyCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public PartyCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 所有玩家都能用 */
    @Override
    public boolean hasPermission(Invocation invocation) {
        return true;
    }

    /** 子命令枚举 */
    private enum Sub {
        CREATE, JOIN, LIST, LEAVE, TP, SETTINGS, KICK, APPROVE, TRANSFER, INFO, HELP,
        INVITE, DENY, CHAT, LEADER
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        VEConfig cfg = plugin.getConfig();

        if (!(source instanceof Player player)) {
            source.sendMessage(PartyManager.msg(cfg.getMessage("player-only")));
            return;
        }

        String[] args = invocation.arguments();
        if (args.length == 0) {
            // 基岩版玩家给原生表单界面（代理没装 Floodgate 时表单发不出去，自动退回聊天栏帮助）
            if (PartyForms.isBedrock(plugin, player) && PartyForms.openMenu(plugin, player)) {
                return;
            }
            // Java 版：请子服画 PAF 风格的队伍箱子界面
            if (cfg.isPafGuiEnabled()) {
                com.bladehonor.ve.gui.PafGui.openPage(plugin, player,
                        com.bladehonor.ve.gui.PafGui.PAGE_PARTY);
                return;
            }
            showUsage(player);
            return;
        }

        Sub sub = parseSub(args[0]);
        if (sub == null) {
            player.sendMessage(PartyManager.msg(
                    cfg.getMessage("party-unknown-subcommand", "sub", args[0])));
            showUsage(player);
            return;
        }

        PartyManager parties = plugin.getPartyManager();
        switch (sub) {
            case CREATE -> handleCreate(player);
            case JOIN -> handleJoin(player, args);
            case LIST -> {
                if (PartyForms.isBedrock(plugin, player) && PartyForms.openMembers(plugin, player)) {
                    return;
                }
                showList(player);
            }
            case LEAVE -> parties.leave(player);
            case TP -> handleTeleport(player, args);
            case SETTINGS -> handleSettings(player, args);
            case KICK -> {
                if (args.length < 2) {
                    usageHint(player, "/zd kick <玩家>");
                    return;
                }
                parties.kick(player, String.join(" ", tail(args)));
            }
            case APPROVE -> {
                if (args.length < 2) {
                    if (PartyForms.isBedrock(plugin, player)
                            && PartyForms.openPending(plugin, player)) {
                        return;
                    }
                    showPending(player);
                    return;
                }
                parties.approve(player, String.join(" ", tail(args)));
            }
            case TRANSFER -> {
                if (args.length < 2) {
                    usageHint(player, "/zd transfer <玩家>");
                    return;
                }
                parties.transferLeader(player, String.join(" ", tail(args)));
            }
            case LEADER -> {
                if (args.length < 2) {
                    usageHint(player, "/zd leader <玩家>");
                    return;
                }
                parties.transferLeader(player, String.join(" ", tail(args)));
            }
            case INVITE -> handleInvite(player, args);
            case DENY -> {
                if (args.length < 2) {
                    usageHint(player, "/zd deny <玩家>");
                    return;
                }
                parties.deny(player, String.join(" ", tail(args)));
            }
            case CHAT -> handleChat(player, args);
            case INFO -> {
                if (PartyForms.isBedrock(plugin, player) && PartyForms.openInfo(plugin, player)) {
                    return;
                }
                showInfo(player);
            }
            case HELP -> {
                if (PartyForms.isBedrock(plugin, player) && PartyForms.openMenu(plugin, player)) {
                    return;
                }
                showUsage(player);
            }
        }
    }

    // ---------------------------------------------------------------- 子命令实现

    private void handleCreate(Player player) {
        VEConfig cfg = plugin.getConfig();
        PartyManager parties = plugin.getPartyManager();
        Party existing = parties.getParty(player.getUniqueId());
        if (existing != null) {
            player.sendMessage(PartyManager.msg(
                    cfg.getMessage("party-already-in-party", "code", existing.getCode())));
            return;
        }
        Party party = parties.create(player);
        if (party == null) {
            player.sendMessage(PartyManager.msg(
                    cfg.getMessage("party-already-in-party", "code", "?")));
            return;
        }
        player.sendMessage(PartyManager.msg(cfg.getMessage("party-create-ok",
                "code", party.getCode(),
                "policy", PartyManager.policyName(cfg, party.getJoinPolicy()))));
    }

    private void handleJoin(Player player, String[] args) {
        VEConfig cfg = plugin.getConfig();
        if (args.length < 2) {
            // 基岩版玩家：弹一个只填组队码的输入框
            if (PartyForms.isBedrock(plugin, player) && PartyForms.openJoinInput(plugin, player)) {
                return;
            }
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-join-usage")));
            return;
        }
        plugin.getPartyManager().joinWithCode(player, args[1]);
    }

    /** 邀请玩家入队（队长还没有队伍时会先自动建队） */
    private void handleInvite(Player player, String[] args) {
        VEConfig cfg = plugin.getConfig();
        if (args.length < 2) {
            // 基岩版玩家：弹一个只填玩家名的输入框
            if (PartyForms.isBedrock(plugin, player) && PartyForms.openInviteInput(plugin, player)) {
                return;
            }
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-invite-usage")));
            return;
        }
        plugin.getPartyManager().invite(player, String.join(" ", tail(args)));
    }

    /** 队伍聊天：/zd p &lt;内容&gt;，没有内容时给基岩版弹输入框 */
    private void handleChat(Player player, String[] args) {
        VEConfig cfg = plugin.getConfig();
        if (args.length < 2) {
            if (PartyForms.isBedrock(plugin, player) && PartyForms.openChatInput(plugin, player)) {
                return;
            }
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-chat-usage")));
            return;
        }
        plugin.getPartyManager().chat(player, String.join(" ", tail(args)));
    }

    private void handleTeleport(Player player, String[] args) {
        VEConfig cfg = plugin.getConfig();
        PartyManager parties = plugin.getPartyManager();
        Party party = parties.getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        String onlyName = args.length >= 2 ? String.join(" ", tail(args)) : null;

        if (!party.isLeader(player.getUniqueId())) {
            // 队员：不带参数 = 自己跟上队长；带参数 = 想让别人过去（只有队长能做）
            if (onlyName != null) {
                player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-leader")));
                return;
            }
            parties.followLeader(player);
            return;
        }
        parties.gather(party, player, onlyName, false);
    }

    /** 队伍设置面板：每一项后面都跟可点击的选项，点一下直接改（改的人必须是队长） */
    private void handleSettings(Player player, String[] args) {
        VEConfig cfg = plugin.getConfig();
        Party party = plugin.getPartyManager().getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return;
        }

        // /zd s            → 设置面板
        // /zd s <项>       → 同上（只写项名也当查看用，面板里本来就有全部项）
        if (args.length <= 2) {
            // 基岩版玩家：原生表单（下拉框选平台 + 两个开关），提交后转成 /zd s 命令
            if (PartyForms.isBedrock(plugin, player) && PartyForms.openSettings(plugin, player)) {
                return;
            }
            showSettings(player, party);
            return;
        }

        String key = normalizeSettingKey(args[1]);
        String value = args[2].toLowerCase(Locale.ROOT);
        if (key == null) {
            player.sendMessage(PartyManager.msg(
                    cfg.getMessage("party-settings-unknown", "key", args[1])));
            showSettings(player, party);
            return;
        }
        if (!party.isLeader(player.getUniqueId())) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-settings-not-leader")));
            return;
        }

        switch (key) {
            case "policy" -> {
                Party.JoinPolicy policy = parsePolicy(value);
                if (policy == null) {
                    usageHint(player, "/zd s policy java|bedrock|mixed");
                    return;
                }
                // 队长只能在自己平台的范围内选：Java 玩家只能 java / mixed，基岩版玩家只能 bedrock / mixed
                if (!policyAllowedFor(player, policy)) {
                    player.sendMessage(PartyManager.msg(
                            cfg.getMessage("party-settings-policy-platform-denied",
                                    "policy", PartyManager.policyName(cfg, policy),
                                    "allowed", allowedPolicyHint(player))));
                    return;
                }
                party.setJoinPolicy(policy);
                plugin.getPartyManager().save(party);
                plugin.getPartyManager().broadcast(party, "party-settings-policy-changed",
                        "policy", PartyManager.policyName(cfg, policy));
                plugin.getLogger().info("队长 {} 把队伍 {} 的允许加入平台改为 {}",
                        player.getUsername(), party.getCode(), policy);
            }
            case "approve" -> {
                Boolean on = parseToggle(value);
                if (on == null) {
                    usageHint(player, "/zd s approve on|off");
                    return;
                }
                party.setRequireApprove(on);
                plugin.getPartyManager().save(party);
                plugin.getPartyManager().broadcast(party, "party-settings-approve-changed",
                        "state", stateText(cfg, on));
            }
            case "gather" -> {
                Boolean on = parseToggle(value);
                if (on == null) {
                    usageHint(player, "/zd s gather on|off");
                    return;
                }
                party.setAutoGather(on);
                plugin.getPartyManager().save(party);
                plugin.getPartyManager().broadcast(party, "party-settings-gather-changed",
                        "state", stateText(cfg, on));
                // 打开时立刻集合一次，省得队长还要手动 /zd t
                if (Boolean.TRUE.equals(on)) {
                    plugin.getPartyManager().gather(party, player, null, false);
                }
            }
            default -> player.sendMessage(PartyManager.msg(
                    cfg.getMessage("party-settings-unknown", "key", args[1])));
        }
    }

    /** 待审核申请列表（整行可点 = 同意） */
    private void showPending(Player player) {
        VEConfig cfg = plugin.getConfig();
        Party party = plugin.getPartyManager().getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        if (!party.isLeader(player.getUniqueId())) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-leader")));
            return;
        }
        Map<UUID, String> pending = party.pendingRequests();
        if (pending.isEmpty()) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-approve-no-pending")));
            return;
        }
        player.sendMessage(PartyManager.msg(
                cfg.getMessage("party-approve-header", "count", String.valueOf(pending.size()))));
        for (String name : pending.values()) {
            player.sendMessage(approvalLine(name));
        }
    }

    // ---------------------------------------------------------------- 界面渲染

    private void showUsage(Player player) {
        VEConfig cfg = plugin.getConfig();
        for (String line : cfg.getMessage("party-usage").split("\\\\n")) {
            player.sendMessage(PartyManager.msg(line));
        }
    }

    private void usageHint(Player player, String usage) {
        player.sendMessage(PartyManager.msg(
                plugin.getConfig().getMessage("party-usage-hint", "usage", usage)));
    }

    /** 队伍成员列表：队长名后面跟可点击的 [转让队伍] / [踢出] */
    private void showList(Player player) {
        VEConfig cfg = plugin.getConfig();
        Party party = plugin.getPartyManager().getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        boolean isLeader = party.isLeader(player.getUniqueId());
        String leaderName = party.nameOf(party.getLeader());
        player.sendMessage(PartyManager.msg(cfg.getMessage("party-list-header",
                "code", party.getCode(),
                "leader", leaderName == null ? "?" : leaderName,
                "count", String.valueOf(party.size()))));

        for (Map.Entry<UUID, String> entry : party.members().entrySet()) {
            boolean isPartyLeader = entry.getKey().equals(party.getLeader());
            boolean online = plugin.getServer().getPlayer(entry.getKey()).isPresent();

            Component line = Component.text("  - ").color(NamedTextColor.GRAY)
                    .append(Component.text(entry.getValue())
                            .color(isPartyLeader ? NamedTextColor.GOLD : NamedTextColor.YELLOW));
            if (isPartyLeader) {
                line = line.append(PartyManager.msg(cfg.getMessage("party-list-tag-leader")));
            }
            if (!online) {
                line = line.append(PartyManager.msg(cfg.getMessage("party-list-tag-offline")));
            }
            if (isLeader && !isPartyLeader) {
                line = line.append(Component.text("  "))
                        .append(PartyManager.button("[转让队伍]", NamedTextColor.AQUA,
                                "/zd transfer " + entry.getValue(),
                                "把队长转让给 " + entry.getValue()))
                        .append(Component.text(" "))
                        .append(PartyManager.button("[踢出]", NamedTextColor.RED,
                                "/zd kick " + entry.getValue(),
                                "把 " + entry.getValue() + " 移出队伍"));
            }
            player.sendMessage(line);
        }

        // 队长顺便看到待审核申请，不用再单独执行 /zd approve
        if (isLeader) {
            Map<UUID, String> pending = party.pendingRequests();
            if (!pending.isEmpty()) {
                player.sendMessage(PartyManager.msg(cfg.getMessage("party-approve-header",
                        "count", String.valueOf(pending.size()))));
                for (String name : pending.values()) {
                    player.sendMessage(approvalLine(name));
                }
            }
        }
        player.sendMessage(PartyManager.msg(cfg.getMessage("party-list-hint")));
    }

    /** 一条待审核申请：整条消息点击 = 同意 */
    private Component approvalLine(String name) {
        return PartyManager.approvalLine(plugin.getConfig(), name);
    }

    private void showInfo(Player player) {
        VEConfig cfg = plugin.getConfig();
        Party party = plugin.getPartyManager().getParty(player.getUniqueId());
        if (party == null) {
            player.sendMessage(PartyManager.msg(cfg.getMessage("party-not-in-party")));
            return;
        }
        String leaderName = party.nameOf(party.getLeader());
        player.sendMessage(PartyManager.msg(cfg.getMessage("party-info",
                "code", party.getCode(),
                "leader", leaderName == null ? "?" : leaderName,
                "count", String.valueOf(party.size()),
                "policy", PartyManager.policyName(cfg, party.getJoinPolicy()),
                "approve", stateText(cfg, party.isRequireApprove()),
                "gather", stateText(cfg, party.isAutoGather()))));
    }

    /** 三项设置 + 可点击选项 */
    private void showSettings(Player player, Party party) {
        VEConfig cfg = plugin.getConfig();
        player.sendMessage(PartyManager.msg(cfg.getMessage("party-settings-header")));

        // 只给出"自己这个平台能选"的项：Java 玩家 → Java / 混合，基岩版玩家 → 基岩版 / 混合
        List<Component> policyButtons = new ArrayList<>();
        if (!MatchManager.isBedrockPlayer(plugin, player)) {
            policyButtons.add(PartyManager.button("[ Java ]", NamedTextColor.AQUA,
                    "/zd s policy java", "只允许 Java 版玩家加入；匹配用 Java 池"));
        } else {
            policyButtons.add(PartyManager.button("[ 基岩版 ]", NamedTextColor.AQUA,
                    "/zd s policy bedrock", "只允许基岩版玩家加入；匹配用基岩版池"));
        }
        policyButtons.add(PartyManager.button("[ 混合 ]", NamedTextColor.AQUA,
                "/zd s policy mixed", "两种平台都能加入；匹配时合并两个池（无视个人分开匹配设置）"));

        Component policyLine = PartyManager.msg(cfg.getMessage("party-settings-policy",
                "policy", PartyManager.policyName(cfg, party.getJoinPolicy())));
        for (int i = 0; i < policyButtons.size(); i++) {
            if (i > 0) {
                policyLine = policyLine.append(Component.text(" "));
            }
            policyLine = policyLine.append(policyButtons.get(i));
        }
        player.sendMessage(policyLine);

        sendToggleLine(player, cfg.getMessage("party-settings-approve",
                        "state", stateText(cfg, party.isRequireApprove())),
                "approve", "开启后入队需要队长点同意");
        sendToggleLine(player, cfg.getMessage("party-settings-gather",
                        "state", stateText(cfg, party.isAutoGather())),
                "gather", "开启后队长跨服会自动把全队拉到同一台服务器（队长去大厅时除外）");

        player.sendMessage(PartyManager.msg(cfg.getMessage("party-settings-hint")));
    }

    /** 一行"某项设置：[开启][关闭]"，点击即执行 /zd s &lt;key&gt; on|off */
    private void sendToggleLine(Player player, String text, String key, String hover) {
        player.sendMessage(PartyManager.msg(text)
                .append(Component.text("  "))
                .append(PartyManager.button("[ 开启 ]", NamedTextColor.GREEN,
                        "/zd s " + key + " on", hover))
                .append(Component.text(" "))
                .append(PartyManager.button("[ 关闭 ]", NamedTextColor.RED,
                        "/zd s " + key + " off", hover)));
    }

    private String stateText(VEConfig cfg, boolean on) {
        return cfg.getMessage(on ? "party-state-on" : "party-state-off");
    }

    // ---------------------------------------------------------------- 补全

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        PartyManager parties = plugin.getPartyManager();
        Player self = invocation.source() instanceof Player player ? player : null;
        Party party = self == null ? null : parties.getParty(self.getUniqueId());

        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            List<String> subs = List.of("create", "join", "invite", "list", "leave", "tp",
                    "chat", "settings", "kick", "approve", "deny", "transfer", "info");
            return subs.stream().filter(s -> s.startsWith(prefix)).toList();
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        String prefix = args[1].toLowerCase(Locale.ROOT);
        return switch (sub) {
            case "invite", "yq", "add", "inv" -> onlineNames(self, prefix);
            case "kick", "k", "transfer", "o", "owner", "leader" ->
                    memberNames(party, self, prefix, true);
            case "approve", "a", "deny", "no", "reject", "decline" ->
                    pendingNames(party, self, prefix);
            case "settings", "s", "set" -> args.length == 2
                    ? filter(List.of("policy", "approve", "gather"), prefix)
                    : settingValues(normalizeSettingKey(args[1]), prefix, self);
            default -> List.of();
        };
    }

    /** 在线玩家名（邀请用），排除自己 */
    private List<String> onlineNames(Player self, String prefix) {
        List<String> names = new ArrayList<>();
        for (Player online : plugin.getServer().getAllPlayers()) {
            if (self != null && online.getUniqueId().equals(self.getUniqueId())) {
                continue;
            }
            names.add(online.getUsername());
        }
        return filter(names, prefix);
    }

    private List<String> memberNames(Party party, Player self, String prefix, boolean excludeSelf) {
        if (party == null || self == null || !party.isLeader(self.getUniqueId())) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (Map.Entry<UUID, String> entry : party.members().entrySet()) {
            if (excludeSelf && entry.getKey().equals(self.getUniqueId())) {
                continue;
            }
            names.add(entry.getValue());
        }
        return filter(names, prefix);
    }

    /** 待审核申请人的名字只对队长可见（申请通知本身也只发给队长） */
    private List<String> pendingNames(Party party, Player self, String prefix) {
        if (party == null || self == null || !party.isLeader(self.getUniqueId())) {
            return List.of();
        }
        return filter(new ArrayList<>(party.pendingRequests().values()), prefix);
    }

    private List<String> settingValues(String key, String prefix, Player self) {
        if (key == null) {
            return List.of();
        }
        return switch (key) {
            // policy 只补全"该玩家能选"的取值：Java 玩家得到 java/mixed，基岩版玩家得到 bedrock/mixed
            case "policy" -> self == null || !MatchManager.isBedrockPlayer(plugin, self)
                    ? filter(List.of("java", "mixed"), prefix)
                    : filter(List.of("bedrock", "mixed"), prefix);
            case "approve", "gather" -> filter(List.of("on", "off"), prefix);
            default -> List.of();
        };
    }

    private List<String> filter(List<String> options, String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return options;
        }
        return options.stream()
                .filter(o -> o.toLowerCase(Locale.ROOT).startsWith(prefix))
                .toList();
    }

    // ---------------------------------------------------------------- 解析工具

    /** 子命令解析：完整名与首字母简写都认 */
    private Sub parseSub(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "create", "c", "new", "make" -> Sub.CREATE;
            case "join", "j" -> Sub.JOIN;
            case "list", "l", "ls", "players", "members" -> Sub.LIST;
            case "leave", "quit", "q", "exit" -> Sub.LEAVE;
            case "tp", "t", "warp", "gather", "g" -> Sub.TP;
            case "s", "set", "settings", "sittings" -> Sub.SETTINGS;
            case "kick", "k" -> Sub.KICK;
            case "approve", "accept", "a", "yes", "y" -> Sub.APPROVE;
            case "deny", "no", "reject", "decline" -> Sub.DENY;
            case "invite", "yq", "add", "inv" -> Sub.INVITE;
            case "chat", "p", "pc", "party-chat" -> Sub.CHAT;
            case "transfer", "owner", "o", "lead" -> Sub.TRANSFER;
            case "leader" -> Sub.LEADER;
            case "info", "i", "code", "show" -> Sub.INFO;
            case "help", "h", "?" -> Sub.HELP;
            default -> null;
        };
    }

    /** 设置项名归一化（完整名 / 首字母 / 常见简写） */
    private String normalizeSettingKey(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "policy", "p", "platform", "join", "join-policy", "jp" -> "policy";
            case "approve", "ap", "audit", "review", "r" -> "approve";
            case "gather", "g", "auto", "auto-gather", "autojoin" -> "gather";
            default -> null;
        };
    }

    /**
     * 该玩家能不能把队伍设成这个平台模式：只能选自己所在的平台或"混合"。
     * Java 玩家 → java / mixed；基岩版玩家 → bedrock / mixed。
     * 这样"只收 Java 玩家的队伍"不会突然变成"只收基岩版玩家"。
     */
    private boolean policyAllowedFor(Player player, Party.JoinPolicy policy) {
        if (policy == Party.JoinPolicy.MIXED) {
            return true;
        }
        boolean bedrock = MatchManager.isBedrockPlayer(plugin, player);
        return bedrock ? policy == Party.JoinPolicy.BEDROCK : policy == Party.JoinPolicy.JAVA;
    }

    /** 提示"你只能选哪些"，用于拒绝时的说明 */
    private String allowedPolicyHint(Player player) {
        return MatchManager.isBedrockPlayer(plugin, player) ? "bedrock / mixed" : "java / mixed";
    }

    private Party.JoinPolicy parsePolicy(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "java", "j", "pc" -> Party.JoinPolicy.JAVA;
            case "bedrock", "b", "be", "基岩版", "基岩" -> Party.JoinPolicy.BEDROCK;
            case "mixed", "m", "mix", "all", "混合" -> Party.JoinPolicy.MIXED;
            default -> null;
        };
    }

    /** on/true/yes/1/开 → true；off/false/no/0/关 → false */
    private Boolean parseToggle(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "on", "true", "yes", "1", "开", "开启" -> Boolean.TRUE;
            case "off", "false", "no", "0", "关", "关闭" -> Boolean.FALSE;
            default -> null;
        };
    }

    /** 参数里去掉第一个（子命令）之后的剩余部分 */
    private static String[] tail(String[] args) {
        String[] rest = new String[args.length - 1];
        System.arraycopy(args, 1, rest, 0, rest.length);
        return rest;
    }
}
