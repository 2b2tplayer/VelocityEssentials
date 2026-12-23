package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.List;

/**
 * 全服喊话（默认 /hh，命令名与别名可在 config.yml 的 social.shout 里改）。
 *
 * <p>消息会广播给全网在线玩家，格式：{@code &e%player% &7> &f%message% &8(来自全服喊话)}。
 * 玩家输入里可以写 &amp; 颜色代码，有长度上限与冷却（冷却绕过权限可配置）。
 */
public class ShoutCommand implements SimpleCommand {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();

    private final VelocityEssentials plugin;

    public ShoutCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        if (!plugin.getConfig().isShoutEnabled()) return false;
        String permission = plugin.getConfig().getShoutPermission();
        return permission.isEmpty() || invocation.source().hasPermission(permission);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        var cfg = plugin.getConfig();
        if (!cfg.isShoutEnabled()) {
            source.sendMessage(LEGACY.deserialize("&c全服喊话当前已关闭。"));
            return;
        }
        if (!(source instanceof Player player)) {
            source.sendMessage(LEGACY.deserialize("&c该命令只能由玩家使用。"));
            return;
        }
        String permission = cfg.getShoutPermission();
        if (!permission.isEmpty() && !player.hasPermission(permission)) {
            player.sendMessage(LEGACY.deserialize("&c你没有使用全服喊话的权限。"));
            return;
        }

        // LiteBans 禁言中的玩家不能发全服喊话
        if (plugin.getBanStore().isMuted(player.getUniqueId())) {
            player.sendMessage(LEGACY.deserialize("&c你已被禁言，无法使用全服喊话。"));
            return;
        }

        String message = String.join(" ", invocation.arguments()).trim();
        if (message.isEmpty()) {
            player.sendMessage(LEGACY.deserialize(
                    "&c用法：&f/" + cfg.getShoutCommand() + " <内容>&7（支持 & 颜色代码）"));
            return;
        }
        if (message.length() > cfg.getShoutMaxLength()) {
            player.sendMessage(LEGACY.deserialize("&c内容过长，最多 &f"
                    + cfg.getShoutMaxLength() + " &c个字符（当前 &f" + message.length() + "&c）。"));
            return;
        }

        String bypass = cfg.getShoutBypassPermission();
        boolean ignoreCooldown = !bypass.isEmpty() && player.hasPermission(bypass);
        long left = plugin.getSocialManager().shoutCooldownRemaining(player.getUniqueId());
        if (!ignoreCooldown && left > 0) {
            player.sendMessage(LEGACY.deserialize("&c喊话冷却中，请 &f"
                    + ((left + 999) / 1000) + " &c秒后再试。"));
            return;
        }

        // 跑马灯只显示「称号 + 玩家名 + 内容」，保留所有颜色代码
        String marqueeText = plugin.getSocialManager().styled(
                plugin.getSocialManager().applyTitle(player, "")
                        + player.getUsername() + " &7> &f" + message);
        Component line = render(
                plugin.getSocialManager().applyTitle(player, cfg.getShoutFormat()),
                player.getUsername(), message);
        plugin.getSocialManager().broadcast(line, marqueeText, cfg.getHwidMarqueeShoutColor());
        plugin.getServer().getConsoleCommandSource().sendMessage(line);
        plugin.getSocialManager().markShout(player.getUniqueId());
        plugin.getLogger().info("全服喊话 {}: {}", player.getUsername(), message);
    }

    private Component render(String format, String playerName, String message) {
        String safeFormat = format.replace("%player%", playerName);
        int index = safeFormat.indexOf("%message%");
        if (index < 0) {
            return LEGACY.deserialize(safeFormat).append(Component.space())
                    .append(LEGACY.deserialize(message));
        }
        String before = safeFormat.substring(0, index);
        String after = safeFormat.substring(index + "%message%".length());
        return LEGACY.deserialize(before)
                .append(LEGACY.deserialize(message))
                .append(LEGACY.deserialize(after));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        return List.of();
    }
}
