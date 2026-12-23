package com.bladehonor.ve.paper;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * 调度兼容层：让 PPBridge 在普通 Paper 与 Folia 系服务端（Lophine / Folia）上都能跑。
 *
 * <p><b>为什么 Folia 不能直接用 {@code Bukkit.getScheduler()}：</b>Folia 取消了"单一主线程"
 * 模型，把世界切成若干区域（Region）各自并行 tick。{@code Bukkit.getScheduler()} 所依赖的
 * 那个全局主线程调度器在 Folia 上已被移除，一调用就抛 {@code UnsupportedOperationException}；
 * 而且即便不抛，把"开箱子 / 改游戏模式"这类操作丢到任意线程上执行也不再合法 ——
 * Folia 规定<b>对某个实体的状态修改必须发生在该实体所属的区域线程上</b>，否则抛线程校验异常。
 *
 * <p>因此这里统一走 Folia 的三套调度器：实体用 {@code Entity#getScheduler()}（在自己的区域线程上跑，
 * 实体离线/被卸载后任务自动作废），控制台/全局任务用 {@code GlobalRegionScheduler}，
 * 非 Folia 服务端则退回原来的主线程调度器，行为完全不变。
 */
public final class FoliaScheduler {

    /**
     * 是否运行在 Folia 系服务端。用 {@code RegionizedServer} 类是否存在来探测：
     * 这是 Folia 把服务端"区域化"的核心类，普通 Paper 里不存在。
     * 探测结果只算一次并缓存，避免每次调度都做一次反射查找。
     */
    private static final boolean FOLIA = detectFolia();

    private FoliaScheduler() {
    }

    private static boolean detectFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (Throwable e) {
            // ClassNotFoundException（普通端）或链接异常都当作"不是 Folia"
            return false;
        }
    }

    /**
     * 在该实体所属的线程/区域上执行任务。
     *
     * <p>Folia 上没有"主线程"可回，只能依赖实体自带的调度器把任务投递到它所在的区域线程；
     * 非 Folia 端则沿用"主线程直跑 / 否则调度回主线程"的老逻辑。
     *
     * @param entity 任务必须依附的实体（一般为玩家）；为 {@code null} 时退化为全局任务
     */
    public static void runFor(Plugin plugin, Entity entity, Runnable task) {
        if (entity == null) {
            // 没有实体可依附（例如玩家已离线），只能当全局任务处理
            runGlobal(plugin, task);
            return;
        }
        if (FOLIA) {
            // Folia：Bukkit.getScheduler() 已不可用，必须用它自己的实体调度器。
            // 实体退休（离线 / 被卸载）后任务会被丢弃，正好避免操作一个已经不存在的玩家。
            if (entity.isValid()) {
                entity.getScheduler().run(plugin, scheduledTask -> task.run(), null);
            } else {
                // 实体已失效，其区域可能已不存在；退化成全局任务（任务内部仍需自行判空）
                runGlobal(plugin, task);
            }
            return;
        }
        // 非 Folia：已经在主线程就直接跑，省掉一次多余的调度；否则（如 Netty 回调线程）切回主线程
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /**
     * 在该实体所属的线程/区域上<b>延迟</b>执行任务（单位为 tick），语义与 {@link #runFor} 一致。
     *
     * <p>同样地，Folia 端用 {@code EntityScheduler#runDelayed} 而不用 {@code Bukkit.getScheduler()}：
     * 后者在 Folia 上会抛 {@code UnsupportedOperationException}。
     *
     * @param entity     任务必须依附的实体；为 {@code null} 时退化为全局延迟任务
     * @param delayTicks 延迟的 tick 数
     */
    public static void runLaterFor(Plugin plugin, Entity entity, Runnable task, long delayTicks) {
        if (entity == null) {
            // 没有实体可依附：用全局调度器，但保留原来的延迟语义（避免本该"下一 tick"的任务被立刻执行）
            if (FOLIA) {
                Bukkit.getGlobalRegionScheduler().runDelayed(plugin, scheduledTask -> task.run(), delayTicks);
            } else {
                Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
            }
            return;
        }
        if (FOLIA) {
            if (entity.isValid()) {
                entity.getScheduler().runDelayed(plugin, scheduledTask -> task.run(), null, delayTicks);
            } else {
                Bukkit.getGlobalRegionScheduler().runDelayed(plugin, scheduledTask -> task.run(), delayTicks);
            }
            return;
        }
        if (delayTicks <= 0 && Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
        }
    }

    /**
     * 执行不依附任何实体的全局任务（如控制台指令、全服广播）。
     *
     * <p>Folia 用 {@code GlobalRegionScheduler#execute}（它在全局区域线程上执行，可安全访问世界级数据）；
     * 非 Folia 端仍然回到主线程，已在主线程时直接执行。这里同样不能用 {@code Bukkit.getScheduler()}，
     * 因为它在 Folia 系服务端上会直接抛 {@code UnsupportedOperationException}。
     */
    public static void runGlobal(Plugin plugin, Runnable task) {
        if (FOLIA) {
            Bukkit.getGlobalRegionScheduler().execute(plugin, task);
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}
