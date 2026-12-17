package me.srmodport.seedqueue.mixin.compat;

import me.srmodport.atum.Atum;
import me.srmodport.seedqueue.SeedQueue;
import me.srmodport.seedqueue.SeedQueueEntry;
import me.srmodport.seedqueue.gui.SeedQueueWallScreen;
import me.srmodport.stateoutput.StateOutputHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;

@Mixin(value = Atum.class, remap = false)
public abstract class AtumMixin {

    @Inject(method = "createNewWorld", at = @At("HEAD"), cancellable = true)
    private static void seedQueue$interceptAtumCreateWorld(Minecraft client, CallbackInfo ci) {
        if (!SeedQueue.isActive()) {
            return;
        }
        if (SeedQueue.config.shouldUseWall()) {
            if (SeedQueue.config.bypassWall) {
                Optional<SeedQueueEntry> readyLocked = SeedQueue.getEntryMatching(e -> e.isReady() && e.isLocked());
                if (readyLocked.isPresent()) {
                    SeedQueue.playEntry(readyLocked.get());
                    resetStandardSettings();
                    ci.cancel();
                    return;
                }
            }
            StateOutputHelper.outputState("wall");
            client.gui.setScreen(new SeedQueueWallScreen());
            resetStandardSettings();
            SeedQueue.ping();
            ci.cancel();
            return;
        }
        if (SeedQueue.playEntry()) {
            resetStandardSettings();
            ci.cancel();
        }
    }

    private static void resetStandardSettings() {
        if (FabricLoader.getInstance().isModLoaded("standardsettings")) {
            me.contaria.standardsettings.StandardSettings.reset();
        }
    }

    @Inject(method = "stopRunning", at = @At("TAIL"))
    private static void seedQueue$stopQueueOnAtumStop(CallbackInfo ci) {
        SeedQueue.stop();
    }
}
