package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 代理 → 客户端：模组验证挑战（通道 {@code velocityessentials:auth_req}）。
 *
 * <p>玩家登录后代理立刻下发一段随机 nonce，客户端必须回
 * {@link AuthResponsePayload}（带 HMAC 签名）才能被认定为"装了模组"。
 */
public record AuthRequestPayload(String nonce) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<AuthRequestPayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("auth_req"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AuthRequestPayload> CODEC = StreamCodec.of(
            (buf, payload) -> buf.writeUtf(payload.nonce(), 128),
            buf -> new AuthRequestPayload(buf.readUtf(128)));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

