package me.srmodport.seedqueue.mixin.server;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.biome.Climate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Reuses a thread-local {@code long[7]} scratch array for {@code target.toParameterArray()}
 * inside {@code Climate$RTree#search}, eliminating ~1.8 GB / 30s of transient array allocations
 * during 3D MultiNoise biome lookup with bit-for-bit identical results.
 */
@Mixin(targets = "net.minecraft.world.level.biome.Climate$RTree")
public abstract class ClimateRTreeMixin {

    @Unique
    private static final ThreadLocal<long[]> SEEDQUEUE_TARGET_ARRAY = ThreadLocal.withInitial(() -> new long[7]);

    @WrapOperation(
            method = "search",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/biome/Climate$TargetPoint;toParameterArray()[J"
            )
    )
    private long[] seedQueue$reuseTargetParameterArray(Climate.TargetPoint target, Operation<long[]> original) {
        long[] arr = SEEDQUEUE_TARGET_ARRAY.get();
        arr[0] = target.temperature();
        arr[1] = target.humidity();
        arr[2] = target.continentalness();
        arr[3] = target.erosion();
        arr[4] = target.depth();
        arr[5] = target.weirdness();
        arr[6] = 0L;
        return arr;
    }
}
