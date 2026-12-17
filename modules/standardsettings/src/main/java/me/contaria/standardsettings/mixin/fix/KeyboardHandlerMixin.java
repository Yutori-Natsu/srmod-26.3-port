package me.contaria.standardsettings.mixin.fix;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.InputConstants;
import me.contaria.standardsettings.StandardSettings;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerMixin {

    @WrapOperation(
            method = "keyPress",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/Minecraft;handleGlobalKeyPress(Lcom/mojang/blaze3d/platform/InputConstants$Key;Z)Z"
            )
    )
    private boolean dontToggleFullscreenOrScreenshotWhenFocusingKeyBinding(Minecraft instance, InputConstants.Key key, boolean hasControlDown, Operation<Boolean> original) {
        if (StandardSettings.config.hasFocusedKeyBinding()) {
            return false;
        }
        return original.call(instance, key, hasControlDown);
    }
}
