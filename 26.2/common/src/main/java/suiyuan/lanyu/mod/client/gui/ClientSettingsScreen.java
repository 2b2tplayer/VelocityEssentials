package suiyuan.lanyu.mod.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import suiyuan.lanyu.mod.client.ClientRuntime;
import suiyuan.lanyu.mod.client.hud.PvpHud;
import suiyuan.lanyu.mod.platform.Platform;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 暂停菜单里的「客户端设置」。
 *
 * <p>PvP HUD 各模块的开关与计分板 / 模糊开关都在这里；
 * 点「调整位置」会进入游戏画面，直接拖动每个模块，按 ESC 保存并回到这里。
 */
public class ClientSettingsScreen extends Screen {

    private final Screen parent;

    public ClientSettingsScreen(Screen parent) {
        super(Component.literal("客户端设置"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        // 两列按钮，避免小窗口下把按钮挤出屏幕
        int leftColumn = width / 2 - 154;
        int rightColumn = width / 2 + 4;
        int buttonWidth = 150;

        PvpHud.Settings s = PvpHud.settings();
        addToggle("键位 + CPS", leftColumn, 50, buttonWidth,
                () -> s.keyDisplay, v -> s.keyDisplay = v);
        addToggle("全局 FPS", leftColumn, 74, buttonWidth,
                () -> s.fps, v -> s.fps = v);
        addToggle("自动疾跑（I 键）", rightColumn, 50, buttonWidth,
                () -> s.autoSprint, v -> s.autoSprint = v);
        addToggle("计分板背景透明", rightColumn, 74, buttonWidth,
                () -> s.clearScoreboard, v -> s.clearScoreboard = v);
        // 背景透明度：0%-100% 滑块，拖动时实时生效
        addRenderableWidget(new AbstractSliderButton(leftColumn, 98, buttonWidth, 20,
                Component.literal("背景透明度：" + s.backgroundOpacity + "%"),
                s.backgroundOpacity / 100.0) {
            @Override
            protected void updateMessage() {
                setMessage(Component.literal("背景透明度：" + percent() + "%"));
            }

            @Override
            protected void applyValue() {
                s.backgroundOpacity = percent();
                PvpHud.save();
            }

            private int percent() {
                return (int) Math.round(value * 100.0);
            }
        });

        addRenderableWidget(Button.builder(Component.literal("调整位置（进入游戏拖动）"),
                        button -> minecraft.gui.setScreen(new HudEditorScreen(this)))
                .bounds(width / 2 - 110, 148, 220, 20)
                .build());

        addRenderableWidget(Button.builder(Component.literal("返回"),
                        button -> minecraft.gui.setScreen(parent))
                .bounds(width / 2 - 60, height - 32, 120, 20)
                .build());
    }

    /** 一行开关按钮：点击切换，并立刻写回配置文件 */
    private void addToggle(String label, int x, int y, int buttonWidth,
                           BooleanSupplier get, Consumer<Boolean> set) {
        Button button = Button.builder(Component.literal(toggleLabel(label, get.getAsBoolean())), btn -> {
            boolean value = !get.getAsBoolean();
            set.accept(value);
            btn.setMessage(Component.literal(toggleLabel(label, value)));
            PvpHud.save();
        }).bounds(x, y, buttonWidth, 20).build();
        addRenderableWidget(button);
    }

    private static String toggleLabel(String label, boolean on) {
        return label + "：" + (on ? "开" : "关");
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xC0101010);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);

        int centerX = width / 2;
        graphics.centeredText(font, title, centerX, 18, 0xFFFFFF);
        graphics.centeredText(font, "客户端版本 " + Platform.modVersion()
                + " · 反作弊核心 " + (ClientRuntime.nativeCore() ? "原生" : "纯 Java")
                + " · " + Platform.loaderName(), centerX, 32, 0xA0A0A0);
        graphics.centeredText(font,
                "位置与大小在「调整位置」里拖动 / 滚轮调整，ESC 保存返回；计分板数字固定隐藏",
                centerX, height - 48, 0x808080);
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }
}
