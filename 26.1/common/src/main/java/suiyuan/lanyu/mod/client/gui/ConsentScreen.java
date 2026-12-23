package suiyuan.lanyu.mod.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 设备信息收集确认弹窗：屏幕正中的模态窗，只能点「同意」或「取消」，ESC 无效。
 *
 * <p>外观参照基岩版对话框：深色圆角面板 + 顶部标题栏 + 左对齐正文 + 底部并排按钮。
 * 正文来自服务端 config.yml 的 {@code hwid.consent-message}，支持 § / &amp; 颜色代码与多行。
 */
public class ConsentScreen extends Screen {

    private static final int PANEL_WIDTH = 320;
    private static final int HEADER_HEIGHT = 28;
    private static final int PADDING = 20;
    private static final int LINE_HEIGHT = 11;
    private static final int FOOTER_HEIGHT = 34;

    private static final int COLOR_PANEL = 0xF01A1A1A;
    private static final int COLOR_HEADER = 0xF03A3A3A;
    private static final int COLOR_BORDER = 0xFF5A5A5A;
    private static final int COLOR_TITLE = 0xFFFFFFFF;

    private static final Component AGREE = Component.literal("同意");
    private static final Component DENY = Component.literal("取消");

    private final Component title;
    private final List<Component> bodyLines;
    private final Consumer<Boolean> reply;
    private List<FormattedCharSequence> wrapped = List.of();
    private int panelLeft;
    private int panelTop;
    private int panelHeight;

    public ConsentScreen(Component title, List<Component> bodyLines, Consumer<Boolean> reply) {
        super(title);
        this.title = title;
        this.bodyLines = bodyLines;
        this.reply = reply;
    }

    @Override
    protected void init() {
        List<FormattedCharSequence> lines = new ArrayList<>();
        for (Component line : bodyLines) {
            lines.addAll(this.font.split(line, PANEL_WIDTH - PADDING * 2));
        }
        if (lines.isEmpty()) {
            lines.add(Component.empty().getVisualOrderText());
        }
        wrapped = lines;
        panelHeight = HEADER_HEIGHT + PADDING + wrapped.size() * LINE_HEIGHT + PADDING + FOOTER_HEIGHT;
        panelLeft = (this.width - PANEL_WIDTH) / 2;
        panelTop = (this.height - panelHeight) / 2;

        int buttonY = panelTop + panelHeight - FOOTER_HEIGHT + 8;
        int half = (PANEL_WIDTH - PADDING * 2 - 10) / 2;
        addRenderableWidget(Button.builder(AGREE, button -> answer(true))
                .bounds(panelLeft + PADDING, buttonY, half, 20)
                .build());
        addRenderableWidget(Button.builder(DENY, button -> answer(false))
                .bounds(panelLeft + PADDING + half + 10, buttonY, half, 20)
                .build());
    }

    private void answer(boolean accepted) {
        reply.accept(accepted);
        onClose();
    }

    /** 只能通过两个按钮关闭 */
    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        // 半透明遮罩，让底下的游戏画面变暗
        graphics.fill(0, 0, this.width, this.height, 0x99000000);

        int left = panelLeft;
        int top = panelTop;
        int right = left + PANEL_WIDTH;
        int bottom = top + panelHeight;

        // 外边框 + 面板底色（四角各挖掉 1 像素，近似基岩版的圆角）
        graphics.fill(left - 1, top - 1, right + 1, bottom + 1, COLOR_BORDER);
        graphics.fill(left, top, right, bottom, COLOR_PANEL);

        // 顶部标题栏
        graphics.fill(left, top, right, top + HEADER_HEIGHT, COLOR_HEADER);
        graphics.fill(left, top + HEADER_HEIGHT, right, top + HEADER_HEIGHT + 1, COLOR_BORDER);
        graphics.centeredText(this.font, title, this.width / 2,
                top + (HEADER_HEIGHT - 8) / 2, COLOR_TITLE);

        // 正文（左对齐、逐行绘制）
        int textY = top + HEADER_HEIGHT + PADDING / 2;
        for (FormattedCharSequence line : wrapped) {
            graphics.text(this.font, line, left + PADDING, textY, 0xFFE0E0E0, false);
            textY += LINE_HEIGHT;
        }

        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }
}
