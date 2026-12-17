package me.srmodport.e2e.mixin;

import me.srmodport.e2e.ParityTestRunner;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Only active during pure-vanilla parity baseline runs when Atum is not loaded.
 */
@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenParityMixin {

    @Shadow
    @Final
    private WorldCreationUiState uiState;

    @Shadow
    protected abstract void onCreate();

    @Inject(method = "init", at = @At("TAIL"))
    private void e2e$autoCreateVanillaParityWorld(CallbackInfo ci) {
        String seed = ParityTestRunner.pendingVanillaSeed;
        String name = ParityTestRunner.pendingVanillaWorldName;
        if (seed == null || name == null) {
            return;
        }
        ParityTestRunner.pendingVanillaSeed = null;
        ParityTestRunner.pendingVanillaWorldName = null;
        this.uiState.setName(name);
        this.uiState.setSeed(seed);
        this.uiState.setGenerateStructures(true);
        this.uiState.setBonusChest(false);
        this.onCreate();
    }
}
