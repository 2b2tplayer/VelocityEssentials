package com.bladehonor.ve.form;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code /pplist} 与 {@code /ppplayer} 两个管理员查询命令的基岩版原生表单。
 *
 * <p><b>Java 版保持原样</b>：命令执行者仍是聊天栏输出（带可点击的 {@code [隐身传送]}），
 * 一个字都不改。基岩版的聊天栏点不了链接、也没法像 Java 那样一屏滚着看，所以这里把同样的
 * 数据做成三级表单：
 * <ol>
 *   <li>{@code /pplist} 不带参数 → <b>玩法列表</b>（点一个玩法进下一级）；</li>
 *   <li><b>玩家分布</b>：一个玩家一个按钮，按钮上写着「服务器名 · 玩家名」，
 *       点一下即隐身传送到他所在的服务器与世界；</li>
 *   <li>{@code /ppplayer <玩家名>} → <b>玩家详情</b>：显示在哪台服务器/哪个玩法，
 *       一个「隐身传送」按钮。</li>
 * </ol>
 *
 * <p>按钮不重复实现业务逻辑：隐身传送按钮就是让玩家自己执行 {@code /pptp <玩家名>}，
 * 跨服白名单、子服隐身这些仍旧由 {@code VeTeleportCommand} 统一处理。
 *
 * <p>数据同样的取自 Velocity 的实时连接信息（{@code getPlayersConnected()}），没有采样延迟。
 */
public final class VeListForms {

    /** 一级表单里最多列出多少个玩法（防配置里塞太多玩法把表单撑爆） */
    private static final int MAX_MODES = 60;
    /** 玩家分布表单里最多列出多少个玩家 */
    private static final int MAX_PLAYERS = 100;

    private VeListForms() {
    }

    // -------------------------------------------------------------- /pplist

    /**
     * {@code /pplist} 不带参数：列出全部玩法，点一个进玩家分布。
     *
     * @return 表单发不出去（代理没装 Floodgate）时返回 false，由调用方退回聊天栏输出
     */
    public static boolean openModes(VelocityEssentials plugin, Player admin) {
        VEConfig cfg = plugin.getConfig();
        List<String> modes = new ArrayList<>(cfg.getModeNames());
        if (modes.isEmpty()) {
            return FormSupport.sendSelect(admin,
                    FormSupport.plain(cfg.getMessage("pp-list-form-title")),
                    FormSupport.plain(cfg.getMessage("pp-list-form-no-modes")),
                    FormSupport.plain(cfg.getMessage("form-select-label")),
                    List.of(),
                    FormSupport.plain(cfg.getMessage("pp-list-form-btn-close")),
                    index -> { },
                    null);
        }

        List<String> shown = modes.size() > MAX_MODES ? modes.subList(0, MAX_MODES) : modes;
        List<String> options = new ArrayList<>();
        for (String mode : shown) {
            options.add(FormSupport.plain(mode));
        }

        return FormSupport.sendSelect(admin,
                FormSupport.plain(cfg.getMessage("pp-list-form-title")),
                FormSupport.plain(cfg.getMessage("pp-list-form-modes-content")),
                FormSupport.plain(cfg.getMessage("form-select-label")),
                options,
                FormSupport.plain(cfg.getMessage("pp-list-form-btn-close")),
                index -> openMode(plugin, admin, shown.get(index)),
                null);
    }

    /** 某个玩法下的玩家分布（下拉框）：选中一个玩家即隐身传送过去 */
    public static boolean openMode(VelocityEssentials plugin, Player admin, String modeInput) {
        VEConfig cfg = plugin.getConfig();
        VEConfig.Mode mode = cfg.getMode(modeInput);
        if (mode == null) {
            return false;
        }
        String modeName = cfg.canonicalModeName(modeInput);

        // 后台线程算不必要：这里只是把代理内存里的连接信息按服务器分个组，几乎不耗时
        Map<String, List<Player>> byServer = collect(plugin, mode);
        int total = byServer.values().stream().mapToInt(List::size).sum();

        String content = total == 0
                ? FormSupport.plain(cfg.getMessage("pp-list-form-empty", "mode", modeName))
                : FormSupport.plain(cfg.getMessage("pp-list-form-mode-content",
                        "mode", modeName,
                        "total", String.valueOf(total),
                        "servers", String.valueOf(byServer.size())));

        List<String> options = new ArrayList<>();
        List<String> playerNames = new ArrayList<>();
        int listed = 0;
        outer:
        for (Map.Entry<String, List<Player>> entry : byServer.entrySet()) {
            for (Player player : entry.getValue()) {
                if (listed >= MAX_PLAYERS) {
                    break outer;
                }
                options.add(FormSupport.plain(cfg.getMessage("pp-list-form-player-btn",
                        "server", entry.getKey(), "player", player.getUsername())));
                playerNames.add(player.getUsername());
                listed++;
            }
        }

        return FormSupport.sendSelect(admin,
                FormSupport.plain(cfg.getMessage("pp-list-form-title")),
                content,
                FormSupport.plain(cfg.getMessage("form-select-label")),
                options,
                FormSupport.plain(cfg.getMessage("pp-list-form-btn-close")),
                index -> teleport(plugin, admin, playerNames.get(index)),
                null);
    }

    // -------------------------------------------------------------- /ppplayer

    /**
     * {@code /ppplayer <玩家名>}：显示该玩家在哪台服务器、属于哪个玩法，
     * 下拉框里给一个「隐身传送」选项。
     */
    public static boolean openPlayer(VelocityEssentials plugin, Player admin, String targetName,
                                     String serverName, String modeName) {
        VEConfig cfg = plugin.getConfig();
        return FormSupport.sendSelect(admin,
                FormSupport.plain(cfg.getMessage("pp-player-form-title")),
                FormSupport.plain(cfg.getMessage("pp-player-form-content",
                        "player", targetName,
                        "server", serverName,
                        "mode", modeName == null ? "" : modeName)),
                FormSupport.plain(cfg.getMessage("form-select-label")),
                List.of(FormSupport.plain(cfg.getMessage("pp-player-form-btn-tp", "player", targetName))),
                FormSupport.plain(cfg.getMessage("pp-list-form-btn-close")),
                index -> teleport(plugin, admin, targetName),
                null);
    }

    // -------------------------------------------------------------- 工具

    /** 按"服务器 -> 玩家列表"收集该玩法下真实在线的玩家（只列出真有人的服务器） */
    private static Map<String, List<Player>> collect(VelocityEssentials plugin, VEConfig.Mode mode) {
        Map<String, List<Player>> byServer = new LinkedHashMap<>();
        for (RegisteredServer server : plugin.getServer().getAllServers()) {
            String serverName = server.getServerInfo().getName();
            if (!mode.containsServer(serverName)) {
                continue;
            }
            List<Player> players = new ArrayList<>(server.getPlayersConnected());
            if (!players.isEmpty()) {
                byServer.put(serverName, players);
            }
        }
        return byServer;
    }

    /** 以该管理员自己的身份执行 /pptp（权限、跨服白名单、子服隐身都由它处理） */
    private static void teleport(VelocityEssentials plugin, Player admin, String targetName) {
        plugin.getServer().getCommandManager().executeAsync(admin, "ve tp " + targetName);
    }
}
