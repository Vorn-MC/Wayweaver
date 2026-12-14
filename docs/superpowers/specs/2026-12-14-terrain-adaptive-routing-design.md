# Terrain-adaptive routing and real road branches

Status: proposed, 2026-12-14

## Intent

Wayweaver currently produces roads that look like long straight lines with sharp
angles. The pathfinder is an 8-neighbour A* on a 4-block grid, and the path is
collapsed with `simplifyCollinear` and `resample`. Bridges and tunnels are added
afterwards by `ElevationPlanner`, so a road can cross a ravine or a mountain
instead of going around it. The network planner builds a minimum spanning tree
between settlements and rejects any candidate that crosses an existing road, so
roads do not form real branches.

This change makes the router terrain-first:

- roads follow the ground and avoid cliffs, ravines, peaks and water;
- sustained climbs respect a maximum grade, using contouring and switchbacks
  where the terrain allows them;
- corners are rounded into curves, and the smoothed path is checked against the
  terrain before it is accepted;
- roads can split at real T/Y junctions, so a settlement can join an existing
  road instead of only connecting settlement-to-settlement;
- bridges and tunnels are used only after a terrain-only detour fails, and only
  when `enableBridges` or `enableMountainTunnels` is enabled.

The feature is controlled by `enableTerrainAdaptiveRoads`, default `true`.
Setting it to `false` preserves the current routing behaviour.

## Goals

1. No road crosses a cliff, ravine or peak when a passable detour exists.
2. No sustained grade above `maxRoadGradePercent` (default 25%) on surface
   roads. Short single-block steps are allowed; a sliding window catches
   sustained climbs.
3. Mountain routes use contouring and switchbacks when the direct line is too
   steep, instead of a straight ramp.
4. The rendered path is a curve, not a sequence of long straight segments and
   hard corners.
5. A settlement can branch onto an existing road through a real junction node,
   with a sensible angle and length.
6. Existing worlds and configs keep loading. Missing fields take defaults.
7. Deterministic output: the same terrain, seed and config always produce the
   same road.

## Non-goals

- Replacing Minecraft terrain generation or adding new blocks.
- Player-drawn roads, waypoint editing or a route UI.
- Multi-threaded pathfinding beyond the existing single background generation.
- Bridges or tunnels that are not already supported by the renderer.
- Changing the settlement scanner or structure selection.

## Approaches considered

### A. Richer A* cost with post-process smoothing

Keep the current graph and add relief, slope and curvature costs, then smooth
the result with a spline. This is the smallest change and improves the look, but
roads still cannot branch at existing roads, and direction is not part of the
search state, so the cost cannot reliably reward a sequence of gentle turns.

### B. Direction-aware A* plus junction splitting (chosen)

Use a search state of `(cell, heading)`, a cached terrain cost field, a strict
terrain-only attempt and a fallback policy. Smooth corners with validated
quadratic curves. Add a branch phase to the network planner that splits an
existing segment at a surface waypoint and connects a settlement to the new
junction node.

This addresses every part of the request: terrain adaptation, curves,
switchbacks, obstacle avoidance and real branches. It costs more search states
(up to eight headings per cell), which is acceptable because the pathfinder
already runs asynchronously and the terrain probes are cached.

### C. Several candidate routes scored for aesthetics

Generate a direct route, a contour route and a low-cost route, then score them.
This can produce the best-looking result but multiplies pathfinding cost,
makes the result harder to explain and is harder to keep deterministic. It is
not chosen for the first version.

## Design

### 1. Terrain cost field

Add `planning/TerrainCostField.kt`. It wraps a `TerrainSampler` and caches
`TerrainMetrics` per grid cell:

- `height`: `sampleSurfaceHeight`;
- `floor`: `sampleFloorHeight`;
- `water`: `floor < seaLevel`;
- `biome`: `sampleBiomeKind`;
- `relief`: maximum minus minimum height in a ring of eight probes at
  `TERRAIN_PROBE_RADIUS = 6` blocks;
- `slope`: maximum absolute height difference from the centre divided by the
  probe radius;
- `ravine`: average ring height minus centre height, clamped at zero;
- `peak`: centre height minus average ring height, clamped at zero.

The cost for entering a cell is:

```text
stepDistance
+ gradePenalty          (grade squared, when the step climbs or descends)
+ reliefPenalty         (relief above a threshold, scaled by terrainReliefAvoidance)
+ ravinePenalty         (ravine depth above 3 blocks)
+ peakPenalty           (peak height above 3 blocks)
+ waterPenalty          (water avoidance strength)
+ biomePenalty          (mountain/badlands)
+ curvaturePenalty      (heading change)
+ roadAvoidancePenalty  (existing network proximity)
```

