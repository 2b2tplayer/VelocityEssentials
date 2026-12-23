package com.bladehonor.ve.title;

import com.bladehonor.ve.VelocityEssentials;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.Player;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.yaml.snakeyaml.Yaml;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 进入大厅后的欢迎 Title / Subtitle（纯代理端实现，不依赖子服桥接）。
 *
 * <p>触发条件：玩家连上的服务器是 servers.yml 里 {@code hubs} 注册的大厅，且进入后
 * 发出了“移动包”（位置/朝向类数据包）——只停在加载界面不动的玩家不会收到，
 * 避免 Title 在区块加载阶段被白白消耗掉。
 *
 * <p>配置在 {@code title.yml} 的 {@code lobby-entry} 节：
 * <pre>
 * lobby-entry:
 *   enabled: true
 *   fade-in: 10        # 单位 tick
 *   stay: 60
 *   fade-out: 20
 *   titles:
 *     - "&e欢迎 &f%player% &e来到澜屿"
 *   subtitles:
 *     - "&7%time%&f%say%"
 *   say:
 *     凌晨: ""
 *     早上: "阳光明媚！"
 *     中午: ""
 *     下午: ""
 *     晚上: ""
 *     半夜: ""
 * </pre>
 *
 * <p>推荐写法（title + subtitle 绑定成一组，多组随机）：
 * <pre>
 * lobby-entry:
 *   entries:
 *     - title: "&e欢迎 &f%player% &e来到澜屿"
 *       subtitle: "&7%time%&f%say%"
 *     - title: "&b%player%&f，欢迎回来"
 *       subtitle: "&7今天也要玩得开心"
 * </pre>
 */
public final class LobbyTitles {

    private static final String FILE_NAME = "title.yml";
    private static final String SECTION = "lobby-entry";
    private static final String HANDLER_NAME = "ve-lobby-title-watch";
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();

    private static final List<Entry> DEFAULT_ENTRIES =
            List.of(new Entry("&e欢迎 &f%player% &e来到澜屿", "&7%time%&f%say%"));

    /** 一组标题 + 副标题；多组之间随机取一组 */
    private record Entry(String title, String subtitle) {
    }

    private final VelocityEssentials plugin;
    private final Set<UUID> watching = ConcurrentHashMap.newKeySet();

    private volatile boolean enabled = true;
    private volatile List<Entry> entries = DEFAULT_ENTRIES;
    private volatile Map<String, String> sayings = Map.of();
    private volatile int fadeInTicks = 10;
    private volatile int stayTicks = 60;
    private volatile int fadeOutTicks = 20;

    public LobbyTitles(VelocityEssentials plugin) {
        this.plugin = plugin;
    }

    /** 读取 title.yml 的 lobby-entry 节；文件缺失或该节缺失时保持默认值 */
    public void load() {
        Path file = plugin.getDataDirectory().resolve(FILE_NAME);
        try {
            if (!Files.exists(file)) {
                return;
            }
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            // 去掉记事本 / PowerShell 另存留下的 BOM，否则 YAML 直接解析失败
            int start = 0;
            while (start < raw.length() && raw.charAt(start) == '\uFEFF') {
                start++;
            }
            Object rootRaw = new Yaml().load(raw.substring(start));
            if (!(rootRaw instanceof Map<?, ?> root)) {
                return;
            }
            Object sectionRaw = root.get(SECTION);
            if (!(sectionRaw instanceof Map<?, ?> section)) {
                // 老配置文件还没有这一节：保持默认开启与默认文案
                return;
            }

            enabled = parseBool(section.get("enabled"), true);
            fadeInTicks = Math.max(0, parseInt(section.get("fade-in"), 10));
            stayTicks = Math.max(1, parseInt(section.get("stay"), 60));
            fadeOutTicks = Math.max(0, parseInt(section.get("fade-out"), 20));

            // 优先读 entries（title + subtitle 成组，随机取一组）；
            // 兼容旧的 titles / subtitles 写法：按下标配对成组
            List<Entry> loadedEntries = parseEntries(section.get("entries"));
            if (loadedEntries.isEmpty()) {
                List<String> loadedTitles = parseList(section.get("titles"));
                List<String> loadedSubtitles = parseList(section.get("subtitles"));
                if (!loadedTitles.isEmpty() || !loadedSubtitles.isEmpty()) {
                    List<String> titleList = loadedTitles.isEmpty() ? List.of("") : loadedTitles;
                    List<String> subtitleList = loadedSubtitles.isEmpty() ? List.of("") : loadedSubtitles;
                    int size = Math.max(titleList.size(), subtitleList.size());
                    for (int i = 0; i < size; i++) {
                        loadedEntries.add(new Entry(
                                titleList.get(Math.min(i, titleList.size() - 1)),
                                subtitleList.get(Math.min(i, subtitleList.size() - 1))));
                    }
                }
            }
            entries = loadedEntries.isEmpty() ? DEFAULT_ENTRIES : List.copyOf(loadedEntries);

            Map<String, String> loadedSayings = new LinkedHashMap<>();
            if (section.get("say") instanceof Map<?, ?> say) {
                for (Map.Entry<?, ?> entry : say.entrySet()) {
                    if (entry.getKey() == null) {
                        continue;
                    }
                    String text = entry.getValue() == null ? "" : entry.getValue().toString().trim();
                    if (!text.isEmpty()) {
                        loadedSayings.put(entry.getKey().toString().trim(), text);
                    }
                }
            }
            sayings = Map.copyOf(loadedSayings);

            plugin.getLogger().info("大厅欢迎 Title 已加载：{} 组标题，{} 个时间段文案，{}",
                    entries.size(), sayings.size(), enabled ? "已启用" : "已关闭");
        } catch (Exception e) {
            plugin.getLogger().warn("读取大厅欢迎 Title 配置失败（{}）：{}", file, e.getMessage());
        }
    }

