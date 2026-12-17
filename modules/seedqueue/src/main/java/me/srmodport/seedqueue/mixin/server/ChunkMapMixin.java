package me.srmodport.seedqueue.mixin.server;

import me.srmodport.seedqueue.SQMinecraftServer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {

    @Shadow
    @Final
    private ServerLevel level;

    @Inject(method = "readChunk", at = @At("HEAD"), cancellable = true)
    private void seedQueue$skipDiskChunkReadInQueue(ChunkPos pos, CallbackInfoReturnable<CompletableFuture<Optional<CompoundTag>>> cir) {
        if (this.level.getServer() instanceof SQMinecraftServer sqServer && sqServer.seedQueue$inQueue()) {
            cir.setReturnValue(CompletableFuture.completedFuture(Optional.empty()));
        }
    }
}
