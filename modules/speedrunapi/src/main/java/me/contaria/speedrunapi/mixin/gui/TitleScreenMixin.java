package me.contaria.speedrunapi.mixin.gui;

import me.contaria.speedrunapi.update.SRModUpdateChecker;
import me.contaria.speedrunapi.update.SRModUpdateScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TitleScreen.class)
public abstract class TitleScreenMixin extends Screen {

    @Unique
    private Button speedrunapi$releasesButton;

    @Unique
    private int speedrunapi$lastOutdatedCount = -1;

    protected TitleScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void speedrunapi$addReleasesButton(CallbackInfo ci) {
        this.speedrunapi$lastOutdatedCount = -1;
        this.speedrunapi$releasesButton = this.addRenderableWidget(
                Button.builder(Component.translatable("speedrunapi.update.button"), btn -> {
                    SRModUpdateChecker.openReleasesPage(SRModUpdateChecker.getEffectiveReleaseUrl());
                }).bounds(this.width - 102, 6, 96, 20).build()
        );
        this.speedrunapi$syncReleasesButton();
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void speedrunapi$checkUpdatePopup(CallbackInfo ci) {
        this.speedrunapi$syncReleasesButton();
        if (this.minecraft != null
                && this.minecraft.gui.screen() == (Object) this
                && this.minecraft.gui.overlay() == null
                && !SRModUpdateChecker.isAtumRunning()
                && SRModUpdateChecker.shouldShowPopup()) {
            SRModUpdateChecker.UpdateResult result = SRModUpdateChecker.getLatestResult();
            if (result != null) {
                SRModUpdateChecker.markPopupShown();
                this.minecraft.gui.setScreen(new SRModUpdateScreen(this, result));
            }
        }
    }

    @Unique
    private void speedrunapi$syncReleasesButton() {
        Button btn = this.speedrunapi$releasesButton;
        if (btn == null) {
            return;
        }
        SRModUpdateChecker.UpdateResult result = SRModUpdateChecker.getLatestResult();
        int count = result != null ? result.outdatedMods().size() : 0;
        if (count == this.speedrunapi$lastOutdatedCount) {
            return;
        }
        this.speedrunapi$lastOutdatedCount = count;

        Component label;
        Tooltip tooltip;
        if (count > 0) {
            label = Component.translatable("speedrunapi.update.button.available", count)
                    .withStyle(ChatFormatting.GOLD);
            MutableComponent tip = Component.translatable("speedrunapi.update.title", result.releaseTag())
                    .withStyle(ChatFormatting.GOLD);
            for (SRModUpdateChecker.ModUpdate mod : result.outdatedMods()) {
                tip.append(Component.literal("\n• " + mod.modName() + ": " + mod.shortInstalled() + " -> " + mod.shortLatest())
                        .withStyle(ChatFormatting.GRAY));
            }
            tooltip = Tooltip.create(tip);
        } else {
            label = Component.translatable("speedrunapi.update.button");
            tooltip = Tooltip.create(Component.translatable("speedrunapi.update.button.tooltip"));
        }

        int btnW = Math.max(88, Math.min(140, this.font.width(label) + 14));
        btn.setMessage(label);
        btn.setWidth(btnW);
        btn.setX(this.width - btnW - 6);
        btn.setY(6);
        btn.setTooltip(tooltip);
    }
}
