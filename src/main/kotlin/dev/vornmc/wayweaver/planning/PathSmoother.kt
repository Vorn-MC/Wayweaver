package dev.vornmc.wayweaver.planning

import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.math.Geometry
import dev.vornmc.wayweaver.terrain.TerrainSampler
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Rounds hard corners with validated quadratic curves. A corner is only
 * replaced when every sampled point stays on dry, non-obstructed terrain and
 * respects the grade limit.
 */
object PathSmoother {
    private const val MAX_CORNER_CUT = 12.0
    private const val SAMPLE_SPACING = 2.0

    fun smooth(
        input: IntArray,
        sampler: TerrainSampler,
        step: Int,
        maxGrade: Double,
        passes: Int,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?,
        startX: Int, startZ: Int, endX: Int, endZ: Int
    ): IntArray {
        if (input.size < 4) return input.copyOf()
        if (input.size < 6 || passes <= 0) {
            return Geometry.resample(input, max(2.0, step / 2.0))
        }
        val field = TerrainCostField(sampler, max(1, step))
        var points = input.copyOf()
        repeat(passes.coerceAtMost(4)) {
            points = smoothPass(points, field, sampler, maxGrade, blockedChunks, buildingBoxes, startX, startZ, endX, endZ)
        }
        val resampled = Geometry.resample(points, max(2.0, step / 2.0))
        val simplified = Geometry.simplifyCollinear(resampled, 0.65)
        if (pathIsValid(simplified, field, sampler, maxGrade, blockedChunks, buildingBoxes, startX, startZ, endX, endZ)) {
            return simplified
        }
        // Simplification can bridge a wall even when every corner was valid.
        // Fall back to the dense A* path, which was checked step by step.
        return Geometry.resample(input, max(2.0, step / 2.0))
    }

    private fun smoothPass(
        points: IntArray,
        field: TerrainCostField,
        sampler: TerrainSampler,
        maxGrade: Double,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?,
        startX: Int, startZ: Int, endX: Int, endZ: Int
    ): IntArray {
        val count = points.size / 2
        if (count < 3) return points
        val out = ArrayList<Int>(points.size + 16)
        out.add(points[0]); out.add(points[1])
        var previousX = points[0]
        var previousZ = points[1]
        for (i in 1 until count - 1) {
            val ax = points[(i - 1) * 2]
            val az = points[(i - 1) * 2 + 1]
            val bx = points[i * 2]
            val bz = points[i * 2 + 1]
            val cx = points[(i + 1) * 2]
            val cz = points[(i + 1) * 2 + 1]
            val lenAB = Geometry.distance(ax, az, bx, bz)
            val lenBC = Geometry.distance(bx, bz, cx, cz)
            if (lenAB < 3.0 || lenBC < 3.0) {
                out.add(bx); out.add(bz)
                previousX = bx; previousZ = bz
                continue
            }
            val cut = min(min(lenAB, lenBC) * 0.35, MAX_CORNER_CUT)
            val start = lerp(ax, az, bx, bz, cut / lenAB)
            val end = lerp(cx, cz, bx, bz, cut / lenBC)
            val curve = quadratic(start[0], start[1], bx, bz, end[0], end[1])
            if (!validate(curve, previousX, previousZ, field, sampler, maxGrade, blockedChunks, buildingBoxes, startX, startZ, endX, endZ)) {
                out.add(bx); out.add(bz)
                previousX = bx; previousZ = bz
                continue
            }
            for (k in 0 until curve.size / 2) {
                out.add(curve[k * 2]); out.add(curve[k * 2 + 1])
            }
            previousX = end[0]; previousZ = end[1]
        }
        out.add(points[(count - 1) * 2]); out.add(points[(count - 1) * 2 + 1])
        return out.toIntArray()
    }

