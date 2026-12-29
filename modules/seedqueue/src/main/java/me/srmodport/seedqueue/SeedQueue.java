package me.srmodport.seedqueue;

import com.mojang.blaze3d.platform.InputConstants;
import me.srmodport.atum.AttemptTracker;
import me.srmodport.seedqueue.gui.SeedQueueWallScreen;
import me.srmodport.worldpreview.PreviewRendererPool;
import me.srmodport.worldpreview.PreviewTargetPool;
import me.srmodport.worldpreview.WorldPreview;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Predicate;

/**
 * Main SeedQueue controller for Minecraft 26.3.
 */
public final class SeedQueue implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("SeedQueue");
    private static final Object LOCK = new Object();

    public static SeedQueueConfig config = new SeedQueueConfig();
    public static final AttemptTracker.Type BENCHMARK_RESETS = new AttemptTracker.Type("Benchmark Reset #", "benchmark-resets.txt");

    public static KeyMapping playKey;
    public static KeyMapping resetKey;
    public static KeyMapping lockKey;
    public static KeyMapping resetAllKey;
    public static KeyMapping playNextLockKey;
    public static KeyMapping benchmarkKey;
    public static KeyMapping autoTuneKey;

    private static final Queue<Runnable> CLIENT_TASKS = new LinkedBlockingQueue<>();
    private static final Queue<SeedQueueEntry> SEED_QUEUE = new LinkedBlockingQueue<>();

    @Nullable
    private static volatile SeedQueueThread thread;
    @Nullable
    public static SeedQueueEntry currentEntry;

    @Override
    public void onInitializeClient() {
        config.load();
        HermesCompat.init();

        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("seedqueue", "seedqueue"));
        playKey = new KeyMapping(
                "key.seedqueue.play", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.getValue(), category
        );
        resetKey = new KeyMapping(
                "key.seedqueue.reset", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.getValue(), category
        );
        lockKey = new KeyMapping(
                "key.seedqueue.lock", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.getValue(), category
        );
        resetAllKey = new KeyMapping(
                "key.seedqueue.reset_all", InputConstants.Type.KEYBOARD, InputConstants.KEY_R, category
        );
        playNextLockKey = new KeyMapping(
                "key.seedqueue.play_next_lock", InputConstants.Type.KEYBOARD, InputConstants.KEY_P, category
        );
        benchmarkKey = new KeyMapping(
                "key.seedqueue.benchmark", InputConstants.Type.KEYBOARD, InputConstants.KEY_B, category
        );
        autoTuneKey = new KeyMapping(
                "key.seedqueue.auto_tune", InputConstants.Type.KEYBOARD, InputConstants.KEY_T, category
        );

        // Route WorldPreviewProperties created by queued servers directly to their SeedQueueEntry
        WorldPreview.setExternalPropertiesConsumer(props -> {
            MinecraftServer server = props.getServer();
            if (server instanceof SQMinecraftServer sqServer && sqServer.seedQueue$inQueue()) {
                sqServer.seedQueue$getEntry().ifPresent(entry -> entry.setPreviewProperties(props));
            } else {
                WorldPreview.freezePreview = false;
                WorldPreview.setActivePreviewFromAnyThread(props);
            }
        });

        // Skip expensive chunk packet serialization for queued servers when chunkmapOnly mode is enabled
        WorldPreview.setChunkCapturePredicate(server -> {
            if (server instanceof SQMinecraftServer sqServer && sqServer.seedQueue$inQueue()) {
                return !config.chunkmapOnly;
            }
            return true;
        });

        // Drive Wall 3D previews cleanly during GameRenderer#extract BEFORE GUI extraction
        WorldPreview.setPreGuiRenderHook(SeedQueueWallScreen::renderPreviewsPreGui);
    }

    public static List<KeyMapping> getKeyMappings() {
        List<KeyMapping> keys = new ArrayList<>(7);
        if (playKey != null) keys.add(playKey);
        if (resetKey != null) keys.add(resetKey);
        if (lockKey != null) keys.add(lockKey);
        if (resetAllKey != null) keys.add(resetAllKey);
        if (playNextLockKey != null) keys.add(playNextLockKey);
        if (benchmarkKey != null) keys.add(benchmarkKey);
        if (autoTuneKey != null) keys.add(autoTuneKey);
        return keys;
    }

    public static boolean playNextLocked() {
        Optional<SeedQueueEntry> locked = getEntryMatching(SeedQueueEntry::isLocked);
        if (locked.isPresent()) {
            playEntry(locked.get());
            return true;
        }
        return false;
    }

    public static void start() {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) {
            throw new IllegalStateException("Tried to start SeedQueue off-thread!");
        }
        synchronized (LOCK) {
            if (thread != null || !shouldStart()) {
                return;
            }
            config.load();
            LOGGER.info("Starting SeedQueue (capacity={}, concurrent={}/{})",
                    config.maxCapacity, config.maxConcurrently, config.maxConcurrentlyOnWall);
            thread = new SeedQueueThread();
            thread.start();
        }
    }

    private static boolean shouldStart() {
        return config.maxCapacity > 0 && (config.maxConcurrently > 0 || config.shouldUseWall());
    }

    public static void stop() {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) {
            throw new IllegalStateException("Tried to stop SeedQueue off-thread!");
        }
        SeedQueueBenchmark.stop(true);
        SeedQueueAutoTuner.cancel();
        SeedQueueThread active = thread;
        if (active == null) {
            return;
        }
        LOGGER.info("Stopping SeedQueue...");
        active.stopQueue();
        active.ping();
        try {
            active.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        thread = null;
        clear();
        LOGGER.info("SeedQueue stopped.");
    }

    private static void clear() {
        List<SeedQueueEntry> toDiscard;
        synchronized (LOCK) {
            if (currentEntry != null && !currentEntry.isLoaded()) {
                currentEntry.discard();
            }
            currentEntry = null;
            toDiscard = new ArrayList<>(SEED_QUEUE);
            SEED_QUEUE.clear();
        }
        for (SeedQueueEntry entry : toDiscard) {
            entry.discard();
        }
        runClientThreadTasks();
        SeedQueueExecutorWrapper.shutdownExecutors();
        PreviewTargetPool.clear();
        PreviewRendererPool.clear();
        SeedQueueResourceCache.clear();
    }

    public static boolean playEntry() {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) {
            throw new IllegalStateException("Tried to play SeedQueueEntry off-thread!");
        }
        synchronized (LOCK) {
            currentEntry = SEED_QUEUE.poll();
        }
        if (currentEntry == null) {
            return false;
        }
        ping();
        play(mc);
        return true;
    }

    public static void playEntry(@NotNull SeedQueueEntry entry) {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) {
            throw new IllegalStateException("Tried to play SeedQueueEntry off-thread!");
        }
        synchronized (LOCK) {
            if (!SEED_QUEUE.remove(entry)) {
                throw new IllegalStateException("Selected SeedQueueEntry is not in the queue!");
            }
            currentEntry = entry;
        }
        ping();
        play(mc);
    }

    private static void play(Minecraft mc) {
        SeedQueueEntry entry = currentEntry;
        if (entry == null) {
            return;
        }
        try {
            // Re-enable normal saving now that the player is actually entering this queued world.
            for (net.minecraft.server.level.ServerLevel level : entry.getServer().getAllLevels()) {
                if (level != null) {
                    level.noSave = false;
                }
            }
            SpeedRunIGTCompat.onEnterQueuedWorld(entry);
            boolean entryWasReady = entry.isReady();
            me.srmodport.worldpreview.WorldPreviewProperties preview = entry.detachPreviewProperties();
            if (!entryWasReady && preview != null && !preview.isKilled() && preview.getRenderTarget() != null) {
                // Match 1.16.1 SeedQueue's smoothTransition: only adopt preview onto LevelLoadingScreen
                // when entering a world that is still generating; ready worlds transition cleanly straight
                // into the live world without flashing a fullscreen preview.
                WorldPreview.adoptActivePreview(preview);
            } else {
                if (preview != null) {
                    preview.close();
                }
                WorldPreview.clearActivePreview();
            }
            mc.doWorldLoad(
                    entry.getStorageAccess(),
                    entry.getPackRepository(),
                    entry.getWorldStem(),
                    entry.getGameRules(),
                    true
            );
        } finally {
            currentEntry = null;
        }
    }

    public static void add(SeedQueueEntry entry) {
        synchronized (LOCK) {
            SEED_QUEUE.add(Objects.requireNonNull(entry));
        }
        ping();
    }

    public static void discard(SeedQueueEntry entry) {
        entry.discard();
        synchronized (LOCK) {
            SEED_QUEUE.remove(entry);
        }
        ping();
    }

    public static void discardAll(List<SeedQueueEntry> entries) {
        if (entries.isEmpty()) {
            return;
        }
        for (SeedQueueEntry entry : entries) {
            entry.discard();
        }
        synchronized (LOCK) {
            SEED_QUEUE.removeAll(entries);
        }
        ping();
    }

    public static Optional<SeedQueueEntry> getEntryMatching(Predicate<SeedQueueEntry> predicate) {
        for (SeedQueueEntry entry : SEED_QUEUE) {
            if (predicate.test(entry)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /**
     * Scans from the back (newest / off-wall) of the queue toward the front so pause throttling
     * suspends newest background worlds first and lets front/visible wall worlds finish first.
     */
    public static Optional<SeedQueueEntry> getLastEntryMatching(Predicate<SeedQueueEntry> predicate) {
        List<SeedQueueEntry> snapshot = new ArrayList<>(SEED_QUEUE);
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            SeedQueueEntry entry = snapshot.get(i);
            if (predicate.test(entry)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    public static List<SeedQueueEntry> getEntries() {
        return new ArrayList<>(SEED_QUEUE);
    }

    public static boolean isFull() {
        return SEED_QUEUE.size() >= config.maxCapacity;
    }

    public static boolean allMaxWorldGenerationReached() {
        for (SeedQueueEntry entry : SEED_QUEUE) {
            if (!entry.isMaxWorldGenerationReached() && !entry.isLocked()) {
                return false;
            }
        }
        return true;
    }

    public static boolean noLockedRemaining() {
        for (SeedQueueEntry entry : SEED_QUEUE) {
            if (entry.isLocked() && !entry.isReady()) {
                return false;
            }
        }
        return true;
    }

    public static boolean shouldGenerate() {
        synchronized (LOCK) {
            return getGeneratingCount(false) < getMaxGeneratingCount() && !isFull();
        }
    }

    public static boolean shouldResumeGenerating() {
        synchronized (LOCK) {
            return getGeneratingCount(false) < getMaxGeneratingCount();
        }
    }

    public static boolean shouldResumeAfterQueueFull() {
        synchronized (LOCK) {
            return config.resumeOnFilledQueue && isFull() && allMaxWorldGenerationReached();
        }
    }

    public static boolean shouldPauseGenerating() {
        synchronized (LOCK) {
            return getGeneratingCount(true) > getMaxGeneratingCount();
        }
    }

    private static long getGeneratingCount(boolean treatScheduledAsPaused) {
        long count = 0;
        for (SeedQueueEntry entry : SEED_QUEUE) {
            if (!(entry.isPaused() || entry.isReady() || (treatScheduledAsPaused && entry.isScheduledToPause()))) {
                count++;
            }
        }
        MinecraftServer mainServer = Minecraft.getInstance().getSingleplayerServer();
        if (!config.shouldUseWall() && (mainServer == null || !mainServer.isReady())) {
            count++;
        }
        return count;
    }

    private static int getMaxGeneratingCount() {
        return isOnWall() ? config.maxConcurrentlyOnWall : config.maxConcurrently;
    }

    public static boolean isActive() {
        return thread != null;
    }

    public static boolean inQueue() {
        return Thread.currentThread() instanceof SeedQueueThread;
    }

    public static boolean isOnWall() {
        Screen screen = Minecraft.getInstance().gui.screen();
        return screen instanceof SeedQueueWallScreen;
    }

    public static void ping() {
        SeedQueueThread active = thread;
        if (active != null) {
            active.ping();
        }
    }

    public static void scheduleTaskOnClientThread(Runnable runnable) {
        CLIENT_TASKS.add(runnable);
    }

    public static void runClientThreadTasks() {
        Runnable runnable;
        while ((runnable = CLIENT_TASKS.poll()) != null) {
            runnable.run();
        }
    }
}
