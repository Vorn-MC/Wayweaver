package dev.vornmc.wayweaver.math

import dev.vornmc.wayweaver.graph.SubSegment
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class ProjectionHit(val x: Int, val z: Int, val tA: Double, val tB: Double)

object Geometry {
    const val INV_SQRT2: Double = 0.7071067811865476
    const val SQRT2: Double = 1.4142135623730951

    fun packXZ(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)
    fun unpackX(packed: Long): Int = (packed shr 32).toInt()
    fun unpackZ(packed: Long): Int = packed.toInt()

    fun packChunk(cx: Int, cz: Int): Long = packXZ(cx, cz)
    fun unpackChunkX(packed: Long): Int = unpackX(packed)
    fun unpackChunkZ(packed: Long): Int = unpackZ(packed)

    fun packRegion(rx: Int, rz: Int): Long = packXZ(rx, rz)
    fun unpackRegionX(packed: Long): Int = unpackX(packed)
    fun unpackRegionZ(packed: Long): Int = unpackZ(packed)

    fun mix64(input: Long): Long {
        var z = input
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    fun columnHash(x: Int, z: Int, seed: Int): Long =
        mix64(x * 341873128712L xor z * 132897987541L xor seed.toLong())

    fun pointToSegmentDistSq(px: Double, pz: Double, ax: Double, az: Double, bx: Double, bz: Double): Double {
        val dx = bx - ax
        val dz = bz - az
        val lenSq = dx * dx + dz * dz
        if (lenSq < 1.0e-6) {
            val rx = px - ax
            val rz = pz - az
            return rx * rx + rz * rz
        }
        var t = ((px - ax) * dx + (pz - az) * dz) / lenSq
        t = t.coerceIn(0.0, 1.0)
        val cx = ax + t * dx
        val cz = az + t * dz
        val rx = px - cx
        val rz = pz - cz
        return rx * rx + rz * rz
    }

    fun pointToBoxDistSq(px: Double, pz: Double, minX: Int, minZ: Int, maxX: Int, maxZ: Int): Double {
        val cx = max(minX.toDouble(), min(maxX.toDouble(), px))
        val cz = max(minZ.toDouble(), min(maxZ.toDouble(), pz))
        val dx = px - cx
        val dz = pz - cz
        return dx * dx + dz * dz
    }

    fun segmentIntersectsBox(
        x0: Int, z0: Int, x1: Int, z1: Int,
        minX: Int, minZ: Int, maxX: Int, maxZ: Int
    ): Boolean {
        if (x0 in minX..maxX && z0 in minZ..maxZ) return true
        if (x1 in minX..maxX && z1 in minZ..maxZ) return true
        return segmentsIntersect(x0, z0, x1, z1, minX, minZ, maxX, minZ) ||
            segmentsIntersect(x0, z0, x1, z1, maxX, minZ, maxX, maxZ) ||
            segmentsIntersect(x0, z0, x1, z1, maxX, maxZ, minX, maxZ) ||
            segmentsIntersect(x0, z0, x1, z1, minX, maxZ, minX, minZ)
    }

    private fun orientation(ax: Int, az: Int, bx: Int, bz: Int, cx: Int, cz: Int): Long {
        val value = (bx.toLong() - ax) * (cz.toLong() - az) - (bz.toLong() - az) * (cx.toLong() - ax)
        return value
    }

    private fun onSegment(ax: Int, az: Int, bx: Int, bz: Int, cx: Int, cz: Int): Boolean =
        min(ax, bx) <= cx && cx <= max(ax, bx) && min(az, bz) <= cz && cz <= max(az, bz)

    fun segmentsIntersect(
        ax: Int, az: Int, bx: Int, bz: Int,
        cx: Int, cz: Int, dx: Int, dz: Int
    ): Boolean {
        val o1 = orientation(ax, az, bx, bz, cx, cz)
        val o2 = orientation(ax, az, bx, bz, dx, dz)
        val o3 = orientation(cx, cz, dx, dz, ax, az)
        val o4 = orientation(cx, cz, dx, dz, bx, bz)
        if (((o1 > 0 && o2 < 0) || (o1 < 0 && o2 > 0)) && ((o3 > 0 && o4 < 0) || (o3 < 0 && o4 > 0))) return true
        if (o1 == 0L && onSegment(ax, az, bx, bz, cx, cz)) return true
        if (o2 == 0L && onSegment(ax, az, bx, bz, dx, dz)) return true
        if (o3 == 0L && onSegment(cx, cz, dx, dz, ax, az)) return true
        if (o4 == 0L && onSegment(cx, cz, dx, dz, bx, bz)) return true
        return false
    }

    fun computeHalfWidth(width: Int, cardinal: Boolean): Double {
        val w = max(1, width)
        if (cardinal) return (w - 1) * 0.5 + 0.1
        return when (w) {
            1 -> 0.5 * INV_SQRT2 + 0.08
            2 -> 1.0 * INV_SQRT2 + 0.08
            3 -> 2.0 * INV_SQRT2 + 0.08
            4 -> 2.5 * INV_SQRT2 + 0.08
            5 -> 3.0 * INV_SQRT2 + 0.08
            else -> (w * 0.5 + 0.5) * INV_SQRT2 + 0.08
        }
    }

    fun outerRing(cardinal: Boolean): Double = if (cardinal) 1.05 else SQRT2 + 0.05
    fun isCardinal(x0: Int, z0: Int, x1: Int, z1: Int): Boolean = x0 == x1 || z0 == z1

    /** Closest points between two 2D segments, used to place a crossroads. */
    fun closestMidpointIfNear(a: SubSegment, b: SubSegment, maxDist: Double): ProjectionHit? {
        var bestT = 0.0
        var bestU = 0.0
        var bestD2 = Double.MAX_VALUE
        val steps = 24
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            val ax = a.x0 + (a.x1 - a.x0) * t
            val az = a.z0 + (a.z1 - a.z0) * t
            for (j in 0..steps) {
                val u = j.toDouble() / steps
                val bx = b.x0 + (b.x1 - b.x0) * u
                val bz = b.z0 + (b.z1 - b.z0) * u
                val dx = ax - bx
                val dz = az - bz
                val d2 = dx * dx + dz * dz
                if (d2 < bestD2) {
                    bestD2 = d2
                    bestT = t
                    bestU = u
                }
            }
        }
        if (bestD2 > maxDist * maxDist) return null
        // Refine with a few local iterations.
        var t = bestT
        var u = bestU
        var step = 1.0 / steps
        repeat(8) {
            step *= 0.5
            var localBest = bestD2
            var localT = t
            var localU = u
            for (dt in -1..1) {
                for (du in -1..1) {
                    val nt = (t + dt * step).coerceIn(0.0, 1.0)
                    val nu = (u + du * step).coerceIn(0.0, 1.0)
                    val ax = a.x0 + (a.x1 - a.x0) * nt
                    val az = a.z0 + (a.z1 - a.z0) * nt
                    val bx = b.x0 + (b.x1 - b.x0) * nu
                    val bz = b.z0 + (b.z1 - b.z0) * nu
                    val dx = ax - bx
                    val dz = az - bz
                    val d2 = dx * dx + dz * dz
                    if (d2 < localBest) {
                        localBest = d2
                        localT = nt
                        localU = nu
                    }
                }
            }
            t = localT
            u = localU
            bestD2 = localBest
        }
        val ax = a.x0 + (a.x1 - a.x0) * t
        val az = a.z0 + (a.z1 - a.z0) * t
        val bx = b.x0 + (b.x1 - b.x0) * u
        val bz = b.z0 + (b.z1 - b.z0) * u
        return ProjectionHit(((ax + bx) * 0.5).toInt(), ((az + bz) * 0.5).toInt(), t, u)
    }

