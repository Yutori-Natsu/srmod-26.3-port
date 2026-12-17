package me.srmodport.worldpreview;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ClientLevel;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Reflection-safe compatibility bridge for Sodium 0.9.x on Minecraft 26.3.
 *
 * <p>In Sodium 0.9.x, {@code ClientChunkCacheMixin} notifies {@code ChunkTracker} with
 * {@code FLAG_HAS_BLOCK_DATA (1)} inside {@code replaceWithPacketData}, while
 * {@code ClientPacketListenerMixin} notifies {@code FLAG_HAS_LIGHT_DATA (2)} when a light
 * packet arrives. Because WorldPreview applies light data directly to {@code LevelLightEngine}
 * without a real {@code ClientPacketListener}, we explicitly forward {@code FLAG_HAS_LIGHT_DATA}
 * to the preview {@code ClientLevel}'s {@code ChunkTracker} so Sodium compiles and renders
 * preview chunks identically to in-world chunks.
 */
public final class SodiumPreviewCompat {
    private static final int FLAG_HAS_BLOCK_DATA = 1;
    private static final int FLAG_HAS_LIGHT_DATA = 2;
    private static final int FLAG_ALL = FLAG_HAS_BLOCK_DATA | FLAG_HAS_LIGHT_DATA;
    private static final boolean HAS_SODIUM = FabricLoader.getInstance().isModLoaded("sodium");

    private static volatile boolean initialized;
    private static Method getTrackerMethod;
    private static Method onChunkStatusAddedMethod;
    private static Method onChunkStatusRemovedMethod;
    private static Method getReadyChunksMethod;
    private static Method collectionSizeMethod;
    private static Method sodiumOptionsMethod;
    private static Field performanceField;
    private static Field chunkBuilderThreadsField;

    private SodiumPreviewCompat() {
    }

    public static boolean isSodiumLoaded() {
        return HAS_SODIUM;
    }

    private static void ensureInitialized() {
        if (initialized) {
            return;
        }
        synchronized (SodiumPreviewCompat.class) {
            if (initialized) {
                return;
            }
            if (HAS_SODIUM) {
                try {
                    Class<?> holderClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTrackerHolder");
                    Class<?> trackerClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTracker");
                    getTrackerMethod = holderClass.getMethod("get", ClientLevel.class);
                    onChunkStatusAddedMethod = trackerClass.getMethod("onChunkStatusAdded", int.class, int.class, int.class);
                    onChunkStatusRemovedMethod = trackerClass.getMethod("onChunkStatusRemoved", int.class, int.class, int.class);
                    getReadyChunksMethod = trackerClass.getMethod("getReadyChunks");
                    collectionSizeMethod = getReadyChunksMethod.getReturnType().getMethod("size");
                } catch (Throwable t) {
                    WorldPreview.LOGGER.warn("Failed to bind Sodium ChunkTracker reflection bridge", t);
                }
                try {
                    Class<?> sodiumModClass = Class.forName("net.caffeinemc.mods.sodium.client.SodiumClientMod");
                    sodiumOptionsMethod = sodiumModClass.getMethod("options");
                    Class<?> optionsClass = sodiumOptionsMethod.getReturnType();
                    performanceField = optionsClass.getField("performance");
                    chunkBuilderThreadsField = performanceField.getType().getField("chunkBuilderThreads");
                } catch (Throwable t) {
                    WorldPreview.LOGGER.warn("Failed to bind Sodium chunkBuilderThreads reflection bridge", t);
                }
            }
            initialized = true;
        }
    }

    public static void onLightDataReceived(ClientLevel level, int chunkX, int chunkZ) {
        if (!HAS_SODIUM || level == null) {
            return;
        }
        ensureInitialized();
        Method getTracker = getTrackerMethod;
        Method onAdded = onChunkStatusAddedMethod;
        if (getTracker == null || onAdded == null) {
            return;
        }
        try {
            Object tracker = getTracker.invoke(null, level);
            if (tracker != null) {
                onAdded.invoke(tracker, chunkX, chunkZ, FLAG_HAS_LIGHT_DATA);
            }
        } catch (Throwable t) {
            WorldPreview.LOGGER.debug("Sodium ChunkTracker light notify failed for ({}, {})", chunkX, chunkZ, t);
        }
    }

