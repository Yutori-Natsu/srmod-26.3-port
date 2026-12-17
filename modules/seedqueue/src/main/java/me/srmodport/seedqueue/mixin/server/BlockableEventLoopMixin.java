package me.srmodport.seedqueue.mixin.server;

import me.srmodport.seedqueue.SQMinecraftServer;
import me.srmodport.seedqueue.SeedQueue;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.locks.LockSupport;

/**
 * Eliminates the {@code Thread.yield()} + 100us spin-wait storm on background SeedQueue
 * {@code ServerChunkCache$MainThreadExecutor} and queued {@code MinecraftServer} event loops.
 * Because {@link BlockableEventLoop#schedule} immediately invokes {@link LockSupport#unpark}
 * whenever a task arrives, parking for 1ms without {@code Thread.yield()} incurs zero wakeup
 * latency while freeing ~4-5% total CPU and heavy Windows kernel context-switch overhead.
 */
@Mixin(BlockableEventLoop.class)
public abstract class BlockableEventLoopMixin {

    @Shadow
    @Final
    private String name;

    @Inject(method = "waitForTasks", at = @At("HEAD"), cancellable = true)
    private void seedQueue$avoidYieldSpinOnServerLoops(CallbackInfo ci) {
        if (!SeedQueue.isActive()) {
            return;
        }
        if ((Object) this instanceof SQMinecraftServer sqServer && sqServer.seedQueue$inQueue()) {
            LockSupport.parkNanos("waiting for tasks", 1_000_000L);
            ci.cancel();
            return;
        }
        if (this.name.startsWith("Chunk source main thread executor")) {
            LockSupport.parkNanos("waiting for tasks", 1_000_000L);
            ci.cancel();
        }
    }
}
