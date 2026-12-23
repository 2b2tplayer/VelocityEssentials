package com.bladehonor.ve.form;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.velocitypowered.api.proxy.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * 总台（{@code /gui}）的基岩版原生表单。
 *
 * <p>基岩版一格屏幕里能点的东西很少，所以把「组队 / 举报 / 返回大厅」收进同一个入口，
 * 玩家随时输入 {@code /gui}（或点物品/菜单入口）就能拿到这三个按钮。
 *
 * <p><b>按钮不重复实现业务逻辑：</b>三个按钮分别转成 {@code /zd}、{@code /report}、
 * {@code /hub} 命令，以玩家自己的身份执行 —— 后续的队长校验、目标在线校验、
 * 大厅挑选全部复用已有那几份逻辑。基岩版玩家执行 {@code /zd} 与 {@code /report}
 * 时又会被 {@link com.bladehonor.ve.command.PartyCommand} / {@code ReportCommand}
 * 分流转到各自的原生表单。
 */
public final class MenuForms {

    private MenuForms() {
    }

    /**
     * 弹出总台表单（下拉框选一个要打开的界面）。
     *
     * @return 代理上没装 Floodgate（表单发不出去）时返回 false，由调用方退回箱子 / 聊天栏入口
     */
    public static boolean openMain(VelocityEssentials plugin, Player player) {
        VEConfig cfg = plugin.getConfig();

        List<String> options = new ArrayList<>();
        options.add(FormSupport.plain(cfg.getMessage("gui-form-btn-party")));
        options.add(FormSupport.plain(cfg.getMessage("gui-form-btn-friend")));
        options.add(FormSupport.plain(cfg.getMessage("gui-form-btn-report")));
        options.add(FormSupport.plain(cfg.getMessage("gui-form-btn-hub")));
        // 与上面 options 顺序一一对应：0=组队、1=好友、2=举报、3=返回大厅
        String[] commands = {"zd", "hy", "report", "hub"};

        return FormSupport.sendSelect(player,
                FormSupport.plain(cfg.getMessage("gui-form-title")),
                FormSupport.plain(cfg.getMessage("gui-form-content")),
                FormSupport.plain(cfg.getMessage("form-select-label")),
                options,
                FormSupport.plain(cfg.getMessage("gui-form-btn-close")),
                index -> run(plugin, player, commands[index]),
                null);
    }

    /** 以玩家自己的身份执行一条命令（与聊天栏手输等价） */
    private static void run(VelocityEssentials plugin, Player player, String commandLine) {
        plugin.getServer().getCommandManager().executeAsync(player, commandLine);
    }
}
