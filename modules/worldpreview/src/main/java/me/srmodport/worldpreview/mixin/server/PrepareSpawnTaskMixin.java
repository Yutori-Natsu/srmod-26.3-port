package me.srmodport.worldpreview.mixin.server;

import me.srmodport.worldpreview.WorldPreviewServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.config.PrepareSpawnTask;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/**
 * Reuses the exact player spawn position precomputed by WorldPreview via vanilla's
 * {@code PlayerSpawnFinder.findSpawn} during {@code prepareLevels}, ensuring the player spawns
 * at the exact X/Y/Z block shown in the WorldPreview / SeedQueue Wall preview.
 */
@Mixin(PrepareSpawnTask.class)
public abstract class PrepareSpawnTaskMixin {

    @Inject(method = "lambda$start$3", at = @At("HEAD"), cancellable = true)
    private static void worldpreview$usePrecomputedSpawn(
            ServerLevel spawnLevel,
            LevelData.RespawnData respawnData,
            CallbackInfoReturnable<CompletableFuture<Vec3>> cir
    ) {
        if (spawnLevel.dimension() != Level.OVERWORLD) {
            return;
        }
        if (spawnLevel.getServer() instanceof WorldPreviewServer wpServer) {
            Vec3 precomputed = wpServer.worldpreview$consumePrecomputedSpawnPos();
            if (precomputed != null) {
                cir.setReturnValue(CompletableFuture.completedFuture(precomputed));
            }
        }
    }
}
