package me.contaria.speedrunapi.update;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.Blaze3D;
import me.contaria.speedrunapi.SpeedrunAPI;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.jetbrains.annotations.Nullable;

import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Lightweight, non-blocking GitHub update checker for the srmod-26.3-port mod suite.
 *
 * <p>Reads a tiny {@code versions.json} manifest once per launch on a daemon thread
 * (3s timeout, dual-URL fallback, completely silent when offline/blocked), compares
 * only installed srmod-port mods against their latest versions, and persists the user's
 * "don't remind me again for this version" choice in {@code config/mcsr/srmodport-updater.json}.</p>
 */
public final class SRModUpdateChecker {
    public static final String DEFAULT_RELEASES_URL = "https://github.com/Yutori-Natsu/srmod-26.3-port/releases";
    private static final String[] MANIFEST_URLS = {
            "https://raw.githubusercontent.com/Yutori-Natsu/srmod-26.3-port/main/versions.json",
            "https://github.com/Yutori-Natsu/srmod-26.3-port/releases/latest/download/versions.json"
    };
    private static final int TIMEOUT_MS = 3000;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public record ModUpdate(String modId, String modName, String installedVersion, String latestVersion) {
        public String shortInstalled() {
            return stripMetadata(this.installedVersion);
        }

        public String shortLatest() {
            return stripMetadata(this.latestVersion);
        }
    }

    public record UpdateResult(String releaseTag, String releaseUrl, List<ModUpdate> outdatedMods) {
    }

    private static volatile boolean started;
    private static volatile boolean checkForUpdates = true;
    private static volatile String dismissedRelease = "";
    private static volatile boolean popupShownThisSession;
    @Nullable
    private static volatile UpdateResult latestResult;

    private static volatile boolean atumReflectInit;
    @Nullable
    private static Method atumIsRunningMethod;

    private SRModUpdateChecker() {
    }

    public static void startAsyncCheck() {
        if (started) {
            return;
        }
        started = true;
        loadState();
        if (!checkForUpdates || Boolean.getBoolean("srmod.e2e")) {
            return;
        }
        Thread thread = new Thread(SRModUpdateChecker::runCheckQuietly, "SRModPort-UpdateChecker");
        thread.setDaemon(true);
        thread.start();
    }

    public static @Nullable UpdateResult getLatestResult() {
        return latestResult;
    }

    public static String getEffectiveReleaseUrl() {
        UpdateResult res = latestResult;
        if (res != null && res.releaseUrl() != null && !res.releaseUrl().isBlank()) {
            return res.releaseUrl();
        }
        return DEFAULT_RELEASES_URL;
    }

    public static boolean hasUpdates() {
        UpdateResult res = latestResult;
        return res != null && !res.outdatedMods().isEmpty();
    }

    public static boolean shouldShowPopup() {
        UpdateResult res = latestResult;
        if (res == null || res.outdatedMods().isEmpty() || popupShownThisSession) {
            return false;
        }
        return !Objects.equals(dismissedRelease, res.releaseTag());
    }

    public static void markPopupShown() {
        popupShownThisSession = true;
    }

    public static void dismissRelease(String releaseTag) {
        if (releaseTag == null || releaseTag.isBlank()) {
            return;
        }
        dismissedRelease = releaseTag;
        saveState();
    }

    public static String getDismissedRelease() {
        return dismissedRelease;
    }

    public static void openReleasesPage(@Nullable String url) {
        String target = (url != null && !url.isBlank()) ? url : DEFAULT_RELEASES_URL;
        try {
            Blaze3D.openUri(URI.create(target));
        } catch (Throwable t) {
            SpeedrunAPI.LOGGER.warn("Failed to open releases URL: {}", target, t);
        }
    }

