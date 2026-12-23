package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 代理 → 客户端：游戏窗口标题栏的「内容」。
 *
 * <p>客户端标题显示为「澜屿-<内容>」；内容为空串时只显示「澜屿」。
 * 代理会按 title.yml 的间隔随机轮换并重新下发。
 */
public record TitlePayload(String text) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<TitlePayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("title"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TitlePayload> CODEC = StreamCodec.of(
            (buf, payload) -> buf.writeUtf(payload.text(), 64),
            buf -> new TitlePayload(buf.readUtf(64)));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
