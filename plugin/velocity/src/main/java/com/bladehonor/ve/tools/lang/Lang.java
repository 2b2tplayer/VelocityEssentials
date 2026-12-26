package com.bladehonor.ve.tools.lang;

import com.velocitypowered.api.command.CommandSource;
import com.bladehonor.ve.config.VEConfig;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.Map;

/**
 * 工具箱文案：直接读取 VelocityEssentials 的主语言文件（messages_&lt;lang&gt;.yml）。
 *
 * <p>工具箱 key 已扁平化合并进主语言文件，例如 {@code common.prefix}、{@code plugin.title}。
 * 主插件重载语言后这里自动生效，不再维护独立的 {@code lang/} 目录。
 *
 * <p>主题色：强调 {@code #FF6600}，正文 {@code #CCFFFF}。1.16+ 客户端能显示 RGB。</p>
 */
public final class Lang {

    public static final TextColor ACCENT = TextColor.color(0xFF6600);
    public static final TextColor COMMAND = TextColor.color(0xFFB366);
    public static final TextColor BODY = TextColor.color(0xCCFFFF);
    public static final TextColor ERROR = TextColor.color(0xFF5555);

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private final VEConfig config;

    public Lang(VEConfig config) {
        this.config = config;
    }

    public Component prefix() {
        return render(config.getMessage("common.prefix"), new TagResolver[0]);
    }

    public Component get(String key, TagResolver... resolvers) {
        return render(config.getMessage(key), resolvers);
    }

    private static Component render(String template, TagResolver... resolvers) {
        try {
            return MINI.deserialize(template, TagResolver.resolver(resolvers));
        } catch (RuntimeException exception) {
            return Component.text(template, BODY);
        }
    }

    public String plain(String key, TagResolver... resolvers) {
        return PLAIN.serialize(get(key, resolvers));
    }

    public void send(CommandSource source, String key, TagResolver... resolvers) {
        source.sendMessage(prefix().append(render(config.getMessage(key), resolvers)));
    }

    public void send(CommandSource source, Component message) {
        source.sendMessage(prefix().append(message));
    }

    public static TagResolver ph(String name, Object value) {
        return Placeholder.unparsed(name, String.valueOf(value));
    }

    public static TagResolver[] placeholders(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return new TagResolver[0];
        }
        TagResolver[] resolvers = new TagResolver[values.size()];
        int index = 0;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            resolvers[index++] = ph(entry.getKey(), entry.getValue());
        }
        return resolvers;
    }
}
