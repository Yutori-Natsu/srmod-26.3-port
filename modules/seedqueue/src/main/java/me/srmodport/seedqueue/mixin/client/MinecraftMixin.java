package me.srmodport.seedqueue.mixin.client;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import me.srmodport.atum.Atum;
import me.srmodport.seedqueue.SQMinecraftServer;
import me.srmodport.seedqueue.SeedQueue;
import me.srmodport.seedqueue.SeedQueueEntry;
import me.srmodport.seedqueue.SeedQueueExecutorWrapper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;
import java.util.function.Function;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @WrapWithCondition(
            method = "doWorldLoad",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/Minecraft;disconnectWithProgressScreen()V"
            )
    )
    private boolean seedQueue$skipDisconnectInQueue(Minecraft instance) {
        return !SeedQueue.inQueue() && (SeedQueue.currentEntry == null || instance.level != null);
    }

    @WrapWithCondition(
            method = "doWorldLoad",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/Gui;setScreen(Lnet/minecraft/client/gui/screens/Screen;)V"
            )
    )
    private boolean seedQueue$skipLoadingScreenInQueueOrReady(Gui gui, Screen screen) {
        return !SeedQueue.inQueue();
    }

    @WrapWithCondition(
            method = "doWorldLoad",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;saveDataTag(Lnet/minecraft/world/level/storage/WorldData;)V"
            )
    )
    private boolean seedQueue$deferSaveDataTagUntilPlay(LevelStorageSource.LevelStorageAccess access, net.minecraft.world.level.storage.WorldData data) {
        // Skip compressed level.dat disk writes for queued worlds; write it only when the player actually enters the world.
        return !SeedQueue.inQueue();
    }

    @WrapOperation(
            method = "doWorldLoad",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/MinecraftServer;spin(Ljava/util/function/Function;)Lnet/minecraft/server/MinecraftServer;"
            )
    )
    private MinecraftServer seedQueue$adoptQueuedServer(Function<Thread, MinecraftServer> factory, Operation<MinecraftServer> original) {
        if (!SeedQueue.inQueue() && SeedQueue.currentEntry != null) {
            IntegratedServer server = SeedQueue.currentEntry.getServer();
            server.getRunningThread().setPriority(Thread.NORM_PRIORITY);
            return server;
        }
        return original.call(factory);
    }

    @WrapOperation(
            method = "doWorldLoad",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/Minecraft;singleplayerServer:Lnet/minecraft/client/server/IntegratedServer;",
                    opcode = Opcodes.PUTFIELD
            )
    )
    private void seedQueue$queueOrAdoptServer(
            Minecraft instance,
            IntegratedServer server,
            Operation<Void> original,
            @Local(argsOnly = true) LevelStorageSource.LevelStorageAccess storageAccess,
            @Local(argsOnly = true) PackRepository packRepository,
            @Local(argsOnly = true) WorldStem worldStem,
            @Local(argsOnly = true) Optional<GameRules> gameRules,
            @Local LevelLoadTracker loadTracker
    ) {
        if (SeedQueue.inQueue()) {
            loadTracker.setServerChunkStatusView(server.createChunkLoadStatusView(9));
            ((SQMinecraftServer) server).seedQueue$setExecutor(SeedQueueExecutorWrapper.SEEDQUEUE_EXECUTOR);
            SeedQueue.add(new SeedQueueEntry(server, storageAccess, packRepository, worldStem, gameRules, loadTracker));
            return;
        }
        original.call(instance, server);
        if (SeedQueue.currentEntry != null) {
            ((SQMinecraftServer) server).seedQueue$resetExecutor();
            SeedQueue.currentEntry.load();
        }
    }

    @Inject(
            method = "doWorldLoad",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/Minecraft;singleplayerServer:Lnet/minecraft/client/server/IntegratedServer;",
                    opcode = Opcodes.PUTFIELD,
                    shift = At.Shift.AFTER
            ),
            cancellable = true
    )
    private void seedQueue$cancelJoiningInQueue(
            LevelStorageSource.LevelStorageAccess storageAccess,
            PackRepository packRepository,
            WorldStem worldStem,
            Optional<GameRules> gameRules,
            boolean newWorld,
            CallbackInfo ci
    ) {
        if (SeedQueue.inQueue()) {
            ci.cancel();
            return;
        }
        // Capture cached resources and start SeedQueue BEFORE doWorldLoad enters waitForServer
        // so aborting World #1 early from WorldPreview immediately transitions into SeedQueueWallScreen.
        if (me.srmodport.seedqueue.SeedQueueResourceCache.get() == null) {
            me.srmodport.seedqueue.SeedQueueResourceCache.captureFrom(worldStem);
        }
        if (Atum.isRunning() && !SeedQueue.isActive()) {
            SeedQueue.start();
        }
        SeedQueue.ping();
    }

    @Inject(method = "doWorldLoad", at = @At("TAIL"))
    private void seedQueue$startAfterFirstWorld(
            LevelStorageSource.LevelStorageAccess storageAccess,
            PackRepository packRepository,
            WorldStem worldStem,
            Optional<GameRules> gameRules,
            boolean newWorld,
            CallbackInfo ci
    ) {
        if (!SeedQueue.inQueue()) {
            if (me.srmodport.seedqueue.SeedQueueResourceCache.get() == null) {
                me.srmodport.seedqueue.SeedQueueResourceCache.captureFrom(worldStem);
            }
            if (Atum.isRunning() && !SeedQueue.isActive()) {
                SeedQueue.start();
            }
            SeedQueue.ping();
        }
    }

    @Inject(method = "runTick", at = @At("HEAD"))
    private void seedQueue$runClientTasks(boolean renderLevel, CallbackInfo ci) {
        SeedQueue.runClientThreadTasks();
    }

    @Inject(method = "stop", at = @At("HEAD"))
    private void seedQueue$stopOnClientShutdown(CallbackInfo ci) {
        if (((Minecraft) (Object) this).isSameThread()) {
            SeedQueue.stop();
        }
    }
}
