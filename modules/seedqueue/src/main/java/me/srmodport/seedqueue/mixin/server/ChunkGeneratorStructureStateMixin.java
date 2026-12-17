package me.srmodport.seedqueue.mixin.server;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Defers expensive 128-Stronghold ConcentricRingsStructurePlacement generation
 * (which otherwise burns ~16% of total 20-core CPU on every discarded SeedQueue world)
 * until {@link #getRingPositionsFor} is actually queried (Eye of Ender or exploring
 * out to the first Stronghold ring at 1,280+ blocks). Produces bit-for-bit identical
 * Stronghold coordinates whenever queried.
 */
@Mixin(ChunkGeneratorStructureState.class)
public abstract class ChunkGeneratorStructureStateMixin {

    @Shadow
    @Final
    private Map<ConcentricRingsStructurePlacement, CompletableFuture<List<ChunkPos>>> ringPositions;

    @Shadow
    public abstract void ensureStructuresGenerated();

    @Shadow
    protected abstract CompletableFuture<List<ChunkPos>> generateRingPositions(
            Holder<StructureSet> structureSet,
            ConcentricRingsStructurePlacement placement
    );

    @Unique
    private final Map<ConcentricRingsStructurePlacement, Holder<StructureSet>> seedqueue$deferredRings = new Object2ObjectArrayMap<>();

    @WrapOperation(
            method = "lambda$generatePositions$0",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;generateRingPositions(Lnet/minecraft/core/Holder;Lnet/minecraft/world/level/levelgen/structure/placement/ConcentricRingsStructurePlacement;)Ljava/util/concurrent/CompletableFuture;"
            )
    )
    private CompletableFuture<List<ChunkPos>> seedqueue$deferRingPositions(
            ChunkGeneratorStructureState instance,
            Holder<StructureSet> structureSet,
            ConcentricRingsStructurePlacement placement,
            Operation<CompletableFuture<List<ChunkPos>>> original
    ) {
        synchronized (this.seedqueue$deferredRings) {
            this.seedqueue$deferredRings.put(placement, structureSet);
        }
        return null;
    }

    @Inject(method = "getRingPositionsFor", at = @At("HEAD"))
    private void seedqueue$materializeDeferredRings(
            ConcentricRingsStructurePlacement placement,
            CallbackInfoReturnable<List<ChunkPos>> cir
    ) {
        this.ensureStructuresGenerated();
        if (this.ringPositions.get(placement) == null) {
            synchronized (this.seedqueue$deferredRings) {
                if (this.ringPositions.get(placement) == null) {
                    Holder<StructureSet> holder = this.seedqueue$deferredRings.remove(placement);
                    if (holder != null) {
                        this.ringPositions.put(placement, this.generateRingPositions(holder, placement));
                    }
                }
            }
        }
    }
}
