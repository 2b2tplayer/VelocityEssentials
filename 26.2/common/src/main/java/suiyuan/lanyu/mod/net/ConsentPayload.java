package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 代理 → 客户端：设备信息收集确认弹窗（携带 § 格式的说明文字）。
 */
public record ConsentPayload(String text) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<ConsentPayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("consent"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ConsentPayload> CODEC = StreamCodec.of(
            (buf, payload) -> buf.writeUtf(payload.text(), 8192),
            buf -> new ConsentPayload(buf.readUtf(8192)));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
