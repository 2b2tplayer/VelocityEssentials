package com.bladehonor.ve.command;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.PlayerSettings;
import com.bladehonor.ve.social.SocialManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 全服邀请（默认 /yq，命令名与别名可在 config.yml 的 social.invite 里改）。
 *
 * <ul>
 *   <li>{@code /yq [附加内容]} —— 把邀请广播给全服在线玩家，附上邀请者所在服务器的模式名；</li>
 *   <li>{@code /yq accept <邀请者>} —— 同意邀请，直接连到邀请者当前所在服务器；
 *       也可以直接点击广播里的 [同意] 按钮；</li>
 *   <li>{@code /yq hide <邀请者>} —— 30 分钟内不再显示该玩家的邀请（个人设置）。</li>
 * </ul>
 *
 * <p>邀请不会走 /pp 的玩法匹配，而是直接传送到邀请者所在服务器（与需求一致），
 * 因此需要 {@code markAllowTransfer} 让跨服守卫放行这一次连接。
 */
public class InviteCommand implements SimpleCommand {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();

    private final VelocityEssentials plugin;

    public InviteCommand(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        if (!plugin.getConfig().isInviteEnabled()) return false;
        String permission = plugin.getConfig().getInvitePermission();
        return permission.isEmpty() || invocation.source().hasPermission(permission);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        var cfg = plugin.getConfig();
        if (!cfg.isInviteEnabled()) {
            source.sendMessage(LEGACY.deserialize("&c全服邀请当前已关闭。"));
            return;
        }
        if (!(source instanceof Player player)) {
            source.sendMessage(LEGACY.deserialize("&c该命令只能由玩家使用。"));
            return;
        }
        String permission = cfg.getInvitePermission();
        if (!permission.isEmpty() && !player.hasPermission(permission)) {
            player.sendMessage(LEGACY.deserialize("&c你没有使用全服邀请的权限。"));
            return;
        }

        String[] args = invocation.arguments();
        if (args.length >= 2 && args[0].equalsIgnoreCase("accept")) {
            accept(player, args[1]);
            return;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("hide")) {
            hide(player, args[1]);
            return;
        }
        broadcastInvite(player, String.join(" ", args).trim());
    }

    // ------------------------------------------------------------------
    // 发出邀请
    // ------------------------------------------------------------------

    private void broadcastInvite(Player player, String extra) {
        // LiteBans 禁言中的玩家不能发全服邀请（accept / hide 不受影响）
        if (plugin.getBanStore().isMuted(player.getUniqueId())) {
            player.sendMessage(LEGACY.deserialize("&c你已被禁言，无法发送全服邀请。"));
            return;
        }
        var cfg = plugin.getConfig();
        String serverName = player.getCurrentServer()
                .map(s -> s.getServerInfo().getName())
                .orElse("");
        if (serverName.isEmpty()) {
            player.sendMessage(LEGACY.deserialize("&c请先进入一个服务器，再邀请其他玩家。"));
            return;
        }
        if (extra.length() > cfg.getShoutMaxLength()) {
            player.sendMessage(LEGACY.deserialize("&c附加内容过长，最多 &f"
                    + cfg.getShoutMaxLength() + " &c个字符。"));
            return;
        }

        String bypass = cfg.getInviteBypassPermission();
        boolean ignoreCooldown = !bypass.isEmpty() && player.hasPermission(bypass);
        long left = plugin.getSocialManager().inviteCooldownRemaining(player.getUniqueId());
        if (!ignoreCooldown && left > 0) {
            player.sendMessage(LEGACY.deserialize("&c邀请冷却中，请 &f"
                    + ((left + 999) / 1000) + " &c秒后再试。"));
            return;
        }

        String mode = plugin.getSocialManager().modeLabel(serverName);
        plugin.getSocialManager().createInvite(player, mode, serverName);
        plugin.getSocialManager().markInvite(player.getUniqueId());

        String command = cfg.getInviteCommand();
        PlayerSettings settings = plugin.getPlayerSettings();
        // 跑马灯只显示「称号 + 邀请人 + 邀请内容」，不带 (来自全服邀请) 和后缀说明
        String marqueeText = plugin.getSocialManager().styled(
                plugin.getSocialManager().applyTitle(player, "")
                        + player.getUsername() + " &f邀请你加入 &e" + mode
                        + (extra.isEmpty() ? "" : "&7：" + extra));
        int sent = 0;
        for (Player receiver : plugin.getServer().getAllPlayers()) {
            if (plugin.getSocialManager().isBroadcastExcluded(receiver)) continue;
            if (settings.isInviteMuted(receiver.getUniqueId(), player.getUniqueId())) continue;
            receiver.sendMessage(inviteLine(player, mode, command));
            plugin.getSocialManager().marquee(receiver, marqueeText, cfg.getHwidMarqueeInviteColor());
            if (!extra.isEmpty()) {
                receiver.sendMessage(LEGACY.deserialize(cfg.getInviteExtraFormat()
                        .replace("%player%", player.getUsername())
                        .replace("%extra%", extra)));
            }
            sent++;
        }
        plugin.getLogger().info("全服邀请 {} → {}（{} 人可见）", player.getUsername(), mode, sent);
    }

