package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.util.UUID;

/**
 * 接收大厅 Paper 插件转发的请求（兜底路径）：
 *   ve:match 负载 = 命令参数   -> 交给 VeCommand 统一分发（匹配 / settings / debug / reload）
 *   ve:go    负载 = 传送别名   -> 交给 GoCommand 直接传送
 *   ve:sync  无负载           -> 立即推送一份最新快照（玩家进服时触发，避免看到"离线"）
 *
 * 正常情况下 Velocity 端同名命令会先被代理拦截并直接处理，
 * 转发仅在"代理侧命令未生效"（例如大厅也注册了同名命令）时兜底。
 */
public class MatchMessageListener {

    private final VelocityEssentials plugin;

    public MatchMessageListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        String id = event.getIdentifier().getId();
        boolean isMatch = id.equals(VelocityEssentials.CHANNEL.getId());
        boolean isGo = id.equals(VelocityEssentials.GO_CHANNEL.getId());
        boolean isHub = id.equals(VelocityEssentials.HUB_CHANNEL.getId());
        boolean isBackLogin = id.equals(VelocityEssentials.BACKLOGIN_CHANNEL.getId());
        boolean isSync = id.equals(VelocityEssentials.SYNC_CHANNEL.getId());
        if (!isMatch && !isGo && !isHub && !isSync && !isBackLogin) {
            return;
        }
        // 诊断日志：即便后面因为找不到执行者而放弃，也能看到"消息确实到了代理"。
        // 注意 source 可能是 Player（客户端直发），更常见的是 ServerConnection（子服转发），
        // 所以下面刻意不依赖 source 的类型，改为从负载里携带的 UUID 定位执行者。
        plugin.getLogger().info("收到插件消息 {}：source={}（{}），target={}",
                id, event.getSource(),
                event.getSource() == null ? "-" : event.getSource().getClass().getSimpleName(),
                event.getTarget());

        // 标记为已处理，避免被继续转发
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        // 即时同步请求没有负载，直接响应（在读取负载之前处理）
        if (isSync) {
            plugin.getServerStats().syncNow();
            return;
        }

        try (DataInputStream in =
                     new DataInputStream(new ByteArrayInputStream(event.getData()))) {
            // 首字段：负载（/pp 的参数 或 /go 的别名）
            String payload = in.readUTF();

            // 次字段：执行者 UUID（新版大厅 PPBridge 追加在末尾）。
            // 为什么必须靠负载带身份：来自子服的插件消息 source 是 ServerConnection 而非 Player，
            // 光看 source 无法知道是谁点的 NPC，会导致整条消息被丢掉。
            // 旧版大厅没有这个字段，readUTF 会抛 EOF —— 按"无身份"降级处理。
            UUID senderId = null;
            try {
                senderId = UUID.fromString(in.readUTF());
            } catch (EOFException ignored) {
                // 旧版大厅：负载之后没有 UUID 字段
            }

            Player player = null;
            if (senderId != null) {
                player = plugin.getServer().getPlayer(senderId).orElse(null);
                if (player == null) {
                    plugin.getLogger().warn("收到 {} 的转发请求，但执行者 {} 已不在线，忽略", id, senderId);
                    return;
                }
            } else if (event.getSource() instanceof Player sourcePlayer) {
                player = sourcePlayer;
            } else if (event.getTarget() instanceof Player targetPlayer) {
                player = targetPlayer;
            }
            if (player == null) {
                plugin.getLogger().warn("收到 {} 但无法确定执行者（source={}，负载「{}」）："
                        + "请让子服 PPBridge 与代理 VelocityEssentials 使用同一版本", id, event.getSource(), payload);
                return;
            }

            if (isHub) {
                plugin.getLogger().info("处理 /hub 转发：玩家 {} 参数「{}」", player.getUsername(), payload);
                // 负载是"大厅编号或 key"（可为空 → 代理侧自动挑人数最少的大厅）
                plugin.getHubCommand().executeFor(player, payload == null ? "" : payload.trim());
                return;
            }
            if (isBackLogin) {
                plugin.getLogger().info("处理 /backlogin 转发：玩家 {}", player.getUsername());
                // 真正的小黑屋/登录服判断与换服都在代理侧，子服只负责把请求送上来
                plugin.getServer().getCommandManager().executeAsync(player, "backlogin");
                return;
            }
            if (isGo) {
                plugin.getLogger().info("处理 /go 转发：玩家 {} 参数「{}」", player.getUsername(), payload);
                // /go 负载本身就是完整别名（可含空格），直接透传
                plugin.getGoCommand().executeFor(player, payload);
                return;
            }
            // /pp 负载是"命令名后面的全部参数"（Paper 端已用空白拼接），
            // 这里还原成参数数组后交给统一的 dispatch，保证子命令（settings / debug / reload）
            // 与无参数行为同代理主路径完全一致
            plugin.getLogger().info("处理 /pp 转发：玩家 {} 参数「{}」", player.getUsername(), payload);
            String trimmed = payload == null ? "" : payload.trim();
            String[] args = trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
            plugin.getVeCommand().dispatch(player, args);
        } catch (Exception e) {
            plugin.getLogger().warn("解析大厅转发请求失败({}): {}", id, e.getMessage());
        }
    }
}
