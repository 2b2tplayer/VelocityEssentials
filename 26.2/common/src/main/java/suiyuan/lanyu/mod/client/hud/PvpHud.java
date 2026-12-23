package suiyuan.lanyu.mod.client.hud;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;
import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.client.ClientWindow;
import suiyuan.lanyu.mod.platform.Platform;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * PvP 信息 HUD：键位（含下方 CPS 条）、FPS、自动疾跑，各自是独立方块。
 *
 * <p>三块各自有独立的位置和缩放，可以在「客户端设置 → 调整位置」里进入游戏，
 * 直接拖动 / 滚轮缩放每一块，按 ESC 回到设置界面并保存。
 * 配置保存在 {@code lanyu/config/lanyuservermods-hud.json}，自动疾跑也可以按 I 键切换。
 */
public final class PvpHud {

    /** 单个按键方块边长 */
    private static final int KEY = 12;
    /** 按键之间的间距 */
    private static final int GAP = 2;
    /** A / S / D 一排的总宽度（空格与 CPS 条都按这个宽度对齐） */
    private static final int KEY_ROW_WIDTH = KEY * 3 + GAP * 2;
    /** CPS 条高度：与按键方块同高，数字才能按同样的规则垂直居中 */
    private static final int CPS_HEIGHT = KEY;
    /** 键位块高度：三排按键 + 两个间距 + CPS 条 */
    private static final int KEY_BLOCK_HEIGHT = KEY * 3 + GAP * 2 + GAP + CPS_HEIGHT;
    /** 文字块背景板的内边距 */
    private static final int PAD = 3;

    /** 模块编号，供编辑器命中与移动使用 */
    public static final int BOX_KEYS = 0;
    public static final int BOX_FPS = 1;
    public static final int BOX_SPRINT = 2;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static Settings settings;
    private static boolean loaded;

    /** 左右键上一次采样时的按下状态（用来识别"按下"这个瞬间） */
    private static boolean lastLeft;
    private static boolean lastRight;
    private static final Deque<Long> LEFT_CLICKS = new ArrayDeque<>();
    private static final Deque<Long> RIGHT_CLICKS = new ArrayDeque<>();
    private static int leftCps;
    private static int rightCps;

    /** I 键上一次的状态，用于防抖 */
    private static boolean iKeyDown;

    private PvpHud() {
    }

    // ------------------------------------------------------------------
    // 配置
    // ------------------------------------------------------------------

    /** 单个模块的位置（屏幕像素）与缩放 */
    public static final class Block {
        public float x = 4.0F;
        public float y = 60.0F;
        public float scale = 1.0F;

        public Block() {
        }
    }

    /** HUD 开关与各模块位置（字段名即 JSON 键名） */
    public static final class Settings {
        /** 键位显示：WASD + 空格 + 下方 CPS 条，共用一个开关 */
        public boolean keyDisplay = true;
        public boolean fps = true;
        public boolean autoSprint = false;
        /** 计分板背景透明：打开后侧边栏不再画半透明黑底 */
        public boolean clearScoreboard = false;
        /** 所有 HUD 背景的不透明度（百分比 0-100） */
        public int backgroundOpacity = 50;

        public Block keysBox = new Block();
        public Block fpsBox = new Block();
        public Block sprintBox = new Block();

        Settings() {
            keysBox.x = 4.0F;
            keysBox.y = 60.0F;
            fpsBox.x = 50.0F;
            fpsBox.y = 75.0F;
            sprintBox.x = 50.0F;
            sprintBox.y = 90.0F;
        }
    }

    public static Settings settings() {
        if (!loaded) {
            loaded = true;
            settings = load();
        }
        return settings;
    }

    private static Path file() {
        return Platform.gameDir().resolve("lanyu").resolve("config").resolve("lanyuservermods-hud.json");
    }

