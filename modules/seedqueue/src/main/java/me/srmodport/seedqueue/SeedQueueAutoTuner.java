package me.srmodport.seedqueue;

import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewProperties;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Automatic Wall RPS parameter optimizer for SeedQueue 26.3.
 *
 * <p>Uses a two-phase coarse-to-fine live benchmark sweep on the Wall Screen:
 * <ol>
 *   <li>Phase 1 (Coarse): Sweeps 4 candidate {@code maxConcurrentlyOnWall} values bounded by host CPU threads
 *       and JVM max heap ({@code -Xmx}).</li>
 *   <li>Phase 2 (Fine): Refines {@code best - 1} and {@code best + 1} (plus one hill-climb step if still rising)
 *       around the coarse winner to pinpoint the exact integer sweet spot.</li>
 *   <li>Apply & Persist: Automatically applies optimal {@code maxConcurrentlyOnWall}, {@code maxCapacity},
 *       and {@code maxConcurrently} (in-world) and saves them via SpeedrunAPI.</li>
 * </ol>
 * Cancelling mid-run cleanly restores the user's original configuration.</p>
 */
public final class SeedQueueAutoTuner {
    private static final long WARMUP_NANOS = 3_000_000_000L;
    private static final long PREVIEW_READY_FALLBACK_NANOS = 1_000_000_000L;

    private enum Stage {
        IDLE,
        COARSE_WARMUP,
        COARSE_MEASURE,
        FINE_WARMUP,
        FINE_MEASURE
    }

    private static volatile Stage stage = Stage.IDLE;

    // Original user settings (restored on cancel)
    private static int origMaxConcurrentlyOnWall;
    private static int origMaxCapacity;
    private static int origMaxConcurrently;

    // Hardware bounds
    private static int hostCores;
    private static int minCandidate;
    private static int maxCandidate;
    private static int stepDurationSec;

    // Sweep state
    private static final Deque<Integer> pendingCandidates = new ArrayDeque<>();
    private static final TreeMap<Integer, Double> measuredRps = new TreeMap<>();
    private static final Set<SeedQueueEntry> ignoredEntries = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Map<SeedQueueEntry, Long> firstReadyNanos = new IdentityHashMap<>();

    private static int currentCandidate;
    private static int completedSteps;
    private static int estimatedTotalSteps;
    private static long phaseStartNanos;
    private static int currentStepResets;
    private static int fineHillClimbUsed;

    @Nullable
    private static volatile String lastResultBanner;

    private SeedQueueAutoTuner() {
    }

    public static boolean isRunning() {
        return stage != Stage.IDLE;
    }

    public static void toggle() {
        if (isRunning()) {
            cancel();
        } else {
            start();
        }
    }

    public static void start() {
        if (SeedQueueBenchmark.isRunning()) {
            SeedQueueBenchmark.stop(true);
        }
        SeedQueueBenchmark.clearLastBanner();

        hostCores = Math.max(2, Runtime.getRuntime().availableProcessors());
        long maxHeapMB = Math.max(512L, Runtime.getRuntime().maxMemory() / (1024L * 1024L));
        int ramCap = (int) Math.max(2L, Math.min(32L, maxHeapMB / 280L));

        origMaxConcurrentlyOnWall = SeedQueue.config.maxConcurrentlyOnWall;
        origMaxCapacity = SeedQueue.config.maxCapacity;
        origMaxConcurrently = SeedQueue.config.maxConcurrently;

        stepDurationSec = Math.max(5, Math.min(30, SeedQueue.config.autoTuneStepSeconds));
        maxCandidate = Math.max(2, Math.min(32, Math.min(ramCap, Math.max(4, (int) Math.round(hostCores * 0.75)))));
        minCandidate = Math.max(1, Math.min(maxCandidate, Math.max(1, hostCores / 4)));

        pendingCandidates.clear();
        measuredRps.clear();
        ignoredEntries.clear();
        firstReadyNanos.clear();
        lastResultBanner = null;
        completedSteps = 0;
        fineHillClimbUsed = 0;

        // Build 3-4 evenly spaced coarse candidates covering [minCandidate .. maxCandidate]
        List<Integer> coarse = buildCoarseCandidates(minCandidate, maxCandidate);
        pendingCandidates.addAll(coarse);
        estimatedTotalSteps = coarse.size() + (maxCandidate - minCandidate >= 4 ? 2 : 0);

        SeedQueue.LOGGER.info(
                "SeedQueue Auto-Tuner started (cores={}, maxHeap={}MB, ramCap={}, range=[{}..{}], coarse={}, step={}s, radius={})",
                hostCores, maxHeapMB, ramCap, minCandidate, maxCandidate, coarse, stepDurationSec, SeedQueue.config.pregenChunkRadius
        );

        beginNextCandidate(true);
    }

