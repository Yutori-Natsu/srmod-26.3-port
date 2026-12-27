package me.srmodport.seedqueue.mixin.server;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.srmodport.seedqueue.SQMinecraftServer;
import me.srmodport.seedqueue.SeedQueue;
import me.srmodport.seedqueue.SeedQueueEntry;
import me.srmodport.seedqueue.SeedQueueExecutorWrapper;
import me.srmodport.seedqueue.SeedQueueResourceCache;
import me.srmodport.worldpreview.WorldPreviewServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.phys.Vec3;
import net.minecraft.server.level.ChunkLoadCounter;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.level.progress.LevelLoadListener;
import net.minecraft.util.Crypt;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.security.KeyPair;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin implements SQMinecraftServer {

    @Mutable
    @Shadow
    @Final
    private Executor executor;

    @Shadow
    @Final
    protected LevelStorageSource.LevelStorageAccess storageSource;

    @Shadow
    @Final
    private Thread serverThread;

    @Shadow
    @Final
    private LevelLoadListener levelLoadListener;

    @Shadow
    @Nullable
    private KeyPair keyPair;

    @Shadow
    private volatile boolean isReady;

    @Shadow
    public abstract boolean isRunning();

    @Shadow
    public abstract Iterable<ServerLevel> getAllLevels();

    @Unique
    @Nullable
    private static volatile KeyPair seedQueue$cachedKeyPair;

    @Unique
    @Nullable
    private CompletableFuture<SeedQueueEntry> seedQueue$entry;

    @Unique
    private volatile boolean seedQueue$pauseScheduled;

    @Unique
    private volatile boolean seedQueue$paused;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void seedQueue$initQueuedServer(CallbackInfo ci) {
        if (SeedQueue.inQueue()) {
            this.executor = new SeedQueueExecutorWrapper(this.executor);
            this.seedQueue$entry = new CompletableFuture<>();
            this.serverThread.setPriority(Math.max(Thread.MIN_PRIORITY, Math.min(Thread.MAX_PRIORITY, SeedQueue.config.serverThreadPriority)));
        }
        String levelId = this.storageSource.getLevelId();
        this.serverThread.setName(this.serverThread.getName() + " [" + levelId + "]");
    }

    @WrapWithCondition(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/item/crafting/RecipeManager;finalizeRecipeLoading(Lnet/minecraft/world/flag/FeatureFlagSet;)V"
            )
    )
    private boolean seedQueue$skipRedundantRecipeFinalize(RecipeManager recipeManager, FeatureFlagSet enabledFeatures) {
        // SeedQueueResourceCache reuses the already-finalized shared RecipeManager across queued servers.
        return !SeedQueue.inQueue() || SeedQueueResourceCache.get() == null;
    }

    @Inject(method = "initializeKeyPair", at = @At("HEAD"), cancellable = true)
    private void seedQueue$reuseCachedKeyPairInQueue(CallbackInfo ci) {
        if (!this.seedQueue$inQueue()) {
            return;
        }
        KeyPair cached = seedQueue$cachedKeyPair;
        if (cached == null) {
            synchronized (MinecraftServerMixin.class) {
                cached = seedQueue$cachedKeyPair;
                if (cached == null) {
                    try {
                        cached = Crypt.generateKeyPair();
                        seedQueue$cachedKeyPair = cached;
                    } catch (Exception ignored) {
                        return;
                    }
                }
            }
        }
        this.keyPair = cached;
        ci.cancel();
    }

    @Inject(method = "createLevels", at = @At("TAIL"))
    private void seedQueue$disableLevelSavingWhileQueued(CallbackInfo ci) {
        if (!this.seedQueue$inQueue()) {
            return;
        }
        for (ServerLevel level : this.getAllLevels()) {
            if (level != null) {
                level.noSave = true;
            }
        }
    }

    @Inject(method = "saveAllChunks", at = @At("HEAD"), cancellable = true)
    private void seedQueue$skipInitialSaveInQueue(boolean silent, boolean flush, boolean force, CallbackInfoReturnable<Boolean> cir) {
        if (this.seedQueue$inQueue()) {
            cir.setReturnValue(false);
        }
    }

    @WrapOperation(
            method = "prepareLevels",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ChunkLoadCounter;track(Lnet/minecraft/server/level/ServerLevel;Ljava/lang/Runnable;)V"
            )
    )
    private void seedQueue$pregenerateSpawnChunksInQueue(ChunkLoadCounter instance, ServerLevel level, Runnable runnable, Operation<Void> original) {
        if (this.seedQueue$inQueue() && level.dimension() == Level.OVERWORLD) {
            // Center pregen on the exact PlayerSpawnFinder spawn chunk (if precomputed by WorldPreview)
            // so even at pregenChunkRadius=1 the player stands in the center of the 3x3 ring instead of on
            // an edge chunk staring into ungenerated void.
            BlockPos centerPos = level.getServer().getWorldData().overworldData().getRespawnData().pos();
            if (level.getServer() instanceof WorldPreviewServer wpServer) {
                Vec3 exactSpawn = wpServer.worldpreview$peekPrecomputedSpawnPos();
                if (exactSpawn != null) {
                    centerPos = BlockPos.containing(exactSpawn);
                }
            }
            ChunkPos spawnChunk = ChunkPos.containing(centerPos);
            this.levelLoadListener.updateFocus(level.dimension(), spawnChunk);
            int radius = Math.max(1, Math.min(3, SeedQueue.config.pregenChunkRadius));
            original.call(instance, level, (Runnable) () -> {
                runnable.run();
                level.getChunkSource().addTicketAndLoadWithRadius(TicketType.PLAYER_SPAWN, spawnChunk, radius);
            });
            return;
        }
        original.call(instance, level, runnable);
    }

    @Inject(
            method = "prepareLevels",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/MinecraftServer;waitUntilNextTick()V",
                    shift = At.Shift.AFTER
            )
    )
    private void seedQueue$pauseDuringPrepareLevels(CallbackInfo ci) {
        this.seedQueue$tryPausingServer();
    }

    @Inject(
            method = "runServer",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/MinecraftServer;initServer()Z",
                    shift = At.Shift.AFTER
            )
    )
    private void seedQueue$pauseWhenReady(CallbackInfo ci) {
        if (!this.seedQueue$inQueue()) {
            return;
        }
        if (!this.isRunning() || this.seedQueue$isDiscarded()) {
            this.seedQueue$entry = null;
            return;
        }
        // In MC 26.3, vanilla only sets isReady = true at the end of tick 1 (after runServer's loop starts).
        // Mark isReady = true immediately after initServer() so entry.isReady() is true, seedQueue$tryPausingServer()
        // actually suspends this server thread at 0% CPU and 0 ticks (instead of running 20 TPS in the background!),
        // and SeedQueue.getGeneratingCount() frees this concurrency slot for the next world immediately.
        this.isReady = true;
        SeedQueue.LOGGER.info("SeedQueue world ready: {}", this.storageSource.getLevelId());
        this.seedQueue$tryPausingServer();
        if (!this.seedQueue$isDiscarded() && this.isRunning()) {
            for (ServerLevel level : this.getAllLevels()) {
                if (level != null) {
                    level.noSave = false;
                }
            }
        }
        this.seedQueue$entry = null;
    }

    @Override
    public Optional<SeedQueueEntry> seedQueue$getEntry() {
        return Optional.ofNullable(this.seedQueue$entry).map(CompletableFuture::join);
    }

    @Override
    public void seedQueue$setEntry(SeedQueueEntry entry) {
        if (this.seedQueue$entry != null) {
            this.seedQueue$entry.complete(entry);
        }
    }

    @Override
    public boolean seedQueue$inQueue() {
        return this.seedQueue$entry != null;
    }

    @Override
    public boolean seedQueue$shouldPause() {
        CompletableFuture<SeedQueueEntry> future = this.seedQueue$entry;
        if (future == null) {
            return false;
        }
        SeedQueueEntry entry = future.join();
        if (entry.isLoaded() || entry.isDiscarded()) {
            return false;
        }
        if (this.seedQueue$pauseScheduled || entry.isReady()) {
            return true;
        }
        if (entry.isLocked()) {
            return false;
        }
        if (SeedQueue.config.resumeOnFilledQueue && entry.isMaxWorldGenerationReached() && SeedQueue.isFull()) {
            return false;
        }
        if (SeedQueue.config.maxWorldGenerationPercentage < 100
                && entry.getProgressPercentage() >= SeedQueue.config.maxWorldGenerationPercentage) {
            entry.setMaxWorldGenerationReached();
            return true;
        }
        return false;
    }

    @Override
    public synchronized void seedQueue$tryPausingServer() {
        if (Thread.currentThread() != this.serverThread || !this.seedQueue$shouldPause()) {
            return;
        }
        try {
            this.seedQueue$paused = true;
            this.seedQueue$pauseScheduled = false;
            SeedQueue.ping();
            while (this.seedQueue$paused && this.seedQueue$shouldPause() && this.isRunning()) {
                this.wait();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            this.seedQueue$paused = false;
        }
    }

    @Override
    public boolean seedQueue$isPaused() {
        return this.seedQueue$paused;
    }

    @Override
    public boolean seedQueue$isScheduledToPause() {
        return this.seedQueue$pauseScheduled;
    }

    @Override
    public synchronized void seedQueue$schedulePause() {
        if (!this.seedQueue$paused) {
            this.seedQueue$pauseScheduled = true;
        }
    }

    @Override
    public synchronized void seedQueue$unpause() {
        this.seedQueue$pauseScheduled = false;
        if (this.seedQueue$paused) {
            this.seedQueue$paused = false;
            this.notifyAll();
        }
    }

    @Override
    public boolean seedQueue$isDiscarded() {
        return this.seedQueue$entry != null && this.seedQueue$entry.isDone() && this.seedQueue$entry.join().isDiscarded();
    }

    @Override
    public void seedQueue$setExecutor(Executor executor) {
        if (this.executor instanceof SeedQueueExecutorWrapper wrapper) {
            wrapper.setExecutor(executor);
        }
    }

    @Override
    public void seedQueue$resetExecutor() {
        if (this.executor instanceof SeedQueueExecutorWrapper wrapper) {
            wrapper.resetExecutor();
        }
    }
}
