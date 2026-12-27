package dev.vornmc.wayweaver.planning

import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.graph.RoadMode
import dev.vornmc.wayweaver.graph.RoadStyle
import dev.vornmc.wayweaver.terrain.TerrainSampler
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class ElevationProfile(val waypoints: IntArray, val elevations: IntArray, val modes: IntArray)

object ElevationPlanner {
    fun plan(
        xzWaypoints: IntArray,
        style: RoadStyle,
        sampler: TerrainSampler,
        startExclusion: Int,
        endExclusion: Int,
        pinnedEndY: Int,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?,
        allowStructures: Boolean = true,
        maxGrade: Double? = null
    ): ElevationProfile {
        val config = RoadConfigStore.config
        val count = xzWaypoints.size / 2
        if (count < 2) return ElevationProfile(xzWaypoints, IntArray(0), IntArray(0))

        val ground = IntArray(count)
        val floor = IntArray(count)
        val water = BooleanArray(count)
        val dist = DoubleArray(count)
        val sea = sampler.seaLevel()

        for (i in 0 until count) {
            val x = xzWaypoints[i * 2]
            val z = xzWaypoints[i * 2 + 1]
            ground[i] = sampler.sampleSurfaceHeight(x, z)
            floor[i] = sampler.sampleFloorHeight(x, z)
            water[i] = floor[i] < sea
            if (i > 0) {
                dist[i] = dist[i - 1] + hypot(
                    (x - xzWaypoints[(i - 1) * 2]).toDouble(),
                    (z - xzWaypoints[(i - 1) * 2 + 1]).toDouble()
                )
            }
        }

        val modes = IntArray(count)
        val y = IntArray(count)
        for (i in 0 until count) y[i] = ground[i]

        val activeStart = max(0, startExclusion) + 4.0
        val activeEnd = dist[count - 1] - (max(0, endExclusion) + 4.0)

        if (allowStructures && config.enableBridges && activeEnd > activeStart + config.minBridgeLength) {
            markWaterBridges(xzWaypoints, ground, floor, water, dist, sea, modes, y, activeStart, activeEnd)
            if (config.enableViaducts) {
                markViaducts(xzWaypoints, ground, dist, modes, y, activeStart, activeEnd)
            }
            markRavineBridges(xzWaypoints, ground, dist, modes, y, activeStart, activeEnd)
        }
        if (allowStructures && config.enableMountainTunnels && activeEnd > activeStart + 16) {
            markTunnels(ground, dist, modes, y, activeStart, activeEnd)
        }

        // Mark remaining water points as plank crossings.
        for (i in 0 until count) {
            if (water[i] && modes[i] == RoadMode.SURFACE) {
                modes[i] = RoadMode.WATER
                y[i] = max(sea, floor[i])
            }
        }

        // Natural roads follow the ground; artificial roads get a gentle envelope.
        if (style == RoadStyle.ARTIFICIAL) {
            levelArtificial(xzWaypoints, ground, floor, water, modes, y, activeStart, activeEnd, sampler)
        }

        smoothSurface(xzWaypoints, modes, y, ground, water, config.maxHeightStep.coerceAtLeast(1), sea, maxGrade)

        if (config.enableRoadTerraces) {
            val grade = (maxGrade ?: (config.maxRoadGradePercent.coerceIn(1, 100) / 100.0)).coerceAtLeast(0.01)
            val minRun = max(config.minRoadTerraceLength, kotlin.math.ceil(1.0 / grade).toInt())
            terraceSurface(modes, y, minRun)
        }

        if (allowStructures && config.enableBridges) {
            markCauseways(xzWaypoints, sampler, ground, dist, modes, y, activeStart, activeEnd)
        }

        if (pinnedEndY != Int.MIN_VALUE && count > 0 && modes[count - 1] == RoadMode.SURFACE) {
            y[count - 1] = pinnedEndY
        }
        // Keep bridges and tunnels continuous and above their endpoints.
        smoothStructureSpans(modes, y)

        return ElevationProfile(xzWaypoints.copyOf(), y, modes)
    }

    private fun markWaterBridges(
        xz: IntArray, ground: IntArray, floor: IntArray, water: BooleanArray,
        dist: DoubleArray, sea: Int, modes: IntArray, y: IntArray,
        activeStart: Double, activeEnd: Double
    ) {
        val config = RoadConfigStore.config
        var i = 0
        while (i < water.size) {
            if (!water[i]) { i++; continue }
            val start = i
            while (i < water.size && water[i]) i++
            val end = i - 1
            val spanLen = dist[end] - dist[start]
            if (spanLen < config.minBridgeLength || dist[start] < activeStart || dist[end] > activeEnd) {
                continue
            }
            if (spanLen > config.maxBridgeLength) continue
            val rimLeft = if (start > 0) ground[start - 1] else sea + 2
            val rimRight = if (end + 1 < ground.size) ground[end + 1] else sea + 2
            val base = max(max(rimLeft, rimRight), sea + 2)
            val arch = min(config.maxBridgeArchHeight.toDouble(), spanLen / 9.0)
            for (k in start..end) {
                val t = if (end > start) (dist[k] - dist[start]) / spanLen else 0.5
                modes[k] = RoadMode.BRIDGE
                y[k] = (base + sin(Math.PI * t) * arch).roundToInt()
            }
        }
    }

