package me.srmodport.fastreset.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import me.srmodport.fastreset.FastReset;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents ServerChunkCache#close() and #save() from serializing/compressing chunks and
 * writing SavedDataStorage on IO-Worker when level.noSave is set (FastReset or queued SeedQueue worlds).
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {

    @Shadow
    @Final
    private ServerLevel level;

    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void fastReset$skipSaveWhenNoSave(boolean flushStorage, CallbackInfo ci) {
        if (this.level.noSave || !FastReset.shouldSave(this.level.getServer())) {
            ci.cancel();
        }
    }

    @WrapWithCondition(
            method = "close",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/storage/SavedDataStorage;close()V"
            )
    )
    private boolean fastReset$skipSavedDataCloseWhenNoSave(SavedDataStorage storage) {
        // SavedDataStorage#close() only calls saveAndJoin() + sets closed=true (no OS file handles).
        return !this.level.noSave && FastReset.shouldSave(this.level.getServer());
    }
}
