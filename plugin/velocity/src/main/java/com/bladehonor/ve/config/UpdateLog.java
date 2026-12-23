package com.bladehonor.ve.config;

import com.bladehonor.ve.VelocityEssentials;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 客户端主菜单右侧的「更新日志」。
 *
 * <p>内容存在 {@code plugins/VelocityEssentials/update-log.txt}，一行一条，从上到下显示，
 * 支持 {@code &} 颜色代码（代理下发前会转成 §）。改日志直接改这个 txt，重进游戏即可看到。
 */
public final class UpdateLog {

    private static final String FILE_NAME = "update-log.txt";

    /** 首次生成时的默认内容（之后以 txt 里的为准） */
    private static final String DEFAULT_TEXT = """
&b[2026-11-06]
&c【反作弊】
  &c【修复】封禁设备改为静默进入黑屋匹配，不再无限踢出
  &c【修复】解封后自动清除残留 HWID 记录
&b[2026-11-05]
&c【聊天频道】
  &c【修复】修复 /chat 命令切换频道后消息重复发送的问题
&c【竞技场】
  &7【优化】优化重锤烟花模式并增加冷却限制
  &c【修复】修复了由于适配基岩版导致的游戏异常问题
  &c【修复】修复了部分模式无法匹配的问题
&c【基岩版】
  &c【修复】修复部分基岩互通版玩家因电脑环境问题无法正确加载客户端资源的问题
  &c【修复】修复了手机版虚拟准星在部分设备上偏移的问题
""";

    private final VelocityEssentials plugin;
    private volatile String text = "";

    public UpdateLog(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 启动时确保文件存在并读取内容 */
    public void load() {
        Path file = plugin.getDataDirectory().resolve(FILE_NAME);
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, DEFAULT_TEXT, StandardCharsets.UTF_8);
                plugin.getLogger().info("已生成更新日志模板：{}", file);
            }
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            plugin.getLogger().warn("读取更新日志失败：{}", e.getMessage());
            text = DEFAULT_TEXT;
        }
    }

    /** 当前更新日志全文（可能为空） */
    public String text() {
        return text == null ? "" : text;
    }
}
