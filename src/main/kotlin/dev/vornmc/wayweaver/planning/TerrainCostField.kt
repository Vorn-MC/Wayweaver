package dev.vornmc.wayweaver.planning

import dev.vornmc.wayweaver.config.RoadConfig
import dev.vornmc.wayweaver.math.Geometry
import dev.vornmc.wayweaver.terrain.BiomeKind
import dev.vornmc.wayweaver.terrain.TerrainSampler
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class TerrainMetrics(
    val height: Int,
    val floor: Int,
    val water: Boolean,
    val biome: BiomeKind,
    val relief: Int,
    val slope: Double,
    val ravine: Int,
    val peak: Int
)

/**
 * Caches the terrain probes used by the strict router. The field is local to a
 * single pathfinding attempt, so no cross-thread locking is required.
 */
class TerrainCostField(private val sampler: TerrainSampler, val step: Int) {
    private val cache = HashMap<Long, TerrainMetrics>()

    fun cellX(gx: Int): Int = gx * step
    fun cellZ(gz: Int): Int = gz * step

    fun metrics(gx: Int, gz: Int): TerrainMetrics {
        val key = Geometry.packXZ(gx, gz)
        cache[key]?.let { return it }
        val x = cellX(gx)
        val z = cellZ(gz)
        val height = sampler.sampleSurfaceHeight(x, z)
        val floor = sampler.sampleFloorHeight(x, z)
        var minRing = height
        var maxRing = height
        var sum = 0.0
        var maxDiff = 0
        var probes = 0
        for (dx in intArrayOf(-PROBE_RADIUS, 0, PROBE_RADIUS)) {
            for (dz in intArrayOf(-PROBE_RADIUS, 0, PROBE_RADIUS)) {
                if (dx == 0 && dz == 0) continue
                val h = sampler.sampleSurfaceHeight(x + dx, z + dz)
                minRing = min(minRing, h)
                maxRing = max(maxRing, h)
                sum += h
                maxDiff = max(maxDiff, abs(h - height))
                probes++
            }
        }
        val avg = if (probes == 0) height.toDouble() else sum / probes
        val metrics = TerrainMetrics(
            height = height,
            floor = floor,
            water = floor < sampler.seaLevel(),
            biome = sampler.sampleBiomeKind(x, height, z),
            relief = maxRing - minRing,
            slope = maxDiff.toDouble() / PROBE_RADIUS,
            ravine = max(0, (avg - height).toInt()),
            peak = max(0, (height - avg).toInt())
        )
        cache[key] = metrics
        return metrics
    }

    fun isStrictStepAllowed(
        fromGx: Int, fromGz: Int, toGx: Int, toGz: Int,
        diagonal: Boolean, maxGrade: Double,
        startGx: Int, startGz: Int, endGx: Int, endGz: Int
    ): Boolean {
        val from = metrics(fromGx, fromGz)
        val to = metrics(toGx, toGz)
        if (to.water) return false
        if (from.ravine > TERRAIN_OBSTACLE_DEPTH || from.peak > TERRAIN_OBSTACLE_DEPTH) return false
        if (to.ravine > TERRAIN_OBSTACLE_DEPTH || to.peak > TERRAIN_OBSTACLE_DEPTH) return false
        if (diagonal) {
            val cornerA = metrics(toGx, fromGz)
            val cornerB = metrics(fromGx, toGz)
            if (cornerA.water || cornerB.water) return false
            if (cornerA.ravine > TERRAIN_OBSTACLE_DEPTH || cornerA.peak > TERRAIN_OBSTACLE_DEPTH) return false
            if (cornerB.ravine > TERRAIN_OBSTACLE_DEPTH || cornerB.peak > TERRAIN_OBSTACLE_DEPTH) return false
        }
        val horizontal = if (diagonal) step * Geometry.SQRT2 else step.toDouble()
        val maxDy = max(1, floor(horizontal * maxGrade * 1.25).toInt())
        if (abs(to.height - from.height) > maxDy) return false
        val nearEndpoint = abs(toGx - startGx) <= 2 && abs(toGz - startGz) <= 2 ||
            abs(toGx - endGx) <= 2 && abs(toGz - endGz) <= 2
        if (!nearEndpoint && sideSlopeDelta(toGx, toGz, toGx - fromGx, toGz - fromGz) >= SHEER_SIDE_DELTA) {
            return false
        }
        return true
    }