    /** 注册事件：进入大厅挂移动监听，掉线清理 */
    public void register() {
        plugin.getServer().getEventManager().register(plugin, ServerConnectedEvent.class,
                event -> {
                    String serverName = event.getServer().getServerInfo().getName();
                    if (!isHub(serverName)) {
                        return;
                    }
                    watchMovement(event.getPlayer());
                });
        plugin.getServer().getEventManager().register(plugin, DisconnectEvent.class,
                event -> watching.remove(event.getPlayer().getUniqueId()));
    }

    /** 服务器名是否在 servers.yml 的 hubs 里注册 */
    private boolean isHub(String serverName) {
        if (serverName == null) {
            return false;
        }
        for (String hub : plugin.getConfig().getHubs().values()) {
            if (hub.equalsIgnoreCase(serverName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在玩家的连接上挂一个 Netty 观察器：收到第一个“移动包”时发 Title。
     * Velocity 不解析移动包，会原样以 ByteBuf 向下传（带包 ID），这里直接按
     * 包体长度识别：位置 25 字节 / 位置+朝向 33 字节 / 朝向 9 字节。
     */
    private void watchMovement(Player player) {
        UUID uuid = player.getUniqueId();
        if (!enabled || !watching.add(uuid)) {
            return;
        }
        try {
            Object connection = player.getClass().getMethod("getConnection").invoke(player);
            Channel channel = (Channel) connection.getClass().getMethod("getChannel").invoke(connection);
            ChannelHandlerContext handlerCtx = channel.pipeline().context((ChannelHandler) connection);
            if (channel.pipeline().get(HANDLER_NAME) != null) {
                channel.pipeline().remove(HANDLER_NAME);
            }
            MoveWatcher watcher = new MoveWatcher(uuid);
            if (handlerCtx != null) {
                channel.pipeline().addBefore(handlerCtx.name(), HANDLER_NAME, watcher);
            } else {
                channel.pipeline().addLast(HANDLER_NAME, watcher);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            watching.remove(uuid);
            plugin.getLogger().debug("挂载大厅移动监听失败（{}）：{}", player.getUsername(), e.getMessage());
        }
    }

    /** 观察器：只触发一次，触发后自己从 pipeline 移除 */
    private final class MoveWatcher extends ChannelInboundHandlerAdapter {
        private final UUID uuid;
        private volatile boolean fired;

        private MoveWatcher(UUID uuid) {
            this.uuid = uuid;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (!fired && msg instanceof ByteBuf buf) {
                int[] idAndSize = peekPacketId(buf);
                if (idAndSize != null && idAndSize[0] < 0x80) {
                    int body = buf.readableBytes() - idAndSize[1];
                    if (body == 9 || body == 25 || body == 33) {
                        fired = true;
                        ctx.pipeline().remove(this);
                        onMoved(uuid);
                    }
                }
            }
            super.channelRead(ctx, msg);
        }
    }

    /** 读取包 ID（不改变 readerIndex）：返回 [包 ID, 包 ID 占用的字节数]；读不出返回 null */
    private static int[] peekPacketId(ByteBuf buf) {
        int index = buf.readerIndex();
        int value = 0;
        for (int i = 0; i < 5; i++) {
            if (index >= buf.writerIndex()) {
                return null;
            }
            byte b = buf.getByte(index++);
            value |= (b & 0x7F) << (7 * i);
            if ((b & 0x80) == 0) {
                return new int[]{value, index - buf.readerIndex()};
            }
        }
        return null;
    }

    /** 玩家发出移动包：确认还在大厅后发送随机标题 */
    private void onMoved(UUID uuid) {
        plugin.getServer().getScheduler().buildTask(plugin, () -> {
            Optional<Player> optional = plugin.getServer().getPlayer(uuid);
            if (optional.isEmpty() || !optional.get().isActive()) {
                return;
            }
            Player player = optional.get();
            String current = player.getCurrentServer()
                    .map(connection -> connection.getServerInfo().getName())
                    .orElse(null);
            if (!isHub(current)) {
                watching.remove(uuid);
                return;
            }
            String time = timeLabel(LocalTime.now());
            String say = sayings.getOrDefault(time, "");
            Entry entry = pick(entries);
            String title = fill(entry.title(), player, time, say);
            String subtitle = fill(entry.subtitle(), player, time, say);
            Title.Times times = Title.Times.times(
                    ticks(fadeInTicks), ticks(stayTicks), ticks(fadeOutTicks));
            player.showTitle(Title.title(LEGACY.deserialize(title), LEGACY.deserialize(subtitle), times));
            watching.remove(uuid);
            plugin.getLogger().debug("已向 {} 发送大厅欢迎 Title：{} / {}", player.getUsername(), title, subtitle);
        }).schedule();
    }

    private static Duration ticks(int ticks) {
        return Duration.ofMillis(Math.max(0, ticks) * 50L);
    }

    private static <T> T pick(List<T> list) {
        return list.isEmpty() ? null : list.get(ThreadLocalRandom.current().nextInt(list.size()));
    }

    private static String fill(String text, Player player, String time, String say) {
        return text.replace("%player%", player.getUsername())
                .replace("%time%", time)
                .replace("%say%", say);
    }

    /** 当前时间段：凌晨 / 早上 / 中午 / 下午 / 晚上 / 半夜 */
    static String timeLabel(LocalTime now) {
        int hour = now.getHour();
        if (hour >= 23) {
            return "半夜";
        }
        if (hour < 5) {
            return "凌晨";
        }
        if (hour < 11) {
            return "早上";
        }
        if (hour < 14) {
            return "中午";
        }
        if (hour < 18) {
            return "下午";
        }
        return "晚上";
    }

    private static boolean parseBool(Object raw, boolean fallback) {
        if (raw instanceof Boolean value) {
            return value;
        }
        if (raw != null) {
            String text = raw.toString().trim().toLowerCase(java.util.Locale.ROOT);
            if (text.equals("true") || text.equals("on") || text.equals("yes") || text.equals("1")) {
                return true;
            }
            if (text.equals("false") || text.equals("off") || text.equals("no") || text.equals("0")) {
                return false;
            }
        }
        return fallback;
    }

    private static int parseInt(Object raw, int fallback) {
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw != null) {
            try {
                return Integer.parseInt(raw.toString().trim());
            } catch (NumberFormatException ignored) {
                // 写错按默认值
            }
        }
        return fallback;
    }

    /** 解析 entries：每项是 {title, subtitle}，任一项缺失按空串处理 */
    private static List<Entry> parseEntries(Object raw) {
        List<Entry> list = new ArrayList<>();
        if (!(raw instanceof List<?> items)) {
            return list;
        }
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            String title = map.get("title") == null ? "" : map.get("title").toString().trim();
            String subtitle = map.get("subtitle") == null ? "" : map.get("subtitle").toString().trim();
            if (!title.isEmpty() || !subtitle.isEmpty()) {
                list.add(new Entry(title, subtitle));
            }
        }
        return list;
    }

    private static List<String> parseList(Object raw) {
        List<String> list = new ArrayList<>();
        if (raw instanceof List<?> entries) {
            for (Object entry : entries) {
                if (entry == null) {
                    continue;
                }
                String value = entry.toString().trim();
                if (!value.isEmpty()) {
                    list.add(value);
                }
            }
        }
        return list;
    }
}
