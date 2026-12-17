package me.srmodport.e2e;

import me.srmodport.atum.Atum;
import me.srmodport.fastreset.FastReset;
import me.srmodport.seedqueue.SeedQueue;
import me.srmodport.seedqueue.SeedQueueEntry;
import me.srmodport.seedqueue.gui.SeedQueueWallScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

import java.util.List;

/**
 * Isolated helper touching {@code me.srmodport.*} classes ONLY when SeedQueue is present at runtime.
 */
final class ModdedParityBridge {
    private static boolean enteredFromWall;

    private ModdedParityBridge() {
    }

    static void launchSeedWithQueue(Minecraft mc, long seed) {
        enteredFromWall = false;
        Atum.config.seed = Long.toString(seed);
        Atum.config.generateStructures = true;
        Atum.config.bonusChest = false;
        Atum.config.hardcore = false;

        SeedQueue.config.maxCapacity = 4;
        SeedQueue.config.maxConcurrently = 3;
        SeedQueue.config.maxConcurrentlyOnWall = 3;
        SeedQueue.config.pregenChunkRadius = 1;
        SeedQueue.config.useWall = true;
        SeedQueue.config.bypassWall = false;
        SeedQueue.config.wallRows = 2;
        SeedQueue.config.wallColumns = 2;

        // Start SeedQueue directly on the Wall so 3 concurrent servers generate simultaneously,
        // exercising SharedDensityBufferPools, StructureTemplate sharing, ClimateRTree, and LazyStronghold!
        SeedQueue.start();
        mc.gui.setScreen(new SeedQueueWallScreen());
    }

    static void tickWallAndEnterReady(Minecraft mc, long expectedSeed) {
        if (enteredFromWall) {
            return;
        }
        List<SeedQueueEntry> entries = SeedQueue.getEntries();
        // Wait until at least 2 queued servers are ready (proving concurrent generation ran)
        int readyCount = 0;
        SeedQueueEntry candidate = null;
        for (SeedQueueEntry e : entries) {
            if (e.isReady() && !e.isDiscarded()) {
                readyCount++;
                if (candidate == null && e.getServer().overworld().getSeed() == expectedSeed) {
                    candidate = e;
                }
            }
        }
        if (readyCount >= 2 && candidate != null) {
            enteredFromWall = true;
            SeedQueue.playEntry(candidate);
        }
    }

    static void disconnectAndStopQueue(Minecraft mc) {
        Atum.stopRunning();
        if (mc.getSingleplayerServer() != null) {
            FastReset.fastReset(mc.getSingleplayerServer());
        }
        mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        SeedQueue.stop();
    }

    static boolean isCleanlyStopped() {
        return !SeedQueue.isActive() && SeedQueue.getEntries().isEmpty();
    }
}
