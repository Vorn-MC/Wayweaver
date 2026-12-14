package dev.vornmc.wayweaver.planning

import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.graph.RoadStyle
import dev.vornmc.wayweaver.math.Geometry
import dev.vornmc.wayweaver.terrain.TerrainSampler
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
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
        return if (config.enableTerrainAdaptiveRoads) {
            findTerrainAdaptive(
                sampler, style, startX, startZ, endX, endZ, startExclusion, endExclusion,
                roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
            )
        } else {
            findLegacy(
                sampler, style, startX, startZ, endX, endZ, startExclusion, endExclusion,
                roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
            )
        }
    }

    private fun findLegacy(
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
        checkBlockedEndpoints(startX, startZ, endX, endZ, startExclusion, endExclusion, goalJunctions, blockedChunks)?.let {
            return PathOutcome(null, it)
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
        return finishPlan(
            attempt, style, sampler, startX, startZ, endX, endZ,
            startExclusion, endExclusion, roadAvoidance, goalJunctions, blockedChunks, buildingBoxes,
            strict = false, maxGrade = null
        )
    }

    private fun findTerrainAdaptive(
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
        val maxGrade = config.maxRoadGradePercent.coerceIn(1, 100) / 100.0
        checkBlockedEndpoints(startX, startZ, endX, endZ, startExclusion, endExclusion, goalJunctions, blockedChunks)?.let {
            return PathOutcome(null, it)
        }

        val budget = config.pathfindingMaxExpansions.coerceAtLeast(100)
        var attempt = runStrictAStar(
            sampler, step, startX, startZ, endX, endZ, maxGrade,
            budget, 1.15, roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
        )
        if (attempt.path == null && !Thread.currentThread().isInterrupted) {
            attempt = runStrictAStar(
                sampler, step, startX, startZ, endX, endZ, maxGrade,
                (budget * 3L / 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), 2.2,
                roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
            )
        }

        var strictFailure = attempt.failureReason
        val strictPath = attempt.path
        var strictOutcome: PathOutcome? = null
        if (strictPath != null && strictPath.size >= 2) {
            strictOutcome = finishPlan(
                attempt, style, sampler, startX, startZ, endX, endZ,
                startExclusion, endExclusion, roadAvoidance, goalJunctions, blockedChunks, buildingBoxes,
                strict = true, maxGrade = maxGrade
            )
            if (strictOutcome.plan == null) strictFailure = strictOutcome.failureReason
        }

        if (config.enableSwitchbacks) {
            val switchbackGrade = config.switchbackGradePercent.coerceIn(1, 100) / 100.0
            val switchbackStep = max(step, config.switchbackStepSize.coerceIn(2, 16))
            val strictPlan = strictOutcome?.plan
            val shouldTry = strictPlan == null || (
                abs(strictPlan.elevations.last() - strictPlan.elevations.first()) >= config.minSwitchbackClimb &&
                    routeGrade(strictPlan) > switchbackGrade * 1.05
                )
            if (shouldTry && (switchbackGrade < maxGrade || switchbackStep > step)) {
                var switchbackAttempt = runStrictAStar(
                    sampler, switchbackStep, startX, startZ, endX, endZ, switchbackGrade,
                    budget, 1.3, roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
                )
                if (switchbackAttempt.path == null && !Thread.currentThread().isInterrupted) {
                    switchbackAttempt = runStrictAStar(
                        sampler, switchbackStep, startX, startZ, endX, endZ, switchbackGrade,
                        (budget * 3L / 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), 2.5,
                        roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
                    )
                }
                if (switchbackAttempt.path != null && switchbackAttempt.path.size >= 2) {
                    val switchbackOutcome = finishPlan(
                        switchbackAttempt, style, sampler, startX, startZ, endX, endZ,
                        startExclusion, endExclusion, roadAvoidance, goalJunctions, blockedChunks, buildingBoxes,
                        strict = true, maxGrade = switchbackGrade, step = switchbackStep
                    )
                    val switchbackPlan = switchbackOutcome.plan
                    if (switchbackPlan != null) {
                        val strictLength = strictPlan?.let { planLength(it) } ?: 0.0
                        val switchbackLength = planLength(switchbackPlan)
                        if (strictPlan == null || switchbackLength <= strictLength * 3.0) {
                            return switchbackOutcome
                        }
                    }
                }
                val synthetic = buildSwitchbackPath(
                    sampler, startX, startZ, endX, endZ, switchbackGrade,
                    config.maxSwitchbackAmplitude
                )
                if (synthetic != null) {
                    val syntheticPoints = (0 until synthetic.size / 2).map { i ->
                        intArrayOf(synthetic[i * 2], synthetic[i * 2 + 1])
                    }
                    val syntheticOutcome = finishPlan(
                        AStarAttempt(syntheticPoints, null, null), style, sampler,
                        startX, startZ, endX, endZ, startExclusion, endExclusion,
                        roadAvoidance, goalJunctions, blockedChunks, buildingBoxes,
                        strict = true, maxGrade = switchbackGrade, step = switchbackStep
                    )
                    val syntheticPlan = syntheticOutcome.plan
                    if (syntheticPlan != null) {
                        val strictLength = strictPlan?.let { planLength(it) } ?: 0.0
                        if (strictPlan == null || planLength(syntheticPlan) <= strictLength * 3.0) {
                            return syntheticOutcome
                        }
                    }
                }
            }
        }

        if (strictOutcome?.plan != null) return strictOutcome

        if (!config.enableBridges && !config.enableMountainTunnels) {
            return PathOutcome(
                null,
                strictFailure?.let { "$it; terrain-only route unavailable and bridges/tunnels are disabled" }
                    ?: "No terrain-only route and bridges/tunnels are disabled"
            )
        }

        val maxHeightStep = config.maxHeightStep.coerceAtLeast(1)
        var fallback = runAStar(
            sampler, style, step, startX, startZ, endX, endZ,
            startExclusion, endExclusion, maxHeightStep, config.enableMountainTunnels,
            config.enableBridges, false, budget, 3.2,
            roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
        )
        if (fallback.path == null && !Thread.currentThread().isInterrupted) {
            fallback = runAStar(
                sampler, style, step, startX, startZ, endX, endZ,
                startExclusion, endExclusion, maxHeightStep, config.enableMountainTunnels,
                config.enableBridges, true,
                (budget * 3L / 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), 5.5,
                roadAvoidance, goalJunctions, blockedChunks, buildingBoxes
            )
        }
        val fallbackPath = fallback.path
        if (fallbackPath == null || fallbackPath.size < 2) {
            return PathOutcome(
                null,
                fallback.failureReason ?: "No route found after terrain-only attempt"
            )
        }
        return finishPlan(
            fallback, style, sampler, startX, startZ, endX, endZ,
            startExclusion, endExclusion, roadAvoidance, goalJunctions, blockedChunks, buildingBoxes,
            strict = false, maxGrade = null
        )
    }

    private fun buildSwitchbackPath(
        sampler: TerrainSampler,
        startX: Int, startZ: Int, endX: Int, endZ: Int,
        targetGrade: Double, maxAmplitude: Int
    ): IntArray? {
        val config = RoadConfigStore.config
        val dx = (endX - startX).toDouble()
        val dz = (endZ - startZ).toDouble()
        val direct = hypot(dx, dz)
        if (direct < 24.0) return null
        val startY = sampler.sampleSurfaceHeight(startX, startZ)
        val endY = sampler.sampleSurfaceHeight(endX, endZ)
        val gain = abs(endY - startY)
        if (gain < config.minSwitchbackClimb) return null
        val required = gain / targetGrade
        if (required <= direct * 1.08) return null
        val factor = required / direct
        val waveArg = direct * sqrt(max(0.0, factor * factor - 1.0)) / (2.0 * Math.PI * maxAmplitude)
        val waves = ceil(waveArg).toInt().coerceIn(1, 6)
        val amplitude = direct * sqrt(max(0.0, factor * factor - 1.0)) / (2.0 * Math.PI * waves)
        if (amplitude < 2.0) return null
        val samples = max(24, ceil(direct * 1.25).toInt())
        val out = ArrayList<Int>(samples * 2)
        var previousX = Int.MIN_VALUE
        var previousZ = Int.MIN_VALUE
        var previousY = Int.MIN_VALUE
        for (i in 0..samples) {
            val t = i.toDouble() / samples
            val offset = amplitude * sin(2.0 * Math.PI * waves * t)
            val x = (startX + dx * t - dz / direct * offset).roundToInt()
            val z = (startZ + dz * t + dx / direct * offset).roundToInt()
            if (x == previousX && z == previousZ) continue
            if (sampler.sampleExactFloorHeight(x, z) < sampler.seaLevel()) return null
            val y = sampler.sampleSurfaceHeight(x, z)
            if (previousY != Int.MIN_VALUE && abs(y - previousY) > max(4, config.maxHeightStep * 2)) return null
            out.add(x)
            out.add(z)
            previousX = x
            previousZ = z
            previousY = y
        }
        if (out.size < 6) return null
        out[0] = startX
        out[1] = startZ
        out[out.size - 2] = endX
        out[out.size - 1] = endZ
        return out.toIntArray()
    }

    private fun routeGrade(plan: PathPlan): Double {
        if (plan.waypoints.size < 4) return 0.0
        var length = 0.0
        for (i in 1 until plan.waypoints.size / 2) {
            length += hypot(
                (plan.waypoints[i * 2] - plan.waypoints[(i - 1) * 2]).toDouble(),
                (plan.waypoints[i * 2 + 1] - plan.waypoints[(i - 1) * 2 + 1]).toDouble()
            )
        }
        if (length < 1.0) return 0.0
        return abs(plan.elevations.last() - plan.elevations.first()) / length
    }

    private fun planLength(plan: PathPlan): Double {
        var length = 0.0
        for (i in 1 until plan.waypoints.size / 2) {
            length += hypot(
                (plan.waypoints[i * 2] - plan.waypoints[(i - 1) * 2]).toDouble(),
                (plan.waypoints[i * 2 + 1] - plan.waypoints[(i - 1) * 2 + 1]).toDouble()
            )
        }
        return length
    }

    private fun checkBlockedEndpoints(
        startX: Int, startZ: Int, endX: Int, endZ: Int,
        startExclusion: Int, endExclusion: Int,
        goalJunctions: Map<Long, IntArray>?,
        blockedChunks: ((Int, Int) -> Boolean)?
    ): String? {
        if (blockedChunks == null) return null
        val dist = hypot((endX - startX).toDouble(), (endZ - startZ).toDouble())
        if (dist <= 1.0) return null
        val ux = (endX - startX) / dist
        val uz = (endZ - startZ) / dist
        val csx = startX + Math.round(ux * max(0, startExclusion)).toInt()
        val csz = startZ + Math.round(uz * max(0, startExclusion)).toInt()
        if (blockedChunks(csx shr 4, csz shr 4)) return "Start chunk already loaded"
        if (goalJunctions.isNullOrEmpty()) {
            val cex = endX - Math.round(ux * max(0, endExclusion)).toInt()
            val cez = endZ - Math.round(uz * max(0, endExclusion)).toInt()
            if (blockedChunks(cex shr 4, cez shr 4)) return "End chunk already loaded"
        }
        return null
    }

    private fun finishPlan(
        attempt: AStarAttempt,
        style: RoadStyle,
        sampler: TerrainSampler,
        startX: Int, startZ: Int, endX: Int, endZ: Int,
        startExclusion: Int, endExclusion: Int,
        roadAvoidance: Map<Long, Byte>?,
        goalJunctions: Map<Long, IntArray>?,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?,
        strict: Boolean,
        maxGrade: Double?,
        step: Int = effectiveStepSize()
    ): PathOutcome {
        val path = attempt.path ?: return PathOutcome(null, attempt.failureReason ?: "No path found")
        if (path.size < 2) return PathOutcome(null, "Empty path")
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
        if (strict && maxGrade != null) {
            xz = PathSmoother.smooth(
                xz, sampler, step, maxGrade,
                RoadConfigStore.config.curveSmoothingPasses,
                blockedChunks, buildingBoxes, startX, startZ, finalEndX, finalEndZ
            )
            xz = Geometry.resample(xz, 1.0)
        } else {
            xz = Geometry.resample(xz, 1.0)
        }
        if (snapped && xz.size >= 2) {
            xz[xz.size - 2] = finalEndX
            xz[xz.size - 1] = finalEndZ
        }

        val profile = ElevationPlanner.plan(
            xz, style, sampler, startExclusion, finalEndExclusion, pinnedEndY,
            blockedChunks, buildingBoxes, allowStructures = !strict, maxGrade = maxGrade
        )
        val plan = PathPlan(profile.waypoints, profile.elevations, profile.modes, snapped)
        val validation = PlanValidator.validate(
            plan, style, startX, startZ, finalEndX, finalEndZ,
            startExclusion, finalEndExclusion, blockedChunks, buildingBoxes, strict
        )
        return if (validation != null) PathOutcome(null, validation) else PathOutcome(plan, "")
    }

    private data class SearchState(val cell: Long, val heading: Int)

    private data class StrictNode(
        val gx: Int, val gz: Int, val heading: Int,
        val g: Double, val f: Double, val parent: SearchState?
    )

    private fun runStrictAStar(
        sampler: TerrainSampler,
        step: Int,
        startX: Int, startZ: Int, endX: Int, endZ: Int,
        maxGrade: Double,
        budget: Int,
        heuristicWeight: Double,
        roadAvoidance: Map<Long, Byte>?,
        goalJunctions: Map<Long, IntArray>?,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?
    ): AStarAttempt {
        val config = RoadConfigStore.config
        val startGx = Math.floorDiv(startX, step)
        val startGz = Math.floorDiv(startZ, step)
        val endGx = Math.floorDiv(endX, step)
        val endGz = Math.floorDiv(endZ, step)
        val endKey = Geometry.packXZ(endGx, endGz)
        val field = TerrainCostField(sampler, step)

        val open = PriorityQueue<StrictNode>(compareBy { it.f })
        val bestG = HashMap<SearchState, Double>()
        val nodes = HashMap<SearchState, StrictNode>()
        val startState = SearchState(Geometry.packXZ(startGx, startGz), -1)
        val startNode = StrictNode(startGx, startGz, -1, 0.0, 0.0, null)
        open.add(startNode)
        nodes[startState] = startNode
        bestG[startState] = 0.0

        var expansions = 0
        var goalState: SearchState? = null
        var junctionTarget: IntArray? = null

        while (open.isNotEmpty() && expansions < budget) {
            if (Thread.currentThread().isInterrupted) return AStarAttempt(null, null, "Interrupted")
            val cur = open.poll()
            val curState = SearchState(Geometry.packXZ(cur.gx, cur.gz), cur.heading)
            if (cur.g > bestG.getOrDefault(curState, Double.MAX_VALUE) + 1e-9) continue
            expansions++
            val curKey = curState.cell
            if (curKey == endKey || (goalJunctions != null && goalJunctions.containsKey(curKey))) {
                goalState = curState
                junctionTarget = if (curKey != endKey) goalJunctions?.get(curKey) else null
                break
            }

            for (d in 0 until 8) {
                val ngx = cur.gx + DX[d]
                val ngz = cur.gz + DZ[d]
                val diagonal = d >= 4
                if (!field.isStrictStepAllowed(
                        cur.gx, cur.gz, ngx, ngz, diagonal, maxGrade,
                        startGx, startGz, endGx, endGz
                    )
                ) continue
                val nx = ngx * step
                val nz = ngz * step
                val nKey = Geometry.packXZ(ngx, ngz)
                val isGoal = nKey == endKey || goalJunctions?.containsKey(nKey) == true
                if (!isGoal && blockedChunks != null && blockedChunks(nx shr 4, nz shr 4)) continue
                if (buildingBoxes != null && hitsBuildingBox(
                        nx, nz, config.buildingAvoidanceMargin, buildingBoxes, startX, startZ, endX, endZ
                    )
                ) continue
                val cost = field.stepCost(
                    cur.gx, cur.gz, ngx, ngz, d, cur.heading, diagonal,
                    config, roadAvoidance, isGoal
                )
                val nextState = SearchState(nKey, d)
                val ng = cur.g + cost
                if (ng >= bestG.getOrDefault(nextState, Double.MAX_VALUE)) continue
                val h = heuristic(ngx, ngz, endGx, endGz, step, goalJunctions, heuristicWeight, false)
                val node = StrictNode(ngx, ngz, d, ng, ng + h, curState)
                bestG[nextState] = ng
                nodes[nextState] = node
                open.add(node)
            }
        }

        if (goalState == null) {
            return AStarAttempt(
                null, null,
                if (expansions >= budget) "Expansion budget exhausted" else "No terrain-only path found"
            )
        }

        val path = ArrayList<IntArray>()
        var state: SearchState? = goalState
        while (state != null) {
            val node = nodes[state] ?: break
            path.add(intArrayOf(node.gx * step, node.gz * step))
            state = node.parent
        }
        path.reverse()
        if (path.isEmpty()) return AStarAttempt(null, null, "Empty path")
        path[0] = intArrayOf(startX, startZ)
        path[path.size - 1] = intArrayOf(junctionTarget?.get(0) ?: endX, junctionTarget?.get(2) ?: endZ)
        return AStarAttempt(path, junctionTarget, null)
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
                val isGoal = nKey == endKey || goalJunctions?.containsKey(nKey) == true
                if (!isGoal && blockedChunks != null && blockedChunks(nx shr 4, nz shr 4)) continue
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
