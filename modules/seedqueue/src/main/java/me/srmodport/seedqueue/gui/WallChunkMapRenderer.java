package me.srmodport.seedqueue.gui;

import com.mojang.blaze3d.platform.NativeImage;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import me.srmodport.worldpreview.WorldPreview;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.server.level.progress.ChunkLoadStatusView;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.HashMap;
import java.util.Map;

/**
 * Single-quad DynamicTexture renderer for SeedQueue Wall chunkmaps.
 * Vanilla's {@code LevelLoadingScreen.extractChunksForRendering} emits ~361 individual
 * {@code graphics.fill()} calls per tile, which triggers O(N^2) intersection checks in
 * 26.3's {@code GuiRenderState.hasIntersection} (~57% of Render thread CPU on the Wall).
 * Updating a tiny NativeImage and blitting a single quad reduces that overhead by >250x.
 */
final class WallChunkMapRenderer {
    private static final long MIN_UPDATE_INTERVAL_NANOS = 66_000_000L; // ~15 Hz per tile
    private static final Object2IntMap<ChunkStatus> STATUS_COLORS = createStatusColors();

    private final Map<Integer, SlotTexture> slots = new HashMap<>();

    private static Object2IntMap<ChunkStatus> createStatusColors() {
        Object2IntOpenHashMap<ChunkStatus> map = new Object2IntOpenHashMap<>();
        map.defaultReturnValue(0xFF000000);
        map.put(ChunkStatus.EMPTY, 0xFF545454);
        map.put(ChunkStatus.STRUCTURE_STARTS, 0xFF999999);
        map.put(ChunkStatus.STRUCTURE_REFERENCES, 0xFF5F6191);
        map.put(ChunkStatus.BIOMES, 0xFF80B252);
        map.put(ChunkStatus.TERRAIN, 0xFF303532);
        map.put(ChunkStatus.FEATURES, 0xFF21C600);
        map.put(ChunkStatus.INITIALIZE_LIGHT, 0xFFCCCCCC);
        map.put(ChunkStatus.LIGHT, 0xFFFFE4A0);
        map.put(ChunkStatus.SPAWN, 0xFFF26000);
        map.put(ChunkStatus.FULL, 0xFFFFFFFF);
        return map;
    }

    void render(
            GuiGraphicsExtractor graphics,
            int slotIndex,
            int centerX,
            int centerY,
            int scale,
            ChunkLoadStatusView statusView
    ) {
        int radius = statusView.radius();
        int size = radius * 2 + 1;
        if (size <= 0) {
            return;
        }

        SlotTexture slot = this.slots.get(slotIndex);
        if (slot == null || slot.size != size) {
            if (slot != null) {
                slot.texture.close();
            }
            DynamicTexture tex = new DynamicTexture("sq_chunkmap_" + slotIndex, size, size, false);
            slot = new SlotTexture(tex, size);
            this.slots.put(slotIndex, slot);
        }

        long now = System.nanoTime();
        if (slot.lastStatusView != statusView || now - slot.lastUploadNanos >= MIN_UPDATE_INTERVAL_NANOS) {
            NativeImage pixels = slot.texture.getPixels();
            if (pixels != null) {
                for (int dz = 0; dz < size; dz++) {
                    for (int dx = 0; dx < size; dx++) {
                        ChunkStatus status = statusView.get(dx, dz);
                        int argb = status != null ? STATUS_COLORS.getInt(status) : 0xFF000000;
                        pixels.setPixel(dx, dz, argb);
                    }
                }
                slot.texture.upload();
            }
            slot.lastStatusView = statusView;
            slot.lastUploadNanos = now;
        }

        int drawSize = size * Math.max(1, scale);
        int x0 = centerX - drawSize / 2;
        int y0 = centerY - drawSize / 2;
        WorldPreview.blitNearest(
                graphics,
                slot.texture.getTextureView(),
                x0,
                y0,
                x0 + drawSize,
                y0 + drawSize
        );
    }

    void close() {
        for (SlotTexture slot : this.slots.values()) {
            slot.texture.close();
        }
        this.slots.clear();
    }

    private static final class SlotTexture {
        final DynamicTexture texture;
        final int size;
        ChunkLoadStatusView lastStatusView;
        long lastUploadNanos;

        SlotTexture(DynamicTexture texture, int size) {
            this.texture = texture;
            this.size = size;
        }
    }
}
