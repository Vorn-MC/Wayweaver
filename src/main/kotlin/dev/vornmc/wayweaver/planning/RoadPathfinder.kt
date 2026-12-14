package dev.vornmc.wayweaver.planning

import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.graph.RoadStyle
import dev.vornmc.wayweaver.math.Geometry
import dev.vornmc.wayweaver.terrain.TerrainSampler
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class PathPlan(
    val waypoints: IntArray,
    val elevations: IntArray,
    val modes: IntArray,
    val snappedToJunction: Boolean
)

data class PathOutcome(val plan: PathPlan?, val failureReason: String)

/**
 * Terrain-aware A* over a coarse grid. The implementation is deliberately
 * deterministic: the same terrain and config always produce the same road.
 */
object RoadPathfinder {
    private val DX = intArrayOf(1, -1, 0, 0, 1, 1, -1, -1)
    private val DZ = intArrayOf(0, 0, 1, -1, 1, -1, 1, -1)
    private const val SQRT2 = 1.4142135623730951

    fun effectiveStepSize(): Int = RoadConfigStore.config.pathfindingStepSize.coerceIn(1, 16)

    fun findRoadPath(
        sampler: TerrainSampler,
        style: RoadStyle,
        startX: Int, startZ: Int, endX: Int, endZ: Int,
        startExclusion: Int, endExclusion: Int,
        roadAvoidance: Map<Long, Byte>?,
        goalJunctions: Map<Long, IntArray>?,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?
    ): PathOutcome {
        val config = RoadConfigStore.config
        val step = effectiveStepSize()
        val maxHeightStep = config.maxHeightStep.coerceAtLeast(1)
        val allowTunnels = config.enableMountainTunnels

        if (blockedChunks != null) {
            val dist = hypot((endX - startX).toDouble(), (endZ - startZ).toDouble())
            if (dist > 1.0) {
                val ux = (endX - startX) / dist
                val uz = (endZ - startZ) / dist
                val csx = startX + Math.round(ux * max(0, startExclusion)).toInt()
                val csz = startZ + Math.round(uz * max(0, startExclusion)).toInt()
                if (blockedChunks(csx shr 4, csz shr 4)) return PathOutcome(null, "Start chunk already loaded")
                if (goalJunctions.isNullOrEmpty()) {
                    val cex = endX - Math.round(ux * max(0, endExclusion)).toInt()
                    val cez = endZ - Math.round(uz * max(0, endExclusion)).toInt()
                    if (blockedChunks(cex shr 4, cez shr 4)) return PathOutcome(null, "End chunk already loaded")
                }
            }
        }

        val budget = config.pathfindingMaxExpansions.coerceAtLeast(100)
        var attempt = runAStar(
            sampler, style, step, startX, startZ, endX, endZ,
            startExclusion, endExclusion, maxHeightStep, allowTunnels,
            true, false, budget, 3.2, roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
        )
        if (attempt.path == null && !Thread.currentThread().isInterrupted) {
            attempt = runAStar(
                sampler, style, step, startX, startZ, endX, endZ,
                startExclusion, endExclusion, maxHeightStep, allowTunnels,
                true, true, (budget * 3L / 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), 5.5,
                roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
            )
        }

        val path = attempt.path
        if (path == null || path.size < 2) {
            return PathOutcome(null, attempt.failureReason ?: "No path found")
        }

        val snapped = attempt.junctionTarget != null
        val finalEndX = attempt.junctionTarget?.get(0) ?: endX
        val finalEndZ = attempt.junctionTarget?.get(2) ?: endZ
        val finalEndExclusion = if (snapped) 0 else endExclusion
        val pinnedEndY = attempt.junctionTarget?.get(1) ?: Int.MIN_VALUE

        var xz = IntArray(path.size * 2)
        for (i in path.indices) {
            xz[i * 2] = path[i][0]
            xz[i * 2 + 1] = path[i][1]
        }
        xz = Geometry.simplifyCollinear(xz, 0.7)
        xz = Geometry.resample(xz, max(2.0, step.toDouble()))
        if (snapped && xz.size >= 2) {
            xz[xz.size - 2] = finalEndX
            xz[xz.size - 1] = finalEndZ
        }

        val profile = ElevationPlanner.plan(
            xz, style, sampler, startExclusion, finalEndExclusion, pinnedEndY, blockedChunks, buildingBoxes
        )
        val plan = PathPlan(profile.waypoints, profile.elevations, profile.modes, snapped)
        val validation = PlanValidator.validate(
            plan, style, startX, startZ, finalEndX, finalEndZ,
            startExclusion, finalEndExclusion, blockedChunks, buildingBoxes
        )
        return if (validation != null) PathOutcome(null, validation) else PathOutcome(plan, "")
    }

