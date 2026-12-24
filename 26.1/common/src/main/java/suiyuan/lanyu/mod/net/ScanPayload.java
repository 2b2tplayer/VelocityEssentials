package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 客户端 -&gt; 代理：进服后的周期性环境复查结果（只含快照，不含 HWID）。
 */
public record ScanPayload(String mods, String dlls, String processes,
                          String agents, String flags) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<ScanPayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("scan"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ScanPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeUtf(payload.mods(), 4096);
                buf.writeUtf(payload.dlls(), 8192);
                buf.writeUtf(payload.processes(), 8192);
                buf.writeUtf(payload.agents(), 2048);
                buf.writeUtf(payload.flags(), 16384);
            },
            buf -> new ScanPayload(buf.readUtf(4096), buf.readUtf(8192),
                    buf.readUtf(8192), buf.readUtf(2048), buf.readUtf(16384)));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
