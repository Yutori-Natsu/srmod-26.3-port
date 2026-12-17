package me.srmodport.fastreset.mixin;

import me.srmodport.fastreset.FastReset;
import me.srmodport.fastreset.FastResetConfig;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PauseScreen.class)
public abstract class PauseScreenMixin extends Screen {

    protected PauseScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void fastReset$addButton(CallbackInfo ci) {
        if (this.minecraft == null || !this.minecraft.isLocalServer()) {
            return;
        }
        if (FastReset.config == null || FastReset.config.buttonLocation == FastResetConfig.ButtonLocation.HIDE) {
            return;
        }

        // Placed neatly above Atum's Stop Resets button on the bottom-right
        this.addRenderableWidget(
                Button.builder(Component.translatable("fast_reset.menu.quitWorld"), button -> {
                    FastReset.fastReset(this.minecraft.getSingleplayerServer());
                    this.minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
                }).bounds(this.width - 130, this.height - 50, 124, 20).build()
        );
    }
}
