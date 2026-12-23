package com.bladehonor.ve.form;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.config.VEConfig;
import com.bladehonor.ve.listener.ReportMessageListener;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.geysermc.cumulus.form.CustomForm;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 基岩版玩家的举报原生表单（Floodgate + Cumulus）界面。
 *
 * <p>Java 版玩家的举报是"箱子 HUD"（画在子服的 {@code ReportGui} 里），因为
 * "你当前世界的玩家"只有子服知道。基岩版改用原生表单后，流程变成：
 *
 * <ol>
 *   <li>带玩家 ID：代理本来就查到了目标，<b>直接在代理上弹类别表单</b>，不用惊动子服；</li>
 *   <li>不带 ID：代理让子服把"当前世界玩家"名单发回来（{@code ve:report-list}），
 *       再由代理渲染成选人表单 —— 世界玩家列表这份数据仍然由子服提供，只是界面换成了表单。</li>
 * </ol>
 *
 * <p>提交走的是和 Java 版完全相同的广播路径（{@link ReportMessageListener#broadcast}），
 * 所以管理员收到的举报消息、可点击的 [隐身传送] 都一模一样。
 */
public final class ReportForms {

    /** 举报类别：code 与子服 ReportGui、消息文件里的 report-category-* 一一对应 */
    private record Category(String code, String nameKey, boolean needsDetail) {
    }

    private static final List<Category> CATEGORIES = List.of(
            new Category("cheat", "report-category-cheat", false),
            new Category("abuse", "report-category-abuse", false),
            new Category("grief", "report-category-grief", false),
            new Category("other", "report-category-other", true)
    );

    private ReportForms() {
    }

    /** 一个可举报的对象（来自子服回报的"当前世界玩家"名单） */
    public record Entry(String name, UUID uuid) {
    }

    // -------------------------------------------------------------- 选人

    /**
     * 选人表单：列出你当前世界里的其他玩家。
     *
     * @param worldName 当前世界名（只用于标题/说明，让玩家知道这份名单的范围）
     */
    public static boolean openTargetSelect(VelocityEssentials plugin, Player reporter,
                                           String worldName, List<Entry> entries) {
        VEConfig cfg = plugin.getConfig();
        if (entries.isEmpty()) {
            reporter.sendMessage(msg(cfg.getMessage("report-form-no-players", "world", worldName)));
            return false;
        }

        List<String> options = new ArrayList<>();
        for (Entry entry : entries) {
            options.add(entry.name());
        }
        return FormSupport.sendSelect(reporter,
                plain(cfg.getMessage("report-form-select-title", "world", worldName)),
                plain(cfg.getMessage("report-form-select-content",
                        "world", worldName, "count", String.valueOf(entries.size()))),
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("report-form-close")),
                index -> openCategory(plugin, reporter,
                        entries.get(index).name(), entries.get(index).uuid()),
                null);
    }

    // -------------------------------------------------------------- 类别

    /** 类别表单：下拉框选四个类别之一。带 ID 进来的举报从这里直接开始 */
    public static boolean openCategory(VelocityEssentials plugin, Player reporter, String targetName, UUID targetUuid) {
        VEConfig cfg = plugin.getConfig();

        List<String> options = new ArrayList<>();
        for (Category category : CATEGORIES) {
            options.add(plain(cfg.getMessage(category.nameKey())));
        }
        return FormSupport.sendSelect(reporter,
                plain(cfg.getMessage("report-form-category-title", "target", targetName)),
                plain(cfg.getMessage("report-form-category-content", "target", targetName)),
                plain(cfg.getMessage("form-select-label")),
                options,
                plain(cfg.getMessage("report-form-close")),
                index -> {
                    Category category = CATEGORIES.get(index);
                    if (category.needsDetail()) {
                        openDetailInput(plugin, reporter, targetName, category);
                    } else {
                        submit(plugin, reporter, targetName, category, "");
                    }
                },
                null);
    }

    // -------------------------------------------------------------- "其他"的原因输入

    /** "其他"类别的原因输入：基岩版不用去聊天栏打字，直接一个输入框 */
    private static void openDetailInput(VelocityEssentials plugin, Player reporter, String targetName,
                                        Category category) {
        VEConfig cfg = plugin.getConfig();
        FormSupport.send(reporter, CustomForm.builder()
                .title(plain(cfg.getMessage("report-form-detail-title", "target", targetName)))
                .input(plain(cfg.getMessage("report-form-detail-input")),
                        plain(cfg.getMessage("report-form-detail-placeholder")))
                .validResultHandler(response -> submit(plugin, reporter, targetName,
                        category, response.asInput(0)))
                .build());
    }

    // -------------------------------------------------------------- 提交

    /**
     * 提交举报：直接复用子服路径那份广播逻辑，所以管理员收到的内容与 Java 版完全一致。
     * 服务器名取举报人当前所在的子服（管理员据此判断"跨服举报"）。
     */
    private static void submit(VelocityEssentials plugin, Player reporter, String targetName,
                               Category category, String detail) {
        VEConfig cfg = plugin.getConfig();
        String detailText = detail == null ? "" : detail.trim();
        String serverName = reporter.getCurrentServer()
                .map(ServerConnection::getServerInfo)
                .map(info -> info.getName())
                .orElse("未知服务器");

        ReportMessageListener.submit(plugin, reporter.getUniqueId(), reporter.getUsername(),
                targetName, "", category.code(), detailText, serverName);
        reporter.sendMessage(msg(cfg.getMessage("report-form-submitted", "target", targetName)));
    }

    // -------------------------------------------------------------- 工具

    private static String plain(String legacy) {
        return FormSupport.plain(legacy);
    }

    /** 传统颜色代码 -> Adventure 组件（聊天栏提示用，表单那侧不用） */
    private static Component msg(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }
}
