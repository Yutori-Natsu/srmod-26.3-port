package me.srmodport.worldpreview.mixin.server;

import me.srmodport.worldpreview.WorldPreviewProperties;
import me.srmodport.worldpreview.WorldPreviewServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {

    @Shadow
    @Final
    private ServerLevel level;

    @Shadow
    @Final
    private ThreadedLevelLightEngine lightEngine;

    @Inject(method = "onChunkReadyToSend", at = @At("TAIL"))
    private void worldpreview$pushCompletedChunk(ChunkHolder chunkHolder, LevelChunk chunk, CallbackInfo ci) {
        if (this.level.dimension() != Level.OVERWORLD) {
            return;
        }
        if (this.level.getServer() instanceof WorldPreviewServer wpServer) {
            WorldPreviewProperties props = wpServer.worldpreview$getProperties();
            if (props != null) {
                props.enqueueChunk(chunk, this.lightEngine);
            }
        }
    }
}
