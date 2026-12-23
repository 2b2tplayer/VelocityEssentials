package suiyuan.lanyu.mod.neoforge;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterHudLayersEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.VanillaHudLayers;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.client.ClientRuntime;
import suiyuan.lanyu.mod.client.hud.MarqueeHud;
import suiyuan.lanyu.mod.client.hud.PvpHud;
import suiyuan.lanyu.mod.client.hud.ScoreboardLayer;
import suiyuan.lanyu.mod.net.AuthOkPayload;
import suiyuan.lanyu.mod.net.AuthRequestPayload;
import suiyuan.lanyu.mod.net.AuthResponsePayload;
import suiyuan.lanyu.mod.net.ClientNetwork;
import suiyuan.lanyu.mod.net.ConsentPayload;
import suiyuan.lanyu.mod.net.ConsentReplyPayload;
import suiyuan.lanyu.mod.net.HwidPayload;
import suiyuan.lanyu.mod.net.ScanPayload;
import suiyuan.lanyu.mod.net.SocialPayload;
import suiyuan.lanyu.mod.net.TitlePayload;
import suiyuan.lanyu.mod.net.UpdateLogPayload;

/**
 * NeoForge 入口（客户端专用）。
 *
 * <p>只做三件事：注册报文、注入发包出口、挂客户端 tick / HUD 钩子；
 * 真正的逻辑全部在 {@link ClientRuntime}（common 模块）里。
 */
@Mod(value = LanyuMod.MOD_ID, dist = Dist.CLIENT)
public final class LanyuNeoForgeMod {

    public LanyuNeoForgeMod(IEventBus modBus, ModContainer container) {
        LanyuMod.LOGGER.info("澜屿客户端模组已加载（NeoForge {}，Minecraft {}）",
                container.getModInfo().getVersion(), "26.1");

        // 加载器信息 + 发包出口交给共享核心
        NeoForgePlatform platform = new NeoForgePlatform(container);
        suiyuan.lanyu.mod.platform.Platform.set(platform);
        // 21.11 起客户端发包走 ClientPacketDistributor（服务端用的 PacketDistributor 没有 sendToServer）
        ClientNetwork.setSender(ClientPacketDistributor::sendToServer);

        modBus.addListener(this::registerPayloads);
        // RegisterHudLayersEvent 属于 IModBusEvent，只能挂在 mod bus 上（挂 NeoForge.EVENT_BUS 会在构造期直接崩）
        modBus.addListener(this::onRegisterHudLayers);
        NeoForge.EVENT_BUS.addListener(this::onClientTick);
        // 界面打开事件：替换原版暂停菜单、立刻修正窗口标题
        NeoForge.EVENT_BUS.addListener(this::onScreenOpening);
    }

    private void onScreenOpening(ScreenEvent.Opening event) {
        // 用事件的 setNewScreen 替换 —— NeoForge 会在 Opening 之后才调 init()，
        // 所以原版 PauseScreen 根本不会被创建/渲染，没有一帧的闪烁
        if (event.getNewScreen() instanceof net.minecraft.client.gui.screens.PauseScreen) {
            event.setNewScreen(new suiyuan.lanyu.mod.client.gui.LanyuPauseScreen());
        }
        // 无论换没换暂停菜单，打开任何界面都会触发标题重置，立刻修正
        suiyuan.lanyu.mod.client.ClientWindow.fixTitleNow(Minecraft.getInstance());
    }

    /**
     * 报文注册：客户端 -&gt; 代理的上报（hwid / scan / consent 答复），
     * 代理 -&gt; 客户端的下发（social / consent 弹窗 / updatelog）。
     */
    private void registerPayloads(RegisterPayloadHandlersEvent event) {
        // optional()：允许连到非 NeoForge 服务端（本服是 Velocity 代理，后端不是 NeoForge）。
        // 不加的话，NeoForge 在配置阶段协商时发现服务端没有这些通道，就会直接断开并提示
        // “您正在尝试连接到一个没有使用 NeoForge 的服务器…无法建立连接”。
        // 通道本身仍会在代理端注册（Velocity 的 minecraft:register 会把它们告知客户端），
        // 收发都不受影响；只是不再强制要求服务端也装 NeoForge。
        PayloadRegistrar registrar = event.registrar("1").optional();

        // 发往服务端（实际由 Velocity 代理消费，后端服务器不会看到）
        registrar.playToServer(HwidPayload.TYPE, HwidPayload.CODEC, (payload, context) -> {
        });
        registrar.playToServer(ScanPayload.TYPE, ScanPayload.CODEC, (payload, context) -> {
        });
        registrar.playToServer(ConsentReplyPayload.TYPE, ConsentReplyPayload.CODEC, (payload, context) -> {
        });
        // 模组验证：签名应答走专用通道，代理校验通过才采信 HWID
        registrar.playToServer(AuthResponsePayload.TYPE, AuthResponsePayload.CODEC, (payload, context) -> {
        });

        // 代理发往客户端
        registrar.playToClient(SocialPayload.TYPE, SocialPayload.CODEC,
                (payload, context) -> context.enqueueWork(() -> ClientRuntime.onSocial(payload)));
        registrar.playToClient(ConsentPayload.TYPE, ConsentPayload.CODEC,
                (payload, context) -> context.enqueueWork(() -> ClientRuntime.onConsent(payload)));
        registrar.playToClient(UpdateLogPayload.TYPE, UpdateLogPayload.CODEC,
                (payload, context) -> context.enqueueWork(() -> ClientRuntime.onUpdateLog(payload)));
        registrar.playToClient(TitlePayload.TYPE, TitlePayload.CODEC,
                (payload, context) -> context.enqueueWork(() -> ClientRuntime.onTitle(payload)));
        registrar.playToClient(AuthRequestPayload.TYPE, AuthRequestPayload.CODEC,
                (payload, context) -> context.enqueueWork(() -> ClientRuntime.onAuthRequest(payload)));
        // 设备验证通过后代理下发本次会话令牌（断线重连免重复挑战）
        registrar.playToClient(AuthOkPayload.TYPE, AuthOkPayload.CODEC,
                (payload, context) -> context.enqueueWork(() -> ClientRuntime.onAuthOk(payload)));
    }

    private void onClientTick(ClientTickEvent.Post event) {
        ClientRuntime.tick(Minecraft.getInstance());
    }

    /** 跑马灯画在聊天栏正上方，避免被聊天记录遮住 */
    private void onRegisterHudLayers(RegisterHudLayersEvent event) {
        Identifier id = LanyuMod.id("marquee");
        event.registerAbove(VanillaHudLayers.CHAT, id,
                graphics -> MarqueeHud.render(graphics, Minecraft.getInstance().getDeltaTracker()));
        Identifier pvpId = LanyuMod.id("pvp");
        event.registerAbove(VanillaHudLayers.CHAT, pvpId,
                graphics -> PvpHud.render(graphics, Minecraft.getInstance().getDeltaTracker()));

        // 计分板：固定隐藏分数数字，背景是否透明由设置在层内判断
        event.replaceLayer(VanillaHudLayers.SCOREBOARD_SIDEBAR, graphics -> ScoreboardLayer.render(graphics, Minecraft.getInstance().getDeltaTracker()));
    }
}
