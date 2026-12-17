package me.srmodport.e2e;

import net.fabricmc.api.ClientModInitializer;

/**
 * Pure dispatcher entrypoint with zero references to srmod/speedrunapi classes,
 * allowing pure-vanilla parity runs (-PparityVanilla=true) to boot cleanly.
 */
public final class E2EEntrypoint implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        if (!Boolean.getBoolean("srmod.e2e")) {
            return;
        }
        String mode = System.getProperty("srmod.e2e.mode", "full");
        if ("parity".equalsIgnoreCase(mode)) {
            new ParityTestRunner().start();
            return;
        }
        if ("bench".equalsIgnoreCase(mode)) {
            new LocalBenchRunner().start();
            return;
        }
        if ("anypercent".equalsIgnoreCase(mode) || "soak".equalsIgnoreCase(mode)) {
            new AnyPercentSoakRunner().start();
            return;
        }
        new SrModE2ETestMod().onInitializeClient();
    }
}
