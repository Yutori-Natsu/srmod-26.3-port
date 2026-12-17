package me.srmodport.e2e;

import com.mojang.blaze3d.platform.NativeImage;
import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewProperties;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * Exact frame-by-frame transition recorder for diagnosing WorldPreview / SeedQueue
 * world-entry visual glitches (flashes, black sky, wrong preview frames, Sodium reloads).
 * Active only when -Dsrmod.e2e.captureTransitions=true.
 */
public final class TransitionRecorder {
    private static final Logger LOGGER = LoggerFactory.getLogger("SRMod-FrameRec");
    private static final boolean ENABLED = Boolean.getBoolean("srmod.e2e.captureTransitions");

    private static volatile String activeTag;
    private static int frameIndex;
    private static int preLevelFrames;
    private static int postInWorldFrames;
    private static int maxPostInWorldFrames;
    private static Path outDir;

    private TransitionRecorder() {
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    public static void start(String tag, int postInWorldLimit) {
        if (!ENABLED) {
            return;
        }
        try {
            outDir = FabricLoader.getInstance().getGameDir().resolve("e2e-transitions");
            Files.createDirectories(outDir);
        } catch (IOException e) {
            LOGGER.warn("Failed to create e2e-transitions dir", e);
            return;
        }
        activeTag = tag;
        frameIndex = 0;
        preLevelFrames = 0;
        postInWorldFrames = 0;
        maxPostInWorldFrames = postInWorldLimit;
        LOGGER.info("=== START FRAME RECORDING: {} (postInWorldLimit={}) ===", tag, postInWorldLimit);
    }

    public static void stop() {
        if (activeTag != null) {
            LOGGER.info("=== STOP FRAME RECORDING: {} (captured {} frames) ===", activeTag, frameIndex);
            activeTag = null;
        }
    }

    public static void onAfterRenderFrame(Minecraft mc) {
        String tag = activeTag;
        if (!ENABLED || tag == null || outDir == null) {
            return;
        }

        boolean hasLevel = mc.level != null;
        Screen screen = mc.gui.screen();
        boolean inWorldNoScreen = hasLevel && screen == null;

        // While waiting on LevelLoadingScreen before mc.level appears, throttle captures after first 6 frames
        // so we capture early preview frames + every single frame once mc.level != null!
        if (!hasLevel) {
            preLevelFrames++;
            if (preLevelFrames > 6 && (preLevelFrames % 5 != 0)) {
                return;
            }
            if (frameIndex >= 20) {
                return;
            }
        } else if (inWorldNoScreen) {
            postInWorldFrames++;
            if (postInWorldFrames > maxPostInWorldFrames) {
                stop();
                return;
            }
        }

        frameIndex++;
        int idx = frameIndex;
        String screenName = screen == null ? "null" : screen.getClass().getSimpleName();
        WorldPreviewProperties activePreview = WorldPreview.activePreview;
        boolean hasPreview = activePreview != null;
        boolean previewHasTex = hasPreview && activePreview.getRenderTarget() != null && activePreview.getRenderTarget().getColorTextureView() != null;
        int previewSec = hasPreview ? activePreview.getRenderedSectionCount() : -1;
        int mainSec = (hasLevel && mc.levelExtractor != null) ? safeCountSections(mc) : -1;
        String fileName = String.format("%s-%03d.png", tag, idx);
        Path outPath = outDir.resolve(fileName);

        try {
            Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
                try (NativeImage img = image) {
                    img.writeToFile(outPath);
                    FrameStats stats = analyze(img);
                    LOGGER.info("[FRAME] {} | screen={} | level={} | preview={} (tex={}, sec={}) | mainSec={} | uniq={} | dark={}% (top={}% bot={}%) | avgRGB=({},{},{})",
                            fileName,
                            screenName,
                            hasLevel,
                            hasPreview,
                            previewHasTex,
                            previewSec,
                            mainSec,
                            stats.uniqueColors,
                            String.format("%.1f", stats.darkPct),
                            String.format("%.1f", stats.topDarkPct),
                            String.format("%.1f", stats.botDarkPct),
                            stats.avgR,
                            stats.avgG,
                            stats.avgB);
                } catch (IOException e) {
                    LOGGER.warn("Failed to write transition frame {}", fileName, e);
                }
            });
        } catch (Throwable t) {
            LOGGER.warn("Failed to capture transition frame {}", fileName, t);
        }
    }

    private static int safeCountSections(Minecraft mc) {
        try {
            return mc.levelExtractor.countRenderedSections();
        } catch (Throwable t) {
            return -2;
        }
    }

    private record FrameStats(int uniqueColors, double darkPct, double topDarkPct, double botDarkPct, int avgR, int avgG, int avgB) {
    }

    private static FrameStats analyze(NativeImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int halfH = h / 2;
        Set<Integer> colors = new HashSet<>();
        int total = 0;
        int dark = 0;
        int topTotal = 0;
        int topDark = 0;
        int botTotal = 0;
        int botDark = 0;
        long sumR = 0;
        long sumG = 0;
        long sumB = 0;

        for (int y = 0; y < h; y += 6) {
            for (int x = 0; x < w; x += 6) {
                int argb = img.getPixel(x, y);
                colors.add(argb);
                int r = (argb >> 16) & 0xFF;
                int g = (argb >> 8) & 0xFF;
                int b = argb & 0xFF;
                sumR += r;
                sumG += g;
                sumB += b;
                boolean isDark = (r < 18 && g < 18 && b < 22);
                total++;
                if (isDark) {
                    dark++;
                }
                if (y < halfH) {
                    topTotal++;
                    if (isDark) {
                        topDark++;
                    }
                } else {
                    botTotal++;
                    if (isDark) {
                        botDark++;
                    }
                }
            }
        }
        return new FrameStats(
                colors.size(),
                total == 0 ? 0 : (100.0 * dark / total),
                topTotal == 0 ? 0 : (100.0 * topDark / topTotal),
                botTotal == 0 ? 0 : (100.0 * botDark / botTotal),
                total == 0 ? 0 : (int) (sumR / total),
                total == 0 ? 0 : (int) (sumG / total),
                total == 0 ? 0 : (int) (sumB / total)
        );
    }
}
