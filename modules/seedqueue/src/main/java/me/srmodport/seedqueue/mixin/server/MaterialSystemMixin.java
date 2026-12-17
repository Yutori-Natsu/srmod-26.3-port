package me.srmodport.seedqueue.mixin.server;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import me.srmodport.seedqueue.SharedDensityBufferPools;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.material.MaterialSystem;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;

import java.util.Set;

/**
 * Wraps {@link MaterialSystem#buildSurface} in a pooled {@link SharedDensityBufferPools.MaterialScope}
 * so the large chunk-sized OreVeinRule and preliminary-surface DensityBuffers are reused instead
 * of allocated fresh (~6.3 GB / 30s) and discarded on every chunk.
 */
@Mixin(MaterialSystem.class)
public abstract class MaterialSystemMixin {

    @WrapMethod(method = "buildSurface")
    private void seedQueue$withMaterialBufferScope(
            RandomState randomState,
            BiomeManager biomeManager,
            WorldGenerationContext generationContext,
            ChunkAccess protoChunk,
            NoiseChunk noiseChunk,
            MaterialRule ruleSource,
            @Nullable Set<Holder<Biome>> possibleBiomes,
            Operation<Void> original
    ) {
        try (SharedDensityBufferPools.MaterialScope ignored = SharedDensityBufferPools.pushMaterialScope(randomState)) {
            original.call(randomState, biomeManager, generationContext, protoChunk, noiseChunk, ruleSource, possibleBiomes);
        }
    }
}
