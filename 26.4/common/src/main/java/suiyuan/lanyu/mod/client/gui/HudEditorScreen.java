package suiyuan.lanyu.mod.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import suiyuan.lanyu.mod.client.hud.PvpHud;

/**
 * HUD 位置 / 大小编辑器：背景完全透明，游戏画面照常渲染。
 *
 * <p>按住方块内部拖动调整位置；每个方块四角有小手柄，拖动手柄即可缩放。
 * 按 ESC 退出并保存，然后回到客户端设置界面。
 */
public class HudEditorScreen extends Screen {

    /** 四角手柄的边长与命中范围 */
    private static final int HANDLE = 6;
    private static final int HANDLE_HIT = 6;

    private final Screen parent;

    /** 正在拖动的模块：-1 = 没拖 */
    private int draggingBox = -1;
    /** 拖动模式：0 = 移动，1 = 缩放 */
    private int dragMode;
    /** 缩放时的角编号：0 左上、1 右上、2 左下、3 右下 */
    private int resizeCorner;
    /** 缩放时固定不动的对角点 */
    private float anchorX;
    private float anchorY;
    private double dragOffsetX;
    private double dragOffsetY;
    private int hovered = -1;

    public HudEditorScreen(Screen parent) {
        super(Component.literal("调整 HUD 位置"));
        this.parent = parent;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        // 26.4 起 extractRenderState 不再带鼠标坐标，改从 graphics 上取
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        // 编辑器打开时游戏 HUD 层不绘制，这里自己把 HUD 画出来，才能看到 / 拖动模块
        PvpHud.renderPreview(graphics);

        // 不调用 super，避免画背景与模糊；只画提示、边框和四角手柄
        hovered = PvpHud.hitTest(minecraft, mouseX, mouseY);
        int[] handle = handleAt(mouseX, mouseY);

        graphics.centeredText(font,
                "拖动方块内部移动 · 拖动四角手柄缩放 · 滚轮也可缩放 · 按 ESC 保存并返回",
                width / 2, 6, 0xFFFFFF);

        for (int box = PvpHud.BOX_KEYS; box <= PvpHud.BOX_SPRINT; box++) {
            int[] r = PvpHud.bounds(minecraft, box);
            boolean active = box == hovered || box == draggingBox || (handle != null && handle[0] == box);
            int color = active ? 0xFFFFFFFF : 0x80808080;
            outline(graphics, r, color);

            // 四角手柄，抓取时更亮
            int hl = active ? 0xFFFFFFFF : 0xA0A0A0A0;
            corner(graphics, r[0], r[1], hl);
            corner(graphics, r[0] + r[2], r[1], hl);
            corner(graphics, r[0], r[1] + r[3], hl);
            corner(graphics, r[0] + r[2], r[1] + r[3], hl);
        }

        if (hovered >= 0 || dragMode == 1) {
            int box = dragMode == 1 ? draggingBox : hovered;
            graphics.text(font, "缩放 " + (int) (PvpHud.scaleOf(box) * 100) + "%",
                    mouseX + 8, mouseY + 8, 0xFFFFAA00, true);
        }
    }

    private static void outline(GuiGraphicsExtractor graphics, int[] r, int color) {
        graphics.fill(r[0] - 1, r[1] - 1, r[0] + r[2] + 1, r[1], color);
        graphics.fill(r[0] - 1, r[1] + r[3], r[0] + r[2] + 1, r[1] + r[3] + 1, color);
        graphics.fill(r[0] - 1, r[1], r[0], r[1] + r[3], color);
        graphics.fill(r[0] + r[2], r[1], r[0] + r[2] + 1, r[1] + r[3], color);
    }

    private static void corner(GuiGraphicsExtractor graphics, int cx, int cy, int color) {
        graphics.fill(cx - HANDLE / 2, cy - HANDLE / 2,
                cx + (HANDLE + 1) / 2, cy + (HANDLE + 1) / 2, color);
    }

    /** 命中四角手柄：返回 {模块编号, 角编号}，没命中返回 null */
    private int[] handleAt(double mouseX, double mouseY) {
        for (int box = PvpHud.BOX_KEYS; box <= PvpHud.BOX_SPRINT; box++) {
            int[] r = PvpHud.bounds(minecraft, box);
            int[][] corners = {
                    {r[0], r[1]},
                    {r[0] + r[2], r[1]},
                    {r[0], r[1] + r[3]},
                    {r[0] + r[2], r[1] + r[3]}
            };
            for (int c = 0; c < corners.length; c++) {
                if (Math.abs(mouseX - corners[c][0]) <= HANDLE_HIT
                        && Math.abs(mouseY - corners[c][1]) <= HANDLE_HIT) {
                    return new int[]{box, c};
                }
            }
        }
        return null;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 0) {
            int[] handle = handleAt(event.x(), event.y());
            if (handle != null) {
                draggingBox = handle[0];
                dragMode = 1;
                resizeCorner = handle[1];
                int[] r = PvpHud.bounds(minecraft, draggingBox);
                // 固定对角：抓左边就固定右边，抓上边就固定下边
                anchorX = resizeCorner == 0 || resizeCorner == 2 ? r[0] + r[2] : r[0];
                anchorY = resizeCorner == 0 || resizeCorner == 1 ? r[1] + r[3] : r[1];
                return true;
            }
            int box = PvpHud.hitTest(minecraft, event.x(), event.y());
            if (box >= 0) {
                draggingBox = box;
                dragMode = 0;
                int[] r = PvpHud.bounds(minecraft, box);
                dragOffsetX = event.x() - r[0];
                dragOffsetY = event.y() - r[1];
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingBox >= 0) {
            draggingBox = -1;
            dragMode = 0;
            PvpHud.save();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingBox >= 0 && event.button() == 0) {
            if (dragMode == 1) {
                resize(event.x(), event.y());
            } else {
                PvpHud.move(draggingBox,
                        (float) (event.x() - dragOffsetX),
                        (float) (event.y() - dragOffsetY));
            }
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    /** 拖角缩放：按鼠标到对角锚点的距离算新尺寸，左上角位置随之调整 */
    private void resize(double mouseX, double mouseY) {
        int[] base = PvpHud.size(minecraft, draggingBox);
        float scaleW = (float) Math.abs(mouseX - anchorX) / Math.max(1, base[0]);
        float scaleH = (float) Math.abs(mouseY - anchorY) / Math.max(1, base[1]);
        float scale = Math.max(scaleW, scaleH);
        scale = Math.min(4.0F, Math.max(0.4F, scale));

        float width = base[0] * scale;
        float height = base[1] * scale;
        boolean left = resizeCorner == 0 || resizeCorner == 2;
        boolean top = resizeCorner == 0 || resizeCorner == 1;
        float x = left ? anchorX - width : anchorX;
        float y = top ? anchorY - height : anchorY;
        PvpHud.setBox(draggingBox, x, y, scale);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int box = PvpHud.hitTest(minecraft, mouseX, mouseY);
        if (box >= 0) {
            PvpHud.scale(box, scrollY);
            PvpHud.save();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void onClose() {
        PvpHud.save();
        minecraft.gui.setScreen(parent);
    }
}
