package me.srmodport.seedqueue;

import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Global cross-server pool of {@link DensityBufferPool} instances and per-thread scope
 * for chunk-scoped {@link DensityBuffer} allocations in {@code MaterialSystem#buildSurface}
 * and {@code ChunkGenerator#doCreateBiomes}.
 *
 * <p>Because {@link DensityBufferPool} stores only raw reusable {@code float[]} scratch arrays
 * with zero world or seed state, sharing warm pools across resets preserves bit-for-bit identical
 * worldgen while eliminating ~20+ GB / 30s of transient allocation churn and GC pause pressure.</p>
 */
public final class SharedDensityBufferPools {
    private static final int MAX_SHARED_POOLS = 64;
    private static final int POOL_MAX_AGE = 64;
    private static final int GC_RELEASE_STRIDE = 16;

    private static final ConcurrentLinkedDeque<DensityBufferPool> SHARED_POOLS = new ConcurrentLinkedDeque<>();
    private static final AtomicInteger SHARED_COUNT = new AtomicInteger(0);
    private static final AtomicInteger RELEASE_COUNTER = new AtomicInteger(0);

    private static final ThreadLocal<MaterialScope> ACTIVE_SCOPE = new ThreadLocal<>();

    private SharedDensityBufferPools() {
    }

    public static DensityBufferPool acquire() {
        DensityBufferPool pool = SHARED_POOLS.pollFirst();
        if (pool != null) {
            SHARED_COUNT.decrementAndGet();
            return pool;
        }
        return new DensityBufferPool(POOL_MAX_AGE);
    }

    public static void release(@Nullable DensityBufferPool pool) {
        if (pool == null) {
            return;
        }
        // Throttle eviction so NoiseChunk, MaterialSystem, and doCreateBiomes can interleave on the
        // shared pools without prematurely evicting each other's warm buffer sizes.
        if ((RELEASE_COUNTER.incrementAndGet() & (GC_RELEASE_STRIDE - 1)) == 0) {
            pool.garbageCollect();
            if (pool.isEmpty()) {
                return;
            }
        }
        if (SHARED_COUNT.incrementAndGet() <= MAX_SHARED_POOLS) {
            SHARED_POOLS.addFirst(pool);
        } else {
            SHARED_COUNT.decrementAndGet();
        }
    }

    public static MaterialScope pushMaterialScope(RandomState randomState) {
        MaterialScope prev = ACTIVE_SCOPE.get();
        MaterialScope scope = new MaterialScope(randomState, randomState.acquireDensityBufferPool(), prev);
        ACTIVE_SCOPE.set(scope);
        return scope;
    }

    @Nullable
    public static DensityBuffer tryAcquireForMaterial(int size) {
        MaterialScope scope = ACTIVE_SCOPE.get();
        if (scope == null) {
            return null;
        }
        ScopedDensityBuffer buf = scope.pool.acquire(size);
        scope.acquired.add(buf);
        return buf;
    }

    public static final class MaterialScope implements AutoCloseable {
        private final RandomState randomState;
        private final DensityBufferPool pool;
        @Nullable
        private final MaterialScope previous;
        private final List<ScopedDensityBuffer> acquired = new ArrayList<>(6);

        MaterialScope(RandomState randomState, DensityBufferPool pool, @Nullable MaterialScope previous) {
            this.randomState = randomState;
            this.pool = pool;
            this.previous = previous;
        }

        @Override
        public void close() {
            try {
                for (int i = this.acquired.size() - 1; i >= 0; i--) {
                    this.acquired.get(i).close();
                }
                this.acquired.clear();
                this.randomState.releaseDensityBufferPool(this.pool);
            } finally {
                if (this.previous != null) {
                    ACTIVE_SCOPE.set(this.previous);
                } else {
                    ACTIVE_SCOPE.remove();
                }
            }
        }
    }
}