    private data class AStarAttempt(val path: List<IntArray>?, val junctionTarget: IntArray?, val failureReason: String?)

    private data class Node(
        val gx: Int, val gz: Int,
        val g: Double, val f: Double,
        val parent: Long, val dir: Int
    )

    private fun runAStar(
        sampler: TerrainSampler,
        style: RoadStyle,
        step: Int,
        startX: Int, startZ: Int, endX: Int, endZ: Int,
        startExclusion: Int, endExclusion: Int,
        maxHeightStep: Int,
        allowTunnels: Boolean,
        allowWater: Boolean,
        greedy: Boolean,
        budget: Int,
        heuristicWeight: Double,
        roadAvoidance: Map<Long, Byte>?,
        goalJunctions: Map<Long, IntArray>?,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?
    ): AStarAttempt {
        val startGx = Math.floorDiv(startX, step)
        val startGz = Math.floorDiv(startZ, step)
        val endGx = Math.floorDiv(endX, step)
        val endGz = Math.floorDiv(endZ, step)
        val startKey = Geometry.packXZ(startGx, startGz)
        val endKey = Geometry.packXZ(endGx, endGz)
        val config = RoadConfigStore.config

        val open = PriorityQueue<Node>(compareBy { it.f })
        val bestG = HashMap<Long, Double>()
        val nodes = HashMap<Long, Node>()
        val startNode = Node(startGx, startGz, 0.0, 0.0, Long.MIN_VALUE, -1)
        open.add(startNode)
        nodes[startKey] = startNode
        bestG[startKey] = 0.0

        var expansions = 0
        var goalKey: Long? = null
        var junctionTarget: IntArray? = null

        while (open.isNotEmpty() && expansions < budget) {
            if (Thread.currentThread().isInterrupted) return AStarAttempt(null, null, "Interrupted")
            val cur = open.poll()
            val curKey = Geometry.packXZ(cur.gx, cur.gz)
            if (cur.g > bestG.getOrDefault(curKey, Double.MAX_VALUE) + 1e-9) continue
            expansions++
            if (curKey == endKey || (goalJunctions != null && goalJunctions.containsKey(curKey))) {
                goalKey = curKey
                junctionTarget = if (curKey != endKey) goalJunctions?.get(curKey) else null
                break
            }

            val curX = cur.gx * step
            val curZ = cur.gz * step
            val curY = sampler.sampleSurfaceHeight(curX, curZ)
            for (d in 0 until 8) {
                val ngx = cur.gx + DX[d]
                val ngz = cur.gz + DZ[d]
                val nKey = Geometry.packXZ(ngx, ngz)
                val nx = ngx * step
                val nz = ngz * step
                if (blockedChunks != null && blockedChunks(nx shr 4, nz shr 4)) continue
                if (buildingBoxes != null && hitsBuildingBox(nx, nz, config.buildingAvoidanceMargin, buildingBoxes, startX, startZ, endX, endZ)) continue

                val ny = sampler.sampleSurfaceHeight(nx, nz)
                val dy = ny - curY
                if (abs(dy) > maxHeightStep) {
                    if (!allowTunnels || abs(dy) > maxHeightStep * 2) continue
                }

                val water = sampler.sampleFloorHeight(nx, nz) < sampler.seaLevel()
                if (water && !allowWater) continue
                val biome = sampler.sampleBiomeKind(nx, ny, nz)

                var cost = if (d < 4) step.toDouble() else step * SQRT2
                cost += abs(dy) * config.slopeAvoidanceStrength * 0.035
                if (water) cost += config.waterAvoidanceStrength * 0.22
                if (biome == dev.vornmc.wayweaver.terrain.BiomeKind.MOUNTAIN) cost += config.slopeAvoidanceStrength * 0.10
                if (biome == dev.vornmc.wayweaver.terrain.BiomeKind.BADLANDS) cost += 2.0
                if (allowTunnels && abs(dy) > maxHeightStep) cost += abs(dy) * 1.5
                if (cur.dir != -1 && cur.dir != d) cost += config.roadStraightness * 0.006
                if (roadAvoidance != null) {
                    val prox = roadAvoidance[nKey]
                    if (prox != null) {
                        if (prox.toInt() == 1) {
                            val isGoal = goalJunctions != null && goalJunctions.containsKey(nKey)
                            if (!isGoal) cost += 18.0
                        } else if (prox.toInt() == 2) cost += 4.0
                    }
                }

                val ng = cur.g + cost
                if (ng >= bestG.getOrDefault(nKey, Double.MAX_VALUE)) continue
                val h = heuristic(ngx, ngz, endGx, endGz, step, goalJunctions, heuristicWeight, greedy)
                val node = Node(ngx, ngz, ng, ng + h, curKey, d)
                bestG[nKey] = ng
                nodes[nKey] = node
                open.add(node)
            }
        }

        if (goalKey == null) {
            return AStarAttempt(null, null, if (expansions >= budget) "Expansion budget exhausted" else "No path found")
        }

        val path = ArrayList<IntArray>()
        var key: Long? = goalKey
        while (key != null && key != Long.MIN_VALUE) {
            val node = nodes[key] ?: break
            path.add(intArrayOf(node.gx * step, node.gz * step))
            key = if (node.parent == Long.MIN_VALUE) null else node.parent
        }
        path.reverse()
        if (path.isEmpty()) return AStarAttempt(null, null, "Empty path")
        path[0] = intArrayOf(startX, startZ)
        path[path.size - 1] = intArrayOf(junctionTarget?.get(0) ?: endX, junctionTarget?.get(2) ?: endZ)
        return AStarAttempt(path, junctionTarget, null)
    }

