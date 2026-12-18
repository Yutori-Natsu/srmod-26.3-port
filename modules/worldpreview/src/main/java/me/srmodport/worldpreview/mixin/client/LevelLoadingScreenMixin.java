package me.srmodport.worldpreview.mixin.client;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewHermesCompat;
import me.srmodport.worldpreview.WorldPreviewProperties;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.progress.ChunkLoadStatusView;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Matches 1.16.1 official WorldPreview's LevelLoadingScreen behavior:
 * - Renders the live 3D offscreen preview with the Pause Menu overlay ({@code showMenu = true}
 *   by default, toggleable via Back to Game or F3+ESC / ESC) and bottom-left chunkmap + percentage.
 * - Never triggers during Nether/End portal dimension transitions ({@code reason != OTHER}).
 */
@Mixin(LevelLoadingScreen.class)
public abstract class LevelLoadingScreenMixin extends Screen {

    @Shadow
    private LevelLoadTracker loadTracker;

    @Shadow
    private LevelLoadingScreen.Reason reason;

    @Unique
    private final List<Button> worldpreview$menuButtons = new ArrayList<>();

    @Unique
    private boolean worldpreview$showMenu = true;

    @Unique
    private int worldpreview$menuWidth = -1;

    @Unique
    private int worldpreview$menuHeight = -1;

    protected LevelLoadingScreenMixin(Component title) {
        super(title);
    }

    @Unique
    private boolean worldpreview$isPreviewActive() {
        return this.reason == LevelLoadingScreen.Reason.OTHER
                && WorldPreview.enabled
                && WorldPreview.inPreview();
    }

    @Unique
    private void worldpreview$updateMenuVisibility(boolean visible) {
        for (Button button : this.worldpreview$menuButtons) {
            button.visible = visible;
            button.active = visible;
        }
    }

    /**
     * Lazily creates/rebuilds the 1.16.1-style Pause Menu buttons without overriding {@code Screen#init},
     * avoiding overwrite conflicts with SpeedRunIGT's {@code DownloadingTerrainScreenMixin#init}.
     */
    @Unique
    private void worldpreview$ensureMenuButtons() {
        if (!this.worldpreview$menuButtons.isEmpty()
                && this.worldpreview$menuWidth == this.width
                && this.worldpreview$menuHeight == this.height) {
            return;
        }
        for (Button old : this.worldpreview$menuButtons) {
            this.removeWidget(old);
        }
        this.worldpreview$menuButtons.clear();
        this.worldpreview$menuWidth = this.width;
        this.worldpreview$menuHeight = this.height;

        int centerX = this.width / 2;
        int topY = this.height / 4 + 24 - 16;

        Button backToGame = this.addRenderableWidget(
                Button.builder(Component.translatable("menu.returnToGame"), btn -> {
                    this.worldpreview$showMenu = false;
                    this.worldpreview$updateMenuVisibility(false);
                }).bounds(centerX - 102, topY, 204, 20).build()
        );
        Button advancements = this.addRenderableWidget(
                Button.builder(Component.translatable("gui.advancements"), btn -> {})
                        .bounds(centerX - 102, topY + 24, 98, 20).build()
        );
        Button stats = this.addRenderableWidget(
                Button.builder(Component.translatable("gui.stats"), btn -> {})
                        .bounds(centerX + 4, topY + 24, 98, 20).build()
        );
        Button feedback = this.addRenderableWidget(
                Button.builder(Component.translatable("menu.sendFeedback"), btn -> {})
                        .bounds(centerX - 102, topY + 48, 98, 20).build()
        );
        Button reportBugs = this.addRenderableWidget(
                Button.builder(Component.translatable("menu.reportBugs"), btn -> {})
                        .bounds(centerX + 4, topY + 48, 98, 20).build()
        );
        Button options = this.addRenderableWidget(
                Button.builder(Component.translatable("menu.options"), btn -> {})
                        .bounds(centerX - 102, topY + 72, 98, 20).build()
        );
        Button worldOptions = this.addRenderableWidget(
                Button.builder(Component.translatable("options.worldOptions.button"), btn -> {})
                        .bounds(centerX + 4, topY + 72, 98, 20).build()
        );
        Button saveAndQuit = this.addRenderableWidget(
                Button.builder(Component.translatable("menu.returnToMenu"), btn -> {
                    WorldPreview.abortActivePreview(this.minecraft);
                }).bounds(centerX - 102, topY + 96, 204, 20).build()
        );

        this.worldpreview$menuButtons.add(backToGame);
        this.worldpreview$menuButtons.add(advancements);
        this.worldpreview$menuButtons.add(stats);
        this.worldpreview$menuButtons.add(feedback);
        this.worldpreview$menuButtons.add(reportBugs);
        this.worldpreview$menuButtons.add(options);
        this.worldpreview$menuButtons.add(worldOptions);
        this.worldpreview$menuButtons.add(saveAndQuit);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (super.keyPressed(event)) {
            return true;
        }
        if (this.reason == LevelLoadingScreen.Reason.OTHER) {
            if (WorldPreview.resetKey != null && WorldPreview.resetKey.matches(event)) {
                if (WorldPreview.config == null || WorldPreview.config.killOnReset) {
                    WorldPreview.abortActivePreview(this.minecraft);
                }
                return true;
            }
            if (WorldPreview.freezeKey != null && WorldPreview.freezeKey.matches(event)) {
                WorldPreview.freezePreview = !WorldPreview.freezePreview;
                return true;
            }
            if (WorldPreview.cycleChunkMapKey != null && WorldPreview.cycleChunkMapKey.matches(event)) {
                WorldPreview.chunkMapPos = (WorldPreview.chunkMapPos + 1) % 4;
                if (WorldPreview.config != null) {
                    WorldPreview.config.chunkMapPos = WorldPreview.chunkMapPos;
                }
                return true;
            }
        }
        if (this.worldpreview$isPreviewActive() && event.key() == InputConstants.KEY_ESCAPE) {
            if (this.worldpreview$showMenu) {
                if (InputConstants.isKeyDown(InputConstants.KEY_F3)) {
                    this.worldpreview$showMenu = false;
                    this.worldpreview$updateMenuVisibility(false);
                }
            } else {
                this.worldpreview$showMenu = true;
                this.worldpreview$updateMenuVisibility(true);
            }
            return true;
        }
        return false;
    }

