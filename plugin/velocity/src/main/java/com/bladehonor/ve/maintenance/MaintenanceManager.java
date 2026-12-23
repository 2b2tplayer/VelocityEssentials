package com.bladehonor.ve.maintenance;

import com.bladehonor.ve.VelocityEssentials;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 维护模式：开关 + 白名单。
 *
 * <p>开启后：
 * <ul>
 *   <li>服务器列表的 MOTD 换成配置里预设的维护文案与图标（由 {@code MotdListener} 处理）；</li>
 *   <li>只有白名单上的玩家能登录，其它人在 {@code LoginEvent} 阶段就被拦下。</li>
 * </ul>
 *
 * <p><b>状态与白名单持久化到 {@code plugins/VelocityEssentials/maintenance.yml}</b>，不用重启、
 * 也不受 {@code /pp reload}（只重载 config.yml）影响。首次启动该文件不存在时，
 * 用 config.yml 的 {@code maintenance.enabled} / {@code maintenance.whitelist} 作为初始值。
 *
 * <p>白名单按<b>玩家名</b>记录（大小写不敏感）—— 管理员在小黑屋/控制台直接敲名字就能加，
 * 不需要先拿到 UUID。玩家改名后需要重新添加。
 */
public class MaintenanceManager {

    private final VelocityEssentials plugin;
    private final Path file;

    private volatile boolean enabled;
    /** 白名单，保留玩家原始写法，匹配时忽略大小写 */
    private final List<String> whitelist = new ArrayList<>();

    public MaintenanceManager(VelocityEssentials plugin) {
        this.plugin = plugin;
        this.file = plugin.getDataDirectory().resolve("maintenance.yml");
    }

    /** 读取状态文件；文件不存在时用 config 里的初始值并立即落盘 */
    public void load() {
        whitelist.clear();
        if (Files.isRegularFile(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                Object raw = new Yaml().load(reader);
                if (raw instanceof Map<?, ?> map) {
                    enabled = Boolean.TRUE.equals(map.get("enabled"));
                    if (map.get("players") instanceof List<?> list) {
                        for (Object item : list) {
                            if (item instanceof String s && !s.isBlank()) {
                                whitelist.add(s.trim());
                            }
                        }
                    }
                }
                plugin.getLogger().info("维护模式：{}（白名单 {} 人）",
                        enabled ? "已开启" : "关闭", whitelist.size());
                return;
            } catch (IOException | RuntimeException e) {
                plugin.getLogger().warn("读取 maintenance.yml 失败，按关闭处理：{}", e.toString());
                enabled = false;
                return;
            }
        }
        // 首次启动：以 config.yml 为初始值
        enabled = plugin.getConfig().isMaintenanceEnabledOnStart();
        for (String name : plugin.getConfig().getMaintenanceWhitelist()) {
            if (name != null && !name.isBlank()) {
                whitelist.add(name.trim());
            }
        }
        save();
        plugin.getLogger().info("维护模式：{}（白名单 {} 人，已生成 maintenance.yml）",
                enabled ? "已开启" : "关闭", whitelist.size());
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean value) {
        this.enabled = value;
        save();
    }

    /** 白名单（原始写法） */
    public List<String> names() {
        return new ArrayList<>(whitelist);
    }

    public boolean isWhitelisted(String username) {
        if (username == null) {
            return false;
        }
        for (String name : whitelist) {
            if (name.equalsIgnoreCase(username)) {
                return true;
            }
        }
        return false;
    }

    /** @return false 表示这个名字已经在白名单里 */
    public boolean add(String username) {
        String name = username.trim();
        if (name.isEmpty() || isWhitelisted(name)) {
            return false;
        }
        whitelist.add(name);
        save();
        return true;
    }

    /** @return false 表示这个名字本来就不在白名单里 */
    public boolean remove(String username) {
        String name = username.trim();
        boolean removed = whitelist.removeIf(n -> n.equalsIgnoreCase(name));
        if (removed) {
            save();
        }
        return removed;
    }

    private void save() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", enabled);
        data.put("players", new ArrayList<>(whitelist));
        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                writer.write("# VelocityEssentials 维护模式状态（由 /maintenance 命令维护，一般不用手改）\n");
                new Yaml().dump(data, writer);
            }
        } catch (IOException e) {
            plugin.getLogger().warn("保存 maintenance.yml 失败：{}", e.getMessage());
        }
    }
}
