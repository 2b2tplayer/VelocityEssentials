package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.PlayerAvailableCommandsEvent;
import com.velocitypowered.api.proxy.Player;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;

import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 命令补全守卫（全局）：
 * 权限节点配置在 config.yml 的 command-tabcomplete 节。
 * 没有指定权限节点的玩家 → 清空所有命令补全（RootNode 子节点清空）
 * 白名单命令（whitelist）无论权限如何都保留显示。
 * 服务器白名单（server-whitelist）里的子服：玩家连接在这些服上时跳过补全过滤。
 */
public class CommandTabCompleteGuard {

    public static final String PERMISSION = "admin.command.tabcomplete";

    private final VelocityEssentials plugin;
    /** 始终保留显示的命令名（小写），不受权限检查影响 */
    private final Set<String> whitelist;
    /** 免拦截的服务器名（小写），玩家在这些服上时跳过补全过滤 */
    private final Set<String> serverWhitelist;

    public CommandTabCompleteGuard(VelocityEssentials plugin) {
        this.plugin = plugin;
        Set<String> wl = new HashSet<>();
        for (String s : plugin.getConfig().getTabCompleteWhitelist()) {
            wl.add(s.toLowerCase(Locale.ROOT));
        }
        this.whitelist = Collections.unmodifiableSet(wl);
        Set<String> swl = new HashSet<>();
        for (String s : plugin.getConfig().getTabCompleteServerWhitelist()) {
            swl.add(s.toLowerCase(Locale.ROOT));
        }
        this.serverWhitelist = Collections.unmodifiableSet(swl);
    }

    @Subscribe
    public void onAvailableCommands(PlayerAvailableCommandsEvent event) {
        Player player = event.getPlayer();

        // 有管理员权限 → 放行，显示全部补全
        if (player.hasPermission(PERMISSION)) {
            return;
        }

        // 玩家当前连接在免拦截服务器上 → 放行
        Optional<String> currentServerName = player.getCurrentServer()
                .map(s -> s.getServerInfo().getName().toLowerCase(Locale.ROOT));
        if (currentServerName.isPresent()
                && serverWhitelist.contains(currentServerName.get())) {
            return;
        }

        RootCommandNode<?> root = event.getRootNode();

        // 没有权限 → 遍历子节点，直接 Iterator.remove() 掉不在白名单里的
        Iterator<? extends CommandNode<?>> it = root.getChildren().iterator();
        while (it.hasNext()) {
            CommandNode<?> child = it.next();
            if (!whitelist.contains(child.getName().toLowerCase(Locale.ROOT))) {
                it.remove();
            }
        }
    }
}
