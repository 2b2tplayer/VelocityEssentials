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
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 举报系统的"界面部分"（子服侧）。
 *
 * <p>命令本身注册在<b>代理</b>（{@code /report}、{@code /r}、{@code /jb}）：手输 ID 时要在
 * <b>整个网络</b>里查这个人是否在线，只有代理看得到全局在线列表。代理查完（不在线就当场提示
 * "玩家不在线"）之后，通过 {@code ve:report-gui} 通道让玩家所在的子服把界面画出来 ——
 * 因为"当前世界的玩家"和箱子界面只有子服能做。
 *
 * <ul>
 *   <li>无目标 → 列表 HUD，列出<b>你当前所在世界</b>的玩家（头像 + 距离，由近到远）；</li>
 *   <li>有目标 → 直接进举报类别界面（目标可以在别的子服，界面里会标出他所在的服务器）；</li>
 *   <li>类别：使用作弊程序 / 辱骂 / 熊孩子 / 其他（"其他"需要到聊天栏输入原因）；</li>
 *   <li>提交后通过 {@code ve:report} 通道转交代理，由代理广播给所有在线管理员
 *       （带可点击的 [隐身传送]，点击即 {@code /pptp <被举报人>}）。</li>
 * </ul>
 */
public class ReportGui implements Listener {

    /** 与 Velocity 端 VelocityEssentials.REPORT_CHANNEL 保持一致（子服 -> 代理：提交举报） */
    public static final String REPORT_CHANNEL = "ve:report";
    /** 与 Velocity 端 VelocityEssentials.REPORT_GUI_CHANNEL 保持一致（代理 -> 子服：打开举报界面） */
    public static final String REPORT_GUI_CHANNEL = "ve:report-gui";
    /** 与 Velocity 端 VelocityEssentials.REPORT_LIST_CHANNEL 保持一致（子服 -> 代理：回报当前世界玩家名单） */
    public static final String REPORT_LIST_CHANNEL = "ve:report-list";

    /** 选人界面最多列出的玩家数（第 6 排留给提示物品） */
    private static final int TARGET_SLOTS = 45;
    /** 选人界面里"关闭"按钮的位置 */
    private static final int CLOSE_SLOT = 49;
    /** 选"其他"后等待聊天栏输入的时限；超时自动作废，避免之后随口一句聊天被当成举报原因 */
    private static final long INPUT_TIMEOUT_MS = 120_000L;

    /** 举报类别：code 会随负载发给代理，由代理侧翻译成消息文件里的文案 */
    private record Category(String code, Material icon, String name, String lore, boolean needsDetail) {
    }

    private static final List<Category> CATEGORIES = List.of(
            new Category("cheat", Material.DIAMOND_SWORD, "使用作弊程序", "外挂、加速、自动点击、宏等", false),
            new Category("abuse", Material.PAPER, "辱骂", "侮辱、人身攻击、恶意刷屏", false),
            new Category("grief", Material.TNT, "熊孩子", "破坏他人建筑、恶意捣乱、堵出生点", false),
            new Category("other", Material.WRITABLE_BOOK, "其他", "点击后在聊天栏输入具体原因", true)
    );

    /** 类别物品在界面里的槽位，紧贴排列（第 2 排前四个） */
    private static final int[] CATEGORY_SLOTS = {10, 11, 12, 13};
    /** 顶部中间放被举报人头像的槽位 */
    private static final int TARGET_HEAD_SLOT = 4;

    /** 玻璃板边框由 VEBridgePlugin.namedPane(title) 按界面单独生成 */

    /** 27 格（3×9）箱子的外圈槽位：第 1 行 + 第 3 行 + 第 2 行两端 */
    private static final Set<Integer> OUTER_27 = Set.of(
            0, 1, 2, 3, 4, 5, 6, 7, 8,
            9,                                      17,
            18, 19, 20, 21, 22, 23, 24, 25, 26
    );

