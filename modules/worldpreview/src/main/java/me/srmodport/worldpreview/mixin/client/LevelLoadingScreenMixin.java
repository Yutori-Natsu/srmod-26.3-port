package me.srmodport.worldpreview.mixin.client;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import me.srmodport.stateoutput.StateOutputHelper;
import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewProperties;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.progress.ChunkLoadStatusView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelLoadingScreen.class)
public abstract class LevelLoadingScreenMixin extends Screen {

    protected LevelLoadingScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "extractBackground", at = @At("HEAD"), cancellable = true)
    private void worldpreview$blitOffscreenPreview(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a, CallbackInfo ci) {
        if (!WorldPreview.enabled) {
            return;
        }
        WorldPreviewProperties preview = WorldPreview.activePreview;
        if (preview == null || preview.isKilled() || !preview.hasRenderedTerrain()) {
            return;
        }
        TextureTarget target = preview.getRenderTarget();
        if (target == null) {
            return;
        }
        GpuTextureView colorView = target.getColorTextureView();
        if (colorView == null) {
            return;
        }

        StateOutputHelper.setPreviewingOverride(true);
        WorldPreview.blitPreview(graphics, colorView, 0, 0, this.width, this.height);
        ci.cancel();
    }

    /**
     * Suppresses the empty solid-black chunkmap square when entering an already-generated
     * SeedQueue world (whose fresh LevelLoadTracker has no populated chunk status), as well
     * as when the user cycles chunkMapPos to hidden (3).
     */
    @WrapWithCondition(
            method = "extractRenderState",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;extractChunksForRendering(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIILnet/minecraft/server/level/progress/ChunkLoadStatusView;)V"
            )
    )
    private boolean worldpreview$shouldRenderChunkMap(
            GuiGraphicsExtractor graphics,
            int centerX,
            int centerY,
            int chunkSize,
            int chunkSpacing,
            ChunkLoadStatusView statusView
    ) {
        if (WorldPreview.enabled && WorldPreview.inPreview()) {
            if (WorldPreview.isAdoptedPreview() || WorldPreview.chunkMapPos == 3) {
                return false;
            }
        }
        return true;
    }
}
