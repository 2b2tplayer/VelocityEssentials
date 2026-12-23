package suiyuan.lanyu.mod.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/**
 * 澜屿版游戏菜单（替代原版 ESC 暂停界面）。
 *
 * <p>左侧一列功能按钮，右侧是服务端下发的「更新日志」面板，支持滚轮上下滚动。
 * 由客户端 tick 检测到原版 {@code PauseScreen} 后替换打开（不用 Mixin，避免映射差异）。
 */
public class LanyuPauseScreen extends Screen {

    private static final String OFFICIAL_SITE = "https://mc.bladehonor.icu";

    private static final int LEFT_WIDTH = 80;
    private static final int PANEL_WIDTH = 176;
    private static final int GAP = 10;
    /** 按钮高度与间距，按设计图（2 倍缩放）换算：46/2 = 23，间距 4/2 = 2 */
    private static final int BUTTON_HEIGHT = 23;
    private static final int BUTTON_GAP = 2;
    private static final int BUTTON_PITCH = BUTTON_HEIGHT + BUTTON_GAP;
    private static final int LINE_HEIGHT = 10;
    /** 面板内边距（上下左右统一） */
    private static final int PAD = 6;

    /** 更新日志已滚动的像素数（0 = 顶部） */
    private int scroll;

    /** 长按充能时长（毫秒） */
    private static final int HOLD_MILLIS = 1400;

    public LanyuPauseScreen() {
        super(Component.literal("游戏菜单"));
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    @Override
    protected void init() {
        scroll = 0;

        int leftX = (width - (LEFT_WIDTH + GAP + PANEL_WIDTH)) / 2;
        int buttonsTotal = 6 * BUTTON_HEIGHT + 5 * BUTTON_GAP;
        int buttonY = (height - buttonsTotal) / 2;

        addButton("回到游戏", leftX, buttonY, 0, () -> minecraft.gui.setScreen(null));
        addButton("客户端设置", leftX, buttonY + BUTTON_PITCH, 0,
                () -> minecraft.gui.setScreen(new ClientSettingsScreen(this)));
        addButton("澜屿官网", leftX, buttonY + BUTTON_PITCH * 2, 0, () ->
                // confirmLink 返回的是按钮回调，这里用一个临时按钮把它转成直接执行
                ConfirmLinkScreen.confirmLink(this, java.net.URI.create(OFFICIAL_SITE)).onPress(
                        Button.builder(Component.empty(), b -> {
                        }).build()));
        addButton("返回大厅", leftX, buttonY + BUTTON_PITCH * 3, HOLD_MILLIS, () -> {
            if (minecraft.getConnection() != null) {
                minecraft.getConnection().sendCommand("hub");
            }
            minecraft.gui.setScreen(null);
        });
        addButton("选项...", leftX, buttonY + BUTTON_PITCH * 4, 0,
                () -> minecraft.gui.setScreen(new OptionsScreen(this, minecraft.options)));
        addButton("断开连接", leftX, buttonY + BUTTON_PITCH * 5, HOLD_MILLIS,
                () -> minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE));
    }

    private void addButton(String label, int x, int y, int holdMillis, Runnable action) {
        addRenderableWidget(new HoldButton(x, y, LEFT_WIDTH, BUTTON_HEIGHT,
                Component.literal(label), holdMillis, action));
    }

    /** 每 tick 检查长按充能是否已满：充满才真正执行，中途松开则取消 */
    @Override
    public void tick() {
        super.tick();
        for (var widget : children()) {
            if (widget instanceof HoldButton button) {
                button.checkHold();
            }
        }
    }

    // ------------------------------------------------------------------
    // 右侧更新日志面板（可滚动）
    // ------------------------------------------------------------------

    private int panelX() {
        return (width - (LEFT_WIDTH + GAP + PANEL_WIDTH)) / 2 + LEFT_WIDTH + GAP;
    }

    private int panelHeight() {
        return Math.min(186, height - 24);
    }

