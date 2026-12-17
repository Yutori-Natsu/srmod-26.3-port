package me.srmodport.stateoutput.mixin;

import me.srmodport.stateoutput.StateOutputHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
public abstract class GuiMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "setScreen", at = @At("TAIL"))
    private void stateOutput$onSetScreen(@Nullable Screen screen, CallbackInfo ci) {
        if (this.minecraft.gui.screen() != screen) {
            return;
        }
        if (!(screen instanceof LevelLoadingScreen)) {
            StateOutputHelper.setPreviewingOverride(false);
        }

        if (screen instanceof TitleScreen) {
            StateOutputHelper.outputState("waiting");
        } else if (screen instanceof LevelLoadingScreen) {
            StateOutputHelper.updateLastGenerationProgress(0);
        } else if (this.minecraft.level != null) {
            if (screen == null) {
                StateOutputHelper.outputState("inworld,unpaused");
            } else if (screen instanceof PauseScreen) {
                StateOutputHelper.outputState("inworld,paused");
            } else {
                StateOutputHelper.outputState("inworld,gamescreenopen");
            }
        }
    }
}
