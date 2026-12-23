package com.bladehonor.ve.paper;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Java 版的「处罚流程」箱子界面（子服侧）。
 *
 * <p>这套界面是<b>多个入口共用</b>的：
 * <ul>
 *   <li>{@code /gm1} 举报管理台里点「正在观察的玩家」或任何一条被举报人 → 从 GmGui 过来；</li>
 *   <li>{@code /report} 里管理员（{@code admin.velocityessentials.report} 权限）点选人界面的玩家头像 → 从 ReportGui 过来，
 *       跳过普通玩家的「选举报类别 → 提交举报」，直接处罚；</li>
 *   <li>基岩版管理员则在代理侧由 {@code GmForms} 走同样的流程（forms 和箱子的业务规则完全一致）。</li>
 * </ul>
 *
 * <p>三个界面：
 * <ol>
 *   <li><b>处罚原因</b>（27 格）：6 个原因，按 {@link Kind} 分流；</li>
 *   <li><b>静言时长</b>（27 格）：仅"辱骂玩家"走这条，默认原因 "违规发言"；</li>
 *   <li><b>封禁时长</b>（27 格）：除了"辱骂"以外的所有原因走这条；"其他"先让管理员在聊天框输入自定义原因再进这里。</li>
 * </ol>
 *
 * <p>处罚指令在<b>本子服</b>以控制台身份执行（LiteBans 装在子服上）；执行完通过
 * {@code ve:gm} 回传代理，把这条举报标记为已处理。
 */
public class PunishGui implements Listener {

    public enum Kind {
        /** 进入静言时长界面（/tempmute / /mute） */
        MUTE,
        /** 先等聊天框输入自定义原因，再进封禁时长界面 */
        CUSTOM,
        /** 直接进封禁时长界面（/tempban / /ban / /tempbanip） */
        BAN
    }

    /** 处罚原因 */
    public record Reason(String label, String defaultCommandReason, Material icon, Kind kind) {
    }

    /** 封禁时长 */
    public record Duration(String label, String timeArg, Material icon, boolean ipBan, boolean permanent) {
    }

    /** 静言时长；permanent = /mute（无时长） */
    public record MuteDuration(String label, String timeArg, Material icon, boolean permanent) {
    }

    public static final List<Reason> REASONS = List.of(
            new Reason("使用作弊程序", "使用作弊程序", Material.DIAMOND_SWORD, Kind.BAN),
            new Reason("昵称违规", "昵称违规", Material.NAME_TAG, Kind.BAN),
            new Reason("辱骂玩家", "违规发言", Material.PAPER, Kind.MUTE),
            new Reason("熊孩子", "熊孩子", Material.TNT, Kind.BAN),
            new Reason("不正当游戏行为", "不正当游戏行为", Material.SHIELD, Kind.BAN),
            new Reason("其他", "违规行为", Material.WRITABLE_BOOK, Kind.CUSTOM)
    );

    public static final List<MuteDuration> MUTE_DURATIONS = List.of(
            new MuteDuration("静言 30 分钟", "30m", Material.CLOCK, false),
            new MuteDuration("静言 1 小时", "1h", Material.COMPASS, false),
            new MuteDuration("静言 6 小时", "6h", Material.SUNFLOWER, false),
            new MuteDuration("静言 1 天", "1d", Material.IRON_DOOR, false),
            new MuteDuration("静言 7 天", "7d", Material.LANTERN, false),
            new MuteDuration("静言 30 天", "30d", Material.END_ROD, false)
    );

    public static final List<Duration> DURATIONS = List.of(
            new Duration("封禁 30 天", "30d", Material.IRON_BLOCK, false, false),
            new Duration("封禁 90 天", "90d", Material.GOLD_BLOCK, false, false),
            new Duration("永久封禁", "", Material.NETHERITE_BLOCK, false, true),
            new Duration("封禁 IP 180 天", "180d", Material.BARRIER, true, false)
    );

    // 槽位：6 个原因一行放满（10~15），返回在 22
    private static final int[] REASON_SLOTS = {10, 11, 12, 13, 14, 15};
    // 静言时长一行 6 个
    private static final int[] MUTE_SLOTS = {10, 11, 12, 13, 14, 15};
    // 封禁时长 4 个紧贴（第 2 排前四格）
    private static final int[] DURATION_SLOTS = {10, 11, 12, 13};
    private static final int BACK_SLOT = 22;

    /** 玻璃板边框由 VEBridgePlugin.namedPane(title) 按界面单独生成 */

