package me.srmodport.seedqueue.mixin.server;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fast-paths {@link ConcentricRingsStructurePlacement#isPlacementChunk} for chunks strictly
 * inside the mathematically unreachable inner zone of ring 0 (for vanilla Strongholds with
 * distance=32, ring 0 starts at >= 81 chunks from origin; we conservatively reject < 64 chunks).
 * Prevents spawn chunk generation from prematurely triggering deferred Stronghold ring computation.
 */
@Mixin(ConcentricRingsStructurePlacement.class)
public abstract class ConcentricRingsStructurePlacementMixin {

    @Shadow
    public abstract int distance();

    @Inject(method = "isPlacementChunk", at = @At("HEAD"), cancellable = true)
    private void seedqueue$skipUnreachableInnerZone(
            ChunkGeneratorStructureState state,
            int chunkX,
            int chunkZ,
            CallbackInfoReturnable<Boolean> cir
    ) {
        int minSafeRadius = (int) (this.distance() * 2.5) - 16;
        if (minSafeRadius > 0) {
            ChunkPos origin = state.getDimensionOrigin();
            long dx = (long) chunkX - origin.x();
            long dz = (long) chunkZ - origin.z();
            if (dx * dx + dz * dz < (long) minSafeRadius * minSafeRadius) {
                cir.setReturnValue(false);
            }
        }
    }
}
