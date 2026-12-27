# Wayweaver

[![Build](https://github.com/Vorn-MC/Wayweaver/actions/workflows/build.yml/badge.svg)](https://github.com/Vorn-MC/Wayweaver/actions/workflows/build.yml)
[![Minecraft](https://img.shields.io/badge/Minecraft-26.1%E2%80%9326.4-62b47a)](https://minecraft.net/)
[![Fabric](https://img.shields.io/badge/Loader-Fabric-dbb69c)](https://fabricmc.net/)
[![License: CC0-1.0](https://img.shields.io/badge/license-CC0--1.0-lightgrey.svg)](LICENSE)

Wayweaver is a Fabric mod for Minecraft **26.1 through 26.4** that connects villages and other structures with terrain-aware roads, bridges, tunnels, lampposts, signs and crossroads. It is a feature-parity reimplementation of [Countered's Settlement Roads](https://modrinth.com/mod/countereds-settlement-roads), rebuilt with a Kotlin core and Java mixins so the worldgen, graph and planning layers stay testable and easy to extend.

## Features

- Automatic settlement discovery over a configurable initial radius, with incremental background scanning.
- Graph-based road network: villages are nodes, roads are persisted edges. The graph is saved in the level's `SavedData` and survives restarts.
- Terrain-first routing: a cached relief/slope/ravine/peak cost field, direction-aware A* and a strict terrain-only pass that follows the ground instead of ramping over obstacles.
- Rounded, validated corners with a configurable grade limit; mountain routes contour and can use switchbacks when a direct climb is too steep.
- Real T/Y branches (with terrain-adaptive routing): a settlement can split an existing ready road at a surface waypoint and join it through a junction node.
- Legacy routing remains available with `enableTerrainAdaptiveRoads=false`.
- Natural and artificial road styles, selected per road from a world-seed-stable hash.
- Biome-aware palettes: grass paths, podzol, sand, red sand, snow, mud, moss, stone bricks, mossy stone bricks, sandstone, red sandstone and matching wood families.
- Surface roads, water crossings, arched bridges with piers/railings/lanterns, and optional mountain tunnels with portals/supports.
- Distance signs at both ends, lampposts (artificial) or fence waypoints (natural), water buoys, and crossroads with lamps and signposts.
- Structure protection: roads do not cut through village buildings or other structure pieces.
- Tree and snow protection mixins keep the road corridor clear without touching player builds.
- `/wayweaver` administration commands, config reload, rescan, manual generation and network inspection.
- Thread-safe structure template palette cache, async pathfinding and batched settlement scanning.

## Requirements

| Minecraft | Fabric API | Jar |
| --- | --- | --- |
| 26.1.2 | 0.155.5+26.1.2 | `wayweaver-2.1.0-beta.1.jar` |
| 26.2 | 0.161.2+26.2 | `wayweaver-mc26.2-2.1.0-beta.1.jar` |
| 26.3 | 0.169.4+26.3 | `wayweaver-mc26.3-2.1.0-beta.1.jar` |
| 26.4 | 0.169.4+26.4 | `wayweaver-mc26.4-2.1.0-beta.1.jar` |

Fabric Loader 0.20.1+, Fabric Language Kotlin 1.14.4+ and Java 25+ are required on every version.

## Install

Put the Wayweaver jar, Fabric API and Fabric Language Kotlin in the `mods` folder. For multiplayer, install Wayweaver on both the client and the server.

Read the [documentation](https://vorn-mc.github.io/wikis/wayweaver/) for installation, configuration, commands and troubleshooting.

## Build

```bash
./gradlew build
```

The default build targets Minecraft 26.1.2 and writes `build/libs/wayweaver-2.1.0-beta.1.jar`. Build another supported version with the matching Fabric API:

```bash
./gradlew build -Pmc_version=26.4 -Pfabric_api_version=0.169.4+26.4
```

Unit tests run the same way, for example `./gradlew test -Pmc_version=26.3 -Pfabric_api_version=0.169.4+26.3`.

The version-specific feature registration, worldgen data and Java mixins live in `src/versions/legacy` (26.1/26.2) and `src/versions/modern` (26.3/26.4); the shared Kotlin core stays in `src/main`.

## Configuration

On first launch the mod writes `config/wayweaver/config.json`. If `config/roads.json` exists from a pre-2.0.0 build, Wayweaver copies it to the new path once. All values are clamped on load, and a malformed file falls back to defaults instead of preventing startup. The main options are:

| Group | Options |
| --- | --- |
| Discovery | `structuresToConnect`, `initialScanRadius`, `maxTrackedSettlements`, `settlementMergeRadius`, `defaultSettlementClearance`, `enableDynamicDiscovery`, `dynamicDiscoveryRadius`, `dynamicScanIntervalSeconds` |
| Network | `maxConnectionDistance`, `enableSecondaryRoads`, `secondaryRoadDistancePercent`, `maxRoadsPerSettlement`, `secondaryMinDetourPercent`, `enableJunctionSnapping`, `enableBranchRoads`, `branchMaxDistance`, `branchMinLength`, `branchMinAngleDegrees`, `maxBranchRoadsPerSettlement` |
| Pathfinding | `pathfindingThreads`, `maxHeightStep`, `avoidLoadedChunks`, `buildingAvoidanceMargin`, `waterAvoidanceStrength`, `slopeAvoidanceStrength`, `roadStraightness`, `pathfindingStepSize`, `pathfindingMaxExpansions`, `enableTerrainAdaptiveRoads`, `maxRoadGradePercent`, `terrainReliefAvoidance`, `enableSwitchbacks`, `switchbackGradePercent`, `switchbackStepSize`, `minSwitchbackClimb`, `maxSwitchbackAmplitude`, `curveSmoothingPasses` |
| Roads | `allowArtificialRoads`, `allowNaturalRoads`, `artificialRoadChancePercent`, `roadWidth`, `enableRoadTerraces`, `minRoadTerraceLength`, `maxOpenCutDepth`, `maxRoadFillDepth`, `enableRetainingWalls`, `retainingWallHeight`, `enableRoadVariation`, `enableRoadSlabs`, `enableRoadFoundations`, `roadWeatheringPercent`, `naturalRoadDensityPercent`, `placeWaypointsOnly`, `waypointSpacing` |
| Protection | `clearSnowOnRoads`, `preventTreesOnRoads`, `treeClearanceMargin`, `roadHeadroomHeight` |
| Bridges | `enableBridges`, `enableBridgeSlabs`, `minBridgeDrop`, `bridgeMinWaterDepth`, `minBridgeLength`, `maxBridgeLength`, `maxBridgeArchHeight`, `bridgePierSpacing`, `enableBridgeRailings`, `enableBridgeLanterns`, `enableViaducts`, `minViaductDrop`, `minViaductLength`, `maxViaductLength`, `maxViaductRimDelta`, `viaductArchHeight`, `viaductPierSpacing` |
| Tunnels | `enableMountainTunnels`, `minTunnelMountainHeight`, `maxTunnelHeightDiff`, `maxTunnelLength`, `enableTunnelPortals`, `enableTunnelSupports`, `tunnelSupportSpacing`, `enableTunnelLanterns` |
| Decorations | `enableLampposts`, `lamppostSpacing`, `enableWaterBuoys`, `distanceBetweenBuoys`, `enableDistanceSigns`, `nextVillageSignText`, `welcomeSignText`, `enableCrossroads`, `minCrossroadSpacing`, `enableCrossroadLamps`, `enableCrossroadSigns`, `crossroadSignText` |

`structuresToConnect` accepts a comma-separated list of structure IDs and tags, for example:

```json
"structuresToConnect": "#minecraft:village,minecraft:pillager_outpost,minecraft:woodland_mansion"
```

## Commands

All commands require permission level 2 (gamemaster/moderator). `/wayweaver` is the only command.

| Command | Description |
| --- | --- |
| `/wayweaver status` | Settlement, road, scan and pathfinding counters |
| `/wayweaver settlements` | List discovered settlements |
| `/wayweaver list` | List roads and their status |
| `/wayweaver nearest` | Show the nearest discovered settlement |
| `/wayweaver generate` | Queue pathfinding for the next planned road |
| `/wayweaver rescan [clear]` | Rescan the configured area, optionally clearing the network first |
| `/wayweaver clear confirm` | Delete the whole road network |
| `/wayweaver reload` | Reload `config/wayweaver/config.json` and re-resolve structures |
| `/wayweaver save` | Force a save of the network |
| `/wayweaver debug <id>` | Dump a road's waypoints and modes |
| `/wayweaver deletenear` | Delete the nearest road within 128 blocks of the player |

## Architecture

```
src/main/kotlin/dev/vornmc/wayweaver/
  command/      Brigadier command tree
  config/       JSON configuration and clamping
  graph/        persisted network, nodes, segments, chunk index, crossroads
  math/         projection, packing and geometry helpers
  planning/     network planner, terrain cost field, strict A*, smoother, elevation planner
  structure/    structure tag/ID resolution and deterministic structure location
  terrain/      Minecraft terrain sampler and pure test interface
  worldgen/     feature rasterizer, biome palettes, decorations
  network/      per-level manager: scan, plan, async pathfind, save, commands support
src/main/java/dev/vornmc/wayweaver/
  fabric/       Fabric entrypoint, lifecycle and commands wiring
  mixin/        structure palette thread safety and sign accessor
src/versions/legacy/ 26.1/26.2 feature registration, configured-feature data and mixins
src/versions/modern/ 26.3/26.4 feature registration, worldgen feature data and mixins
```

The pure Kotlin layers (`math`, `planning`, `graph`) have no Minecraft dependency and are covered by JUnit tests. The Minecraft adapter (`MinecraftTerrainSampler`, `StructureLocator`, `RoadFeatureLogic`) is intentionally thin.

## Forge

The code is split so a Forge/NeoForge entrypoint can be added without touching the core: implement the loader lifecycle, register the same `Feature`, and forward level load/unload/tick events to `RoadNetworkManager`. Mixins are loader-neutral and can be reused through the Forge mixin configuration.

## Mod ID and compatibility

Wayweaver 2.0.0 uses the mod ID and data namespace `wayweaver`, the package `dev.vornmc.wayweaver`, and the Maven group `dev.vornmc`. The same jar family supports Minecraft 26.1 through 26.4 with one build per version family. Pre-release builds used the `roads` namespace, so worlds and datapacks created with those builds need a new world or a manual data migration. The configuration file is migrated automatically from `config/roads.json`.

## Credits

- **VornMC** — maintainer
- **YoannDev90** — creator and lead developer
- Configuration layout inspired by **Countered's Settlement Roads**

## License

CC0-1.0. See [LICENSE](LICENSE).
