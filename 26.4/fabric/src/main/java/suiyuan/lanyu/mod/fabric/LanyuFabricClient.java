package suiyuan.lanyu.mod.fabric;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.client.ClientRuntime;
import suiyuan.lanyu.mod.client.hud.MarqueeHud;
import suiyuan.lanyu.mod.client.hud.PvpHud;
import suiyuan.lanyu.mod.client.hud.ScoreboardLayer;
import suiyuan.lanyu.mod.net.AuthOkPayload;
import suiyuan.lanyu.mod.net.AuthRequestPayload;
import suiyuan.lanyu.mod.net.ClientNetwork;
import suiyuan.lanyu.mod.net.ConsentPayload;
import suiyuan.lanyu.mod.net.SocialPayload;
import suiyuan.lanyu.mod.net.TitlePayload;
import suiyuan.lanyu.mod.net.UpdateLogPayload;

/**
 * Fabric 客户端入口：把报文转给共享核心 + 挂 tick / HUD 钩子。
 */
public class LanyuFabricClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        ClientNetwork.setSender(ClientPlayNetworking::send);

        ClientPlayNetworking.registerGlobalReceiver(SocialPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientRuntime.onSocial(payload)));
        ClientPlayNetworking.registerGlobalReceiver(UpdateLogPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientRuntime.onUpdateLog(payload)));
        ClientPlayNetworking.registerGlobalReceiver(ConsentPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientRuntime.onConsent(payload)));
        ClientPlayNetworking.registerGlobalReceiver(TitlePayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientRuntime.onTitle(payload)));
        // 模组验证挑战：收到就用内置密钥签名回过去（必须在客户端主线程算，HWID 采集会阻塞）
        ClientPlayNetworking.registerGlobalReceiver(AuthRequestPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientRuntime.onAuthRequest(payload)));
        // 设备验证通过后代理下发本次会话令牌（断线重连免重复挑战）
        ClientPlayNetworking.registerGlobalReceiver(AuthOkPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientRuntime.onAuthOk(payload)));
        ClientTickEvents.END_CLIENT_TICK.register(ClientRuntime::tick);

        // 界面即将初始化：替换原版暂停菜单、修正窗口标题 —— 这是 ESC 按键瞬间触发，
        // 比 END_CLIENT_TICK 早一个时刻，能彻底消除"原版暂停页闪一下"
        ScreenEvents.BEFORE_INIT.register((client, screen, scaledWidth, scaledHeight) ->
                ClientRuntime.onScreenOpening(client, screen));

        // 26.4 的 Fabric API 起 HUD 元素只接收 GuiGraphicsExtractor，DeltaTracker 从客户端现取
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CHAT,
                LanyuMod.id("marquee"),
                graphics -> MarqueeHud.render(graphics, Minecraft.getInstance().getDeltaTracker()));
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CHAT,
                LanyuMod.id("pvp"),
                graphics -> PvpHud.render(graphics, Minecraft.getInstance().getDeltaTracker()));

        // 计分板：固定隐藏分数数字，背景是否透明由设置在层内判断
        HudElementRegistry.replaceElement(VanillaHudElements.SCOREBOARD,
                original -> graphics -> ScoreboardLayer.render(graphics, Minecraft.getInstance().getDeltaTracker()));
    }
}
