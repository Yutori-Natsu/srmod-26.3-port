package me.srmodport.seedqueue;

import me.srmodport.fastreset.FastReset;
import me.srmodport.worldpreview.WorldPreviewProperties;
import me.srmodport.worldpreview.WorldPreviewServer;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

/**
 * Holds a background-generating 26.3 IntegratedServer and all resources needed
 * to seamlessly adopt it in Minecraft#doWorldLoad or discard it via FastReset.
 */
public final class SeedQueueEntry {
    private final IntegratedServer server;
    private final LevelStorageSource.LevelStorageAccess storageAccess;
    private final PackRepository packRepository;
    private final WorldStem worldStem;
    private final Optional<GameRules> gameRules;
    private final LevelLoadTracker loadTracker;

    @Nullable
    private volatile WorldPreviewProperties previewProperties;

    private volatile boolean locked;
    private volatile boolean loaded;
    private volatile boolean discarded;
    private volatile boolean maxWorldGenerationReached;

    public SeedQueueEntry(
            IntegratedServer server,
            LevelStorageSource.LevelStorageAccess storageAccess,
            PackRepository packRepository,
            WorldStem worldStem,
            Optional<GameRules> gameRules,
            LevelLoadTracker loadTracker
    ) {
        this.server = server;
        this.storageAccess = storageAccess;
        this.packRepository = packRepository;
        this.worldStem = worldStem;
        this.gameRules = gameRules;
        this.loadTracker = loadTracker;

        ((SQMinecraftServer) server).seedQueue$setEntry(this);
        if (server instanceof WorldPreviewServer wpServer) {
            this.previewProperties = wpServer.worldpreview$getProperties();
        }
        HermesCompat.writeToWorldLog(server, "seedqueue_create", System.currentTimeMillis());
    }

    public IntegratedServer getServer() {
        return this.server;
    }

    public LevelStorageSource.LevelStorageAccess getStorageAccess() {
        return this.storageAccess;
    }

    public PackRepository getPackRepository() {
        return this.packRepository;
    }

    public WorldStem getWorldStem() {
        return this.worldStem;
    }

    public Optional<GameRules> getGameRules() {
        return this.gameRules;
    }

    public LevelLoadTracker getLoadTracker() {
        return this.loadTracker;
    }

    public @Nullable WorldPreviewProperties getPreviewProperties() {
        if (this.previewProperties == null && this.server instanceof WorldPreviewServer wpServer) {
            this.previewProperties = wpServer.worldpreview$getProperties();
        }
        return this.previewProperties;
    }

    public void setPreviewProperties(@Nullable WorldPreviewProperties previewProperties) {
        this.previewProperties = previewProperties;
    }

    public synchronized @Nullable WorldPreviewProperties detachPreviewProperties() {
        WorldPreviewProperties props = this.getPreviewProperties();
        this.previewProperties = null;
        return props;
    }

    public int getProgressPercentage() {
        if (this.server.isReady()) {
            return 100;
        }
        if (this.loadTracker.hasProgress()) {
            return Math.max(0, Math.min(100, Math.round(this.loadTracker.serverProgress() * 100.0F)));
        }
        return 0;
    }

    public boolean isReady() {
        return this.server.isReady();
    }

    public boolean isPaused() {
        return ((SQMinecraftServer) this.server).seedQueue$isPaused();
    }

    public boolean isScheduledToPause() {
        return ((SQMinecraftServer) this.server).seedQueue$isScheduledToPause();
    }

    public boolean shouldPause() {
        return ((SQMinecraftServer) this.server).seedQueue$shouldPause();
    }

    public void schedulePause() {
        ((SQMinecraftServer) this.server).seedQueue$schedulePause();
    }

    public boolean canPause() {
        return !this.isScheduledToPause() && !this.isPaused();
    }

    public void unpause() {
        ((SQMinecraftServer) this.server).seedQueue$unpause();
    }

    public boolean canUnpause() {
        return this.isScheduledToPause() || (this.isPaused() && !this.shouldPause());
    }

    public boolean tryToUnpause() {
        synchronized (this.server) {
            if (this.canUnpause()) {
                this.unpause();
                return true;
            }
            return false;
        }
    }

    public boolean isLocked() {
        return this.locked;
    }

    public boolean lock() {
        if (!this.locked) {
            this.locked = true;
            HermesCompat.writeToWorldLog(this.server, "seedqueue_lock", System.currentTimeMillis());
            SeedQueue.ping();
            return true;
        }
        return false;
    }

    public boolean unlock() {
        if (this.locked) {
            this.locked = false;
            SeedQueue.ping();
            return true;
        }
        return false;
    }

    public boolean isLoaded() {
        return this.loaded;
    }

    public boolean isDiscarded() {
        return this.discarded;
    }

    public boolean isMaxWorldGenerationReached() {
        return this.maxWorldGenerationReached;
    }

    public void setMaxWorldGenerationReached() {
        this.maxWorldGenerationReached = true;
    }

    public synchronized void load() {
        synchronized (this.server) {
            if (this.discarded) {
                throw new IllegalStateException("Cannot load discarded SeedQueueEntry: " + this.storageAccess.getLevelId());
            }
            this.loaded = true;
            WorldPreviewProperties preview = this.previewProperties;
            if (preview != null) {
                SeedQueue.scheduleTaskOnClientThread(preview::close);
            }
            this.unpause();
        }
    }

    public synchronized void discard() {
        synchronized (this.server) {
            if (this.discarded) {
                return;
            }
            this.discarded = true;
            HermesCompat.writeToWorldLog(this.server, "seedqueue_discard", System.currentTimeMillis());
            FastReset.fastReset(this.server);
            this.unpause();
            WorldPreviewProperties preview = this.getPreviewProperties();
            if (preview != null) {
                preview.kill();
                SeedQueue.scheduleTaskOnClientThread(preview::close);
            } else {
                this.server.halt(false);
            }
        }
    }
}
