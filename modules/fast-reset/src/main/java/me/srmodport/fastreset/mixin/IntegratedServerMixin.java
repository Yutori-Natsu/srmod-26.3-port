package me.srmodport.fastreset.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.srmodport.fastreset.FastReset;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.LockSupport;

/**
 * Prevents render-thread deadlocks in IntegratedServer#halt(boolean):
 * 1) When FastReset stops the integrated server faster than client-side disconnect hooks (e.g. SpeedRunIGT).
 * 2) When discarding a background SeedQueue server that is still in prepareLevels() (!isReady())
 *    or paused, where executeBlocking() would wait forever on a server thread that is not ticking.
 */
@Mixin(IntegratedServer.class)
public abstract class IntegratedServerMixin {

    @WrapOperation(
            method = "halt",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/server/IntegratedServer;executeBlocking(Ljava/lang/Runnable;)V"
            )
    )
    private void fastReset$guardHaltExecuteBlocking(IntegratedServer server, Runnable runnable, Operation<Void> original) {
        if (server.isSameThread()) {
            original.call(server, runnable);
            return;
        }
        if (!FastReset.shouldSave(server)
                || !server.isReady()
                || !server.isRunning()
                || !server.getRunningThread().isAlive()) {
            return;
        }
        CompletableFuture<Void> future = server.submit(runnable);
        while (!future.isDone()) {
            if (!FastReset.shouldSave(server)
                    || !server.isRunning()
                    || !server.getRunningThread().isAlive()) {
                return;
            }
            LockSupport.parkNanos(1_000_000L);
        }
    }
}
