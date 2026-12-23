package com.bladehonor.ve.listener;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.util.Favicon;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

/**
 * 服务器列表 MOTD（原来的 MiniMOTD 功能）。
 *
 * <p>接管 {@link ProxyPingEvent}，把两行描述、图标、人数显示换成配置里的内容：
 * <ul>
 *   <li><b>多条 MOTD</b>：每次 ping 随机选一条（玩家刷新列表就能看到不同文案）；</li>
 *   <li><b>图标</b>：{@code icon: random} 从图标目录随机挑一张，或指定文件名；</li>
 *   <li><b>人数</b>：可覆盖最大人数、可把在线数显示成 {@code ???}、可清空悬停玩家名单；</li>
 *   <li><b>占位符</b>：{@code %online%} {@code %max%} {@code %totalonline%}
 *       {@code %version%} {@code %protocol%} {@code %virtualhost%}。</li>
 * </ul>
 *
 * <p>文本按 <b>MiniMessage</b> 解析（与 MiniMOTD 的配置写法一致），
 * 解析失败时退回 legacy {@code &} 颜色码，保证写错标签也不会让 ping 报错。
 *
 * <p>图标文件按「路径 + 修改时间」缓存，每次 ping 不重复读盘；
 * 目录列表最多 5 秒扫描一次，所以往目录里放新图不用重启。
 */
public class MotdListener {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    /** 图标目录扫描间隔：既能让新图自动生效，又不会每次 ping 都读目录 */
    private static final long ICON_SCAN_INTERVAL_MS = 5_000L;

    private final VelocityEssentials plugin;

    /** 路径 + 修改时间 -> 已解析图标 */
    private final ConcurrentHashMap<String, Favicon> iconCache = new ConcurrentHashMap<>();
    /** 已告警过的目录，避免配置错时每次 ping 刷日志 */
    private final Set<String> warnedFolders = ConcurrentHashMap.newKeySet();

    private volatile List<Path> iconFiles = List.of();
    private volatile long iconScannedAt;

