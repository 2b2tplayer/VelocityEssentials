package suiyuan.lanyu.mod.client.hud;

import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.Util;
import suiyuan.lanyu.mod.client.util.LegacyText;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 屏幕跑马灯：把代理推过来的全服消息（喊话 / 邀请 / 公告）画成一条从右到左滚动的横条。
 *
 * <p>横条贴在屏幕顶部偏下的位置，宽度铺满整个屏幕；文字完全滚出左边界后自动切下一条。
 * 文本里的 § 颜色代码会原样保留（称号 / 玩家名 / 内容的颜色不会被统一覆盖）。
 */
public final class MarqueeHud {

    /** 默认滚动速度：像素/秒 */
    private static final float DEFAULT_SPEED = 80.0F;
    /** 横条高度 */
    private static final int BAR_HEIGHT = 14;
    /** 横条距离屏幕顶部的像素（顶部偏下一点） */
    private static final int TOP_OFFSET = 30;
    /** 队列上限，防止刷屏 */
    private static final int MAX_QUEUE = 8;

    private record Entry(Component text, int color, long startMillis, int durationMillis) {
    }

    private static final Deque<Entry> QUEUE = new ArrayDeque<>();
    private static Entry current;

    private MarqueeHud() {
    }

    /**
     * 排队一条跑马灯消息（可在任意线程调用）。
     *
     * @param text          带 § 颜色代码的文本
     * @param color         没有颜色代码时的兜底颜色
     * @param durationMillis 期望的滚动总时长；&lt;= 0 时按默认速度滚
     */
    public static void push(String text, int color, int durationMillis) {
        if (text == null || text.isBlank()) {
            return;
        }
        Component component = LegacyText.parse(text);
        synchronized (QUEUE) {
            QUEUE.addLast(new Entry(component, color, 0L, durationMillis));
            if (QUEUE.size() > MAX_QUEUE) {
                QUEUE.pollFirst();
            }
        }
    }

    /** 断线时清空，避免换服后还残留上一条 */
    public static void clear() {
        synchronized (QUEUE) {
            QUEUE.clear();
            current = null;
        }
    }

    /** 由各加载器的 HUD 钩子调用（画在聊天栏之前，保证不被聊天遮挡） */
    public static void render(GuiGraphicsExtractor graphics, DeltaTracker tick) {
        Entry entry;
        synchronized (QUEUE) {
            if (current == null) {
                current = QUEUE.pollFirst();
                if (current == null) {
                    return;
                }
                current = new Entry(current.text(), current.color(), Util.getMillis(), current.durationMillis());
            }
            entry = current;
        }

        Minecraft client = Minecraft.getInstance();
        Window window = client.getWindow();
        int width = window.getGuiScaledWidth();
        int barY = TOP_OFFSET;

        int textWidth = client.font.width(entry.text());
        float speed = entry.durationMillis() > 0
                ? (width + textWidth) * 1000.0F / entry.durationMillis()
                : DEFAULT_SPEED;
        long elapsed = Util.getMillis() - entry.startMillis();
        float x = width - elapsed * speed / 1000.0F;

        graphics.fill(0, barY, width, barY + BAR_HEIGHT, 0xB4000000);
        graphics.fill(0, barY, width, barY + 1, entry.color() | 0xFF000000);
        graphics.fill(0, barY + BAR_HEIGHT - 1, width, barY + BAR_HEIGHT, entry.color() | 0xFF000000);

        graphics.enableScissor(0, barY + 1, width, barY + BAR_HEIGHT - 1);
        try {
            int cursor = (int) x;
            for (Component part : flatParts(entry.text())) {
                TextColor styleColor = part.getStyle().getColor();
                int argb = styleColor != null ? styleColor.getValue() | 0xFF000000 : entry.color() | 0xFF000000;
                graphics.text(client.font, part, cursor, barY + 3, argb, true);
                cursor += client.font.width(part);
            }
        } finally {
            // 裁剪状态是全局的，异常时也必须关掉，否则后面的原版 HUD 会被裁掉
            graphics.disableScissor();
        }

        if (x + textWidth < 0) {
            synchronized (QUEUE) {
                current = null;
            }
        }
    }

    /**
     * 26.4 起 {@code Component.toFlatList()} 被删掉，这里自己摊平：
     * 有子组件就逐个返回（各自带样式），没有就整体返回。
     */
    private static java.util.List<Component> flatParts(Component text) {
        java.util.List<Component> siblings = text.getSiblings();
        return siblings.isEmpty() ? java.util.List.of(text) : siblings;
    }
}
