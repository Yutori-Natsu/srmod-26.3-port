package me.srmodport.seedqueue;

import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Optional, reflection-safe integration with Hermes (matching official SeedQueue's
 * {@code seedqueue_create}/{@code seedqueue_lock}/{@code seedqueue_discard} WorldLog events
 * plus {@code hermes/state.json} Wall/queue status) and optional fallback for legacy {@code state-output}.
 */
public final class HermesCompat {
    private static final boolean HAS_HERMES = FabricLoader.getInstance().isModLoaded("hermes");
    private static final boolean HAS_LEGACY_STATE_OUTPUT = FabricLoader.getInstance().isModLoaded("state-output");

    private static volatile boolean initialized;
    private static Method hermesGetSavePath;
    private static Method hermesWriteToWorldLog;
    private static Method hermesInstanceStateUpdate;
    private static Method legacyOutputState;

    private HermesCompat() {
    }

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        if (HAS_HERMES) {
            try {
                Class<?> apiClass = Class.forName("me.duncanruns.hermes.api.HermesModAPI");
                hermesGetSavePath = apiClass.getMethod("getSavePath", MinecraftServer.class);
                hermesWriteToWorldLog = apiClass.getMethod("writeToWorldLog", Path.class, String.class, long.class);
                Method register = apiClass.getMethod("registerClientStateUpdater", BiConsumer.class);

                BiConsumer<JsonObject, Minecraft> updater = (json, mc) -> {
                    boolean active = SeedQueue.isActive();
                    boolean onWall = SeedQueue.isOnWall();
                    if (!active && !onWall) {
                        return;
                    }
                    List<SeedQueueEntry> entries = SeedQueue.getEntries();
                    int ready = 0;
                    int locked = 0;
                    for (SeedQueueEntry entry : entries) {
                        if (entry.isReady()) {
                            ready++;
                        }
                        if (entry.isLocked()) {
                            locked++;
                        }
                    }
                    JsonObject sq = new JsonObject();
                    sq.addProperty("active", active);
                    sq.addProperty("on_wall", onWall);
                    sq.addProperty("queue_size", entries.size());
                    sq.addProperty("ready_count", ready);
                    sq.addProperty("locked_count", locked);
                    json.add("seedqueue", sq);
                };
                register.invoke(null, updater);

                Class<?> stateClass = Class.forName("me.duncanruns.hermes.instancestate.InstanceState");
                hermesInstanceStateUpdate = stateClass.getMethod("update", Minecraft.class);
                SeedQueue.LOGGER.info("Registered SeedQueue WorldLog & state updater with Hermes");
            } catch (Throwable t) {
                SeedQueue.LOGGER.warn("Failed to bind Hermes API for SeedQueue", t);
            }
        }

        if (HAS_LEGACY_STATE_OUTPUT) {
            try {
                Class<?> helperClass = Class.forName("me.srmodport.stateoutput.StateOutputHelper");
                legacyOutputState = helperClass.getMethod("outputState", String.class);
            } catch (Throwable t) {
                SeedQueue.LOGGER.debug("Failed to bind optional legacy StateOutputHelper", t);
            }
        }
    }

    public static void writeToWorldLog(MinecraftServer server, String type, long time) {
        if (!HAS_HERMES || server == null) {
            return;
        }
        Method getSave = hermesGetSavePath;
        Method writeLog = hermesWriteToWorldLog;
        if (getSave == null || writeLog == null) {
            return;
        }
        try {
            Object path = getSave.invoke(null, server);
            if (path instanceof Path savePath) {
                writeLog.invoke(null, savePath, type, time);
            }
        } catch (Throwable t) {
            SeedQueue.LOGGER.debug("Hermes writeToWorldLog({}) skipped", type, t);
        }
    }

    public static void notifyWallOpened() {
        if (legacyOutputState != null) {
            try {
                legacyOutputState.invoke(null, "wall");
            } catch (Throwable ignored) {
            }
        }
        updateHermesClientState();
    }

    public static void updateHermesClientState() {
        Method update = hermesInstanceStateUpdate;
        if (update == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.isSameThread()) {
            try {
                update.invoke(null, mc);
            } catch (Throwable ignored) {
            }
        }
    }
}
