package suiyuan.lanyu.mod.platform;

import java.nio.file.Path;

/**
 * 加载器信息提供者：由各加载器模块在启动时注入，共享核心不直接依赖任何加载器 API。
 */
public interface PlatformProvider {

    /** 加载器名称：Fabric / NeoForge */
    String loaderName();

    /** 模组版本（fabric.mod.json / neoforge.mods.toml 里声明的版本） */
    String modVersion();

    /** 已装模组列表：{@code id@version}，逗号分隔 */
    String modList();

    /** 游戏根目录（反作弊核心 DLL 要释放到其下的 lanyu/dll/） */
    Path gameDir();
}
