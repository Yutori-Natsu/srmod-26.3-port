package me.srmodport.seedqueue;

import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewProperties;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in Wall RPS Benchmark controller for SeedQueue 26.3.
 * Measures real sustained wall reset throughput (including 3D WorldPreview rendering
 * unless chunkmapOnly mode is enabled), using AttemptTracker BENCHMARK_RESETS so
 * normal RSG/SSG attempt numbers are untouched.
 */
public final class SeedQueueBenchmark {
    private static final long WINDOW_NANOS = 5_000_000_000L;
    private static final long PREVIEW_READY_FALLBACK_NANOS = 1_000_000_000L;

    private static volatile boolean running;
    private static long startTimeNanos;
    private static int configuredDurationSeconds;
    private static int totalResets;
    private static final Deque<Long> recentResetNanos = new ArrayDeque<>();
    private static final Set<SeedQueueEntry> ignoredEntries = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Map<SeedQueueEntry, Long> firstReadyNanos = new IdentityHashMap<>();

    @Nullable
    private static volatile String lastResultBanner;

    private SeedQueueBenchmark() {
    }

    public static boolean isRunning() {
        return running;
    }

    public static void toggle() {
        if (running) {
            stop(true);
        } else {
            start();
        }
    }

    public static void start() {
        if (SeedQueueAutoTuner.isRunning()) {
            SeedQueueAutoTuner.cancel();
        }
        SeedQueueAutoTuner.clearLastBanner();
        recentResetNanos.clear();
        ignoredEntries.clear();
        firstReadyNanos.clear();
        totalResets = 0;
        lastResultBanner = null;
        configuredDurationSeconds = Math.max(0, SeedQueue.config.benchmarkDurationSeconds);

        // Discard any pre-existing unlocked entries so we don't count stale pre-generated worlds.
        for (SeedQueueEntry entry : SeedQueue.getEntries()) {
            if (!entry.isLocked()) {
                ignoredEntries.add(entry);
                SeedQueue.discard(entry);
            }
        }

        startTimeNanos = System.nanoTime();
        running = true;
        SeedQueue.ping();

        SeedQueue.LOGGER.info(
                "SeedQueue RPS Benchmark started (duration={}s, wall={}x{}, concurrent={}, chunkmapOnly={})",
                configuredDurationSeconds == 0 ? "unlimited" : configuredDurationSeconds,
                SeedQueue.config.wallRows,
                SeedQueue.config.wallColumns,
                SeedQueue.config.maxConcurrentlyOnWall,
                SeedQueue.config.chunkmapOnly
        );
    }

    public static void stop(boolean manual) {
        if (!running) {
            return;
        }
        running = false;
        long elapsedNanos = Math.max(1L, System.nanoTime() - startTimeNanos);
        double elapsedSec = elapsedNanos / 1_000_000_000.0;
        double avgRps = totalResets / elapsedSec;

        String statusTag = manual ? "STOPPED" : "DONE";
        String keyName = SeedQueue.benchmarkKey != null
                ? SeedQueue.benchmarkKey.getTranslatedKeyMessage().getString()
                : "B";
        lastResultBanner = String.format(
                Locale.ROOT,
                "[BENCHMARK %s] %d resets in %.1fs -> %.2f RPS (Press %s to run again)",
                statusTag,
                totalResets,
                elapsedSec,
                avgRps,
                keyName
        );
        SeedQueue.LOGGER.info(
                "SeedQueue RPS Benchmark {}: {} resets in {}s -> {} RPS (wall={}x{}, concurrent={}, chunkmapOnly={})",
                statusTag,
                totalResets,
                String.format(Locale.ROOT, "%.2f", elapsedSec),
                String.format(Locale.ROOT, "%.2f", avgRps),
                SeedQueue.config.wallRows,
                SeedQueue.config.wallColumns,
                SeedQueue.config.maxConcurrentlyOnWall,
                SeedQueue.config.chunkmapOnly
        );

        recentResetNanos.clear();
        ignoredEntries.clear();
        firstReadyNanos.clear();
    }

    public static void tickOnWall() {
        if (!running) {
            return;
        }
        long now = System.nanoTime();
        double elapsedSec = (now - startTimeNanos) / 1_000_000_000.0;
        if (configuredDurationSeconds > 0 && elapsedSec >= configuredDurationSeconds) {
            stop(false);
            return;
        }

        int rows = Math.max(1, SeedQueue.config.wallRows);
        int cols = Math.max(1, SeedQueue.config.wallColumns);
        int tileCount = rows * cols;
        boolean waitFor3DPreview = !SeedQueue.config.chunkmapOnly && WorldPreview.enabled;

        List<SeedQueueEntry> entries = SeedQueue.getEntries();
        int limit = Math.min(tileCount, entries.size());
        for (int i = 0; i < limit; i++) {
            SeedQueueEntry entry = entries.get(i);
            if (entry.isLocked() || entry.isDiscarded() || ignoredEntries.contains(entry)) {
                continue;
            }
            if (!entry.isReady()) {
                continue;
            }
            if (waitFor3DPreview) {
                WorldPreviewProperties preview = entry.getPreviewProperties();
                if (preview != null && !preview.isKilled() && !preview.hasRenderedTerrain()) {
                    long readySince = firstReadyNanos.computeIfAbsent(entry, e -> now);
                    if (now - readySince < PREVIEW_READY_FALLBACK_NANOS) {
                        continue;
                    }
                }
            }

            firstReadyNanos.remove(entry);
            SeedQueue.discard(entry);
            totalResets++;
            recentResetNanos.addLast(now);
        }

        while (!recentResetNanos.isEmpty() && now - recentResetNanos.peekFirst() > WINDOW_NANOS) {
            recentResetNanos.removeFirst();
        }
    }

    @Nullable
    public static String getOverlayText() {
        if (!running) {
            return lastResultBanner;
        }
        long now = System.nanoTime();
        double elapsedSec = Math.max(0.001, (now - startTimeNanos) / 1_000_000_000.0);
        double avgRps = totalResets / elapsedSec;

        while (!recentResetNanos.isEmpty() && now - recentResetNanos.peekFirst() > WINDOW_NANOS) {
            recentResetNanos.removeFirst();
        }
        double windowSec = Math.min(elapsedSec, WINDOW_NANOS / 1_000_000_000.0);
        double recentRps = recentResetNanos.size() / Math.max(0.25, windowSec);

        String durationText = configuredDurationSeconds > 0
                ? String.format(Locale.ROOT, "%.1fs/%ds", elapsedSec, configuredDurationSeconds)
                : String.format(Locale.ROOT, "%.1fs", elapsedSec);
        String keyName = SeedQueue.benchmarkKey != null
                ? SeedQueue.benchmarkKey.getTranslatedKeyMessage().getString()
                : "B";

        return String.format(
                Locale.ROOT,
                "[BENCHMARK] %s | Resets: %d | Avg: %.2f RPS | 5s: %.2f RPS (Press %s to stop)",
                durationText,
                totalResets,
                avgRps,
                recentRps,
                keyName
        );
    }

    public static int getTotalResets() {
        return totalResets;
    }

    public static void clearLastBanner() {
        lastResultBanner = null;
    }

    @Nullable
    public static String getLastResultBanner() {
        return lastResultBanner;
    }
}
