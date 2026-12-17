package me.srmodport.worldpreview;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Reusable pool of dedicated (LevelRenderer, LevelExtractor) pairs for offscreen WorldPreview
 * and SeedQueue Wall tiles. Eliminates allocating RenderBuffers, SkyRenderer, CloudRenderer,
 * WorldBorderRenderer, and SodiumWorldRenderer on every single world reset.
 * Must only be accessed from the render thread.
 */
public final class PreviewRendererPool {
    private static final int MAX_POOLED = 12;
    private static final Deque<PooledRenderer> POOL = new ArrayDeque<>();

    public static final class PooledRenderer {
        private final LevelRenderer levelRenderer;
        private final LevelExtractor levelExtractor;
        private boolean sodiumInitialized;

        public PooledRenderer(LevelRenderer levelRenderer, LevelExtractor levelExtractor) {
            this.levelRenderer = levelRenderer;
            this.levelExtractor = levelExtractor;
        }

        public LevelRenderer levelRenderer() {
            return this.levelRenderer;
        }

        public LevelExtractor levelExtractor() {
            return this.levelExtractor;
        }

        public boolean isSodiumInitialized() {
            return this.sodiumInitialized;
        }

        public void markSodiumInitialized() {
            this.sodiumInitialized = true;
        }
    }

    private PreviewRendererPool() {
    }

    public static PooledRenderer acquire(Minecraft mc) {
        RenderSystem.assertOnRenderThread();
        PooledRenderer pooled = POOL.pollFirst();
        if (pooled != null) {
            return pooled;
        }
        int initW = Math.max(160, mc.getWindow().getWidth());
        int initH = Math.max(90, mc.getWindow().getHeight());
        LevelRenderer lr = new LevelRenderer(
                mc.entityRenderDispatcher,
                mc.blockEntityRenderDispatcher,
                mc.modelManager,
                mc.textureManager,
                mc.atlasManager,
                mc.shaderManager,
                mc.gameRenderer,
                initW,
                initH
        );
        LevelExtractor le = new LevelExtractor(mc, mc.gameRenderer.gameRenderState.levelRenderState, lr);
        return new PooledRenderer(lr, le);
    }

    public static void release(@Nullable PooledRenderer pooled) {
        RenderSystem.assertOnRenderThread();
        if (pooled == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LevelRenderer prevLr = mc.levelRenderer;
        LevelExtractor prevLe = mc.levelExtractor;
        try {
            mc.levelRenderer = pooled.levelRenderer();
            mc.levelExtractor = pooled.levelExtractor();
            // Detach ClientLevel so Sodium stops its preview worker thread and releases all chunk memory
            pooled.levelExtractor().setLevel(null);
            if (POOL.size() < MAX_POOLED) {
                POOL.addFirst(pooled);
            } else {
                pooled.levelRenderer().close();
            }
        } finally {
            mc.levelRenderer = prevLr;
            mc.levelExtractor = prevLe;
        }
    }

    public static void clear() {
        RenderSystem.assertOnRenderThread();
        Minecraft mc = Minecraft.getInstance();
        LevelRenderer prevLr = mc.levelRenderer;
        LevelExtractor prevLe = mc.levelExtractor;
        try {
            PooledRenderer pooled;
            while ((pooled = POOL.pollFirst()) != null) {
                mc.levelRenderer = pooled.levelRenderer();
                mc.levelExtractor = pooled.levelExtractor();
                pooled.levelExtractor().setLevel(null);
                pooled.levelRenderer().close();
            }
        } finally {
            mc.levelRenderer = prevLr;
            mc.levelExtractor = prevLe;
        }
    }
}
