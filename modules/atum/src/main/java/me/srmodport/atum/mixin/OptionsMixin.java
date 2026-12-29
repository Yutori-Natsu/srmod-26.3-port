package me.srmodport.atum.mixin;

import me.srmodport.atum.Atum;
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
    private void atum$registerKeyMappings(CallbackInfo ci) {
        if (Atum.resetKey == null) {
            return;
        }
        List<KeyMapping> list = new ArrayList<>(Arrays.asList(this.keyMappings));
        list.remove(Atum.resetKey);
        list.add(Atum.resetKey);
        this.keyMappings = list.toArray(new KeyMapping[0]);
    }
}
