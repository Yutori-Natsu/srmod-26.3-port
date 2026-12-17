package me.srmodport.atum.mixin;

import me.srmodport.atum.AttemptTracker;
import me.srmodport.atum.Atum;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.Difficulty;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenMixin {

    @Shadow
    @Final
    private WorldCreationUiState uiState;

    @Shadow
    protected abstract void onCreate();

    @Inject(method = "init", at = @At("TAIL"))
    private void atum$autoCreateWorld(CallbackInfo ci) {
        if (!Atum.isRunning()) {
            return;
        }

        AttemptTracker.Type type = Atum.config.isSetSeed() ? AttemptTracker.SSG : AttemptTracker.RSG;
        String worldName = Atum.attemptTracker.incrementAndGetWorldName(type);

        if (Atum.config.hardcore) {
            this.uiState.setGameMode(WorldCreationUiState.SelectedGameMode.HARDCORE);
            this.uiState.setDifficulty(Difficulty.HARD);
        } else {
            this.uiState.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            this.uiState.setDifficulty(Atum.config.difficulty);
        }

        this.uiState.setName(worldName);
        this.uiState.setSeed(Atum.config.seed);
        this.uiState.setGenerateStructures(Atum.config.generateStructures);
        this.uiState.setBonusChest(Atum.config.bonusChest);

        List<WorldCreationUiState.WorldTypeEntry> presets = this.uiState.getNormalPresetList();
        if (!presets.isEmpty()) {
            int idx = Math.max(0, Math.min(Atum.config.worldPresetIndex, presets.size() - 1));
            this.uiState.setWorldType(presets.get(idx));
        }

        this.onCreate();
    }
}