    private int panelY() {
        return (height - panelHeight()) / 2;
    }

    /** 可视文本区高度（去掉上下内边距） */
    private int viewHeight() {
        return panelHeight() - PAD * 2;
    }

    /** 文本换行宽度：留出右侧滚动条的位置 */
    private int wrapWidth() {
        return PANEL_WIDTH - PAD * 2 - 5;
    }

    private List<FormattedCharSequence> wrappedLines() {
        List<FormattedCharSequence> out = new ArrayList<>();
        for (Component line : MenuState.logLines()) {
            if (line.getString().isBlank()) {
                continue;
            }
            for (FormattedCharSequence seq : font.split(line, wrapWidth())) {
                // 折行时可能切出一段纯空白（例如断在空格上），这种片段画出来就是一条空行
                if (!isBlank(seq)) {
                    out.add(seq);
                }
            }
        }
        return out;
    }

    /** FormattedCharSequence 是否只剩空白字符 */
    private static boolean isBlank(FormattedCharSequence seq) {
        StringBuilder sb = new StringBuilder();
        seq.accept((index, style, codePoint) -> {
            sb.appendCodePoint(codePoint);
            return true;
        });
        return sb.toString().isBlank();
    }

    private int maxScroll(int lineCount) {
        return Math.max(0, lineCount * LINE_HEIGHT - viewHeight());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int px = panelX();
        int py = panelY();
        if (mouseX < px || mouseX > px + PANEL_WIDTH || mouseY < py || mouseY > py + panelHeight()) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        int max = maxScroll(wrappedLines().size());
        if (max <= 0) {
            return true;
        }
        // 滚轮一格滚两行
        int delta = (int) Math.round(scrollY * LINE_HEIGHT * 2);
        scroll = Math.min(max, Math.max(0, scroll - delta));
        return true;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        // 深色遮罩（原版暂停菜单会模糊世界，这里统一下压暗背景）
        graphics.fill(0, 0, width, height, 0xC0101010);
        // 按钮为原版样式，由 widget 自行渲染
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        renderUpdateLog(graphics);
    }

    private void renderUpdateLog(GuiGraphicsExtractor graphics) {
        int panelX = panelX();
        int panelY = panelY();
        int panelHeight = panelHeight();

        graphics.fill(panelX, panelY, panelX + PANEL_WIDTH, panelY + panelHeight, 0xD0181818);
        graphics.fill(panelX, panelY, panelX + PANEL_WIDTH, panelY + 1, 0xFF5A5A5A);
        graphics.fill(panelX, panelY + panelHeight - 1, panelX + PANEL_WIDTH, panelY + panelHeight, 0xFF5A5A5A);

        List<FormattedCharSequence> lines = wrappedLines();
        int max = maxScroll(lines.size());
        // 内容变短（重新下发日志）时把滚动位置收回来
        scroll = Math.min(scroll, max);

        int textX = panelX + PAD;
        int top = panelY + PAD;
        int bottom = panelY + panelHeight - PAD;

        graphics.enableScissor(panelX + 1, top, panelX + PANEL_WIDTH - 1, bottom);
        for (int i = 0; i < lines.size(); i++) {
            int y = top + i * LINE_HEIGHT - scroll;
            if (y + LINE_HEIGHT <= top || y >= bottom) {
                continue;
            }
            graphics.text(font, lines.get(i), textX, y, 0xFFFFFFFF);
        }
        graphics.disableScissor();

        if (max > 0) {
            int trackX = panelX + PANEL_WIDTH - 4;
            int trackH = bottom - top;
            graphics.fill(trackX, top, trackX + 3, top + trackH, 0x40FFFFFF);
            int thumbH = Math.min(trackH, Math.max(12,
                    (int) ((long) trackH * viewHeight() / (lines.size() * LINE_HEIGHT))));
            int thumbY = top + (int) ((long) (trackH - thumbH) * scroll / max);
            graphics.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, 0xFFAAAAAA);
        }
    }
}
