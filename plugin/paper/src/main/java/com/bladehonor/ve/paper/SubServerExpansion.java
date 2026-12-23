package com.bladehonor.ve.paper;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.Locale;

/**
 * PlaceholderAPI 变量（全部以 %subserver_ 开头）：
 *
 * <h3>按单个子服查</h3>
 * <ul>
 *   <li>{@code %subserver_online:<服务器名>%}     — 在线人数数字；服务器离线/未知时显示"§c离线"（浅红）；
 *       支持 /go 别名与 Velocity 注册名，解析顺序为别名 → 注册名</li>
 *   <li>{@code %subserver_status:<服务器名>%}     — "§a✔在线"（浅绿）/"§c✖离线"（浅红）</li>
 *   <li>{@code %subserver_state:<目标>%}          — "§a✔正常"/"§e⚠拥挤"/"§c✖满员"/"§c✖离线"</li>
 *   <li>{@code %subserver_onlineflag:<服务器名>%} — 在线数字节（1=在线 0=离线/未知）</li>
 *   <li>{@code %subserver_pingok:<服务器名>%}     — 同 onlineflag 的别名</li>
 * </ul>
 *
 * <p>服务器名同时支持 Velocity 注册名与 /go 别名（大小写不敏感）；{@code state} 还支持玩法名，
 * 玩法内部分服务器离线不影响，只有全部离线才显示"✖离线"。
 *
 * <h3>按玩法查（跨 Java 正常池 / 基岩版池 / Java 黑屋池 / 基岩版黑屋池）</h3>
 * <ul>
 *   <li>{@code %subserver_modeservers:<玩法名>%}  — 该玩法当前<b>在线且未满</b>的服务器数量</li>
 *   <li>{@code %subserver_modeonline:<玩法名>%}   — 该玩法当前的总在线人数（<b>只认 pp 玩法名</b>）；
 *       玩法全部离线或目标不是玩法名时显示"§c离线"（浅红），不显示 0</li>
 *   <li>{@code %subserver_proxyonline%}          — 整个代理的在线人数（直接取 Velocity 的玩家计数，非子服求和）</li>
 *   <li>{@code %subserver_blackroomonline%}      — 黑屋匹配池的在线玩家数（没人时显示 0）</li>
 *   <li>{@code %subserver_normalonline%}         — 正常匹配池的在线玩家数（没人时显示 0）</li>
 *   <li>{@code %subserver_blackroomonline:<玩法名>%} — 该玩法黑屋服的实际在线人数（只认 pp 玩法名）；池在线没人显示 0，池离线显示"§c离线"</li>
 *   <li>{@code %subserver_normalonline:<玩法名>%}    — 该玩法正常池（Java + 基岩正常服）的实际在线人数（只认 pp 玩法名）；池在线没人显示 0，池离线显示"§c离线"</li>
 *   <li>{@code %subserver_blackroomstate:<玩法名>%} — 该玩法<b>黑屋池</b>的状态（只认 pp 玩法名）：
 *       "§a✔正常"/"§e⚠拥挤"/"§c✖满员"/"§c✖离线"</li>
 * </ul>
 *
 * 数据来自 Velocity 代理定时推送的各子服快照 + 玩法聚合段。
 */
public class SubServerExpansion extends PlaceholderExpansion {

    private final VEBridgePlugin plugin;

    /** 在线/离线显示的文字：✔ 浅绿；状态类离线带 ✖ 浅红，人数类离线只写浅红"离线" */
    private static final String ONLINE_TEXT = "§a✔在线";
    private static final String OFFLINE_TEXT = "§c✖离线";
    /** 在线人数变量的离线文案（不带 ✖） */
    private static final String OFFLINE_PLAIN = "§c离线";
    /** 状态变量的三档显示 */
    private static final String NORMAL_TEXT = "§a✔正常";
    private static final String CROWDED_TEXT = "§e⚠拥挤";
    private static final String FULL_TEXT = "§c✖满员";

    public SubServerExpansion(VEBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getIdentifier() {
        return "subserver";
    }

    @Override
    public String getAuthor() {
        return "bladehonor";
    }

    @Override
    public String getVersion() {
        return "1.1.0";
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        // 无参数变量：整个代理在线人数（直接使用 Velocity 上报的 getPlayerCount）
        if ("proxyonline".equalsIgnoreCase(params)) {
            return String.valueOf(plugin.getProxyOnline());
        }
        // 匹配池人数：黑屋池 / 正常池；在线但没有玩家时显示 0
        if ("blackroomonline".equalsIgnoreCase(params)) {
            return String.valueOf(plugin.getBlackroomOnline());
        }
        if ("normalonline".equalsIgnoreCase(params)) {
            return String.valueOf(plugin.getNormalOnline());
        }
        int split = params.indexOf(':');
        if (split < 0) {
            return null;
        }
        String metric = params.substring(0, split).toLowerCase(Locale.ROOT);
        String target = params.substring(split + 1);
        if (target.isEmpty()) {
            return null;
        }

        return switch (metric) {
            case "online" -> plugin.isOnline(target)
                    ? String.valueOf(plugin.getOnline(target))
                    : OFFLINE_PLAIN;
            case "onlineflag", "pingok" -> plugin.isOnline(target) ? "1" : "0";
            case "status" -> plugin.isOnline(target) ? ONLINE_TEXT : OFFLINE_TEXT;
            // 状态变量：支持注册名 / /go 别名 / 玩法名
            case "state" -> switch (plugin.getState(target)) {
                case VEBridgePlugin.STATE_NORMAL -> NORMAL_TEXT;
                case VEBridgePlugin.STATE_CROWDED -> CROWDED_TEXT;
                case VEBridgePlugin.STATE_FULL -> FULL_TEXT;
                default -> OFFLINE_TEXT;
            };
            // 玩法黑屋池状态：只认 pp 玩法名，只看该玩法的黑屋服
            case "blackroomstate" -> switch (plugin.getBlackroomState(target)) {
                case VEBridgePlugin.STATE_NORMAL -> NORMAL_TEXT;
                case VEBridgePlugin.STATE_CROWDED -> CROWDED_TEXT;
                case VEBridgePlugin.STATE_FULL -> FULL_TEXT;
                default -> OFFLINE_TEXT;
            };
            // 按玩法统计匹配池人数：只认 pp 玩法名，统计该玩法各池服务器的实际在线人数
            // （池内服务器在线但没人时显示 0；池全部离线/未配置时才显示"离线"）
            case "blackroomonline" -> {
                int count = plugin.getModeBlackroomOnline(target);
                yield count < 0 ? OFFLINE_PLAIN : String.valueOf(count);
            }
            case "normalonline" -> {
                int count = plugin.getModeNormalOnline(target);
                yield count < 0 ? OFFLINE_PLAIN : String.valueOf(count);
            }
            // 按玩法聚合：target 是玩法名（也接受 /go 别名 / 注册名）
            case "modeservers" -> String.valueOf(plugin.getModeServerCount(target));
            case "modeonline" -> {
                // 只认 pp 玩法名；玩法全部离线/目标不是玩法名 → 显示"离线"，不显示 0
                if (!plugin.isMode(target) || plugin.isOffline(target)) {
                    yield OFFLINE_PLAIN;
                }
                yield String.valueOf(plugin.getModeOnline(target));
            }
            default -> null;
        };
    }
}
