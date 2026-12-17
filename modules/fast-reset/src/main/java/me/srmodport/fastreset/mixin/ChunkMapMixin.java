package me.srmodport.fastreset.mixin;

import me.srmodport.fastreset.FastReset;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Skips chunk serialization, zlib compression, and RegionFileStorage writes on IO-Worker
 * when level.noSave is true (FastReset discards & background SeedQueue worlds before adoption).
 * Chunks remain marked unsaved so adopted worlds still save normally when played.
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {

    @Shadow
    @Final
    private ServerLevel level;

    @Inject(method = "saveAllChunks", at = @At("HEAD"), cancellable = true)
    private void fastReset$skipSaveAllChunksWhenNoSave(boolean flushStorage, CallbackInfo ci) {
        if (this.level.noSave || !FastReset.shouldSave(this.level.getServer())) {
            ci.cancel();
        }
    }

    @Inject(method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z", at = @At("HEAD"), cancellable = true)
    private void fastReset$skipChunkSaveWhenNoSave(ChunkAccess chunk, CallbackInfoReturnable<Boolean> cir) {
        if (this.level.noSave || !FastReset.shouldSave(this.level.getServer())) {
            cir.setReturnValue(false);
        }
    }
}
