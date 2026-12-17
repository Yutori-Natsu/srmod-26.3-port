package me.srmodport.seedqueue;

import net.minecraft.util.Util;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Wraps MinecraftServer's background worker executor so queued servers run on isolated
 * Background / Wall ForkJoinPools with configurable parallelism and thread priority.
 */
public final class SeedQueueExecutorWrapper implements Executor {
    public static final Executor SEEDQUEUE_EXECUTOR = command -> getSeedQueueExecutor().execute(command);

    private static ExecutorService backgroundExecutor;
    private static ExecutorService wallExecutor;

    private final Executor originalExecutor;
    private volatile Executor activeExecutor;

    public SeedQueueExecutorWrapper(Executor originalExecutor) {
        this.originalExecutor = originalExecutor;
        this.activeExecutor = originalExecutor;
    }

    @Override
    public void execute(@NotNull Runnable command) {
        this.activeExecutor.execute(command);
    }

    public void setExecutor(Executor executor) {
        this.activeExecutor = executor;
    }

    public void resetExecutor() {
        this.activeExecutor = this.originalExecutor;
    }

    private static Executor getSeedQueueExecutor() {
        if (!SeedQueue.isActive()) {
            return Util.backgroundExecutor();
        }
        if (SeedQueue.isOnWall() || SeedQueue.config.maxConcurrently == 0) {
            return getOrCreateWallExecutor();
        }
        return getOrCreateBackgroundExecutor();
    }

    private static synchronized Executor getOrCreateBackgroundExecutor() {
        if (backgroundExecutor == null || backgroundExecutor.isShutdown()) {
            backgroundExecutor = createPool(
                    "SeedQueue-BG",
                    SeedQueue.config.getBackgroundExecutorThreads(),
                    SeedQueue.config.backgroundExecutorThreadPriority
            );
        }
        return backgroundExecutor;
    }

    private static synchronized Executor getOrCreateWallExecutor() {
        if (wallExecutor == null || wallExecutor.isShutdown()) {
            wallExecutor = createPool(
                    "SeedQueue-Wall",
                    SeedQueue.config.getWallExecutorThreads(),
                    SeedQueue.config.wallExecutorThreadPriority
            );
        }
        return wallExecutor;
    }

    private static ExecutorService createPool(String name, int threads, int priority) {
        AtomicInteger counter = new AtomicInteger(1);
        return new ForkJoinPool(
                threads,
                pool -> {
                    ForkJoinWorkerThread thread = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
                    thread.setName("Worker-" + name + "-" + counter.getAndIncrement());
                    thread.setPriority(Math.max(Thread.MIN_PRIORITY, Math.min(Thread.MAX_PRIORITY, priority)));
                    return thread;
                },
                (thread, throwable) -> SeedQueue.LOGGER.error("Uncaught exception in {}", thread.getName(), throwable),
                true
        );
    }

    public static synchronized void shutdownExecutors() {
        shutdownPool(backgroundExecutor);
        backgroundExecutor = null;
        shutdownPool(wallExecutor);
        wallExecutor = null;
    }

    private static void shutdownPool(ExecutorService pool) {
        if (pool == null) {
            return;
        }
        pool.shutdownNow();
        try {
            pool.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
