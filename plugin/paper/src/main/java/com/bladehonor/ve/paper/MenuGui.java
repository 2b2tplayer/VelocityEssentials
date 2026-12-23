package com.bladehonor.ve.paper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 总台（{@code /gui}）的"Java 版界面"（子服侧）。
 *
 * <p>代理侧 {@code /gui} 按平台分流：基岩版由代理直接发原生表单（Floodgate + Cumulus），
 * 而 <b>箱子界面只有子服画得出来</b> —— 所以代理通过 {@code ve:gui-open} 通知玩家所在子服，
 * 由本类打开这个总台；玩家点了哪个按钮，再经 {@code ve:gui} 回传代理，
 * 由代理以该玩家身份执行 {@code /zd}、{@code /report}、{@code /hub}。
 *
 * <p>与 {@link ReportGui} 的分工：举报的子界面（选人 / 选类别）仍由 {@code ReportGui} 画，
 * 本类只负责总台这一层入口。
 */
public class MenuGui implements Listener {

    /** 与 Velocity 端 VelocityEssentials.GUI_CHANNEL 保持一致（子服 -> 代理：打开总台 / 执行总台动作） */
    public static final String GUI_CHANNEL = "ve:gui";
    /** 与 Velocity 端 VelocityEssentials.GUI_OPEN_CHANNEL 保持一致（代理 -> 子服：打开总台箱子） */
    public static final String GUI_OPEN_CHANNEL = "ve:gui-open";

    /** 总台箱子大小：3 排 */
    private static final int SIZE = 27;
    /** 四个按钮均匀分布在第 2 排（端上两格同时覆盖边框位置） */
    private static final int[] SLOTS = {10, 12, 14, 16};

    /** 玻璃板边框由 VEBridgePlugin.namedPane(title) 按界面单独生成 */

    /** 27 格（3×9）箱子的外圈槽位：第 1 行 + 第 3 行 + 第 2 行两端 */
    private static final Set<Integer> OUTER_27 = Set.of(
            0, 1, 2, 3, 4, 5, 6, 7, 8,
            9,                                      17,
            18, 19, 20, 21, 22, 23, 24, 25, 26
    );

    /**
     * 一个按钮。
     *
     * @param action 动作码，随 {@code ve:gui} 发给代理，与代理侧 {@code GuiCommand} 的常量一一对应
     */
    private record Button(String action, Material icon, String name, String lore) {
    }

    private static final List<Button> BUTTONS = List.of(
            new Button("party", Material.ARMOR_STAND, "组队",
                    "创建 / 加入队伍，查看成员与队伍设置"),
            new Button("friend", Material.PLAYER_HEAD, "好友",
                    "好友列表 / 好友申请 / 添加好友"),
            new Button("report", Material.PAPER, "举报",
                    "举报当前世界里的违规玩家"),
            new Button("hub", Material.COMPASS, "返回大厅",
                    "回到人数最少的大厅")
    );

    private final VEBridgePlugin plugin;

    public MenuGui(VEBridgePlugin plugin) {
        this.plugin = plugin;
    }

    /** 用于识别"这是总台自己的箱子"，避免误处理其它插件的界面 */
    public static final class MenuHolder implements InventoryHolder {
        private Inventory inventory;

        void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /**
     * 处理代理发来的"打开总台"请求（{@code ve:gui-open}）。
     * 负载 = 玩家名（UTF）。
     */
    public void handleOpenRequest(byte[] message) {
        final String playerName;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            playerName = in.readUTF();
        } catch (Exception e) {
            plugin.getLogger().warning("收到异常的总台打开请求，已忽略：" + e.getMessage());
            return;
        }

        // 插件消息回调跑在 Netty 线程上，开界面（操作玩家）必须切回该玩家所属的线程上执行。
        // 之所以不写死 Bukkit.getScheduler()：Folia 系服务端没有全局主线程，只能把界面开在该玩家
        // 实体所属的区域线程上（FoliaScheduler 内部按端自动分流）
        Player player = Bukkit.getPlayerExact(playerName);
        FoliaScheduler.runFor(plugin, player, () -> {
            if (player == null) {
                // 玩家在这几十毫秒里离线或跨服了，界面没必要再开
                plugin.getLogger().info("总台请求到达时玩家 " + playerName
                        + " 已不在本服，忽略（可能刚好跨服了）");
                return;
            }
            open(player);
        });
    }

    /** 打开总台箱子界面 */
    public void open(Player player) {
        MenuHolder holder = new MenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, SIZE, Component.text(plugin.title("总台")));
        holder.setInventory(inventory);
        for (int i = 0; i < BUTTONS.size(); i++) {
            inventory.setItem(SLOTS[i], icon(BUTTONS.get(i)));
        }
        fillBorder(inventory, SLOTS, plugin.title("总台"));
        player.openInventory(inventory);
    }

    /** 界面只读：点任何地方都取消，只有那几个按钮触发动作 */
    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof MenuHolder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int rawSlot = event.getRawSlot();
        // 只认上半部分（箱子）的点击，点自己背包不做事
        if (rawSlot < 0 || rawSlot >= top.getSize()) {
            return;
        }
        for (int i = 0; i < SLOTS.length; i++) {
            if (SLOTS[i] == rawSlot) {
                player.closeInventory();
                // 动作码回传代理，由代理以该玩家身份执行 /zd、/report 或 /hub
                plugin.forward(player, GUI_CHANNEL, BUTTONS.get(i).action());
                return;
            }
        }
    }

    /** 防止把物品拖进总台界面 */
    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    /** 只在 27 格外圈铺玻璃板，内部留白；玻璃板悬浮显示界面名 */
    private static void fillBorder(Inventory inv, int[] usedSlots, String title) {
        ItemStack border = VEBridgePlugin.namedPane(title);
        Set<Integer> used = new HashSet<>();
        for (int s : usedSlots) used.add(s);
        for (int slot : OUTER_27) {
            if (!used.contains(slot)) inv.setItem(slot, border);
        }
    }

    private ItemStack icon(Button button) {
        ItemStack item = new ItemStack(button.icon());
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(button.name(), NamedTextColor.WHITE)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(Component.text(button.lore(), NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false)));
        item.setItemMeta(meta);
        return item;
    }
}
