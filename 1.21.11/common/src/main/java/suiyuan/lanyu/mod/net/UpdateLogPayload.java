package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 代理 → 客户端：主菜单右侧的更新日志（代理 update-log.txt 的内容，已转成 § 颜色码）。
 */
public record UpdateLogPayload(String text) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<UpdateLogPayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("updatelog"));

    public static final StreamCodec<RegistryFriendlyByteBuf, UpdateLogPayload> CODEC = StreamCodec.of(
            (buf, payload) -> buf.writeUtf(payload.text(), 32767),
            buf -> new UpdateLogPayload(buf.readUtf(32767)));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
