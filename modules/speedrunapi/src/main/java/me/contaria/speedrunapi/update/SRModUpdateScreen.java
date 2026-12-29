package me.contaria.speedrunapi.update;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * First-notice update popup shown once per new release when idling on TitleScreen.
 * Contains:
 *  - List of outdated installed srmod-port mods (old -> new)
 *  - Default-checked "Don't remind me again for this version" checkbox
 *  - "Open Releases" and "Close" buttons
 */
public final class SRModUpdateScreen extends Screen {
    private static final int PANEL_PADDING_X = 18;
    private static final int LINE_HEIGHT = 13;

    private final Screen parent;
    private final SRModUpdateChecker.UpdateResult result;

    private Checkbox dontRemindCheckbox;
    private boolean dontRemindChecked = true;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private int listStartY;

    public SRModUpdateScreen(Screen parent, SRModUpdateChecker.UpdateResult result) {
        super(Component.translatable("speedrunapi.update.title", result.releaseTag()));
        this.parent = parent;
        this.result = result;
    }

    public boolean isDontRemindChecked() {
        return this.dontRemindCheckbox != null ? this.dontRemindCheckbox.selected() : this.dontRemindChecked;
    }

    public void setDontRemindChecked(boolean checked) {
        this.dontRemindChecked = checked;
        if (this.dontRemindCheckbox != null && this.dontRemindCheckbox.selected() != checked) {
            this.dontRemindCheckbox.onPress(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_SPACE, 0, 0));
        }
    }

    @Override
    protected void init() {
        List<SRModUpdateChecker.ModUpdate> mods = this.result.outdatedMods();
        int visibleLines = Math.min(mods.size(), 6);

        int maxLineWidth = Math.max(
                this.font.width(this.title),
                this.font.width(Component.translatable("speedrunapi.update.subtitle"))
        );
        for (int i = 0; i < visibleLines; i++) {
            maxLineWidth = Math.max(maxLineWidth, this.font.width(formatModLine(mods.get(i))));
        }

        this.panelWidth = Math.min(this.width - 20, Math.max(270, maxLineWidth + PANEL_PADDING_X * 2));
        this.panelHeight = 104 + visibleLines * LINE_HEIGHT;
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = Math.max(12, (this.height - this.panelHeight) / 2);
        this.listStartY = this.panelTop + 40;

        int checkboxY = this.listStartY + visibleLines * LINE_HEIGHT + 8;
        Component checkboxLabel = Component.translatable("speedrunapi.update.dont_remind");
        int checkboxWidth = Checkbox.getBoxSize(this.font) + 4 + this.font.width(checkboxLabel);
        int checkboxX = this.width / 2 - checkboxWidth / 2;
        this.dontRemindCheckbox = this.addRenderableWidget(
                Checkbox.builder(checkboxLabel, this.font)
                        .pos(checkboxX, checkboxY)
                        .selected(this.dontRemindChecked)
                        .onValueChange((box, value) -> this.dontRemindChecked = value)
                        .build()
        );

        int buttonY = checkboxY + 24;
        int openW = 132;
        int closeW = 92;
        int gap = 10;
        int buttonsLeft = this.width / 2 - (openW + gap + closeW) / 2;

        this.addRenderableWidget(
                Button.builder(Component.translatable("speedrunapi.update.open_releases"), btn -> {
                    this.persistDismissIfChecked();
                    SRModUpdateChecker.openReleasesPage(this.result.releaseUrl());
                    this.returnToParent();
                }).bounds(buttonsLeft, buttonY, openW, 20).build()
        );

        this.addRenderableWidget(
                Button.builder(Component.translatable("speedrunapi.update.close"), btn -> {
                    this.onClose();
                }).bounds(buttonsLeft + openW + gap, buttonY, closeW, 20).build()
        );
    }

    private void persistDismissIfChecked() {
        if (this.isDontRemindChecked()) {
            SRModUpdateChecker.dismissRelease(this.result.releaseTag());
        }
    }

    private void returnToParent() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    @Override
    public void onClose() {
        this.persistDismissIfChecked();
        this.returnToParent();
    }

    private static Component formatModLine(SRModUpdateChecker.ModUpdate mod) {
        return Component.literal("• " + mod.modName() + " : ")
                .withStyle(ChatFormatting.WHITE)
                .append(Component.literal(mod.shortInstalled()).withStyle(ChatFormatting.GRAY))
                .append(Component.literal(" -> ").withStyle(ChatFormatting.GOLD))
                .append(Component.literal(mod.shortLatest()).withStyle(ChatFormatting.GREEN));
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractBackground(graphics, mouseX, mouseY, a);

        int left = this.panelLeft;
        int top = this.panelTop;
        int right = left + this.panelWidth;
        int bottom = top + this.panelHeight;
        graphics.fill(left, top, right, bottom, 0xDD14161C);
        int border = 0xFF4A6B8A;
        graphics.fill(left, top, right, top + 1, border);
        graphics.fill(left, bottom - 1, right, bottom, border);
        graphics.fill(left, top, left + 1, bottom, border);
        graphics.fill(right - 1, top, right, bottom, border);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractRenderState(graphics, mouseX, mouseY, a);

        int left = this.panelLeft;
        int top = this.panelTop;
        graphics.centeredText(this.font, this.title, this.width / 2, top + 10, 0xFFFFD54F);
        graphics.centeredText(this.font, Component.translatable("speedrunapi.update.subtitle"), this.width / 2, top + 25, 0xFFCCCCCC);

        List<SRModUpdateChecker.ModUpdate> mods = this.result.outdatedMods();
        int visibleLines = Math.min(mods.size(), 6);
        int textX = left + PANEL_PADDING_X;
        for (int i = 0; i < visibleLines; i++) {
            graphics.text(this.font, formatModLine(mods.get(i)), textX, this.listStartY + i * LINE_HEIGHT, 0xFFFFFFFF, false);
        }
    }
}