    public static void cancel() {
        if (!isRunning()) {
            return;
        }
        stage = Stage.IDLE;
        SeedQueue.config.maxConcurrentlyOnWall = origMaxConcurrentlyOnWall;
        SeedQueue.config.maxCapacity = origMaxCapacity;
        SeedQueue.config.maxConcurrently = origMaxConcurrently;
        SeedQueue.ping();

        pendingCandidates.clear();
        ignoredEntries.clear();
        firstReadyNanos.clear();

        String keyName = getKeyName();
        lastResultBanner = String.format(
                Locale.ROOT,
                "[AUTO-TUNE CANCELLED] Restored onWall=%d, cap=%d (Press %s to run again)",
                origMaxConcurrentlyOnWall, origMaxCapacity, keyName
        );
        SeedQueue.LOGGER.info("SeedQueue Auto-Tuner cancelled; restored onWall={}, cap={}",
                origMaxConcurrentlyOnWall, origMaxCapacity);
    }

    public static void tickOnWall() {
        Stage cur = stage;
        if (cur == Stage.IDLE) {
            return;
        }

        long now = System.nanoTime();
        long elapsedNanos = now - phaseStartNanos;
        boolean isWarmup = (cur == Stage.COARSE_WARMUP || cur == Stage.FINE_WARMUP);

        // Drain ready unlocked entries on the visible wall (same gating as SeedQueueBenchmark)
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
            if (!isWarmup) {
                currentStepResets++;
            }
        }

        if (isWarmup) {
            if (elapsedNanos >= WARMUP_NANOS) {
                currentStepResets = 0;
                phaseStartNanos = now;
                stage = (cur == Stage.COARSE_WARMUP) ? Stage.COARSE_MEASURE : Stage.FINE_MEASURE;
            }
            return;
        }

