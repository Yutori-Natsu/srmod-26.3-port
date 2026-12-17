package me.srmodport.atum.mixin;

import me.srmodport.atum.Atum;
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
    private void atum$addStopResetsButton(CallbackInfo ci) {
        if (!Atum.isRunning()) {
            return;
        }

        this.addRenderableWidget(
                Button.builder(Component.translatable("atum.menu.stop_resets"), button -> {
                    Atum.stopRunning();
                    this.minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
                }).bounds(this.width - 130, this.height - 26, 124, 20).build()
        );
    }
}