    private fun heuristic(
        gx: Int, gz: Int, endGx: Int, endGz: Int, step: Int,
        goalJunctions: Map<Long, IntArray>?, weight: Double, greedy: Boolean
    ): Double {
        var best = octile(gx, gz, endGx, endGz, step)
        if (!greedy && goalJunctions != null) {
            for ((_, pt) in goalJunctions) {
                val jgx = Math.floorDiv(pt[0], step)
                val jgz = Math.floorDiv(pt[2], step)
                val d = octile(gx, gz, jgx, jgz, step)
                if (d < best) best = d
            }
        }
        return best * weight
    }

    private fun octile(gx: Int, gz: Int, tx: Int, tz: Int, step: Int): Double {
        val dx = abs(gx - tx)
        val dz = abs(gz - tz)
        val minD = min(dx, dz)
        val maxD = max(dx, dz)
        return (minD * SQRT2 + (maxD - minD)) * step
    }

    fun hitsBuildingBox(
        x: Int, z: Int, pad: Int, boxes: IntArray,
        startX: Int, startZ: Int, endX: Int, endZ: Int
    ): Boolean {
        var i = 0
        while (i + 3 < boxes.size) {
            val minX = boxes[i] - pad
            val minZ = boxes[i + 1] - pad
            val maxX = boxes[i + 2] + pad
            val maxZ = boxes[i + 3] + pad
            if (x in minX..maxX && z in minZ..maxZ) {
                if ((x - startX) * (x - startX) + (z - startZ) * (z - startZ) < 64) {
                    i += 4
                    continue
                }
                if ((x - endX) * (x - endX) + (z - endZ) * (z - endZ) < 64) {
                    i += 4
                    continue
                }
                return true
            }
            i += 4
        }
        return false
    }
}