    private Component inviteLine(Player sender, String mode, String command) {
        var cfg = plugin.getConfig();
        String format = plugin.getSocialManager().applyTitle(sender, cfg.getInviteFormat());
        // %target% 也解析成邀请人：所有接收者看到的都是「谁邀请加入」，而不是自己的名字
        Component base = LEGACY.deserialize(format
                .replace("%player%", sender.getUsername())
                .replace("%target%", sender.getUsername())
                .replace("%mode%", mode));
        Component accept = LEGACY.deserialize(cfg.getInviteAcceptButton())
                .clickEvent(ClickEvent.runCommand("/" + command + " accept " + sender.getUsername()))
                .hoverEvent(HoverEvent.showText(LEGACY.deserialize("&7点击同意并传送到 " + mode)));
        Component hide = LEGACY.deserialize(cfg.getInviteHideButton())
                .clickEvent(ClickEvent.runCommand("/" + command + " hide " + sender.getUsername()))
                .hoverEvent(HoverEvent.showText(LEGACY.deserialize(
                        "&7" + cfg.getInviteHideMinutes() + " 分钟内不再显示该玩家的邀请")));
        return base.append(Component.space()).append(accept)
                .append(Component.space()).append(hide);
    }

    // ------------------------------------------------------------------
    // 同意 / 屏蔽
    // ------------------------------------------------------------------

    private void accept(Player receiver, String senderName) {
        var cfg = plugin.getConfig();
        // 受限设备（HWID 黑名单 / 拒绝收集）只能待在黑屋：不允许被邀请直接拉进正式服，
        // 否则邀请链路就绕过了 /pp 的黑屋限制
        var hwid = plugin.getHwidManager();
        if (hwid != null && hwid.isRestricted(receiver)) {
            receiver.sendMessage(LEGACY.deserialize("&c你的设备受限，无法使用邀请传送。"));
            return;
        }
        SocialManager.Pending pending = plugin.getSocialManager().findInvite(senderName);
        if (pending == null) {
            receiver.sendMessage(LEGACY.deserialize("&c该邀请已过期或不存在。"));
            return;
        }
        Optional<Player> sender = plugin.getServer().getPlayer(pending.senderId());
        if (receiver.getUniqueId().equals(pending.senderId())) {
            receiver.sendMessage(LEGACY.deserialize("&c这是你自己发出的邀请。"));
            return;
        }
        if (sender.isEmpty()) {
            receiver.sendMessage(LEGACY.deserialize("&c邀请者已离线，邀请失效。"));
            plugin.getSocialManager().removeInvite(pending.senderId());
            return;
        }
        String serverName = sender.get().getCurrentServer()
                .map(s -> s.getServerInfo().getName())
                .orElse(pending.serverName());
        Optional<RegisteredServer> target = plugin.getServer().getServer(serverName);
        if (target.isEmpty()) {
            receiver.sendMessage(LEGACY.deserialize("&c邀请者所在服务器当前不可用。"));
            return;
        }

        String mode = plugin.getSocialManager().modeLabel(serverName);
        Component main = LEGACY.deserialize(cfg.getInviteTitleMain().replace("%mode%", mode));
        Component sub = LEGACY.deserialize(cfg.getInviteTitleSub().replace("%mode%", mode));
        receiver.showTitle(Title.title(main, sub, Title.Times.times(
                Duration.ofMillis(200), Duration.ofMillis(1500), Duration.ofMillis(400))));

        plugin.getSocialManager().removeInvite(pending.senderId());
        plugin.getMatchManager().markAllowTransfer(receiver.getUniqueId());
        receiver.createConnectionRequest(target.get())
                .connectWithIndication()
                .whenComplete((ok, error) -> {
                    plugin.getMatchManager().unmarkAllowTransfer(receiver.getUniqueId());
                    if (error != null || !Boolean.TRUE.equals(ok)) {
                        receiver.sendMessage(LEGACY.deserialize("&c传送失败，目标服务器可能已满或暂时不可用。"));
                        plugin.getLogger().warn("玩家 {} 同意 {} 的邀请后连接 {} 失败：{}",
                                receiver.getUsername(), senderName, serverName,
                                error == null ? "服务端拒绝（可能已满）" : String.valueOf(error));
                        return;
                    }
                    plugin.getLogger().info("玩家 {} 同意了 {} 的全服邀请 → {}",
                            receiver.getUsername(), senderName, serverName);
                });
    }

    private void hide(Player receiver, String senderName) {
        var cfg = plugin.getConfig();
        SocialManager.Pending pending = plugin.getSocialManager().findInvite(senderName);
        if (pending == null) {
            receiver.sendMessage(LEGACY.deserialize("&c该邀请已过期或不存在。"));
            return;
        }
        long until = System.currentTimeMillis() + cfg.getInviteHideMinutes() * 60L * 1000L;
        plugin.getPlayerSettings().muteInvite(receiver.getUniqueId(), pending.senderId(), until);
        receiver.sendMessage(LEGACY.deserialize("&7已设置：&f" + cfg.getInviteHideMinutes()
                + " &7分钟内不再接收 &f" + senderName + " &7的全服邀请信息。"));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            return List.of("accept", "hide").stream()
                    .filter(s -> s.startsWith(prefix))
                    .toList();
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("accept")
                || args[0].equalsIgnoreCase("hide"))) {
            String prefix = args[1].toLowerCase();
            return plugin.getServer().getAllPlayers().stream()
                    .map(Player::getUsername)
                    .filter(name -> name.toLowerCase().startsWith(prefix))
                    .toList();
        }
        return List.of();
    }
}