    public static boolean isAtumRunning() {
        if (!atumReflectInit) {
            try {
                Class<?> atumClass = Class.forName("me.srmodport.atum.Atum");
                atumIsRunningMethod = atumClass.getMethod("isRunning");
            } catch (Throwable ignored) {
                atumIsRunningMethod = null;
            } finally {
                atumReflectInit = true;
            }
        }
        Method m = atumIsRunningMethod;
        if (m == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(m.invoke(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Test hook for E2E verification without external network calls.
     */
    public static void setTestResult(@Nullable UpdateResult result, boolean resetSessionFlag) {
        latestResult = result;
        if (resetSessionFlag) {
            popupShownThisSession = false;
        }
    }

    public static void resetStateForTest() {
        dismissedRelease = "";
        popupShownThisSession = false;
        latestResult = null;
        saveState();
    }

    private static void runCheckQuietly() {
        String body = null;
        for (String urlStr : MANIFEST_URLS) {
            body = fetchUrlQuietly(urlStr);
            if (body != null) {
                break;
            }
        }
        if (body == null) {
            return;
        }
        try {
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            String releaseTag = root.has("release") && !root.get("release").isJsonNull()
                    ? root.get("release").getAsString().trim()
                    : "";
            String releaseUrl = root.has("releaseUrl") && !root.get("releaseUrl").isJsonNull()
                    ? root.get("releaseUrl").getAsString().trim()
                    : DEFAULT_RELEASES_URL;
            if (!releaseUrl.startsWith("https://")) {
                releaseUrl = DEFAULT_RELEASES_URL;
            }

            JsonObject modsObj = root.getAsJsonObject("mods");
            if (modsObj == null) {
                return;
            }

            List<ModUpdate> outdated = new ArrayList<>();
            StringBuilder fallbackTag = new StringBuilder();
            for (Map.Entry<String, JsonElement> entry : modsObj.entrySet()) {
                if (!entry.getValue().isJsonPrimitive()) {
                    continue;
                }
                String modId = entry.getKey();
                String remoteVer = entry.getValue().getAsString().trim();
                Optional<ModContainer> containerOpt = FabricLoader.getInstance().getModContainer(modId);
                if (containerOpt.isEmpty()) {
                    continue;
                }
                ModContainer container = containerOpt.get();
                String installedVer = container.getMetadata().getVersion().getFriendlyString();
                if (!isOurPortVersion(installedVer)) {
                    continue;
                }
                if (isRemoteNewer(installedVer, remoteVer)) {
                    outdated.add(new ModUpdate(modId, container.getMetadata().getName(), installedVer, remoteVer));
                    if (fallbackTag.length() > 0) {
                        fallbackTag.append(',');
                    }
                    fallbackTag.append(modId).append('=').append(remoteVer);
                }
            }

            if (!outdated.isEmpty()) {
                String effectiveTag = releaseTag.isEmpty() ? fallbackTag.toString() : releaseTag;
                latestResult = new UpdateResult(effectiveTag, releaseUrl, Collections.unmodifiableList(outdated));
                SpeedrunAPI.LOGGER.info("SRMod Port update available ({}): {} mod(s) outdated", effectiveTag, outdated.size());
            }
        } catch (Throwable ignored) {
            // Silently ignore malformed manifest
        }
    }

    private static @Nullable String fetchUrlQuietly(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "srmod-26.3-port");
            if (conn.getResponseCode() != 200) {
                return null;
            }
            StringBuilder sb = new StringBuilder(512);
            try (InputStreamReader reader = new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8)) {
                char[] buf = new char[1024];
                int n;
                int total = 0;
                while ((n = reader.read(buf)) != -1) {
                    total += n;
                    if (total > 65536) {
                        return null;
                    }
                    sb.append(buf, 0, n);
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    static boolean isOurPortVersion(String version) {
        return version != null && (version.contains("+priv-mc") || version.contains("-priv-mc") || version.endsWith("+srmodport"));
    }

    static boolean isRemoteNewer(String installed, String remote) {
        if (installed == null || remote == null || installed.equals(remote)) {
            return false;
        }
        boolean installedLegacy = installed.startsWith("26.3.") && installed.endsWith("+srmodport");
        boolean remoteLegacy = remote.startsWith("26.3.") && remote.endsWith("+srmodport");
        if (installedLegacy && !remoteLegacy) {
            return true;
        }
        if (!installedLegacy && remoteLegacy) {
            return false;
        }
        int[] a = parseSemVerCore(installed);
        int[] b = parseSemVerCore(remote);
        for (int i = 0; i < 3; i++) {
            if (b[i] != a[i]) {
                return b[i] > a[i];
            }
        }
        return false;
    }

    private static String stripMetadata(String version) {
        if (version == null) {
            return "";
        }
        int plus = version.indexOf('+');
        return plus >= 0 ? version.substring(0, plus) : version;
    }

    private static int[] parseSemVerCore(String version) {
        String core = stripMetadata(version);
        int dash = core.indexOf('-');
        if (dash >= 0) {
            core = core.substring(0, dash);
        }
        String[] parts = core.split("\\.");
        int[] out = new int[3];
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
                out[i] = 0;
            }
        }
        return out;
    }

    private static Path getStateFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("mcsr").resolve("srmodport-updater.json");
    }

    private static void loadState() {
        Path path = getStateFile();
        if (!Files.exists(path)) {
            return;
        }
        try {
            String raw = Files.readString(path, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
            if (obj.has("checkForUpdates") && obj.get("checkForUpdates").isJsonPrimitive()) {
                checkForUpdates = obj.get("checkForUpdates").getAsBoolean();
            }
            if (obj.has("dismissedRelease") && obj.get("dismissedRelease").isJsonPrimitive()) {
                dismissedRelease = obj.get("dismissedRelease").getAsString();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void saveState() {
        Path path = getStateFile();
        try {
            Files.createDirectories(path.getParent());
            JsonObject obj = new JsonObject();
            obj.addProperty("checkForUpdates", checkForUpdates);
            obj.addProperty("dismissedRelease", dismissedRelease != null ? dismissedRelease : "");
            Files.writeString(path, GSON.toJson(obj) + "\n", StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
        }
    }
}
