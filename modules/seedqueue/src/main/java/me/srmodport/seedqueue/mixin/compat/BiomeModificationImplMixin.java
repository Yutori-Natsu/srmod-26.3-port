package me.srmodport.seedqueue.mixin.compat;

import me.srmodport.seedqueue.SeedQueue;
import me.srmodport.seedqueue.SeedQueueResourceCache;
import net.fabricmc.fabric.impl.biome.modification.BiomeModificationImpl;
import net.minecraft.core.RegistryAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * When SeedQueueResourceCache reuses a cached LayeredRegistryAccess, Fabric's BiomeModificationImpl
 * has already finalized worldgen on that RegistryAccess during the first world load.
 */
@Mixin(value = BiomeModificationImpl.class, remap = false)
public abstract class BiomeModificationImplMixin {

    @Inject(method = "finalizeWorldGen", at = @At("HEAD"), cancellable = true)
    private void seedQueue$skipDuplicateFinalizeOnCachedRegistries(RegistryAccess registries, CallbackInfo ci) {
        if (SeedQueue.inQueue() && SeedQueueResourceCache.get() != null) {
            ci.cancel();
        }
    }
}
