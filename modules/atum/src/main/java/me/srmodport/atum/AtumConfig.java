package me.srmodport.atum;

import me.contaria.speedrunapi.config.api.SpeedrunConfig;
import me.contaria.speedrunapi.config.api.annotations.Config;
import net.minecraft.world.Difficulty;

public class AtumConfig implements SpeedrunConfig {

    @Config.Category("world")
    @Config.Strings.MaxChars(64)
    public String seed = "";

    @Config.Category("world")
    public Difficulty difficulty = Difficulty.EASY;

    @Config.Category("world")
    public boolean hardcore = false;

    @Config.Category("world")
    @Config.Numbers.Whole.Bounds(min = 0, max = 4)
    public int worldPresetIndex = 0;

    @Config.Category("world")
    public boolean generateStructures = true;

    @Config.Category("world")
    public boolean bonusChest = false;

    @Config.Category("general")
    public boolean startAtumOnLaunch = false;

    public AtumConfig() {
        Atum.config = this;
    }

    @Override
    public String modID() {
        return "atum";
    }

    public boolean isSetSeed() {
        return this.seed != null && !this.seed.isBlank();
    }

    /**
     * Kept as a no-op hook because SpeedrunAPI handles JSON persistence automatically.
     */
    public void load() {
    }

    public void save() {
    }
}
