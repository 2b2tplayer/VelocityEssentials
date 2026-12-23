package suiyuan.lanyu.mod.client.gui;

import net.minecraft.network.chat.Component;
import suiyuan.lanyu.mod.client.util.LegacyText;

import java.util.ArrayList;
import java.util.List;

/**
 * 主菜单（ESC 暂停界面）右侧更新日志的数据来源。
 *
 * <p>代理进服时通过 {@code velocityessentials:updatelog} 下发 update-log.txt 的全文，
 * 这里按行解析成 Component 缓存；退出服务器时清空。
 */
public final class MenuState {

    private static final List<Component> PLACEHOLDER =
            List.of(LegacyText.parse("&7暂无更新日志"));

    private static volatile List<Component> logLines = List.of();

    private MenuState() {
    }

    /** 收到代理下发的更新日志（§ 颜色码，一行一条） */
    public static void setLog(String text) {
        if (text == null || text.isBlank()) {
            logLines = List.of();
            return;
        }
        List<Component> lines = new ArrayList<>();
        for (String raw : text.split("\n")) {
            String line = raw.replace("\r", "");
            // 空行直接跳过：以前空串会被解析成 Component.empty()，在面板里白占一整行，
            // 看起来就像日志中间莫名多了一个空行（txt 里其实没有）
            if (line.isBlank()) {
                continue;
            }
            lines.add(LegacyText.parse(line));
        }
        logLines = List.copyOf(lines);
    }

    /** 菜单绘制用：未收到日志时显示占位文字 */
    public static List<Component> logLines() {
        List<Component> current = logLines;
        return current.isEmpty() ? PLACEHOLDER : current;
    }

    public static void clear() {
        logLines = List.of();
    }
}

