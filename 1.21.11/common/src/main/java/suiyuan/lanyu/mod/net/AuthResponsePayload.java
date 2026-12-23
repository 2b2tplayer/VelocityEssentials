package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 客户端 → 代理：模组验证应答（通道 {@code velocityessentials:auth_resp}）。
 *
 * <p>字段顺序：{@code nonce | hwid | version | mac | alg | pubkey | sig | token}
 * <ul>
 *   <li>{@code mac} = HMAC-SHA256(注册密钥, nonce|hwid|version)，只用于首次设备登记；</li>
 *   <li>{@code alg} = "ec"，表示带 P-256 设备签名（旧版代理会忽略后 4 个字段）；</li>
 *   <li>{@code pubkey} = 设备公钥 X||Y（128 hex），{@code sig} = 签名 r||s（128 hex）；</li>
 *   <li>{@code token} = 本次会话令牌（可为空）。</li>
 * </ul>
 */
public record AuthResponsePayload(String nonce, String hwid, String version, String mac,
                                  String alg, String pubkey, String sig, String token)
        implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<AuthResponsePayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("auth_resp"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AuthResponsePayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeUtf(payload.nonce(), 128);
                buf.writeUtf(payload.hwid(), 128);
                buf.writeUtf(payload.version(), 32);
                buf.writeUtf(payload.mac(), 80);
                buf.writeUtf(payload.alg(), 8);
                buf.writeUtf(payload.pubkey(), 128);
                buf.writeUtf(payload.sig(), 128);
                buf.writeUtf(payload.token(), 64);
            },
            buf -> new AuthResponsePayload(buf.readUtf(128), buf.readUtf(128),
                    buf.readUtf(32), buf.readUtf(80), buf.readUtf(8), buf.readUtf(128),
                    buf.readUtf(128), buf.readUtf(64)));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

