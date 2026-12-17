package me.srmodport.worldpreview.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTexture;
import me.srmodport.worldpreview.WorldPreviewRenderContext;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {

    @WrapOperation(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;mainRenderTarget()Lcom/mojang/blaze3d/pipeline/RenderTarget;"
            )
    )
    private RenderTarget worldpreview$redirectMainTarget(GameRenderer instance, Operation<RenderTarget> original) {
        if (WorldPreviewRenderContext.activeTarget != null) {
            return WorldPreviewRenderContext.activeTarget;
        }
        return original.call(instance);
    }

    /**
     * Vanilla's clearPass clears the level target with alpha=0.0f. When WorldPreview later blits
     * the offscreen TextureTarget via GUI_OPAQUE_TEXTURED_BACKGROUND (position_tex_color.fsh),
     * the shader runs `if (color.a == 0.0) discard;`, punching transparent/black holes anywhere
     * only the fog clear color survived (such as the horizon gap outside the sky disc).
     * Clearing offscreen preview targets with alpha=1.0f preserves the exact fog color opaquely.
     */
    @WrapOperation(
            method = "lambda$render$0",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;clearColorAndDepthTextures(Lcom/mojang/renderpearl/api/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/renderpearl/api/textures/GpuTexture;D)V"
            )
    )
    private void worldpreview$opaqueClearAlpha(
            CommandEncoder encoder,
            GpuTexture colorTexture,
            Vector4fc clearColor,
            GpuTexture depthTexture,
            double clearDepth,
            Operation<Void> original
    ) {
        if (WorldPreviewRenderContext.activeTarget != null && clearColor.w() < 1.0F) {
            clearColor = new Vector4f(clearColor.x(), clearColor.y(), clearColor.z(), 1.0F);
        }
        original.call(encoder, colorTexture, clearColor, depthTexture, clearDepth);
    }
}
