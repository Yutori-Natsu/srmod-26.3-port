package me.srmodport.worldpreview;

import com.mojang.blaze3d.pipeline.RenderTarget;
import org.jetbrains.annotations.Nullable;

/**
 * Render-thread context holding the currently active offscreen RenderTarget during a WorldPreview pass.
 * Checked by LevelRendererMixin to redirect FrameGraphBuilder's "main" external target without any raw GL calls.
 */
public final class WorldPreviewRenderContext {
    @Nullable
    public static RenderTarget activeTarget;

    private WorldPreviewRenderContext() {
    }
}
