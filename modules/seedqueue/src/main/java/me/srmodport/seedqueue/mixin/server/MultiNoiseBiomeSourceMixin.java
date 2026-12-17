package me.srmodport.seedqueue.mixin.server;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.srmodport.seedqueue.SharedDensityBufferPools;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Reuses pooled {@link DensityBuffer} instances for the 6 climate channels in
 * {@link MultiNoiseBiomeSource#createResolverForChunk} when running inside
 * {@code ChunkGenerator#doCreateBiomes}.
 */
@Mixin(MultiNoiseBiomeSource.class)
public abstract class MultiNoiseBiomeSourceMixin {

    @WrapOperation(
            method = "createResolverForChunk",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/levelgen/densityfunction/DensityBuffer;createUnpooled(I)Lnet/minecraft/world/level/levelgen/densityfunction/DensityBuffer;"
            )
    )
    private DensityBuffer seedQueue$acquirePooledBiomeBuffer(int size, Operation<DensityBuffer> original) {
        DensityBuffer pooled = SharedDensityBufferPools.tryAcquireForMaterial(size);
        return pooled != null ? pooled : original.call(size);
    }
}
