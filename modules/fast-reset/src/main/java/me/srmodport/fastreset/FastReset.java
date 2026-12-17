package me.srmodport.fastreset;

import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

/**
 * Public API for FastReset on Minecraft 26.3.
 * Used by Atum, WorldPreview, SeedQueue, and the Pause Screen button to discard worlds without saving.
 */
public final class FastReset {
    public static FastResetConfig config = new FastResetConfig();

    private FastReset() {
    }

    public static void fastReset(@Nullable MinecraftServer server) {
        if (config != null && config.alwaysSaveAfter) {
            return;
        }
        if (server instanceof FastResetServer fastResetServer) {
            fastResetServer.fastReset$markFastReset();
        }
    }

    public static boolean shouldSave(@Nullable MinecraftServer server) {
        if (server instanceof FastResetServer fastResetServer) {
            return !fastResetServer.fastReset$isFastReset();
        }
        return true;
    }
}
