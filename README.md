# Wayweaver

Wayweaver is a Fabric mod for Minecraft **26.1.2** that connects villages and other structures with terrain-aware roads, bridges, tunnels, lampposts, signs and crossroads. It is a feature-parity reimplementation of [Countered's Settlement Roads](https://modrinth.com/mod/countereds-settlement-roads), rebuilt with a Kotlin core and Java mixins so the worldgen, graph and planning layers stay testable and easy to extend.

## Features

- Automatic settlement discovery over a configurable initial radius, with incremental background scanning.
- Graph-based road network: villages are nodes, roads are persisted edges. The graph is saved in the level's `SavedData` and survives restarts.
- Terrain-aware A* pathfinding on a coarse grid, with slope, water, straightness and existing-road avoidance.
- Natural and artificial road styles, selected per road from a world-seed-stable hash.
- Biome-aware palettes: grass paths, podzol, sand, red sand, snow, mud, moss, stone bricks, mossy stone bricks, sandstone, red sandstone and matching wood families.
- Surface roads, water crossings, arched bridges with piers/railings/lanterns, and optional mountain tunnels with portals/supports.
- Distance signs at both ends, lampposts (artificial) or fence waypoints (natural), water buoys, and crossroads with lamps and signposts.
- Structure protection: roads do not cut through village buildings or other structure pieces.
- Tree and snow protection mixins keep the road corridor clear without touching player builds.
- `/roads` administration commands, config reload, rescan, manual generation and network inspection.
- Thread-safe structure template palette cache, async pathfinding and batched settlement scanning.

## Requirements

- Minecraft 26.1.2
- Fabric Loader 0.20.1+
- Fabric API 0.155.5+26.1.2
- Fabric Language Kotlin 1.14.4+
- Java 25+

## Build

```bash
./gradlew build
```

The mod jar is written to `build/libs/wayweaver-1.0.0.jar`. Unit tests run with:

```bash
./gradlew test
```

## Configuration

On first launch the mod writes `config/roads.json`. All values are clamped on load, and a malformed file falls back to defaults instead of preventing startup. The main options are:

| Group | Options |
| --- | --- |
| Discovery | `structuresToConnect`, `initialScanRadius`, `maxTrackedSettlements`, `settlementMergeRadius`, `defaultSettlementClearance`, `enableDynamicDiscovery`, `dynamicDiscoveryRadius`, `dynamicScanIntervalSeconds` |
| Network | `maxConnectionDistance`, `enableSecondaryRoads`, `secondaryRoadDistancePercent`, `maxRoadsPerSettlement`, `secondaryMinDetourPercent`, `enableJunctionSnapping` |
| Pathfinding | `pathfindingThreads`, `maxHeightStep`, `avoidLoadedChunks`, `buildingAvoidanceMargin`, `waterAvoidanceStrength`, `slopeAvoidanceStrength`, `roadStraightness`, `pathfindingStepSize`, `pathfindingMaxExpansions` |
| Roads | `allowArtificialRoads`, `allowNaturalRoads`, `artificialRoadChancePercent`, `roadWidth`, `enableRoadVariation`, `enableRoadSlabs`, `enableRoadFoundations`, `roadWeatheringPercent`, `naturalRoadDensityPercent`, `placeWaypointsOnly`, `waypointSpacing` |
| Protection | `clearSnowOnRoads`, `preventTreesOnRoads`, `treeClearanceMargin`, `roadHeadroomHeight` |
| Bridges | `enableBridges`, `enableBridgeSlabs`, `minBridgeDrop`, `bridgeMinWaterDepth`, `minBridgeLength`, `maxBridgeLength`, `maxBridgeArchHeight`, `bridgePierSpacing`, `enableBridgeRailings`, `enableBridgeLanterns` |
| Tunnels | `enableMountainTunnels`, `minTunnelMountainHeight`, `maxTunnelHeightDiff`, `maxTunnelLength`, `enableTunnelPortals`, `enableTunnelSupports`, `tunnelSupportSpacing`, `enableTunnelLanterns` |
| Decorations | `enableLampposts`, `lamppostSpacing`, `enableWaterBuoys`, `distanceBetweenBuoys`, `enableDistanceSigns`, `nextVillageSignText`, `welcomeSignText`, `enableCrossroads`, `minCrossroadSpacing`, `enableCrossroadLamps`, `enableCrossroadSigns`, `crossroadSignText` |

`structuresToConnect` accepts a comma-separated list of structure IDs and tags, for example:

```json
"structuresToConnect": "#minecraft:village,minecraft:pillager_outpost,minecraft:woodland_mansion"
```

## Commands

All commands require permission level 2 (gamemaster/moderator). `/settlementroads` is registered as an alias of `/roads`, so existing documentation for the original mod still works for the shared subcommands.

| Command | Description |
| --- | --- |
| `/roads status` | Settlement, road, scan and pathfinding counters |
| `/roads settlements` | List discovered settlements |
| `/roads list` | List roads and their status |
| `/roads nearest` | Show the nearest discovered settlement |
| `/roads generate` | Queue pathfinding for the next planned road |
| `/roads rescan [clear]` | Rescan the configured area, optionally clearing the network first |
| `/roads clear confirm` | Delete the whole road network |
| `/roads reload` | Reload `roads.json` and re-resolve structures |
| `/roads save` | Force a save of the network |
| `/roads debug <id>` | Dump a road's waypoints and modes |
| `/roads deletenear` | Delete the nearest road within 128 blocks of the player |

## Architecture

```
src/main/kotlin/dev/vorn/roads/
  config/       JSON configuration and clamping
  graph/        persisted network, nodes, segments, chunk index, crossroads
  math/         projection, packing and geometry helpers
  planning/     network planner, A* pathfinder, elevation/bridge/tunnel planner
  structure/    structure tag/ID resolution and deterministic structure location
  terrain/      Minecraft terrain sampler and pure test interface
  worldgen/     feature rasterizer, biome palettes, decorations
  network/      per-level manager: scan, plan, async pathfind, save, commands support
src/main/java/dev/vorn/roads/
  fabric/       Fabric entrypoint, feature registration, lifecycle and commands wiring
  mixin/        tree/snow protection and structure palette thread safety
```

The pure Kotlin layers (`math`, `planning`, `graph`) have no Minecraft dependency and are covered by JUnit tests. The Minecraft adapter (`MinecraftTerrainSampler`, `StructureLocator`, `RoadFeature`) is intentionally thin.

## Forge

The code is split so a Forge/NeoForge entrypoint can be added without touching the core: implement the loader lifecycle, register the same `Feature`, and forward level load/unload/tick events to `RoadNetworkManager`. Mixins are loader-neutral and can be reused through the Forge mixin configuration.

## Mod ID

The mod ID stays `roads` so existing worlds and configuration files keep working after the rename to Wayweaver.

## License

CC0-1.0. See `LICENSE`.
