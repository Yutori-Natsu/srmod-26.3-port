package me.srmodport.worldpreview;

import me.contaria.speedrunapi.config.api.SpeedrunConfig;
import me.contaria.speedrunapi.config.api.annotations.Config;

public class WorldPreviewConfig implements SpeedrunConfig {

    public boolean enabled = true;

    @Config.Numbers.Whole.Bounds(min = 0, max = 3)
    public int chunkMapPos = 0;

    @Config.Numbers.Whole.Bounds(min = 1, max = 64)
    public int chunksPerFrame = 64;

    public boolean killOnReset = true;

    public WorldPreviewConfig() {
        WorldPreview.config = this;
    }

    @Override
    public String modID() {
        return "worldpreview";
    }

    @Override
    public void finishLoading() {
        WorldPreview.enabled = this.enabled;
        WorldPreview.chunkMapPos = this.chunkMapPos;
    }

    @Override
    public void preSave() {
        this.enabled = WorldPreview.enabled;
        this.chunkMapPos = WorldPreview.chunkMapPos;
    }
}
