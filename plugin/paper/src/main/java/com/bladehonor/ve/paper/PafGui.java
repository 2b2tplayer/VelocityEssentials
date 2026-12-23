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
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * PartyAndFriends 风格的箱子界面（子服侧）。
 *
 * <p><b>子服只负责画，不做任何业务判断。</b>代理把一页快照（好友列表 / 队伍成员 / 队伍设置）
 * 通过 {@code ve:gui-open} 发下来，本类照着画箱子；玩家点了哪个按钮，只把动作码
 * 通过 {@code ve:gui} 回传代理，由代理执行真正的命令。
 *
 * <p>负载格式：
 * <pre>
 *   UTF playerName, UTF page, ...页面数据
 *   页面为空 → 旧版总台（交给 {@link MenuGui}）
 * </pre>
 */
public class PafGui implements Listener {

    public static final String PAGE_MAIN = "paf-main";
    public static final String PAGE_FRIENDS = "paf-friends";
    public static final String PAGE_REQUESTS = "paf-requests";
    public static final String PAGE_PARTY = "paf-party";
    public static final String PAGE_PARTY_SETTINGS = "paf-party-settings";
    public static final String PAGE_INPUT = "paf-input";

    /** 正在等玩家在铁砧里输入的内容（key = 玩家 UUID） */
    private static final Map<UUID, PendingInput> INPUTS = new HashMap<>();

    /** 好友列表每页显示数量（4 行 × 7 列） */
    private static final int FRIENDS_PER_PAGE = 28;

    /** 好友列表的本地视图：完整好友数据 + 搜索词 + 当前页，翻页/搜索都不必再找代理要数据 */
    private static final Map<UUID, FriendsView> FRIEND_VIEWS = new HashMap<>();

    private record FriendEntry(String name, boolean online, String server) {
    }

    private static final class FriendsView {
        private final List<FriendEntry> all = new ArrayList<>();
        private String query = "";
        private int page;
    }

    /** search=true 表示这次铁砧输入的是好友搜索词，提交后只在本地过滤列表 */
    private record PendingInput(String page, String commandPrefix, String label, boolean search) {
    }

    private final VEBridgePlugin plugin;
    private final MenuGui menuGui;
    /** 标记我们自己的铁砧输入物品，用来识别"这个铁砧是输入界面" */
    private final org.bukkit.NamespacedKey inputKey;

    public PafGui(VEBridgePlugin plugin, MenuGui menuGui) {
        this.plugin = plugin;
        this.menuGui = menuGui;
        this.inputKey = new org.bukkit.NamespacedKey(plugin, "paf_input");
    }

    /** 识别"这是本插件的 PAF 界面" */
    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private final Map<Integer, String> actions = new HashMap<>();

        void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    // ------------------------------------------------------------------ 收包

