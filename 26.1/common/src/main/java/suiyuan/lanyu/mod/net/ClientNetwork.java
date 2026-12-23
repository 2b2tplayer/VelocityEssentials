package suiyuan.lanyu.mod.net;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * 客户端发包出口：由各加载器的客户端入口注入实际实现
 * （Fabric：ClientPlayNetworking；NeoForge：PacketDistributor）。
 */
public final class ClientNetwork {

    private static volatile Sender sender = payload -> {
    };

    private ClientNetwork() {
    }

    public static void setSender(Sender value) {
        sender = value;
    }

    public static void send(CustomPacketPayload payload) {
        sender.send(payload);
    }

    public interface Sender {
        void send(CustomPacketPayload payload);
    }
}
