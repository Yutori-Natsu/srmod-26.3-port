package me.srmodport.e2e;

import me.srmodport.atum.Atum;
import me.srmodport.fastreset.FastReset;
import me.srmodport.seedqueue.SeedQueue;
import me.srmodport.seedqueue.SeedQueueBenchmark;
import me.srmodport.seedqueue.gui.SeedQueueWallScreen;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Automated local Wall RPS benchmark runner (-Dsrmod.e2e.mode=bench) using the exact real-player flow:
 * 1) Enter World #1 via Atum (captures SeedQueueResourceCache & warms JIT)
 * 2) FastReset to SeedQueueWallScreen
 * 3) Run SeedQueueBenchmark for durationSec and record RPS.
 */
public final class LocalBenchRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger("SRMod-Bench");

    private final int durationSec = Integer.getInteger("srmod.bench.duration", 60);
    private final int radius = Integer.getInteger("srmod.bench.radius", 1);
    private final int concurrent = Integer.getInteger("srmod.bench.concurrent", 3);
    private final boolean chunkmapOnly = Boolean.getBoolean("srmod.bench.chunkmapOnly");

    private enum Phase { WAIT_TITLE, WAIT_FIRST_WORLD, WAIT_WALL_READY, RUNNING_BENCH, DONE }
    private Phase phase = Phase.WAIT_TITLE;
    private int ticksInPhase = 0;

    public void start() {
        LOGGER.info("=== SRMod 26.3 LOCAL BENCHMARK (duration={}s, radius={}, concurrent={}, chunkmapOnly={}) ===",
                this.durationSec, this.radius, this.concurrent, this.chunkmapOnly);
        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void onTick(Minecraft mc) {
        if (this.phase == Phase.DONE) {
            return;
        }
        try {
            this.ticksInPhase++;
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
                    Atum.config.seed = "";
                    Atum.config.generateStructures = true;
                    Atum.config.bonusChest = false;

                    SeedQueue.config.maxCapacity = Math.max(6, this.concurrent + 3);
                    SeedQueue.config.maxConcurrently = this.concurrent;
                    SeedQueue.config.maxConcurrentlyOnWall = this.concurrent;
                    SeedQueue.config.pregenChunkRadius = this.radius;
                    SeedQueue.config.chunkmapOnly = this.chunkmapOnly;
                    SeedQueue.config.benchmarkDurationSeconds = this.durationSec;
                    SeedQueue.config.useWall = true;
                    SeedQueue.config.bypassWall = false;
                    SeedQueue.config.wallRows = 2;
                    SeedQueue.config.wallColumns = 2;

                    Atum.createNewWorld(mc);
                    this.phase = Phase.WAIT_FIRST_WORLD;
                    this.ticksInPhase = 0;
                }
                case WAIT_FIRST_WORLD -> {
                    if (mc.level == null || mc.player == null || mc.getSingleplayerServer() == null) {
                        return;
                    }
                    if (this.ticksInPhase < 10) {
                        return;
                    }
                    // FastReset straight to SeedQueueWallScreen (SeedQueueResourceCache is now warm!)
                    FastReset.fastReset(mc.getSingleplayerServer());
                    mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
                    this.phase = Phase.WAIT_WALL_READY;
                    this.ticksInPhase = 0;
                }
                case WAIT_WALL_READY -> {
                    if (!(mc.gui.screen() instanceof SeedQueueWallScreen)) {
                        return;
                    }
                    long ready = SeedQueue.getEntries().stream().filter(e -> e.isReady()).count();
                    if (ready >= 2 || this.ticksInPhase >= 300) {
                        LOGGER.info("Wall warmed up (ready={}, ticks={}), starting {}s benchmark...", ready, this.ticksInPhase, this.durationSec);
                        SeedQueueBenchmark.start();
                        this.phase = Phase.RUNNING_BENCH;
                        this.ticksInPhase = 0;
                    }
                }
                case RUNNING_BENCH -> {
                    if (!SeedQueueBenchmark.isRunning()) {
                        String banner = SeedQueueBenchmark.getLastResultBanner();
                        LOGGER.info("=== LOCAL BENCH RESULT: {} ===", banner);
                        Path report = FabricLoader.getInstance().getGameDir().resolve("local-bench-26.3.7.txt");
                        List<String> lines = new ArrayList<>();
                        lines.add("radius=" + this.radius + " concurrent=" + this.concurrent
                                + " chunkmapOnly=" + this.chunkmapOnly + " duration=" + this.durationSec + "s");
                        lines.add("result=" + banner);
                        Files.write(report, lines, StandardCharsets.UTF_8);
                        SeedQueue.stop();
                        Atum.stopRunning();
                        this.phase = Phase.DONE;
                        mc.stop();
                        System.exit(0);
                    }
                }
                case DONE -> {}
            }
        } catch (Throwable t) {
            LOGGER.error("Local benchmark failed", t);
            System.exit(1);
        }
    }
}
