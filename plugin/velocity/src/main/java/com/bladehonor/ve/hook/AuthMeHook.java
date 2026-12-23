package com.bladehonor.ve.hook;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;

import java.lang.reflect.Method;

/**
 * AuthMeVelocity 软依赖：判断玩家是否已经完成登录（{@code /login} 或 {@code /register}）。
 *
 * <p>用反射调用，不引入编译期依赖 —— 没装 AuthMeVelocity 时 {@link #available()} 返回
 * {@code false}，由调用方决定"无法确认登录状态就不封禁"，避免同名伪造玩家连累真实账号。
 */
public final class AuthMeHook {

    private final ProxyServer server;
    /** AuthMeVelocityPlugin 实现了 AuthMeVelocityAPI，直接拿插件实例调用 */
    private volatile Object api;
    private volatile Method isLogged;

    public AuthMeHook(ProxyServer server) {
        this.server = server;
    }

    /** AuthMeVelocity 是否已加载（没装 / 还没启用时为 false） */
    public boolean available() {
        return api != null || resolve();
    }

    /** 玩家是否已通过 AuthMe 登录；拿不到插件或调用失败时按"未登录"处理 */
    public boolean isLogged(Player player) {
        Object instance = api;
        Method method = isLogged;
        if (instance == null || method == null) {
            if (!resolve()) {
                return false;
            }
            instance = api;
            method = isLogged;
        }
        try {
            return Boolean.TRUE.equals(method.invoke(instance, player));
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 解析 AuthMeVelocity 插件实例。
     *
     * <p>插件可能在代理启动顺序里晚于本插件启用，所以解析失败不缓存结果，下次再试。
     */
    private boolean resolve() {
        if (api != null) {
            return true;
        }
        synchronized (this) {
            if (api != null) {
                return true;
            }
            try {
                var container = server.getPluginManager().getPlugin("authmevelocity");
                if (container.isEmpty()) {
                    return false;
                }
                var instance = container.get().getInstance();
                if (instance.isEmpty()) {
                    return false;
                }
                Method method = instance.get().getClass().getMethod("isLogged", Player.class);
                isLogged = method;
                api = instance.get();
                return true;
            } catch (Throwable e) {
                return false;
            }
        }
    }
}
