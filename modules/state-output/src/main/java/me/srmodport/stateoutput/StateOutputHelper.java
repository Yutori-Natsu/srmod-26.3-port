package me.srmodport.stateoutput;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Standard MCSR StateOutput writer for Minecraft 26.3.
 * Writes state strings (waiting, wall, generating,<p>, previewing,<p>, inworld,*) to wpstateout.txt.
 */
public final class StateOutputHelper {
    private static final Logger LOGGER = LoggerFactory.getLogger("StateOutput");
    private static final Path STATE_FILE = FabricLoader.getInstance().getGameDir().resolve("wpstateout.txt");
    private static final Object WRITE_LOCK = new Object();

    private static volatile String lastState = "";
    private static volatile boolean previewingOverride = false;

    private StateOutputHelper() {
    }

    public static void outputState(String state) {
        if (state == null || Objects.equals(lastState, state)) {
            return;
        }
        synchronized (WRITE_LOCK) {
            if (Objects.equals(lastState, state)) {
                return;
            }
            lastState = state;
            try {
                Files.writeString(
                        STATE_FILE,
                        state,
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE
                );
            } catch (IOException e) {
                LOGGER.warn("Failed to write state '{}' to {}", state, STATE_FILE, e);
            }
        }
    }

    public static void setPreviewingOverride(boolean previewing) {
        previewingOverride = previewing;
    }

    public static boolean isPreviewingOverride() {
        return previewingOverride;
    }

    public static void updateLastGenerationProgress(int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        outputState((previewingOverride ? "previewing," : "generating,") + clamped);
    }

    public static String getLastState() {
        return lastState;
    }
}
