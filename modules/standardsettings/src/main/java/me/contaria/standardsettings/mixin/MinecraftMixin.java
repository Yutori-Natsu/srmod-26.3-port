package me.contaria.standardsettings.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import me.contaria.standardsettings.StandardSettings;
import me.contaria.standardsettings.interfaces.LevelLoadingScreenEx;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Shadow
    @Nullable
    private IntegratedServer singleplayerServer;

    @Shadow
    public abstract boolean isWindowActive();

    @Shadow
    public abstract void pauseGame(boolean suppressPauseMenuIfWeReallyArePausing);

    @Unique
    private static boolean standardsettings$isCreativeWorld(WorldStem worldStem) {
        return worldStem != null
                && worldStem.worldDataAndGenSettings() != null
                && worldStem.worldDataAndGenSettings().data() != null
                && worldStem.worldDataAndGenSettings().data().getGameType() == GameType.CREATIVE;
    }

    @Inject(
            method = "doWorldLoad",
            at = @At("HEAD")
    )
    private void reset(LevelStorageSource.LevelStorageAccess session, PackRepository packRepository, WorldStem worldStem, Optional<GameRules> gameRules, boolean newWorld, CallbackInfo ci) {
        if (!Minecraft.getInstance().isSameThread()) {
            return;
        }
        if (newWorld) {
            if (standardsettings$isCreativeWorld(worldStem)) {
                StandardSettings.LOGGER.info("Skipping StandardSettings reset for new Creative world '{}'", session.getLevelId());
            } else {
                StandardSettings.createCache();
                if (StandardSettings.isEnabled()) {
                    StandardSettings.reset();
                }
            }
        } else {
            StandardSettings.loadCache(session.getLevelId());
        }

        StandardSettings.resetPendingActions();
    }

    @ModifyExpressionValue(
            method = "doWorldLoad",
            at = @At(value = "NEW", target = "(Lnet/minecraft/client/multiplayer/LevelLoadTracker;Lnet/minecraft/client/gui/screens/LevelLoadingScreen$Reason;)Lnet/minecraft/client/gui/screens/LevelLoadingScreen;")
    )
    private LevelLoadingScreen setupOnWorldJoin(
            LevelLoadingScreen original,
            @Local(argsOnly = true) boolean newWorld,
            @Local(argsOnly = true) LevelStorageSource.LevelStorageAccess session,
            @Local(argsOnly = true) WorldStem worldStem) {
        LevelLoadingScreenEx tracker = (LevelLoadingScreenEx) original;
        tracker.standardsettings$setLevelId(session.getLevelId());
        tracker.standardsettings$setNewWorld(newWorld && !standardsettings$isCreativeWorld(worldStem));
        return original;
    }

    @Inject(
            method = "resizeGui",
            at = @At("RETURN")
    )
    private void onWorldJoin_onResize(CallbackInfo ci) {
        if (StandardSettings.onWorldJoinPending && StandardSettings.config.triggerOnResize) {
            StandardSettings.onWorldJoin();
        }
    }

    @Inject(
            method = "tick",
            at = @At("HEAD")
    )
    private void autoF3Esc(CallbackInfo ci) {
        StandardSettings.autoF3EscPending &= this.singleplayerServer != null && !this.isWindowActive();
        if (StandardSettings.autoF3EscPending) {
            if (StandardSettings.config.autoF3EscDelay > 0) {
                StandardSettings.config.autoF3EscDelay--;
            } else {
                this.pauseGame(true);
            }
        }
    }
}
