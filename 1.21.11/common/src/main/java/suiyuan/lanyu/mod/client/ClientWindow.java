package suiyuan.lanyu.mod.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWImage;
import org.lwjgl.system.MemoryUtil;
import suiyuan.lanyu.mod.LanyuMod;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 游戏窗口（Windows 标题栏 + 任务栏）的图标和标题。
 *
 * <p>标题固定是「澜屿」，收到代理下发的 {@link suiyuan.lanyu.mod.net.TitlePayload} 后
 * 变成「澜屿-<内容>」；内容为空则仍是「澜屿」。
 */
public final class ClientWindow {

    private static final String BASE_TITLE = "澜屿";
    /** 打进 jar 的窗口图标尺寸（由 icon_64x64.ico 转出） */
    private static final int[] ICON_SIZES = {16, 32, 64};

    private static volatile String content = "";
    private static boolean iconApplied;
    private static long windowHandle;
    private static String appliedTitle;
    /** glfwGetWindowTitle（LWJGL 3.4+ 才有），用反射探测，没有就走定时兜底 */
    private static Method titleGetter;
    private static boolean titleGetterChecked;
    private static int titleTicks;

    private ClientWindow() {
    }

    /** GLFW 窗口句柄（0 = 还没取到），供 HUD 轮询按键 / 鼠标状态 */
    public static long glfwHandle() {
        return windowHandle;
    }

    /** 代理下发的标题内容（空串 = 只显示「澜屿」） */
    public static void setContent(String text) {
        content = text == null ? "" : text.trim();
        // 内容变了立刻更新标题，不等 tick 兜底
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.getWindow() != null) {
            applyTitle(client.getWindow());
        }
    }

    /**
     * 立刻把窗口标题改回澜屿。
     *
     * <p>原版 / NeoForge 打开任何界面都会把标题重置成 "Minecraft..."，
     * 必须在界面打开的同一帧内 call 这个方法才不会让标题栏闪一下。
     */
    public static void fixTitleNow(Minecraft client) {
        Window window = client.getWindow();
        if (window != null) {
            if (windowHandle == 0L) {
                windowHandle = handle(window);
            }
            if (!iconApplied) {
                iconApplied = applyIcon(window);
            }
            applyTitle(window);
        }
    }

    /** 每 tick 只负责图标（只应用一次）；标题改由界面打开事件触发，避免每 tick 重设 */
    public static void tick(Minecraft client) {
        Window window = client.getWindow();
        if (window == null) {
            return;
        }
        if (windowHandle == 0L) {
            windowHandle = handle(window);
        }
        if (!iconApplied) {
            iconApplied = applyIcon(window);
        }
        // 标题不再每 tick 重设：界面打开事件里 fixTitleNow 会立即修正，
        // setContent 会在内容变化时立即修正，两处都没覆盖到才会真的闪
    }

    private static String title() {
        String value = content;
        return value.isEmpty() ? BASE_TITLE : BASE_TITLE + "-" + value;
    }

    private static void applyTitle(Window window) {
        String value = title();
        // 原版与 NeoForge 每切换一次界面都会把窗口标题改回
        // 「Minecraft NeoForge* 1.21.11 - 多人游戏」这类文本，
        // 所以不能只在内容变化时设置，必须持续和真实标题比对。
        String actual = currentTitle();
        if (actual != null) {
            if (value.equals(actual)) {
                appliedTitle = value;
            } else {
                window.setTitle(value);
                appliedTitle = value;
            }
            return;
        }
        // 读不到真实标题（旧版 LWJGL 没有 glfwGetWindowTitle）：每 0.5 秒兜底重设一次
        if (value.equals(appliedTitle) && (++titleTicks % 10) != 0) {
            return;
        }
        window.setTitle(value);
        appliedTitle = value;
    }

    /** 读窗口当前真实标题；拿不到时返回 null，由调用方走定时兜底 */
    private static String currentTitle() {
        long handle = windowHandle;
        if (handle == 0L) {
            return null;
        }
        if (!titleGetterChecked) {
            titleGetterChecked = true;
            try {
                titleGetter = GLFW.class.getMethod("glfwGetWindowTitle", long.class);
            } catch (Throwable ignored) {
                // LWJGL 3.3.3 及更早版本没有这个接口
            }
        }
        if (titleGetter == null) {
            return null;
        }
        try {
            return (String) titleGetter.invoke(null, handle);
        } catch (Throwable t) {
            titleGetter = null;
            return null;
        }
    }

    /** 返回 true 表示不用再尝试（成功或资源缺失） */
    private static boolean applyIcon(Window window) {
        long handle = handle(window);
        if (handle == 0L) {
            return false;
        }

        GLFWImage.Buffer images = GLFWImage.malloc(ICON_SIZES.length);
        List<ByteBuffer> buffers = new ArrayList<>();
        int count = 0;
        try {
            for (int size : ICON_SIZES) {
                InputStream in = ClientWindow.class.getResourceAsStream(
                        "/assets/velocityessentials/icon_window_" + size + ".png");
                if (in == null) {
                    continue;
                }
                try (in) {
                    NativeImage image = NativeImage.read(in);
                    ByteBuffer pixels = MemoryUtil.memAlloc(image.getWidth() * image.getHeight() * 4);
                    pixels.asIntBuffer().put(image.getPixelsABGR());
                    buffers.add(pixels);
                    images.position(count);
                    images.width(image.getWidth());
                    images.height(image.getHeight());
                    images.pixels(pixels);
                    image.close();
                    count++;
                }
            }
            if (count == 0) {
                LanyuMod.LOGGER.warn("未找到窗口图标资源，跳过设置");
                return true;
            }
            GLFW.glfwSetWindowIcon(handle, images);
            return true;
        } catch (Throwable t) {
            LanyuMod.LOGGER.warn("设置窗口图标失败：{}", t.toString());
            return false;
        } finally {
            images.free();
            for (ByteBuffer buffer : buffers) {
                MemoryUtil.memFree(buffer);
            }
        }
    }

    /** 取 GLFW 窗口句柄：NeoForge 有 handle() 方法，原版只有 handle 字段 */
    private static long handle(Window window) {
        try {
            Method method = Window.class.getDeclaredMethod("handle");
            method.setAccessible(true);
            return (long) method.invoke(window);
        } catch (NoSuchMethodException ignored) {
            // 原版/ Fabric 没有这个方法，退回去读字段
        } catch (Throwable t) {
            return 0L;
        }
        try {
            Field field = Window.class.getDeclaredField("handle");
            field.setAccessible(true);
            return field.getLong(window);
        } catch (Throwable t) {
            return 0L;
        }
    }
}

