package me.srmodport.atum;

import com.mojang.blaze3d.platform.InputConstants;
import me.srmodport.fastreset.FastReset;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Atum implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("Atum");
    public static final boolean FAST_RESET_LOADED = FabricLoader.getInstance().isModLoaded("fast_reset");

    public static AtumConfig config = new AtumConfig();
    public static final AttemptTracker attemptTracker = new AttemptTracker();

    public static KeyMapping resetKey;
    private static volatile boolean running = false;
    private static volatile boolean resetScheduled = false;

    @Override
    public void onInitializeClient() {
        config.load();

        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("atum", "atum"));
        resetKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.atum.reset",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_F6,
                category
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (resetKey.consumeClick()) {
                scheduleReset();
            }
            if (shouldReset(client)) {
                executeReset(client);
            }
        });
    }

    public static boolean isRunning() {
        return running;
    }

    public static void stopRunning() {
        running = false;
        resetScheduled = false;
    }

    public static void scheduleReset() {
        resetScheduled = true;
    }

    public static boolean isResetScheduled() {
        return resetScheduled;
    }

    public static boolean isBlocking(Minecraft client) {
        if (client.gui.overlay() != null) {
            return true;
        }
        return client.getSingleplayerServer() != null && client.level == null;
    }

    public static boolean shouldReset(Minecraft client) {
        return resetScheduled && !isBlocking(client);
    }

    public static void executeReset(Minecraft client) {
        resetScheduled = false;
        running = true;

        if (client.level != null) {
            if (FAST_RESET_LOADED) {
                FastReset.fastReset(client.getSingleplayerServer());
            }
            client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            return;
        }

        createNewWorld(client);
    }

    /**
     * Entry point hooked by SeedQueue (in Phase 3) to open the Wall Screen or pop a queued entry.
     */
    public static void createNewWorld(Minecraft client) {
        running = true;
        resetScheduled = false;
        CreateWorldScreen.openFresh(client, () -> {
            stopRunning();
            client.gui.setScreen(new TitleScreen());
        });
    }
}
