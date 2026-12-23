package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.form.FormSupport;
import com.bladehonor.ve.form.MenuForms;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;

/**
 * {@code /gui}（别名 {@code /menu}）—— 总台入口：一个命令打开「组队 / 举报 / 返回大厅」菜单。
 *
 * <p>同一个入口按平台分流：
 * <ul>
 *   <li><b>基岩版</b> → 代理侧直接发原生表单（Floodgate + Cumulus，{@link MenuForms}），
 *       子服完全不参与；</li>
 *   <li><b>Java 版</b> → 箱子界面只有子服画得出来，所以通过 {@code ve:gui-open} 通道
 *       请玩家所在子服的 PPBridge 打开总台箱子（{@link MenuForms} 那份表单在这里用不上）。</li>
 * </ul>
 *
 * <p>两条路都走不通时（代理没装 Floodgate、或玩家还没进任何子服）会退回一条
 * <b>聊天栏可点击消息</b>，保证入口永远存在。
 */
public class GuiCommand implements SimpleCommand {

    /** 子服总台箱子里三个按钮对应的动作码（与 {@code ve:gui} 负载一致） */
    public static final String ACTION_PARTY = "party";
    public static final String ACTION_FRIEND = "friend";
    public static final String ACTION_REPORT = "report";
    public static final String ACTION_HUB = "hub";

    private final VelocityEssentials plugin;

    public GuiCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            source.sendMessage(msg("§b澜屿»§c该命令只能由玩家使用。"));
            return;
        }
        String[] args = invocation.arguments();
        // /gui party|report|hub —— 直接执行对应动作（聊天栏兜底按钮就是这么点的）
        if (args.length >= 1 && runAction(plugin, player, args[0].toLowerCase())) {
            return;
        }
        open(plugin, player);
    }

    /** 总台里的动作；返回 true 表示动作码认得，已执行 */
    public static boolean runAction(VelocityEssentials plugin, Player player, String action) {
        // PAF 箱子界面：动作码以 paf: 开头，统一交给 PafGui
        if (action.startsWith("paf:")) {
            com.bladehonor.ve.gui.PafGui.handle(plugin, player, action);
            return true;
        }
        switch (action) {
            case ACTION_FRIEND:
                com.bladehonor.ve.gui.PafGui.open(plugin, player);
                return true;
            case ACTION_PARTY:
                plugin.getServer().getCommandManager().executeAsync(player, "zd");
                return true;
            case ACTION_REPORT:
                plugin.getServer().getCommandManager().executeAsync(player, "report");
                return true;
            case ACTION_HUB:
                plugin.getServer().getCommandManager().executeAsync(player, "hub");
                return true;
            default:
                return false;
        }
    }

    /** 打开总台：基岩版弹表单，Java 版请子服画箱子，都失败时给聊天栏按钮 */
    public static void open(VelocityEssentials plugin, Player player) {
        if (FormSupport.isBedrock(plugin, player) && MenuForms.openMain(plugin, player)) {
            plugin.getLogger().info("基岩版玩家 {} 打开总台，已在代理侧弹出原生表单",
                    player.getUsername());
            return;
        }
        if (requestChestGui(plugin, player)) {
            return;
        }
        sendChatFallback(plugin, player);
    }

    /**
     * 请玩家所在子服画箱子总台。
     *
     * <p>走 {@code ve:report-gui} 同款思路：代理判断"该弹什么"，界面本身交给子服。
     *
     * @return 请求已发出返回 true；玩家不在任何子服、或发送出错返回 false
     */
    private static boolean requestChestGui(VelocityEssentials plugin, Player player) {
        ServerConnection connection = player.getCurrentServer().orElse(null);
        if (connection == null) {
            return false;
        }
        RegisteredServer server = connection.getServer();
        String serverName = server.getServerInfo().getName();
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(player.getUsername());
            out.flush();
            server.sendPluginMessage(VelocityEssentials.GUI_OPEN_CHANNEL, buffer.toByteArray());
            plugin.getLogger().info("玩家 {} 打开总台，已请求子服 {} 绘制箱子界面"
                            + "（若玩家端没有反应，请确认该子服已安装并更新 PPBridge）",
                    player.getUsername(), serverName);
            return true;
        } catch (Exception e) {
            plugin.getLogger().warn("请求子服打开总台界面失败（服务器 {}，玩家 {}）：{}",
                    serverName, player.getUsername(), e.getMessage());
            return false;
        }
    }

    /**
     * 兜底入口：聊天栏发一行可点击按钮。
     *
     * <p>Java 玩家点了直接用 {@code run_command} 执行对应命令；基岩版点聊天栏按钮同样有效
     * （基岩版支持 {@code clickEvent}），所以这条路对两端都成立。
     */
    private static void sendChatFallback(VelocityEssentials plugin, Player player) {
        player.sendMessage(msg(plugin.getConfig().getMessage("gui-chat-hint")));
        player.sendMessage(Component.empty()
                .append(button(plugin, "gui-form-btn-party", "/gui party"))
                .append(Component.space())
                .append(button(plugin, "gui-form-btn-report", "/gui report"))
                .append(Component.space())
                .append(button(plugin, "gui-form-btn-hub", "/gui hub")));
    }

    private static Component button(VelocityEssentials plugin, String labelKey, String command) {
        return Component.text("[" + plain(plugin.getConfig().getMessage(labelKey)) + "]")
                .color(NamedTextColor.AQUA)
                .clickEvent(ClickEvent.runCommand(command));
    }

    /** 去掉颜色代码：按钮文字嵌在聊天栏里，颜色由这里统一控制 */
    private static String plain(String legacy) {
        return FormSupport.plain(legacy);
    }

    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