    private fun markViaducts(
        xz: IntArray, ground: IntArray, dist: DoubleArray,
        modes: IntArray, y: IntArray, activeStart: Double, activeEnd: Double
    ) {
        val config = RoadConfigStore.config
        val minLen = config.minViaductLength.toDouble()
        val maxLen = config.maxViaductLength.toDouble()
        var i = 1
        while (i < ground.size - 1) {
            if (modes[i] != RoadMode.SURFACE) { i++; continue }
            var bestEnd = -1
            var bestDrop = 0
            var valley = Int.MAX_VALUE
            var end = i + 1
            while (end < ground.size - 1 && dist[end] - dist[i] <= maxLen) {
                if (end > i + 1) valley = min(valley, ground[end - 1])
                val span = dist[end] - dist[i]
                if (span >= minLen && abs(ground[i] - ground[end]) <= config.maxViaductRimDelta) {
                    val drop = min(ground[i], ground[end]) - valley
                    if (drop >= config.minViaductDrop && drop > bestDrop) {
                        bestDrop = drop
                        bestEnd = end
                    }
                }
                end++
            }
            if (bestEnd >= 0 && dist[i] >= activeStart && dist[bestEnd] <= activeEnd) {
                val base = max(ground[i], ground[bestEnd])
                val span = dist[bestEnd] - dist[i]
                val arch = min(config.viaductArchHeight.toDouble(), span / 12.0)
                for (k in i..bestEnd) {
                    val t = if (bestEnd > i) (dist[k] - dist[i]) / span else 0.5
                    modes[k] = RoadMode.BRIDGE
                    y[k] = (base + sin(Math.PI * t) * arch).roundToInt()
                }
                i = bestEnd + 1
            } else {
                i++
            }
        }
    }

    private fun markRavineBridges(
        xz: IntArray, ground: IntArray, dist: DoubleArray,
        modes: IntArray, y: IntArray, activeStart: Double, activeEnd: Double
    ) {
        val config = RoadConfigStore.config
        val minLen = config.minBridgeLength.toDouble()
        val maxLen = config.maxBridgeLength.toDouble()
        var i = 1
        while (i < ground.size - 1) {
            if (modes[i] != RoadMode.SURFACE) { i++; continue }
            val left = ground[i - 1]
            val right = ground[i + 1]
            val drop = max(left, right) - ground[i]
            if (drop < config.minBridgeDrop) { i++; continue }
            val start = i
            var end = i
            while (end + 1 < ground.size && modes[end + 1] == RoadMode.SURFACE &&
                max(left, right) - ground[end + 1] >= config.minBridgeDrop * 0.6
            ) end++
            val spanLen = dist[end] - dist[start - 1]
            if (spanLen in minLen..maxLen && dist[start] >= activeStart && dist[end] <= activeEnd) {
                val base = max(left, right)
                val arch = min(config.maxBridgeArchHeight.toDouble(), spanLen / 10.0)
                for (k in start..end) {
                    val t = if (end > start) (dist[k] - dist[start]) / (dist[end] - dist[start]) else 0.5
                    modes[k] = RoadMode.BRIDGE
                    y[k] = (base + sin(Math.PI * t) * arch).roundToInt()
                }
            }
            i = end + 1
        }
    }

    private fun markTunnels(
        ground: IntArray, dist: DoubleArray, modes: IntArray, y: IntArray,
        activeStart: Double, activeEnd: Double
    ) {
        val config = RoadConfigStore.config
        val minHeight = config.minTunnelMountainHeight
        val maxLen = config.maxTunnelLength.toDouble()
        var i = 2
        while (i < ground.size - 2) {
            if (modes[i] != RoadMode.SURFACE) { i++; continue }
            val left = ground[i - 2]
            val right = ground[i + 2]
            if (ground[i] - min(left, right) < minHeight) { i++; continue }
            val start = i
            var end = i
            var peak = ground[i]
            while (end + 1 < ground.size - 1 && modes[end + 1] == RoadMode.SURFACE &&
                ground[end + 1] - min(left, right) >= minHeight * 0.7
            ) {
                end++
                peak = max(peak, ground[end])
            }
            val spanLen = dist[end] - dist[start - 1]
            if (spanLen <= maxLen && dist[start] >= activeStart && dist[end] <= activeEnd) {
                val base = min(left, right) + 2
                val top = max(peak, base + 2)
                for (k in start..end) {
                    val t = if (end > start) (dist[k] - dist[start]) / (dist[end] - dist[start]) else 0.5
                    modes[k] = RoadMode.TUNNEL
                    y[k] = (base + (top - base) * (0.25 + 0.5 * sin(Math.PI * t))).roundToInt().coerceAtMost(ground[k] - 4)
                }
            }
            i = end + 1
        }
    }

