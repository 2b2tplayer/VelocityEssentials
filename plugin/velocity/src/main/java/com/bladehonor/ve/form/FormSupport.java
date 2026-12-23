package com.bladehonor.ve.form;

import com.bladehonor.ve.VelocityEssentials;
import com.bladehonor.ve.match.MatchManager;
import com.velocitypowered.api.proxy.Player;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.cumulus.form.Form;
import org.geysermc.floodgate.api.FloodgateApi;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

/**
 * 基岩版原生表单（Floodgate + Cumulus）的公共底座：探测、判定、发送、文本清洗。
 *
 * <p>组队界面（{@link com.bladehonor.ve.party.PartyForms}）与举报界面
 * （{@link ReportForms}）都建立在这一层上。
 *
 * <p><b>为什么到处都要做探测：</b>这些类来自 Floodgate 插件，代理上没装 Floodgate 时
 * 类根本不存在。所以类型探测（{@link #isAvailable()}）与失败兜底是必须的 ——
 * 探测不通过时调用方会退回聊天栏 / 箱子界面。
 */
public final class FormSupport {

    /** 传统颜色代码（&a / §a）：表单是纯文本界面，这些代码会原样显示出来 */
    private static final Pattern LEGACY_CODE =
            Pattern.compile("[&\u00a7][0-9a-fk-orA-FK-OR]");

    /** 懒探测结果：代理是否装了 Floodgate（null = 还没探测过） */
    private static Boolean floodgatePresent;

    private FormSupport() {
    }

    /** 代理上有没有可用的 Floodgate。探测失败 = 基岩版玩家继续用聊天栏 / 箱子界面 */
    public static boolean isAvailable() {
        if (floodgatePresent == null) {
            try {
                Class.forName("org.geysermc.floodgate.api.FloodgateApi");
                floodgatePresent = FloodgateApi.getInstance() != null;
            } catch (Throwable t) {
                floodgatePresent = Boolean.FALSE;
            }
        }
        return floodgatePresent;
    }

    /** 该玩家是不是基岩版。Floodgate 不可用时退回 UUID / 名字前缀判定 */
    public static boolean isBedrock(VelocityEssentials plugin, Player player) {
        if (isAvailable()) {
            try {
                return FloodgateApi.getInstance().isFloodgatePlayer(player.getUniqueId());
            } catch (Throwable ignored) {
                // 落到下面的兜底判定
            }
        }
        return MatchManager.isBedrockPlayer(plugin, player);
    }

    /**
     * 发送一张表单。
     *
     * @return 没装 Floodgate、或发送过程出错（版本不匹配、玩家刚掉线）时返回 false，
     *         由调用方决定是否退回聊天栏 / 箱子界面
     */
    public static boolean send(Player player, Form form) {
        if (!isAvailable()) {
            return false;
        }
        try {
            return FloodgateApi.getInstance().sendForm(player.getUniqueId(), form);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 去掉颜色代码：表单是纯文本界面，&a 这类代码会原样显示成文本 */
    public static String plain(String legacy) {
        return legacy == null ? "" : LEGACY_CODE.matcher(legacy).replaceAll("");
    }

    /**
     * 单选下拉表单：所有"从一堆选项里挑一个"的界面统一走这个（基岩版长列表用按钮要翻很久）。
     *
     * <p>下拉框里除正常选项外会自动追加一个取消项（"关闭" / "返回"），选中它就执行 {@code onCancel}。
     * 返回下标 {@code 0 ~ options.size() - 1} 为选中了对应选项。
     *
     * @param label      下拉框上方的标签文案
     * @param options    选项文案（纯文本，顺序与回调下标一一对应）
     * @param cancelText 追加的取消项文案；传 null 表示不追加
     * @param onPick     选中某个选项时回调，参数 = 选项下标
     * @param onCancel   选中取消项时回调，可为 null（不做事）
     * @return 没装 Floodgate 或发送失败时返回 false，由调用方退回聊天栏 / 箱子界面
     */
    public static boolean sendSelect(Player player, String title, String content, String label,
                                     List<String> options, String cancelText,
                                     IntConsumer onPick, Runnable onCancel) {
        List<String> all = new ArrayList<>(options);
        if (cancelText != null) {
            all.add(cancelText);
        }
        if (all.isEmpty()) {
            return false;
        }

        CustomForm.Builder builder = CustomForm.builder().title(title);
        // Cumulus 的响应下标按"全部组件"计数（label 也算一个），
        // 所以有说明文字时下拉框的下标是 1，不能写死成 0。
        int dropdownIndex = 0;
        if (content != null && !content.isEmpty()) {
            builder.label(content);
            dropdownIndex = 1;
        }
        builder.dropdown(label == null || label.isEmpty() ? "请选择" : label, all, 0);
        final int indexOfDropdown = dropdownIndex;

        return send(player, builder
                .validResultHandler(response -> {
                    int index = response.asDropdown(indexOfDropdown);
                    if (cancelText != null && index == options.size()) {
                        if (onCancel != null) {
                            onCancel.run();
                        }
                        return;
                    }
                    if (index >= 0 && index < options.size()) {
                        onPick.accept(index);
                    }
                })
                .build());
    }
}
