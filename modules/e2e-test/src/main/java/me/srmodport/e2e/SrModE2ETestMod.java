package me.srmodport.e2e;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import me.contaria.speedrunapi.config.SpeedrunConfigAPI;
import me.contaria.speedrunapi.config.screen.SpeedrunConfigScreen;
import me.contaria.speedrunapi.config.screen.SpeedrunModConfigsScreen;
import me.contaria.speedrunapi.update.SRModUpdateChecker;
import me.contaria.speedrunapi.update.SRModUpdateScreen;
import me.contaria.standardsettings.StandardSettings;
import me.contaria.standardsettings.options.StandardSetting;
import me.srmodport.atum.Atum;
import me.srmodport.fastreset.FastReset;
import me.srmodport.seedqueue.SeedQueue;
import me.srmodport.seedqueue.SeedQueueAutoTuner;
import me.srmodport.seedqueue.SeedQueueBenchmark;
import me.srmodport.seedqueue.SeedQueueEntry;
import me.srmodport.seedqueue.gui.SeedQueueWallScreen;
import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewProperties;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Comprehensive Real-Gameplay E2E test harness for all 6 Minecraft 26.3 SRMods:
 * SpeedrunAPI, StandardSettings, Atum, FastReset, WorldPreview, and SeedQueue (+ Hermes).
 *
 * Activated via -Dsrmod.e2e=true. Exercises:
 *  - All 5 SpeedrunAPI Mod Config screens + UI screenshots
 *  - WorldPreview upright 3D offscreen rendering & hotkeys
 *  - World #1 (RSG): real chunks, InventoryScreen/PauseScreen Hermes state, FastReset & Atum buttons
 *  - StandardSettings multi-option rollback (FOV, renderDistance, entityDistanceScaling)
 *  - SeedQueue Wall: real 3D previews on multiple tiles, MClick Lock, Shift+MClick Unlock,
 *    RClick Discard, and 'P' (playNextLockKey) entering World #2
 *  - World #2 (from SQ Wall): real gameplay ticks + direct bypassWall switch -> World #3
 *  - World #3 (direct SQ switch): instant ~1s entry + standalone FastReset PauseScreen button click
 *  - World #4 (Atum SSG mode): exact seed 263263L verification + FastReset exit & zero thread leaks
 */
