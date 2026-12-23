package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.List;

/**
 * 全服公告（默认 /gg，管理员用）：{@code /gg <内容>} → 向全服发送 {@code [公告] 内容}。
 *
 * <p>与 /hh 的区别：/gg 默认只给管理员用，格式是 {@code &c[公告] &f%content%}，
 * 内容支持 MiniMessage（如 {@code <red>}、{@code <gradient:red:blue>}）和 & 颜色代码；
 * 接收者与全服喊话一致 —— <b>kick-blacklist 里的服务器不接收</b>。
 */
public class GgCommand implements SimpleCommand {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();
    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private final VelocityEssentials plugin;

    public GgCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        if (!plugin.getConfig().isGgEnabled()) return false;
        String permission = plugin.getConfig().getGgPermission();
        return permission.isEmpty() || invocation.source().hasPermission(permission);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        var cfg = plugin.getConfig();
        if (!cfg.isGgEnabled()) {
            source.sendMessage(LEGACY.deserialize("&c全服公告当前已关闭。"));
            return;
        }
        String permission = cfg.getGgPermission();
        if (!permission.isEmpty() && !source.hasPermission(permission)) {
            source.sendMessage(LEGACY.deserialize("&c你没有发送全服公告的权限。"));
            return;
        }

        String content = String.join(" ", invocation.arguments()).trim();
        if (content.isEmpty()) {
            source.sendMessage(LEGACY.deserialize("&c用法：&f/" + cfg.getGgCommand() + " <内容>"));
            return;
        }

        // 公告冷却已取消：管理员发公告不再受冷却限制

        // 跑马灯只显示「[公告] 内容」，不显示发送人名字，保留内容里的颜色代码。
        // 内容没写颜色时必须显式补成白色：legacy 序列化不会给「无颜色」的子组件发颜色码，
        // 客户端会沿用前面的红色，看起来就像「公告后面的内容被红色覆盖」。
        Component marqueeBody = parseContent(content).colorIfAbsent(NamedTextColor.WHITE);
        String marqueeText = LegacyComponentSerializer.legacySection().serialize(
                Component.text("[公告] ", NamedTextColor.RED).append(marqueeBody));
        Component line = render(cfg.getGgFormat(), content);
        int sent = plugin.getSocialManager().broadcast(line, marqueeText, cfg.getHwidMarqueeAnnounceColor());
        plugin.getServer().getConsoleCommandSource().sendMessage(line);
        plugin.getLogger().info("全服公告（{} 人可见）：{}", sent, content);
    }

    /**
     * 解析公告/跑马灯内容：含 MiniMessage 标签且不含 & 颜色码才走 Mini，
     * 否则走 legacy —— 否则 "&c<内容>" 这种混写会导致 & 颜色码原样显示、颜色被跑马灯默认色覆盖。
     */
    private static Component parseContent(String content) {
        boolean mini = content.indexOf('<') >= 0 && content.indexOf('&') < 0;
        return mini ? MINI.deserialize(content) : LEGACY.deserialize(content);
    }

    /** 格式里的 & 走 legacy，内容里有 &lt; 标签则按 MiniMessage 解析 */
    private Component render(String format, String content) {
        int index = format.indexOf("%content%");
        Component body = parseContent(content);
        if (index < 0) {
            return LEGACY.deserialize(format).append(Component.space()).append(body);
        }
        return LEGACY.deserialize(format.substring(0, index))
                .append(body)
                .append(LEGACY.deserialize(format.substring(index + "%content%".length())));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        return List.of();
    }
}
