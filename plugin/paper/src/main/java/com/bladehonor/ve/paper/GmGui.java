package com.bladehonor.ve.paper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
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
import org.bukkit.inventory.meta.SkullMeta;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 举报管理台 {@code /gm1} 的「举报列表」箱子（子服侧，Java 版管理员用）。
 *
 * <p>三个界面里，只有<b>举报列表</b>属于 GmGui —— 处罚原因 / 静言时长 / 封禁时长
 * 已经抽到独立的 {@link PunishGui} 里，本类只负责：
 * <ul>
 *   <li>收到代理的 {@code ve:gm-open}，把全部有效举报画成 54 格箱子（<b>第 1 格</b> = 正在观察的玩家，
 *       其余 = 被举报人列表）；</li>
 *   <li>点"正在观察的玩家"或任何一条被举报人 → {@link PunishGui#openReason} 开处罚界面；</li>
 *   <li>点其他被举报人的头像 → 隐身传送过去；</li>
 *   <li>处理代理下发的 {@code ve:gm-punish}（基岩版管理员选完原因/时长后由代理转过来的 LiteBans 指令，
 *       本子服用控制台身份执行）。</li>
 * </ul>
 */
public class GmGui implements Listener {

    /** 与 Velocity 端 VelocityEssentials.GM_CHANNEL 保持一致（子服 -> 代理：管理台动作） */
    public static final String GM_CHANNEL = "ve:gm";
    /** 与 Velocity 端 VelocityEssentials.GM_OPEN_CHANNEL 保持一致（代理 -> 子服：打开管理台） */
    public static final String GM_OPEN_CHANNEL = "ve:gm-open";
    /** 与 Velocity 端 VelocityEssentials.GM_PUNISH_CHANNEL 保持一致（代理 -> 子服：执行处罚指令） */
    public static final String GM_PUNISH_CHANNEL = "ve:gm-punish";

    /** 举报列表界面大小与"关闭"按钮位置 */
    private static final int LIST_SIZE = 54;
    private static final int LIST_CLOSE_SLOT = 53;
    /** 列表里最多列出的举报条数（第 1 格留给"正在观察的玩家"） */
    private static final int MAX_ENTRIES = LIST_SIZE - 2;
    /** 「正在观察的玩家」固定占第一格 */
    private static final int OBSERVED_SLOT = 0;

    /** 被举报人条目（代理聚合后发下来的一行） */
    private record ReportEntry(String targetName, String targetUuid, int count,
                               String category, String detail, String serverName, long lastAt) {
    }

    /** 一次举报列表会话 */
    private static final class Session {
        /** LIST 阶段：每个槽位对应的被举报人名，下标 = 槽位 */
        List<String> names = List.of();
        /** 正在观察的玩家名，可为 null */
        String observed;
        /** 当前打开的那个箱子（避免开新界面时把旧界面关闭事件误处理） */
        Inventory inventory;
    }

    /** 用于识别"这是举报管理台自己的箱子" */
    public static final class GmHolder implements InventoryHolder {
        private Inventory inventory;
        void setInventory(Inventory inventory) { this.inventory = inventory; }
        @Override public Inventory getInventory() { return inventory; }
    }

    private final VEBridgePlugin plugin;
    private final PunishGui punishGui;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    public GmGui(VEBridgePlugin plugin, PunishGui punishGui) {
        this.plugin = plugin;
        this.punishGui = punishGui;
    }

    // -------------------------------------------------------------- 入口

    /** 子服侧 /gm1 兜底入口：命令名被别的插件抢占时，转发给代理 */
    public void requestOpen(Player player) {
        sendAction(player, "open", "");
    }

    public void handleOpenRequest(byte[] message) {
        final String adminName;
        final String observed;
        final List<ReportEntry> entries = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            adminName = in.readUTF();
            observed = in.readUTF();
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                entries.add(new ReportEntry(in.readUTF(), in.readUTF(), in.readInt(),
                        in.readUTF(), in.readUTF(), in.readUTF(), in.readLong()));
            }
        } catch (Exception e) {
            plugin.getLogger().warning("收到异常的举报管理台请求，已忽略：" + e.getMessage());
            return;
        }
        Player admin = Bukkit.getPlayerExact(adminName);
        runSync(admin, () -> {
            if (admin == null) {
                plugin.getLogger().info("举报管理台请求到达时管理员 " + adminName
                        + " 已不在本服，忽略（可能刚好跨服了）");
                return;
            }
            openList(admin, observed, entries);
        });
    }

    /** 基岩版管理员选完原因/时长后，代理把 LiteBans 指令发给本子服执行 */
    public void handlePunishRequest(byte[] message) {
        final String adminName;
        final String command;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            adminName = in.readUTF();
            command = in.readUTF();
        } catch (Exception e) {
            plugin.getLogger().warning("收到异常的处罚指令，已忽略：" + e.getMessage());
            return;
        }
        // 管理员名为空 = 代理侧的无人值守处罚（举报联动），直接用控制台身份执行
        if (adminName.isEmpty()) {
            FoliaScheduler.runGlobal(plugin, () -> executeConsole(command));
            return;
        }
        Player admin = Bukkit.getPlayerExact(adminName);
        runSync(admin, () -> {
            if (admin == null) {
                plugin.getLogger().warning("处罚指令到达时管理员 " + adminName + " 已不在本服，未执行："
                        + command);
                return;
            }
            execute(admin, command);
        });
    }

    /** 无人值守处罚：没有管理员在场时由控制台执行（举报联动用） */
    private void executeConsole(String command) {
        plugin.getLogger().info("系统自动处罚：执行 /" + command);
        try {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
        } catch (Exception e) {
            plugin.getLogger().warning("执行自动处罚指令失败（/" + command + "）：" + e);
        }
    }

    // -------------------------------------------------------------- 列表箱子

    private void openList(Player admin, String observed, List<ReportEntry> entries) {
        GmHolder holder = new GmHolder();
        Inventory inventory = Bukkit.createInventory(holder, LIST_SIZE,
                Component.text(plugin.title("举报管理")));
        holder.setInventory(inventory);

        Session session = new Session();
        session.observed = observed.isEmpty() ? null : observed;

        int slot = OBSERVED_SLOT;
        List<String> names = new ArrayList<>();
        if (session.observed != null) {
            inventory.setItem(slot, head("", "§e§l" + session.observed, List.of(
                    "§7你正在观察这名玩家",
                    "§b▶ 点击打开处罚界面")));
            names.add(session.observed);
            slot++;
        }
        int shown = Math.min(entries.size(), MAX_ENTRIES);
        for (int i = 0; i < shown; i++) {
            ReportEntry entry = entries.get(i);
            inventory.setItem(slot, head(entry.targetUuid(), "§c§l" + entry.targetName(), List.of(
                    "§7被举报 §f" + entry.count() + " §7次",
                    "§7最近类别：§f" + entry.category(),
                    entry.detail() == null || entry.detail().isBlank() ? null : "§7原因：§f" + entry.detail(),
                    "§7来源服务器：§f" + (entry.serverName().isEmpty() ? "未知" : entry.serverName()),
                    "§7最近举报：§f" + ago(entry.lastAt()),
                    "§b▶ 点击隐身传送到该玩家")));
            names.add(entry.targetName());
            slot++;
        }
        inventory.setItem(LIST_CLOSE_SLOT, simple(Material.BARRIER, "§c关闭", List.of(
                "§7共 §f" + entries.size() + " §7个被举报人"
                        + (entries.size() > shown ? "（已列出最近 §f" + shown + " §7个）" : ""))));

        session.names = names;
        session.inventory = inventory;
        sessions.put(admin.getUniqueId(), session);
        admin.openInventory(inventory);
    }

    // -------------------------------------------------------------- 点击处理

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof GmHolder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) return;
        Session session = sessions.get(player.getUniqueId());
        if (session == null) { player.closeInventory(); return; }

        if (slot == LIST_CLOSE_SLOT) {
            player.closeInventory();
            return;
        }
        if (slot < 0 || slot >= session.names.size()) return;
        String name = session.names.get(slot);
        if (session.observed != null && slot == OBSERVED_SLOT) {
            // 正在观察的玩家 → 开处罚界面
            player.closeInventory();
            punishGui.openReason(player, name);
        } else {
            // 其他 → 隐身传送
            player.closeInventory();
            sendAction(player, "tp", name);
            player.sendMessage("§a正在隐身传送到 §f" + name + "§a…");
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof GmHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        Session session = sessions.get(player.getUniqueId());
        if (session != null && session.inventory == event.getInventory()) {
            sessions.remove(player.getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    // -------------------------------------------------------------- 处罚执行（本子服以管理员本人身份下发）

    private void execute(Player admin, String command) {
        plugin.getLogger().info("举报管理台：管理员 " + admin.getName() + " 执行 /" + command);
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

    private void sendAction(Player player, String action, String payload) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(action);
            out.writeUTF(payload);
            out.writeUTF(player.getUniqueId().toString());
            out.flush();
            player.sendPluginMessage(plugin, GM_CHANNEL, buffer.toByteArray());
        } catch (Exception e) {
            plugin.getLogger().warning("发送举报管理台动作失败(" + GM_CHANNEL + "," + action + ")：" + e);
            player.sendMessage("§c操作发送失败，请稍后再试。");
        }
    }

    // -------------------------------------------------------------- 工具

    private ItemStack head(String uuidText, String name, List<String> lore) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) item.getItemMeta();
        if (meta == null) return item;
        Player local = Bukkit.getPlayerExact(stripColor(name));
        if (local != null) {
            meta.setOwningPlayer(local);
        } else if (uuidText != null && !uuidText.isEmpty()) {
            try { meta.setOwningPlayer(Bukkit.getOfflinePlayer(UUID.fromString(uuidText))); }
            catch (IllegalArgumentException ignored) {}
        }
        meta.displayName(msg(name));
        meta.lore(lore.stream()
                .filter(java.util.Objects::nonNull)
                .map(GmGui::msg)
                .toList());
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack simple(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(msg(name));
            meta.lore(lore.stream().map(GmGui::msg).toList());
            item.setItemMeta(meta);
        }
        return item;
    }

    private static String ago(long millis) {
        if (millis <= 0) return "未知";
        long seconds = Math.max(0, (System.currentTimeMillis() - millis) / 1000L);
        if (seconds < 60) return seconds + " 秒前";
        if (seconds < 3600) return (seconds / 60) + " 分钟前";
        return (seconds / 3600) + " 小时前";
    }

    private static String stripColor(String text) {
        return text == null ? "" : text.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
    }

    /** 旧版 § 颜色文本 → 组件；统一关掉原版对物品名 / lore 默认加上的斜体 */
    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy)
                .decoration(TextDecoration.ITALIC, false);
    }

    private void runSync(Player player, Runnable task) {
        FoliaScheduler.runFor(plugin, player, task);
    }
}

