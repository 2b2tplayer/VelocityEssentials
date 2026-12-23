package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 客户端 → 代理：玩家在弹窗里点了「同意（accept）」或「取消（deny）」。
 *
 * <p>通道必须和弹窗（{@link ConsentPayload}，id 为 {@code consent}）区分开：
 * NeoForge 的报文注册表按 id 唯一，同一个 id 不能既注册上行又注册下行的两个不同类型。
 * 代理同时兼容旧的 {@code consent} 答复通道，所以老客户端不受影响。
 */
public record ConsentReplyPayload(String answer) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<ConsentReplyPayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("consent_reply"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ConsentReplyPayload> CODEC = StreamCodec.of(
            (buf, payload) -> buf.writeUtf(payload.answer(), 16),
            buf -> new ConsentReplyPayload(buf.readUtf(16)));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
