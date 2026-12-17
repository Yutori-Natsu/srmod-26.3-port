package me.srmodport.seedqueue.mixin.server;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import me.srmodport.seedqueue.SharedDensityBufferPools;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Wraps {@link ChunkGenerator#doCreateBiomes} in a pooled {@link SharedDensityBufferPools.MaterialScope}
 * so the 6 climate {@code DensityBuffer}s created in {@code MultiNoiseBiomeSource#createResolverForChunk}
 * (~963 MB / 30s) are reused from the shared buffer pool instead of allocated fresh on every chunk.
 */
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {

    @WrapMethod(method = "doCreateBiomes")
    private void seedQueue$withBiomeBufferScope(
            Blender blender,
            RandomState randomState,
            ChunkAccess protoChunk,
            Operation<Void> original
    ) {
        try (SharedDensityBufferPools.MaterialScope ignored = SharedDensityBufferPools.pushMaterialScope(randomState)) {
            original.call(blender, randomState, protoChunk);
        }
    }
}
