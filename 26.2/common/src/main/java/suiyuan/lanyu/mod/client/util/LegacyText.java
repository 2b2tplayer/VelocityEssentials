package suiyuan.lanyu.mod.client.util;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * 把带 {@code §} 或 {@code &} 颜色代码的文本解析成保留各自样式的 Component
 * （跑马灯 / 弹窗 / 暂停菜单更新日志共用）。
 */
public final class LegacyText {

    private LegacyText() {
    }

    public static Component parse(String text) {
        if (text == null || text.isEmpty()) {
            return Component.empty();
        }
        MutableComponent result = Component.empty();
        StringBuilder buffer = new StringBuilder();
        ChatFormatting color = null;
        boolean bold = false;
        boolean italic = false;
        boolean underline = false;
        boolean strikethrough = false;
        boolean obfuscated = false;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            // 两种前缀都认：代理下发的是 §，配置文件里手写的一般是 &
            if ((c != '§' && c != '&') || i + 1 >= text.length()) {
                buffer.append(c);
                continue;
            }
            ChatFormatting format = ChatFormatting.getByCode(text.charAt(i + 1));
            if (format == null) {
                buffer.append(c);
                continue;
            }
            i++;
            if (!buffer.isEmpty()) {
                result.append(styled(buffer.toString(), color, bold, italic, underline, strikethrough, obfuscated));
                buffer.setLength(0);
            }
            if (format.ordinal() <= ChatFormatting.WHITE.ordinal()) {
                color = format;
                bold = italic = underline = strikethrough = obfuscated = false;
            } else {
                switch (format) {
                    case BOLD -> bold = true;
                    case ITALIC -> italic = true;
                    case UNDERLINE -> underline = true;
                    case STRIKETHROUGH -> strikethrough = true;
                    case OBFUSCATED -> obfuscated = true;
                    default -> {
                        color = null;
                        bold = italic = underline = strikethrough = obfuscated = false;
                    }
                }
            }
        }
        if (!buffer.isEmpty()) {
            result.append(styled(buffer.toString(), color, bold, italic, underline, strikethrough, obfuscated));
        }
        return result;
    }

    private static MutableComponent styled(String text, ChatFormatting color, boolean bold, boolean italic,
                                           boolean underline, boolean strikethrough, boolean obfuscated) {
        MutableComponent part = Component.literal(text);
        if (color != null) {
            part = part.withStyle(color);
        }
        if (bold) part = part.withStyle(ChatFormatting.BOLD);
        if (italic) part = part.withStyle(ChatFormatting.ITALIC);
        if (underline) part = part.withStyle(ChatFormatting.UNDERLINE);
        if (strikethrough) part = part.withStyle(ChatFormatting.STRIKETHROUGH);
        if (obfuscated) part = part.withStyle(ChatFormatting.OBFUSCATED);
        return part;
    }
}
