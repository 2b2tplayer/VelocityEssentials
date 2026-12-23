package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 改写 F3 里显示的服务器品牌。
 *
 * <p>F3 的 "Brand" 一行来自后端子服在下发时通过 {@code minecraft:brand} 频道发给客户端的字符串
 * （Paper 自己的 "Paper" / "Spigot" 之类）。这里在代理上拦下子服发出的这条消息，
 * 丢掉原内容，换成配置里的 {@code server-brand.text} 再发给玩家。
 *
 * <p>两点实现细节：
 * <ul>
 *   <li>负载不是 {@code writeUTF}（2 字节长度），而是 Minecraft 协议里通用的
 *       <b>VarInt 长度 + UTF-8 字节</b>，所以长度前缀要自己按 VarInt 写；</li>
 *   <li>只拦 <b>子服 → 玩家</b> 方向；客户端自己上报的品牌（客户端 → 子服）保持原样，
 *       那是客户端版本信息，改了对判断作弊/版本没用。</li>
 * </ul>
 *
 * <p>玩家每次切换子服，新子服都会重发一次品牌，所以每次切服都会重新改写 —— 不存在
 * "只在进服时改一次，之后又变回 Paper" 的问题。
 */
public class BrandListener {

    private static final MinecraftChannelIdentifier BRAND_CHANNEL =
            MinecraftChannelIdentifier.create("minecraft", "brand");

    private final VelocityEssentials plugin;
    private final byte[] payload;

    public BrandListener(VelocityEssentials plugin) {
        this.plugin = plugin;
        // 配置里写的是 & 颜色码，F3 的品牌字符串同样按 legacy § 解析
        this.payload = encode(plugin.getConfig().getServerBrandText().replace('&', '§'));
    }

    /**
     * 玩家连上任意子服后，主动再给客户端发一次我们的品牌。
     *
     * <p>为什么光靠拦截不够：1.20.2 起 {@code minecraft:brand} 可能在 CONFIGURATION 阶段
     * 由子服直接下发，那条消息不会走代理的 {@link PluginMessageEvent}；
     * Leaf 还会把品牌写成 {@code Leaf (Velocity)}。这里等玩家进入 PLAY 后补发一次，
     * 客户端 F3 里显示的就是配置里的文本。做法与 VelocityUtils 一致。
     */
    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        plugin.getServer().getScheduler()
                .buildTask(plugin, () -> {
                    if (player.isActive()) {
                        player.sendPluginMessage(BRAND_CHANNEL, payload);
                    }
                })
                .delay(1, TimeUnit.SECONDS)
                .schedule();
    }

    @Subscribe(order = PostOrder.FIRST)
    public void onPluginMessage(PluginMessageEvent event) {
        if (!event.getIdentifier().equals(BRAND_CHANNEL)) {
            return;
        }
        if (!(event.getSource() instanceof ServerConnection)) {
            return;
        }
        if (!(event.getTarget() instanceof Player player)) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        player.sendPluginMessage(BRAND_CHANNEL, payload);
    }

    /** Minecraft 的字符串负载：VarInt 字节长度 + UTF-8 内容 */
    private static byte[] encode(String text) {
        byte[] utf = text.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(utf.length + 2);
        int len = utf.length;
        while ((len & ~0x7F) != 0) {
            out.write((len & 0x7F) | 0x80);
            len >>>= 7;
        }
        out.write(len);
        out.write(utf, 0, utf.length);
        return out.toByteArray();
    }

    /** 供 VelocityEssentials 注册频道用 */
    public static MinecraftChannelIdentifier channel() {
        return BRAND_CHANNEL;
    }
}
