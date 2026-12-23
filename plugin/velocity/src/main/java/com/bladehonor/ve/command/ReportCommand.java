package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.form.FormSupport;
import com.bladehonor.ve.form.ReportForms;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.ServerConnection;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * /report [玩家ID]（别名 /r、/jb）—— 玩家举报入口。
 *
 * <p><b>为什么命令注册在代理而不是子服：</b>手输 ID 时要在<b>整个网络</b>里查这个人
 * （他可能正在别的玩法服里），只有代理看得到全局在线列表；子服只知道自己那张世界表。
 * 所以这里负责"找人 + 校验在线"，再把"开界面"这件事交给玩家所在的那台子服
 * （界面、当前世界玩家列表只有子服能做）。
 *
 * <ul>
 *   <li>不带参数 → 让子服开"当前世界玩家"选择界面；</li>
 *   <li>带玩家 ID → 在代理上查；<b>不在线就提示"玩家不在线"</b>，在线则直接把该目标交给子服开类别界面
 *       （目标可以在别的服务器，界面里会标注他所在的那台子服）。</li>
 * </ul>
 *
 * <p>具体界面、类别选择、"其他"的聊天输入与提交都在子服的 PPBridge（{@code ReportGui}）里，
 * 举报最终仍经 {@code ve:report} 回到代理广播给管理员。
 */
public class ReportCommand implements SimpleCommand {

    private final VelocityEssentials plugin;

    public ReportCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player reporter)) {
            source.sendMessage(msg("§c该命令只能由玩家使用。"));
            return;
        }

        String[] args = invocation.arguments();
        if (args.length == 0) {
            // 让子服开"当前世界玩家"列表（代理不知道世界，也没法开界面）
            requestOpen(reporter, null);
            return;
        }

        String name = String.join(" ", args).trim();
        Player target = plugin.getServer().getPlayer(name).orElse(null);
        if (target == null) {
            reporter.sendMessage(msg(plugin.getConfig().getMessage("report-target-offline", "target", name)));
            return;
        }
        if (target.getUniqueId().equals(reporter.getUniqueId())) {
            reporter.sendMessage(msg("§c不能举报自己。"));
            return;
        }
        requestOpen(reporter, target);
    }

    /** 全网在线玩家名（供 Tab 补全），不含自己 */
    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length > 1) {
            return List.of();
        }
        String prefix = args.length == 1 ? args[0].toLowerCase() : "";
        List<String> names = new ArrayList<>();
        for (Player online : plugin.getServer().getAllPlayers()) {
            if (!(invocation.source() instanceof Player self)
                    || !online.getUniqueId().equals(self.getUniqueId())) {
                names.add(online.getUsername());
            }
        }
        return names.stream().filter(n -> n.toLowerCase().startsWith(prefix)).toList();
    }

    /**
     * 请求玩家所在的子服打开举报界面。
     *
     * @param target 非 null = 直接进类别界面；null = 开"当前世界玩家"选择界面
     */
    private void requestOpen(Player reporter, Player target) {
        ServerConnection connection = reporter.getCurrentServer().orElse(null);
        if (connection == null) {
            reporter.sendMessage(msg(plugin.getConfig().getMessage("report-no-server")));
            return;
        }
        RegisteredServer server = connection.getServer();
        String serverName = server.getServerInfo().getName();

        // 基岩版：走原生表单，不画箱子。
        // 带 ID 时目标已经查到，代理自己就能弹类别表单（不用惊动子服）；
        // 不带 ID 时才需要子服把"当前世界玩家"名单发回来。
        boolean bedrock = FormSupport.isBedrock(plugin, reporter);
        if (bedrock && target != null) {
            if (ReportForms.openCategory(plugin, reporter, target.getUsername(), target.getUniqueId())) {
                plugin.getLogger().info("基岩版玩家 {} 执行 /report {}，已在代理侧弹出举报类别表单",
                        reporter.getUsername(), target.getUsername());
                return;
            }
            // 表单发不出去（Floodgate 异常）：退回"交给子服画箱子界面"这条老路径
        }

        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF(reporter.getUsername());
            out.writeBoolean(target != null);
            out.writeUTF(target == null ? "" : target.getUsername());
            out.writeUTF(target == null ? "" : target.getUniqueId().toString());
            // 目标可能在别的子服：把服务器名也告诉子服，界面里好标注出来
            out.writeUTF(target == null
                    ? ""
                    : target.getCurrentServer()
                            .map(conn -> conn.getServerInfo().getName())
                            .orElse(""));
            // 第 6 个字段：基岩版要的是原生表单，请子服只回传"当前世界玩家"名单，不要开箱子界面。
            // 旧版 PPBridge 读到第 5 个字段就停了，会忽略这个尾字段并照旧开箱子，不会报错。
            out.writeBoolean(bedrock && target == null);
            out.flush();
            server.sendPluginMessage(VelocityEssentials.REPORT_GUI_CHANNEL, buffer.toByteArray());

            plugin.getLogger().info("玩家 {} 执行 /report{}，已请求子服 {} 打开举报界面"
                            + "（若玩家端没有反应，请确认该子服已安装并更新 PPBridge）",
                    reporter.getUsername(),
                    target == null ? "" : " " + target.getUsername(), serverName);
        } catch (Exception e) {
            plugin.getLogger().warn("请求子服打开举报界面失败（服务器 {}，玩家 {}）：{}",
                    serverName, reporter.getUsername(), e.getMessage());
            reporter.sendMessage(msg("§c举报界面打开失败，请稍后再试。"));
        }
    }

    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
