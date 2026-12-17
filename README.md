# srmod-26.3-port

> [!NOTE]
> **AI-Generated Content (AIGC) Notice:** The code, documentation, and test harness in this repository were largely generated and iterated with the assistance of an AI coding agent, based on analysis of Minecraft 26.3 and the classic 1.16.1 MCSR mod ecosystem. This is an **unofficial** community port—not affiliated with or endorsed by the original mod authors or speedrun.com/MCSR verification authorities. Please review and test before using in any official or leaderboard runs.

Minecraft Java Edition **26.3** (unobfuscated, Java 25, Fabric Loader 0.20.1 / Fabric API 0.169.4+26.3) port of the classic MCSR speedrunning mod ecosystem (SeedQueue + WorldPreview + Atum + FastReset + StandardSettings + SpeedrunAPI, with native Hermes integration and optional legacy StateOutput).

## Modules

| Module | Description |
| --- | --- |
| [`modules/speedrunapi`](modules/speedrunapi) | Shared config registry, JSON persistence, and unified in-game Speedrun Mod Configs GUI |
| [`modules/standardsettings`](modules/standardsettings) | Per-world automatic rollback of video/gameplay options (`standardoptions.txt` / SpeedrunAPI UI) |
| [`modules/atum`](modules/atum) | One-click RSG/SSG world resetting, attempt counter, and Title/Pause screen integration |
| [`modules/fast-reset`](modules/fast-reset) | Instant world discard without saving chunks or flushing disk I/O |
| [`modules/state-output`](modules/state-output) | *(Optional legacy adapter)* Writes live runner state (`waiting`, `generating`, `previewing`, `wall`, `inworld,unpaused`, etc.) to `wpstateout.txt`; not required when using Hermes |
| [`modules/worldpreview`](modules/worldpreview) | Multi-instance-safe offscreen 3D world preview (Blaze3D/RenderPearl + Sodium 0.9.x compatible) with exact `PlayerSpawnFinder` spawn-position sync and exact perimeter halo chunk tracking |
| [`modules/seedqueue`](modules/seedqueue) | Background multi-server world generation queue, 3D Wall screen, zero-I/O discarded queued worlds, shared worldgen scratch buffer pools (`DensityBufferPool`, biome climate buffers, `Climate$RTree` scratch, immutable `StructureTemplate` cache), built-in RPS Benchmark (`B`) and Auto-Tune (`T`) |
| [`modules/e2e-test`](modules/e2e-test) | Automated E2E gameplay harness, Any% dimension-switch soak test, bit-for-bit vanilla worldgen parity verifier, and local Wall RPS benchmark runner |

## Building

Requires **JDK 25**.

```bash
./gradlew build
```

Built mod JARs are placed in `modules/<mod>/build/libs/<mod>-<version>+srmodport.jar`.

## Verification

- **Bit-for-Bit Vanilla Worldgen Parity**: Verified 100.000% SHA-256 identical vs. pure vanilla Minecraft 26.3 across Overworld 5x5 `ChunkStatus.TERRAIN`, Nether 3x3 `ChunkStatus.TERRAIN`, all 3D biomes, all 128 Strongholds per seed, Eye-of-Ender nearest Stronghold, spawn positions, and structure starts.
- **Compatibility Stack**: Tested alongside Sodium 0.9.3-alpha.1+mc26.3, SpeedRunIGT 14.2+26.3.x, Hermes, Planifolia, and ForcePort.
- **E2E Suite**:
  ```bash
  ./gradlew :modules:e2e-test:runE2eClient
  ```
  (Optional: place third-party compatibility JARs into `modules/e2e-test/compat-mods/` before running.)

## License & Credits

Inspired by the original Minecraft 1.16.1 MCSR mod ecosystem by contaria, Void_X_Walker, DuncanRuns, closet_witch, RedLime, and the MCSR community.
