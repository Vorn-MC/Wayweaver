# Changelog

## 2.1.0-beta.2

- Support Minecraft 26.1.2, 26.2, 26.3 and 26.4 from one codebase.
- Split feature registration, worldgen data and Java mixins into legacy (26.1/26.2) and modern (26.3/26.4) source sets; the shared Kotlin core remains unchanged.
- Build a versioned jar per family (`-mc26.2`, `-mc26.3`, `-mc26.4`) while keeping the default 26.1.2 jar name.
- Adapt command permissions, argument types and feature registration to the 26.3/26.4 API changes.
- Fix road surfaces sitting one block above the terrain; natural roads now follow the local ground, while artificial roads keep their planned elevation with foundations filled to the ground.
- Fix bridge decks, water planks and tunnel floors using the same off-by-one surface height.
- Clear headroom from the actual road surface instead of one block above it.
- Stop using continuous cobblestone edges on natural roads; natural surfaces now mix the biome main material with the biome accent material like the original mod.
- Reject sheer side slopes in strict routing and penalize milder ones, so hillside roads contour instead of carving staircase cuts.
- Add one-block road elevation waypoints and terraced surface profiles: elevation changes now happen only after at least `minRoadTerraceLength` flat blocks (default 5).
- Add `enableRoadTerraces` and `minRoadTerraceLength`; natural roads honor the terraced elevation and use cut/fill when terraces are enabled.
- Add mountain switchbacks for steep climbs: a lower target grade and wider search step find a longer reversing traverse before the steep fallback; a serpentine fallback covers simple slopes.
- Add `maxOpenCutDepth`, `enableRetainingWalls` and `retainingWallHeight`: small cuts stay open trenches with retaining walls, deep cuts are capped.
- Add `maxRoadFillDepth`: foundation fills are capped, and long deep fills become viaducts instead of solid walls on hillsides.
- Add viaduct spans between high rims: `enableViaducts`, `minViaductDrop`, `minViaductLength`, `maxViaductLength`, `maxViaductRimDelta`, `viaductArchHeight` and `viaductPierSpacing`.
- Fix the initial settlement scan reporting 0 settlements: the structure locator now selects the structure template manager by return type instead of by method name, so structure generation no longer fails with an argument type mismatch.

## 2.1.0-beta.1

- Add terrain-first routing with cached relief, slope, ravine and peak metrics.
- Add a direction-aware strict A* pass that avoids water, cliffs, ravines and peaks, with a configurable maximum road grade.
- Add validated corner smoothing, contouring and switchbacks for steep terrain.
- Add real T/Y branch roads when terrain-adaptive routing is enabled: a settlement can split an existing road at a junction and connect to it.
- Store the road network as an NBT byte array so large networks no longer hit the 65,535-byte NBT string limit; older string saves still load.
- Add `enableTerrainAdaptiveRoads`, `maxRoadGradePercent`, `terrainReliefAvoidance`, `enableSwitchbacks`, `curveSmoothingPasses` and branch-road configuration.
- Keep the previous routing behaviour available with `enableTerrainAdaptiveRoads=false`.

## 2.0.0

- Rename the mod ID and data namespace from `roads` to `wayweaver`.
- Move Java and Kotlin sources to `dev.vornmc.wayweaver` and set the Maven group to `dev.vornmc`.
- Migrate the Groovy build to Kotlin DSL with `gradle/libs.versions.toml`.
- Write the configuration to `config/wayweaver/config.json` and copy a legacy `config/roads.json` once.
- Add `/wayweaver` as the command.
- Add the reusable Fabric build and metadata lint callers.
- Add a 128 px mod icon, README, AGENTS.md and wiki pages.
- Include the settlement road generation, command suite and runtime hardening from the 1.0.0 development line.

## 1.0.0

- Initial Wayweaver release.