        double elapsedSec = elapsedNanos / 1_000_000_000.0;
        if (elapsedSec >= stepDurationSec) {
            double rps = currentStepResets / Math.max(0.1, elapsedSec);
            measuredRps.put(currentCandidate, rps);
            completedSteps++;
            SeedQueue.LOGGER.info(
                    "SeedQueue Auto-Tuner step {}/{}: onWall={} -> {} resets in {}s = {} RPS",
                    completedSteps, Math.max(completedSteps, estimatedTotalSteps),
                    currentCandidate, currentStepResets,
                    String.format(Locale.ROOT, "%.1f", elapsedSec),
                    String.format(Locale.ROOT, "%.2f", rps)
            );

            if (!pendingCandidates.isEmpty()) {
                beginNextCandidate(cur == Stage.COARSE_MEASURE);
            } else if (cur == Stage.COARSE_MEASURE) {
                enqueueFineCandidates();
                if (!pendingCandidates.isEmpty()) {
                    estimatedTotalSteps = completedSteps + pendingCandidates.size();
                    beginNextCandidate(false);
                } else {
                    finishAndApply();
                }
            } else {
                // Fine stage finished: if the peak moved to a new untested neighbor, allow 1 hill-climb step
                int bestC = getBestCandidate();
                if (fineHillClimbUsed < 1) {
                    int next = -1;
                    if (bestC > minCandidate && !measuredRps.containsKey(bestC - 1) && bestC == currentCandidate) {
                        next = bestC - 1;
                    } else if (bestC < maxCandidate && !measuredRps.containsKey(bestC + 1) && bestC == currentCandidate) {
                        next = bestC + 1;
                    }
                    if (next > 0) {
                        fineHillClimbUsed++;
                        pendingCandidates.add(next);
                        estimatedTotalSteps = completedSteps + 1;
                        beginNextCandidate(false);
                        return;
                    }
                }
                finishAndApply();
            }
        }
    }

    private static void beginNextCandidate(boolean isCoarse) {
        Integer next = pendingCandidates.pollFirst();
        if (next == null) {
            finishAndApply();
            return;
        }
        currentCandidate = next;
        currentStepResets = 0;
        ignoredEntries.clear();
        firstReadyNanos.clear();

        int wallTiles = Math.max(1, SeedQueue.config.wallRows * SeedQueue.config.wallColumns);
        SeedQueue.config.maxConcurrentlyOnWall = currentCandidate;
        SeedQueue.config.maxCapacity = Math.min(60, Math.max(wallTiles, currentCandidate + Math.max(4, Math.min(8, wallTiles))));

        // Discard unlocked entries from prior candidate so carryover doesn't skew RPS
        for (SeedQueueEntry entry : SeedQueue.getEntries()) {
            if (!entry.isLocked()) {
                ignoredEntries.add(entry);
                SeedQueue.discard(entry);
            }
        }

        phaseStartNanos = System.nanoTime();
        stage = isCoarse ? Stage.COARSE_WARMUP : Stage.FINE_WARMUP;
        SeedQueue.ping();
    }

    private static void enqueueFineCandidates() {
        int bestC = getBestCandidate();
        if (bestC - 1 >= minCandidate && !measuredRps.containsKey(bestC - 1)) {
            pendingCandidates.add(bestC - 1);
        }
        if (bestC + 1 <= maxCandidate && !measuredRps.containsKey(bestC + 1)) {
            pendingCandidates.add(bestC + 1);
        }
    }

    private static void finishAndApply() {
        stage = Stage.IDLE;
        int bestC = getBestCandidate();
        double bestRps = measuredRps.getOrDefault(bestC, 0.0);

        int wallTiles = Math.max(1, SeedQueue.config.wallRows * SeedQueue.config.wallColumns);
        int optimalCapacity = Math.min(60, Math.max(wallTiles, bestC + Math.max(4, Math.min(8, wallTiles))));
        int optimalInWorld = Math.max(1, Math.min(bestC, Math.max(1, hostCores / 6)));

        SeedQueue.config.maxConcurrentlyOnWall = bestC;
        SeedQueue.config.maxCapacity = optimalCapacity;
        SeedQueue.config.maxConcurrently = optimalInWorld;
        SeedQueue.config.save();
        SeedQueue.ping();

        StringBuilder curve = new StringBuilder();
        for (Map.Entry<Integer, Double> e : measuredRps.entrySet()) {
            if (curve.length() > 0) {
                curve.append(", ");
            }
            curve.append("c").append(e.getKey()).append("=")
                    .append(String.format(Locale.ROOT, "%.2f", e.getValue()));
            if (e.getKey() == bestC) {
                curve.append("*");
            }
        }

        lastResultBanner = String.format(
                Locale.ROOT,
                "[AUTO-TUNE APPLIED] onWall=%d, cap=%d, inWorld=%d (%.2f RPS) | %s",
                bestC, optimalCapacity, optimalInWorld, bestRps, curve
        );

        SeedQueue.LOGGER.info(
                "SeedQueue Auto-Tuner DONE & SAVED: maxConcurrentlyOnWall={}, maxCapacity={}, maxConcurrently={} ({} RPS) | curve: {}",
                bestC, optimalCapacity, optimalInWorld, String.format(Locale.ROOT, "%.2f", bestRps), curve
        );

        pendingCandidates.clear();
        ignoredEntries.clear();
        firstReadyNanos.clear();
    }

    private static int getBestCandidate() {
        int bestC = origMaxConcurrentlyOnWall;
        double bestRps = -1.0;
        for (Map.Entry<Integer, Double> e : measuredRps.entrySet()) {
            // Tie-break in favor of lower concurrency (less RAM & smoother frame times)
            if (e.getValue() > bestRps + 0.01) {
                bestRps = e.getValue();
                bestC = e.getKey();
            }
        }
        return bestC;
    }

    private static List<Integer> buildCoarseCandidates(int minC, int maxC) {
        List<Integer> list = new ArrayList<>(4);
        if (maxC - minC <= 3) {
            for (int c = minC; c <= maxC; c++) {
                list.add(c);
            }
            return list;
        }
        int points = 4;
        for (int i = 0; i < points; i++) {
            int c = minC + (int) Math.round((maxC - minC) * (i / (double) (points - 1)));
            if (list.isEmpty() || list.get(list.size() - 1) != c) {
                list.add(c);
            }
        }
        return list;
    }

    public static void clearLastBanner() {
        lastResultBanner = null;
    }

    @Nullable
    public static String getOverlayText() {
        Stage cur = stage;
        if (cur == Stage.IDLE) {
            return lastResultBanner;
        }
        long now = System.nanoTime();
        double elapsedSec = Math.max(0.001, (now - phaseStartNanos) / 1_000_000_000.0);
        int stepNum = completedSteps + 1;
        int totalSteps = Math.max(stepNum, estimatedTotalSteps);
        String keyName = getKeyName();

        String bestText = "";
        if (!measuredRps.isEmpty()) {
            int bestC = getBestCandidate();
            bestText = String.format(Locale.ROOT, " | Best: c=%d (%.2f RPS)", bestC, measuredRps.get(bestC));
        }

        if (cur == Stage.COARSE_WARMUP || cur == Stage.FINE_WARMUP) {
            return String.format(
                    Locale.ROOT,
                    "[AUTO-TUNE %d/%d] Warmup onWall=%d (%.1fs/3.0s)%s | %s:Cancel",
                    stepNum, totalSteps, currentCandidate, Math.min(3.0, elapsedSec), bestText, keyName
            );
        }

        double curRps = currentStepResets / elapsedSec;
        return String.format(
                Locale.ROOT,
                "[AUTO-TUNE %d/%d] Testing onWall=%d (%.1fs/%ds) | Cur: %.2f RPS%s | %s:Cancel",
                stepNum, totalSteps, currentCandidate, Math.min(stepDurationSec, elapsedSec), stepDurationSec, curRps, bestText, keyName
        );
    }

    private static String getKeyName() {
        return SeedQueue.autoTuneKey != null
                ? SeedQueue.autoTuneKey.getTranslatedKeyMessage().getString()
                : "T";
    }
}
