package me.srmodport.worldpreview;

import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

import java.lang.reflect.Method;
import java.util.function.BiConsumer;

/**
 * Optional, reflection-safe integration with Hermes (modern successor to StateOutput on 26.2+)
 * and optional fallback bridge to legacy {@code state-output} if installed.
 */
public final class WorldPreviewHermesCompat {
    private static final boolean HAS_HERMES = FabricLoader.getInstance().isModLoaded("hermes");
    private static final boolean HAS_LEGACY_STATE_OUTPUT = FabricLoader.getInstance().isModLoaded("state-output");

    private static boolean initialized;
    private static boolean lastPreviewing;
    private static Method hermesInstanceStateUpdate;
    private static Method legacySetPreviewing;

    private WorldPreviewHermesCompat() {
    }

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        if (HAS_HERMES) {
            try {
                Class<?> apiClass = Class.forName("me.duncanruns.hermes.api.HermesModAPI");
                Method register = apiClass.getMethod("registerClientStateUpdater", BiConsumer.class);
                BiConsumer<JsonObject, Minecraft> updater = (json, mc) -> {
                    JsonObject wp = new JsonObject();
                    wp.addProperty("previewing", WorldPreview.inPreview());
                    json.add("worldpreview", wp);
                };
                register.invoke(null, updater);

                Class<?> stateClass = Class.forName("me.duncanruns.hermes.instancestate.InstanceState");
                hermesInstanceStateUpdate = stateClass.getMethod("update", Minecraft.class);
                WorldPreview.LOGGER.info("Registered WorldPreview client state updater with Hermes");
            } catch (Throwable t) {
                WorldPreview.LOGGER.warn("Failed to bind Hermes API for WorldPreview", t);
            }
        }

        if (HAS_LEGACY_STATE_OUTPUT) {
            try {
                Class<?> helperClass = Class.forName("me.srmodport.stateoutput.StateOutputHelper");
                legacySetPreviewing = helperClass.getMethod("setPreviewingOverride", boolean.class);
            } catch (Throwable t) {
                WorldPreview.LOGGER.debug("Failed to bind optional legacy StateOutputHelper", t);
            }
        }
    }

    public static void notifyPreviewStateChanged(boolean previewing) {
        if (legacySetPreviewing != null) {
            try {
                legacySetPreviewing.invoke(null, previewing);
            } catch (Throwable ignored) {
            }
        }
        if (previewing != lastPreviewing) {
            lastPreviewing = previewing;
            if (hermesInstanceStateUpdate != null) {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.isSameThread()) {
                    try {
                        hermesInstanceStateUpdate.invoke(null, mc);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }
}
