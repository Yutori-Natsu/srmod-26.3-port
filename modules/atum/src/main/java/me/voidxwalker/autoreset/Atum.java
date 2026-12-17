package me.voidxwalker.autoreset;

/**
 * Compatibility bridge for third-party MCSR mods (such as Hermes) that inspect
 * me.voidxwalker.autoreset.Atum#isRunning() via reflection.
 */
public final class Atum {
    private Atum() {
    }

    public static boolean isRunning() {
        return me.srmodport.atum.Atum.isRunning();
    }
}
