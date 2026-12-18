package me.srmodport.worldpreview;

import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

public interface WorldPreviewServer {
    @Nullable
    WorldPreviewProperties worldpreview$getProperties();

    void worldpreview$setProperties(@Nullable WorldPreviewProperties properties);

    @Nullable
    Vec3 worldpreview$peekPrecomputedSpawnPos();

    @Nullable
    Vec3 worldpreview$consumePrecomputedSpawnPos();

    void worldpreview$setPrecomputedSpawnPos(@Nullable Vec3 pos);

    boolean worldpreview$kill();

    boolean worldpreview$isKilled();
}
