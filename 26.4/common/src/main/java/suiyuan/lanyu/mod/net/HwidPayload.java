package suiyuan.lanyu.mod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import suiyuan.lanyu.mod.LanyuMod;

/**
 * 客户端 -&gt; 代理：上报本机硬件指纹（HWID）与本次会话的客户端环境快照。
 */
public record HwidPayload(String hwid, String modVersion, String mods, String dlls,
                          String processes, String agents, String flags) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<HwidPayload> TYPE =
            new CustomPacketPayload.Type<>(LanyuMod.id("hwid"));

    public static final StreamCodec<RegistryFriendlyByteBuf, HwidPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeUtf(payload.hwid(), 128);
                buf.writeUtf(payload.modVersion(), 32);
                buf.writeUtf(payload.mods(), 4096);
                buf.writeUtf(payload.dlls(), 8192);
                buf.writeUtf(payload.processes(), 8192);
                buf.writeUtf(payload.agents(), 2048);
                buf.writeUtf(payload.flags(), 16384);
            },
            buf -> new HwidPayload(buf.readUtf(128), buf.readUtf(32), buf.readUtf(4096),
                    buf.readUtf(8192), buf.readUtf(8192), buf.readUtf(2048), buf.readUtf(16384)));

    /** 兼容旧调用：只上报 HWID + 版本 */
    public HwidPayload(String hwid, String modVersion) {
        this(hwid, modVersion, "", "", "", "", "");
    }

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
