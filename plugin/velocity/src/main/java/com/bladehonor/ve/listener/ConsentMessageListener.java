package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.messages.ChannelMessageSource;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * 接收客户端模组对「设备信息收集确认」弹窗的选择
 * （通道 {@code velocityessentials:consent_reply}；兼容老客户端的 {@code velocityessentials:consent}）。
 *
 * <p>报文格式与客户端一致：VarInt 长度 + UTF-8 的 {@code accept} 或 {@code deny}。
 * 这条消息只给代理看，拦下后不再转发给子服。
 */
public class ConsentMessageListener {

    private final VelocityEssentials plugin;

    public ConsentMessageListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe(order = PostOrder.FIRST)
    public void onPluginMessage(PluginMessageEvent event) {
        String channel = event.getIdentifier().getId().toLowerCase();
        if (!channel.equals("velocityessentials:consent_reply") && !channel.equals("velocityessentials:consent")) {
            return;
        }
        ChannelMessageSource source = event.getSource();
        if (!(source instanceof Player player)) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        try {
            ByteBuffer buffer = ByteBuffer.wrap(event.getData());
            String answer = readUtf(buffer).trim().toLowerCase();
            if ("accept".equals(answer)) {
                plugin.getHwidManager().acceptConsent(player);
            } else if ("deny".equals(answer)) {
                plugin.getHwidManager().denyConsent(player);
            }
        } catch (RuntimeException e) {
            plugin.getLogger().warn("解析 {} 的设备信息确认报文失败：{}",
                    player.getUsername(), e.getMessage());
        }
    }

    /** 按 FriendlyByteBuf 的格式读字符串：VarInt 长度 + UTF-8 */
    private static String readUtf(ByteBuffer buffer) {
        int length = readVarInt(buffer);
        if (length < 0 || length > 8192 || length > buffer.remaining()) {
            throw new BufferUnderflowException();
        }
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static int readVarInt(ByteBuffer buffer) {
        int value = 0;
        int shift = 0;
        while (true) {
            if (!buffer.hasRemaining()) {
                throw new BufferUnderflowException();
            }
            byte b = buffer.get();
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
            if (shift > 28) {
                throw new BufferUnderflowException();
            }
        }
    }
}

