package me.srmodport.seedqueue;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.ReloadableServerResources;
import net.minecraft.server.WorldStem;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.storage.LevelDataAndDimensions;
import net.minecraft.world.level.storage.PrimaryLevelData;
import org.jetbrains.annotations.Nullable;

/**
 * 26.3 equivalent of AntiResourceReload: caches the immutable datapack resources and baked
 * registry layers from the first created world so background SeedQueue worlds skip the
 * expensive WorldOpenFlows#loadWorldDataBlocking reload (~6s -> <10ms on low-power CPUs).
 */
public final class SeedQueueResourceCache {
    @Nullable
    private static volatile CachedResources cached;

    private SeedQueueResourceCache() {
    }

    public static void captureFrom(WorldStem worldStem) {
        if (worldStem == null) {
            return;
        }
        LevelDataAndDimensions.WorldDataAndGenSettings dataAndGen = worldStem.worldDataAndGenSettings();
        if (!(dataAndGen.data() instanceof PrimaryLevelData primaryData)) {
            return;
        }
        PrimaryLevelData.SpecialWorldProperty specialProperty = primaryData.isFlatWorld()
                ? PrimaryLevelData.SpecialWorldProperty.FLAT
                : (primaryData.isDebugWorld() ? PrimaryLevelData.SpecialWorldProperty.DEBUG : PrimaryLevelData.SpecialWorldProperty.NONE);
        cached = new CachedResources(
                worldStem.dataPackResources(),
                worldStem.registries(),
                dataAndGen.genSettings().dimensions(),
                specialProperty,
                primaryData.worldGenSettingsLifecycle()
        );
        SeedQueue.LOGGER.info("Captured SeedQueueResourceCache (AntiResourceReload for 26.3)");
    }

    public static @Nullable CachedResources get() {
        return cached;
    }

    public static void clear() {
        cached = null;
    }

    public record CachedResources(
            ReloadableServerResources serverResources,
            LayeredRegistryAccess<RegistryLayer> registryAccess,
            WorldDimensions dimensions,
            PrimaryLevelData.SpecialWorldProperty specialWorldProperty,
            Lifecycle lifecycle
    ) {
        public LevelDataAndDimensions.WorldDataAndGenSettings createWorldData(LevelSettings settings, WorldOptions options) {
            PrimaryLevelData data = new PrimaryLevelData(settings, this.specialWorldProperty, this.lifecycle);
            WorldGenSettings genSettings = new WorldGenSettings(options, this.dimensions);
            return new LevelDataAndDimensions.WorldDataAndGenSettings(data, genSettings);
        }
    }
}
