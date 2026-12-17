package me.srmodport.worldpreview.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderTarget;
import me.srmodport.worldpreview.WorldPreviewRenderContext;
import net.minecraft.client.renderer.SkyRenderer;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * SkyRenderer caches {@code gameRenderer.mainRenderTarget()} in a final field at construction time.
 * When PreviewRendererPool reuses a LevelRenderer across different worlds/TextureTargets,
 * redirecting this field read to {@link WorldPreviewRenderContext#activeTarget} ensures the sky
 * always renders into the currently active preview TextureTarget instead of a stale one.
 */
@Mixin(SkyRenderer.class)
public abstract class SkyRendererMixin {

    @WrapOperation(
            method = "render",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/renderer/SkyRenderer;renderTarget:Lcom/mojang/blaze3d/pipeline/RenderTarget;",
                    opcode = Opcodes.GETFIELD
            )
    )
    private RenderTarget worldpreview$redirectSkyRenderTarget(SkyRenderer instance, Operation<RenderTarget> original) {
        RenderTarget active = WorldPreviewRenderContext.activeTarget;
        if (active != null) {
            return active;
        }
        return original.call(instance);
    }
}