    /** 27 格（3×9）箱子的外圈槽位：第 1 行 + 第 3 行 + 第 2 行两端，其他内部格子保持留白 */
    private static final Set<Integer> OUTER_27 = Set.of(
            0, 1, 2, 3, 4, 5, 6, 7, 8,
            9,                                      17,
            18, 19, 20, 21, 22, 23, 24, 25, 26
    );

    /** 静言/封禁的聊天输入时限（"其他"原因等管理员输入具体原因） */
    private static final long INPUT_TIMEOUT_MS = 120_000L;

    private enum Stage { REASON, MUTE_DURATION, DURATION }

    private static final class Session {
        Stage stage = Stage.REASON;
        String target;
        /** 当前选好的原因（REASON 阶段 / MUTE_DURATION 阶段用） */
        Reason reason;
        /** DURATION 阶段：实际拼 LiteBans 指令用的原因文案（可能是 defaultCommandReason，也可能是管理员自定义的） */
        String commandReason;
        /** "其他"原因时等待聊天框输入 */
        boolean awaitingCustomInput;
        long since = System.currentTimeMillis();
        Inventory inventory;
    }

    public static final class PunishHolder implements InventoryHolder {
        private Inventory inventory;
        void setInventory(Inventory inventory) { this.inventory = inventory; }
        @Override public Inventory getInventory() { return inventory; }
    }

    private final VEBridgePlugin plugin;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    public PunishGui(VEBridgePlugin plugin) {
        this.plugin = plugin;
    }

    // -------------------------------------------------------------- 对外入口

    /**
     * 打开处罚原因界面。
     *
     * @param admin 管理员
     * @param target 被处罚玩家
     */
    public void openReason(Player admin, String target) {
        openReason(admin, target, null, null);
    }

    /**
     * @param existingTargetUuid 目标 UUID（已有可传，没有就 null；用于画头像皮肤）
     * @param existingTargetName 目标所在服务器名（已有可传，没有就 null）
     */
    public void openReason(Player admin, String target, String existingTargetUuid,
                           String existingTargetServerName) {
        UUID uuid = null;
        if (existingTargetUuid != null && !existingTargetUuid.isBlank()) {
            try { uuid = UUID.fromString(existingTargetUuid); } catch (IllegalArgumentException ignored) {}
        }
        _openReason(admin, target, uuid);
    }

    private void _openReason(Player admin, String target, UUID targetUuid) {
        PunishHolder holder = new PunishHolder();
        Inventory inventory = Bukkit.createInventory(holder, 27,
                Component.text(plugin.title("处罚-选择原因")));
        holder.setInventory(inventory);

        for (int i = 0; i < REASONS.size(); i++) {
            Reason reason = REASONS.get(i);
            String hint = switch (reason.kind()) {
                case MUTE -> "§b▶ 点击后选择静言时长（默认原因：违规发言）";
                case CUSTOM -> "§b▶ 点击后在聊天栏输入具体原因，再选封禁时长";
                case BAN -> "§b▶ 点击后选择封禁时长";
            };
            inventory.setItem(REASON_SLOTS[i], simple(reason.icon(), "§e§l" + reason.label(),
                    List.of("§7处罚对象：§f" + target, hint)));
        }
        inventory.setItem(BACK_SLOT, simple(Material.ARROW, "§7关闭", List.of("§7不处罚，关闭界面")));
        fillBorder(inventory, REASON_SLOTS, plugin.title("处罚-选择原因"), BACK_SLOT);

        Session session = new Session();
        session.target = target;
        session.stage = Stage.REASON;
        session.inventory = inventory;
        sessions.put(admin.getUniqueId(), session);
        admin.openInventory(inventory);
    }

    /** 静言时长界面（被 Reason.Kind.MUTE 分支命中） */
    private void openMuteDuration(Player admin, Session session) {
        PunishHolder holder = new PunishHolder();
        Inventory inventory = Bukkit.createInventory(holder, 27,
                Component.text(plugin.title("处罚-选择静言时长")));
        holder.setInventory(inventory);

        for (int i = 0; i < MUTE_DURATIONS.size(); i++) {
            MuteDuration d = MUTE_DURATIONS.get(i);
            String cmd = "tempmute " + session.target + " " + d.timeArg() + " " + session.reason.defaultCommandReason();
            inventory.setItem(MUTE_SLOTS[i], simple(d.icon(), "§c§l" + d.label(), List.of(
                    "§7处罚对象：§f" + session.target,
                    "§7处罚原因：§f" + session.reason.defaultCommandReason(),
                    "§7将执行：§f/" + cmd,
                    "§b▶ 点击立即执行")));
        }
        inventory.setItem(BACK_SLOT, simple(Material.ARROW, "§7返回选择原因", List.of("§7回到处罚原因界面")));
        fillBorder(inventory, MUTE_SLOTS, plugin.title("处罚-选择静言时长"), BACK_SLOT);

        session.stage = Stage.MUTE_DURATION;
        session.inventory = inventory;
        sessions.put(admin.getUniqueId(), session);
        admin.openInventory(inventory);
    }

