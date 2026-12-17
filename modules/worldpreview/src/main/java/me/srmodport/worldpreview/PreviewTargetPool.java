package me.srmodport.worldpreview;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Reusable pool of 26.3 Blaze3D TextureTargets (OpenGL + Vulkan agnostic).
 * Must only be accessed from the render thread.
 */
public final class PreviewTargetPool {
    private static final Deque<TextureTarget> POOL = new ArrayDeque<>();
    private static final int MAX_POOLED = 16;

    private PreviewTargetPool() {
    }

    public static TextureTarget acquire(int width, int height) {
        RenderSystem.assertOnRenderThread();
        int safeW = Math.max(1, width);
        int safeH = Math.max(1, height);

        TextureTarget target = POOL.pollFirst();
        if (target == null) {
            return new TextureTarget("WorldPreview", safeW, safeH, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        }
        if (target.width != safeW || target.height != safeH) {
            target.resize(safeW, safeH);
        }
        return target;
    }

    public static void release(TextureTarget target) {
        RenderSystem.assertOnRenderThread();
        if (target == null) {
            return;
        }
        if (POOL.size() < MAX_POOLED) {
            POOL.addFirst(target);
        } else {
            target.destroyBuffers();
        }
    }

    public static void clear() {
        RenderSystem.assertOnRenderThread();
        TextureTarget target;
        while ((target = POOL.pollFirst()) != null) {
            target.destroyBuffers();
        }
    }
}
