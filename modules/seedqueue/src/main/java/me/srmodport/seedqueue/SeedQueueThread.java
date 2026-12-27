package me.srmodport.seedqueue;

import me.srmodport.atum.AttemptTracker;
import me.srmodport.atum.Atum;
import net.minecraft.client.Minecraft;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelDataAndDimensions;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Background coordinator thread responsible for spawning, pausing, and resuming queued worlds.
 */
public final class SeedQueueThread extends Thread {
    public static final Object WORLD_CREATION_LOCK = new Object();

    private final Object lock = new Object();
    private final AtomicBoolean pinged = new AtomicBoolean();
    private volatile boolean running = true;

    SeedQueueThread() {
        super("SeedQueue Thread");
        this.setPriority(Math.max(Thread.MIN_PRIORITY, Math.min(Thread.MAX_PRIORITY, SeedQueue.config.seedQueueThreadPriority)));
    }

    @Override
    public void run() {
        while (this.running) {
            try {
                this.pinged.set(false);
                if (SeedQueue.shouldPauseGenerating()) {
                    this.pauseSeedQueueEntry();
                    continue;
                }
                boolean shouldResumeAfterFull = SeedQueue.shouldResumeAfterQueueFull();
                if (!SeedQueue.shouldGenerate() || shouldResumeAfterFull) {
                    boolean shouldResume = SeedQueue.shouldResumeGenerating();
                    if (!shouldResume && !SeedQueue.noLockedRemaining() && shouldResumeAfterFull) {
                        this.pauseSeedQueueEntry();
                        continue;
                    }
                    if (shouldResume && this.unpauseSeedQueueEntry()) {
                        continue;
                    }
                    synchronized (this.lock) {
                        if (this.pinged.get()) {
                            continue;
                        }
                        this.lock.wait();
                    }
                    continue;
                }

                if (this.unpauseSeedQueueEntry()) {
                    continue;
                }

                this.createSeedQueueEntry();
            } catch (Exception e) {
                SeedQueue.LOGGER.error("SeedQueue Thread encountered an error and is stopping", e);
                this.stopQueue();
            }
        }
    }

    private void pauseSeedQueueEntry() {
        // Pause from the back (newest / off-wall) first so front visible wall seeds finish uninterrupted.
        Optional<SeedQueueEntry> entry = SeedQueue.getLastEntryMatching(e -> !e.isLocked() && !e.isReady() && e.canPause());
        if (entry.isEmpty()) {
            entry = SeedQueue.getLastEntryMatching(e -> !e.isReady() && e.canPause());
        }
        entry.ifPresent(SeedQueueEntry::schedulePause);
    }

    private boolean unpauseSeedQueueEntry() {
        List<SeedQueueEntry> entries = SeedQueue.getEntries();
        for (SeedQueueEntry entry : entries) {
            if (entry.isLocked() && entry.tryToUnpause()) {
                return true;
            }
        }
        for (SeedQueueEntry entry : entries) {
            if (entry.tryToUnpause()) {
                return true;
            }
        }
        return false;
    }

    private void createSeedQueueEntry() {
        synchronized (WORLD_CREATION_LOCK) {
            if (!this.running) {
                return;
            }
            AttemptTracker.Type type = (SeedQueueBenchmark.isRunning() || SeedQueueAutoTuner.isRunning())
                    ? SeedQueue.BENCHMARK_RESETS
                    : (Atum.config.isSetSeed() ? AttemptTracker.SSG : AttemptTracker.RSG);
            String worldName = Atum.attemptTracker.incrementAndGetWorldName(type);

            Difficulty difficulty = Atum.config.hardcore ? Difficulty.HARD : Atum.config.difficulty;
            LevelSettings.DifficultySettings diffSettings = new LevelSettings.DifficultySettings(difficulty, Atum.config.hardcore, false);
            LevelSettings settings = new LevelSettings(
                    worldName,
                    GameType.SURVIVAL,
                    diffSettings,
                    false,
                    WorldDataConfiguration.DEFAULT
            );

            long seed = Atum.config.isSetSeed()
                    ? WorldOptions.parseSeed(Atum.config.seed).orElseGet(WorldOptions::randomSeed)
                    : WorldOptions.randomSeed();
            WorldOptions options = new WorldOptions(seed, Atum.config.generateStructures, Atum.config.bonusChest);

            Minecraft mc = Minecraft.getInstance();
            SeedQueueResourceCache.CachedResources cached = SeedQueueResourceCache.get();
            if (cached != null) {
                try {
                    LevelStorageSource.LevelStorageAccess access = mc.getLevelSource().createAccess(worldName);
                    LevelDataAndDimensions.WorldDataAndGenSettings dataAndGen = cached.createWorldData(settings, options);
                    // Invoke mc.doWorldLoad directly (matching WorldOpenFlows#createLevelFromExistingSettings)
                    // so SpeedRunIGT's WorldOpenFlowsMixin does not reset the active run timer for background seeds.
                    PackRepository packRepository = ServerPacksSource.createPackRepository(access);
                    CloseableResourceManager resourceManager = new WorldLoader.PackConfig(
                            packRepository,
                            dataAndGen.data().getDataConfiguration(),
                            false,
                            false
                    ).createResourceManager().getSecond();
                    WorldStem worldStem = new WorldStem(
                            resourceManager,
                            cached.serverResources(),
                            cached.registryAccess(),
                            dataAndGen
                    );
                    mc.doWorldLoad(access, packRepository, worldStem, Optional.empty(), true);
                    return;
                } catch (IOException e) {
                    SeedQueue.LOGGER.warn("Fast cached world creation failed for {}, falling back to createFreshLevel", worldName, e);
                }
            }

            mc.createWorldOpenFlows().createFreshLevel(
                    worldName,
                    settings,
                    options,
                    WorldPresets::createNormalWorldDimensions,
                    null
            );
        }
    }

    public void ping() {
        synchronized (this.lock) {
            this.pinged.set(true);
            this.lock.notifyAll();
        }
    }

    public void stopQueue() {
        this.running = false;
    }
}