    /** 封禁时长界面（被 Reason.Kind.BAN 或"其他"自定义原因输入完成后命中） */
    private void openDuration(Player admin, Session session) {
        PunishHolder holder = new PunishHolder();
        Inventory inventory = Bukkit.createInventory(holder, 27,
                Component.text(plugin.title("处罚-选择时长")));
        holder.setInventory(inventory);

        for (int i = 0; i < DURATIONS.size(); i++) {
            Duration d = DURATIONS.get(i);
            inventory.setItem(DURATION_SLOTS[i], simple(d.icon(), "§c§l" + d.label(), List.of(
                    "§7处罚对象：§f" + session.target,
                    "§7处罚原因：§f" + session.commandReason,
                    "§7将执行：§f/" + banCommand(session.target, session.commandReason, d),
                    "§b▶ 点击立即执行")));
        }
        inventory.setItem(BACK_SLOT, simple(Material.ARROW, "§7返回选择原因", List.of("§7回到处罚原因界面")));
        fillBorder(inventory, DURATION_SLOTS, plugin.title("处罚-选择时长"), BACK_SLOT);

        session.stage = Stage.DURATION;
        session.inventory = inventory;
        sessions.put(admin.getUniqueId(), session);
        admin.openInventory(inventory);
    }

    // -------------------------------------------------------------- 点击 + 聊天输入

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof PunishHolder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) { return; }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) { return; }
        Session session = sessions.get(player.getUniqueId());
        if (session == null) { player.closeInventory(); return; }

        switch (session.stage) {
            case REASON -> {
                if (slot == BACK_SLOT) {
                    player.closeInventory();
                    return;
                }
                for (int i = 0; i < REASON_SLOTS.length; i++) {
                    if (REASON_SLOTS[i] != slot) continue;
                    Reason r = REASONS.get(i);
                    session.reason = r;
                    switch (r.kind()) {
                        case MUTE -> openMuteDuration(player, session);
                        case CUSTOM -> {
                            // 关界面，等聊天框输入；session 里 awaitingCustomInput 为 true
                            session.awaitingCustomInput = true;
                            session.since = System.currentTimeMillis();
                            player.closeInventory();
                            player.sendMessage("§e请在聊天栏输入对 §f" + session.target
                                    + "§e 的自定义处罚原因（" + (INPUT_TIMEOUT_MS / 1000) + " 秒内有效）");
                            player.sendMessage("§7输入 §f取消 §7放弃；输入 §f默认 §7用默认原因「" + r.defaultCommandReason() + "」");
                        }
                        case BAN -> {
                            session.commandReason = r.defaultCommandReason();
                            openDuration(player, session);
                        }
                    }
                    return;
                }
            }
            case MUTE_DURATION -> {
                if (slot == BACK_SLOT) {
                    _openReason(player, session.target, null);
                    return;
                }
                for (int i = 0; i < MUTE_SLOTS.length; i++) {
                    if (MUTE_SLOTS[i] != slot) continue;
                    MuteDuration d = MUTE_DURATIONS.get(i);
                    player.closeInventory();
                    String cmd = muteCommand(session.target, session.reason.defaultCommandReason(), d);
                    execute(player, cmd);
                    reportPunished(player, session.target, d.label());
                    sessions.remove(player.getUniqueId());
                    return;
                }
            }
            case DURATION -> {
                if (slot == BACK_SLOT) {
                    _openReason(player, session.target, null);
                    return;
                }
                for (int i = 0; i < DURATION_SLOTS.length; i++) {
                    if (DURATION_SLOTS[i] != slot) continue;
                    Duration d = DURATIONS.get(i);
                    player.closeInventory();
                    String cmd = banCommand(session.target, session.commandReason, d);
                    execute(player, cmd);
                    reportPunished(player, session.target, d.label());
                    sessions.remove(player.getUniqueId());
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof PunishHolder) {
            event.setCancelled(true);
        }
    }

    /** 关掉"正常界面"时清会话；"等待聊天输入"阶段因为 inventory 为 null，不会被这条误伤 */
    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        Session session = sessions.get(player.getUniqueId());
        if (session != null && session.inventory != null && session.inventory == event.getInventory()) {
            sessions.remove(player.getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    /** "其他"原因的聊天框输入：这条消息被当作处罚原因，不广播出去 */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCustomInput(AsyncChatEvent event) {
        Player player = event.getPlayer();
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.awaitingCustomInput) return;
        if (System.currentTimeMillis() - session.since > INPUT_TIMEOUT_MS) {
            sessions.remove(player.getUniqueId());
            player.sendMessage("§c处罚已作废（等待输入超时）。请重新进入处罚界面。");
            return;
        }
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        event.setCancelled(true);
        session.awaitingCustomInput = false;

        if (text.isEmpty() || text.equalsIgnoreCase("取消") || text.equalsIgnoreCase("cancel")) {
            player.sendMessage("§7已取消处罚。");
            sessions.remove(player.getUniqueId());
            return;
        }
        if (text.equalsIgnoreCase("默认") || text.equalsIgnoreCase("default")) {
            text = session.reason.defaultCommandReason();
            player.sendMessage("§7已使用默认原因：§f" + text);
        }
        session.commandReason = text;
        openDuration(player, session);
    }

    // -------------------------------------------------------------- 指令拼装（与代理侧 Punish 规则一致）

    private static String banCommand(String target, String commandReason, Duration d) {
        if (d.permanent()) return "ban " + target + " " + commandReason;
        if (d.ipBan()) return "tempbanip " + target + " " + d.timeArg() + " " + commandReason;
        return "tempban " + target + " " + d.timeArg() + " " + commandReason;
    }

    private static String muteCommand(String target, String commandReason, MuteDuration d) {
        if (d.permanent()) return "mute " + target + " " + commandReason;
        return "tempmute " + target + " " + d.timeArg() + " " + commandReason;
    }

    // -------------------------------------------------------------- 执行 + 标记已处理

    private void execute(Player admin, String command) {
        plugin.getLogger().info("处罚：管理员 " + admin.getName() + " 执行 /" + command);
        try {
            // 以管理员本人身份下发：LiteBans 的 banned_by / 封禁记录里才会显示真实操作人，
            // 而不是统一的 "Console"
            Bukkit.dispatchCommand(admin, command);
            admin.sendMessage("§a已执行处罚：§f/" + command);
        } catch (Exception e) {
            plugin.getLogger().warning("执行处罚指令失败（/" + command + "）：" + e);
            admin.sendMessage("§c处罚指令执行失败，请检查本服是否安装了 LiteBans，以及你是否有对应处罚权限。");
        }
    }

    /**
     * 把"处罚已执行"通知代理（{@code ve:gm} 的 {@code punished} 动作）。
     *
     * <p>代理收到后会：把该被举报人的举报标记为已处理（从 /gm1 列表消失），
     * 并给当时<b>在线</b>的举报人发一条"你举报的玩家已受到处罚"的感谢消息。
     *
     * @param punishLabel 处罚档位文案（如 "封禁 30 天"），会填进感谢消息里
     */
    private void reportPunished(Player admin, String target, String punishLabel) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF("punished");
            // 负载只有一个字符串字段，用制表符把"目标名"和"处罚档位"拼在一起
            out.writeUTF(target + "\t" + punishLabel);
            out.writeUTF(admin.getUniqueId().toString());
            out.flush();
            admin.sendPluginMessage(plugin, "ve:gm", buffer.toByteArray());
        } catch (Exception e) {
            plugin.getLogger().warning("上报处罚结果失败（punished," + target + ")：" + e);
        }
    }

    // -------------------------------------------------------------- 工具

    /**
     * 只在 27 格外圈铺玻璃板，内部留白（按钮和 extra 指定的槽位保留）。
     *
     * @param usedSlots 按钮等实际物品槽位
     * @param extra     额外跳过的槽位（如返回按钮）
     */
    private static void fillBorder(Inventory inv, int[] usedSlots, String title, int... extra) {
        ItemStack border = VEBridgePlugin.namedPane(title);
        Set<Integer> used = new HashSet<>();
        for (int s : usedSlots) used.add(s);
        for (int s : extra) used.add(s);
        for (int slot : OUTER_27) {
            if (!used.contains(slot)) inv.setItem(slot, border);
        }
    }

    private ItemStack simple(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(msg(name));
            meta.lore(lore.stream().map(PunishGui::msg).toList());
            item.setItemMeta(meta);
        }
        return item;
    }

    /** 旧版 § 颜色文本 → 组件；统一关掉原版对物品名 / lore 默认加上的斜体 */
    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy)
                .decoration(TextDecoration.ITALIC, false);
    }
}
