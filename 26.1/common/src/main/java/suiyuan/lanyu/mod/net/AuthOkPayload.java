package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 代理 → 客户端：设备验证通过后下发本次会话令牌（通道 {@code velocityessentials:auth_ok}）。
 *
 * <p>令牌只用于同一局游戏内掉线重连时免重复挑战；代理重启后全部失效。
 */
public record AuthOkPayload(String token) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<AuthOkPayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("auth_ok"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AuthOkPayload> CODEC = StreamCodec.of(
            (buf, payload) -> buf.writeUtf(payload.token(), 64),
            buf -> new AuthOkPayload(buf.readUtf(64)));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

