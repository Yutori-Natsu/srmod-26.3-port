package me.contaria.standardsettings.compat;

/**
 * Reflection-safe Sodium compat wrapper (avoids hard compile-time Sodium dependency on 26.3).
 */
public class SodiumCompat {
    public static void setEntityCulling(boolean value) {
        try {
            Class<?> modClass = Class.forName("net.caffeinemc.mods.sodium.client.SodiumClientMod");
            Object options = modClass.getMethod("options").invoke(null);
            Object performance = options.getClass().getField("performance").get(options);
            performance.getClass().getField("useEntityCulling").setBoolean(performance, value);
        } catch (Throwable ignored) {
        }
    }

    public static boolean getEntityCulling() {
        try {
            Class<?> modClass = Class.forName("net.caffeinemc.mods.sodium.client.SodiumClientMod");
            Object options = modClass.getMethod("options").invoke(null);
            Object performance = options.getClass().getField("performance").get(options);
            return performance.getClass().getField("useEntityCulling").getBoolean(performance);
        } catch (Throwable ignored) {
            return true;
        }
    }
}