    public void handleOpenRequest(byte[] message) {
        String playerName;
        String page;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            playerName = in.readUTF();
            // 旧版代理只发玩家名：没有第二个字段就退回总台
            page = in.available() > 0 ? in.readUTF() : "";
            if (page.isEmpty()) {
                menuGui.handleOpenRequest(message);
                return;
            }
            Player player = Bukkit.getPlayerExact(playerName);
            FoliaScheduler.runFor(plugin, player, () -> {
                if (player == null || !player.isOnline()) {
                    return;
                }
                try {
                    switch (page) {
                        case PAGE_FRIENDS -> openFriends(player, in);
                        case PAGE_REQUESTS -> openRequests(player, in);
                        case PAGE_PARTY -> openParty(player, in);
                        case PAGE_PARTY_SETTINGS -> openPartySettings(player, in);
                        case PAGE_INPUT -> openInput(player, in);
                        default -> openMain(player);
                    }
                } catch (Exception e) {
                    plugin.getLogger().warning("绘制组队/好友界面失败：" + e.getMessage());
                }
            });
        } catch (Exception e) {
            plugin.getLogger().warning("收到异常的组队/好友界面请求，已忽略：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 页面

    private void openMain(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, Component.text(plugin.title("好友与组队")));
        holder.setInventory(inv);
        fillBorder(inv, 27, plugin.title("好友与组队"));
        put(inv, holder, 10, Material.PLAYER_HEAD, "好友列表", "查看好友 / 私聊 / 传送", "paf:friends");
        put(inv, holder, 12, Material.WRITABLE_BOOK, "好友申请", "查看别人发来的好友申请", "paf:requests");
        put(inv, holder, 14, Material.ARMOR_STAND, "组队", "创建 / 加入 / 管理队伍", "paf:party");
        put(inv, holder, 16, Material.BARRIER, "关闭", "关闭这个界面", "paf:close");
        player.openInventory(inv);
    }

    /**
     * 好友列表：第 1 行第 1 列是本人信息，好友从第 2 行第 2 列（槽位 10）开始铺，
     * 每行 7 个，一页 28 位；超出可翻页，并支持按 id 搜索过滤。
     */
    private void openFriends(Player player, DataInputStream in) throws Exception {
        int count = in.readInt();
        FriendsView view = FRIEND_VIEWS.computeIfAbsent(player.getUniqueId(),
                key -> new FriendsView());
        view.all.clear();
        for (int i = 0; i < count; i++) {
            view.all.add(new FriendEntry(in.readUTF(), in.readBoolean(), in.readUTF()));
        }
        renderFriends(player, view);
    }

    /** 按当前的搜索词与页码把好友列表画出来 */
    private void renderFriends(Player player, FriendsView view) {
        String query = view.query == null ? "" : view.query.trim().toLowerCase(Locale.ROOT);
        List<FriendEntry> matched = new ArrayList<>();
        for (FriendEntry entry : view.all) {
            if (query.isEmpty() || entry.name().toLowerCase(Locale.ROOT).contains(query)) {
                matched.add(entry);
            }
        }
        int totalPages = Math.max(1, (matched.size() + FRIENDS_PER_PAGE - 1) / FRIENDS_PER_PAGE);
        if (view.page >= totalPages) {
            view.page = totalPages - 1;
        }
        if (view.page < 0) {
            view.page = 0;
        }

        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 54, Component.text(plugin.title("好友菜单")));
        holder.setInventory(inv);
        fillBorder(inv, 54, plugin.title("好友菜单"));

        // 第 1 行第 1 列：本人信息（只展示，不响应点击）
        List<String> selfLore = new ArrayList<>();
        selfLore.add("这是你");
        selfLore.add("好友数量：" + view.all.size());
        if (!query.isEmpty()) {
            selfLore.add("搜索：" + view.query + "（匹配 " + matched.size() + " 位）");
        }
        selfLore.add("点击好友头像可邀请入队 / 私聊 / 删除");
        put(inv, holder, 0, Material.PLAYER_HEAD,
                plainLine(player.getName()), toLore(selfLore), null);

        int[] slots = friendSlots();
        int start = view.page * FRIENDS_PER_PAGE;
        for (int i = 0; i < slots.length; i++) {
            int index = start + i;
            if (index >= matched.size()) {
                break;
            }
            FriendEntry entry = matched.get(index);
            List<String> lore = new ArrayList<>();
            lore.add(entry.online()
                    ? "在线" + (entry.server().isEmpty() ? "" : " · " + entry.server()) : "离线");
            lore.add("点击打开好友选项");
            put(inv, holder, slots[i], Material.PLAYER_HEAD, entry.name(), lore,
                    "paf:friend:menu:" + entry.name());
        }

        if (matched.isEmpty()) {
            put(inv, holder, 22, Material.PAPER, "没有匹配的好友",
                    "换个 id 试试，或关闭搜索查看全部", null);
        }

        put(inv, holder, 45, Material.NAME_TAG, "添加好友", "输入玩家名发送申请", "paf:friend:add");
        if (view.page > 0) {
            put(inv, holder, 46, Material.ARROW, "上一页",
                    "第 " + view.page + " / " + totalPages + " 页", "paf:friends:prev");
        }
        if (view.page + 1 < totalPages) {
            put(inv, holder, 47, Material.ARROW, "下一页",
                    "第 " + (view.page + 2) + " / " + totalPages + " 页", "paf:friends:next");
        }
        put(inv, holder, 49, Material.PAPER, "好友申请", "查看别人发来的好友申请", "paf:requests");
        put(inv, holder, 50, Material.COMPASS, "搜索好友",
                List.of("打开铁砧输入好友 id", "只显示匹配的好友头像"), "paf:friend:search");
        put(inv, holder, 51, Material.BOOK,
                "第 " + (view.page + 1) + " / " + totalPages + " 页",
                List.of("共 " + matched.size() + " 位好友" + (query.isEmpty() ? "" : "（搜索中）")),
                null);
        // 第 6 行第 8 列（槽位 52）：关闭搜索，返回全部好友列表
        if (!query.isEmpty()) {
            put(inv, holder, 52, Material.BARRIER, "关闭搜索",
                    "清空搜索词，显示全部好友", "paf:friends:clear");
        }
        put(inv, holder, 53, Material.ARROW, "返回", "回到上一页", "paf:main");
        player.openInventory(inv);
    }

