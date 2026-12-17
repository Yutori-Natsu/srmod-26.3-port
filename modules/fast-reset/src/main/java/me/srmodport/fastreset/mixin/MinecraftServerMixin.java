package me.srmodport.fastreset.mixin;

import me.srmodport.fastreset.FastResetServer;
import net.minecraft.network.PacketProcessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerConnectionListener;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.profiling.metrics.profiling.MetricsRecorder;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin implements FastResetServer {

    @Shadow
    @Final
    private static Logger LOGGER;

    @Shadow
    @Final
    private PacketProcessor packetProcessor;

    @Shadow
    private MetricsRecorder metricsRecorder;

    @Shadow
    private boolean isSaving;

    @Shadow
    private PlayerList playerList;

    @Shadow
    private MinecraftServer.ReloadableResources resources;

    @Shadow
    @Final
    protected LevelStorageSource.LevelStorageAccess storageSource;

    @Shadow
    public abstract void cancelRecordingMetrics();

    @Shadow
    public abstract ServerConnectionListener getConnection();

    @Shadow
    public abstract Iterable<ServerLevel> getAllLevels();

    @Unique
    private volatile boolean fastReset$skipSave;

    @Override
    public void fastReset$markFastReset() {
        this.fastReset$skipSave = true;
    }

    @Override
    public boolean fastReset$isFastReset() {
        return this.fastReset$skipSave;
    }

    @Inject(method = "saveAllChunks", at = @At("HEAD"), cancellable = true)
    private void fastReset$skipSaveAllChunks(boolean suppressLogs, boolean flush, boolean forced, CallbackInfoReturnable<Boolean> cir) {
        if (this.fastReset$skipSave) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "stopServer", at = @At("HEAD"), cancellable = true)
    private void fastReset$fastStopServer(CallbackInfo ci) {
        if (!this.fastReset$skipSave) {
            return;
        }

        LOGGER.info("Fast-stopping server without saving");
        this.packetProcessor.close();
        if (this.metricsRecorder.isRecording()) {
            this.cancelRecordingMetrics();
        }

        ServerConnectionListener connection = this.getConnection();
        if (connection != null) {
            connection.stop();
        }

        this.isSaving = false;
        if (this.playerList != null) {
            this.playerList.removeAll();
        }

        for (ServerLevel level : this.getAllLevels()) {
            if (level != null) {
                level.noSave = true;
                try {
                    level.close();
                } catch (IOException e) {
                    LOGGER.error("Exception fast-closing level", e);
                }
            }
        }

        if (this.resources != null) {
            this.resources.close();
        }

        try {
            this.storageSource.close();
        } catch (IOException e) {
            LOGGER.error("Failed to unlock level {}", this.storageSource.getLevelId(), e);
        }

        ci.cancel();
    }
}