    private final VEBridgePlugin plugin;
    /** 处罚流程：管理员点头像时直接跳过来，跳过普通玩家的"选举报类别" */
    private final PunishGui punishGui;

    /** 玩家 UUID -> 当前举报会话（选人 / 选类别 / 等待聊天输入） */
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    public ReportGui(VEBridgePlugin plugin, PunishGui punishGui) {
        this.plugin = plugin;
        this.punishGui = punishGui;
    }

    /**
     * 被举报对象。{@code uuid} / {@code serverName} 可能为 null（旧版代理没带这些字段时）。
     *
     * @param serverName 目标所在的 Velocity 服务器名；目标在本服时可为 null
     */
    private record Target(String name, UUID uuid, String serverName) {
    }

    /** 一次举报流程的状态。{@code target == null} 表示还停在"选人"界面 */
    private static final class Session {
        Target target;
        /** 选人界面里按槽位顺序列出的玩家名（仅"选人"阶段用） */
        List<String> shown = List.of();
        /** 已点"其他"、正在等聊天输入时，这里记录被选中的类别；否则为 null */
        Category pending;
        long since = System.currentTimeMillis();

        boolean awaitingDetail() {
            return pending != null;
        }
    }

    /**
     * 处理代理发来的"打开举报界面"请求（{@code ve:report-gui}）。
     * 负载 = 举报人名 + 是否有指定目标 + 目标名 + 目标 UUID + 目标所在服务器名
     *        + 是否只要名单（boolean，可选；基岩版玩家走原生表单时才带）。
     */
    public void handleOpenRequest(byte[] message) {
        final String requesterName;
        final boolean hasTarget;
        final String targetName;
        final String targetUuidText;
        final String targetServer;
        final boolean listOnly;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            requesterName = in.readUTF();
            hasTarget = in.readBoolean();
            targetName = in.readUTF();
            targetUuidText = in.readUTF();
            targetServer = in.readUTF();
            // 第 6 个字段是后加的：旧版代理只发 5 个字段，所以要判一下还有没有数据
            listOnly = in.available() > 0 && in.readBoolean();
        } catch (Exception e) {
            plugin.getLogger().warning("收到异常的举报界面请求，已忽略：" + e.getMessage());
            return;
        }

