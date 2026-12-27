package me.srmodport.worldpreview;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.srmodport.fastreset.FastReset;
import net.minecraft.client.ClientRecipeBook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.CommonListenerCookie;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.ItemActivation;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerLinks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.stats.StatsCounter;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Self-contained, multi-instance-safe per-world preview container for Minecraft 26.3.
 * Each generating world (whether singleplayer or inside SeedQueue's wall) owns its own
 * ClientLevel, LevelRenderer, LevelExtractor, and Blaze3D TextureTarget so multiple worlds
 * can compile and render real 3D terrain concurrently without invalidating each other.
 */
public final class WorldPreviewProperties {
    private final MinecraftServer server;
    private volatile BlockPos spawnPos;
    private volatile ChunkPos spawnChunk;
    @Nullable
    private volatile Vec3 exactSpawnPos;
    private volatile boolean exactSpawnApplied;
    private final float spawnYaw;
    private final float spawnPitch;
    private final int previewRadius;

    private final Queue<ClientboundLevelChunkWithLightPacket> chunkQueue = new ConcurrentLinkedQueue<>();
    private final Set<Long> enqueuedChunkKeys = ConcurrentHashMap.newKeySet();
    private final LongOpenHashSet receivedChunkKeys = new LongOpenHashSet();
    private final LongOpenHashSet haloChunkKeys = new LongOpenHashSet();
    private volatile int chunksEnqueued;
    private volatile boolean generationFinished;
    private volatile boolean snappedToSurface;
    private volatile boolean frontChunkReceived;
    private boolean sodiumHaloMarked;
    private boolean haloNeedsSync;
    private int framesWithoutNewChunks;

    @Nullable
    private ClientLevel clientLevel;
    @Nullable
    private LocalPlayer previewPlayer;
    @Nullable
    private MultiPlayerGameMode previewGameMode;
    @Nullable
    private PreviewRendererPool.PooledRenderer pooledRenderer;
    @Nullable
    private LevelRenderer previewLevelRenderer;
    @Nullable
    private LevelExtractor previewLevelExtractor;
    @Nullable
    private TextureTarget renderTarget;

    private volatile boolean killed;
    private volatile boolean closed;
    private volatile boolean captureChunks = true;
    private volatile int chunksReceived;
    private volatile boolean dirty = true;
    private volatile boolean hasRenderedTerrain;
    private int renderedFrames;
    private int idleFramesAfterCompile;
    boolean loggedDiag;

    public WorldPreviewProperties(ServerLevel overworld, BlockPos spawnPos, float spawnYaw, float spawnPitch, int previewRadius) {
        this.server = overworld.getServer();
        this.spawnPos = spawnPos;
        this.spawnChunk = ChunkPos.containing(spawnPos);
        this.spawnYaw = spawnYaw;
        this.spawnPitch = spawnPitch;
        this.previewRadius = Math.max(6, previewRadius);
    }

    public void setExactSpawnPos(Vec3 exactSpawn) {
        this.exactSpawnPos = exactSpawn;
        BlockPos exactBlock = BlockPos.containing(exactSpawn);
        this.spawnPos = exactBlock;
        this.spawnChunk = ChunkPos.containing(exactBlock);
        this.exactSpawnApplied = false;
        this.dirty = true;
    }

    /**
     * Lazily initializes the lightweight ClientLevel + LocalPlayer + dedicated LevelRenderer/LevelExtractor
     * on the render thread.
     */
    public boolean ensureClientInitialized(Minecraft mc) {
        RenderSystem.assertOnRenderThread();
        if (this.closed || this.killed) {
            return false;
        }
        if (this.clientLevel != null && this.previewPlayer != null
                && this.previewLevelRenderer != null && this.previewLevelExtractor != null) {
            return true;
        }

        ServerLevel overworld = this.server.overworld();
        if (overworld == null) {
            return false;
        }

        PreviewRendererPool.PooledRenderer pooled = PreviewRendererPool.acquire(mc);
        LevelRenderer lr = pooled.levelRenderer();
        LevelExtractor le = pooled.levelExtractor();

        RegistryAccess.Frozen registries = this.server.registryAccess();
        CommonListenerCookie cookie = new CommonListenerCookie(
                new LevelLoadTracker(0L),
                mc.getGameProfile(),
                mc.getTelemetryManager().createWorldSessionManager(false, null, null, null),
                registries,
                FeatureFlags.VANILLA_SET,
                "worldpreview",
                null,
                null,
                Collections.emptyMap(),
                null,
                Collections.emptyMap(),
                ServerLinks.EMPTY,
                Collections.emptyMap(),
                false
        );

        Connection dummyConnection = new Connection(PacketFlow.CLIENTBOUND);
        ClientPacketListener dummyListener = new ClientPacketListener(mc, dummyConnection, cookie);

        Difficulty difficulty = overworld.getDifficulty();
        boolean hardcore = this.server.isHardcore();
        ClientLevel.ClientLevelData levelData = new ClientLevel.ClientLevelData(difficulty, hardcore, false);
        Holder<DimensionType> dimType = overworld.dimensionTypeRegistration();
        long biomeZoomSeed = BiomeManager.obfuscateSeed(overworld.getSeed());

        ClientLevel level = new ClientLevel(
                dummyListener,
                levelData,
                Level.OVERWORLD,
                dimType,
                this.previewRadius,
                this.previewRadius,
                le,
                false,
                biomeZoomSeed,
                overworld.getSeaLevel()
        );
        level.getChunkSource().updateViewCenter(this.spawnChunk.x(), this.spawnChunk.z());

        LocalPlayer player = new LocalPlayer(
                mc,
                level,
                dummyListener,
                new StatsCounter(),
                new ClientRecipeBook(),
                Input.EMPTY,
                false,
                mc.computeChatAbilities(),
                new ItemActivation()
        );
        player.setId(-1);
        // snapTo updates both current pos and xo/yo/zo so Camera lerp starts at exact spawn (not 0,0,0!)
        Vec3 exact = this.exactSpawnPos;
        if (exact != null) {
            player.snapTo(exact.x, exact.y, exact.z, this.spawnYaw, this.spawnPitch);
            this.exactSpawnApplied = true;
            this.snappedToSurface = true;
        } else {
            player.snapTo(this.spawnPos.getX() + 0.5, this.spawnPos.getY(), this.spawnPos.getZ() + 0.5, this.spawnYaw, this.spawnPitch);
        }
        player.setOldPosAndRot();
        try {
            ClientboundSetTimePacket timePacket = this.server.clockManager().createFullSyncPacket();
            level.setTimeFromServer(timePacket.gameTime());
            level.clockManager().handleUpdates(timePacket.gameTime(), timePacket.clockUpdates());
        } catch (Throwable ignored) {
            level.setTimeFromServer(1000L);
        }

        // Bind preview LevelExtractor ONCE with mc.levelRenderer/levelExtractor swapped
        // so Sodium's LevelExtractorMixin attaches to THIS preview's own SodiumWorldRenderer!
        // Crucially restore mainCamera entity too so mc.getCameraEntity() never leaks non-null
        // while mc.level == null (which would crash DebugEntryPosition when F3 is open on Wall).
        LevelRenderer prevLr = mc.levelRenderer;
        LevelExtractor prevLe = mc.levelExtractor;
        Entity prevCameraEntity = mc.getCameraEntity();
        try {
            mc.levelRenderer = lr;
            mc.levelExtractor = le;
            mc.gameRenderer.mainCamera.setLevel(level);
            mc.gameRenderer.mainCamera.setEntity(player);
            SodiumPreviewCompat.runWithPreviewBuilderThreads(1, () -> le.setLevel(level));
            if (SodiumPreviewCompat.isSodiumLoaded() && lr.sectionRenderDispatcher() != null) {
                // SodiumWorldRenderer#setLevel already created a fresh RenderSectionManager for this ClientLevel,
                // and lr already holds Sodium's IgnoringSectionRenderDispatcher / IgnoringViewArea stubs from its
                // first world. Skipping both resetLevelRenderData and invalidateCompiledGeometry avoids clearing
                // viewArea and avoids destroying + recreating RenderSectionManager / ChunkBuilder / AsyncCull twice!
                le.shouldResetLevelRenderData = false;
                le.shouldInvalidateCompiledGeometry = false;
            }
        } finally {
            mc.gameRenderer.mainCamera.setLevel(mc.level);
            mc.gameRenderer.mainCamera.setEntity(prevCameraEntity);
            mc.levelRenderer = prevLr;
            mc.levelExtractor = prevLe;
        }

        this.pooledRenderer = pooled;
        this.previewLevelRenderer = lr;
        this.previewLevelExtractor = le;
        this.clientLevel = level;
        this.previewPlayer = player;
        this.previewGameMode = new MultiPlayerGameMode(mc, dummyListener);
        return true;
    }

    public boolean isCaptureChunks() {
        return this.captureChunks;
    }

    public void setCaptureChunks(boolean captureChunks) {
        this.captureChunks = captureChunks;
    }

    /**
     * Called from the server thread when a LevelChunk reaches ready-to-send status.
     */
    public void enqueueChunk(LevelChunk chunk, LevelLightEngine lightEngine) {
        if (this.killed || this.closed || !this.captureChunks || this.chunksEnqueued >= 121) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        if (Math.abs(pos.x() - this.spawnChunk.x()) > this.previewRadius
                || Math.abs(pos.z() - this.spawnChunk.z()) > this.previewRadius) {
            return;
        }
        if (!this.enqueuedChunkKeys.add(ChunkPos.pack(pos.x(), pos.z()))) {
            return;
        }
        this.chunksEnqueued++;
        this.chunkQueue.add(new ClientboundLevelChunkWithLightPacket(chunk, lightEngine, null, null));
    }

    /**
     * Drains queued chunk packets onto the preview ClientLevel on the render thread,
     * enabling chunk lighting and marking affected sections dirty for mesh compilation.
     *
     * @return number of chunks applied this frame
     */
    public int drainChunkPackets(int maxPerFrame) {
        RenderSystem.assertOnRenderThread();
        if (this.clientLevel == null || this.closed || this.killed) {
            return 0;
        }
        Minecraft mc = Minecraft.getInstance();
        LevelRenderer prevLr = mc.levelRenderer;
        LevelExtractor prevLe = mc.levelExtractor;
        boolean swapRenderer = this.previewLevelRenderer != null && this.previewLevelExtractor != null
                && (prevLr != this.previewLevelRenderer || prevLe != this.previewLevelExtractor);
        if (swapRenderer) {
            mc.levelRenderer = this.previewLevelRenderer;
            mc.levelExtractor = this.previewLevelExtractor;
        }
        try {
            ClientChunkCache chunkSource = this.clientLevel.getChunkSource();
            LevelLightEngine lightEngine = chunkSource.getLightEngine();
            Vec3 exact = this.exactSpawnPos;
            if (exact != null && !this.exactSpawnApplied && this.previewPlayer != null) {
                this.previewPlayer.snapTo(exact.x, exact.y, exact.z, this.spawnYaw, this.spawnPitch);
                this.previewPlayer.setOldPosAndRot();
                this.exactSpawnApplied = true;
                this.snappedToSurface = true;
                this.dirty = true;
                this.idleFramesAfterCompile = 0;
            }
            int applied = 0;
            ClientboundLevelChunkWithLightPacket packet;
            while (applied < maxPerFrame && (packet = this.chunkQueue.poll()) != null) {
                int cx = packet.x();
                int cz = packet.z();
                long chunkKey = ChunkPos.pack(cx, cz);
                if (this.chunksReceived == 0) {
                    chunkSource.updateViewCenter(this.spawnChunk.x(), this.spawnChunk.z());
                }
                if (this.haloChunkKeys.remove(chunkKey)) {
                    SodiumPreviewCompat.clearHaloChunk(this.clientLevel, cx, cz);
                }
                LevelChunk chunk = chunkSource.replaceWithPacketData(cx, cz, packet.chunkData());
                applyLightPacket(lightEngine, cx, cz, packet.lightData());
                ChunkPos chunkPos = new ChunkPos(cx, cz);
                lightEngine.setLightEnabled(chunkPos, true);
                SodiumPreviewCompat.onLightDataReceived(this.clientLevel, cx, cz);
                this.receivedChunkKeys.add(chunkKey);
                if (chunk != null) {
                    if (cx == this.spawnChunk.x() && cz == this.spawnChunk.z() + 1) {
                        this.frontChunkReceived = true;
                    }
                    if (this.exactSpawnPos == null && !this.snappedToSurface && cx == this.spawnChunk.x() && cz == this.spawnChunk.z() && this.previewPlayer != null) {
                        int localX = this.spawnPos.getX() & 15;
                        int localZ = this.spawnPos.getZ() & 15;
                        int surfaceY = Math.max(this.clientLevel.getSeaLevel() + 1,
                                chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, localX, localZ) + 1);
                        this.spawnPos = new BlockPos(this.spawnPos.getX(), surfaceY, this.spawnPos.getZ());
                        this.previewPlayer.snapTo(this.spawnPos.getX() + 0.5, surfaceY, this.spawnPos.getZ() + 0.5, this.spawnYaw, this.spawnPitch);
                        this.previewPlayer.setOldPosAndRot();
                        this.snappedToSurface = true;
                        this.hasRenderedTerrain = false;
                        this.dirty = true;
                    }
                    LevelChunkSection[] sections = chunk.getSections();
                    for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
                        int sectionY = this.clientLevel.getSectionYFromSectionIndex(sectionIndex);
                        lightEngine.updateSectionStatus(SectionPos.of(chunkPos, sectionY), sections[sectionIndex].hasOnlyAir());
                    }
                    this.clientLevel.setSectionRangeDirty(
                            cx - 1, this.clientLevel.getMinSectionY(), cz - 1,
                            cx + 1, this.clientLevel.getMaxSectionY(), cz + 1
                    );
                }
                applied++;
                this.chunksReceived++;
                this.haloNeedsSync = true;
                this.dirty = true;
                this.idleFramesAfterCompile = 0;
            }
            if (applied > 0) {
                this.framesWithoutNewChunks = 0;
                lightEngine.runLightUpdates();
                this.clientLevel.pollLightUpdates();
            } else if (this.chunksReceived > 0) {
                this.framesWithoutNewChunks++;
            }
            boolean readyForHalo = this.generationFinished
                    || this.server.isReady()
                    || (this.chunksReceived >= 9 && this.framesWithoutNewChunks >= 3);
            if (SodiumPreviewCompat.isSodiumLoaded()
                    && readyForHalo
                    && this.chunksReceived > 0
                    && this.chunkQueue.isEmpty()
                    && (this.haloNeedsSync || !this.sodiumHaloMarked)) {
                this.syncSodiumPerimeterHalo();
            }
            return applied;
        } finally {
            if (swapRenderer) {
                mc.levelRenderer = prevLr;
                mc.levelExtractor = prevLe;
            }
        }
    }

    private void syncSodiumPerimeterHalo() {
        if (this.clientLevel == null) {
            return;
        }
        boolean addedAny = false;
        LongIterator it = this.receivedChunkKeys.iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            int cx = ChunkPos.getX(key);
            int cz = ChunkPos.getZ(key);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    long nKey = ChunkPos.pack(cx + dx, cz + dz);
                    if (!this.receivedChunkKeys.contains(nKey) && this.haloChunkKeys.add(nKey)) {
                        SodiumPreviewCompat.markHaloChunk(this.clientLevel, cx + dx, cz + dz);
                        addedAny = true;
                    }
                }
            }
        }
        this.sodiumHaloMarked = true;
        this.haloNeedsSync = false;
        if (addedAny) {
            this.dirty = true;
            this.idleFramesAfterCompile = 0;
        }
    }

    public void markGenerationFinished() {
        this.generationFinished = true;
        this.dirty = true;
    }

    private static void applyLightPacket(LevelLightEngine lightEngine, int chunkX, int chunkZ, ClientboundLightUpdatePacketData lightData) {
        readLightSectionList(lightEngine, LightLayer.SKY, chunkX, chunkZ, lightData.skyYMask(), lightData.emptySkyYMask(), lightData.skyUpdates().iterator());
        readLightSectionList(lightEngine, LightLayer.BLOCK, chunkX, chunkZ, lightData.blockYMask(), lightData.emptyBlockYMask(), lightData.blockUpdates().iterator());
    }

    private static void readLightSectionList(
            LevelLightEngine lightEngine,
            LightLayer layer,
            int chunkX,
            int chunkZ,
            BitSet yMask,
            BitSet emptyYMask,
            Iterator<byte[]> updates
    ) {
        for (int i = 0; i < lightEngine.getLightSectionCount(); i++) {
            int sectionY = lightEngine.getMinLightSection() + i;
            boolean hasData = yMask.get(i);
            boolean isEmpty = emptyYMask.get(i);
            if (hasData || isEmpty) {
                lightEngine.queueSectionData(
                        layer,
                        SectionPos.of(chunkX, sectionY, chunkZ),
                        hasData ? new DataLayer(updates.next().clone()) : new DataLayer()
                );
            }
        }
    }

    public TextureTarget getOrCreateRenderTarget(int width, int height) {
        RenderSystem.assertOnRenderThread();
        if (this.renderTarget == null) {
            this.renderTarget = PreviewTargetPool.acquire(width, height);
            this.dirty = true;
            this.idleFramesAfterCompile = 0;
        } else if (this.renderTarget.width != width || this.renderTarget.height != height) {
            this.renderTarget.resize(Math.max(1, width), Math.max(1, height));
            this.dirty = true;
            this.idleFramesAfterCompile = 0;
        }
        return this.renderTarget;
    }

    /**
     * Returns true while new chunks, async section compilations, or occlusion updates
     * still need rendering into this preview's TextureTarget.
     */
    public boolean needsRender() {
        if (this.closed) {
            return false;
        }
        if (this.dirty || !this.chunkQueue.isEmpty() || this.renderedFrames < 4) {
            return true;
        }
        if (this.previewLevelRenderer != null && !this.hasRenderedAllPreviewSections()) {
            this.idleFramesAfterCompile = 0;
            return true;
        }
        if (!this.hasRenderedTerrain && this.chunksReceived > 0 && this.renderedFrames < 60) {
            this.idleFramesAfterCompile = 0;
            return true;
        }
        return this.idleFramesAfterCompile < 3;
    }

    public void markFrameRendered() {
        this.renderedFrames++;
        this.dirty = false;
        if (!this.hasRenderedTerrain && this.snappedToSurface && this.renderTarget != null && this.getRenderedSectionCount() > 0) {
            this.hasRenderedTerrain = true;
        }
        if (SodiumPreviewCompat.isSodiumLoaded() && (this.renderedFrames == 2 || this.renderedFrames == 8 || this.renderedFrames == 20)) {
            WorldPreview.LOGGER.debug("WorldPreview [Sodium] frame={} chunks={} ready={} visibleSections={} buildEmpty={}",
                    this.renderedFrames,
                    this.chunksReceived,
                    SodiumPreviewCompat.getReadyChunkCount(this.clientLevel),
                    this.getRenderedSectionCount(),
                    this.hasRenderedAllPreviewSections());
        }
        if (this.chunkQueue.isEmpty()
                && (this.previewLevelRenderer == null || this.hasRenderedAllPreviewSections())) {
            this.idleFramesAfterCompile++;
        } else {
            this.idleFramesAfterCompile = 0;
        }
    }

    private boolean hasRenderedAllPreviewSections() {
        if (this.previewLevelRenderer == null || this.closed) {
            return true;
        }
        Minecraft mc = Minecraft.getInstance();
        LevelRenderer prevLr = mc.levelRenderer;
        LevelExtractor prevLe = mc.levelExtractor;
        boolean swap = prevLr != this.previewLevelRenderer || (this.previewLevelExtractor != null && prevLe != this.previewLevelExtractor);
        if (swap) {
            mc.levelRenderer = this.previewLevelRenderer;
            if (this.previewLevelExtractor != null) {
                mc.levelExtractor = this.previewLevelExtractor;
            }
        }
        try {
            if (!this.previewLevelRenderer.hasRenderedAllSections()) {
                return false;
            }
            return SodiumPreviewCompat.isSodiumRenderComplete(this.previewLevelRenderer);
        } finally {
            if (swap) {
                mc.levelRenderer = prevLr;
                mc.levelExtractor = prevLe;
            }
        }
    }

    public int getRenderedSectionCount() {
        if (this.previewLevelExtractor == null || this.previewLevelRenderer == null || this.closed) {
            return 0;
        }
        Minecraft mc = Minecraft.getInstance();
        LevelRenderer prevLr = mc.levelRenderer;
        LevelExtractor prevLe = mc.levelExtractor;
        boolean swap = prevLr != this.previewLevelRenderer || prevLe != this.previewLevelExtractor;
        if (swap) {
            mc.levelRenderer = this.previewLevelRenderer;
            mc.levelExtractor = this.previewLevelExtractor;
        }
        try {
            return this.previewLevelExtractor.countRenderedSections();
        } finally {
            if (swap) {
                mc.levelRenderer = prevLr;
                mc.levelExtractor = prevLe;
            }
        }
    }

    @Nullable
    public TextureTarget getRenderTarget() {
        return this.renderTarget;
    }

    @Nullable
    public ClientLevel getClientLevel() {
        return this.clientLevel;
    }

    @Nullable
    public LocalPlayer getPreviewPlayer() {
        return this.previewPlayer;
    }

    @Nullable
    public MultiPlayerGameMode getPreviewGameMode() {
        return this.previewGameMode;
    }

    @Nullable
    public LevelRenderer getPreviewLevelRenderer() {
        return this.previewLevelRenderer;
    }

    @Nullable
    public LevelExtractor getPreviewLevelExtractor() {
        return this.previewLevelExtractor;
    }

    public MinecraftServer getServer() {
        return this.server;
    }

    public BlockPos getSpawnPos() {
        return this.spawnPos;
    }

    public int getChunksReceived() {
        return this.chunksReceived;
    }

    public int getRenderedFrames() {
        return this.renderedFrames;
    }

    /**
     * Returns true once the center spawn chunk has arrived (snapping the camera to the real
     * surface height so it never glimpses underground caves), the immediate front chunk is
     * loaded (or enough surrounding chunks have arrived), and at least one terrain section
     * has compiled into this preview's TextureTarget.
     */
    public boolean hasRenderedTerrain() {
        if (this.closed || this.killed || this.renderTarget == null || !this.snappedToSurface) {
            return false;
        }
        // Wait until exact PlayerSpawnFinder spawn is computed & applied (unless generation finished
        // without precomputation, e.g. custom RESPAWN_RADIUS > 16) so the preview never flashes at
        // an offset world-spawn position before jumping to the real player spawn.
        if ((this.exactSpawnPos == null || !this.exactSpawnApplied) && !this.generationFinished) {
            return false;
        }
        if (!this.frontChunkReceived && !this.generationFinished && this.chunksReceived < 16) {
            return false;
        }
        if (this.hasRenderedTerrain) {
            return true;
        }
        if (this.renderedFrames > 0 && this.getRenderedSectionCount() > 0) {
            this.hasRenderedTerrain = true;
            return true;
        }
        return this.chunksReceived >= 25 && this.renderedFrames >= 10;
    }

    public boolean isDirty() {
        return this.dirty;
    }

    public void clearDirty() {
        this.dirty = false;
    }

    public boolean isKilled() {
        return this.killed;
    }

    /**
     * Aborts world generation cleanly without saving chunks.
     */
    public boolean kill() {
        if (this.killed) {
            return false;
        }
        this.killed = true;
        FastReset.fastReset(this.server);
        this.server.halt(false);
        return true;
    }

    /**
     * Releases GPU resources back to PreviewTargetPool and closes the dedicated LevelRenderer.
     * Must be called on the render thread.
     */
    public void close() {
        RenderSystem.assertOnRenderThread();
        if (this.closed) {
            return;
        }
        this.closed = true;
        this.chunkQueue.clear();
        this.receivedChunkKeys.clear();
        this.haloChunkKeys.clear();
        if (this.pooledRenderer != null) {
            PreviewRendererPool.release(this.pooledRenderer);
            this.pooledRenderer = null;
        } else if (this.previewLevelRenderer != null) {
            Minecraft mc = Minecraft.getInstance();
            LevelRenderer prevLr = mc.levelRenderer;
            LevelExtractor prevLe = mc.levelExtractor;
            try {
                mc.levelRenderer = this.previewLevelRenderer;
                if (this.previewLevelExtractor != null) {
                    mc.levelExtractor = this.previewLevelExtractor;
                    this.previewLevelExtractor.setLevel(null);
                }
                this.previewLevelRenderer.close();
            } finally {
                mc.levelRenderer = prevLr;
                mc.levelExtractor = prevLe;
            }
        }
        this.previewLevelRenderer = null;
        this.previewLevelExtractor = null;
        if (this.renderTarget != null) {
            PreviewTargetPool.release(this.renderTarget);
            this.renderTarget = null;
        }
        this.clientLevel = null;
        this.previewPlayer = null;
        this.previewGameMode = null;
    }
}
