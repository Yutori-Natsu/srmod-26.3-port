package me.srmodport.worldpreview.mixin.client;

import me.srmodport.worldpreview.WorldPreview;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Mixin(Options.class)
public abstract class OptionsMixin {

    @Mutable
    @Shadow
    @Final
    public KeyMapping[] keyMappings;

    @Inject(method = "load", at = @At("HEAD"))
    private void worldpreview$registerKeyMappings(CallbackInfo ci) {
        List<KeyMapping> extra = new ArrayList<>(3);
        if (WorldPreview.resetKey != null) {
            extra.add(WorldPreview.resetKey);
        }
        if (WorldPreview.freezeKey != null) {
            extra.add(WorldPreview.freezeKey);
        }
        if (WorldPreview.cycleChunkMapKey != null) {
            extra.add(WorldPreview.cycleChunkMapKey);
        }
        if (extra.isEmpty()) {
            return;
        }
        List<KeyMapping> list = new ArrayList<>(Arrays.asList(this.keyMappings));
        list.removeAll(extra);
        list.addAll(extra);
        this.keyMappings = list.toArray(new KeyMapping[0]);
    }
}