    public MotdListener(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    @Subscribe(order = PostOrder.LATE)
    public void onProxyPing(ProxyPingEvent event) {
        VEConfig cfg = plugin.getConfig();
        // 维护模式下即使 motd.enabled=false 也要接管 —— 维护文案是"公告"，不是装饰
        boolean maintenance = plugin.getMaintenanceManager() != null
                && plugin.getMaintenanceManager().isEnabled();
        boolean maintenanceMotd = maintenance
                && !(cfg.getMaintenanceLine1().isBlank() && cfg.getMaintenanceLine2().isBlank());
        if (!cfg.isMotdEnabled() && !maintenanceMotd) {
            return;
        }
        try {
            ServerPing ping = event.getPing();
            ServerPing.Builder builder = ping.asBuilder();

            int online = ping.getPlayers().map(ServerPing.Players::getOnline)
                    .orElseGet(() -> plugin.getServer().getPlayerCount());
            int max = ping.getPlayers().map(ServerPing.Players::getMax)
                    .orElseGet(() -> plugin.getServer().getConfiguration().getShowMaxPlayers());
            if (cfg.getMotdMaxPlayers() > 0) {
                max = cfg.getMotdMaxPlayers();
            }

            String virtualHost = event.getConnection().getVirtualHost()
                    .map(addr -> addr.getHostString())
                    .orElse("");

            String raw;
            String icon;
            if (maintenanceMotd) {
                raw = cfg.getMaintenanceLine1() + "\n" + cfg.getMaintenanceLine2();
                // 维护图标优先；没单独配就沿用普通 MOTD 的全局图标
                icon = cfg.getMaintenanceIcon().isBlank() ? cfg.getMotdIcon() : cfg.getMaintenanceIcon();
            } else {
                VEConfig.MotdEntry entry = pickEntry(cfg.getMotdEntries());
                raw = entry.line1() + "\n" + entry.line2();
                // 单条图标优先（可写 random / 文件名前缀），留空则用全局 motd.icon
                icon = entry.icon().isBlank() ? cfg.getMotdIcon() : entry.icon();
            }
            raw = applyPlaceholders(raw, online, max, virtualHost, ping.getVersion());
            raw = centerLines(raw, cfg.getMotdCenterWidth());
            builder.description(render(raw));

            if (cfg.isMotdHidePlayerCount()) {
                // 负数在线数会被客户端渲染成 "???"
                builder.onlinePlayers(-1).maximumPlayers(-1);
            } else {
                builder.onlinePlayers(online).maximumPlayers(max);
            }
            if (cfg.isMotdHidePlayerCount() || cfg.isMotdDisablePlayerListHover()) {
                builder.clearSamplePlayers();
            }

            Favicon favicon = pickIcon(icon, cfg.getMotdIconsFolder());
            if (favicon != null) {
                builder.favicon(favicon);
            }

            event.setPing(builder.build());
        } catch (RuntimeException e) {
            // MOTD 出问题绝不能让 ping 挂掉：记一条日志，保留原样
            plugin.getLogger().warn("生成 MOTD 失败，本次沿用原 MOTD：{}", e.toString());
        }
    }

    /** 上一次选中的条目下标：用于避免连续两次出现同一条（纯随机下很容易连中） */
    private volatile int lastIndex = -1;

    /**
     * 等概率随机选一条，但保证与上一次不同。
     *
     * <p>纯随机的 2 条文案会有 50% 概率连续命中同一条，玩家连刷两三次就会觉得
     * "永远只显示这一条"。这里改成"洗牌式不重复"：随机完全可以在 4~5 条时保持，
     * 条数 ≥ 2 时相邻两次必定不同。
     */
    private VEConfig.MotdEntry pickEntry(List<VEConfig.MotdEntry> entries) {
        int size = entries.size();
        if (size <= 1) {
            return entries.get(0);
        }
        int last = lastIndex;
        int idx = ThreadLocalRandom.current().nextInt(size);
        if (idx == last) {
            // 在剩下的 size-1 个里随机挑一个，保证 != last
            idx = (last + 1 + ThreadLocalRandom.current().nextInt(size - 1)) % size;
        }
        lastIndex = idx;
        return entries.get(idx);
    }

    /**
     * 处理行内 {@code <center>} 标记：按客户端字体像素宽度算出补多少空格。
     *
     * <p>Minecraft 的服务器列表是<b>左对齐</b>渲染 MOTD 的，客户端不会自动居中，
     * 所以只能靠行首空格把文本推到中间。这里用默认字体的字符宽度表估算整行宽度，
     * 再按配置的 {@code motd.center-width} 反推左侧需要补的空格数（空格宽 4px）。
     *
     * <p>{@code <center>} 可以写在行内任意位置，只影响它所在的那一行；
     * 行内没有该标记的行保持原样（仍可用手写空格微调）。
     */
    private String centerLines(String raw, int centerWidth) {
        if (raw == null || !raw.toLowerCase(Locale.ROOT).contains("<center>")) {
            return raw;
        }
        String[] lines = raw.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!line.toLowerCase(Locale.ROOT).contains("<center>")) {
                continue;
            }
            String plain = line.replaceAll("(?i)<\\s*center\\s*>", "");
            int textPixels = componentWidth(render(plain));
            int spaces = Math.max(0, (centerWidth - textPixels) / 2 / SPACE_WIDTH);
            lines[i] = " ".repeat(spaces) + plain;
        }
        return String.join("\n", lines);
    }

    /** 默认字体一个半角空格的宽度 */
    private static final int SPACE_WIDTH = 4;

    /**
     * 按组件树逐段累加像素宽度。
     *
     * <p>客户端渲染粗体时每个字符会向右再画一次（偏移 1px），所以粗体字符的实际步进
     * 比普通字符多 1px —— 这里按「普通 4~7px + 粗体额外 1px」分开计算，
     * 渐变、混排、局部加粗都能算准。
     */
    private static int componentWidth(Component component) {
        return componentWidth(component, false);
    }

    private static int componentWidth(Component component, boolean parentBold) {
        TextDecoration.State state = component.style().decoration(TextDecoration.BOLD);
        boolean bold = state == TextDecoration.State.NOT_SET ? parentBold : state == TextDecoration.State.TRUE;
        int width = 0;
        if (component instanceof TextComponent text) {
            String content = text.content();
            for (int i = 0; i < content.length(); i++) {
                width += charWidth(content.charAt(i)) + (bold ? 1 : 0);
            }
        }
        for (Component child : component.children()) {
            width += componentWidth(child, bold);
        }
        return width;
    }

    private static int charWidth(char c) {
        if (c >= 32 && c <= 126) {
            return ASCII_WIDTHS[c - 32];
        }
        // 中日韩文字与全角标点：9px；其它（带重音符号等）按普通宽字符 6px
        return isFullWidth(c) ? 9 : 6;
    }

    private static boolean isFullWidth(char c) {
        return (c >= 0x1100 && c <= 0x115F)      // 韩文字母
                || (c >= 0x2E80 && c <= 0xA4CF)  // 中日韩部首、假名、汉字
                || (c >= 0xAC00 && c <= 0xD7A3)  // 韩文音节
                || (c >= 0xF900 && c <= 0xFAFF)  // 兼容汉字
                || (c >= 0xFE30 && c <= 0xFE6F)  // 全角标点
                || (c >= 0xFF00 && c <= 0xFF60)  // 全角字符
                || (c >= 0xFFE0 && c <= 0xFFE6);
    }

    /**
     * ASCII 32~126 的字符宽度（Minecraft 默认字体，含字符间距）。
     * 粗体在客户端会额外加 1px，这里不单独计算 —— 偏差最多几个像素，
     * 对居中效果没有可见影响。
     */
    private static final int[] ASCII_WIDTHS = {
            4, 2, 5, 6, 6, 6, 6, 3, 5, 5, 5, 6, 2, 6, 2, 6,   // 空格 ! " # $ % & ' ( ) * + , - . /
            6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 2, 2, 5, 6, 5, 6,   // 0-9 : ; < = > ?
            7, 6, 6, 6, 6, 6, 6, 6, 6, 4, 6, 6, 6, 6, 6, 6,   // @ A-O
            6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 4, 6, 4, 6, 6,   // P-Z [ \ ] ^ _
            3, 6, 6, 6, 6, 6, 5, 6, 6, 2, 6, 5, 3, 6, 6, 6,   // ` a-o
            6, 6, 6, 6, 4, 6, 6, 6, 6, 6, 6, 5, 2, 5, 7        // p-z { | } ~
    };

    private String applyPlaceholders(String text, int online, int max, String virtualHost,
                                     ServerPing.Version version) {
        return text
                .replace("%online%", String.valueOf(online))
                .replace("%max%", String.valueOf(max))
                .replace("%totalonline%", String.valueOf(plugin.getServer().getPlayerCount()))
                .replace("%version%", version == null ? "" : version.getName())
                .replace("%protocol%", version == null ? "" : String.valueOf(version.getProtocol()))
                .replace("%virtualhost%", virtualHost)
                // 兼容 MiniMOTD 写法：从 MiniMOTD 迁移过来的配置不用改文案
                .replace("<online_players>", String.valueOf(online))
                .replace("<max_players>", String.valueOf(max));
    }

    private Component render(String text) {
        try {
            return MINI.deserialize(text);
        } catch (RuntimeException e) {
            // 配置写成了 & 颜色码（或者标签没闭合）时退回 legacy，至少颜色能出来
            return LEGACY.deserialize(text.replace('&', '§'));
        }
    }

    /** 挑图标入参：icon 为空表示不接管；random 表示随机；其它按文件名前缀匹配 */
    private Favicon pickIcon(String icon, String folder) {
        if (icon.isEmpty()) {
            return null;
        }
        List<Path> files = iconFiles(folder);
        if (files.isEmpty()) {
            return null;
        }
        Path chosen;
        if (icon.equalsIgnoreCase("random")) {
            chosen = files.get(ThreadLocalRandom.current().nextInt(files.size()));
        } else {
            String wanted = icon.toLowerCase();
            chosen = files.stream()
                    .filter(p -> p.getFileName().toString().toLowerCase().startsWith(wanted))
                    .findFirst()
                    .orElse(null);
            if (chosen == null) {
                if (warnedFolders.add("missing:" + icon)) {
                    plugin.getLogger().warn("指定的 MOTD 图标 {} 不存在于 {}，本次不显示图标",
                            icon, folder);
                }
                return null;
            }
        }
        return loadIcon(chosen);
    }

    private List<Path> iconFiles(String folder) {
        long now = System.currentTimeMillis();
        if (now - iconScannedAt < ICON_SCAN_INTERVAL_MS) {
            return iconFiles;
        }
        iconScannedAt = now;
        Path dir = plugin.getDataDirectory().resolve(folder);
        if (!Files.isDirectory(dir)) {
            if (warnedFolders.add(folder)) {
                plugin.getLogger().warn("MOTD 图标目录不存在：{}（需要图标时把 PNG 放进去）", dir);
            }
            iconFiles = List.of();
            return iconFiles;
        }
        List<Path> found = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".png"))
                    .sorted()
                    .forEach(found::add);
        } catch (IOException e) {
            plugin.getLogger().warn("读取 MOTD 图标目录失败：{}", e.getMessage());
        }
        iconFiles = found;
        return found;
    }

    private Favicon loadIcon(Path file) {
        Path absolute = file.toAbsolutePath();
        try {
            String key = absolute + "@" + Files.getLastModifiedTime(file).toMillis();
            Favicon cached = iconCache.get(key);
            if (cached != null) {
                return cached;
            }
            Favicon created = Favicon.create(file);
            iconCache.put(key, created);
            // 同一文件旧版本缓存顺手清掉，避免换图后内存里越攒越多
            iconCache.keySet().removeIf(k -> k.startsWith(absolute + "@") && !k.equals(key));
            return created;
        } catch (IOException e) {
            plugin.getLogger().warn("读取 MOTD 图标失败 {}：{}", file.getFileName(), e.getMessage());
            return null;
        }
    }
}
