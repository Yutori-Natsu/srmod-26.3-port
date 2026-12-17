package me.srmodport.stateoutput.mixin;

import me.srmodport.stateoutput.StateOutputHelper;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelLoadingScreen.class)
public abstract class LevelLoadingScreenMixin {

    @Shadow
    @Final
    private LevelLoadTracker loadTracker;

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void stateOutput$onRenderLoading(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a, CallbackInfo ci) {
        if (this.loadTracker.hasProgress()) {
            int pct = Math.round(this.loadTracker.serverProgress() * 100.0F);
            StateOutputHelper.updateLastGenerationProgress(pct);
        }
    }
}