    private fun levelArtificial(
        xz: IntArray, ground: IntArray, floor: IntArray, water: BooleanArray,
        modes: IntArray, y: IntArray, activeStart: Double, activeEnd: Double, sampler: TerrainSampler
    ) {
        val config = RoadConfigStore.config
        val radius = max(1, config.roadWidth / 2)
        for (i in 1 until ground.size - 1) {
            if (modes[i] != RoadMode.SURFACE) continue
            val x = xz[i * 2]
            val z = xz[i * 2 + 1]
            var envelope = ground[i]
            for (r in 1..radius) {
                envelope = max(envelope, sampler.sampleExactHeight(x + r, z))
                envelope = max(envelope, sampler.sampleExactHeight(x - r, z))
                envelope = max(envelope, sampler.sampleExactHeight(x, z + r))
                envelope = max(envelope, sampler.sampleExactHeight(x, z - r))
            }
            y[i] = max(ground[i], min(ground[i] + 2, envelope))
        }
    }

    private fun smoothSurface(
        xz: IntArray, modes: IntArray, y: IntArray, ground: IntArray, water: BooleanArray,
        maxStep: Int, sea: Int, maxGrade: Double?
    ) {
        fun limit(i: Int, previous: Int): Int {
            if (maxGrade == null) return maxStep
            val horizontal = hypot(
                (xz[i * 2] - xz[previous * 2]).toDouble(),
                (xz[i * 2 + 1] - xz[previous * 2 + 1]).toDouble()
            )
            return min(maxStep, max(1, kotlin.math.floor(horizontal * maxGrade * 1.25).toInt()))
        }
        for (i in 1 until y.size) {
            if (modes[i] != RoadMode.SURFACE || modes[i - 1] != RoadMode.SURFACE) continue
            val step = limit(i, i - 1)
            y[i] = y[i].coerceIn(y[i - 1] - step, y[i - 1] + step)
        }
        for (i in y.size - 2 downTo 0) {
            if (modes[i] != RoadMode.SURFACE || modes[i + 1] != RoadMode.SURFACE) continue
            val step = limit(i, i + 1)
            y[i] = y[i].coerceIn(y[i + 1] - step, y[i + 1] + step)
        }
        for (i in y.indices) {
            if (modes[i] == RoadMode.SURFACE && !water[i]) y[i] = max(y[i], ground[i])
            if (modes[i] == RoadMode.WATER) y[i] = max(y[i], sea)
        }
    }

    private fun terraceSurface(modes: IntArray, y: IntArray, minRun: Int) {
        val desired = y.copyOf()
        var i = 0
        while (i < y.size) {
            if (modes[i] != RoadMode.SURFACE) { i++; continue }
            var end = i
            while (end + 1 < y.size && modes[end + 1] == RoadMode.SURFACE) end++
            var level = desired[i]
            var run = 0
            for (k in i..end) {
                if (run >= minRun) {
                    if (desired[k] > level) {
                        level++
                        run = 0
                    } else if (desired[k] < level) {
                        level--
                        run = 0
                    }
                }
                y[k] = level
                run++
            }
            i = end + 1
        }
    }

    private fun markCauseways(
        xz: IntArray, sampler: TerrainSampler, ground: IntArray, dist: DoubleArray,
        modes: IntArray, y: IntArray, activeStart: Double, activeEnd: Double
    ) {
        val config = RoadConfigStore.config
        if (!config.enableViaducts) return
        val maxFill = config.maxRoadFillDepth
        val half = max(1, config.roadWidth / 2)
        val deep = BooleanArray(ground.size)
        for (i in ground.indices) {
            if (modes[i] != RoadMode.SURFACE) continue
            val x = xz[i * 2]
            val z = xz[i * 2 + 1]
            var low = ground[i]
            low = min(low, sampler.sampleSurfaceHeight(x + half, z))
            low = min(low, sampler.sampleSurfaceHeight(x - half, z))
            low = min(low, sampler.sampleSurfaceHeight(x, z + half))
            low = min(low, sampler.sampleSurfaceHeight(x, z - half))
            deep[i] = y[i] - low > maxFill
        }
        var i = 0
        while (i < ground.size) {
            if (!deep[i]) { i++; continue }
            val start = i
            while (i + 1 < ground.size && deep[i + 1]) i++
            val end = i
            val spanLen = dist[end] - dist[start]
            if (spanLen >= config.minBridgeLength &&
                dist[start] >= activeStart && dist[end] <= activeEnd
            ) {
                for (k in start..end) modes[k] = RoadMode.BRIDGE
            }
            i++
        }
    }