    private fun sideSlopeDelta(gx: Int, gz: Int, dx: Int, dz: Int): Int {
        val px = -dz
        val pz = dx
        val here = metrics(gx, gz).height
        val left = metrics(gx + px, gz + pz).height
        val right = metrics(gx - px, gz - pz).height
        return max(abs(left - here), abs(right - here))
    }

    fun stepCost(
        fromGx: Int, fromGz: Int, toGx: Int, toGz: Int,
        heading: Int, previousHeading: Int, diagonal: Boolean,
        config: RoadConfig, roadAvoidance: Map<Long, Byte>?, isGoal: Boolean
    ): Double {
        val from = metrics(fromGx, fromGz)
        val to = metrics(toGx, toGz)
        val horizontal = if (diagonal) step * Geometry.SQRT2 else step.toDouble()
        val dy = to.height - from.height
        val grade = abs(dy) / horizontal
        var cost = horizontal
        if (dy != 0) {
            cost += grade * grade * (config.slopeAvoidanceStrength * 0.75 + 6.0)
        }
        val reliefWeight = config.terrainReliefAvoidance * 0.05
        if (to.relief > RELIEF_THRESHOLD) cost += (to.relief - RELIEF_THRESHOLD) * reliefWeight
        if (to.ravine > 3) cost += (to.ravine - 3) * reliefWeight * 1.5
        if (to.peak > 3) cost += (to.peak - 3) * reliefWeight * 1.5
        if (to.water) cost += config.waterAvoidanceStrength * 0.22
        if (to.biome == BiomeKind.MOUNTAIN) cost += config.slopeAvoidanceStrength * 0.10
        if (to.biome == BiomeKind.BADLANDS) cost += 2.0

        val sideDelta = sideSlopeDelta(toGx, toGz, toGx - fromGx, toGz - fromGz)
        if (sideDelta > MILD_SIDE_DELTA) {
            cost += (sideDelta - MILD_SIDE_DELTA) * config.slopeAvoidanceStrength * 0.08
        }

        val lookX = cellX(toGx) + DX[heading] * step
        val lookZ = cellZ(toGz) + DZ[heading] * step
        val lookY = sampler.sampleSurfaceHeight(lookX, lookZ)
        val lookGrade = abs(lookY - to.height) / horizontal
        if (lookGrade > 0.2) cost += lookGrade * lookGrade * config.slopeAvoidanceStrength * 0.5

        if (previousHeading >= 0 && previousHeading != heading) {
            val dot = DX[previousHeading] * DX[heading] + DZ[previousHeading] * DZ[heading]
            val prevLen = if (previousHeading < 4) 1.0 else Geometry.SQRT2
            val curLen = if (heading < 4) 1.0 else Geometry.SQRT2
            val turn = 1.0 - dot / (prevLen * curLen)
            var penalty = turn * max(0.5, config.roadStraightness * 0.012)
            if (config.enableSwitchbacks && dy > 0 && dot < 0) penalty *= 0.35
            cost += penalty
        }

        if (roadAvoidance != null) {
            val prox = roadAvoidance[Geometry.packXZ(toGx, toGz)]
            if (prox != null) {
                if (prox.toInt() == 1) {
                    if (!isGoal) cost += 18.0
                } else if (prox.toInt() == 2) {
                    cost += 4.0
                }
            }
        }
        return cost
    }

    companion object {
        const val PROBE_RADIUS = 6
        const val TERRAIN_OBSTACLE_DEPTH = 4
        private const val RELIEF_THRESHOLD = 4
        private const val MILD_SIDE_DELTA = 4
        private const val SHEER_SIDE_DELTA = 6
        val DX = intArrayOf(1, -1, 0, 0, 1, 1, -1, -1)
        val DZ = intArrayOf(0, 0, 1, -1, 1, -1, 1, -1)
    }
}
