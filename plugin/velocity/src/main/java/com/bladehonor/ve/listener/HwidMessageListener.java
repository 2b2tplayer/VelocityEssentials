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
 * 接收客户端模组上报的 HWID（通道 {@code velocityessentials:hwid}）。
 *
 * <p>报文格式与客户端一致：VarInt 长度 + UTF-8 的 HWID，再跟一段模组版本号。
 * 拦下这条消息（{@code handled}）后不会再转发给子服，子服完全无感知。
 */
public class HwidMessageListener {

    private final VelocityEssentials plugin;

    public HwidMessageListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe(order = PostOrder.FIRST)
    public void onPluginMessage(PluginMessageEvent event) {
        String id = event.getIdentifier().getId();
        boolean hwidChannel = id.equalsIgnoreCase("velocityessentials:hwid");
        boolean scanChannel = id.equalsIgnoreCase("velocityessentials:scan");
        boolean authChannel = id.equalsIgnoreCase("velocityessentials:auth_resp");
        if (!hwidChannel && !scanChannel && !authChannel) {
            return;
        }
        ChannelMessageSource source = event.getSource();
        if (!(source instanceof Player player)) {
            return;
        }
        // 这条消息只给代理看，不转发给子服
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        try {
            ByteBuffer buffer = ByteBuffer.wrap(event.getData());
            if (authChannel) {
                // 模组验证应答：随机数 + HWID + 版本 + HMAC，1.1.0 起追加
                // 算法 / 设备公钥 / 设备签名 / 本次会话令牌（旧客户端没有这 4 个字段）
                String nonce = readUtf(buffer);
                String hwid = readUtf(buffer);
                String version = readUtf(buffer);
                String mac = readUtf(buffer);
                String alg = readOptional(buffer);
                String pubkey = readOptional(buffer);
                String sig = readOptional(buffer);
                String token = readOptional(buffer);
                plugin.getHwidManager().onAuthResponse(player, nonce, hwid, version, mac,
                        alg, pubkey, sig, token);
                return;
            }
            if (scanChannel) {
                // 周期复查：5 个快照字段，命中规则时提醒管理员（不进服流程、不影响 HWID）
                String mods = readOptional(buffer);
                String dlls = readOptional(buffer);
                String processes = readOptional(buffer);
                String agents = readOptional(buffer);
                String flags = readOptional(buffer);
                plugin.getHwidManager().onScanUpdate(player, mods, dlls, processes, agents, flags);
                return;
            }
            String hwid = readUtf(buffer);
            String version = buffer.hasRemaining() ? readUtf(buffer) : "unknown";
            // 后 5 个字段是环境快照（可选）：老版本模组只发前两个，缺省当空串
            String mods = readOptional(buffer);
            String dlls = readOptional(buffer);
            String processes = readOptional(buffer);
            String agents = readOptional(buffer);
            String flags = readOptional(buffer);
            if (hwid.isBlank()) {
                return;
            }
            plugin.getHwidManager().onHandshake(player, hwid, version,
                    mods, dlls, processes, agents, flags);
        } catch (RuntimeException e) {
            plugin.getLogger().warn("解析 {} 的 HWID 报文失败：{}",
                    player.getUsername(), e.getMessage());
        }
    }

    /** 读一个可选字段：没有剩余内容或脏数据时返回空串，不影响主流程 */
    private static String readOptional(ByteBuffer buffer) {
        if (!buffer.hasRemaining()) {
            return "";
        }
        try {
            return readUtf(buffer);
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** 按 FriendlyByteBuf 的格式读字符串：VarInt 长度 + UTF-8 */
    private static String readUtf(ByteBuffer buffer) {
        int length = readVarInt(buffer);
        // 上限必须覆盖 DLL / 进程这类大字段（客户端最多发 8192），
        // 否则超限会抛异常且字节未消费，后续字段整体错位（曾导致 flags 里读成 DLL 路径）
        if (length < 0 || length > 32767 || length > buffer.remaining()) {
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

