package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.command.GuiCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.UUID;

/**
 * 接收子服（PPBridge）发来的总台请求（{@code ve:gui}）。
 *
 * <p>负载 = 动作码 + 执行者 UUID（格式与其它 {@code ve:*} 转发通道一致）：
 * <ul>
 *   <li>空动作码 → 打开总台（{@code /gui} 不带参数）；</li>
 *   <li>{@code party} / {@code report} / {@code hub} → 箱子总台里点了某个按钮，
 *       以该玩家身份执行对应命令。</li>
 * </ul>
 *
 * <p>为什么身份靠负载里的 UUID 而不是 {@code event.getSource()}：来自子服的插件消息
 * source 是 {@code ServerConnection} 而不是 Player，光看 source 定位不到人。
 */
public class GuiActionListener {

    private final VelocityEssentials plugin;

    public GuiActionListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!event.getIdentifier().getId().equals(VelocityEssentials.GUI_CHANNEL.getId())) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        try (DataInputStream in =
                     new DataInputStream(new ByteArrayInputStream(event.getData()))) {
            String action = in.readUTF();
            UUID senderId = UUID.fromString(in.readUTF());

            Player player = plugin.getServer().getPlayer(senderId).orElse(null);
            if (player == null) {
                plugin.getLogger().warn("收到总台请求，但执行者 {} 已不在线，忽略", senderId);
                return;
            }

            String raw = action == null ? "" : action.trim();
            String trimmed = raw.toLowerCase();
            if (trimmed.isEmpty()) {
                plugin.getLogger().info("处理总台请求：玩家 {} 请求打开总台", player.getUsername());
                GuiCommand.open(plugin, player);
                return;
            }
            // paf: 动作码里带玩家名，必须保留大小写
            if (trimmed.startsWith("paf:")) {
                GuiCommand.runAction(plugin, player, raw);
                plugin.getLogger().info("处理组队/好友界面动作：玩家 {} 执行「{}」",
                        player.getUsername(), raw);
                return;
            }
            if (GuiCommand.runAction(plugin, player, trimmed)) {
                plugin.getLogger().info("处理总台请求：玩家 {} 执行动作「{}」",
                        player.getUsername(), trimmed);
                return;
            }
            plugin.getLogger().warn("收到无法识别的总台动作「{}」（玩家 {}），忽略",
                    action, player.getUsername());
        } catch (Exception e) {
            plugin.getLogger().warn("解析总台请求失败: {}", e.getMessage());
        }
    }
}
