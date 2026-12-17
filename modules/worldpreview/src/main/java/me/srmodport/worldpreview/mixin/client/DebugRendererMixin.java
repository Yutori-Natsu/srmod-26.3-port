package me.srmodport.worldpreview.mixin.client;

import me.srmodport.worldpreview.WorldPreviewRenderContext;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.debug.DebugRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips debug gizmo emission (such as F3+G ChunkBorderRenderer) during offscreen WorldPreview
 * renders, eliminating hundreds of MBs of wasted gizmo allocations on the Render thread.
 */
@Mixin(DebugRenderer.class)
public abstract class DebugRendererMixin {

    @Inject(method = "emitGizmos", at = @At("HEAD"), cancellable = true)
    private void worldpreview$skipDebugGizmosInPreview(
            Frustum frustum,
            double camX,
            double camY,
            double camZ,
            float partialTick,
            CallbackInfo ci
    ) {
        if (WorldPreviewRenderContext.activeTarget != null) {
            ci.cancel();
        }
    }
}
