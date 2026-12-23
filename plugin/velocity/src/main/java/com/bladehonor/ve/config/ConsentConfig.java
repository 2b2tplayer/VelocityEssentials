package com.bladehonor.ve.config;

import com.bladehonor.ve.VelocityEssentials;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 设备信息收集确认弹窗的文案，单独放在 {@code consent.yml} 里。
 *
 * <p>之所以从 config.yml 里挪出来：那段多行文案在几百行的配置里很难找，
 * 运营改弹窗文字还得翻半天。这个文件只有两项 —— 标题与正文。
 *
 * <p>{@code title} 与 {@code message} 都支持 {@code &} 颜色代码，
 * {@code message} 用 YAML 的 {@code |-} 块写法即可保留换行，客户端逐行绘制。
 */
public final class ConsentConfig {

    private static final String FILE_NAME = "consent.yml";

    private static final String DEFAULT_FILE = """
            # 设备信息收集确认弹窗（在玩家进入大厅并移动后弹出一次）
            # 支持 & 颜色代码：&b 青色 / &e 黄色 / &f 白色 / &7 灰色 / &l 粗体
            # message 用 |- 写法保留换行，客户端会逐行显示

            title: "&b&l设备信息收集确认"

            message: |-
              &f为保障服务器安全，需要收集你的设备信息用于生成设备码。
              &7仅用于封禁与解封判定，不作任何其他用途。
              &7有效期仅限本次游戏会话，退出游戏即失效。
            """;

    private final VelocityEssentials plugin;

    private String title = "设备信息收集确认";
    private String message = "为保障服务器安全，需要收集你的设备信息生成设备码。";

    public ConsentConfig(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    public void load() {
        Path file = plugin.getDataDirectory().resolve(FILE_NAME);
        try {
            if (Files.notExists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, DEFAULT_FILE, StandardCharsets.UTF_8);
            }
            Object root = new Yaml().load(ConfigMerger.readUtf8(file));
            if (root instanceof Map<?, ?> map) {
                Object rawTitle = map.get("title");
                if (rawTitle != null && !rawTitle.toString().isBlank()) {
                    title = rawTitle.toString();
                }
                Object rawMessage = map.get("message");
                if (rawMessage != null && !rawMessage.toString().isBlank()) {
                    message = rawMessage.toString().strip();
                }
            }
            plugin.getLogger().info("弹窗文案已从 {} 载入", FILE_NAME);
        } catch (IOException e) {
            plugin.getLogger().warn("读取 {} 失败，使用内置文案：{}", FILE_NAME, e.getMessage());
        }
    }

    public String getTitle() {
        return title;
    }

    public String getMessage() {
        return message;
    }
}
