package me.srmodport.worldpreview.mixin.server;

import me.srmodport.fastreset.FastReset;
import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewProperties;
import me.srmodport.worldpreview.WorldPreviewServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.WorldData;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin implements WorldPreviewServer {

    @Shadow
    public abstract ServerLevel overworld();

    @Shadow
    public abstract boolean isRunning();

    @Shadow
    public abstract WorldData getWorldData();

    @Unique
    private boolean worldpreview$isNewWorld;

    @Unique
    private volatile boolean worldpreview$killed;

    @Unique
    @Nullable
    private volatile WorldPreviewProperties worldpreview$properties;

    @Unique
    @Nullable
    private volatile Vec3 worldpreview$precomputedSpawnPos;

    @Override
    public @Nullable WorldPreviewProperties worldpreview$getProperties() {
        return this.worldpreview$properties;
    }

    @Override
    public void worldpreview$setProperties(@Nullable WorldPreviewProperties properties) {
        this.worldpreview$properties = properties;
    }

    @Override
    public @Nullable Vec3 worldpreview$peekPrecomputedSpawnPos() {
        return this.worldpreview$precomputedSpawnPos;
    }

    @Override
    public @Nullable Vec3 worldpreview$consumePrecomputedSpawnPos() {
        Vec3 pos = this.worldpreview$precomputedSpawnPos;
        this.worldpreview$precomputedSpawnPos = null;
        return pos;
    }

    @Override
    public void worldpreview$setPrecomputedSpawnPos(@Nullable Vec3 pos) {
        this.worldpreview$precomputedSpawnPos = pos;
    }

    @Override
    public boolean worldpreview$kill() {
        boolean firstKill = !this.worldpreview$killed;
        this.worldpreview$killed = true;
        WorldPreviewProperties props = this.worldpreview$properties;
        if (props != null) {
            return props.kill() || firstKill;
        }
        if (firstKill) {
            MinecraftServer self = (MinecraftServer) (Object) this;
            FastReset.fastReset(self);
            self.halt(false);
        }
        return firstKill;
    }

    @Override
    public boolean worldpreview$isKilled() {
        WorldPreviewProperties props = this.worldpreview$properties;
        return this.worldpreview$killed || (props != null && props.isKilled());
    }

    @Inject(method = "createLevels", at = @At("HEAD"))
    private void worldpreview$detectNewWorld(CallbackInfo ci) {
        // Match 1.16.1 WorldPreview (START_ON_OLD_WORLDS = false): only trigger preview on new worlds,
        // never when re-opening an already-initialized saved world.
        this.worldpreview$isNewWorld = !this.getWorldData().overworldData().isInitialized();
    }

    @Inject(method = "prepareLevels", at = @At("HEAD"))
    private void worldpreview$onPrepareLevelsHead(CallbackInfo ci) {
        if (!this.isRunning() || !this.worldpreview$isNewWorld || this.worldpreview$isKilled()) {
            return;
        }
        WorldPreview.configure(this.overworld());
    }

    @Inject(
            method = "prepareLevels",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/MinecraftServer;waitUntilNextTick()V",
                    shift = At.Shift.AFTER
            ),
            cancellable = true
    )
    private void worldpreview$abortPrepareLevelsIfKilled(CallbackInfo ci) {
        if (this.worldpreview$isKilled() || !this.isRunning()) {
            ci.cancel();
        }
    }

    @Inject(method = "prepareLevels", at = @At("TAIL"))
    private void worldpreview$onPrepareLevelsTail(CallbackInfo ci) {
        if (!this.isRunning() || !this.worldpreview$isNewWorld || this.worldpreview$isKilled()) {
            return;
        }
        WorldPreviewProperties props = this.worldpreview$properties;
        if (props != null) {
            ServerLevel overworld = this.overworld();
            if (this.worldpreview$precomputedSpawnPos == null) {
                Vec3 exactSpawn = WorldPreview.precomputePlayerSpawn(overworld, props);
                if (exactSpawn != null) {
                    this.worldpreview$precomputedSpawnPos = exactSpawn;
                    props.setExactSpawnPos(exactSpawn);
                }
            }
            WorldPreview.flushGeneratedChunks(overworld, props, 3);
            props.markGenerationFinished();
        }
    }
}