        // 插件消息回调跑在 Netty 线程上，开界面 / 操作玩家必须切回该举报人所属的线程上执行。
        // 不写死 Bukkit.getScheduler()：Folia 系服务端没有全局主线程，界面只能开在该玩家
        // 实体所属的区域线程上（FoliaScheduler 内部按端自动分流）
        Player requester = Bukkit.getPlayerExact(requesterName);
        FoliaScheduler.runFor(plugin, requester, () -> {
            if (requester == null) {
                // 玩家在这几十毫秒里离线或跨服了，界面没必要再开
                plugin.getLogger().info("举报界面请求到达时玩家 " + requesterName
                        + " 已不在本服，忽略（可能刚好跨服了）");
                return;
            }
            if (listOnly) {
                // 基岩版玩家：表单由代理发（子服一般没装 Floodgate），这里只把名单回传过去
                sendWorldPlayerList(requester);
                return;
            }
            if (!hasTarget) {
                openTargetSelect(requester);
                return;
            }
            UUID uuid = null;
            try {
                uuid = UUID.fromString(targetUuidText);
            } catch (IllegalArgumentException ignored) {
                // 没带 UUID 也能开界面，只是头像拿不到皮肤
            }
            openCategory(requester, new Target(targetName, uuid, targetServer));
        });
    }

    /**
     * 把"你当前世界的其他玩家"回传给代理（{@code ve:report-list}）。
     *
     * <p>基岩版玩家要的是原生表单，而表单得由装了 Floodgate 的代理来发；世界名单只有子服拿得到，
     * 于是名单先上来、界面在代理那边生成。由近到远排序，和箱子界面的 {@link #openTargetSelect} 一致。
     */
    private void sendWorldPlayerList(Player reporter) {
        String worldName = reporter.getWorld().getName();
        List<Player> others = new ArrayList<>();
        for (Player other : reporter.getWorld().getPlayers()) {
            if (!other.getUniqueId().equals(reporter.getUniqueId())) {
                others.add(other);
            }
        }
        others.sort(Comparator.comparingDouble(
                p -> p.getLocation().distanceSquared(reporter.getLocation())));
        int shown = Math.min(others.size(), TARGET_SLOTS);

        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(reporter.getName());
            out.writeUTF(worldName);
            out.writeInt(shown);
            for (int i = 0; i < shown; i++) {
                Player other = others.get(i);
                out.writeUTF(other.getName());
                out.writeUTF(other.getUniqueId().toString());
            }
            out.flush();
            reporter.sendPluginMessage(plugin, REPORT_LIST_CHANNEL, buffer.toByteArray());
            plugin.getLogger().info("基岩版玩家 " + reporter.getName() + " 请求举报，已回报世界 "
                    + worldName + " 的 " + shown + " 名玩家给代理（表单由代理弹出）");
        } catch (Exception e) {
            plugin.getLogger().warning("回报当前世界玩家名单失败(" + REPORT_LIST_CHANNEL + ")：" + e);
            reporter.sendMessage("§b澜屿»§c举报界面打开失败，请稍后再试。");
        }
    }

    /** 打开"当前世界玩家"列表（箱子 HUD）：只列 {@link Player#getWorld()} 内的玩家，不含自己 */
    private void openTargetSelect(Player reporter) {
        String worldName = reporter.getWorld().getName();
        List<Player> others = new ArrayList<>();
        for (Player other : reporter.getWorld().getPlayers()) {
            if (!other.getUniqueId().equals(reporter.getUniqueId())) {
                others.add(other);
            }
        }
        if (others.isEmpty()) {
            reporter.sendMessage("§b澜屿»§c世界 §f" + worldName + "§c 当前没有其他玩家可举报。");
            return;
        }
        // 由近到远：正在你身边开挂的那个人几乎一定排在最前面
        others.sort(Comparator.comparingDouble(
                p -> p.getLocation().distanceSquared(reporter.getLocation())));
        int shown = Math.min(others.size(), TARGET_SLOTS);

        Inventory inventory = Bukkit.createInventory(null, 54,
                Component.text(plugin.title("举报-选择玩家")));
        List<String> names = new ArrayList<>(shown);
        for (int i = 0; i < shown; i++) {
            Player other = others.get(i);
            inventory.setItem(i, head(new Target(other.getName(), other.getUniqueId(), null), reporter));
            names.add(other.getName());
        }
        inventory.setItem(CLOSE_SLOT, simple(Material.BARRIER, "§c关闭", List.of(
                "§7世界 §f" + worldName + " §7共 §f" + others.size() + " §7名其他玩家"
                        + (others.size() > shown ? "（已按距离列出最近的 §f" + shown + " §7名）" : ""),
                "§7点击上面的玩家头像即可举报")));

        Session session = new Session();
        session.shown = names;
        sessions.put(reporter.getUniqueId(), session);
        reporter.openInventory(inventory);
    }

    /** 打开举报类别界面（顶部放被举报人的头像，第 2 排是四个类别） */
    private void openCategory(Player reporter, Target target) {
        Inventory inventory = Bukkit.createInventory(null, 27, Component.text(plugin.title("举报-选择类别")));
        inventory.setItem(TARGET_HEAD_SLOT, head(target, reporter));
        for (int i = 0; i < CATEGORIES.size(); i++) {
            Category category = CATEGORIES.get(i);
            inventory.setItem(CATEGORY_SLOTS[i], simple(category.icon(), "§e§l" + category.name(), List.of(
                    "§7" + category.lore(),
                    category.needsDetail() ? "§b▶ 点击后在聊天栏输入原因" : "§b▶ 点击提交举报")));
        }
        fillBorder(inventory, CATEGORY_SLOTS, plugin.title("举报-选择类别"), TARGET_HEAD_SLOT);

        Session session = new Session();
        session.target = target;
        sessions.put(reporter.getUniqueId(), session);
        reporter.openInventory(inventory);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        // 我们的箱子一律只读：先 cancel 再处理逻辑，避免被其他插件（反作弊/权限插件）
        // 在更低优先级修改光标，导致"点一下物品被取出"这种匪夷所思的 bug
        event.setCancelled(true);
        // rawSlot 是相对整个视图的编号：负数 = 点击在窗口外；>= topSize = 点击在自己背包
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            // 自己背包里的操作放行（不然玩家没法中途拿东西），
            // 但如果有人把我们箱子里的物品拖到自己背包里也要拦
            if (event.getClick().isShiftClick() && slot >= event.getView().getTopInventory().getSize()) {
                event.setCancelled(true);
            }
            return;
        }

        if (session.target == null) {
            handleSelectClick(player, session, slot);
        } else {
            handleCategoryClick(player, session, slot);
        }
    }

    private void handleSelectClick(Player player, Session session, int slot) {
        if (slot == CLOSE_SLOT) {
            player.closeInventory();
            return;
        }
        if (slot >= session.shown.size()) {
            return;
        }
        Player target = Bukkit.getPlayerExact(session.shown.get(slot));
        if (target == null) {
            player.sendMessage("§b澜屿»§c该玩家已经离开了，请重新输入 §f/report§c。");
            player.closeInventory();
            return;
        }
        // 管理员点头像 → 跳过普通玩家的"选举报类别→提交举报"，直接进处罚流程
        if (player.hasPermission("admin.velocityessentials.report")) {
            player.closeInventory();
            sessions.remove(player.getUniqueId());
            punishGui.openReason(player, target.getName());
            return;
        }
        openCategory(player, new Target(target.getName(), target.getUniqueId(), null));
    }

    private void handleCategoryClick(Player player, Session session, int slot) {
        Category category = categoryAt(slot);
        if (category == null) {
            return;
        }
        Target target = session.target;

        if (category.needsDetail()) {
            // 先标记"等输入"再关界面：InventoryCloseEvent 里对这类会话特意保留，不会被清掉
            session.pending = category;
            session.since = System.currentTimeMillis();
            player.closeInventory();
            player.sendMessage("§b澜屿»§e请在聊天栏输入举报 §f" + target.name() + "§e 的具体原因。");
            player.sendMessage("§b澜屿»§7输入 §f取消 §7可放弃；§f" + (INPUT_TIMEOUT_MS / 1000) + " 秒 §7内未输入将自动作废。");
            return;
        }

        sessions.remove(player.getUniqueId());
        player.closeInventory();
        submit(player, target.name(), category, "");
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (sessions.containsKey(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /** 界面关闭：清掉会话，只有"等聊天输入"的会话例外 */
    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session != null && !session.awaitingDetail()) {
            sessions.remove(player.getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    /** "其他"类别的聊天栏输入：这条消息会被当作举报原因，不广播出去 */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.awaitingDetail()) {
            return;
        }
        if (System.currentTimeMillis() - session.since > INPUT_TIMEOUT_MS) {
            sessions.remove(player.getUniqueId());
            player.sendMessage("§b澜屿»§c举报已作废（等待输入超时）。请重新输入 §f/report§c。");
            return;
        }

        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        event.setCancelled(true); // 这不是聊天内容，不广播给其他玩家
        sessions.remove(player.getUniqueId());

        if (text.isEmpty() || text.equalsIgnoreCase("取消") || text.equalsIgnoreCase("cancel")) {
            player.sendMessage("§b澜屿»§7已取消举报。");
            return;
        }
        submit(player, session.target.name(), session.pending, text);
    }

    /** 把举报通过 ve:report 转交代理，由代理广播给全服在线管理员 */
    private void submit(Player reporter, String targetName, Category category, String detail) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(targetName);
            out.writeUTF(category.code());
            out.writeUTF(detail);
            // 首字段不是参数而是"谁举报的"：代理收到的 source 是 ServerConnection 而非 Player，
            // 光看 source 认不出举报人，所以身份必须跟着负载走（与 /pp、/go 的转发同款做法）
            out.writeUTF(reporter.getUniqueId().toString());
            reporter.sendPluginMessage(plugin, REPORT_CHANNEL, buffer.toByteArray());

            reporter.sendMessage("§b澜屿»§a举报已提交，感谢反馈！管理员会尽快处理。");
            plugin.getLogger().info("玩家 " + reporter.getName() + " 举报 " + targetName
                    + "（" + category.name() + (detail.isEmpty() ? "" : "：" + detail) + "），已转交代理");
        } catch (Exception e) {
            // 这条链路断掉时玩家只会"什么都没发生"，所以必须既提示玩家也吼控制台
            plugin.getLogger().warning("举报发送失败(" + REPORT_CHANNEL + ")：" + e);
            reporter.sendMessage("§b澜屿»§c举报发送失败，请稍后再试。");
        }
    }

    /**
     * 玩家头像物品。
     *
     * <p>三种情况：目标就在你所在世界（显示距离 + 世界）／目标在这台子服的别的世界
     * （显示世界名，<b>不能</b>算距离——跨世界算距离会直接抛异常）／目标在别的子服
     * （显示他所在的服务器名）。
     */
    private ItemStack head(Target target, Player reporter) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) item.getItemMeta();
        if (meta == null) {
            return item;
        }
        Player local = Bukkit.getPlayerExact(target.name());
        if (local != null) {
            meta.setOwningPlayer(local);
        } else if (target.uuid() != null) {
            // 目标在别的子服：用 UUID 取皮肤（在线玩家不需要联网查询）
            meta.setOwningPlayer(Bukkit.getOfflinePlayer(target.uuid()));
        }
        meta.displayName(msg("§e" + target.name()));

        if (local != null && local.getWorld().equals(reporter.getWorld())) {
            meta.lore(toLore(List.of(
                    "§7距离：§f" + (int) local.getLocation().distance(reporter.getLocation()) + " §7格",
                    "§7世界：§f" + local.getWorld().getName(),
                    "§e▶ 点击举报该玩家")));
        } else if (local != null) {
            meta.lore(toLore(List.of(
                    "§7世界：§f" + local.getWorld().getName(),
                    "§7（和你在同一台服务器，但不在同一个世界）",
                    "§e▶ 点击举报该玩家")));
        } else {
            meta.lore(toLore(List.of(
                    "§7所在服务器：§f" + (target.serverName() == null || target.serverName().isEmpty()
                            ? "未知" : target.serverName()),
                    "§7（跨服举报，他不在你所在的服务器）",
                    "§e▶ 点击举报该玩家")));
        }
        item.setItemMeta(meta);
        return item;
    }

    /**
     * 只在 27 格外圈铺玻璃板，内部留白（按钮和 extra 指定的槽位保留）。
     *
     * @param usedSlots 按钮等实际物品槽位
     * @param extra     额外跳过的槽位（如顶部被举报人头像）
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

    /** 普通图标物品（图标 + 名字 + 多行说明） */
    private ItemStack simple(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(msg(name));
            meta.lore(toLore(lore));
            item.setItemMeta(meta);
        }
        return item;
    }

    private static Category categoryAt(int slot) {
        for (int i = 0; i < CATEGORY_SLOTS.length; i++) {
            if (CATEGORY_SLOTS[i] == slot) {
                return CATEGORIES.get(i);
            }
        }
        return null;
    }

    /** 旧版 § 颜色文本 → 组件；统一关掉原版对物品名 / lore 默认加上的斜体 */
    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy)
                .decoration(TextDecoration.ITALIC, false);
    }

    private static List<Component> toLore(List<String> lore) {
        List<Component> lines = new ArrayList<>(lore.size());
        for (String line : lore) {
            lines.add(msg(line));
        }
        return lines;
    }
}