    /** 打开铁砧输入好友 id（本地搜索，不走代理） */
    private void openSearchInput(Player player) {
        FriendsView view = FRIEND_VIEWS.get(player.getUniqueId());
        String label = "输入好友ID";
        InventoryView viewHandle = player.openAnvil(player.getLocation(), true);
        if (viewHandle == null || !(viewHandle.getTopInventory() instanceof AnvilInventory anvil)) {
            return;
        }
        ItemStack item = new ItemStack(Material.NAME_TAG);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(plainLine(label));
        meta.lore(List.of(grayLine("填好后点击右侧结果槽搜索"), grayLine("留空则保持当前列表")));
        meta.getPersistentDataContainer().set(inputKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        anvil.setItem(0, item);
        anvil.setRepairCost(0);
        anvil.setMaximumRepairCost(0);
        INPUTS.put(player.getUniqueId(), new PendingInput("", "", label, true));
    }

    /** 好友头像的槽位：第 2 行第 2 列开始，每行 7 个（跳过最左 / 最右边框列） */
    private static int[] friendSlots() {
        return new int[]{10, 11, 12, 13, 14, 15, 16,
                19, 20, 21, 22, 23, 24, 25,
                28, 29, 30, 31, 32, 33, 34,
                37, 38, 39, 40, 41, 42, 43};
    }

    /** 单个好友的操作菜单：邀请入队 / 私聊 / 删除好友 */
    private void openFriendOptions(Player player, String name) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, Component.text(plugin.title("好友选项")));
        holder.setInventory(inv);
        fillBorder(inv, 27, plugin.title("好友选项"));
        put(inv, holder, 11, Material.EMERALD, "邀请入队",
                List.of("邀请 " + name + " 加入你的队伍"), "paf:friend:invite:" + name);
        put(inv, holder, 13, Material.WRITABLE_BOOK, "私聊",
                List.of("给 " + name + " 发送私聊"), "paf:friend:msg:" + name);
        put(inv, holder, 15, Material.BARRIER, "删除好友",
                List.of("把 " + name + " 从好友里移除"), "paf:friend:remove:" + name);
        put(inv, holder, 22, Material.ARROW, "返回好友列表", "回到好友菜单", "paf:friends");
        player.openInventory(inv);
    }

    private static List<Component> toLore(List<String> lore) {
        List<Component> lines = new ArrayList<>(lore.size());
        for (String line : lore) {
            lines.add(grayLine(line));
        }
        return lines;
    }

    private void openRequests(Player player, DataInputStream in) throws Exception {
        int count = in.readInt();
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, Component.text(plugin.title("好友申请")));
        holder.setInventory(inv);
        fillBorder(inv, 27, plugin.title("好友申请"));
        if (count == 0) {
            put(inv, holder, 13, Material.PAPER, "暂无好友申请", "别人加你好友时会出现在这里", "paf:main");
        }
        int slot = 0;
        for (int i = 0; i < count && slot < 26; i++) {
            String name = in.readUTF();
            put(inv, holder, slot++, Material.PLAYER_HEAD, name,
                    List.of("点击同意", "删除好友请到好友列表"), "paf:request:accept:" + name);
        }
        put(inv, holder, 26, Material.ARROW, "返回", "回到上一页", "paf:main");
        player.openInventory(inv);
    }

    private void openParty(Player player, DataInputStream in) throws Exception {
        boolean hasParty = in.readBoolean();
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 45, Component.text(plugin.title("我的队伍")));
        holder.setInventory(inv);
        fillBorder(inv, 45, plugin.title("我的队伍"));
        if (!hasParty) {
            put(inv, holder, 20, Material.EMERALD, "创建队伍",
                    "生成一个 4-6 位纯数字组队码", "paf:party:create");
            put(inv, holder, 24, Material.COMPASS, "加入队伍",
                    "点击后输入组队码或队长名", "paf:party:join");
            put(inv, holder, 40, Material.ARROW, "返回", "回到上一页", "paf:main");
            player.openInventory(inv);
            return;
        }
        String code = in.readUTF();
        String leader = in.readUTF();
        boolean isLeader = in.readBoolean();
        int members = in.readInt();
        int slot = 9;
        for (int i = 0; i < members && slot < 36; i++) {
            String name = in.readUTF();
            boolean online = in.readBoolean();
            boolean memberLeader = in.readBoolean();
            List<String> lore = new ArrayList<>();
            lore.add((memberLeader ? "队长" : "队员") + " · " + (online ? "在线" : "离线"));
            if (isLeader && !memberLeader) {
                lore.add("点击：踢出该成员");
                put(inv, holder, slot++, Material.PLAYER_HEAD, name, lore,
                        "paf:party:kick:" + name);
            } else {
                put(inv, holder, slot++, Material.PLAYER_HEAD, name, lore, null);
            }
        }
        int pending = in.readInt();
        boolean approve = in.readBoolean();
        boolean gather = in.readBoolean();
        String policy = in.readUTF();
        for (int i = 0; i < pending && slot < 36; i++) {
            String name = in.readUTF();
            put(inv, holder, slot++, Material.PAPER, "申请入队：" + name,
                    List.of("点击同意"), "paf:party:approve:" + name);
        }
        put(inv, holder, 36, Material.NAME_TAG, "邀请玩家", "组队码 " + code + " · 队长 " + leader,
                "paf:party:invite");
        put(inv, holder, 37, Material.WRITABLE_BOOK, "队伍聊天", "点击后输入聊天内容", "paf:party:chat");
        put(inv, holder, 38, Material.ENDER_PEARL, "集合队伍", "把队员拉到你的服务器", "paf:party:gather");
        put(inv, holder, 39, Material.COMPARATOR, Component.text("队伍设置", NamedTextColor.WHITE)
                        .decoration(TextDecoration.ITALIC, false),
                List.of(
                        plainLine("允许玩家：" + policy),
                        stateLine("队伍审核", approve),
                        stateLine("自动集合", gather),
                        grayLine("点击修改")),
                "paf:settings");
        put(inv, holder, 40, Material.BARRIER, "退出队伍", "队长退出将解散队伍", "paf:party:leave");
        put(inv, holder, 44, Material.ARROW, "返回", "回到上一页", "paf:main");
        player.openInventory(inv);
    }

    private void openPartySettings(Player player, DataInputStream in) throws Exception {
        String policy = in.readUTF();
        boolean approve = in.readBoolean();
        boolean gather = in.readBoolean();
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, Component.text(plugin.title("队伍设置")));
        holder.setInventory(inv);
        fillBorder(inv, 27, plugin.title("队伍设置"));
        put(inv, holder, 10, Material.GRASS_BLOCK,
                Component.text("允许玩家：" + policy, NamedTextColor.WHITE)
                        .decoration(TextDecoration.ITALIC, false),
                List.of(grayLine("点击切换：PC / PE / PC+PE")), "paf:party:policy:cycle");
        put(inv, holder, 12, approve ? Material.LIME_DYE : Material.RED_DYE,
                stateLine("队伍审核", approve),
                List.of(grayLine("点击切换")), "paf:party:toggle:approve");
        put(inv, holder, 14, gather ? Material.LIME_DYE : Material.RED_DYE,
                stateLine("自动集合", gather),
                List.of(grayLine("点击切换")), "paf:party:toggle:gather");
        put(inv, holder, 22, Material.ARROW, "返回队伍", "回到队伍页面", "paf:party");
        player.openInventory(inv);
    }

    /** 铁砧输入：读代理下发的 返回页 / 提示 / 命令前缀，提交后把文字拼到命令后面 */
    private void openInput(Player player, DataInputStream in) throws Exception {
        String backPage = in.readUTF();
        String label = in.readUTF();
        String commandPrefix = in.readUTF();
        if (label == null) {
            label = "";
        }
        InventoryView view = player.openAnvil(player.getLocation(), true);
        if (view == null || !(view.getTopInventory() instanceof AnvilInventory anvil)) {
            return;
        }
        ItemStack item = new ItemStack(Material.NAME_TAG);
        ItemMeta meta = item.getItemMeta();
        // 铁砧输入框的初始文字就是物品名称：直接显示提示语
        meta.displayName(Component.text(label));
        meta.lore(List.of(grayLine(label), grayLine("填好后点击右侧结果槽提交，留空取消")));
        // 打上标记：点击/拖拽时据此判断这是输入界面，永远不允许拿走里面的物品
        meta.getPersistentDataContainer().set(inputKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        anvil.setItem(0, item);
        anvil.setRepairCost(0);
        anvil.setMaximumRepairCost(0);
        INPUTS.put(player.getUniqueId(), new PendingInput(backPage, commandPrefix, label, false));
    }

    // ------------------------------------------------------------------ 点击

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= top.getSize()) {
            return;
        }
        String action = holder.actions.get(slot);
        if (action == null) {
            return;
        }
        if ("paf:close".equals(action)) {
            player.closeInventory();
            return;
        }
        // 好友搜索 / 翻页 / 关闭搜索：数据都在本服缓存里，直接重画，不经过代理。
        if ("paf:friend:search".equals(action)) {
            player.closeInventory();
            openSearchInput(player);
            return;
        }
        if (action.startsWith("paf:friends:")) {
            FriendsView view = FRIEND_VIEWS.get(player.getUniqueId());
            if (view == null) {
                player.closeInventory();
                plugin.forward(player, MenuGui.GUI_CHANNEL, "paf:friends");
                return;
            }
            switch (action.substring("paf:friends:".length())) {
                case "next" -> view.page++;
                case "prev" -> view.page--;
                case "clear" -> {
                    view.query = "";
                    view.page = 0;
                }
                default -> {
                    return;
                }
            }
            renderFriends(player, view);
            return;
        }
        // 好友选项是纯展示层：数据（好友名）已经在动作码里，直接在本服开界面即可，
        // 不必再绕一圈代理。不分左右键，任何点击都进入同一个选项菜单。
        if (action.startsWith("paf:friend:menu:")) {
            player.closeInventory();
            openFriendOptions(player, action.substring("paf:friend:menu:".length()));
            return;
        }
        player.closeInventory();
        plugin.forward(player, MenuGui.GUI_CHANNEL, action);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof Holder
                || (top instanceof AnvilInventory anvil && isInputAnvil(anvil))) {
            event.setCancelled(true);
        }
    }

    /** 铁砧里点结果槽 = 提交输入，直接把文字拼到命令后回传代理执行 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onAnvilClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory() instanceof AnvilInventory anvil)) {
            return;
        }
        if (!isInputAnvil(anvil)) {
            return;
        }
        // 输入界面的铁砧只用来读文字：任何槽位的点击都取消，
        // 否则右侧结果槽会把改名后的命名牌直接塞进玩家背包
        event.setCancelled(true);
        event.setResult(org.bukkit.event.Event.Result.DENY);
        if (event.getRawSlot() != 2) {
            return;
        }
        PendingInput pending = INPUTS.get(player.getUniqueId());
        String text = anvil.getRenameText();
        if (pending == null) {
            player.closeInventory();
            return;
        }
        INPUTS.remove(player.getUniqueId());
        player.closeInventory();
        if (text == null) {
            return;
        }
        text = text.replaceAll("§.", "").trim();
        // 输入框预填了提示语，提交时去掉，避免拼进命令
        if (pending.label() != null && !pending.label().isEmpty()) {
            text = text.replace(pending.label(), "").trim();
        }
        if (text.isEmpty() || text.length() > 32) {
            return;
        }
        // 搜索好友：只更新本地视图并重画箱子，不交给代理执行命令
        if (pending.search()) {
            FriendsView view = FRIEND_VIEWS.get(player.getUniqueId());
            if (view != null) {
                view.query = text;
                view.page = 0;
                renderFriends(player, view);
            }
            return;
        }
        plugin.forward(player, MenuGui.GUI_CHANNEL,
                "paf:input:" + pending.page() + ":" + pending.commandPrefix() + text);
    }

    /** 关闭铁砧时先清空输入槽，否则原版会把命名牌退回玩家背包 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onAnvilClose(InventoryCloseEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top instanceof AnvilInventory anvil && isInputAnvil(anvil)) {
            anvil.setItem(0, null);
            anvil.setItem(1, null);
            INPUTS.remove(event.getPlayer().getUniqueId());
        }
    }

    /** 玩家下线时清掉好友列表缓存，避免长时间运行后堆积 */
    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        FRIEND_VIEWS.remove(event.getPlayer().getUniqueId());
        INPUTS.remove(event.getPlayer().getUniqueId());
    }

    /** 判断这个铁砧是不是我们用 openInput 打开的输入界面 */
    private boolean isInputAnvil(AnvilInventory anvil) {
        ItemStack first = anvil.getItem(0);
        if (first == null || !first.hasItemMeta()) {
            return false;
        }
        return first.getItemMeta().getPersistentDataContainer()
                .has(inputKey, org.bukkit.persistence.PersistentDataType.BYTE);
    }

    // ------------------------------------------------------------------ 工具

    private static void fillBorder(Inventory inv, int size, String title) {
        ItemStack border = VEBridgePlugin.namedPane(title);
        for (int i = 0; i < size; i++) {
            if (i < 9 || i >= size - 9 || i % 9 == 0 || i % 9 == 8) {
                inv.setItem(i, border);
            }
        }
    }

    private static Component plainLine(String text) {
        return Component.text(text, NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false);
    }

    private static Component grayLine(String text) {
        return Component.text(text, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
    }

    /** 开/关状态：开 = 绿色粗体，关 = 红色粗体 */
    private static Component stateLine(String label, boolean on) {
        return Component.text(label + "：" + (on ? "开" : "关"),
                        on ? NamedTextColor.GREEN : NamedTextColor.RED)
                .decoration(TextDecoration.ITALIC, false)
                .decoration(TextDecoration.BOLD, true);
    }

    private static void put(Inventory inv, Holder holder, int slot, Material material,
                            String name, String lore, String action) {
        put(inv, holder, slot, material, name, List.of(lore), action);
    }

    private static void put(Inventory inv, Holder holder, int slot, Material material,
                            String name, List<String> lore, String action) {
        List<Component> lines = new ArrayList<>(lore.size());
        for (String line : lore) {
            lines.add(grayLine(line));
        }
        put(inv, holder, slot, material, plainLine(name), lines, action);
    }

    private static void put(Inventory inv, Holder holder, int slot, Material material,
                            Component name, List<Component> lore, String action) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(name);
        meta.lore(lore);
        item.setItemMeta(meta);
        inv.setItem(slot, item);
        if (action != null) {
            holder.actions.put(slot, action);
        }
    }
}