The strict attempt rejects a step when:

- `abs(dy) > maxStepDy`, where `maxStepDy = max(1, floor(horizontal *
  maxRoadGrade * 1.25))`;
- the target cell is water;
- the target cell is a ravine or peak deeper/higher than
  `TERRAIN_OBSTACLE_DEPTH = 4` and the step would enter or leave it;
- the target chunk is already loaded or the column hits a building box.

`maxRoadGrade` is `maxRoadGradePercent / 100.0`.

A short look-ahead sample one cell beyond the candidate is added to the grade
cost, so the search starts a traverse before a steep section instead of
climbing it head-on.

### 2. Direction-aware A*

`RoadPathfinder` changes its state key from a cell to `(gx, gz, heading)`.
`heading` is `0..7` for the eight grid directions, or `-1` for the start.
`bestG` and the parent links are keyed by the full state. The heuristic stays
octile distance to the goal, so the existing weighted/greedy attempts still
work.

Turn cost uses the dot product between the previous heading and the candidate
heading:

```text
turn = 1 - dot(previous, candidate)   // 0 straight, 2 reversal
curvaturePenalty = turn * curvatureStrength
```

When `enableSwitchbacks` is true and the step climbs (`dy > 0`) with a turn
greater than 90 degrees, the turn penalty is multiplied by `0.35`. This lets
the search use a hairpin when the alternative is a long detour or an
impossible grade, without making ordinary turns free.

The strict attempt uses:

- `allowWater = false`;
- `allowSteep = false`;
- `allowTunnels = false`;
- `maxRoadGrade` active;
- no bridges or tunnels.

If it finds a path, the path is smoothed and returned.

### 3. Fallback policy

If the strict attempt fails, the router tries the existing relaxed behaviour
only when the relevant feature is enabled:

- `allowWater = config.enableBridges`;
- `allowSteep = config.enableMountainTunnels`;
- `allowTunnels = config.enableMountainTunnels`;
- `maxRoadGrade = null` (the old `maxHeightStep` applies);
- the existing two heuristic weights and expansion budget are reused.

If neither `enableBridges` nor `enableMountainTunnels` is set, the segment
fails with a clear reason. A fallback path is not smoothed into the strict
terrain corridor; `ElevationPlanner` keeps its current bridge/tunnel marking.

### 4. Path smoothing

Add `planning/PathSmoother.kt`. After A* and `simplifyCollinear`:

1. For each interior vertex `B` with neighbours `A` and `C`, compute a cut
   distance `min(|AB|, |BC|) * 0.35`, clamped to `MAX_CORNER_CUT = 12`.
2. Replace the corner with a quadratic Bezier from `B + (A-B)*t` to
   `B + (C-B)*t`, using `B` as the control point.
3. Sample the curve at roughly two-block spacing.
4. Reject the rounded corner if any sample is water, a ravine/peak, a building
   box, or violates the per-step grade limit. Keep the original vertex in that
   case.
5. Resample the final path at `max(2.0, step / 2.0)` and simplify with a small
   tolerance.

The smoother is deterministic and never moves a point outside the triangle
formed by the original corner and its neighbours.

### 5. Elevation and grade validation

`ElevationPlanner` keeps its bridge/tunnel logic for fallback paths. For
surface roads it clamps each step to the grade-derived maximum and then applies
the existing smoothing passes.

`PlanValidator` adds a sliding-window check:

```text
for every pair (i, j) with distance >= GRADE_WINDOW (16 blocks):
    abs(y[j] - y[i]) / distance(i, j) <= maxRoadGrade * 1.10
```

This catches a sustained climb that is made of individually small steps. A
failure is reported as `Sustained grade exceeds limit`.

### 6. Real branches

Add `RoadNode.isJunction()` based on `structureType == "junction"`. Junctions
are not settlements: they are skipped by settlement candidate generation,
dominance checks and the settlement count.

Add `RoadNetwork.addJunctionNode(x, y, z)` and
`RoadNetwork.splitSegmentAt(segmentId, waypointIndex)`:

- `splitSegmentAt` requires a READY segment with at least three waypoints;
- the split point must be a surface waypoint (not bridge, tunnel or water);
- the method creates a junction node, replaces the old segment with two READY
  segments, preserves style, width, quality and palette seed, and rebuilds the
  adjacency and edge index;
- the split point must be at least `branchMinLength / 2` from either end.

After the primary and secondary connection passes, `RoadPlanner` runs a branch
pass when `enableBranchRoads` is true:

