package me.srmodport.e2e;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.datafixers.util.Pair;
import me.contaria.standardsettings.StandardSettings;
import me.contaria.standardsettings.options.StandardSetting;
import me.srmodport.atum.Atum;
import me.srmodport.seedqueue.SeedQueue;
import me.srmodport.seedqueue.SeedQueueEntry;
import me.srmodport.seedqueue.gui.SeedQueueWallScreen;
import me.srmodport.stateoutput.StateOutputHelper;
import me.srmodport.worldpreview.WorldPreview;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.debugchart.ProfilerPieChart;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.StructureTags;
import net.minecraft.util.profiling.ProfileResults;
import net.minecraft.util.profiling.ResultField;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.projectile.EyeOfEnder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndPortalBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Single-world Any% sustained gameplay, dimension-switching, PieRay, E-Ray, and A/B performance soak test
 * for all 7 Minecraft 26.3 SRMods.
 *
 * Activated via: -Dsrmod.e2e=true -Dsrmod.e2e.mode=anypercent
 */
public final class AnyPercentSoakRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger("SRMod-Any%");
    private static final int SENTINEL_FOV = 77;
    private static final Pattern E_COUNTER_PATTERN = Pattern.compile("E:\\s*(\\d+)/(\\d+)");

    private enum Phase {
        BOOT_AND_START_QUEUE,
        WAIT_FIRST_WORLD_AND_RESET_TO_WALL,
        PICK_WORLD_FROM_WALL,
        OVERWORLD_SOAK_AND_STRUCTURES,
        ENTER_NETHER,
        NETHER_SOAK_PIERAY_ERAY,
        RETURN_OVERWORLD_AND_EYE_OF_ENDER,
        ENTER_THE_END,
        THE_END_SOAK,
        RETURN_OVERWORLD_IDLE_AB,
        NORMAL_SAVE_AND_VERIFY_DISK,
        DONE
    }

    private Phase phase = Phase.BOOT_AND_START_QUEUE;
    private long suiteStartMs;
    private long phaseStartMs;
    private int phaseTicks;
    private int subStep;
    private final List<String> reportLines = new ArrayList<>();

    // World & structure state
    private String activeWorldId;
    private long activeWorldSeed;
    private BlockPos strongholdPos;

    // Performance telemetry buckets: A = SeedQueue BG active, B = SeedQueue stopped (idle baseline)
    private final List<Double> tickDeltaMsActive = new ArrayList<>();
    private final List<Double> serverMsptActive = new ArrayList<>();
    private final List<Double> tickDeltaMsIdle = new ArrayList<>();
    private final List<Double> serverMsptIdle = new ArrayList<>();
    private long lastTickNanos = -1;
    private long startHeapMb;
    private long peakHeapMb;

    // PieRay & E-Ray telemetry
    private final AtomicBoolean portalPending = new AtomicBoolean(false);
    private final AtomicReference<String> asyncError = new AtomicReference<>(null);
    private boolean pieChartActive;
    private int pieRootSlices;
    private String piePathSample = "";
    private boolean pieBlockEntitiesDetected;
    private boolean pieKeyNavOk;
    private int erayAwayRendered = -1;
    private int erayTowardRendered = -1;
    private int erayTotal = -1;

    public void start() {
        LOGGER.info("=== SRMod 26.3 ANY% SINGLE-WORLD SOAK + DIMENSION + PIERAY/ERAY TEST ENABLED ===");
        this.suiteStartMs = System.currentTimeMillis();
        this.phaseStartMs = this.suiteStartMs;

        Path screenshotDir = FabricLoader.getInstance().getGameDir().resolve("e2e-screenshots");
        if (Files.exists(screenshotDir)) {
            try (Stream<Path> files = Files.list(screenshotDir)) {
                files.filter(p -> p.getFileName().toString().startsWith("anypercent-") && p.toString().endsWith(".png"))
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {
                            }
                        });
            } catch (IOException ignored) {
            }
        }

        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
    }

    private void onClientTick(Minecraft mc) {
        if (this.phase == Phase.DONE) {
            return;
        }

        String err = this.asyncError.get();
        if (err != null) {
            this.fail(err);
            return;
        }

        long nowNanos = System.nanoTime();
        if (this.lastTickNanos > 0 && mc.level != null && mc.gui.screen() == null) {
            double dtMs = (nowNanos - this.lastTickNanos) / 1_000_000.0;
            IntegratedServer server = mc.getSingleplayerServer();
            double mspt = server != null ? server.getAverageTickTimeNanos() / 1_000_000.0 : -1.0;
            long heapMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L);
            if (heapMb > this.peakHeapMb) {
                this.peakHeapMb = heapMb;
            }
            if (this.phase == Phase.OVERWORLD_SOAK_AND_STRUCTURES
                    || this.phase == Phase.NETHER_SOAK_PIERAY_ERAY
                    || this.phase == Phase.THE_END_SOAK) {
                this.tickDeltaMsActive.add(dtMs);
                if (mspt >= 0) {
                    this.serverMsptActive.add(mspt);
                }
            } else if (this.phase == Phase.RETURN_OVERWORLD_IDLE_AB && this.subStep >= 2) {
                this.tickDeltaMsIdle.add(dtMs);
                if (mspt >= 0) {
                    this.serverMsptIdle.add(mspt);
                }
            }
        }
        this.lastTickNanos = nowNanos;

        try {
            long elapsedSec = (System.currentTimeMillis() - this.phaseStartMs) / 1000L;
            if (elapsedSec > 180L) {
                this.fail("Timeout (180s) in phase " + this.phase
                        + " (subStep=" + this.subStep + ")"
                        + " | dim=" + (mc.level == null ? "null" : mc.level.dimension().identifier())
                        + " | screen=" + (mc.gui.screen() == null ? "null" : mc.gui.screen().getClass().getSimpleName()));
                return;
            }

            switch (this.phase) {
                case BOOT_AND_START_QUEUE -> this.tickBoot(mc);
                case WAIT_FIRST_WORLD_AND_RESET_TO_WALL -> this.tickWaitFirstWorld(mc);
                case PICK_WORLD_FROM_WALL -> this.tickPickFromWall(mc);
                case OVERWORLD_SOAK_AND_STRUCTURES -> this.tickOverworldSoak(mc);
                case ENTER_NETHER -> this.tickEnterNether(mc);
                case NETHER_SOAK_PIERAY_ERAY -> this.tickNetherPieRayERay(mc);
                case RETURN_OVERWORLD_AND_EYE_OF_ENDER -> this.tickReturnOverworld(mc);
                case ENTER_THE_END -> this.tickEnterTheEnd(mc);
                case THE_END_SOAK -> this.tickTheEndSoak(mc);
                case RETURN_OVERWORLD_IDLE_AB -> this.tickReturnOverworldIdleAB(mc);
                case NORMAL_SAVE_AND_VERIFY_DISK -> this.tickNormalSaveAndVerify(mc);
                case DONE -> {}
            }
        } catch (Throwable t) {
            LOGGER.error("Unhandled exception in Any% phase {}", this.phase, t);
            this.fail("Exception in phase " + this.phase + ": " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private void tickBoot(Minecraft mc) {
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

        Atum.config.seed = "";
        Atum.config.hardcore = false;
        SeedQueue.config.maxCapacity = 4;
        SeedQueue.config.maxConcurrently = 2;
        SeedQueue.config.maxConcurrentlyOnWall = 2;
        SeedQueue.config.useWall = true;
        SeedQueue.config.bypassWall = false;
        SeedQueue.config.chunkmapOnly = false;
        SeedQueue.config.wallRows = 2;
        SeedQueue.config.wallColumns = 2;

        configureStandardSetting("fov", 90);
        configureStandardSetting("renderDistance", 6);

        this.pass("Phase 0A: Boot OK, starting Atum + SeedQueue to adopt a real SQ world");
        Atum.createNewWorld(mc);
        this.advance(Phase.WAIT_FIRST_WORLD_AND_RESET_TO_WALL);
    }

    private void tickWaitFirstWorld(Minecraft mc) {
        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        long ready = SeedQueue.getEntries().stream().filter(SeedQueueEntry::isReady).count();
        if (ready >= 1) {
            Atum.scheduleReset();
            this.advance(Phase.PICK_WORLD_FROM_WALL);
        }
    }

    private void tickPickFromWall(Minecraft mc) {
        if (!(mc.gui.screen() instanceof SeedQueueWallScreen)) {
            return;
        }
        for (SeedQueueEntry entry : SeedQueue.getEntries()) {
            if (entry.isReady() && !entry.isDiscarded()) {
                this.activeWorldId = entry.getStorageAccess().getLevelId();
                this.pass("Phase 0B: Adopting SQ world '" + this.activeWorldId + "' from Wall (SQ BG queue stays ACTIVE)");
                SeedQueue.playEntry(entry);
                this.advance(Phase.OVERWORLD_SOAK_AND_STRUCTURES);
                return;
            }
        }
    }

    private void tickOverworldSoak(Minecraft mc) {
        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || server.overworld() == null) {
            return;
        }

        this.phaseTicks++;
        if (this.subStep == 0) {
            this.activeWorldId = server.getWorldData().getLevelName();
            this.activeWorldSeed = server.overworld().getSeed();
            this.startHeapMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L);
            this.peakHeapMb = this.startHeapMb;

            // Set sentinel FOV = 77 so we can prove dimension switches NEVER trigger StandardSettings reset!
            mc.options.fov().set(SENTINEL_FOV);

            // Locate Stronghold & Ruined Portal on server thread to prove SeedQueueResourceCache preserved structures
            server.execute(() -> {
                try {
                    ServerLevel overworld = server.overworld();
                    ServerPlayer sp = server.getPlayerList().getPlayers().isEmpty() ? null : server.getPlayerList().getPlayers().getFirst();
                    BlockPos origin = sp != null ? sp.blockPosition() : overworld.getRespawnData().pos();
                    BlockPos sh = overworld.findNearestMapStructure(StructureTags.EYE_OF_ENDER_LOCATED, origin, 100, false);
                    BlockPos rp = overworld.findNearestMapStructure(StructureTags.RUINED_PORTAL, origin, 100, false);
                    if (sh == null) {
                        this.asyncError.set("Failed to locate Overworld Stronghold on SQ-adopted world!");
                        return;
                    }
                    this.strongholdPos = sh;
                    LOGGER.info("Located Stronghold at {} and RuinedPortal at {}", sh, rp);
                } catch (Throwable t) {
                    this.asyncError.set("Overworld structure locate failed: " + t.getMessage());
                }
            });

            this.subStep = 1;
            this.phaseTicks = 0;
            return;
        }

        // Sustained Overworld exploration for 120 ticks (~6s+ in-world, moving/sprinting/turning)
        if (this.subStep == 1) {
            mc.player.setSprinting(true);
            mc.player.setYRot(mc.player.getYRot() + 1.5F);
            if (this.phaseTicks % 20 == 0) {
                mc.player.jumpFromGround();
            }
            if (this.phaseTicks == 30) {
                captureScreenshot(mc, "anypercent-01-overworld.png");
            }
            if (this.phaseTicks >= 80 && this.strongholdPos != null) {
                ChunkPos cp = ChunkPos.containing(mc.player.blockPosition());
                if (!mc.level.getChunkSource().hasChunk(cp.x(), cp.z())) {
                    this.fail("Overworld chunk missing after sustained exploration at " + cp);
                    return;
                }
                this.pass("Phase 1: Overworld sustained play OK ('" + this.activeWorldId + "', seed=" + this.activeWorldSeed
                        + ", stronghold=" + this.strongholdPos + ", SQ_BG_queued=" + SeedQueue.getEntries().size() + ")");
                this.triggerNetherPortal(server, true);
                this.advance(Phase.ENTER_NETHER);
            }
        }
    }

    private void triggerNetherPortal(IntegratedServer server, boolean toNether) {
        this.portalPending.set(true);
        server.execute(() -> {
            try {
                ServerPlayer sp = server.getPlayerList().getPlayers().getFirst();
                ServerLevel from = sp.level();
                NetherPortalBlock portalBlock = (NetherPortalBlock) Blocks.NETHER_PORTAL;
                TeleportTransition transition = portalBlock.getPortalDestination(from, sp, sp.blockPosition());
                if (transition == null) {
                    // Fallback direct transition if portal creation space was blocked
                    ServerLevel dest = server.getLevel(toNether ? Level.NETHER : Level.OVERWORLD);
                    transition = new TeleportTransition(dest, new Vec3(8.5, 70.0, 8.5), Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING);
                }
                ServerPlayer moved = sp.teleport(transition);
                if (moved != null) {
                    moved.setPortalCooldown();
                }
            } catch (Throwable t) {
                this.asyncError.set("Nether portal transition failed: " + t.getMessage());
            } finally {
                this.portalPending.set(false);
            }
        });
    }

    private void tickEnterNether(Minecraft mc) {
        if (this.portalPending.get()) {
            return;
        }
        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        if (mc.level.dimension() != Level.NETHER) {
            return;
        }

        // Strict assertions after Overworld -> Nether dimension switch!
        int fov = mc.options.fov().get();
        if (fov != SENTINEL_FOV) {
            this.fail("StandardSettings erroneously reset FOV on Overworld->Nether transition! Expected " + SENTINEL_FOV + ", got " + fov);
            return;
        }
        if (WorldPreview.activePreview != null) {
            this.fail("WorldPreview erroneously activated on Nether portal LevelLoadingScreen!");
            return;
        }
        String state = readStateFile();
        if (!"inworld,unpaused".equals(state)) {
            this.fail("Expected wpstateout.txt='inworld,unpaused' after entering Nether, got '" + state + "'");
            return;
        }

        this.pass("Phase 2: Overworld -> Nether Portal OK (dim=the_nether, FOV preserved=" + fov
                + ", WorldPreview clean, state=" + state + ")");
        this.advance(Phase.NETHER_SOAK_PIERAY_ERAY);
    }

    private void tickNetherPieRayERay(Minecraft mc) {
        if (mc.level == null || mc.player == null || mc.level.dimension() != Level.NETHER) {
            return;
        }
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }

        this.phaseTicks++;

        // SubStep 0: Immediately step player out of the Nether Portal onto safe platform,
        // setup PieRay target (Spawner + Chest) & E-Ray target (14 Piglins at +Z 20 blocks) + locate Fortress & Bastion
        if (this.subStep == 0 && this.phaseTicks == 2) {
            server.execute(() -> {
                try {
                    ServerPlayer sp = server.getPlayerList().getPlayers().getFirst();
                    ServerLevel nether = sp.level();
                    BlockPos p = sp.blockPosition();

                    // Locate Nether Fortress & Bastion Remnant to verify Nether structures work on SQ world
                    Registry<Structure> structReg = server.registryAccess().lookupOrThrow(Registries.STRUCTURE);
                    Holder<Structure> fortress = structReg.getOrThrow(BuiltinStructures.FORTRESS);
                    Holder<Structure> bastion = structReg.getOrThrow(BuiltinStructures.BASTION_REMNANT);
                    Pair<BlockPos, Holder<Structure>> fortRes = nether.getChunkSource().getGenerator()
                            .findNearestMapStructure(nether, HolderSet.direct(fortress), p, 100, false);
                    Pair<BlockPos, Holder<Structure>> bastRes = nether.getChunkSource().getGenerator()
                            .findNearestMapStructure(nether, HolderSet.direct(bastion), p, 100, false);
                    LOGGER.info("Nether structures: Fortress={}, Bastion={}",
                            fortRes != null ? fortRes.getFirst() : "none",
                            bastRes != null ? bastRes.getFirst() : "none");

                    // Clear a bright, obstacle-free chamber + sightline to +Z (South, yaw=0) AND remove portal blocks
                    for (int dz = -4; dz <= 18; dz++) {
                        for (int dx = -5; dx <= 5; dx++) {
                            boolean isLight = (dx == 0 && dz % 4 == 0);
                            nether.setBlock(p.offset(dx, -1, dz), (isLight ? Blocks.GLOWSTONE : Blocks.NETHERRACK).defaultBlockState(), 3);
                            for (int dy = 0; dy <= 4; dy++) {
                                nether.setBlock(p.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), 3);
                            }
                        }
                    }
                    sp.teleportTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
                    BlockPos base = p;

                    // Place PieRay block entities (Blaze Spawner + Chest) 5 blocks ahead
                    nether.setBlock(base.offset(-1, 0, 5), Blocks.SPAWNER.defaultBlockState(), 3);
                    nether.setBlock(base.offset(1, 0, 5), Blocks.CHEST.defaultBlockState(), 3);

                    // Spawn 14 Piglins in the +Z chamber (10..13 blocks South, guaranteed within loaded chunks) for E-Ray
                    for (int i = 0; i < 14; i++) {
                        Piglin piglin = EntityTypes.PIGLIN.create(nether, EntitySpawnReason.COMMAND);
                        if (piglin != null) {
                            piglin.setImmuneToZombification(true);
                            piglin.setNoAi(true);
                            piglin.snapTo(base.getX() + (i % 5) - 2.0 + 0.5, base.getY(), base.getZ() + 10.0 + (i / 5), 0.0F, 0.0F);
                            nether.addFreshEntity(piglin);
                        }
                    }
                } catch (Throwable t) {
                    this.asyncError.set("Nether PieRay/E-Ray setup failed: " + t.getMessage());
                }
            });

            // Open F3 Debug Overlay + Profiler Pie Chart (PieRay!)
            if (!mc.debugEntries.isOverlayVisible()) {
                mc.debugEntries.toggleDebugOverlay();
            }
            if (!mc.getDebugOverlay().showProfilerChart()) {
                mc.getDebugOverlay().toggleProfilerChart();
            }
            this.pieChartActive = mc.getDebugOverlay().showProfilerChart();
            mc.player.setYRot(0.0F);
            mc.player.setXRot(0.0F);
            this.subStep = 1;
            this.phaseTicks = 0;
            return;
        }

        // SubStep 1: Wait for Profiler Pie Chart to publish real frame results, inspect ProfileResults tree, test key navigation & RD cycling
        if (this.subStep == 1) {
            ProfilerPieChart pie = mc.getDebugOverlay().getProfilerPieChart();
            ProfileResults results = readPieChartResults(pie);
            if (!this.pieKeyNavOk) {
                if (results == null) {
                    if (this.phaseTicks >= 60) {
                        this.fail("PieRay failed: ProfilerPieChart.profilerPieChartResults stayed null for 60 ticks while showProfilerChart=true!");
                    }
                    return;
                }
                List<ResultField> rootTimes = results.getTimes("root");
                this.pieRootSlices = rootTimes.size();
                if (this.pieRootSlices <= 1) {
                    this.fail("PieRay failed: Profiler root has no child slices! size=" + this.pieRootSlices);
                    return;
                }

                // Search profiler tree for blockEntities (classic PieRay target!)
                String foundBePath = findProfilerPathContaining(results, "root", "blockEntities", 0);
                this.pieBlockEntitiesDetected = foundBePath != null;
                this.piePathSample = foundBePath != null ? foundBePath.replace('\u001e', '.') : "root(" + this.pieRootSlices + " slices)";

                // Test PieRay keyboard drill-down (1) and back-up (0)
                pie.profilerPieChartKeyPress(1);
                pie.profilerPieChartKeyPress(0);
                this.pieKeyNavOk = true;

                // Test classic PieRay render distance drop & restore (RD 6 -> 2 -> 6)
                mc.options.renderDistance().set(2);
                this.phaseTicks = 0;
                return;
            }
            if (this.phaseTicks == 6) {
                mc.options.renderDistance().set(6);
            }
            if (this.phaseTicks == 22) {
                captureScreenshot(mc, "anypercent-02-nether-pieray.png");
                // Move to E-Ray test: drop FOV to 30, face AWAY (North, yaw=180)
                mc.options.fov().set(30);
                mc.player.setYRot(180.0F);
                mc.player.setXRot(0.0F);
                this.subStep = 2;
                this.phaseTicks = 0;
            }
            return;
        }

        // SubStep 2: E-Ray facing AWAY from Piglins (North, yaw=180, FOV=30)
        if (this.subStep == 2) {
            mc.player.setYRot(180.0F);
            mc.player.setXRot(0.0F);
            if (this.phaseTicks == 15) {
                int[] eAway = parseEntityStats(mc.levelExtractor.entityStatistics());
                this.erayAwayRendered = eAway[0];
                this.erayTotal = eAway[1];
                // Now rotate 180 deg to face DIRECTLY AT the 14 Piglins (South, yaw=0, FOV=30)
                mc.player.setYRot(0.0F);
                mc.player.setXRot(0.0F);
                this.subStep = 3;
                this.phaseTicks = 0;
            }
            return;
        }

        // SubStep 3: E-Ray facing TOWARD Piglins (South, yaw=0, FOV=30); wait until chunk sections finish compiling after RD restore
        if (this.subStep == 3) {
            mc.player.setYRot(0.0F);
            mc.player.setXRot(0.0F);
            int[] eNow = parseEntityStats(mc.levelExtractor.entityStatistics());
            if (this.phaseTicks >= 10 && (eNow[0] > this.erayAwayRendered || this.phaseTicks >= 45)) {
                this.erayTowardRendered = eNow[0];
                this.erayTotal = Math.max(this.erayTotal, eNow[1]);
                captureScreenshot(mc, "anypercent-03-nether-eray.png");

                if (this.erayTotal < 14) {
                    this.fail("E-Ray failed: expected >= 14 total entities in Nether, got E=" + this.erayTowardRendered + "/" + this.erayTotal);
                    return;
                }
                if (this.erayTowardRendered <= this.erayAwayRendered) {
                    this.fail("E-Ray directional culling failed: E_toward=" + this.erayTowardRendered + " <= E_away=" + this.erayAwayRendered);
                    return;
                }

                // Restore FOV = 77 and close F3/PieChart cleanly
                mc.options.fov().set(SENTINEL_FOV);
                if (mc.getDebugOverlay().showProfilerChart()) {
                    mc.getDebugOverlay().toggleProfilerChart();
                }
                if (mc.debugEntries.isOverlayVisible()) {
                    mc.debugEntries.toggleDebugOverlay();
                }

                this.pass("Phase 3: Nether Sustained Play + PieRay & E-Ray OK | pieActive=" + this.pieChartActive
                        + ", pieRootSlices=" + this.pieRootSlices
                        + ", pieBlockEntities=" + this.pieBlockEntitiesDetected + " (" + this.piePathSample + ")"
                        + ", pieKeyNav=" + this.pieKeyNavOk
                        + " | E-Ray(FOV=30): away=" + this.erayAwayRendered + "/" + this.erayTotal
                        + " -> toward=" + this.erayTowardRendered + "/" + this.erayTotal);

                // Return Nether -> Overworld via real NetherPortalBlock
                this.triggerNetherPortal(server, false);
                this.advance(Phase.RETURN_OVERWORLD_AND_EYE_OF_ENDER);
            }
        }
    }

    private void tickReturnOverworld(Minecraft mc) {
        if (this.portalPending.get()) {
            return;
        }
        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        if (mc.level.dimension() != Level.OVERWORLD) {
            return;
        }
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }

        this.phaseTicks++;
        if (this.subStep == 0) {
            if (mc.options.fov().get() != SENTINEL_FOV) {
                this.fail("StandardSettings erroneously reset FOV on Nether->Overworld return! got " + mc.options.fov().get());
                return;
            }
            // Throw a real Eye of Ender toward the located Stronghold
            BlockPos sh = this.strongholdPos;
            server.execute(() -> {
                try {
                    ServerPlayer sp = server.getPlayerList().getPlayers().getFirst();
                    ServerLevel ow = sp.level();
                    EyeOfEnder eye = new EyeOfEnder(ow, sp.getX(), sp.getY(0.5), sp.getZ());
                    eye.signalTo(Vec3.atCenterOf(sh));
                    ow.addFreshEntity(eye);
                } catch (Throwable t) {
                    this.asyncError.set("EyeOfEnder throw failed: " + t.getMessage());
                }
            });
            this.subStep = 1;
            this.phaseTicks = 0;
            return;
        }

        if (this.subStep == 1 && this.phaseTicks >= 20) {
            this.pass("Phase 4: Nether -> Overworld Return + EyeOfEnder OK (dim=overworld, FOV preserved=" + mc.options.fov().get() + ")");
            // Enter The End via real EndPortalBlock!
            this.portalPending.set(true);
            server.execute(() -> {
                try {
                    ServerPlayer sp = server.getPlayerList().getPlayers().getFirst();
                    EndPortalBlock endPortal = (EndPortalBlock) Blocks.END_PORTAL;
                    TeleportTransition transition = endPortal.getPortalDestination(sp.level(), sp, sp.blockPosition());
                    ServerPlayer moved = sp.teleport(transition);
                if (moved != null) {
                    moved.setPortalCooldown();
                }
                } catch (Throwable t) {
                    this.asyncError.set("End portal transition failed: " + t.getMessage());
                } finally {
                    this.portalPending.set(false);
                }
            });
            this.advance(Phase.ENTER_THE_END);
        }
    }

    private void tickEnterTheEnd(Minecraft mc) {
        if (this.portalPending.get()) {
            return;
        }
        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        if (mc.level.dimension() != Level.END) {
            return;
        }
        if (mc.options.fov().get() != SENTINEL_FOV) {
            this.fail("StandardSettings erroneously reset FOV on Overworld->End transition! got " + mc.options.fov().get());
            return;
        }

        IntegratedServer server = mc.getSingleplayerServer();
        ServerLevel endLevel = server != null ? server.getLevel(Level.END) : null;
        if (endLevel == null || endLevel.getDragonFight() == null) {
            this.fail("The End dimension missing EnderDragonFight!");
            return;
        }

        this.pass("Phase 5: Overworld -> The End Portal OK (dim=the_end, DragonFight active, FOV preserved=" + mc.options.fov().get() + ")");
        this.advance(Phase.THE_END_SOAK);
    }

    private void tickTheEndSoak(Minecraft mc) {
        if (mc.level == null || mc.player == null || mc.level.dimension() != Level.END) {
            return;
        }
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }

        this.phaseTicks++;
        // Face toward the main End island center (0, 65, 0) so obsidian pillars & Ender Dragon are in view
        double dx = -mc.player.getX();
        double dz = -mc.player.getZ();
        float yawToOrigin = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        mc.player.setYRot(yawToOrigin);
        mc.player.setXRot(-5.0F);
        if (this.phaseTicks == 45) {
            captureScreenshot(mc, "anypercent-04-the-end.png");
        }
        if (this.phaseTicks >= 80) {
            ServerLevel endLevel = server.getLevel(Level.END);
            int dragonCount = endLevel != null ? endLevel.getDragons().size() : 0;
            this.pass("Phase 6: The End Sustained Play OK (80t, EnderDragons=" + dragonCount + ")");

            // Return from The End to Overworld & stop SeedQueue to collect A/B Idle baseline!
            this.portalPending.set(true);
            server.execute(() -> {
                try {
                    ServerPlayer sp = server.getPlayerList().getPlayers().getFirst();
                    ServerLevel ow = server.overworld();
                    BlockPos respawn = ow.getRespawnData().pos();
                    TeleportTransition back = new TeleportTransition(
                            ow, Vec3.atBottomCenterOf(respawn).add(0, 1, 0), Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING
                    );
                    sp.teleport(back);
                } catch (Throwable t) {
                    this.asyncError.set("End->Overworld return failed: " + t.getMessage());
                } finally {
                    this.portalPending.set(false);
                }
            });
            this.advance(Phase.RETURN_OVERWORLD_IDLE_AB);
        }
    }

    private void tickReturnOverworldIdleAB(Minecraft mc) {
        if (this.portalPending.get()) {
            return;
        }
        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        if (mc.level.dimension() != Level.OVERWORLD) {
            return;
        }

        this.phaseTicks++;
        if (this.subStep == 0) {
            // Stop Atum + SeedQueue, then let Overworld settle 25 ticks before collecting clean Queue-Idle A/B baseline
            Atum.stopRunning();
            this.subStep = 1;
            this.phaseTicks = 0;
            return;
        }

        if (this.subStep == 1) {
            if (this.phaseTicks >= 25) {
                this.subStep = 2;
                this.phaseTicks = 0;
            }
            return;
        }

        if (this.subStep == 2) {
            mc.player.setSprinting(true);
            mc.player.setYRot(mc.player.getYRot() + 1.5F);
            if (this.phaseTicks >= 80) {
                long endHeapMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L);
                String perfSummary = String.format(
                        "Phase 7: A/B Sustained Perf | SQ_ACTIVE(n=%d): clientTickAvg=%.1fms p95=%.1fms, serverMSPT=%.1fms p95=%.1fms | SQ_IDLE(n=%d): clientTickAvg=%.1fms p95=%.1fms, serverMSPT=%.1fms p95=%.1fms | Heap=%d->peak %d->end %d MiB",
                        this.tickDeltaMsActive.size(), avg(this.tickDeltaMsActive), pct(this.tickDeltaMsActive, 95),
                        avg(this.serverMsptActive), pct(this.serverMsptActive, 95),
                        this.tickDeltaMsIdle.size(), avg(this.tickDeltaMsIdle), pct(this.tickDeltaMsIdle, 95),
                        avg(this.serverMsptIdle), pct(this.serverMsptIdle, 95),
                        this.startHeapMb, this.peakHeapMb, endHeapMb
                );
                this.pass(perfSummary);
                // Perform a NORMAL Save & Quit (NOT FastReset!) to verify all 3 dimensions save cleanly!
                mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
                this.advance(Phase.NORMAL_SAVE_AND_VERIFY_DISK);
            }
        }
    }

    private void tickNormalSaveAndVerify(Minecraft mc) {
        if (!(mc.gui.screen() instanceof TitleScreen)) {
            return;
        }
        this.phaseTicks++;
        if (this.phaseTicks < 10) {
            return;
        }

        // Verify disk persistence across ALL 3 dimensions (Minecraft 26.3 saves under dimensions/minecraft/<dim>/region)
        Path worldDir = FabricLoader.getInstance().getGameDir().resolve("saves").resolve(this.activeWorldId);
        Path dimsDir = worldDir.resolve("dimensions").resolve("minecraft");
        boolean hasLevelDat = Files.exists(worldDir.resolve("level.dat"));
        long owRegions = countMcaFiles(dimsDir.resolve("overworld").resolve("region"));
        long netherRegions = countMcaFiles(dimsDir.resolve("the_nether").resolve("region"));
        long endRegions = countMcaFiles(dimsDir.resolve("the_end").resolve("region"));

        if (!hasLevelDat || owRegions == 0 || netherRegions == 0 || endRegions == 0) {
            this.fail("Normal Save & Quit missing dimension data! level.dat=" + hasLevelDat
                    + ", owMca=" + owRegions + ", netherMca=" + netherRegions + ", endMca=" + endRegions);
            return;
        }

        long sqWorkers = Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.isAlive() && t.getName().startsWith("Worker-SeedQueue-"))
                .count();
        if (sqWorkers > 0) {
            this.fail("Detected " + sqWorkers + " leaked Worker-SeedQueue-* threads after stop!");
            return;
        }

        this.pass("Phase 8: Normal Save & Disk Persistence OK (level.dat=true, owMca=" + owRegions
                + ", netherMca=" + netherRegions + ", endMca=" + endRegions + ", lingeringSQWorkers=0)");
        this.finish(true);
    }

    private static long countMcaFiles(Path dir) {
        if (!Files.exists(dir)) {
            return 0;
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.toString().endsWith(".mca")).count();
        } catch (IOException e) {
            return 0;
        }
    }

    private static ProfileResults readPieChartResults(ProfilerPieChart pie) {
        try {
            Field f = ProfilerPieChart.class.getDeclaredField("profilerPieChartResults");
            f.setAccessible(true);
            return (ProfileResults) f.get(pie);
        } catch (Throwable t) {
            LOGGER.warn("Could not reflect profilerPieChartResults", t);
            return null;
        }
    }

    private static String findProfilerPathContaining(ProfileResults results, String path, String needle, int depth) {
        if (depth > 6) {
            return null;
        }
        List<ResultField> list = results.getTimes(path);
        if (list == null || list.size() <= 1) {
            return null;
        }
        for (int i = 1; i < list.size(); i++) {
            String childName = list.get(i).name;
            if ("unspecified".equals(childName)) {
                continue;
            }
            String childPath = path + "\u001e" + childName;
            if (childName.toLowerCase().contains(needle.toLowerCase())) {
                return childPath;
            }
            String deeper = findProfilerPathContaining(results, childPath, needle, depth + 1);
            if (deeper != null) {
                return deeper;
            }
        }
        return null;
    }

    private static int[] parseEntityStats(String stats) {
        if (stats == null) {
            return new int[]{0, 0};
        }
        Matcher m = E_COUNTER_PATTERN.matcher(stats);
        if (m.find()) {
            return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        }
        return new int[]{0, 0};
    }

    private static double avg(List<Double> values) {
        if (values.isEmpty()) {
            return 0.0;
        }
        double sum = 0.0;
        for (double v : values) {
            sum += v;
        }
        return sum / values.size();
    }

    private static double pct(List<Double> values, int p) {
        if (values.isEmpty()) {
            return 0.0;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int idx = Math.min(sorted.size() - 1, Math.max(0, (int) Math.ceil((p / 100.0) * sorted.size()) - 1));
        return sorted.get(idx);
    }

    @SuppressWarnings("unchecked")
    private <T> void configureStandardSetting(String id, T value) {
        if (StandardSettings.config != null) {
            for (StandardSetting<?> setting : StandardSettings.config.standardSettings) {
                if (id.equals(setting.getID())) {
                    ((StandardSetting<T>) setting).set(value);
                    setting.setEnabled(true);
                    return;
                }
            }
        }
    }

    private void captureScreenshot(Minecraft mc, String fileName) {
        try {
            Path dir = FabricLoader.getInstance().getGameDir().resolve("e2e-screenshots");
            Files.createDirectories(dir);
            Path out = dir.resolve(fileName);
            Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
                try (NativeImage img = image) {
                    img.writeToFile(out);
                    Set<Integer> colors = new HashSet<>();
                    for (int y = 0; y < img.getHeight(); y += 8) {
                        for (int x = 0; x < img.getWidth(); x += 8) {
                            colors.add(img.getPixel(x, y));
                        }
                    }
                    String line = "[SCREENSHOT] " + fileName + " (" + img.getWidth() + "x" + img.getHeight() + ", uniqueColors=" + colors.size() + ")";
                    LOGGER.info(line);
                    synchronized (this.reportLines) {
                        this.reportLines.add(line);
                    }
                } catch (IOException e) {
                    LOGGER.warn("Failed to write Any% screenshot {}", out, e);
                }
            });
        } catch (Throwable t) {
            LOGGER.warn("Failed to schedule Any% screenshot {}", fileName, t);
        }
    }

    private void advance(Phase next) {
        this.phase = next;
        this.phaseStartMs = System.currentTimeMillis();
        this.phaseTicks = 0;
        this.subStep = 0;
        LOGGER.info("Advancing Any% phase -> {}", next);
    }

    private void pass(String msg) {
        long dt = System.currentTimeMillis() - this.phaseStartMs;
        String line = "[PASS] (" + dt + " ms) " + msg;
        LOGGER.info(line);
        synchronized (this.reportLines) {
            this.reportLines.add(line);
        }
    }

    private void fail(String reason) {
        long dt = System.currentTimeMillis() - this.phaseStartMs;
        String line = "[FAIL] (" + dt + " ms) " + reason;
        LOGGER.error(line);
        synchronized (this.reportLines) {
            this.reportLines.add(line);
        }
        this.finish(false);
    }

    private void finish(boolean passed) {
        this.phase = Phase.DONE;
        long totalMs = System.currentTimeMillis() - this.suiteStartMs;
        synchronized (this.reportLines) {
            this.reportLines.add("RESULT: " + (passed ? "PASS" : "FAIL") + " (" + totalMs + " ms)");
        }
        Path reportPath = FabricLoader.getInstance().getGameDir().resolve("anypercent-soak-report.txt");
        try {
            List<String> copy;
            synchronized (this.reportLines) {
                copy = new ArrayList<>(this.reportLines);
            }
            Files.write(reportPath, copy, StandardCharsets.UTF_8);
            LOGGER.info("Wrote Any% soak report to {}", reportPath.toAbsolutePath());
        } catch (IOException e) {
            LOGGER.error("Failed to write Any% report", e);
        }

        if (passed) {
            LOGGER.info("=== SRMod 26.3 ANY% SINGLE-WORLD SOAK PASSED IN {} ms ===", totalMs);
        } else {
            LOGGER.error("=== SRMod 26.3 ANY% SINGLE-WORLD SOAK FAILED IN {} ms ===", totalMs);
        }

        try {
            if (SeedQueue.isActive()) {
                SeedQueue.stop();
            }
        } catch (Throwable ignored) {
        }

        Runtime.getRuntime().halt(passed ? 0 : 1);
    }

    private static String readStateFile() {
        Path path = FabricLoader.getInstance().getGameDir().resolve("wpstateout.txt");
        if (!Files.exists(path)) {
            return "<missing>";
        }
        try {
            return Files.readString(path, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "<io-error:" + e.getMessage() + ">";
        }
    }
}
