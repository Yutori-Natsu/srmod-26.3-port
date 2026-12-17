package me.srmodport.e2e.mixin;

import me.srmodport.e2e.TransitionRecorder;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftRenderFrameMixin {

    @Inject(
            method = "renderFrame",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;render()V",
                    shift = At.Shift.AFTER
            )
    )
    private void srmodE2e$captureRenderedFrame(boolean renderLevel, CallbackInfo ci) {
        if (TransitionRecorder.isEnabled()) {
            TransitionRecorder.onAfterRenderFrame((Minecraft) (Object) this);
        }
    }
}
