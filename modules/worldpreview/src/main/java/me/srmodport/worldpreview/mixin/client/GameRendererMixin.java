package me.srmodport.worldpreview.mixin.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewProperties;
import me.srmodport.worldpreview.WorldPreviewRenderContext;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "mainRenderTarget", at = @At("HEAD"), cancellable = true)
    private void worldpreview$redirectMainRenderTarget(CallbackInfoReturnable<RenderTarget> cir) {
        RenderTarget target = WorldPreviewRenderContext.activeTarget;
        if (target != null) {
            cir.setReturnValue(target);
        }
    }

    @Inject(method = "render3dHud", at = @At("HEAD"), cancellable = true)
    private void worldpreview$skip3dHudDuringOffscreenPreview(CallbackInfo ci) {
        if (WorldPreviewRenderContext.activeTarget != null) {
            ci.cancel();
        }
    }

    @Inject(
            method = "extract",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/Gui;extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V"
            )
    )
    private void worldpreview$updateOffscreenPreview(DeltaTracker deltaTracker, boolean advanceGameTime, CallbackInfo ci) {
        if (this.minecraft.level != null) {
            // Keep the last rendered preview frame alive while LevelLoadingScreen is still open
            // so the screen does not drop to black/unloaded sky during the login-to-first-frame handoff.
            if (WorldPreview.activePreview != null && !(this.minecraft.gui.screen() instanceof LevelLoadingScreen)) {
                WorldPreview.clearActivePreview();
            }
            return;
        }

        // 1. Single-world WorldPreview on LevelLoadingScreen
        WorldPreviewProperties preview = WorldPreview.activePreview;
        if (preview != null && this.minecraft.gui.screen() instanceof LevelLoadingScreen && !WorldPreview.freezePreview) {
            int width = Math.max(1, this.minecraft.getWindow().getWidth());
            int height = Math.max(1, this.minecraft.getWindow().getHeight());
            WorldPreview.renderOffscreen(preview, this.minecraft, deltaTracker, width, height);
        }

        // 2. Multi-world SeedQueue Wall previews rendered cleanly BEFORE GUI extraction
        WorldPreview.runPreGuiRenderHook(deltaTracker);
    }
}
