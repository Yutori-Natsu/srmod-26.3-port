package me.srmodport.seedqueue;

import java.util.Optional;
import java.util.concurrent.Executor;

public interface SQMinecraftServer {
    Optional<SeedQueueEntry> seedQueue$getEntry();

    void seedQueue$setEntry(SeedQueueEntry entry);

    boolean seedQueue$inQueue();

    boolean seedQueue$shouldPause();

    void seedQueue$tryPausingServer();

    boolean seedQueue$isPaused();

    boolean seedQueue$isScheduledToPause();

    void seedQueue$schedulePause();

    void seedQueue$unpause();

    boolean seedQueue$isDiscarded();

    void seedQueue$setExecutor(Executor executor);

    void seedQueue$resetExecutor();
}
