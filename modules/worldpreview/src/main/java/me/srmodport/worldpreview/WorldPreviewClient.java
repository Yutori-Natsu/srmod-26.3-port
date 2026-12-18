package me.srmodport.worldpreview;

/**
 * Duck interface on {@link net.minecraft.client.Minecraft} for cleanly aborting
 * an in-progress singleplayer world load from WorldPreview.
 */
public interface WorldPreviewClient {
    void worldpreview$closePendingConnection();
}
