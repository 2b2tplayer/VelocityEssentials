package suiyuan.lanyu.mod.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.main.GameConfig;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 把原版资源包目录重定向到 {@code <游戏目录>/lanyu/resourcepacks}。
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @Shadow
    @Final
    @Mutable
    private Path resourcePackDirectory;

    @Shadow
    private File gameDirectory;

    @Inject(
            method = "<init>",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/Minecraft;resourcePackDirectory:Ljava/nio/file/Path;",
                    opcode = Opcodes.PUTFIELD,
                    shift = At.Shift.AFTER
            )
    )
    private void lanyu$redirectResourcePackDirectory(GameConfig config, CallbackInfo ci) {
        Path dir = gameDirectory.toPath().resolve("lanyu").resolve("resourcepacks");
        try {
            Files.createDirectories(dir);
        } catch (Throwable ignored) {
        }
        resourcePackDirectory = dir;
    }
}
