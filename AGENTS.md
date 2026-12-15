# AGENTS.md

Wayweaver is a Fabric mod for Minecraft 26.1 through 26.4. It plans and builds roads between structures. The shared VornMC rules live in [Vorn-MC/.github/AGENTS.md](https://github.com/Vorn-MC/.github/blob/main/AGENTS.md); this file records what is specific to this repository.

## Shared rules

- English only in code, comments, commit messages, issues, pull requests and documentation.
- Make small, focused commits.
- Push the working branch after every commit so CI runs early.
- Never push directly to `main`. Open the pull request early and keep it updated.

## Build and test

JDK 25 is required.

```bash
./gradlew build
./gradlew test
```

The jar is written to `build/libs/wayweaver-<version>.jar`; pass `-Pmc_version` and `-Pfabric_api_version` to build another supported 26.x family. CI runs the reusable Fabric build and the metadata lint from `Vorn-MC/.github` on every pull request and on `main`.

## Layout

```
src/main/kotlin/dev/vornmc/wayweaver/
  command/      Brigadier command tree
  config/       JSON configuration and clamping
  graph/        persisted network, nodes, segments, chunk index, crossroads
  math/         projection, packing and geometry helpers
  planning/     network planner, A* pathfinder, elevation/bridge/tunnel planner
  structure/    structure tag/ID resolution and deterministic structure location
  terrain/      Minecraft terrain sampler and pure test interface
  worldgen/     feature rasterizer, biome palettes, decorations
  network/      per-level manager: scan, plan, async pathfind, save, commands support
src/main/java/dev/vornmc/wayweaver/
  fabric/       Fabric entrypoint, feature registration, lifecycle and commands wiring
  mixin/        tree/snow protection and structure palette thread safety
src/test/kotlin/dev/vornmc/wayweaver/
  CoreTest.kt   pure Kotlin tests for geometry, planning and graph logic
```

## Namespace and metadata

- Mod ID: `wayweaver`
- Data namespace: `wayweaver`
- Package root: `dev.vornmc.wayweaver`
- Maven group: `dev.vornmc`
- Config: `config/wayweaver/config.json`
- Command: `/wayweaver`

Keep these files in sync when the ID, entrypoint or namespace changes:

- `src/main/resources/fabric.mod.json`
- `src/main/resources/wayweaver.mixins.json`
- `src/main/resources/data/wayweaver/`
- `src/main/resources/assets/wayweaver/icon.png`
- `src/main/java/dev/vornmc/wayweaver/fabric/WayweaverFabric.java`
- `src/main/kotlin/dev/vornmc/wayweaver/Wayweaver.kt`
- `src/main/kotlin/dev/vornmc/wayweaver/command/RoadCommands.kt`

`WayweaverFabric` copies a legacy `config/roads.json` to `config/wayweaver/config.json` once. Do not remove that migration without a replacement.

## Code rules

- Keep the pure Kotlin layers (`math`, `planning`, `graph`) free of Minecraft imports so they stay testable.
- Add or update a test in `CoreTest.kt` when you change pathfinding, planning, graph or configuration logic.
- Keep the Minecraft adapter (`MinecraftTerrainSampler`, `StructureLocator`, `RoadFeatureLogic`) thin.
- Do not rename the `roads$` mixin handler prefixes; they are unique injection names, not the mod ID.
- Do not change the configuration format without a migration or a clear compatibility note.

## Documentation

- User documentation lives in `Vorn-MC/wikis` under `wiki/content/wayweaver/`.
- Update `README.md` when requirements, commands, configuration or build steps change.
- Update `CHANGELOG.md` for behaviour, configuration or compatibility changes.
- Add the wiki page update in the same pull request when a feature changes.
