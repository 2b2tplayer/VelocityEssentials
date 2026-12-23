package suiyuan.lanyu.mod.fabric;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.net.AuthOkPayload;
import suiyuan.lanyu.mod.net.AuthRequestPayload;
import suiyuan.lanyu.mod.net.AuthResponsePayload;
import suiyuan.lanyu.mod.net.ConsentPayload;
import suiyuan.lanyu.mod.net.ConsentReplyPayload;
import suiyuan.lanyu.mod.net.HwidPayload;
import suiyuan.lanyu.mod.net.ScanPayload;
import suiyuan.lanyu.mod.net.SocialPayload;
import suiyuan.lanyu.mod.net.TitlePayload;
import suiyuan.lanyu.mod.net.UpdateLogPayload;
import suiyuan.lanyu.mod.platform.Platform;

/**
 * Fabric 入口：注册报文类型 + 注入加载器信息，其余逻辑在 common。
 */
public class LanyuFabricMod implements ModInitializer {

    @Override
    public void onInitialize() {
        Platform.set(new FabricPlatform());
        PayloadTypeRegistry.playC2S().register(HwidPayload.TYPE, HwidPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(ScanPayload.TYPE, ScanPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(ConsentReplyPayload.TYPE, ConsentReplyPayload.CODEC);
        // 模组验证专用通道：挑战（S2C）+ 签名应答（C2S）
        PayloadTypeRegistry.playC2S().register(AuthResponsePayload.TYPE, AuthResponsePayload.CODEC);
        PayloadTypeRegistry.playS2C().register(AuthRequestPayload.TYPE, AuthRequestPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(SocialPayload.TYPE, SocialPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(ConsentPayload.TYPE, ConsentPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(UpdateLogPayload.TYPE, UpdateLogPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(TitlePayload.TYPE, TitlePayload.CODEC);
        // 会话令牌：之前漏了这行，新版 networking API 注册接收器时会直接断言失败
        PayloadTypeRegistry.playS2C().register(AuthOkPayload.TYPE, AuthOkPayload.CODEC);
        LanyuMod.LOGGER.info("澜屿客户端模组已加载（Fabric）");
    }
}