    /**
     * Marks a single empty boundary halo chunk with {@code FLAG_ALL} in Sodium's {@code ChunkTracker}
     * so adjacent real loaded preview chunks satisfy Sodium's 3x3 neighbor check and mesh cleanly.
     */
    public static void markHaloChunk(ClientLevel level, int chunkX, int chunkZ) {
        if (!HAS_SODIUM || level == null) {
            return;
        }
        ensureInitialized();
        Method getTracker = getTrackerMethod;
        Method onAdded = onChunkStatusAddedMethod;
        if (getTracker == null || onAdded == null) {
            return;
        }
        try {
            Object tracker = getTracker.invoke(null, level);
            if (tracker != null) {
                onAdded.invoke(tracker, chunkX, chunkZ, FLAG_ALL);
            }
        } catch (Throwable t) {
            WorldPreview.LOGGER.debug("Sodium ChunkTracker halo notify failed for ({}, {})", chunkX, chunkZ, t);
        }
    }

    /**
     * Clears placeholder halo flags from a chunk coordinate before real block/light data replaces it,
     * ensuring Sodium's {@code ChunkTracker} processes the real arrival instead of early-returning.
     */
    public static void clearHaloChunk(ClientLevel level, int chunkX, int chunkZ) {
        if (!HAS_SODIUM || level == null) {
            return;
        }
        ensureInitialized();
        Method getTracker = getTrackerMethod;
        Method onRemoved = onChunkStatusRemovedMethod;
        if (getTracker == null || onRemoved == null) {
            return;
        }
        try {
            Object tracker = getTracker.invoke(null, level);
            if (tracker != null) {
                onRemoved.invoke(tracker, chunkX, chunkZ, FLAG_ALL);
            }
        } catch (Throwable t) {
            WorldPreview.LOGGER.debug("Sodium ChunkTracker halo clear failed for ({}, {})", chunkX, chunkZ, t);
        }
    }

    public static int getReadyChunkCount(ClientLevel level) {
        if (!HAS_SODIUM || level == null) {
            return -1;
        }
        ensureInitialized();
        Method getTracker = getTrackerMethod;
        Method getReady = getReadyChunksMethod;
        Method sizeMethod = collectionSizeMethod;
        if (getTracker == null || getReady == null || sizeMethod == null) {
            return -1;
        }
        try {
            Object tracker = getTracker.invoke(null, level);
            if (tracker != null) {
                Object ready = getReady.invoke(tracker);
                if (ready != null) {
                    return (Integer) sizeMethod.invoke(ready);
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /**
     * Temporarily overrides Sodium's {@code performance.chunkBuilderThreads} while initializing or
     * reloading a WorldPreview LevelRenderer so each Wall tile spawns 1 worker thread instead of
     * N (e.g. 10) OS threads, eliminating massive thread creation/join storms during Wall resetting.
     */
    public static void runWithPreviewBuilderThreads(int threads, Runnable action) {
        if (!HAS_SODIUM) {
            action.run();
            return;
        }
        ensureInitialized();
        Method optionsMethod = sodiumOptionsMethod;
        Field perfField = performanceField;
        Field threadsField = chunkBuilderThreadsField;
        if (optionsMethod == null || perfField == null || threadsField == null) {
            action.run();
            return;
        }
        Object perf = null;
        int prevThreads = 0;
        boolean modified = false;
        try {
            Object options = optionsMethod.invoke(null);
            if (options != null) {
                perf = perfField.get(options);
                if (perf != null) {
                    prevThreads = threadsField.getInt(perf);
                    if (prevThreads != threads) {
                        threadsField.setInt(perf, threads);
                        modified = true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            action.run();
        } finally {
            if (modified && perf != null) {
                try {
                    threadsField.setInt(perf, prevThreads);
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
