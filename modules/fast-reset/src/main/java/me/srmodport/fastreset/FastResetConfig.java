package me.srmodport.fastreset;

import me.contaria.speedrunapi.config.api.SpeedrunConfig;

public class FastResetConfig implements SpeedrunConfig {

    public ButtonLocation buttonLocation = ButtonLocation.BOTTOM_RIGHT;

    public boolean alwaysSaveAfter = false;

    public FastResetConfig() {
        FastReset.config = this;
    }

    @Override
    public String modID() {
        return "fast_reset";
    }

    public enum ButtonLocation {
        BOTTOM_RIGHT,
        HIDE
    }
}
