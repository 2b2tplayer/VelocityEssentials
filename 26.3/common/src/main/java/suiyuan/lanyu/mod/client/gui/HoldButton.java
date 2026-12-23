package suiyuan.lanyu.mod.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * 自定义外观按钮 + 长按充能。
 *
 * <p>外观按设计图逐像素还原：1px 深灰外框 + 1px 白色内描边 + 浅灰主体 +
 * 底部 2px 阴影带，黑色文字居中。holdMillis &gt; 0 时按住不动，按钮内部
 * 从左向右填满绿色进度并伴随抖动，充满后才执行动作，中途松开即取消。
 */
public final class HoldButton extends Button {

    /** 长按所需毫秒数；&lt;= 0 表示普通单击按钮 */
    private final int holdMillis;
    private final Runnable action;
    /** 按下时刻，-1 表示未按压 */
    private long pressStart = -1;

    public HoldButton(int x, int y, int width, int height, Component message,
                      int holdMillis, Runnable action) {
        super(x, y, width, height, message, button -> {
        }, DEFAULT_NARRATION);
        this.holdMillis = holdMillis;
        this.action = action;
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (holdMillis <= 0) {
            super.onClick(event, doubleClick);
            action.run();
            return;
        }
        pressStart = System.currentTimeMillis();
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        if (holdMillis > 0) {
            pressStart = -1;
        }
    }

    /** 由 Screen 每 tick 调用：充满才执行 */
    public void checkHold() {
        if (pressStart > 0 && System.currentTimeMillis() - pressStart >= holdMillis) {
            pressStart = -1;
            action.run();
        }
    }

    private float progress() {
        if (pressStart <= 0 || holdMillis <= 0) {
            return 0f;
        }
        return Math.min(1f, (System.currentTimeMillis() - pressStart) / (float) holdMillis);
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        float progress = progress();
        int shakeX = 0;
        int shakeY = 0;
        if (progress > 0f) {
            // 抖幅随充能进度增加
            int amp = 1 + (int) Math.round(progress * 3);
            long now = System.currentTimeMillis();
            shakeX = (int) Math.round(Math.sin(now / 16.0) * amp);
            shakeY = (int) Math.round(Math.cos(now / 13.0) * amp * 0.6);
        }

        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(shakeX, shakeY);

        int x = getX();
        int y = getY();
        int right = x + getWidth();
        int bottom = y + getHeight();

        // 1px 深灰外框
        graphics.fill(x, y, right, bottom, 0xFF848484);
        // 1px 白色内描边
        graphics.fill(x + 1, y + 1, right - 1, bottom - 1, 0xFFF3F3F3);
        // 浅灰主体
        graphics.fill(x + 2, y + 2, right - 2, bottom - 4, 0xFFCECECE);
        // 底部 2px 阴影带
        graphics.fill(x + 2, bottom - 3, right - 2, bottom - 1, 0xFFAFAFAF);
        // 充能进度：整块按钮从左向右填满
        if (progress > 0f) {
            int filled = x + 1 + (int) Math.round((getWidth() - 2) * progress);
            graphics.fill(x + 1, y + 1, filled, bottom - 1, 0xCC3FBF5F);
        }
        // 深灰文字（近似黑色），原版字体，居中
        var font = Minecraft.getInstance().font;
        String label = getMessage().getString();
        graphics.text(font, label, x + (getWidth() - font.width(label)) / 2,
                y + (getHeight() - 8) / 2, 0xFF393939, false);
        pose.popMatrix();
    }
}
