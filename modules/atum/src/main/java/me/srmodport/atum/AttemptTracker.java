package me.srmodport.atum;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe attempt counter matching Atum 2.x API (supports custom types such as SeedQueue's BENCHMARK_RESETS).
 */
public final class AttemptTracker {
    private static final Logger LOGGER = LoggerFactory.getLogger("Atum/AttemptTracker");
    private static final Path ATTEMPTS_DIR = FabricLoader.getInstance().getConfigDir().resolve("atum").resolve("attempts");

    public static final Type RSG = new Type("Random Speedrun #", "rsg-attempts.txt");
    public static final Type SSG = new Type("Set Speedrun #", "ssg-attempts.txt");

    private final Map<Type, AtomicInteger> counters = new ConcurrentHashMap<>();

    public synchronized String incrementAndGetWorldName(Type type) {
        int count = this.incrementAndGet(type);
        return type.worldNamePrefix() + count;
    }

    public int incrementAndGet(Type type) {
        AtomicInteger counter = this.counters.computeIfAbsent(type, this::loadCounter);
        int value = counter.incrementAndGet();
        this.saveCounter(type, value);
        return value;
    }

    public int get(Type type) {
        return this.counters.computeIfAbsent(type, this::loadCounter).get();
    }

    private AtomicInteger loadCounter(Type type) {
        Path file = ATTEMPTS_DIR.resolve(type.fileName());
        if (Files.exists(file)) {
            try {
                String content = Files.readString(file, StandardCharsets.UTF_8).trim();
                if (!content.isEmpty()) {
                    return new AtomicInteger(Integer.parseInt(content));
                }
            } catch (IOException | NumberFormatException e) {
                LOGGER.warn("Failed to read attempt counter from {}", file, e);
            }
        }
        return new AtomicInteger(0);
    }

    private void saveCounter(Type type, int value) {
        try {
            Files.createDirectories(ATTEMPTS_DIR);
            Files.writeString(ATTEMPTS_DIR.resolve(type.fileName()), Integer.toString(value), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Failed to save attempt counter {}", type.fileName(), e);
        }
    }

    public record Type(String worldNamePrefix, String fileName) {
    }
}
