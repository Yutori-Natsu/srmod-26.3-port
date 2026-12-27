package me.srmodport.worldpreview;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.PlayerSpawnFinder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Multi-instance-ready WorldPreview manager for Minecraft 26.3.
 */
public final class WorldPreview implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("WorldPreview");

    public static KeyMapping resetKey;
    public static KeyMapping freezeKey;
    public static KeyMapping cycleChunkMapKey;

    public static WorldPreviewConfig config = new WorldPreviewConfig();

    @Nullable
    public static volatile WorldPreviewProperties activePreview;
    private static volatile boolean adoptedPreview = false;
    public static volatile boolean freezePreview = false;
    public static volatile int chunkMapPos = 0;
    public static volatile boolean enabled = true;
    private static volatile boolean inDoWorldLoad = false;
    private static volatile boolean abortingPreview = false;

    /**
     * Optional hook for SeedQueue to intercept newly created WorldPreviewProperties
     * for background servers instead of binding them as the singleplayer activePreview.
     */
    @Nullable
    private static volatile Consumer<WorldPreviewProperties> externalPropertiesConsumer;

    /**
     * Optional hook for SeedQueue to skip chunk packet serialization for queued servers
     * when chunkmapOnly mode is active.
     */
    @Nullable
    private static volatile Predicate<MinecraftServer> chunkCapturePredicate;

    /**
     * Optional hook for SeedQueue to render multi-world Wall previews during GameRenderer#extract
     * BEFORE gui.extractRenderState runs.
     */
    @Nullable
    private static volatile Consumer<DeltaTracker> preGuiRenderHook;

    @Override
    public void onInitializeClient() {
        WorldPreviewHermesCompat.init();
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("worldpreview", "worldpreview"));
        resetKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.world_preview.reset",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_H,
                category
        ));
        freezeKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.world_preview.freeze",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_J,
                category
        ));
        cycleChunkMapKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.world_preview.cycle_chunkmap",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_K,
                category
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (freezeKey.consumeClick()) {
                freezePreview = !freezePreview;
            }
            while (cycleChunkMapKey.consumeClick()) {
                chunkMapPos = (chunkMapPos + 1) % 4;
                if (config != null) {
                    config.chunkMapPos = chunkMapPos;
                }
            }
            while (resetKey.consumeClick()) {
                if (client.gui.screen() instanceof LevelLoadingScreen) {
                    if (config == null || config.killOnReset) {
                        abortActivePreview(client);
                    }
                }
            }
        });
    }

    public static void setExternalPropertiesConsumer(@Nullable Consumer<WorldPreviewProperties> consumer) {
        externalPropertiesConsumer = consumer;
    }

    public static void setChunkCapturePredicate(@Nullable Predicate<MinecraftServer> predicate) {
        chunkCapturePredicate = predicate;
    }

    public static boolean shouldCaptureChunks(MinecraftServer server) {
        if (!enabled) {
            return false;
        }
        Predicate<MinecraftServer> predicate = chunkCapturePredicate;
        return predicate == null || predicate.test(server);
    }

    public static void setPreGuiRenderHook(@Nullable Consumer<DeltaTracker> hook) {
        preGuiRenderHook = hook;
    }

    public static void runPreGuiRenderHook(DeltaTracker deltaTracker) {
        Consumer<DeltaTracker> hook = preGuiRenderHook;
        if (hook != null) {
            hook.accept(deltaTracker);
        }
    }

    public static boolean inPreview() {
        return activePreview != null && !activePreview.isKilled() && activePreview.hasRenderedTerrain();
    }

    public static boolean isAdoptedPreview() {
        return adoptedPreview && activePreview != null && !activePreview.isKilled();
    }

    public static void setInDoWorldLoad(boolean value) {
        inDoWorldLoad = value;
    }

    public static boolean isInDoWorldLoad() {
        return inDoWorldLoad;
    }

    /**
     * Aborts the currently loading singleplayer world cleanly from LevelLoadingScreen
     * (either during {@code Minecraft#doWorldLoad}'s {@code waitForServer} loop or during
     * {@code PrepareSpawnTask}) and transitions back to {@link TitleScreen} (which lets Atum /
     * SeedQueue immediately open SeedQueueWallScreen or reset cleanly).
     */
    public static void abortActivePreview(Minecraft mc) {
        if (mc == null) {
            return;
        }
        WorldPreviewProperties preview = activePreview;
        if (preview != null) {
            preview.kill();
        }
        MinecraftServer server = mc.getSingleplayerServer();
        if (server instanceof WorldPreviewServer wpServer) {
            wpServer.worldpreview$kill();
        }
        if (inDoWorldLoad) {
            // MinecraftMixin breaks out of doWorldLoad's waitForServer loop on the next iteration
            // and calls completeAbortedDoWorldLoad(mc) once the profiler section has popped cleanly.
            return;
        }
        mc.schedule(() -> finishAbortedPreview(mc));
    }

    /**
     * Called from {@code MinecraftMixin} right after breaking out of {@code doWorldLoad}'s
     * {@code waitForServer} loop when the loading world was killed.
     */
    public static void completeAbortedDoWorldLoad(Minecraft mc) {
        RenderSystem.assertOnRenderThread();
        if (abortingPreview) {
            return;
        }
        abortingPreview = true;
        try {
            try {
                clearActivePreview();
            } catch (Throwable t) {
                LOGGER.warn("Deferred preview cleanup after abort", t);
            }
            if (mc instanceof WorldPreviewClient wpClient) {
                wpClient.worldpreview$closePendingConnection();
            }
            if (mc.level != null || mc.getSingleplayerServer() != null) {
                mc.disconnectWithProgressScreen();
            }
            // Defer opening TitleScreen to the next client task drain (mc.schedule, NOT mc.execute)
            // so doWorldLoad's callers (e.g. SeedQueue#play's try/finally, WorldOpenFlows) finish unwinding cleanly first.
            mc.schedule(() -> {
                if (mc.getSingleplayerServer() == null && mc.level == null) {
                    mc.gui.setScreen(new TitleScreen());
                }
            });
        } finally {
            abortingPreview = false;
        }
    }

    /**
     * Completes an abort triggered after {@code doWorldLoad} already returned (e.g. during
     * {@code PrepareSpawnTask} while {@code pendingConnection != null}).
     */
    public static void finishAbortedPreview(Minecraft mc) {
        RenderSystem.assertOnRenderThread();
        if (abortingPreview) {
            return;
        }
        abortingPreview = true;
        try {
            try {
                clearActivePreview();
            } catch (Throwable t) {
                LOGGER.warn("Deferred preview cleanup after abort", t);
            }
            if (mc instanceof WorldPreviewClient wpClient) {
                wpClient.worldpreview$closePendingConnection();
            }
            if (mc.level != null || mc.getSingleplayerServer() != null) {
                mc.disconnectWithProgressScreen();
            }
            if (mc.getSingleplayerServer() == null && mc.level == null) {
                mc.gui.setScreen(new TitleScreen());
            }
        } finally {
            abortingPreview = false;
        }
    }

    /**
     * Blits an offscreen WorldPreview TextureTarget opaquely (ignoring clearPass alpha=0).
     */
    public static void blitPreview(
            GuiGraphicsExtractor graphics,
            GpuTextureView textureView,
            int x0,
            int y0,
            int x1,
            int y1
    ) {
        graphics.innerBlit(
                RenderPipelines.GUI_OPAQUE_TEXTURED_BACKGROUND,
                textureView,
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR),
                x0,
                y0,
                x1,
                y1,
                0.0F,
                1.0F,
                1.0F,
                0.0F,
                -1
        );
    }

    /**
     * Blits a 2D texture opaquely with nearest-neighbor filtering (top-down UVs, e.g. DynamicTexture chunkmap).
     */
    public static void blitNearest(
            GuiGraphicsExtractor graphics,
            GpuTextureView textureView,
            int x0,
            int y0,
            int x1,
            int y1
    ) {
        graphics.innerBlit(
                RenderPipelines.GUI_OPAQUE_TEXTURED_BACKGROUND,
                textureView,
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST),
                x0,
                y0,
                x1,
                y1,
                0.0F,
                1.0F,
                0.0F,
                1.0F,
                -1
        );
    }

    /**
     * Called from MinecraftServerMixin at the start of prepareLevels().
     */
    public static void configure(ServerLevel overworld) {
        if (overworld == null) {
            return;
        }
        MinecraftServer server = overworld.getServer();
        // Use overworldData().getRespawnData() directly because MinecraftServer#effectiveRespawnData
        // (returned by overworld.getRespawnData()) is still (0,0,0) until after prepareLevels() completes!
        LevelData.RespawnData respawnData = server.getWorldData().overworldData().getRespawnData();
        BlockPos spawnPos = respawnData.pos();
        int radius = Math.min(8, Math.max(3, Minecraft.getInstance().options.getEffectiveRenderDistance()));

        WorldPreviewProperties props = new WorldPreviewProperties(overworld, spawnPos, respawnData.yaw(), respawnData.pitch(), radius);
        props.setCaptureChunks(shouldCaptureChunks(server));
        if (server instanceof WorldPreviewServer wpServer) {
            wpServer.worldpreview$setProperties(props);
            // Precompute exact PlayerSpawnFinder spawn BEFORE SeedQueue's addTicketAndLoadWithRadius runs
            // so the 3x3/5x5 pregen ring is centered on the ACTUAL player spawn chunk (not worldSpawnChunk,
            // which sits at local (0,0) and otherwise leaves the player on the edge of the 3x3 staring into void!).
            Vec3 exactSpawn = precomputePlayerSpawn(overworld, props);
            if (exactSpawn != null) {
                wpServer.worldpreview$setPrecomputedSpawnPos(exactSpawn);
                props.setExactSpawnPos(exactSpawn);
            }
        }
        // Enqueue any chunks already generated to FULL during setInitialSpawn() / findSpawn().
        if (props.isCaptureChunks()) {
            flushGeneratedChunks(overworld, props, 1);
        }

        Consumer<WorldPreviewProperties> consumer = externalPropertiesConsumer;
        if (consumer != null) {
            consumer.accept(props);
            return;
        }

        freezePreview = false;
        adoptedPreview = false;
        setActivePreviewFromAnyThread(props);
    }

    public static void setActivePreviewFromAnyThread(@Nullable WorldPreviewProperties props) {
        WorldPreviewProperties prev = activePreview;
        activePreview = props;
        if (prev != null && prev != props) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.schedule(prev::close);
            }
        }
    }

    /**
     * Checks whether the 3x3 chunks around world spawn have all reached {@code ChunkStatus.FULL},
     * and if so immediately runs {@link #precomputePlayerSpawn} so singleplayer previews lock onto
     * the exact player spawn coordinate as early as ~4-8% (matching 1.16.1 WorldPreview) with zero
     * extra chunk generation.
     */
    @Nullable
    public static Vec3 tryPrecomputePlayerSpawnEarly(ServerLevel overworld, WorldPreviewProperties props) {
        if (overworld == null || props == null || props.isKilled()) {
            return null;
        }
        MinecraftServer server = overworld.getServer();
        if (!server.isRunning()) {
            return null;
        }
        BlockPos worldSpawn = server.getWorldData().overworldData().getRespawnData().pos();
        ChunkPos center = ChunkPos.containing(worldSpawn);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (overworld.getChunkSource().getChunk(center.x() + dx, center.z() + dz, ChunkStatus.FULL, false) == null) {
                    return null;
                }
            }
        }
        return precomputePlayerSpawn(overworld, props);
    }

    /**
     * Precomputes the exact initial player spawn position using vanilla's {@link PlayerSpawnFinder#findSpawn}
     * once the initial spawn chunks are loaded at the end of {@code prepareLevels()}.
     * Because the default {@code RESPAWN_RADIUS} (10 blocks) always lies within the 3x3 chunks already
     * generated around world spawn, this completes in microseconds with zero extra chunk generation
     * and guarantees the preview camera matches the exact block where the player spawns.
     */
    @Nullable
    public static Vec3 precomputePlayerSpawn(ServerLevel overworld, WorldPreviewProperties props) {
        if (overworld == null || props == null || props.isKilled()) {
            return null;
        }
        MinecraftServer server = overworld.getServer();
        if (!server.isRunning()) {
            return null;
        }
        int respawnRadius = overworld.getGameRules().get(GameRules.RESPAWN_RADIUS);
        if (respawnRadius > 16) {
            return null;
        }
        try {
            BlockPos worldSpawn = server.getWorldData().overworldData().getRespawnData().pos();
            CompletableFuture<Vec3> future = PlayerSpawnFinder.findSpawn(overworld, worldSpawn);
            server.managedBlock(() -> future.isDone() || !server.isRunning() || props.isKilled());
            if (future.isDone() && !future.isCompletedExceptionally() && !future.isCancelled()) {
                return future.join();
            }
        } catch (Throwable t) {
            LOGGER.debug("WorldPreview precomputePlayerSpawn skipped", t);
        }
        return null;
    }

    /**
     * Pushes any already-generated FULL chunks around spawn into WorldPreviewProperties.
     * In Minecraft 26.3, {@code ChunkMap#onChunkReadyToSend} only fires for BLOCK_TICKING chunks
     * (level <= 32, radius r-1), while the outer ring of {@code addTicketAndLoadWithRadius(..., r)}
     * reaches ChunkStatus.FULL (level == 33). Flushing FULL chunks at the end of prepareLevels()
     * gives WorldPreview all 9/25/49 generated chunks (critical for radius=1 previews!).
     */
    public static void flushGeneratedChunks(ServerLevel overworld, WorldPreviewProperties props, int scanRadius) {
        if (overworld == null || props == null || props.isKilled() || !props.isCaptureChunks()) {
            return;
        }
        ChunkPos spawnChunk = ChunkPos.containing(props.getSpawnPos());
        for (int dx = -scanRadius; dx <= scanRadius; dx++) {
            for (int dz = -scanRadius; dz <= scanRadius; dz++) {
                ChunkAccess chunk = overworld.getChunkSource().getChunk(
                        spawnChunk.x() + dx,
                        spawnChunk.z() + dz,
                        ChunkStatus.FULL,
                        false
                );
                if (chunk instanceof LevelChunk levelChunk) {
                    props.enqueueChunk(levelChunk, overworld.getLightEngine());
                }
            }
        }
    }

    public static void adoptActivePreview(@Nullable WorldPreviewProperties props) {
        RenderSystem.assertOnRenderThread();
        WorldPreviewProperties prev = activePreview;
        activePreview = props;
        adoptedPreview = props != null;
        freezePreview = false;
        if (prev != null && prev != props) {
            prev.close();
        }
    }

    public static void clearActivePreview() {
        RenderSystem.assertOnRenderThread();
        WorldPreviewProperties prev = activePreview;
        activePreview = null;
        adoptedPreview = false;
        WorldPreviewHermesCompat.notifyPreviewStateChanged(false);
        if (prev != null) {
            prev.close();
        }
    }

    /**
     * Renders any WorldPreviewProperties into its offscreen Blaze3D TextureTarget using its
     * own persistent LevelRenderer & LevelExtractor.
     * Compatible with both OpenGL and Vulkan backends (zero raw GL calls).
     *
     * @return the rendered color GpuTextureView, or null if preview is not yet ready
     */
    @Nullable
    public static GpuTextureView renderOffscreen(
            WorldPreviewProperties props,
            Minecraft mc,
            DeltaTracker deltaTracker,
            int targetWidth,
            int targetHeight
    ) {
        RenderSystem.assertOnRenderThread();
        if (!enabled || mc.level != null || props.isKilled() || !props.ensureClientInitialized(mc)) {
            return null;
        }

        ClientLevel previewLevel = props.getClientLevel();
        LocalPlayer previewPlayer = props.getPreviewPlayer();
        LevelRenderer previewRenderer = props.getPreviewLevelRenderer();
        LevelExtractor previewExtractor = props.getPreviewLevelExtractor();
        if (previewLevel == null || previewPlayer == null || previewRenderer == null || previewExtractor == null) {
            return null;
        }

        ClientLevel prevLevel = mc.level;
        LocalPlayer prevPlayer = mc.player;
        MultiPlayerGameMode prevGameMode = mc.gameMode;
        LevelRenderer prevRenderer = mc.levelRenderer;
        LevelExtractor prevExtractor = mc.levelExtractor;
        Entity prevCameraEntity = mc.getCameraEntity();
        GameRenderer gameRenderer = mc.gameRenderer;

        try {
            mc.level = previewLevel;
            mc.player = previewPlayer;
            mc.gameMode = props.getPreviewGameMode();
            mc.levelRenderer = previewRenderer;
            mc.levelExtractor = previewExtractor;
            mc.setCameraEntity(previewPlayer);

            // Drain chunks BEFORE updating mainCamera so snapping previewPlayer to surfaceY
            // takes effect on the very first rendered frame (zero underground-camera frame).
            props.drainChunkPackets(config != null ? config.chunksPerFrame : 32);
            if (props.getChunksReceived() <= 0) {
                return null;
            }

            gameRenderer.mainCamera.setLevel(previewLevel);
            gameRenderer.mainCamera.setEntity(previewPlayer);
            gameRenderer.mainCamera.update(deltaTracker);
            gameRenderer.mainCamera.tick();
            gameRenderer.mainCamera.update(deltaTracker);

            TextureTarget target = props.getOrCreateRenderTarget(targetWidth, targetHeight);
            if (!props.needsRender()) {
                return target.getColorTextureView();
            }

            WorldPreviewRenderContext.activeTarget = target;
            gameRenderer.lightmapRenderStateExtractor.extract(gameRenderer.gameRenderState.lightmapRenderState, 1.0F);
            gameRenderer.extractCamera(deltaTracker, 1.0F);
            SodiumPreviewCompat.runWithPreviewBuilderThreads(1,
                    () -> previewExtractor.extract(deltaTracker, gameRenderer.mainCamera, 1.0F));

            gameRenderer.globalSettingsUniform.update(
                    target.width,
                    target.height,
                    gameRenderer.gameRenderState.optionsRenderState.glintStrength,
                    previewLevel.getGameTime(),
                    1.0F,
                    gameRenderer.gameRenderState.optionsRenderState.menuBackgroundBlurriness,
                    gameRenderer.gameRenderState.levelRenderState.cameraRenderState.pos,
                    gameRenderer.gameRenderState.optionsRenderState.textureFiltering == TextureFilteringMethod.RGSS
            );

            gameRenderer.lightmap.render(gameRenderer.gameRenderState.lightmapRenderState);
            gameRenderer.renderLevel();
            previewRenderer.endFrame();

            props.markFrameRendered();
            return target.getColorTextureView();
        } catch (Throwable t) {
            LOGGER.warn("WorldPreview offscreen render skipped due to error", t);
            return props.getRenderedFrames() > 0 && props.getRenderTarget() != null
                    ? props.getRenderTarget().getColorTextureView()
                    : null;
        } finally {
            WorldPreviewRenderContext.activeTarget = null;
            gameRenderer.mainCamera.setLevel(prevLevel);
            gameRenderer.mainCamera.setEntity(prevCameraEntity);
            mc.levelRenderer = prevRenderer;
            mc.levelExtractor = prevExtractor;
            mc.level = prevLevel;
            mc.player = prevPlayer;
            mc.gameMode = prevGameMode;
            mc.setCameraEntity(prevCameraEntity);
        }
    }
}