- consider settlements with active degree below `maxRoadsPerSettlement`;
- find the nearest surface waypoint on a READY segment that is not incident to
  the settlement, within `branchMaxDistance` and at least `branchMinLength`
  away;
- require the branch to meet the existing road at
  `branchMinAngleDegrees` or more, and not to cross another segment;
- skip segments in `protectedSegmentIds`;
- split the segment, then add one planned branch segment from the settlement to
  the junction;
- limit to `maxBranchRoadsPerSettlement` per settlement per pass.

`RoadNetworkManager.buildGoalJunctions` returns only the target junction for a
branch segment, so the path cannot snap to a different junction and leave the
graph endpoint disconnected. Junction nodes have a zero fallback exclusion
radius, so the path can end exactly at the junction.

### 7. Configuration

New fields in `RoadConfig`, all normalized on load:

| Field | Default | Meaning |
| --- | --- | --- |
| `enableTerrainAdaptiveRoads` | `true` | Use the strict terrain-first router and smoother. |
| `maxRoadGradePercent` | `25` | Maximum sustained grade for surface roads. |
| `terrainReliefAvoidance` | `100` | Weight for relief, ravine and peak penalties. |
| `enableSwitchbacks` | `true` | Allow hairpins when climbing. |
| `curveSmoothingPasses` | `2` | Number of corner-rounding passes. |
| `enableBranchRoads` | `true` | Allow T/Y branches onto existing roads. |
| `branchMaxDistance` | `600` | Maximum distance from a settlement to a branch point. |
| `branchMinLength` | `60` | Minimum branch length. |
| `branchMinAngleDegrees` | `30` | Minimum angle between branch and existing road. |
| `maxBranchRoadsPerSettlement` | `1` | Branch limit per settlement per pass. |

Existing configs load with these defaults. `enableTerrainAdaptiveRoads=false`
restores the old pathfinder, bridge/tunnel behaviour and no branch pass.

### 8. Documentation

Update `README.md` (feature list and config table), the wiki pages
`wayweaver/configuration.mdx` and `wayweaver/how-it-works.mdx`, and
`CHANGELOG.md`.

## Test plan

Add synthetic `TerrainSampler` implementations to `CoreTest`:

1. **Cliff detour**: a high wall with a gap. Assert the strict path goes through
   the gap and no waypoint is inside the wall.
2. **Ravine without bridges**: a chasm with no detour. Assert the strict path
   fails when bridges and tunnels are disabled.
3. **Bridge fallback**: the same chasm with `enableBridges=true`. Assert the
   path succeeds and contains a bridge mode.
4. **Grade limit**: a long slope. Assert every 16-block window stays within
   `maxRoadGrade * 1.10`, and that a route around a steep section is longer
   than the straight line.
5. **Switchback**: a hill where the direct climb is too steep but a traversing
   route exists. Assert the path is longer than the straight line and has at
   least one direction reversal.
6. **Branch junction**: two connected settlements and a third settlement beyond
   `maxConnectionDistance` but within `branchMaxDistance` of the existing road.
   Assert a junction node is created, the original segment is split into two,
   and the third settlement has one branch edge.
7. **Branch disabled**: the same setup with `enableBranchRoads=false` creates no
   junction.
8. **Legacy behaviour**: `enableTerrainAdaptiveRoads=false` keeps the existing
   flat-road and water-crossing tests passing.

Existing tests must keep passing. The build is `./gradlew build` with JDK 25.

## Risks and mitigations

- **Search cost**: heading state multiplies states by eight. Terrain metrics are
  cached; the strict attempt uses the existing budget; fallback only runs after
  a failure.
- **Smoothing cuts a corner**: every sample is validated; an invalid corner is
  left sharp.
- **Splitting a segment during planning**: the active generation segment is
  protected; the manager rebuilds the chunk index after planning.
- **Junctions treated as settlements**: all settlement-only paths filter on
  `isJunction()`.
- **Old configs**: new fields have defaults and normalization; the feature flag
  preserves old behaviour.
- **Bridge/tunnel fallback still crosses terrain**: it is allowed only when the
  relevant config flag is enabled and the strict detour failed, and the path is
  marked with the corresponding mode.

## Acceptance criteria

- On a synthetic cliff or ravine, the strict route detours and contains no
  bridge or tunnel.
- With bridges and tunnels disabled, an impossible crossing fails instead of
  crossing.
- With bridges enabled, the same crossing falls back to a bridge.
- Sustained surface grade stays within the configured limit.
- A mountain route shows a longer, turning path instead of a straight ramp.
- A branch creates a real junction node and a connected T/Y segment.
- `./gradlew build` passes.
