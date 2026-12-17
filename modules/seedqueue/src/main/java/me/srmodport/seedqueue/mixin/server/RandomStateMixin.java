package me.srmodport.seedqueue.mixin.server;

import me.srmodport.seedqueue.SharedDensityBufferPools;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Redirects {@link RandomState#acquireDensityBufferPool()} and {@link RandomState#releaseDensityBufferPool}
 * to {@link SharedDensityBufferPools} so transient world resets reuse warm float[] scratch buffers.
 */
@Mixin(RandomState.class)
public abstract class RandomStateMixin {

    @Inject(method = "acquireDensityBufferPool", at = @At("HEAD"), cancellable = true)
    private void seedQueue$acquireSharedDensityBufferPool(CallbackInfoReturnable<DensityBufferPool> cir) {
        cir.setReturnValue(SharedDensityBufferPools.acquire());
    }

    @Inject(method = "releaseDensityBufferPool", at = @At("HEAD"), cancellable = true)
    private void seedQueue$releaseSharedDensityBufferPool(DensityBufferPool pool, CallbackInfo ci) {
        SharedDensityBufferPools.release(pool);
        ci.cancel();
    }
}
