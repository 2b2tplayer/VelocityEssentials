package suiyuan.lanyu.mod.neoforge;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import suiyuan.lanyu.mod.platform.PlatformProvider;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * NeoForge 侧的加载器信息实现。
 */
public final class NeoForgePlatform implements PlatformProvider {

    private final ModContainer self;

    public NeoForgePlatform(ModContainer self) {
        this.self = self;
    }

    @Override
    public String loaderName() {
        return "NeoForge";
    }

    @Override
    public String modVersion() {
        try {
            return self.getModInfo().getVersion().toString();
        } catch (Throwable e) {
            return "unknown";
        }
    }

    @Override
    public String modList() {
        List<String> entries = new ArrayList<>();
        try {
            for (var info : ModList.get().getMods()) {
                entries.add(info.getModId() + "@" + info.getVersion());
            }
        } catch (Throwable ignored) {
            // 取不到时上报空列表
        }
        return String.join(",", entries);
    }

    @Override
    public Path gameDir() {
        return FMLPaths.GAMEDIR.get();
    }
}
