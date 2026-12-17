package me.srmodport.seedqueue.mixin.compat;

import me.srmodport.seedqueue.SeedQueueResourceCache;
import net.fabricmc.fabric.impl.dimension.DimensionModificationImpl;
import net.minecraft.core.RegistryAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips duplicate DimensionModificationImpl#finalizeWorldGen on cached LayeredRegistryAccess instances
 * already finalized during the first world load.
 */
@Mixin(value = DimensionModificationImpl.class, remap = false)
public abstract class DimensionModificationImplMixin {

    @Inject(method = "finalizeWorldGen", at = @At("HEAD"), cancellable = true)
    private static void seedQueue$skipDuplicateDimensionFinalize(RegistryAccess registries, CallbackInfo ci) {
        SeedQueueResourceCache.CachedResources cached = SeedQueueResourceCache.get();
        if (cached != null && registries == cached.registryAccess().compositeAccess()) {
            ci.cancel();
        }
    }
}
