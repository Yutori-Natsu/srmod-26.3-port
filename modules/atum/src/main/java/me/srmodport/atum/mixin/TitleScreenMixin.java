package me.srmodport.atum.mixin;

import me.srmodport.atum.Atum;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Supplier;

@Mixin(TitleScreen.class)
public abstract class TitleScreenMixin extends Screen {

    @Unique
    private static final Identifier ATUM_GOLDEN_BOOTS_TEXTURE = Identifier.withDefaultNamespace("textures/item/golden_boots.png");

    protected TitleScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void atum$onTitleScreenInit(CallbackInfo ci) {
        if (Atum.isRunning()) {
            Atum.createNewWorld(this.minecraft);
            return;
        }

        int buttonY = this.height / 4 + 48;
        int buttonX = this.width / 2 - 124;
        Button resetButton = new Button(
                buttonX,
                buttonY,
                20,
                20,
                Component.empty(),
                button -> Atum.createNewWorld(this.minecraft),
                Supplier::get
        ) {
            @Override
            protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
                this.extractDefaultSprite(graphics);
                graphics.blit(
                        RenderPipelines.GUI_TEXTURED,
                        ATUM_GOLDEN_BOOTS_TEXTURE,
                        this.getX() + 2,
                        this.getY() + 2,
                        0.0F,
                        0.0F,
                        16,
                        16,
                        16,
                        16,
                        ARGB.white(this.alpha)
                );
            }
        };
        resetButton.setTooltip(Tooltip.create(Component.translatable("atum.menu.reset")));
        this.addRenderableWidget(resetButton);
    }
}
