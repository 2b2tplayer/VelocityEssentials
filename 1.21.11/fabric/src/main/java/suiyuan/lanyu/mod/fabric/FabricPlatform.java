package suiyuan.lanyu.mod.fabric;

import net.fabricmc.loader.api.FabricLoader;
import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.platform.PlatformProvider;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Fabric 侧的加载器信息实现。
 */
public final class FabricPlatform implements PlatformProvider {

    @Override
    public String loaderName() {
        return "Fabric";
    }

    @Override
    public String modVersion() {
        return FabricLoader.getInstance()
                .getModContainer(LanyuMod.MOD_ID)
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }

    @Override
    public String modList() {
        List<String> entries = new ArrayList<>();
        try {
            for (var container : FabricLoader.getInstance().getAllMods()) {
                entries.add(container.getMetadata().getId() + "@"
                        + container.getMetadata().getVersion().getFriendlyString());
            }
        } catch (Throwable ignored) {
            // 取不到时上报空列表
        }
        return String.join(",", entries);
    }

    @Override
    public Path gameDir() {
        return FabricLoader.getInstance().getGameDir();
    }
}