    fun pickCornerPostPosition(cx: Int, cz: Int, radius: Int, a: SubSegment, b: SubSegment): IntArray {
        val r = radius + 3
        val candidates = arrayOf(
            intArrayOf(cx + r, cz + r), intArrayOf(cx + r, cz - r),
            intArrayOf(cx - r, cz + r), intArrayOf(cx - r, cz - r)
        )
        for (p in candidates) {
            val da = pointToSegmentDistSq(p[0].toDouble(), p[1].toDouble(), a.x0.toDouble(), a.z0.toDouble(), a.x1.toDouble(), a.z1.toDouble())
            val db = pointToSegmentDistSq(p[0].toDouble(), p[1].toDouble(), b.x0.toDouble(), b.z0.toDouble(), b.x1.toDouble(), b.z1.toDouble())
            if (da > 6.25 && db > 6.25) return p
        }
        return candidates[0]
    }

    /** Removes collinear points; keeps the first and last waypoint. */
    fun simplifyCollinear(points: IntArray, tolerance: Double = 0.8): IntArray {
        val count = points.size / 2
        if (count <= 2) return points.copyOf()
        val out = ArrayList<Int>(points.size)
        out.add(points[0]); out.add(points[1])
        var lastX = points[0]
        var lastZ = points[1]
        for (i in 1 until count - 1) {
            val x = points[i * 2]
            val z = points[i * 2 + 1]
            val nx = points[(i + 1) * 2]
            val nz = points[(i + 1) * 2 + 1]
            val d = pointToSegmentDistSq(x.toDouble(), z.toDouble(), lastX.toDouble(), lastZ.toDouble(), nx.toDouble(), nz.toDouble())
            if (d > tolerance * tolerance) {
                out.add(x); out.add(z)
                lastX = x; lastZ = z
            }
        }
        out.add(points[(count - 1) * 2]); out.add(points[(count - 1) * 2 + 1])
        return out.toIntArray()
    }

    fun resample(points: IntArray, maxSegmentLength: Double): IntArray {
        val count = points.size / 2
        if (count < 2) return points.copyOf()
        val out = ArrayList<Int>()
        fun add(x: Int, z: Int) {
            if (out.size >= 2 && out[out.size - 2] == x && out[out.size - 1] == z) return
            out.add(x)
            out.add(z)
        }
        add(points[0], points[1])
        for (i in 0 until count - 1) {
            val x0 = points[i * 2]
            val z0 = points[i * 2 + 1]
            val x1 = points[(i + 1) * 2]
            val z1 = points[(i + 1) * 2 + 1]
            val len = hypot((x1 - x0).toDouble(), (z1 - z0).toDouble())
            val steps = max(1, kotlin.math.ceil(len / maxSegmentLength).toInt())
            for (s in 1..steps) {
                val t = s.toDouble() / steps
                add((x0 + (x1 - x0) * t).toInt(), (z0 + (z1 - z0) * t).toInt())
            }
        }
        return out.toIntArray()
    }

    fun distance(x0: Int, z0: Int, x1: Int, z1: Int): Double = hypot((x1 - x0).toDouble(), (z1 - z0).toDouble())

    fun angleDot(ax: Double, az: Double, bx: Double, bz: Double): Double {
        val la = sqrt(ax * ax + az * az)
        val lb = sqrt(bx * bx + bz * bz)
        if (la < 1e-9 || lb < 1e-9) return 0.0
        return (ax * bx + az * bz) / (la * lb)
    }

    fun sign(v: Int): Int = if (v > 0) 1 else if (v < 0) -1 else 0
}