    @Inject(method = "extractBackground", at = @At("HEAD"), cancellable = true)
    private void worldpreview$blitOffscreenPreview(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a, CallbackInfo ci) {
        if (this.reason != LevelLoadingScreen.Reason.OTHER || !WorldPreview.enabled) {
            return;
        }
        WorldPreviewProperties preview = WorldPreview.activePreview;
        if (preview == null || preview.isKilled() || !preview.hasRenderedTerrain()) {
            return;
        }
        TextureTarget target = preview.getRenderTarget();
        if (target == null) {
            return;
        }
        GpuTextureView colorView = target.getColorTextureView();
        if (colorView == null) {
            return;
        }

        WorldPreviewHermesCompat.notifyPreviewStateChanged(true);
        WorldPreview.blitPreview(graphics, colorView, 0, 0, this.width, this.height);
        if (this.worldpreview$showMenu) {
            graphics.fill(0, 0, this.width, this.height, 0x66101010);
            graphics.centeredText(this.font, Component.translatable("menu.game"), this.width / 2, 40, 0xFFFFFFFF);
        }
        ci.cancel();
    }

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void worldpreview$syncMenuButtonsBeforeRender(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a, CallbackInfo ci) {
        this.worldpreview$ensureMenuButtons();
        boolean show = this.worldpreview$isPreviewActive() && this.worldpreview$showMenu;
        this.worldpreview$updateMenuVisibility(show);
    }

    /**
     * Suppresses vanilla's centered chunkmap when WorldPreview is active so we can render it
     * in the 1.16.1 corner position (bottom-left by default) without colliding with the Pause Menu.
     */
    @WrapWithCondition(
            method = "extractRenderState",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;extractChunksForRendering(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIILnet/minecraft/server/level/progress/ChunkLoadStatusView;)V"
            )
    )
    private boolean worldpreview$suppressCenteredChunkMap(
            GuiGraphicsExtractor graphics,
            int centerX,
            int centerY,
            int chunkSize,
            int chunkSpacing,
            ChunkLoadStatusView statusView
    ) {
        return !this.worldpreview$isPreviewActive();
    }

    @WrapWithCondition(
            method = "extractRenderState",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;centeredText(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"
            )
    )
    private boolean worldpreview$suppressCenteredLoadingText(
            GuiGraphicsExtractor graphics,
            net.minecraft.client.gui.Font font,
            Component text,
            int x,
            int y,
            int color
    ) {
        return !this.worldpreview$isPreviewActive();
    }

    @WrapWithCondition(
            method = "extractRenderState",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;drawProgressBar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIIF)V"
            )
    )
    private boolean worldpreview$suppressCenteredProgressBar(
            LevelLoadingScreen screen,
            GuiGraphicsExtractor graphics,
            int left,
            int top,
            int width,
            int height,
            float progress
    ) {
        return !this.worldpreview$isPreviewActive();
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void worldpreview$renderCornerChunkMapAndProgress(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a, CallbackInfo ci) {
        if (!this.worldpreview$isPreviewActive()) {
            return;
        }
        if (WorldPreview.isAdoptedPreview() || WorldPreview.chunkMapPos == 3) {
            return;
        }
        ChunkLoadStatusView statusView = this.loadTracker != null ? this.loadTracker.statusView() : null;
        if (statusView == null) {
            return;
        }
        int cx;
        int cy;
        switch (WorldPreview.chunkMapPos) {
            case 1 -> {
                cx = this.width - 45;
                cy = this.height - 45;
            }
            case 2 -> {
                cx = 45;
                cy = 55;
            }
            default -> {
                cx = 45;
                cy = this.height - 45;
            }
        }
        LevelLoadingScreen.extractChunksForRendering(graphics, cx, cy, 2, 0, statusView);
        if (this.loadTracker.hasProgress()) {
            int pct = Mth.clamp(Math.round(this.loadTracker.serverProgress() * 100.0F), 0, 100);
            graphics.centeredText(this.font, pct + "%", cx, cy - statusView.radius() * 2 - 14, 0xFFFFFFFF);
        }
    }

    @Inject(method = "onClose", at = @At("TAIL"))
    private void worldpreview$onLoadingScreenClosed(CallbackInfo ci) {
        WorldPreviewHermesCompat.notifyPreviewStateChanged(false);
    }
}
