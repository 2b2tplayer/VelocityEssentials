package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 代理 -&gt; 客户端：需要以"跑马灯"形式显示的一条全服消息（喊话 / 邀请 / 公告）。
 */
public record SocialPayload(String text, int color, int durationMs) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<SocialPayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("social"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SocialPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeUtf(payload.text(), 32767);
                buf.writeInt(payload.color());
                buf.writeInt(payload.durationMs());
            },
            buf -> new SocialPayload(buf.readUtf(32767), buf.readInt(), buf.readInt()));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
