package me.srmodport.seedqueue.mixin.server;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.srmodport.seedqueue.SeedQueue;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.levelgen.structure.templatesystem.loader.ResourceManagerTemplateSource;
import net.minecraft.world.level.levelgen.structure.templatesystem.loader.TemplateSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shares immutable vanilla/datapack {@link StructureTemplate} instances across all concurrent
 * SeedQueue servers. Without this cache, 150+ resets in 30s re-read, GZIP-decompress, and parse
 * ~7 GB of identical village/ruined-portal/trial-chamber .nbt files from disk.
 */
@Mixin(StructureTemplateManager.class)
public abstract class StructureTemplateManagerMixin {

    @Shadow
    @Final
    private ResourceManagerTemplateSource resourceManagerSource;

    @Unique
    private static final ConcurrentHashMap<Identifier, Optional<StructureTemplate>> SEEDQUEUE_SHARED_TEMPLATES =
            new ConcurrentHashMap<>(512);

    @Inject(method = "tryLoad", at = @At("HEAD"), cancellable = true)
    private void seedqueue$fastSharedTemplateLookup(Identifier id, CallbackInfoReturnable<Optional<StructureTemplate>> cir) {
        if (SeedQueue.isActive()) {
            Optional<StructureTemplate> cached = SEEDQUEUE_SHARED_TEMPLATES.get(id);
            if (cached != null) {
                cir.setReturnValue(cached);
            }
        }
    }

    @WrapOperation(
            method = "tryLoad",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/levelgen/structure/templatesystem/loader/TemplateSource;load(Lnet/minecraft/resources/Identifier;)Ljava/util/Optional;"
            )
    )
    private Optional<StructureTemplate> seedqueue$cacheResourceTemplates(
            TemplateSource source,
            Identifier id,
            Operation<Optional<StructureTemplate>> original
    ) {
        if (source == this.resourceManagerSource) {
            return SEEDQUEUE_SHARED_TEMPLATES.computeIfAbsent(id, key -> {
                Optional<StructureTemplate> loaded = original.call(source, key);
                loaded.ifPresent(StructureTemplateManagerMixin::seedqueue$prewarmTemplate);
                return loaded;
            });
        }
        return original.call(source, id);
    }

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void seedqueue$clearCacheOnReload(CallbackInfo ci) {
        if (!SeedQueue.inQueue()) {
            SEEDQUEUE_SHARED_TEMPLATES.clear();
        }
    }

    @Unique
    private static void seedqueue$prewarmTemplate(StructureTemplate template) {
        try {
            // Pre-populate cachedJigsaws before cross-thread publication (safe publication via ConcurrentHashMap)
            template.getJigsaws(net.minecraft.core.BlockPos.ZERO, net.minecraft.world.level.block.Rotation.NONE);
        } catch (Throwable ignored) {
        }
    }
}
