package me.srmodport.e2e;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Bit-for-bit World Generation & Stronghold Parity Verifier for Minecraft 26.3.
 *
 * <p>Has ZERO direct references to {@code me.srmodport.*} classes so it runs identically
 * in a pure-vanilla 26.3 baseline JVM (no srmod-port mods loaded) AND in the full
 * 26.3.7+srmodport modded stack (using {@link ModdedParityBridge} only when SeedQueue is loaded).</p>
 */
public final class ParityTestRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger("SRMod-Parity");
    private static final long[] DEFAULT_TEST_SEEDS = {263263L, 123456789L, -9876543210L};
    private final long[] testSeeds;
    private final boolean dumpRawBlocks = Boolean.getBoolean("srmod.parity.dumpRaw");

    public static volatile String pendingVanillaWorldName;
    public static volatile String pendingVanillaSeed;

    private final String profile;
    private final boolean modded;
    private int seedIndex = 0;
    private Phase phase = Phase.WAIT_TITLE;
    private long phaseStartMs = System.currentTimeMillis();
    private CompletableFuture<Map<String, String>> pendingDump;
    private final List<String> outputLines = new ArrayList<>();
    private int waitTicks = 0;

    private enum Phase {
        WAIT_TITLE,
        LAUNCH_SEED,
        WAIT_WORLD_READY,
        WAIT_DUMP,
        DISCONNECT_AND_NEXT,
        DONE
    }

    public ParityTestRunner() {
        this.modded = FabricLoader.getInstance().isModLoaded("seedqueue");
        this.profile = System.getProperty("srmod.parity.profile", this.modded ? "modded" : "vanilla");
        String seedsProp = System.getProperty("srmod.parity.seeds", "");
        if (!seedsProp.isBlank()) {
            String[] parts = seedsProp.split(",");
            this.testSeeds = new long[parts.length];
            for (int i = 0; i < parts.length; i++) {
                this.testSeeds[i] = Long.parseLong(parts[i].trim());
            }
        } else {
            this.testSeeds = DEFAULT_TEST_SEEDS;
        }
    }

    public void start() {
        LOGGER.info("=== SRMod 26.3 BIT-FOR-BIT PARITY RUNNER ENABLED (profile={}, modded={}) ===", this.profile, this.modded);
        this.phaseStartMs = System.currentTimeMillis();
        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void onTick(Minecraft mc) {
        if (this.phase == Phase.DONE) {
            return;
        }
        try {
            long elapsedSec = (System.currentTimeMillis() - this.phaseStartMs) / 1000L;
            if (elapsedSec > 240L) {
                throw new IllegalStateException("Parity timeout (240s) in phase=" + this.phase + " seedIndex=" + this.seedIndex);
            }

            switch (this.phase) {
                case WAIT_TITLE -> {
                    if (mc.gui.screen() instanceof AccessibilityOnboardingScreen) {
                        mc.options.onboardAccessibility = false;
                        mc.options.renderDistance().set(6);
                        mc.options.simulationDistance().set(5);
                        mc.options.save();
                        mc.gui.setScreen(new TitleScreen());
                        return;
                    }
                    if (!(mc.gui.screen() instanceof TitleScreen) || mc.gui.overlay() != null) {
                        return;
                    }
                    this.advance(Phase.LAUNCH_SEED);
                }
                case LAUNCH_SEED -> {
                    if (this.seedIndex >= this.testSeeds.length) {
                        this.finish(mc);
                        return;
                    }
                    long seed = this.testSeeds[this.seedIndex];
                    LOGGER.info("[Parity:{}] Launching seed #{} ({})...", this.profile, this.seedIndex + 1, seed);
                    if (this.modded) {
                        ModdedParityBridge.launchSeedWithQueue(mc, seed);
                    } else {
                        pendingVanillaWorldName = "ParityVanilla_" + seed + "_" + (System.currentTimeMillis() % 10000);
                        pendingVanillaSeed = Long.toString(seed);
                        CreateWorldScreen.openFresh(mc, () -> mc.gui.setScreen(new TitleScreen()));
                    }
                    this.waitTicks = 0;
                    this.advance(Phase.WAIT_WORLD_READY);
                }
                case WAIT_WORLD_READY -> {
                    if (this.modded && mc.level == null) {
                        ModdedParityBridge.tickWallAndEnterReady(mc, this.testSeeds[this.seedIndex]);
                        return;
                    }
                    IntegratedServer server = mc.getSingleplayerServer();
                    if (mc.level == null || server == null || !server.isReady() || mc.player == null) {
                        return;
                    }
                    this.waitTicks++;
                    if (this.waitTicks < 5) {
                        return;
                    }
                    long seed = this.testSeeds[this.seedIndex];
                    long actualSeed = server.overworld().getSeed();
                    if (actualSeed != seed) {
                        throw new IllegalStateException("Seed mismatch! expected=" + seed + " actual=" + actualSeed);
                    }
                    LOGGER.info("[Parity:{}] Computing full chunk/biome/structure/128-stronghold/nether hashes for seed {}...",
                            this.profile, seed);
                    String prof = this.profile;
                    boolean dumpRaw = this.dumpRawBlocks;
                    this.pendingDump = server.submit(() -> computeWorldParity(server, seed, prof, dumpRaw));
                    this.advance(Phase.WAIT_DUMP);
                }
                case WAIT_DUMP -> {
                    if (this.pendingDump == null || !this.pendingDump.isDone()) {
                        return;
                    }
                    Map<String, String> data = this.pendingDump.join();
                    this.pendingDump = null;
                    long seed = this.testSeeds[this.seedIndex];
                    for (Map.Entry<String, String> e : data.entrySet()) {
                        String line = "seed." + seed + "." + e.getKey() + "=" + e.getValue();
                        this.outputLines.add(line);
                        LOGGER.info("[Parity:{}] {}", this.profile, line);
                    }

                    if (this.modded) {
                        ModdedParityBridge.disconnectAndStopQueue(mc);
                    } else {
                        mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
                    }
                    this.advance(Phase.DISCONNECT_AND_NEXT);
                }
                case DISCONNECT_AND_NEXT -> {
                    if (mc.level != null || mc.getSingleplayerServer() != null) {
                        return;
                    }
                    if (this.modded && !ModdedParityBridge.isCleanlyStopped()) {
                        return;
                    }
                    if (!(mc.gui.screen() instanceof TitleScreen)) {
                        mc.gui.setScreen(new TitleScreen());
                        return;
                    }
                    this.seedIndex++;
                    this.advance(Phase.LAUNCH_SEED);
                }
                case DONE -> {}
            }
        } catch (Throwable t) {
            LOGGER.error("[Parity:{}] FAILED", this.profile, t);
            System.exit(1);
        }
    }

    private void advance(Phase next) {
        this.phase = next;
        this.phaseStartMs = System.currentTimeMillis();
    }

    private void finish(Minecraft mc) throws Exception {
        this.phase = Phase.DONE;
        Path outFile = FabricLoader.getInstance().getGameDir().resolve("parity-" + this.profile + ".properties");
        Files.write(outFile, this.outputLines, StandardCharsets.UTF_8);
        LOGGER.info("=== [Parity:{}] WROTE {} lines to {} ===", this.profile, this.outputLines.size(), outFile);
        mc.stop();
        System.exit(0);
    }

    private static Map<String, String> computeWorldParity(IntegratedServer server, long seed, String profile, boolean dumpRaw) {
        try {
            Map<String, String> out = new LinkedHashMap<>();
            ServerLevel overworld = server.overworld();
            Registry<Structure> structureRegistry = server.registryAccess().lookupOrThrow(Registries.STRUCTURE);

            // 1. Exact initial spawn position
            BlockPos spawnPos = server.getWorldData().overworldData().getRespawnData().pos();
            out.put("spawnPos", spawnPos.getX() + "," + spawnPos.getY() + "," + spawnPos.getZ());

            // 2. Fresh untouched 5x5 Overworld chunk grid at (spawnChunk + 20, spawnChunk + 20)
            //    (320 blocks away -> completely outside BOTH renderDistance=6 and default viewDistance=10!)
            //    Hash BOTH ChunkStatus.CARVERS (100% deterministic noise+surface+caves) AND ChunkStatus.FULL!
            ChunkPos spawnChunk = ChunkPos.containing(spawnPos);
            int baseCx = spawnChunk.x() + 20;
            int baseCz = spawnChunk.z() + 20;

            MessageDigest owCarversMd = MessageDigest.getInstance("SHA-256");
            MessageDigest owBlocksMd = MessageDigest.getInstance("SHA-256");
            MessageDigest owBiomesMd = MessageDigest.getInstance("SHA-256");
            MessageDigest owHeightsMd = MessageDigest.getInstance("SHA-256");
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

            int owMinY = overworld.getMinY();
            int owMaxY = overworld.getMaxY();
            int owMinQy = QuartPos.fromBlock(owMinY);
            int owMaxQy = owMinQy + QuartPos.fromBlock(overworld.getHeight()) - 1;

            // Pass A: ChunkStatus.TERRAIN (pure BIOMES + NOISE + SURFACE + CARVERS, before FEATURES)
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    ChunkAccess chunk = overworld.getChunk(baseCx + dx, baseCz + dz, ChunkStatus.TERRAIN, true);
                    for (int y = owMinY; y <= owMaxY; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                updateStr(owCarversMd, chunk.getBlockState(mpos.set(x, y, z)).toString());
                            }
                        }
                    }
                }
            }
            out.put("owUntouched5x5.terrainSha256", hex(owCarversMd));

            java.io.BufferedWriter rawOut = null;
            if (dumpRaw) {
                Path rawFile = FabricLoader.getInstance().getGameDir().resolve("parity-raw-" + profile + "-" + seed + ".txt");
                rawOut = Files.newBufferedWriter(rawFile, StandardCharsets.UTF_8);
            }
            try {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        int cx = baseCx + dx;
                        int cz = baseCz + dz;
                        ChunkAccess chunk = overworld.getChunk(cx, cz, ChunkStatus.FULL, true);
                        MessageDigest chunkMd = MessageDigest.getInstance("SHA-256");

                        // All 16 * 384 * 16 block states
                        for (int y = owMinY; y <= owMaxY; y++) {
                            for (int z = 0; z < 16; z++) {
                                for (int x = 0; x < 16; x++) {
                                    BlockState state = chunk.getBlockState(mpos.set(x, y, z));
                                    String ss = state.toString();
                                    updateStr(owBlocksMd, ss);
                                    updateStr(chunkMd, ss);
                                    if (rawOut != null && !state.isAir()) {
                                        rawOut.write("OW " + (cx * 16 + x) + " " + y + " " + (cz * 16 + z) + " " + ss + "\n");
                                    }
                                }
                            }
                        }
                        if (dumpRaw) {
                            out.put("owChunk(" + dx + "," + dz + ").sha256", hex(chunkMd).substring(0, 12));
                        }

                        // All 4 * 96 * 4 biome quarts
                        for (int qy = owMinQy; qy <= owMaxQy; qy++) {
                            for (int qz = 0; qz < 4; qz++) {
                                for (int qx = 0; qx < 4; qx++) {
                                    Holder<Biome> biome = chunk.getNoiseBiome(qx, qy, qz);
                                    updateStr(owBiomesMd, biome.getRegisteredName());
                                }
                            }
                        }

                        // Heightmaps
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                int h1 = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                                int h2 = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                                int h3 = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
                                updateInt(owHeightsMd, h1);
                                updateInt(owHeightsMd, h2);
                                updateInt(owHeightsMd, h3);
                            }
                        }
                    }
                }
            } finally {
                if (rawOut != null) {
                    rawOut.close();
                }
            }

            out.put("owUntouched5x5.blocksSha256", hex(owBlocksMd));
            out.put("owUntouched5x5.biomesSha256", hex(owBiomesMd));
            out.put("owUntouched5x5.heightmapsSha256", hex(owHeightsMd));

            // 3. Overworld 7x7 structures around BOTH spawnChunk and untouched (baseCx, baseCz)
            List<String> owStructs = new ArrayList<>();
            collectStructures(overworld, structureRegistry, spawnChunk.x(), spawnChunk.z(), 3, "spawn", owStructs);
            collectStructures(overworld, structureRegistry, baseCx, baseCz, 3, "offset", owStructs);
            Collections.sort(owStructs);
            MessageDigest owStructMd = MessageDigest.getInstance("SHA-256");
            for (String s : owStructs) {
                updateStr(owStructMd, s);
            }
            out.put("owStructures.count", Integer.toString(owStructs.size()));
            out.put("owStructures.sha256", hex(owStructMd));
            out.put("owStructures.sample", owStructs.stream().limit(5).reduce((a, b) -> a + " | " + b).orElse("none"));

            // 4. ALL 128 Strongholds + Eye of Ender nearest stronghold (tests Lazy Stronghold parity!)
            ChunkGeneratorStructureState genState = overworld.getChunkSource().getGeneratorState();
            List<ChunkPos> allStrongholds = null;
            for (Holder<StructureSet> setHolder : genState.possibleStructureSets()) {
                if (setHolder.value().placement() instanceof ConcentricRingsStructurePlacement rings) {
                    allStrongholds = genState.getRingPositionsFor(rings);
                    break;
                }
            }
            if (allStrongholds == null || allStrongholds.isEmpty()) {
                throw new IllegalStateException("Stronghold ring positions returned null/empty!");
            }
            MessageDigest shMd = MessageDigest.getInstance("SHA-256");
            StringBuilder first5 = new StringBuilder();
            for (int i = 0; i < allStrongholds.size(); i++) {
                ChunkPos cp = allStrongholds.get(i);
                updateInt(shMd, cp.x());
                updateInt(shMd, cp.z());
                if (i < 5) {
                    if (i > 0) first5.append(",");
                    first5.append("(").append(cp.x()).append(",").append(cp.z()).append(")");
                }
            }
            out.put("strongholds.count", Integer.toString(allStrongholds.size()));
            out.put("strongholds.all128Sha256", hex(shMd));
            out.put("strongholds.first5", first5.toString());

            BlockPos eyePos = overworld.findNearestMapStructure(StructureTags.EYE_OF_ENDER_LOCATED, spawnPos, 100, false);
            out.put("strongholds.eyeOfEnderNearest", eyePos == null ? "null" : (eyePos.getX() + "," + eyePos.getY() + "," + eyePos.getZ()));

            // 5. The Nether 3x3 chunk grid around (0, 0) (untouched -> tests cross-dimension pooling parity!)
            ServerLevel nether = server.getLevel(Level.NETHER);
            if (nether == null) {
                throw new IllegalStateException("Nether level is null!");
            }
            MessageDigest nTerrainMd = MessageDigest.getInstance("SHA-256");
            MessageDigest nBlocksMd = MessageDigest.getInstance("SHA-256");
            MessageDigest nBiomesMd = MessageDigest.getInstance("SHA-256");
            int nMinY = nether.getMinY();
            int nMaxY = nether.getMaxY();
            int nMinQy = QuartPos.fromBlock(nMinY);
            int nMaxQy = nMinQy + QuartPos.fromBlock(nether.getHeight()) - 1;
            List<String> netherStructs = new ArrayList<>();

            for (int cx = -1; cx <= 1; cx++) {
                for (int cz = -1; cz <= 1; cz++) {
                    ChunkAccess chunk = nether.getChunk(cx, cz, ChunkStatus.TERRAIN, true);
                    for (int y = nMinY; y <= nMaxY; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                updateStr(nTerrainMd, chunk.getBlockState(mpos.set(x, y, z)).toString());
                            }
                        }
                    }
                }
            }
            out.put("nether3x3.terrainSha256", hex(nTerrainMd));

            for (int cx = -1; cx <= 1; cx++) {
                for (int cz = -1; cz <= 1; cz++) {
                    ChunkAccess chunk = nether.getChunk(cx, cz, ChunkStatus.FULL, true);
                    for (int y = nMinY; y <= nMaxY; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                updateStr(nBlocksMd, chunk.getBlockState(mpos.set(x, y, z)).toString());
                            }
                        }
                    }
                    for (int qy = nMinQy; qy <= nMaxQy; qy++) {
                        for (int qz = 0; qz < 4; qz++) {
                            for (int qx = 0; qx < 4; qx++) {
                                updateStr(nBiomesMd, chunk.getNoiseBiome(qx, qy, qz).getRegisteredName());
                            }
                        }
                    }
                }
            }
            collectStructures(nether, structureRegistry, 0, 0, 2, "nether", netherStructs);
            Collections.sort(netherStructs);
            MessageDigest nStructMd = MessageDigest.getInstance("SHA-256");
            for (String s : netherStructs) {
                updateStr(nStructMd, s);
            }
            out.put("nether3x3.blocksSha256", hex(nBlocksMd));
            out.put("nether3x3.biomesSha256", hex(nBiomesMd));
            out.put("nether5x5.structuresCount", Integer.toString(netherStructs.size()));
            out.put("nether5x5.structuresSha256", hex(nStructMd));

            return out;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void collectStructures(
            ServerLevel level,
            Registry<Structure> registry,
            int centerCx,
            int centerCz,
            int radius,
            String tag,
            List<String> out
    ) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = centerCx + dx;
                int cz = centerCz + dz;
                ChunkAccess chunk = level.getChunk(cx, cz, ChunkStatus.STRUCTURE_STARTS, true);
                for (Map.Entry<Structure, StructureStart> e : chunk.getAllStarts().entrySet()) {
                    StructureStart start = e.getValue();
                    if (start != null && start.isValid()) {
                        Identifier id = registry.getKey(e.getKey());
                        BoundingBox bb = start.getBoundingBox();
                        out.add(tag + ":" + id + "@(" + cx + "," + cz + ")["
                                + bb.minX() + "," + bb.minY() + "," + bb.minZ() + ".."
                                + bb.maxX() + "," + bb.maxY() + "," + bb.maxZ() + "]p=" + start.getPieces().size());
                    }
                }
            }
        }
    }

    private static void updateStr(MessageDigest md, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        updateInt(md, bytes.length);
        md.update(bytes);
    }

    private static void updateInt(MessageDigest md, int v) {
        md.update((byte) (v >>> 24));
        md.update((byte) (v >>> 16));
        md.update((byte) (v >>> 8));
        md.update((byte) v);
    }

    private static String hex(MessageDigest md) {
        return HexFormat.of().formatHex(md.digest());
    }
}
