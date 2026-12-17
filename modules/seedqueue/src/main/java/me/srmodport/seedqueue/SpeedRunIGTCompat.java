package me.srmodport.seedqueue;

import me.srmodport.atum.Atum;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.storage.WorldData;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Reflection-safe compatibility bridge for SpeedRunIGT (14.2+26.3.x).
 *
 * <p>Background queued worlds bypass {@code WorldOpenFlows#createLevelFromExistingSettings}
 * so they do not clobber the active run's {@code InGameTimer}. When a queued world is
 * actually entered via {@link SeedQueue#playEntry}, this bridge starts {@code InGameTimer}
 * with the exact same metadata that {@code SpeedRunIGT}'s {@code WorldOpenFlowsMixin} sets.
 */
public final class SpeedRunIGTCompat {
    private static final boolean HAS_SRIGT = FabricLoader.getInstance().isModLoaded("speedrunigt");

    private SpeedRunIGTCompat() {
    }

    public static void onEnterQueuedWorld(SeedQueueEntry entry) {
        if (!HAS_SRIGT || entry == null) {
            return;
        }
        try {
            Class<?> optionsClass = Class.forName("com.redlimerl.speedrunigt.option.SpeedRunOptions");
            Class<?> optionClass = Class.forName("com.redlimerl.speedrunigt.option.SpeedRunOption");
            Class<?> optionArgClass = Class.forName("com.redlimerl.speedrunigt.option.OptionArgument");
            Object categoryArg = optionsClass.getField("TIMER_CATEGORY").get(null);
            Object category = optionClass.getMethod("getOption", optionArgClass).invoke(null, categoryArg);
            boolean autoStart = (Boolean) category.getClass().getMethod("isAutoStart").invoke(category);

            Class<?> utilsClass = Class.forName("com.redlimerl.speedrunigt.timer.InGameTimerUtils");
            if (autoStart) {
                boolean isSetSeed = Atum.config.isSetSeed();
                Field isSetSeedField = utilsClass.getField("IS_SET_SEED");
                isSetSeedField.setBoolean(null, isSetSeed);

                Class<?> runTypeClass = Class.forName("com.redlimerl.speedrunigt.timer.running.RunType");
                Object runType = runTypeClass.getMethod("fromBoolean", boolean.class).invoke(null, isSetSeed);

                Class<?> timerClass = Class.forName("com.redlimerl.speedrunigt.timer.InGameTimer");
                Method startMethod = timerClass.getMethod("start", String.class, runTypeClass);
                startMethod.invoke(null, entry.getStorageAccess().getLevelId(), runType);

                Object timer = timerClass.getMethod("getInstance").invoke(null);
                WorldData worldData = entry.getWorldStem().worldDataAndGenSettings().data();
                timerClass.getMethod("setDefaultGameMode", int.class).invoke(timer, worldData.getGameType().getId());
                timerClass.getMethod("setCheatAvailable", boolean.class).invoke(timer, worldData.isAllowCommands());
                timerClass.getMethod("checkDifficulty", Difficulty.class).invoke(timer, worldData.getDifficulty());
            }

            utilsClass.getField("IS_CHANGING_DIMENSION").setBoolean(null, true);
            utilsClass.getField("CAN_DISCONNECT").setBoolean(null, false);
        } catch (Throwable t) {
            SeedQueue.LOGGER.warn("SpeedRunIGT compat hook failed on queued world entry", t);
        }
    }
}
