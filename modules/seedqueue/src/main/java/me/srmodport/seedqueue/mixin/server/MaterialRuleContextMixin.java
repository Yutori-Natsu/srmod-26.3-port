package me.srmodport.seedqueue.mixin.server;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.srmodport.seedqueue.SharedDensityBufferPools;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Reuses pooled {@link DensityBuffer} instances for {@code getDensitiesInChunk} (OreVeinRule)
 * and {@code getMinSurfaceLevel} during {@link net.minecraft.world.level.levelgen.material.MaterialSystem#buildSurface}.
 */
@Mixin(MaterialRuleContext.class)
public abstract class MaterialRuleContextMixin {

    @WrapOperation(
            method = {"getDensitiesInChunk", "getMinSurfaceLevel"},
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/levelgen/densityfunction/DensityBuffer;createUnpooled(I)Lnet/minecraft/world/level/levelgen/densityfunction/DensityBuffer;"
            )
    )
    private DensityBuffer seedQueue$acquirePooledMaterialBuffer(int size, Operation<DensityBuffer> original) {
        DensityBuffer pooled = SharedDensityBufferPools.tryAcquireForMaterial(size);
        return pooled != null ? pooled : original.call(size);
    }
}