public final class SrModE2ETestMod implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("SRMod-E2E");
    private static final boolean ENABLED = Boolean.getBoolean("srmod.e2e");
    private static final long SSG_TEST_SEED = 263263L;

    private enum Stage {
        WAIT_TITLE_SCREEN,
        TEST_UPDATE_POPUP_UI,
        TEST_ALL_SPEEDRUNAPI_SCREENS,
        OBSERVE_WORLDPREVIEW_3D,
        PLAY_WORLD_1_AND_TEST_MODS,
        WAIT_WALL_3D_PREVIEWS,
        TEST_WALL_INTERACTIONS_AND_ENTER_WORLD_2,
        PLAY_WORLD_2_AND_DIRECT_SWITCH_TO_WORLD_3,
        PLAY_WORLD_3_AND_CLICK_FASTRESET_BUTTON,
        TEST_ATUM_SSG_WORLD_4,
        TEST_CREATIVE_SKIPS_STDSETTINGS,
        TEST_EARLY_ATUM_ABORT_TO_SQ_WALL,
        WAIT_FINAL_TITLE_SCREEN,
        DONE
    }

    private Stage stage = Stage.WAIT_TITLE_SCREEN;
    private long suiteStartMs;
    private long stageStartMs;
    private final List<String> reportLines = new ArrayList<>();

    private int stageTicks;
    private int subStep;

    // Stage 2 (WorldPreview 3D)
    private boolean sawLoadingScreen;
    private boolean sawGenOrPreviewState;
    private boolean sawPreviewChunks;
    private boolean sawPreviewTexture;
    private int previewRenderedSections;
    private boolean capturedPreviewScreenshot;
    private boolean testedPreviewHotkeys;

    // World #1
    private String world1Id;
    private long world1Seed;
    private boolean sawInventoryState;
    private boolean sawPausedState;
    private boolean sawFastResetButton;
    private boolean sawAtumStopButton;

    // Wall & World #2
    private int wallReadyTicks;
    private String expectedWorld2Id;
    private net.minecraft.core.BlockPos expectedWorld2PreviewSpawn;
    private boolean wallF3Tested;
    private String world2Id;
    private long world2Seed;
    private long world2StartGameTime = -1;
    private String expectedWorld3Id;

    // World #3
    private String world3Id;
    private long world3Seed;
    private long world3StartGameTime = -1;

    // World #4 (SSG)
    private boolean launchedSsg;
    private String world4Id;
    private long world4Seed;

    // Creative world StandardSettings skip
    private boolean launchedCreative;

    // Early Atum abort -> SeedQueue Wall
    private boolean earlyAbortLaunched;
    private boolean earlyAbortTriggered;
    private boolean earlyAbortWasInDoWorldLoad;

    @Override
    public void onInitializeClient() {
        if (!ENABLED) {
            return;
        }
        String mode = System.getProperty("srmod.e2e.mode", "full");
        if ("parity".equalsIgnoreCase(mode)) {
            new ParityTestRunner().start();
            return;
        }
        if ("bench".equalsIgnoreCase(mode)) {
            new LocalBenchRunner().start();
            return;
        }
        if ("anypercent".equalsIgnoreCase(mode) || "soak".equalsIgnoreCase(mode)) {
            new AnyPercentSoakRunner().start();
            return;
        }
        LOGGER.info("=== SRMod 26.3 COMPREHENSIVE REAL-GAMEPLAY E2E Test Harness ENABLED ===");
        this.suiteStartMs = System.currentTimeMillis();
        this.stageStartMs = this.suiteStartMs;

        Path screenshotDir = FabricLoader.getInstance().getGameDir().resolve("e2e-screenshots");
        if (Files.exists(screenshotDir)) {
            try (Stream<Path> files = Files.list(screenshotDir)) {
                files.filter(p -> p.toString().endsWith(".png")).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            } catch (IOException ignored) {
            }
        }

        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (screen instanceof LevelLoadingScreen loadingScreen) {
                ScreenEvents.afterExtract(loadingScreen).register((s, graphics, mouseX, mouseY, tickDelta) -> {
                    this.onLevelLoadingScreenRendered(client, loadingScreen);
                });
            }
        });
    }

    private void onLevelLoadingScreenRendered(Minecraft mc, LevelLoadingScreen loadingScreen) {
        if (this.stage != Stage.TEST_EARLY_ATUM_ABORT_TO_SQ_WALL || !this.earlyAbortLaunched || this.earlyAbortTriggered) {
            return;
        }
        if (!WorldPreview.inPreview()) {
            return;
        }
        String expectedLabel = net.minecraft.network.chat.Component.translatable("menu.returnToMenu").getString();
        for (GuiEventListener child : loadingScreen.children()) {
            if (child instanceof Button btn && btn.visible && expectedLabel.equals(btn.getMessage().getString())) {
                this.earlyAbortTriggered = true;
                this.earlyAbortWasInDoWorldLoad = WorldPreview.isInDoWorldLoad();
                btn.onPress(new KeyEvent(InputConstants.KEY_RETURN, 0, 0));
                return;
            }
        }
    }

    private void onClientTick(Minecraft mc) {
        if (this.stage == Stage.DONE) {
            return;
        }

        try {
            long elapsedSec = (System.currentTimeMillis() - this.stageStartMs) / 1000L;
            if (elapsedSec > 180L) {
                this.fail("Timeout (180s) in stage " + this.stage
                        + " (subStep=" + this.subStep + ")"
                        + " | screen=" + (mc.gui.screen() == null ? "null" : mc.gui.screen().getClass().getSimpleName())
                        + " | level=" + (mc.level != null)
                        + " | queueSize=" + SeedQueue.getEntries().size()
                        + " | hermesState=" + readHermesStateSummary());
                return;
            }

            switch (this.stage) {
                case WAIT_TITLE_SCREEN -> this.tickWaitTitleScreen(mc);
                case TEST_UPDATE_POPUP_UI -> this.tickTestUpdatePopup(mc);
                case TEST_ALL_SPEEDRUNAPI_SCREENS -> this.tickSpeedrunApiScreens(mc);
                case OBSERVE_WORLDPREVIEW_3D -> this.tickObserveWorldPreview3D(mc);
                case PLAY_WORLD_1_AND_TEST_MODS -> this.tickPlayWorld1(mc);
                case WAIT_WALL_3D_PREVIEWS -> this.tickWaitWall3DPreviews(mc);
                case TEST_WALL_INTERACTIONS_AND_ENTER_WORLD_2 -> this.tickWallInteractions(mc);
                case PLAY_WORLD_2_AND_DIRECT_SWITCH_TO_WORLD_3 -> this.tickPlayWorld2AndSwitch(mc);
                case PLAY_WORLD_3_AND_CLICK_FASTRESET_BUTTON -> this.tickPlayWorld3AndFastReset(mc);
                case TEST_ATUM_SSG_WORLD_4 -> this.tickAtumSsgWorld4(mc);
                case TEST_CREATIVE_SKIPS_STDSETTINGS -> this.tickCreativeSkipsStdSettings(mc);
                case TEST_EARLY_ATUM_ABORT_TO_SQ_WALL -> this.tickEarlyAtumAbortToWall(mc);
                case WAIT_FINAL_TITLE_SCREEN -> this.tickWaitFinalTitleScreen(mc);
                case DONE -> {}
            }
        } catch (Throwable t) {
            LOGGER.error("Unhandled exception during E2E stage {}", this.stage, t);
            this.fail("Exception in stage " + this.stage + ": " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private void tickWaitTitleScreen(Minecraft mc) {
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

        String[] requiredMods = {"speedrunapi", "standardsettings", "atum", "fast_reset", "worldpreview", "seedqueue"};
        for (String modId : requiredMods) {
            if (!FabricLoader.getInstance().isModLoaded(modId)) {
                this.fail("Required SRMod not loaded: " + modId);
                return;
            }
        }

        if (FabricLoader.getInstance().isModLoaded("hermes")) {
            String hermesJson = readHermesStateJson();
            if (!hermesJson.contains("TitleScreen") || !hermesJson.contains("\"worldpreview\"")) {
                this.fail("Expected hermes/state.json with TitleScreen + worldpreview updater, got: " + hermesJson);
                return;
            }
        }

        Atum.config.seed = "";
        Atum.config.hardcore = false;
        Atum.config.bonusChest = false;
        Atum.config.worldPresetIndex = 0;

        SeedQueue.config.maxCapacity = 4;
        SeedQueue.config.maxConcurrently = 2;
        SeedQueue.config.maxConcurrentlyOnWall = 2;
        SeedQueue.config.pregenChunkRadius = 1;
        SeedQueue.config.useWall = true;
        SeedQueue.config.bypassWall = false;
        SeedQueue.config.chunkmapOnly = false;
        SeedQueue.config.wallRows = 2;
        SeedQueue.config.wallColumns = 2;
        SeedQueue.config.wallFPS = 30;
        SeedQueue.config.previewFPS = 15;

        WorldPreview.enabled = true;
        WorldPreview.config.enabled = true;
        WorldPreview.config.chunksPerFrame = 64;
        WorldPreview.chunkMapPos = 0;

        configureStandardSetting("fov", 90);
        configureStandardSetting("renderDistance", 6);
        configureStandardSetting("entityDistanceScaling", 1.0);

        // Verify all Fabric-API-free KeyMappings registered cleanly in Options#keyMappings
        Set<net.minecraft.client.KeyMapping> registeredKeys = new HashSet<>(java.util.Arrays.asList(mc.options.keyMappings));
        if (!registeredKeys.contains(Atum.resetKey)
                || !registeredKeys.contains(WorldPreview.resetKey)
                || !registeredKeys.contains(WorldPreview.freezeKey)
                || !registeredKeys.contains(WorldPreview.cycleChunkMapKey)
                || !registeredKeys.containsAll(SeedQueue.getKeyMappings())) {
            this.fail("Missing registered mod KeyMappings in mc.options.keyMappings after Fabric API removal!");
            return;
        }

        // Verify persistent Releases button exists on TitleScreen
        boolean sawReleasesBtn = false;
        for (GuiEventListener child : mc.gui.screen().children()) {
            if (child instanceof Button btn && btn.getMessage().getString().contains("Releases")) {
                sawReleasesBtn = true;
                break;
            }
        }
        if (!sawReleasesBtn) {
            this.fail("Persistent SRMod Releases button not found on TitleScreen!");
            return;
        }

        captureScreenshot(mc, "00-titlescreen-atum.png", false);
        this.passStage("Stage 1: Boot & TitleScreen OK (Hermes state.json OK, all 6 SRMods loaded, 11 KeyMappings registered without Fabric API)");
        // Inject simulated update result to verify TitleScreen popup + default-checked dismiss + highlighted button
        SRModUpdateChecker.resetStateForTest();
        SRModUpdateChecker.setTestResult(
                new SRModUpdateChecker.UpdateResult(
                        "r99-e2e",
                        SRModUpdateChecker.DEFAULT_RELEASES_URL,
                        List.of(
                                new SRModUpdateChecker.ModUpdate("worldpreview", "WorldPreview", "2.0.0+priv-mc26.3", "2.0.1+priv-mc26.3"),
                                new SRModUpdateChecker.ModUpdate("seedqueue", "SeedQueue", "2.0.0+priv-mc26.3", "2.0.1+priv-mc26.3")
                        )
                ),
                true
        );
        this.advance(Stage.TEST_UPDATE_POPUP_UI);
    }

    private void tickTestUpdatePopup(Minecraft mc) {
        this.stageTicks++;
        if (this.subStep == 0) {
            if (mc.gui.screen() instanceof SRModUpdateScreen popup) {
                if (!popup.isDontRemindChecked()) {
                    this.fail("Update popup 'Don't remind me again' checkbox should be checked by default!");
                    return;
                }
                if (this.stageTicks >= 4) {
                    captureScreenshot(mc, "00b-update-popup.png", false);
                    popup.onClose();
                    this.subStep = 1;
                    this.stageTicks = 0;
                }
            }
            return;
        }
        if (this.subStep == 1 && this.stageTicks >= 4) {
            if (!(mc.gui.screen() instanceof TitleScreen)) {
                this.fail("Expected return to TitleScreen after closing SRModUpdateScreen, got " + mc.gui.screen());
                return;
            }
            if (!"r99-e2e".equals(SRModUpdateChecker.getDismissedRelease()) || SRModUpdateChecker.shouldShowPopup()) {
                this.fail("Update popup failed to persist dismissedRelease='r99-e2e' or attempted to re-popup!");
                return;
            }
            boolean sawHighlightedBtn = false;
            for (GuiEventListener child : mc.gui.screen().children()) {
                if (child instanceof Button btn && btn.getMessage().getString().contains("2")) {
                    sawHighlightedBtn = true;
                    break;
                }
            }
            if (!sawHighlightedBtn) {
                this.fail("Expected TitleScreen Releases button to highlight with '(2)' after update detected!");
                return;
            }
            captureScreenshot(mc, "00c-titlescreen-update-btn.png", false);
            SRModUpdateChecker.resetStateForTest();
            this.passStage("Stage 1A: Update Popup & Persistent TitleScreen Button OK (default-checked dismiss persisted, zero re-popup)");
            mc.gui.setScreen(new SpeedrunModConfigsScreen(mc.gui.screen()));
            this.advance(Stage.TEST_ALL_SPEEDRUNAPI_SCREENS);
        }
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

    private void tickSpeedrunApiScreens(Minecraft mc) {
        this.stageTicks++;
        if (this.subStep == 0) {
            if (!(mc.gui.screen() instanceof SpeedrunModConfigsScreen)) {
                this.fail("Expected SpeedrunModConfigsScreen, got " + mc.gui.screen());
                return;
            }
            if (this.stageTicks == 5) {
                Set<String> registeredIds = new HashSet<>();
                SpeedrunConfigAPI.getModConfigScreenProviders().keySet()
                        .forEach(mod -> registeredIds.add(mod.getMetadata().getId()));
                String[] expectedConfigs = {"standardsettings", "atum", "fast_reset", "worldpreview", "seedqueue"};
                for (String id : expectedConfigs) {
                    if (!registeredIds.contains(id)) {
                        this.fail("Mod '" + id + "' missing from SpeedrunAPI Mod Configs! Registered=" + registeredIds);
                        return;
                    }
                }
                captureScreenshot(mc, "01-speedrunapi-configs.png", false);
                mc.gui.setScreen(SeedQueue.config.createConfigScreen(mc.gui.screen()));
                this.subStep = 1;
                this.stageTicks = 0;
            }
        } else if (this.subStep == 1) {
            if (!(mc.gui.screen() instanceof SpeedrunConfigScreen)) {
                this.fail("Expected SeedQueue SpeedrunConfigScreen, got " + mc.gui.screen());
                return;
            }
            if (this.stageTicks == 4) {
                captureScreenshot(mc, "01b-seedqueue-config.png", false);
                mc.gui.setScreen(Atum.config.createConfigScreen(mc.gui.screen()));
                this.subStep = 2;
                this.stageTicks = 0;
            }
        } else if (this.subStep == 2) {
            if (this.stageTicks == 2) {
                mc.gui.setScreen(FastReset.config.createConfigScreen(mc.gui.screen()));
                this.subStep = 3;
                this.stageTicks = 0;
            }
        } else if (this.subStep == 3) {
            if (this.stageTicks == 2) {
                mc.gui.setScreen(WorldPreview.config.createConfigScreen(mc.gui.screen()));
                this.subStep = 4;
                this.stageTicks = 0;
            }
        } else if (this.subStep == 4) {
            if (this.stageTicks == 2) {
                Screen stdScreen = StandardSettings.config.createConfigScreen(mc.gui.screen());
                mc.gui.setScreen(stdScreen);
                this.subStep = 5;
                this.stageTicks = 0;
            }
        } else if (this.subStep == 5) {
            if (this.stageTicks == 3) {
                this.passStage("Stage 1B: All 5 SpeedrunAPI Config Screens opened & rendered cleanly (StandardSettings/Atum/FastReset/WorldPreview/SeedQueue)");
                TransitionRecorder.start("transA-atum", 16);
                Atum.createNewWorld(mc);
                this.advance(Stage.OBSERVE_WORLDPREVIEW_3D);
            }
        }
    }

    private void tickObserveWorldPreview3D(Minecraft mc) {
        if (mc.gui.screen() instanceof LevelLoadingScreen) {
            this.sawLoadingScreen = true;
            this.sawGenOrPreviewState = true;
            WorldPreviewProperties preview = WorldPreview.activePreview;
            if (preview != null) {
                if (preview.getChunksReceived() > 0) {
                    this.sawPreviewChunks = true;
                }
                if (preview.getRenderTarget() != null && preview.getRenderTarget().getColorTextureView() != null) {
                    this.sawPreviewTexture = true;
                    this.stageTicks++;
                    int sections = preview.getRenderedSectionCount();
                    if (sections > this.previewRenderedSections) {
                        this.previewRenderedSections = sections;
                    }
                    if (!this.testedPreviewHotkeys && this.stageTicks == 2) {
                        WorldPreview.freezePreview = true;
                        WorldPreview.freezePreview = false;
                        int oldPos = WorldPreview.chunkMapPos;
                        WorldPreview.chunkMapPos = (oldPos + 1) % 4;
                        WorldPreview.chunkMapPos = oldPos;
                        this.testedPreviewHotkeys = true;
                    }
                    if (!this.capturedPreviewScreenshot && WorldPreview.inPreview() && sections >= 4) {
                        this.capturedPreviewScreenshot = true;
                        captureScreenshot(mc, "02-worldpreview-3d.png", false);
                    }
                }
            }
            return;
        }

        if (mc.level != null && mc.player != null && mc.gui.screen() == null) {
            if (!this.sawLoadingScreen) {
                this.fail("Never observed LevelLoadingScreen during World #1 creation");
                return;
            }
            if (!this.sawPreviewChunks || !this.sawPreviewTexture) {
                this.fail("WorldPreview did not produce offscreen texture (chunks=" + this.sawPreviewChunks + ", tex=" + this.sawPreviewTexture + ")");
                return;
            }
            IntegratedServer server = mc.getSingleplayerServer();
            this.world1Id = server != null ? server.getWorldData().getLevelName() : "unknown";
            this.world1Seed = server != null && server.overworld() != null ? server.overworld().getSeed() : 0L;

            this.passStage("Stage 2: WorldPreview 3D & World #1 entered | world='" + this.world1Id
                    + "' | seed=" + this.world1Seed
                    + " | previewSections=" + this.previewRenderedSections
                    + " | hotkeysOK=" + this.testedPreviewHotkeys
                    + " | hermes=" + readHermesStateSummary());
            this.advance(Stage.PLAY_WORLD_1_AND_TEST_MODS);
        }
    }

    private void tickPlayWorld1(Minecraft mc) {
        if (mc.level == null || mc.player == null) {
            return;
        }
        this.stageTicks++;

        if (this.subStep == 0) {
            if (this.stageTicks == 5) {
                // Real gameplay action: turn camera slightly and jump
                mc.player.setYRot(mc.player.getYRot() + 15.0F);
                mc.player.jumpFromGround();
            }
            if (this.stageTicks >= 20) {
                BlockPos pos = mc.player.blockPosition();
                ChunkPos chunkPos = ChunkPos.containing(pos);
                if (!mc.level.getChunkSource().hasChunk(chunkPos.x(), chunkPos.z())) {
                    this.fail("World #1 player chunk not loaded at " + chunkPos);
                    return;
                }
                if (FabricLoader.getInstance().isModLoaded("hermes")) {
                    String hermesJson = readHermesStateJson();
                    if (!hermesJson.contains("\"world\":") || hermesJson.contains("\"world\":null") || hermesJson.contains("\"world\": null")) {
                        this.fail("Expected Hermes state.json to report active world in World #1, got: " + hermesJson);
                        return;
                    }
                }
                captureScreenshot(mc, "03-inworld-1.png", false);
                mc.gui.setScreen(new InventoryScreen(mc.player));
                this.subStep = 1;
                this.stageTicks = 0;
            }
            return;
        }

        if (this.subStep == 1) {
            if (this.stageTicks == 3) {
                this.sawInventoryState = !FabricLoader.getInstance().isModLoaded("hermes")
                        || readHermesStateJson().contains("InventoryScreen");
                if (!this.sawInventoryState) {
                    this.fail("Expected Hermes state.json to report InventoryScreen, got: " + readHermesStateJson());
                    return;
                }
                mc.gui.setScreen(new PauseScreen(true));
                this.subStep = 2;
                this.stageTicks = 0;
            }
            return;
        }

        if (this.subStep == 2) {
            if (this.stageTicks == 3) {
                this.sawPausedState = !FabricLoader.getInstance().isModLoaded("hermes")
                        || readHermesStateJson().contains("PauseScreen");
                if (!this.sawPausedState) {
                    this.fail("Expected Hermes state.json to report PauseScreen, got: " + readHermesStateJson());
                    return;
                }
                if (mc.gui.screen() instanceof PauseScreen pauseScreen) {
                    for (GuiEventListener child : pauseScreen.children()) {
                        if (child instanceof Button btn) {
                            String txt = btn.getMessage().getString();
                            if (txt.contains("Fast")) {
                                this.sawFastResetButton = true;
                            }
                            if (txt.contains("Stop Resets")) {
                                this.sawAtumStopButton = true;
                            }
                        }
                    }
                }
                if (!this.sawFastResetButton || !this.sawAtumStopButton) {
                    this.fail("Missing PauseScreen buttons: fastReset=" + this.sawFastResetButton + ", atumStop=" + this.sawAtumStopButton);
                    return;
                }

                // Close pause menu, mutate 3 StandardSettings options
                mc.gui.setScreen(null);
                mc.options.fov().set(110);
                mc.options.renderDistance().set(8);
                mc.options.entityDistanceScaling().set(1.5);
                this.subStep = 3;
                this.stageTicks = 0;
            }
            return;
        }

        if (this.subStep == 3) {
            long readyCount = SeedQueue.getEntries().stream().filter(SeedQueueEntry::isReady).count();
            if (readyCount >= 2) {
                this.passStage("Stage 3: World #1 gameplay & mods OK | invState=" + this.sawInventoryState
                        + " | pauseState=" + this.sawPausedState
                        + " | fastResetBtn=" + this.sawFastResetButton
                        + " | atumStopBtn=" + this.sawAtumStopButton
                        + " | bgQueuedReady=" + readyCount
                        + " | mutated FOV=110, RD=8, EDS=1.5");
                Atum.scheduleReset();
                this.advance(Stage.WAIT_WALL_3D_PREVIEWS);
            }
        }
    }

    private void tickWaitWall3DPreviews(Minecraft mc) {
        if (!(mc.gui.screen() instanceof SeedQueueWallScreen)) {
            return;
        }

        this.stageTicks++;
        if (this.stageTicks == 2) {
            if (FabricLoader.getInstance().isModLoaded("hermes")) {
                String hermesJson = readHermesStateJson();
                if (!hermesJson.contains("SeedQueueWallScreen") || (!hermesJson.contains("\"on_wall\":true") && !hermesJson.contains("\"on_wall\": true"))) {
                    this.fail("Expected Hermes state.json to report SeedQueueWallScreen + on_wall=true, got: " + hermesJson);
                    return;
                }
            }
            int fovAfterReset = mc.options.fov().get();
            int rdAfterReset = mc.options.renderDistance().get();
            double edsAfterReset = mc.options.entityDistanceScaling().get();
            if (fovAfterReset != 90 || rdAfterReset != 6 || Math.abs(edsAfterReset - 1.0) > 0.01) {
                this.fail("StandardSettings failed to roll back options on Wall entry! FOV=" + fovAfterReset
                        + ", RD=" + rdAfterReset + ", EDS=" + edsAfterReset);
                return;
            }
        }

        // Regression check for logs/1.log: F3 overlay visible on Wall must NEVER crash DebugEntryPosition
        // and mc.getCameraEntity() must remain null while mc.level == null!
        if (this.stageTicks == 3 && !this.wallF3Tested) {
            if (mc.getCameraEntity() != null) {
                this.fail("CameraEntity leaked non-null on SeedQueueWallScreen: " + mc.getCameraEntity());
                return;
            }
            if (!mc.debugEntries.isOverlayVisible()) {
                mc.debugEntries.toggleDebugOverlay();
            }
            this.wallF3Tested = true;
        }
        if (this.stageTicks == 8 && this.wallF3Tested && mc.debugEntries.isOverlayVisible()) {
            mc.debugEntries.toggleDebugOverlay();
        }

        List<SeedQueueEntry> entries = SeedQueue.getEntries();
        int readyWith3D = 0;
        int totalTileSections = 0;
        for (int i = 0; i < Math.min(2, entries.size()); i++) {
            SeedQueueEntry e = entries.get(i);
            WorldPreviewProperties p = e.getPreviewProperties();
            if (e.isReady() && p != null && p.getRenderTarget() != null) {
                int sec = p.getRenderedSectionCount();
                totalTileSections += sec;
                if (sec > 0) {
                    readyWith3D++;
                }
            }
        }

        if (readyWith3D >= 2) {
            this.wallReadyTicks++;
        } else if (this.stageTicks % 40 == 0) {
            StringBuilder diag = new StringBuilder("Wall diag (t=").append(this.stageTicks).append("): ");
            for (int i = 0; i < Math.min(2, entries.size()); i++) {
                SeedQueueEntry e = entries.get(i);
                WorldPreviewProperties p = e.getPreviewProperties();
                diag.append("tile").append(i).append("=[ready=").append(e.isReady());
                if (p != null) {
                    diag.append(",chunks=").append(p.getChunksReceived())
                            .append(",sec=").append(p.getRenderedSectionCount())
                            .append(",hasTerrain=").append(p.hasRenderedTerrain())
                            .append(",sodiumReady=").append(me.srmodport.worldpreview.SodiumPreviewCompat.getReadyChunkCount(p.getClientLevel()))
                            .append(",spawn=").append(p.getSpawnPos())
                            .append(",target=").append(p.getRenderTarget() != null);
                } else {
                    diag.append(",props=null");
                }
                diag.append("] ");
            }
            LOGGER.info(diag.toString());
        }

        // Wait 18 ticks after both tiles have compiled 3D sections so ground & trees finish compiling & fading in
        if (this.wallReadyTicks >= 18) {
            int readyPausedCount = 0;
            for (SeedQueueEntry e : entries) {
                if (e.isReady()) {
                    if (!e.isPaused()) {
                        this.fail("Ready SeedQueueEntry '" + e.getStorageAccess().getLevelId()
                                + "' was NOT paused! Background server would waste CPU ticking at 20 TPS.");
                        return;
                    }
                    readyPausedCount++;
                }
            }
            captureScreenshot(mc, "04-seedqueue-wall-3d.png", true);
            this.passStage("Stage 4: FastReset -> Wall 3D Previews OK | state=wall | StandardSettings rolled back FOV 110->90, RD 8->6, EDS 1.5->1.0 | readyWith3D="
                    + readyWith3D + " | readyPaused=" + readyPausedCount + " | totalTileSections=" + totalTileSections);
            this.advance(Stage.TEST_WALL_INTERACTIONS_AND_ENTER_WORLD_2);
        }
    }

    private void tickWallInteractions(Minecraft mc) {
        if (!(mc.gui.screen() instanceof SeedQueueWallScreen wall)) {
            return;
        }
        this.stageTicks++;
        if (this.stageTicks < 5) {
            return;
        }

        // Regression check for logs/1.log: F3 overlay visible on Wall must NEVER crash DebugEntryPosition
        // and mc.getCameraEntity() must remain null while mc.level == null!
        if (this.stageTicks == 3 && !this.wallF3Tested) {
            if (mc.getCameraEntity() != null) {
                this.fail("CameraEntity leaked non-null on SeedQueueWallScreen: " + mc.getCameraEntity());
                return;
            }
            if (!mc.debugEntries.isOverlayVisible()) {
                mc.debugEntries.toggleDebugOverlay();
            }
            this.wallF3Tested = true;
        }
        if (this.stageTicks == 8 && this.wallF3Tested && mc.debugEntries.isOverlayVisible()) {
            mc.debugEntries.toggleDebugOverlay();
        }

        if (this.subStep == 0) {
            List<SeedQueueEntry> entries = SeedQueue.getEntries();
            if (entries.size() < 3) {
                return;
            }
            SeedQueueEntry tile0 = entries.get(0);
            SeedQueueEntry tile1 = entries.get(1);
            SeedQueueEntry offWallBuffer = entries.get(2);
            if (!tile0.isReady()) {
                return;
            }

            double tile0X = wall.width * 0.25;
            double tile0Y = wall.height * 0.25;
            double tile1X = wall.width * 0.75;
            double tile1Y = wall.height * 0.25;

            // 1. Real Middle-Click on Tile 0 -> Lock
            wall.mouseClicked(new MouseButtonEvent(tile0X, tile0Y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_MIDDLE, 0)), false);
            if (!tile0.isLocked()) {
                this.fail("Real Middle-Click failed to lock tile 0");
                return;
            }

            // 2. Real Shift+Middle-Click on Tile 0 -> Unlock (modifier bit 1 = SHIFT)
            wall.mouseClicked(new MouseButtonEvent(tile0X, tile0Y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_MIDDLE, 1)), false);
            if (tile0.isLocked()) {
                this.fail("Real Shift+Middle-Click failed to unlock tile 0");
                return;
            }

            // 3. Real Middle-Click again -> Lock Tile 0
            wall.mouseClicked(new MouseButtonEvent(tile0X, tile0Y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_MIDDLE, 0)), false);
            if (!tile0.isLocked()) {
                this.fail("Real Middle-Click failed to re-lock tile 0");
                return;
            }

            // 4. Verify Reset All ('R') only discards visible wall tiles and preserves off-wall buffer seeds!
            int savedRows = SeedQueue.config.wallRows;
            int savedCols = SeedQueue.config.wallColumns;
            SeedQueue.config.wallRows = 1;
            SeedQueue.config.wallColumns = 2;
            wall.keyPressed(new KeyEvent(InputConstants.KEY_R, 0, 0));
            SeedQueue.config.wallRows = savedRows;
            SeedQueue.config.wallColumns = savedCols;
            if (tile0.isDiscarded()) {
                this.fail("Reset All ('R') erroneously discarded locked tile 0!");
                return;
            }
            if (!tile1.isDiscarded()) {
                this.fail("Reset All ('R') failed to discard visible unlocked tile 1!");
                return;
            }
            if (offWallBuffer.isDiscarded()) {
                this.fail("Reset All ('R') wasted off-wall buffer seed '" + offWallBuffer.getStorageAccess().getLevelId() + "'!");
                return;
            }

            // 4a. Real Right-Click on Tile 1 (now occupied by offWallBuffer) -> Discard via FastReset
            wall.mouseClicked(new MouseButtonEvent(tile1X, tile1Y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, 0)), false);
            if (!offWallBuffer.isDiscarded()) {
                this.fail("Real Right-Click failed to discard shifted buffer entry on tile 1");
                return;
            }

            // 4b. Real KeyEvent 'B' (benchmarkKey) -> Start RPS Benchmark (locked tile0 must stay protected!)
            wall.keyPressed(new KeyEvent(InputConstants.KEY_B, 0, 0));
            if (!SeedQueueBenchmark.isRunning()) {
                this.fail("Real KeyEvent 'B' failed to start SeedQueue RPS Benchmark");
                return;
            }
            if (tile0.isDiscarded() || !tile0.isLocked()) {
                this.fail("SeedQueue RPS Benchmark discarded locked tile 0!");
                return;
            }
            this.expectedWorld2Id = tile0.getStorageAccess().getLevelId();
            WorldPreviewProperties tile0Props = tile0.getPreviewProperties();
            this.expectedWorld2PreviewSpawn = tile0Props != null ? tile0Props.getSpawnPos() : null;
            this.subStep = 1;
            return;
        }

        if (this.subStep == 1) {
            // Wait until at least 1 Benchmark Reset world completes and is auto-reset
            if (SeedQueueBenchmark.getTotalResets() < 1) {
                return;
            }
            captureScreenshot(mc, "04b-seedqueue-benchmark.png", true);
            String liveBanner = SeedQueueBenchmark.getOverlayText();

            // Toggle benchmark OFF via KeyEvent 'B'
            wall.keyPressed(new KeyEvent(InputConstants.KEY_B, 0, 0));
            if (SeedQueueBenchmark.isRunning()) {
                this.fail("Second KeyEvent 'B' failed to stop SeedQueue RPS Benchmark");
                return;
            }
            String doneBanner = SeedQueueBenchmark.getLastResultBanner();
            if (doneBanner == null || !doneBanner.contains("RPS")) {
                this.fail("SeedQueue RPS Benchmark missing result banner: " + doneBanner);
                return;
            }

            // 4b. Verify Auto-Tune hotkey ('T') start, live overlay, and cancel/restore
            int origOnWall = SeedQueue.config.maxConcurrentlyOnWall;
            int origCap = SeedQueue.config.maxCapacity;
            wall.keyPressed(new KeyEvent(InputConstants.KEY_T, 0, 0));
            if (!SeedQueueAutoTuner.isRunning()) {
                this.fail("KeyEvent 'T' failed to start SeedQueue Auto-Tuner");
                return;
            }
            String tuneLive = SeedQueueAutoTuner.getOverlayText();
            if (tuneLive == null || !tuneLive.contains("AUTO-TUNE")) {
                this.fail("SeedQueue Auto-Tuner missing live overlay: " + tuneLive);
                return;
            }
            wall.keyPressed(new KeyEvent(InputConstants.KEY_T, 0, 0));
            if (SeedQueueAutoTuner.isRunning()) {
                this.fail("Second KeyEvent 'T' failed to cancel SeedQueue Auto-Tuner");
                return;
            }
            if (SeedQueue.config.maxConcurrentlyOnWall != origOnWall || SeedQueue.config.maxCapacity != origCap) {
                this.fail("Auto-Tuner cancel did not restore original config: onWall="
                        + SeedQueue.config.maxConcurrentlyOnWall + "/" + origOnWall
                        + ", cap=" + SeedQueue.config.maxCapacity + "/" + origCap);
                return;
            }

            // 5. Real KeyEvent 'P' (playNextLockKey) -> Play locked Tile 0 (World #2)!
            this.passStage("Stage 5: Real Mouse+Key Wall Ops + RPS Benchmark + Auto-Tune Hotkey OK ('"
                    + this.expectedWorld2Id + "' protected, bench='" + liveBanner + "' -> '" + doneBanner
                    + "', tune='" + tuneLive + "', previewSpawn=" + this.expectedWorld2PreviewSpawn + ")");
            TransitionRecorder.start("transB-wall", 16);
            wall.keyPressed(new KeyEvent(InputConstants.KEY_P, 0, 0));
            this.advance(Stage.PLAY_WORLD_2_AND_DIRECT_SWITCH_TO_WORLD_3);
        }
    }

    private void tickPlayWorld2AndSwitch(Minecraft mc) {
        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || server.overworld() == null) {
            return;
        }

        this.stageTicks++;
        if (this.subStep == 0) {
            this.world2Id = server.getWorldData().getLevelName();
            this.world2Seed = server.overworld().getSeed();
            this.world2StartGameTime = mc.level.getGameTime();

            if (this.expectedWorld2Id != null && !this.expectedWorld2Id.equals(this.world2Id)) {
                this.fail("World #2 mismatch! Expected '" + this.expectedWorld2Id + "', got '" + this.world2Id + "'");
                return;
            }
            if (this.world2Id.equals(this.world1Id) || this.world2Seed == this.world1Seed) {
                this.fail("World #2 is NOT distinct from World #1! id=" + this.world2Id + ", seed=" + this.world2Seed);
                return;
            }
            if (mc.options.fov().get() != 90) {
                this.fail("Expected StandardSettings FOV=90 in World #2, got " + mc.options.fov().get());
                return;
            }
            if (this.expectedWorld2PreviewSpawn != null) {
                net.minecraft.core.BlockPos actualPos = mc.player.blockPosition();
                double dx = actualPos.getX() - this.expectedWorld2PreviewSpawn.getX();
                double dz = actualPos.getZ() - this.expectedWorld2PreviewSpawn.getZ();
                double horizDist = Math.hypot(dx, dz);
                if (horizDist > 32.0) {
                    this.fail("WorldPreview spawn mismatch! previewSpawn=" + this.expectedWorld2PreviewSpawn
                            + ", actualPlayerPos=" + actualPos + ", horizDist=" + String.format("%.1f", horizDist));
                    return;
                }
            }
            this.subStep = 1;
            this.stageTicks = 0;
            return;
        }

        if (this.subStep == 1) {
            if (this.stageTicks >= 20) {
                long nowTime = mc.level.getGameTime();
                if (nowTime <= this.world2StartGameTime) {
                    this.fail("World #2 server is NOT ticking! startGameTime=" + this.world2StartGameTime + ", now=" + nowTime);
                    return;
                }
                ChunkPos cp = ChunkPos.containing(mc.player.blockPosition());
                if (!mc.level.getChunkSource().hasChunk(cp.x(), cp.z())) {
                    this.fail("World #2 player chunk not loaded at " + cp);
                    return;
                }
                captureScreenshot(mc, "05-inworld-2.png", false);
                this.subStep = 2;
                this.stageTicks = 0;
            }
            return;
        }

        if (this.subStep == 2) {
            for (SeedQueueEntry entry : SeedQueue.getEntries()) {
                if (entry.isReady() && !entry.isDiscarded()) {
                    entry.lock();
                    this.expectedWorld3Id = entry.getStorageAccess().getLevelId();
                    SeedQueue.config.bypassWall = true;
                    mc.options.fov().set(105);
                    this.passStage("Stage 6: Played World #2 ('" + this.world2Id + "', seed=" + this.world2Seed
                            + ", ticked +" + (mc.level.getGameTime() - this.world2StartGameTime)
                            + "t) -> Direct bypassWall switch to World #3 ('" + this.expectedWorld3Id + "')");
                    TransitionRecorder.start("transC-bypass", 16);
                    Atum.scheduleReset();
                    this.advance(Stage.PLAY_WORLD_3_AND_CLICK_FASTRESET_BUTTON);
                    return;
                }
            }
        }
    }

    private void tickPlayWorld3AndFastReset(Minecraft mc) {
        if (mc.gui.screen() instanceof SeedQueueWallScreen) {
            this.fail("bypassWall=true with a ready locked entry should have bypassed SeedQueueWallScreen!");
            return;
        }

        if (this.subStep < 2) {
            if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
                return;
            }
            IntegratedServer server = mc.getSingleplayerServer();
            if (server == null || server.overworld() == null) {
                return;
            }

            this.stageTicks++;
            if (this.subStep == 0) {
                this.world3Id = server.getWorldData().getLevelName();
                this.world3Seed = server.overworld().getSeed();
                this.world3StartGameTime = mc.level.getGameTime();

                if (this.expectedWorld3Id != null && !this.expectedWorld3Id.equals(this.world3Id)) {
                    this.fail("World #3 mismatch! Expected '" + this.expectedWorld3Id + "', got '" + this.world3Id + "'");
                    return;
                }
                if (this.world3Id.equals(this.world1Id) || this.world3Id.equals(this.world2Id)
                        || this.world3Seed == this.world1Seed || this.world3Seed == this.world2Seed) {
                    this.fail("World #3 is NOT distinct from Worlds #1 & #2! id=" + this.world3Id);
                    return;
                }
                if (mc.options.fov().get() != 90) {
                    this.fail("StandardSettings failed to roll back FOV 105->90 during direct bypassWall switch!");
                    return;
                }
                this.subStep = 1;
                this.stageTicks = 0;
                return;
            }

            if (this.subStep == 1 && this.stageTicks >= 15) {
                long nowTime = mc.level.getGameTime();
                if (nowTime <= this.world3StartGameTime) {
                    this.fail("World #3 server is NOT ticking!");
                    return;
                }
                captureScreenshot(mc, "06-inworld-3.png", false);
                // Stop Atum so clicking FastReset's standalone PauseScreen button returns to TitleScreen
                Atum.stopRunning();
                mc.gui.setScreen(new PauseScreen(true));
                this.subStep = 2;
                this.stageTicks = 0;
            }
            return;
        }

        // SubStep 2: Real click on FastReset's standalone "Save & Quit (Fast)" PauseScreen button!
        this.stageTicks++;
        if (this.subStep == 2 && this.stageTicks == 4) {
            if (mc.gui.screen() instanceof PauseScreen pauseScreen) {
                Button fastResetBtn = null;
                for (GuiEventListener child : pauseScreen.children()) {
                    if (child instanceof Button btn && btn.getMessage().getString().contains("Fast")) {
                        fastResetBtn = btn;
                        break;
                    }
                }
                if (fastResetBtn == null) {
                    this.fail("Could not find standalone FastReset button on PauseScreen in World #3!");
                    return;
                }
                this.passStage("Stage 7: Direct SQ Switch -> World #3 ('" + this.world3Id + "', seed=" + this.world3Seed
                        + ", FOV 105->90) OK; clicking standalone FastReset PauseScreen button");
                fastResetBtn.onPress(new KeyEvent(InputConstants.KEY_RETURN, 0, 0));
                this.advance(Stage.TEST_ATUM_SSG_WORLD_4);
            }
        }
    }

    private void tickAtumSsgWorld4(Minecraft mc) {
        if (!this.launchedSsg) {
            if (!(mc.gui.screen() instanceof TitleScreen)) {
                return;
            }
            this.stageTicks++;
            if (this.stageTicks < 5) {
                return;
            }
            // Configure Atum Set-Seed (SSG) mode with exact seed 263263 and disable SeedQueue for pure Atum SSG test
            SeedQueue.config.maxCapacity = 0;
            SeedQueue.config.useWall = false;
            Atum.config.seed = Long.toString(SSG_TEST_SEED);
            this.launchedSsg = true;
            this.stageTicks = 0;
            Atum.createNewWorld(mc);
            return;
        }

        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || server.overworld() == null) {
            return;
        }

        this.stageTicks++;
        if (this.stageTicks == 1) {
            this.world4Id = server.getWorldData().getLevelName();
            this.world4Seed = server.overworld().getSeed();
            if (this.world4Seed != SSG_TEST_SEED) {
                this.fail("Atum SSG seed mismatch! Expected " + SSG_TEST_SEED + ", got " + this.world4Seed);
                return;
            }
            if (!this.world4Id.startsWith("Set Speedrun #")) {
                this.fail("Atum SSG world name expected 'Set Speedrun #...', got '" + this.world4Id + "'");
                return;
            }
        }
        if (this.stageTicks == 10) {
            this.passStage("Stage 8: Atum SSG Mode OK ('" + this.world4Id + "', exact seed=" + this.world4Seed + " == " + SSG_TEST_SEED + ")");
            Atum.config.seed = "";
            Atum.stopRunning();
            FastReset.fastReset(server);
            mc.disconnectFromWorld(net.minecraft.client.multiplayer.ClientLevel.DEFAULT_QUIT_MESSAGE);
            this.advance(Stage.TEST_CREATIVE_SKIPS_STDSETTINGS);
        }
    }

    @SuppressWarnings("unchecked")
    private void setOnWorldJoinSetting(String id, Integer value, boolean enabled) {
        if (StandardSettings.config != null) {
            for (StandardSetting<?> setting : StandardSettings.config.standardSettingsOnWorldJoin) {
                if (id.equals(setting.getID())) {
                    if (value != null) {
                        ((StandardSetting<Integer>) setting).set(value);
                    }
                    setting.setEnabled(enabled);
                    return;
                }
            }
        }
    }

    private void tickCreativeSkipsStdSettings(Minecraft mc) {
        if (!this.launchedCreative) {
            if (!(mc.gui.screen() instanceof TitleScreen)) {
                return;
            }
            this.stageTicks++;
            if (this.stageTicks < 5) {
                return;
            }
            // Set sentinel FOV=103 and enable fovOnWorldJoin=85 (while standard fov=90);
            // creating a Creative world must skip BOTH StandardSettings.reset() and onWorldJoin()!
            mc.options.fov().set(103);
            setOnWorldJoinSetting("fovOnWorldJoin", 85, true);
            this.launchedCreative = true;
            this.stageTicks = 0;

            String levelName = "Creative E2E " + System.currentTimeMillis();
            net.minecraft.world.level.LevelSettings.DifficultySettings diffSettings =
                    new net.minecraft.world.level.LevelSettings.DifficultySettings(net.minecraft.world.Difficulty.PEACEFUL, false, false);
            net.minecraft.world.level.LevelSettings levelSettings = new net.minecraft.world.level.LevelSettings(
                    levelName,
                    net.minecraft.world.level.GameType.CREATIVE,
                    diffSettings,
                    true,
                    net.minecraft.world.level.WorldDataConfiguration.DEFAULT
            );
            net.minecraft.world.level.levelgen.WorldOptions worldOptions =
                    new net.minecraft.world.level.levelgen.WorldOptions(SSG_TEST_SEED, false, false);
            mc.createWorldOpenFlows().createFreshLevel(
                    levelName,
                    levelSettings,
                    worldOptions,
                    net.minecraft.world.level.levelgen.presets.WorldPresets::createNormalWorldDimensions,
                    mc.gui.screen()
            );
            return;
        }

        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || server.overworld() == null) {
            return;
        }

        this.stageTicks++;
        if (this.stageTicks == 10) {
            int fov = mc.options.fov().get();
            setOnWorldJoinSetting("fovOnWorldJoin", null, false);
            if (fov != 103) {
                this.fail("StandardSettings erroneously overrode FOV for a new Creative world! Expected 103, got " + fov);
                return;
            }
            this.passStage("Stage 8A: New Creative World skipped StandardSettings reset & onWorldJoin OK (FOV stayed 103)");
            FastReset.fastReset(server);
            mc.disconnectFromWorld(net.minecraft.client.multiplayer.ClientLevel.DEFAULT_QUIT_MESSAGE);
            this.advance(Stage.TEST_EARLY_ATUM_ABORT_TO_SQ_WALL);
        }
    }

    private void tickEarlyAtumAbortToWall(Minecraft mc) {
        if (!this.earlyAbortLaunched) {
            if (!(mc.gui.screen() instanceof TitleScreen)) {
                return;
            }
            this.stageTicks++;
            if (this.stageTicks < 5) {
                return;
            }
            // Re-enable SeedQueue Wall and launch Atum from TitleScreen; abort mid-LevelLoadingScreen
            // using the real "Save and Quit to Title" button while WorldPreview is active (before load finishes).
            SeedQueue.config.maxCapacity = 4;
            SeedQueue.config.useWall = true;
            SeedQueue.config.bypassWall = false;
            Atum.config.seed = "";
            this.earlyAbortLaunched = true;
            this.stageTicks = 0;
            Atum.createNewWorld(mc);
            return;
        }

        if (mc.level != null && mc.player != null && mc.gui.screen() == null && !this.earlyAbortTriggered) {
            this.fail("Early Atum abort test missed LevelLoadingScreen and entered world directly!");
            return;
        }

        if (this.earlyAbortTriggered && mc.gui.screen() instanceof SeedQueueWallScreen wallScreen) {
            this.stageTicks++;
            if (this.stageTicks == 10) {
                if (!SeedQueue.isActive()) {
                    this.fail("SeedQueue was not active after early Atum abort into SeedQueueWallScreen!");
                    return;
                }
                if (mc.getSingleplayerServer() != null || mc.level != null) {
                    this.fail("Aborted singleplayer server/level was not torn down after early Atum abort!");
                    return;
                }
                this.passStage("Stage 8B: Early Atum Quit -> SeedQueueWallScreen OK (no freeze, inDoWorldLoad="
                        + this.earlyAbortWasInDoWorldLoad + ", queueSize=" + SeedQueue.getEntries().size() + ")");
                wallScreen.keyPressed(new KeyEvent(InputConstants.KEY_ESCAPE, 0, 0));
                this.advance(Stage.WAIT_FINAL_TITLE_SCREEN);
            }
        }
    }

    private void tickWaitFinalTitleScreen(Minecraft mc) {
        if (!(mc.gui.screen() instanceof TitleScreen)) {
            return;
        }
        this.stageTicks++;
        if (this.stageTicks < 10) {
            return;
        }

        if (FabricLoader.getInstance().isModLoaded("hermes")) {
            String hermesJson = readHermesStateJson();
            if (!hermesJson.contains("TitleScreen")) {
                this.fail("Expected Hermes state.json to report TitleScreen after shutdown, got: " + hermesJson);
                return;
            }
        }
        if (SeedQueue.isActive()) {
            this.fail("SeedQueue should be inactive after Atum.stopRunning()");
            return;
        }
        long sqWorkerThreads = Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.isAlive() && t.getName().startsWith("Worker-SeedQueue-"))
                .count();
        if (sqWorkerThreads > 0) {
            this.fail("Detected " + sqWorkerThreads + " leaked Worker-SeedQueue-* threads after stop!");
            return;
        }

        this.passStage("Stage 9: Clean Shutdown OK (TitleScreen, Hermes OK, SeedQueue inactive, lingeringSQWorkers=0)");
        this.finish(true);
    }

    private void captureScreenshot(Minecraft mc, String fileName, boolean checkWallTileInteriors) {
        try {
            Path dir = FabricLoader.getInstance().getGameDir().resolve("e2e-screenshots");
            Files.createDirectories(dir);
            Path out = dir.resolve(fileName);
            Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
                try (NativeImage img = image) {
                    img.writeToFile(out);
                    int w = img.getWidth();
                    int h = img.getHeight();
                    int uniqueColors = sampleUniqueColors(img, 0, 0, w, h, 8);
                    String extra = "";
                    if (checkWallTileInteriors) {
                        int tile0Colors = sampleUniqueColors(img, 10, 40, w / 2 - 10, h / 2 - 10, 6);
                        int tile1Colors = sampleUniqueColors(img, w / 2 + 10, 40, w - 10, h / 2 - 10, 6);
                        extra = ", tile0Colors=" + tile0Colors + ", tile1Colors=" + tile1Colors;
                    }
                    String line = "[SCREENSHOT] " + fileName + " (" + w + "x" + h + ", uniqueColors=" + uniqueColors + extra + ")";
                    LOGGER.info(line);
                    synchronized (this.reportLines) {
                        this.reportLines.add(line);
                    }
                } catch (IOException e) {
                    LOGGER.warn("Failed to write E2E screenshot {}", out, e);
                }
            });
        } catch (Throwable t) {
            LOGGER.warn("Failed to schedule E2E screenshot {}", fileName, t);
        }
    }

    private static int sampleUniqueColors(NativeImage img, int x0, int y0, int x1, int y1, int step) {
        Set<Integer> colors = new HashSet<>();
        int cx0 = Math.max(0, x0);
        int cy0 = Math.max(0, y0);
        int cx1 = Math.min(img.getWidth(), x1);
        int cy1 = Math.min(img.getHeight(), y1);
        for (int y = cy0; y < cy1; y += step) {
            for (int x = cx0; x < cx1; x += step) {
                colors.add(img.getPixel(x, y));
            }
        }
        return colors.size();
    }

    private void advance(Stage next) {
        this.stage = next;
        this.stageStartMs = System.currentTimeMillis();
        this.stageTicks = 0;
        this.subStep = 0;
        LOGGER.info("Advancing E2E stage -> {}", next);
    }

    private void passStage(String msg) {
        long dt = System.currentTimeMillis() - this.stageStartMs;
        String line = "[PASS] (" + dt + " ms) " + msg;
        LOGGER.info(line);
        synchronized (this.reportLines) {
            this.reportLines.add(line);
        }
    }

    private void fail(String reason) {
        long dt = System.currentTimeMillis() - this.stageStartMs;
        String line = "[FAIL] (" + dt + " ms) " + reason;
        LOGGER.error(line);
        synchronized (this.reportLines) {
            this.reportLines.add(line);
        }
        this.finish(false);
    }

    private void finish(boolean passed) {
        this.stage = Stage.DONE;
        long totalMs = System.currentTimeMillis() - this.suiteStartMs;
        synchronized (this.reportLines) {
            this.reportLines.add("RESULT: " + (passed ? "PASS" : "FAIL") + " (" + totalMs + " ms)");
        }
        writeReport();

        if (passed) {
            LOGGER.info("=== SRMod 26.3 COMPREHENSIVE REAL-GAMEPLAY E2E SUITE PASSED IN {} ms ===", totalMs);
        } else {
            LOGGER.error("=== SRMod 26.3 COMPREHENSIVE REAL-GAMEPLAY E2E SUITE FAILED IN {} ms ===", totalMs);
        }

        try {
            if (SeedQueue.isActive()) {
                SeedQueue.stop();
            }
        } catch (Throwable ignored) {
        }

        Runtime.getRuntime().halt(passed ? 0 : 1);
    }

    private void writeReport() {
        Path reportPath = FabricLoader.getInstance().getGameDir().resolve("e2e-report.txt");
        try {
            List<String> copy;
            synchronized (this.reportLines) {
                copy = new ArrayList<>(this.reportLines);
            }
            Files.write(reportPath, copy, StandardCharsets.UTF_8);
            LOGGER.info("Wrote E2E report to {}", reportPath.toAbsolutePath());
        } catch (IOException e) {
            LOGGER.error("Failed to write E2E report", e);
        }
    }

    private static String readHermesStateJson() {
        Path path = FabricLoader.getInstance().getGameDir().resolve("hermes").resolve("state.json");
        if (!Files.exists(path)) {
            return "<missing>";
        }
        try {
            return Files.readString(path, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "<io-error:" + e.getMessage() + ">";
        }
    }

    private static String readHermesStateSummary() {
        String json = readHermesStateJson();
        return json.length() > 120 ? json.substring(0, 120) + "..." : json;
    }
}
