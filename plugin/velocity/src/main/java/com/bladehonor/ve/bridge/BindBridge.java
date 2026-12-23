package com.bladehonor.ve.bridge;

import com.velocitypowered.api.proxy.Player;

import java.util.concurrent.CompletableFuture;

/**
 * 公开版认证状态扩展点。
 *
 * <p>公开版不内置认证系统，也不依赖任何特定认证插件。需要"未认证玩家走黑屋池"时，
 * 由服主自己的认证插件实现 {@link BindProvider} 并注册进来。
 *
 * <p>未注册、provider 抛异常或 Future 异常完成时，一律按"已认证"保守放行，
 * 不会把正常玩家推进黑屋池。
 */
public final class BindBridge {

    /**
     * 认证状态提供者。由第三方插件实现。
     */
    public interface BindProvider {

        /** 该子服是否要求玩家已认证 */
        boolean isDeniedServer(String serverName);

        /** 玩家是否已认证；请让 Future 正常完成 */
        CompletableFuture<Boolean> isBound(Player player);

        /** 接入方是否启用，默认 true */
        default boolean isEnabled() {
            return true;
        }
    }

    private volatile BindProvider provider;

    /** 注册/覆盖 provider；传 null 清空 */
    public void register(BindProvider provider) {
        this.provider = provider;
    }

    /** 是否已有 provider */
    public boolean exists() {
        return provider != null;
    }

    /** provider 当前是否启用 */
    public boolean isEnabled() {
        BindProvider current = provider;
        if (current == null) {
            return false;
        }
        try {
            return current.isEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    /** 子服是否要求认证；未注册或异常时返回 false */
    public boolean isDeniedServer(String serverName) {
        BindProvider current = provider;
        if (current == null) {
            return false;
        }
        try {
            return current.isDeniedServer(serverName);
        } catch (Exception e) {
            return false;
        }
    }

    /** 玩家是否已认证；未注册或异常时保守返回 true */
    public CompletableFuture<Boolean> isBound(Player player) {
        BindProvider current = provider;
        if (current == null) {
            return CompletableFuture.completedFuture(true);
        }
        try {
            CompletableFuture<Boolean> result = current.isBound(player);
            if (result == null) {
                return CompletableFuture.completedFuture(true);
            }
            return result.exceptionally(ex -> true);
        } catch (Exception e) {
            return CompletableFuture.completedFuture(true);
        }
    }
}