    private fun smoothStructureSpans(modes: IntArray, y: IntArray) {
        var i = 0
        while (i < modes.size) {
            if (modes[i] != RoadMode.BRIDGE) { i++; continue }
            val start = i
            while (i < modes.size && modes[i] == RoadMode.BRIDGE) i++
            val end = i - 1
            if (end - start >= 2) {
                val startY = if (start > 0) y[start - 1] else y[start]
                val endY = if (end + 1 < y.size) y[end + 1] else y[end]
                val span = end - start + 2
                for (k in start..end) {
                    val t = (k - start + 1).toDouble() / span
                    y[k] = (startY + (endY - startY) * t).roundToInt()
                }
            }
        }
    }
}

object PlanValidator {
    private const val GRADE_WINDOW = 16.0

    fun validate(
        plan: PathPlan,
        style: RoadStyle,
        startX: Int, startZ: Int, endX: Int, endZ: Int,
        startExclusion: Int, endExclusion: Int,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?,
        strictTerrain: Boolean = false
    ): String? {
        val count = plan.waypoints.size / 2
        if (count < 2) return "Path has fewer than two waypoints"
        if (plan.elevations.size != count) return "Elevation profile length mismatch"
        if (plan.modes.size != count) return "Mode profile length mismatch"
        val config = RoadConfigStore.config
        val maxStep = max(2, config.maxHeightStep * 2)
        for (i in 1 until count) {
            if (plan.modes[i] == RoadMode.SURFACE && plan.modes[i - 1] == RoadMode.SURFACE) {
                if (abs(plan.elevations[i] - plan.elevations[i - 1]) > maxStep) {
                    return "Surface slope exceeds limit at $i: ${plan.elevations[i - 1]} -> ${plan.elevations[i]} (${plan.waypoints[(i - 1) * 2]},${plan.waypoints[(i - 1) * 2 + 1]}) -> (${plan.waypoints[i * 2]},${plan.waypoints[i * 2 + 1]})"
                }
            }
        }
        if (strictTerrain) {
            if (plan.modes.any { it != RoadMode.SURFACE }) {
                return "Strict route contains a water, bridge or tunnel crossing"
            }
            val grade = config.maxRoadGradePercent.coerceIn(1, 100) / 100.0
            val pathDistance = DoubleArray(count)
            for (i in 1 until count) {
                pathDistance[i] = pathDistance[i - 1] + hypot(
                    (plan.waypoints[i * 2] - plan.waypoints[(i - 1) * 2]).toDouble(),
                    (plan.waypoints[i * 2 + 1] - plan.waypoints[(i - 1) * 2 + 1]).toDouble()
                )
            }
            var i = 0
            while (i < count) {
                if (plan.modes[i] != RoadMode.SURFACE) { i++; continue }
                var j = i + 1
                while (j < count) {
                    if (plan.modes[j] == RoadMode.SURFACE) {
                        val dist = pathDistance[j] - pathDistance[i]
                        if (dist >= GRADE_WINDOW && abs(plan.elevations[j] - plan.elevations[i]) / dist > grade * 1.10) {
                            return "Sustained grade exceeds limit"
                        }
                    }
                    j++
                }
                i++
            }
        }
        if (blockedChunks != null) {
            for (i in 0 until count) {
                val x = plan.waypoints[i * 2]
                val z = plan.waypoints[i * 2 + 1]
                val endpointChunk = (x shr 4) == (endX shr 4) && (z shr 4) == (endZ shr 4)
                if (!endpointChunk && blockedChunks(x shr 4, z shr 4)) return "Path crosses a loaded chunk"
            }
        }
        if (buildingBoxes != null) {
            for (i in 0 until count) {
                val x = plan.waypoints[i * 2]
                val z = plan.waypoints[i * 2 + 1]
                if ((x - startX) * (x - startX) + (z - startZ) * (z - startZ) < 64) continue
                if ((x - endX) * (x - endX) + (z - endZ) * (z - endZ) < 64) continue
                if (RoadPathfinder.hitsBuildingBox(x, z, config.buildingAvoidanceMargin, buildingBoxes, startX, startZ, endX, endZ)) {
                    return "Path crosses a building"
                }
            }
        }
        return null
    }
}