    private fun pathIsValid(
        points: IntArray,
        field: TerrainCostField,
        sampler: TerrainSampler,
        maxGrade: Double,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?,
        startX: Int, startZ: Int, endX: Int, endZ: Int
    ): Boolean {
        if (points.size < 4) return false
        var px = points[0]
        var pz = points[1]
        var py = sampler.sampleSurfaceHeight(px, pz)
        for (i in 1 until points.size / 2) {
            val x = points[i * 2]
            val z = points[i * 2 + 1]
            val dist = Geometry.distance(px, pz, x, z)
            val samples = max(1, ceil(dist / SAMPLE_SPACING).toInt())
            for (s in 1..samples) {
                val t = s.toDouble() / samples
                val sx = (px + (x - px) * t).roundToInt()
                val sz = (pz + (z - pz) * t).roundToInt()
                if (blockedChunks != null && !isEndpointChunk(sx, sz, endX, endZ) &&
                    blockedChunks(sx shr 4, sz shr 4)
                ) return false
                if (buildingBoxes != null &&
                    RoadPathfinder.hitsBuildingBox(sx, sz, RoadConfigStore.config.buildingAvoidanceMargin, buildingBoxes, startX, startZ, endX, endZ)
                ) return false
                if (sampler.sampleExactFloorHeight(sx, sz) < sampler.seaLevel()) return false
                val metrics = field.metrics(Math.floorDiv(sx, field.step), Math.floorDiv(sz, field.step))
                if (metrics.water) return false
                if (metrics.ravine > TerrainCostField.TERRAIN_OBSTACLE_DEPTH) return false
                if (metrics.peak > TerrainCostField.TERRAIN_OBSTACLE_DEPTH) return false
                val sy = sampler.sampleSurfaceHeight(sx, sz)
                val stepDist = Geometry.distance(px, pz, sx, sz)
                if (stepDist > 0.01 && abs(sy - py) / stepDist > maxGrade * 1.25) return false
                px = sx; pz = sz; py = sy
            }
        }
        return true
    }

    private fun validate(
        curve: IntArray,
        previousX: Int, previousZ: Int,
        field: TerrainCostField,
        sampler: TerrainSampler,
        maxGrade: Double,
        blockedChunks: ((Int, Int) -> Boolean)?,
        buildingBoxes: IntArray?,
        startX: Int, startZ: Int, endX: Int, endZ: Int
    ): Boolean {
        var px = previousX
        var pz = previousZ
        var py = sampler.sampleSurfaceHeight(px, pz)
        for (i in 0 until curve.size / 2) {
            val x = curve[i * 2]
            val z = curve[i * 2 + 1]
            if (blockedChunks != null && !isEndpointChunk(x, z, endX, endZ) &&
                blockedChunks(x shr 4, z shr 4)
            ) return false
            if (buildingBoxes != null &&
                RoadPathfinder.hitsBuildingBox(x, z, RoadConfigStore.config.buildingAvoidanceMargin, buildingBoxes, startX, startZ, endX, endZ)
            ) return false
            if (sampler.sampleExactFloorHeight(x, z) < sampler.seaLevel()) return false
            val metrics = field.metrics(Math.floorDiv(x, field.step), Math.floorDiv(z, field.step))
            if (metrics.water) return false
            if (metrics.ravine > TerrainCostField.TERRAIN_OBSTACLE_DEPTH) return false
            if (metrics.peak > TerrainCostField.TERRAIN_OBSTACLE_DEPTH) return false
            val y = sampler.sampleSurfaceHeight(x, z)
            val dist = Geometry.distance(px, pz, x, z)
            if (dist > 0.01 && abs(y - py) / dist > maxGrade * 1.25) return false
            px = x; pz = z; py = y
        }
        return true
    }

    private fun isEndpointChunk(x: Int, z: Int, endX: Int, endZ: Int): Boolean =
        (x shr 4) == (endX shr 4) && (z shr 4) == (endZ shr 4)

    private fun lerp(ax: Int, az: Int, bx: Int, bz: Int, t: Double): IntArray =
        intArrayOf((ax + (bx - ax) * t).roundToInt(), (az + (bz - az) * t).roundToInt())

    private fun quadratic(ax: Int, az: Int, bx: Int, bz: Int, cx: Int, cz: Int): IntArray {
        val len = Geometry.distance(ax, az, bx, bz) + Geometry.distance(bx, bz, cx, cz)
        val samples = max(3, ceil(len / SAMPLE_SPACING).toInt())
        val out = IntArray(samples * 2)
        for (i in 0 until samples) {
            val t = i.toDouble() / (samples - 1)
            val u = 1.0 - t
            out[i * 2] = (u * u * ax + 2 * u * t * bx + t * t * cx).roundToInt()
            out[i * 2 + 1] = (u * u * az + 2 * u * t * bz + t * t * cz).roundToInt()
        }
        return out
    }
}
