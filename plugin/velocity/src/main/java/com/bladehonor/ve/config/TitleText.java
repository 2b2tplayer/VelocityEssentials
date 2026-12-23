package com.bladehonor.ve.config;

import com.bladehonor.ve.VelocityEssentials;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 客户端窗口标题栏的随机内容。
 *
 * <p>文件是 {@code plugins/VelocityEssentials/title.yml}，格式：
 * <pre>
 * interval: 30          # 每隔多少秒随机换一条
 * texts:
 *   - "生存服"
 *   - "小游戏"
 * </pre>
 * 客户端标题显示为「澜屿-<内容>」；列表为空、文件读不到或没下发时只显示「澜屿」。
 * Windows 标题栏不渲染颜色代码，读取时会把 {@code §} 颜色码去掉。
 */
public final class TitleText {

    private static final String FILE_NAME = "title.yml";
    private static final int DEFAULT_INTERVAL = 30;

    /** 首次生成时的默认文件（之后以文件里的为准） */
    private static final String DEFAULT_FILE = """
            # 客户端窗口标题：显示为「澜屿-<内容>」，会每隔 interval 秒从 texts 里随机换一条
            # texts 为空、读取失败或客户端没收到内容时，只显示「澜屿」
            # 窗口标题不支持颜色代码
            interval: 30
            texts: []
            # 例：
            # texts:
            #   - "生存服"
            #   - "小游戏"
            #   - "群组服"

            # 进入大厅后的欢迎 Title / Subtitle（纯代理端实现）
            # 只对 servers.yml 里 hubs 注册的大厅生效；玩家进入大厅并发出第一个移动包后才显示，
            # 停在加载界面不动不会显示。
            # entries 每组包含 title + subtitle，多组之间随机取一组（成对绑定）。
            # 占位符：%player% 玩家名，%time% 当前时间段，%say% 对应时间段文案（未配置则为空）
            # 时间段：凌晨 00-05 / 早上 05-11 / 中午 11-14 / 下午 14-18 / 晚上 18-23 / 半夜 23-24
            lobby-entry:
              enabled: true
              fade-in: 10        # 单位 tick（20 tick = 1 秒）
              stay: 60
              fade-out: 20
              entries:
                - title: "&e欢迎 &f%player% &e来到澜屿"
                  subtitle: "&7%time%&f%say%"
                - title: "&b%player%&f，欢迎回来"
                  subtitle: "&7今天也要玩得开心"
              # %say% 的文案，按时间段配置；留空或删除该时间段则输出为空
              say:
                凌晨: ""
                早上: "阳光明媚！"
                中午: ""
                下午: ""
                晚上: ""
                半夜: ""
            """;

    private final VelocityEssentials plugin;
    private volatile List<String> texts = List.of();
    private volatile int intervalSeconds = DEFAULT_INTERVAL;

    public TitleText(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 启动时确保文件存在并读取内容 */
    public void load() {
        Path file = plugin.getDataDirectory().resolve(FILE_NAME);
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, DEFAULT_FILE, StandardCharsets.UTF_8);
                plugin.getLogger().info("已生成窗口标题模板：{}", file);
            }
            Object loaded = new Yaml().load(ConfigMerger.readUtf8(file));
            if (!(loaded instanceof Map<?, ?> map)) {
                texts = List.of();
                return;
            }

            List<String> list = new ArrayList<>();
            Object rawTexts = map.get("texts");
            if (rawTexts instanceof List<?> entries) {
                for (Object entry : entries) {
                    if (entry == null) {
                        continue;
                    }
                    String value = stripSection(entry.toString());
                    if (!value.isEmpty()) {
                        list.add(value);
                    }
                }
            }
            texts = List.copyOf(list);

            int interval = DEFAULT_INTERVAL;
            Object rawInterval = map.get("interval");
            if (rawInterval instanceof Number number) {
                interval = number.intValue();
            } else if (rawInterval != null) {
                try {
                    interval = Integer.parseInt(rawInterval.toString().trim());
                } catch (NumberFormatException ignored) {
                    // 写错就按默认 30 秒
                }
            }
            intervalSeconds = interval < 1 ? DEFAULT_INTERVAL : interval;
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warn("读取窗口标题失败（{}）：{}", file, e.getMessage());
            texts = List.of();
            intervalSeconds = DEFAULT_INTERVAL;
        }
    }

    /** title.yml 里的全部文案（可能为空列表） */
    public List<String> texts() {
        return texts;
    }

    /** 轮换间隔（秒） */
    public int intervalSeconds() {
        return intervalSeconds;
    }

    /** 随机取一条文案；列表为空时返回空字符串 */
    public String pickRandom() {
        List<String> list = texts;
        if (list.isEmpty()) {
            return "";
        }
        return list.get(ThreadLocalRandom.current().nextInt(list.size()));
    }

    /** 窗口标题不渲染颜色代码，把 §x 形式的代码整体去掉 */
    private static String stripSection(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '§' && i + 1 < value.length()) {
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString().trim();
    }
}
