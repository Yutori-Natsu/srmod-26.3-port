package me.srmodport.seedqueue.gui;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import me.srmodport.atum.Atum;
import me.srmodport.seedqueue.SeedQueue;
import me.srmodport.seedqueue.SeedQueueAutoTuner;
import me.srmodport.seedqueue.SeedQueueBenchmark;
import me.srmodport.seedqueue.SeedQueueEntry;
import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewProperties;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.progress.ChunkLoadStatusView;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Minecraft 26.3 SeedQueue Wall Screen built on GuiGraphicsExtractor & Blaze3D/RenderPearl.
 * Renders live offscreen 3D WorldPreview TextureTargets (driven pre-GUI in GameRenderer#extract)
 * and native Chunkmaps (OpenGL + Vulkan safe).
 */
public final class SeedQueueWallScreen extends Screen {
    private static final int BORDER_DEFAULT = 0xFF3A3A3A;
    private static final int BORDER_READY = 0xFF3BD16F;
    private static final int BORDER_LOCKED = 0xFFFFC107;
    private static final int TILE_BG = 0xFF141418;
    private static final int TEXT_WHITE = 0xFFFFFFFF;
    private static final int TEXT_LOCKED = 0xFFFFD54F;

    private int frameCounter;
    private int lastMouseX;
    private int lastMouseY;
    private final WallChunkMapRenderer chunkMapRenderer = new WallChunkMapRenderer();

    public SeedQueueWallScreen() {
        super(Component.translatable("seedqueue.wall.title"));
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void tick() {
        super.tick();
        SeedQueueBenchmark.tickOnWall();
        SeedQueueAutoTuner.tickOnWall();
    }

    @Override
    public void removed() {
        if (SeedQueueBenchmark.isRunning()) {
            SeedQueueBenchmark.stop(true);
        }
        if (SeedQueueAutoTuner.isRunning()) {
            SeedQueueAutoTuner.cancel();
        }
        this.chunkMapRenderer.close();
        super.removed();
    }

    /**
     * Driven from WorldPreview's GameRendererMixin#extract hook BEFORE Gui#extractRenderState,
     * so each queued world's dedicated LevelRenderer renders cleanly into its TextureTarget
     * without interfering with GuiRenderer.
     */
    public static void renderPreviewsPreGui(DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.gui.screen() instanceof SeedQueueWallScreen wall)) {
            return;
        }
        if (mc.level != null) {
            return;
        }
        if (!SeedQueue.config.chunkmapOnly && WorldPreview.enabled) {
            wall.frameCounter++;
            int rows = Math.max(1, SeedQueue.config.wallRows);
            int cols = Math.max(1, SeedQueue.config.wallColumns);
            int tileCount = rows * cols;
            int targetW = Math.max(160, mc.getWindow().getWidth() / cols);
            int targetH = Math.max(90, mc.getWindow().getHeight() / rows);

            int previewStride = Math.max(1, SeedQueue.config.wallFPS / Math.max(1, SeedQueue.config.previewFPS));

            List<SeedQueueEntry> entries = SeedQueue.getEntries();
            int limit = Math.min(tileCount, entries.size());
            for (int i = 0; i < limit; i++) {
                SeedQueueEntry entry = entries.get(i);
                WorldPreviewProperties preview = entry.getPreviewProperties();
                if (preview == null || preview.isKilled()) {
                    continue;
                }
                TextureTarget existingTarget = preview.getRenderTarget();
                boolean sizeMatches = existingTarget != null
                        && existingTarget.width == targetW
                        && existingTarget.height == targetH;
                if (sizeMatches && !preview.needsRender()) {
                    // Finished compiling all chunks at this tile size — skip renderOffscreen (0 CPU/GPU cost)
                    continue;
                }
                if (entry.isLocked() && SeedQueue.config.freezeLockedPreviews && sizeMatches && preview.hasRenderedTerrain()) {
                    continue;
                }
                // Render immediately until terrain first appears; afterwards respect previewFPS (staggered per tile)
                boolean needsInitialFrame = !sizeMatches || !preview.hasRenderedTerrain();
                boolean allowRefinement = ((wall.frameCounter + i) % previewStride) == 0;
                if (needsInitialFrame || allowRefinement) {
                    WorldPreview.renderOffscreen(preview, mc, deltaTracker, targetW, targetH);
                }
            }
        }
        SeedQueueBenchmark.tickOnWall();
        SeedQueueAutoTuner.tickOnWall();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        this.lastMouseX = mouseX;
        this.lastMouseY = mouseY;

        graphics.fill(0, 0, this.width, this.height, 0xFF0C0C10);

        int rows = Math.max(1, SeedQueue.config.wallRows);
        int cols = Math.max(1, SeedQueue.config.wallColumns);
        int tileCount = rows * cols;
        int tileW = Math.max(1, this.width / cols);
        int tileH = Math.max(1, this.height / rows);

        List<SeedQueueEntry> entries = SeedQueue.getEntries();

        for (int i = 0; i < tileCount; i++) {
            int col = i % cols;
            int row = i / cols;
            int x0 = col * tileW;
            int y0 = row * tileH;
            int x1 = (col == cols - 1) ? this.width : x0 + tileW;
            int y1 = (row == rows - 1) ? this.height : y0 + tileH;

            SeedQueueEntry entry = i < entries.size() ? entries.get(i) : null;
            this.renderTile(graphics, i, entry, x0, y0, x1, y1);
        }

        String benchKey = SeedQueue.benchmarkKey != null
                ? SeedQueue.benchmarkKey.getTranslatedKeyMessage().getString()
                : "B";
        String tuneKey = SeedQueue.autoTuneKey != null
                ? SeedQueue.autoTuneKey.getTranslatedKeyMessage().getString()
                : "T";
        String status = String.format(
                "SeedQueue | %d/%d | LMB:Play RMB:Reset MMB:Lock | R:ResetAll | P:PlayLock | %s:Bench | %s:AutoTune | ESC:Quit",
                entries.size(),
                SeedQueue.config.maxCapacity,
                benchKey,
                tuneKey
        );
        graphics.fill(0, 0, this.width, 14, 0xAA000000);
        graphics.text(this.font, status, 6, 3, TEXT_WHITE, false);

        String tuneOverlay = SeedQueueAutoTuner.getOverlayText();
        String benchOverlay = SeedQueueBenchmark.getOverlayText();
        String activeOverlay = (SeedQueueAutoTuner.isRunning() || (tuneOverlay != null && !SeedQueueBenchmark.isRunning()))
                ? tuneOverlay
                : benchOverlay;
        if (activeOverlay != null) {
            boolean isTune = activeOverlay == tuneOverlay;
            int barBg = isTune
                    ? (SeedQueueAutoTuner.isRunning() ? 0xCC163E52 : 0xCC1B3B2E)
                    : (SeedQueueBenchmark.isRunning() ? 0xCC1B4D2E : 0xCC1E2633);
            int barText = isTune
                    ? (SeedQueueAutoTuner.isRunning() ? 0xFF7CE8FF : 0xFF8CFFAD)
                    : (SeedQueueBenchmark.isRunning() ? 0xFF7CFC9A : 0xFFFFE082);
            int barW = Math.min(this.width - 12, this.font.width(activeOverlay) + 12);
            int barX = (this.width - barW) / 2;
            int barY = this.height - 20;
            graphics.fill(barX, barY, barX + barW, barY + 14, barBg);
            graphics.centeredText(this.font, activeOverlay, this.width / 2, barY + 3, barText);
        }
    }

    private void renderTile(
            GuiGraphicsExtractor graphics,
            int slotIndex,
            @Nullable SeedQueueEntry entry,
            int x0,
            int y0,
            int x1,
            int y1
    ) {
        graphics.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, TILE_BG);

        if (entry == null) {
            int cx = (x0 + x1) / 2;
            int cy = (y0 + y1) / 2;
            graphics.centeredText(this.font, Component.translatable("seedqueue.wall.empty"), cx, cy - 4, 0xFF666666);
            drawBorder(graphics, x0, y0, x1, y1, BORDER_DEFAULT);
            return;
        }

        // 1. Blit pre-rendered 3D WorldPreview offscreen texture opaquely once terrain has compiled
        if (!SeedQueue.config.chunkmapOnly && WorldPreview.enabled) {
            WorldPreviewProperties preview = entry.getPreviewProperties();
            if (preview != null && !preview.isKilled() && preview.hasRenderedTerrain()) {
                TextureTarget target = preview.getRenderTarget();
                if (target != null) {
                    GpuTextureView texView = target.getColorTextureView();
                    if (texView != null) {
                        WorldPreview.blitPreview(graphics, texView, x0 + 2, y0 + 2, x1 - 2, y1 - 2);
                    }
                }
            }
        }

        // 2. Overlay single-quad DynamicTexture Chunkmap if still generating or chunkmapOnly mode
        if (!entry.isReady() || SeedQueue.config.chunkmapOnly) {
            ChunkLoadStatusView statusView = entry.getLoadTracker().statusView();
            if (statusView != null) {
                int mapX = x0 + 36;
                int mapY = y1 - 36;
                int scale = SeedQueue.config.chunkmapOnly ? 2 : 1;
                this.chunkMapRenderer.render(graphics, slotIndex, mapX, mapY, scale, statusView);
            }
        }

        // 3. Progress & state label
        int progress = entry.getProgressPercentage();
        String label = entry.getStorageAccess().getLevelId() + " (" + progress + "%)"
                + (entry.isLocked() ? " [LOCKED]" : "");
        graphics.fill(x0 + 2, y0 + 16, Math.min(x1 - 2, x0 + 10 + this.font.width(label)), y0 + 28, 0x99000000);
        graphics.text(this.font, label, x0 + 6, y0 + 18, entry.isLocked() ? TEXT_LOCKED : TEXT_WHITE, false);

        int borderColor = entry.isLocked() ? BORDER_LOCKED : (entry.isReady() ? BORDER_READY : BORDER_DEFAULT);
        drawBorder(graphics, x0, y0, x1, y1, borderColor);
    }

    private static void drawBorder(GuiGraphicsExtractor graphics, int x0, int y0, int x1, int y1, int argb) {
        graphics.fill(x0, y0, x1, y0 + 2, argb);
        graphics.fill(x0, y1 - 2, x1, y1, argb);
        graphics.fill(x0, y0, x0 + 2, y1, argb);
        graphics.fill(x1 - 2, y0, x1, y1, argb);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        SeedQueueEntry entry = this.getEntryAt(event.x(), event.y());
        if (entry == null) {
            return super.mouseClicked(event, doubleClick);
        }

        int button = event.button();
        if (button == InputConstants.MOUSE_BUTTON_LEFT) {
            SeedQueue.playEntry(entry);
            return true;
        }
        if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
            if (!entry.isLocked()) {
                SeedQueue.discard(entry);
            }
            return true;
        }
        if (button == InputConstants.MOUSE_BUTTON_MIDDLE) {
            if (event.hasShiftDown() && entry.isLocked()) {
                entry.unlock();
            } else {
                entry.lock();
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == InputConstants.KEY_ESCAPE) {
            Atum.stopRunning();
            this.minecraft.gui.setScreen(new TitleScreen());
            return true;
        }
        if (SeedQueue.benchmarkKey != null && SeedQueue.benchmarkKey.matches(event)) {
            SeedQueueBenchmark.toggle();
            return true;
        }
        if (SeedQueue.autoTuneKey != null && SeedQueue.autoTuneKey.matches(event)) {
            SeedQueueAutoTuner.toggle();
            return true;
        }
        if (SeedQueue.resetAllKey != null && SeedQueue.resetAllKey.matches(event)) {
            // Match official 1.16.1 SeedQueue: only reset unlocked entries currently visible on the wall,
            // preserving pre-generated off-wall buffer seeds so they immediately fill the wall next frame.
            int rows = Math.max(1, SeedQueue.config.wallRows);
            int cols = Math.max(1, SeedQueue.config.wallColumns);
            int tileCount = rows * cols;
            List<SeedQueueEntry> entries = SeedQueue.getEntries();
            int limit = Math.min(tileCount, entries.size());
            List<SeedQueueEntry> toDiscard = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                SeedQueueEntry entry = entries.get(i);
                if (!entry.isLocked()) {
                    toDiscard.add(entry);
                }
            }
            SeedQueue.discardAll(toDiscard);
            return true;
        }
        if (SeedQueue.playNextLockKey != null && SeedQueue.playNextLockKey.matches(event)) {
            if (SeedQueue.playNextLocked()) {
                return true;
            }
        }
        SeedQueueEntry hovered = this.getEntryAt(this.lastMouseX, this.lastMouseY);
        if (hovered != null) {
            if (SeedQueue.playKey != null && SeedQueue.playKey.matches(event)) {
                SeedQueue.playEntry(hovered);
                return true;
            }
            if (SeedQueue.resetKey != null && SeedQueue.resetKey.matches(event)) {
                if (!hovered.isLocked()) {
                    SeedQueue.discard(hovered);
                }
                return true;
            }
            if (SeedQueue.lockKey != null && SeedQueue.lockKey.matches(event)) {
                if (event.hasShiftDown() && hovered.isLocked()) {
                    hovered.unlock();
                } else {
                    hovered.lock();
                }
                return true;
            }
        }
        return super.keyPressed(event);
    }

    private @Nullable SeedQueueEntry getEntryAt(double mouseX, double mouseY) {
        int rows = Math.max(1, SeedQueue.config.wallRows);
        int cols = Math.max(1, SeedQueue.config.wallColumns);
        int tileW = Math.max(1, this.width / cols);
        int tileH = Math.max(1, this.height / rows);
        int col = Math.min(cols - 1, Math.max(0, (int) (mouseX / tileW)));
        int row = Math.min(rows - 1, Math.max(0, (int) (mouseY / tileH)));
        int index = row * cols + col;
        List<SeedQueueEntry> entries = SeedQueue.getEntries();
        return index < entries.size() ? entries.get(index) : null;
    }
}