    private static Settings load() {
        Settings fallback = new Settings();
        try {
            Path path = file();
            if (!Files.exists(path)) {
                return fallback;
            }
            Settings read = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), Settings.class);
            return read == null ? fallback : normalize(read);
        } catch (Throwable t) {
            LanyuMod.LOGGER.warn("读取 HUD 配置失败，使用默认值：{}", t.toString());
            return fallback;
        }
    }

    /** 补齐缺失字段（老配置或手改出错时也能正常用） */
    private static Settings normalize(Settings s) {
        if (s.keysBox == null) {
            s.keysBox = new Block();
        }
        if (s.fpsBox == null) {
            s.fpsBox = new Block();
        }
        if (s.sprintBox == null) {
            s.sprintBox = new Block();
        }
        for (Block block : new Block[]{s.keysBox, s.fpsBox, s.sprintBox}) {
            if (block.scale < 0.4F || block.scale > 4.0F) {
                block.scale = 1.0F;
            }
            block.x = Math.max(0.0F, block.x);
            block.y = Math.max(0.0F, block.y);
        }
        if (s.backgroundOpacity < 0 || s.backgroundOpacity > 100) {
            s.backgroundOpacity = 50;
        }
        return s;
    }

    /** 把当前开关与位置写回磁盘（设置界面与编辑器退出时调用） */
    public static void save() {
        try {
            Path path = file();
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(settings()), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            LanyuMod.LOGGER.warn("保存 HUD 配置失败：{}", t.toString());
        }
    }

    // ------------------------------------------------------------------
    // 每 tick：I 键切换自动疾跑 + 自动疾跑本身
    // ------------------------------------------------------------------

    public static void tick(Minecraft client) {
        Settings s = settings();
        long handle = ClientWindow.glfwHandle();

        // 只有没打开任何界面时才响应 I 键，避免在聊天栏里打字母 i 被吃掉
        if (handle != 0L && client.gui.screen() == null) {
            boolean down = GLFW.glfwGetKey(handle, GLFW.GLFW_KEY_I) == GLFW.GLFW_PRESS;
            if (down && !iKeyDown) {
                s.autoSprint = !s.autoSprint;
                save();
                if (client.player != null) {
                    client.player.sendOverlayMessage(
                            Component.literal("自动疾跑：" + (s.autoSprint ? "开启" : "关闭")));
                }
            }
            iKeyDown = down;
        } else if (handle == 0L) {
            iKeyDown = false;
        }

        if (!s.autoSprint) {
            return;
        }
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        // 按住前进键时持续保持疾跑；下潜（Shift）时不强制疾跑
        if (client.options.keyUp.isDown() && !player.isShiftKeyDown()) {
            player.setSprinting(true);
        }
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    /** 加载器 HUD 钩子：正常显示在游戏里 */
    public static void render(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null) {
            return;
        }
        long handle = ClientWindow.glfwHandle();
        // 开着界面时不采样，免得点菜单也被算成攻击次数
        if (handle != 0L && client.gui.screen() == null) {
            sample(handle);
        }
        renderPreview(graphics);
    }

    /** 只绘制不采样：游戏 HUD 与位置编辑器共用 */
    public static void renderPreview(GuiGraphicsExtractor graphics) {
        Minecraft client = Minecraft.getInstance();
        if (settings().keyDisplay) {
            Block box = settings().keysBox;
            drawScaled(graphics, box, () -> drawKeys(graphics, client));
        }
        if (settings().fps) {
            Block box = settings().fpsBox;
            String text = fpsText(client);
            drawScaled(graphics, box, () -> {
                backdrop(graphics, client.font.width(text), 9);
                graphics.text(client.font, text, 0, 0, 0xFF55FF55, true);
            });
        }
        if (settings().autoSprint) {
            Block box = settings().sprintBox;
            String text = sprintText();
            drawScaled(graphics, box, () -> {
                backdrop(graphics, client.font.width(text), 9);
                graphics.text(client.font, text, 0, 0, 0xFF55FFFF, true);
            });
        }
    }

    /** 全局背景不透明度（0-100 → ARGB 的 alpha 字节） */
    private static int backgroundAlpha() {
        int percent = Math.min(100, Math.max(0, settings().backgroundOpacity));
        return (int) (percent / 100.0F * 255.0F);
    }

    /** 按模块位置和缩放画内容（try/finally 保证矩阵一定还原，避免后续原版 HUD 错位） */
    private static void drawScaled(GuiGraphicsExtractor graphics, Block box, Runnable content) {
        var pose = graphics.pose();
        pose.pushMatrix();
        try {
            pose.translate(box.x, box.y);
            pose.scale(box.scale, box.scale);
            content.run();
        } finally {
            pose.popMatrix();
        }
    }

    /** 文字块自己的半透明底板（透明度全局面板可调） */
    private static void backdrop(GuiGraphicsExtractor graphics, int width, int height) {
        graphics.fill(-PAD, -PAD, width + PAD, height + PAD, backgroundAlpha() << 24);
    }

    private static String fpsText(Minecraft client) {
        return "FPS " + client.getFps();
    }

    private static String sprintText() {
        return "自动疾跑(I)";
    }

    /**
     * 标准键位布局：W 单独一排居中，A S D 一排，空格在最下面一排，
     * CPS 条紧贴空格下方、与整块同宽（与键位显示共用一个开关）。
     */
    private static void drawKeys(GuiGraphicsExtractor graphics, Minecraft client) {
        KeyMapping up = client.options.keyUp;
        KeyMapping left = client.options.keyLeft;
        KeyMapping down = client.options.keyDown;
        KeyMapping right = client.options.keyRight;
        KeyMapping jump = client.options.keyJump;

        int row2 = KEY + GAP;
        int row3 = row2 + KEY + GAP;

        keyCap(graphics, client, (KEY_ROW_WIDTH - KEY) / 2, 0, KEY, "W", up.isDown());
        keyCap(graphics, client, 0, row2, KEY, "A", left.isDown());
        keyCap(graphics, client, KEY + GAP, row2, KEY, "S", down.isDown());
        keyCap(graphics, client, (KEY + GAP) * 2, row2, KEY, "D", right.isDown());
        keyCap(graphics, client, 0, row3, KEY_ROW_WIDTH, "空格", jump.isDown());
        drawCpsBar(graphics, client, row3 + KEY + GAP);
    }

    /** CPS 条：宽度与键位块一致，左键次数 / 竖线 / 右键次数三段居中 */
    private static void drawCpsBar(GuiGraphicsExtractor graphics, Minecraft client, int y) {
        graphics.fill(0, y, KEY_ROW_WIDTH, y + CPS_HEIGHT, backgroundAlpha() << 24);
        // 数字按 8px 字高在条内垂直居中（与按键文字同一套算法，避免贴着底边）
        int textY = y + (CPS_HEIGHT - 8) / 2;
        int color = 0xFFFFFFFF;
        graphics.centeredText(client.font, String.valueOf(leftCps),
                KEY_ROW_WIDTH / 4, textY, color);
        graphics.centeredText(client.font, "|", KEY_ROW_WIDTH / 2, textY, 0xFFAAAAAA);
        graphics.centeredText(client.font, String.valueOf(rightCps),
                KEY_ROW_WIDTH * 3 / 4, textY, color);
    }

    private static void keyCap(GuiGraphicsExtractor graphics, Minecraft client, int x, int y,
                               int width, String label, boolean pressed) {
        int alpha = backgroundAlpha();
        // 未按下时与 FPS / 疾跑等文字块用同一个纯黑底，保证所有 HUD 背景一致；
        // 按下时用绿色高亮，两者都跟随全局透明度
        int color = pressed
                ? ((alpha << 24) | 0x3DDC84)
                : (alpha << 24);
        graphics.fill(x, y, x + width, y + KEY, color);
        graphics.centeredText(client.font, label, x + width / 2, y + (KEY - 8) / 2,
                pressed ? 0xFF101010 : 0xFFDDDDDD);
    }

    // ------------------------------------------------------------------
    // 位置编辑（由 HudEditorScreen 调用）
    // ------------------------------------------------------------------

    /** 模块未缩放时的内容宽高；关闭的模块也返回尺寸，方便编辑时命中 */
    public static int[] size(Minecraft client, int box) {
        return switch (box) {
            case BOX_KEYS -> new int[]{KEY_ROW_WIDTH, KEY_BLOCK_HEIGHT};
            case BOX_FPS -> new int[]{client.font.width(fpsText(client)), 9};
            default -> new int[]{client.font.width(sprintText()), 9};
        };
    }

    /** 模块在屏幕上的实际矩形：x, y, 宽, 高 */
    public static int[] bounds(Minecraft client, int box) {
        Block block = block(box);
        int[] size = size(client, box);
        float scale = block.scale <= 0 ? 1.0F : block.scale;
        return new int[]{Math.round(block.x), Math.round(block.y),
                Math.round(size[0] * scale), Math.round(size[1] * scale)};
    }

    /** 命中测试：返回模块编号，没命中返回 -1 */
    public static int hitTest(Minecraft client, double mouseX, double mouseY) {
        for (int box = BOX_KEYS; box <= BOX_SPRINT; box++) {
            int[] r = bounds(client, box);
            // 文字块带底板，命中范围稍微外扩一点，方便抓取
            int grow = box == BOX_KEYS ? 4 : PAD + 2;
            if (mouseX >= r[0] - grow && mouseX <= r[0] + r[2] + grow
                    && mouseY >= r[1] - grow && mouseY <= r[1] + r[3] + grow) {
                return box;
            }
        }
        return -1;
    }

    /** 移动某个模块（参数是未缩放的左上角坐标） */
    public static void move(int box, float x, float y) {
        Block block = block(box);
        block.x = Math.max(0.0F, x);
        block.y = Math.max(0.0F, y);
    }

    /** 滚轮缩放某个模块 */
    public static void scale(int box, double delta) {
        Block block = block(box);
        float next = (float) (block.scale + delta * 0.1);
        block.scale = Math.min(4.0F, Math.max(0.4F, next));
    }

    public static float scaleOf(int box) {
        return block(box).scale;
    }

    /** 模块当前位置与缩放：{x, y, scale} */
    public static float[] positionOf(int box) {
        Block block = block(box);
        return new float[]{block.x, block.y, block.scale};
    }

    /** 直接设置模块位置与缩放（编辑器拖四角时用） */
    public static void setBox(int box, float x, float y, float scale) {
        Block block = block(box);
        block.x = Math.max(0.0F, x);
        block.y = Math.max(0.0F, y);
        block.scale = Math.min(4.0F, Math.max(0.4F, scale));
    }

    private static Block block(int box) {
        Settings s = settings();
        return switch (box) {
            case BOX_KEYS -> s.keysBox;
            case BOX_FPS -> s.fpsBox;
            default -> s.sprintBox;
        };
    }

    // ------------------------------------------------------------------
    // CPS 采样（每帧一次，比 20Hz 的 tick 精确得多）
    // ------------------------------------------------------------------

    private static void sample(long handle) {
        long now = Util.getMillis();
        boolean left = GLFW.glfwGetMouseButton(handle, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        boolean right = GLFW.glfwGetMouseButton(handle, GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
        if (left && !lastLeft) {
            LEFT_CLICKS.addLast(now);
        }
        if (right && !lastRight) {
            RIGHT_CLICKS.addLast(now);
        }
        lastLeft = left;
        lastRight = right;
        leftCps = trim(LEFT_CLICKS, now);
        rightCps = trim(RIGHT_CLICKS, now);
    }

    /** 丢掉 1 秒以前的点击，剩下的数量就是每秒点击数 */
    private static int trim(Deque<Long> clicks, long now) {
        while (!clicks.isEmpty() && now - clicks.peekFirst() >= 1000L) {
            clicks.pollFirst();
        }
        return clicks.size();
    }
}
