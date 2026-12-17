package me.srmodport.seedqueue;

import me.contaria.speedrunapi.config.api.SpeedrunConfig;
import me.contaria.speedrunapi.config.api.annotations.Config;

/**
 * SeedQueue configuration integrated with SpeedrunAPI.
 * Covers all core queue, concurrency, wall-toggle/grid, FPS, and threading controls.
 */
public class SeedQueueConfig implements SpeedrunConfig {

    @Config.Category("queue")
    @Config.Numbers.Whole.Bounds(min = 0, max = 60)
    public int maxCapacity = 12;

    @Config.Category("queue")
    @Config.Numbers.Whole.Bounds(min = 1, max = 32)
    public int maxConcurrently = 2;

    @Config.Category("queue")
    @Config.Numbers.Whole.Bounds(min = 1, max = 32)
    public int maxConcurrentlyOnWall = 6;

    @Config.Category("queue")
    @Config.Numbers.Whole.Bounds(min = 1, max = 3)
    public int pregenChunkRadius = 2;

    @Config.Category("queue")
    @Config.Numbers.Whole.Bounds(min = 0, max = 100)
    public int maxWorldGenerationPercentage = 100;

    @Config.Category("queue")
    public boolean resumeOnFilledQueue = true;

    @Config.Category("wall")
    public boolean useWall = true;

    @Config.Category("wall")
    public boolean bypassWall = false;

    @Config.Category("wall")
    public boolean chunkmapOnly = false;

    @Config.Category("wall")
    public boolean freezeLockedPreviews = false;

    @Config.Category("wall")
    @Config.Numbers.Whole.Bounds(min = 1, max = 6)
    public int wallRows = 3;

    @Config.Category("wall")
    @Config.Numbers.Whole.Bounds(min = 1, max = 6)
    public int wallColumns = 3;

    @Config.Category("wall")
    @Config.Numbers.Whole.Bounds(min = 10, max = 240)
    public int wallFPS = 60;

    @Config.Category("wall")
    @Config.Numbers.Whole.Bounds(min = 1, max = 120)
    public int previewFPS = 15;

    @Config.Category("wall")
    @Config.Numbers.Whole.Bounds(min = 0, max = 300)
    public int benchmarkDurationSeconds = 30;

    @Config.Category("wall")
    @Config.Numbers.Whole.Bounds(min = 5, max = 30)
    public int autoTuneStepSeconds = 12;

    @Config.Category("threading")
    @Config.Numbers.Whole.Bounds(min = 0, max = 64)
    public int backgroundExecutorThreads = 0;

    @Config.Category("threading")
    @Config.Numbers.Whole.Bounds(min = 0, max = 64)
    public int wallExecutorThreads = 0;

    @Config.Category("threading")
    @Config.Numbers.Whole.Bounds(min = 1, max = 10)
    public int backgroundExecutorThreadPriority = Thread.MIN_PRIORITY;

    @Config.Category("threading")
    @Config.Numbers.Whole.Bounds(min = 1, max = 10)
    public int wallExecutorThreadPriority = Thread.NORM_PRIORITY - 1;

    @Config.Category("threading")
    @Config.Numbers.Whole.Bounds(min = 1, max = 10)
    public int serverThreadPriority = Thread.NORM_PRIORITY - 2;

    @Config.Category("threading")
    @Config.Numbers.Whole.Bounds(min = 1, max = 10)
    public int seedQueueThreadPriority = Thread.NORM_PRIORITY - 1;

    public SeedQueueConfig() {
        SeedQueue.config = this;
    }

    @Override
    public String modID() {
        return "seedqueue";
    }

    public boolean shouldUseWall() {
        return this.useWall && this.maxCapacity > 0;
    }

    public int getBackgroundExecutorThreads() {
        if (this.backgroundExecutorThreads > 0) {
            return this.backgroundExecutorThreads;
        }
        return Math.max(1, Runtime.getRuntime().availableProcessors() / 3);
    }

    public int getWallExecutorThreads() {
        if (this.wallExecutorThreads > 0) {
            return this.wallExecutorThreads;
        }
        return Math.max(2, Runtime.getRuntime().availableProcessors() - 2);
    }

    /**
     * Kept as no-op hooks because SpeedrunAPI handles JSON persistence automatically.
     */
    public void load() {
    }

    public void save() {
        try {
            me.contaria.speedrunapi.config.SpeedrunConfigAPI.getConfigContainer(this.modID()).save();
        } catch (Throwable t) {
            SeedQueue.LOGGER.warn("Failed to persist SeedQueue config via SpeedrunAPI", t);
        }
    }
}
