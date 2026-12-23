package suiyuan.lanyu.mod.mixin;

import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.packs.PackSelectionScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 原版「打开材质包文件夹」按钮悬浮提示改为说明这里放的材质包不会被启动器删除。
 */
@Mixin(PackSelectionScreen.class)
public abstract class PackSelectionScreenMixin {

    @Redirect(
            method = "init",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/components/Tooltip;create(Lnet/minecraft/network/chat/Component;)Lnet/minecraft/client/gui/components/Tooltip;"
            )
    )
    private Tooltip lanyu$replaceDirectoryTooltip(Component original) {
        return Tooltip.create(Component.literal("放在这里的材质包启动时不会删除"));
    }
}
