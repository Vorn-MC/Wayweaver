package dev.vornmc.wayweaver.graph

import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.math.Geometry
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class RoadStyle {
    ARTIFICIAL,
    NATURAL;

    companion object {
        fun choose(worldSeed: Long, segmentSeed: Long): RoadStyle? {
            val config = RoadConfigStore.config
            val artificial = config.allowArtificialRoads
            val natural = config.allowNaturalRoads
            if (artificial && natural) {
                val pct = config.artificialRoadChancePercent.coerceIn(0, 100)
                val hash = Geometry.mix64(worldSeed xor (segmentSeed * -7046029254386353131L))
                val roll = Math.floorMod((hash xor (hash ushr 32)).toInt(), 100)
                return if (roll < pct) ARTIFICIAL else NATURAL
            }
            return when {
                artificial -> ARTIFICIAL
                natural -> NATURAL
                else -> null
            }
        }
    }
}

enum class RoadStatus { PLANNED, READY, FAILED }

object RoadMode {
    const val SURFACE = 0
    const val TUNNEL = 1
    const val BRIDGE = 2
    const val WATER = 3
}

object Compass {
    const val NORTH = 0
    const val SOUTH = 1
    const val EAST = 2
    const val WEST = 3
}

class RoadNode(
    val id: Long = 0L,
    val x: Int = 0,
    val y: Int = 0,
    val z: Int = 0,
    val structureType: String = "minecraft:village_plains",
    val exits: List<IntArray> = emptyList(),
    val structureBounds: IntArray = IntArray(0),
    val buildingBoxes: IntArray = IntArray(0)
) {
    val hasStreetExits: Boolean get() = exits.isNotEmpty()

    fun isJunction(): Boolean = structureType == "junction"

    fun fallbackExclusionRadius(): Int {
        if (isJunction()) return 0
        if (structureBounds.size == 4) {
            val spanX = structureBounds[2] - structureBounds[0]
            val spanZ = structureBounds[3] - structureBounds[1]
            val r = ceil(hypot(spanX.toDouble(), spanZ.toDouble()) * 0.5).toInt() + 8
            return max(24, min(80, r))
        }
        return RoadConfigStore.config.fallbackExclusion()
    }

    fun overlapsBounds(minX: Int, minZ: Int, maxX: Int, maxZ: Int, pad: Int): Boolean {
        if (structureBounds.size == 4) {
            return structureBounds[0] - pad <= maxX && structureBounds[2] + pad >= minX &&
                structureBounds[1] - pad <= maxZ && structureBounds[3] + pad >= minZ
        }
        val r = fallbackExclusionRadius() + pad
        return x - r <= maxX && x + r >= minX && z - r <= maxZ && z + r >= minZ
    }

    fun intersectsBuildingBox(bx: Int, bz: Int, pad: Int): Boolean {
        var i = 0
        while (i + 3 < buildingBoxes.size) {
            if (bx >= buildingBoxes[i] - pad && bx <= buildingBoxes[i + 2] + pad &&
                bz >= buildingBoxes[i + 1] - pad && bz <= buildingBoxes[i + 3] + pad
            ) return true
            i += 4
        }
        return false
    }

    fun pickExitToward(targetX: Int, targetZ: Int): IntArray? {
        var best: IntArray? = null
        var bestDist = Double.MAX_VALUE
        for (exit in exits) {
            val dx = exit[0] - targetX
            val dz = exit[2] - targetZ
            val d2 = dx.toDouble() * dx + dz.toDouble() * dz
            if (d2 < bestDist) {
                bestDist = d2
                best = exit
            }
        }
        return best
    }

    fun blockX(): Int = x
    fun blockZ(): Int = z
}

class RoadSegment(
    val id: Long = 0L,
    val fromId: Long = 0L,
    val toId: Long = 0L,
    val status: RoadStatus = RoadStatus.PLANNED,
    val style: RoadStyle = RoadStyle.NATURAL,
    val width: Int = 3,
    val quality: Int = 5,
    val paletteSeed: Int = 0,
    val waypoints: IntArray = IntArray(0),
    val elevations: IntArray = IntArray(0),
    val modes: IntArray = IntArray(0),
    val startExclusion: Int = -1,
    val endExclusion: Int = -1,
    val startIsJunction: Boolean = false,
    val endIsJunction: Boolean = false,
    val failureReason: String = ""
) {
    @Transient
    private var cachedLength: Double = -1.0

    @Transient
    private var cachedTunnelLength: Int = -1

    @Transient
    private var cachedBridgeLength: Int = -1

    val totalLength: Double
        get() {
            if (cachedLength < 0) cachedLength = computeLength(waypoints)
            return cachedLength
        }

    val tunnelLengthMeters: Int
        get() {
            if (cachedTunnelLength < 0) cachedTunnelLength = computeModeLength(waypoints, modes, RoadMode.TUNNEL)
            return cachedTunnelLength
        }

    val bridgeLengthMeters: Int
        get() {
            if (cachedBridgeLength < 0) cachedBridgeLength = computeModeLength(waypoints, modes, RoadMode.BRIDGE)
            return cachedBridgeLength
        }

    val isPlanned: Boolean get() = status == RoadStatus.PLANNED
    val isReady: Boolean get() = status == RoadStatus.READY && waypointCount >= 2
    val isFailed: Boolean get() = status == RoadStatus.FAILED
    val waypointCount: Int get() = waypoints.size / 2

    fun hasElevationProfile(): Boolean = elevations.size == waypointCount && waypointCount >= 2
    fun waypointX(index: Int): Int = waypoints[index * 2]
    fun waypointZ(index: Int): Int = waypoints[index * 2 + 1]
    fun waypointY(index: Int): Int = if (index in elevations.indices) elevations[index] else Int.MIN_VALUE
    fun waypointMode(index: Int): Int = if (index in modes.indices) modes[index] else RoadMode.SURFACE
    fun effectiveStartExclusion(default: Int): Int = if (startExclusion >= 0) startExclusion else default
    fun effectiveEndExclusion(default: Int): Int = if (endExclusion >= 0) endExclusion else default

    fun withPath(
        waypoints: IntArray,
        elevations: IntArray,
        modes: IntArray,
        startExclusion: Int,
        endExclusion: Int,
        startIsJunction: Boolean,
        endIsJunction: Boolean
    ): RoadSegment = RoadSegment(
        id, fromId, toId, RoadStatus.READY, style, width, quality, paletteSeed,
        waypoints.copyOf(), elevations.copyOf(), modes.copyOf(),
        startExclusion, endExclusion, startIsJunction, endIsJunction, ""
    )

    fun asFailed(reason: String?): RoadSegment = RoadSegment(
        id, fromId, toId, RoadStatus.FAILED, style, width, quality, paletteSeed,
        IntArray(0), IntArray(0), IntArray(0), -1, -1, false, false,
        reason?.takeIf { it.isNotBlank() } ?: "Unknown"
    )

    private companion object {
        fun computeLength(points: IntArray): Double {
            val count = points.size / 2
            if (count < 2) return 0.0
            var sum = 0.0
            for (i in 0 until count - 1) {
                sum += hypot(
                    (points[(i + 1) * 2] - points[i * 2]).toDouble(),
                    (points[(i + 1) * 2 + 1] - points[i * 2 + 1]).toDouble()
                )
            }
            return sum
        }

        fun computeModeLength(points: IntArray, modes: IntArray, target: Int): Int {
            val count = points.size / 2
            if (count < 2 || modes.size < count) return 0
            var sum = 0.0
            for (i in 0 until count - 1) {
                if (modes[i] == target && modes[i + 1] == target) {
                    sum += hypot(
                        (points[(i + 1) * 2] - points[i * 2]).toDouble(),
                        (points[(i + 1) * 2 + 1] - points[i * 2 + 1]).toDouble()
                    )
                }
            }
            return sum.roundToInt()
        }
    }
}

/** Bitset of generated chunks, 32x32 chunks per region. */
class GeneratedChunkTracker {
    private val regions = ConcurrentHashMap<Long, LongArray>()

    fun mark(cx: Int, cz: Int): Boolean {
        val bits = regions.computeIfAbsent(Geometry.packXZ(cx shr 5, cz shr 5)) { LongArray(16) }
        val idx = (cz and 31) * 32 + (cx and 31)
        val word = idx ushr 6
        val mask = 1L shl (idx and 63)
        synchronized(bits) {
            if ((bits[word] and mask) != 0L) return false
            bits[word] = bits[word] or mask
            return true
        }
    }

    fun isGenerated(cx: Int, cz: Int): Boolean {
        val bits = regions[Geometry.packXZ(cx shr 5, cz shr 5)] ?: return false
        val idx = (cz and 31) * 32 + (cx and 31)
        synchronized(bits) { return (bits[idx ushr 6] and (1L shl (idx and 63))) != 0L }
    }

    fun count(): Int {
        var count = 0
        for (bits in regions.values) {
            synchronized(bits) { for (word in bits) count += java.lang.Long.bitCount(word) }
        }
        return count
    }

    fun snapshotRegions(): Map<Long, LongArray> {
        val out = HashMap<Long, LongArray>()
        for ((k, v) in regions) synchronized(v) { out[k] = v.copyOf() }
        return out
    }

    fun loadRegions(data: Map<Long, LongArray>?) {
        if (data == null) return
        for ((k, v) in data) regions[k] = v.copyOf(16)
    }
}

class RoadNetwork {
    var nextNodeId: Long = 0L
    var nextSegmentId: Long = 0L
    var initialized: Boolean = false
    var nodes: MutableMap<Long, RoadNode> = java.util.concurrent.ConcurrentHashMap()
    var segments: MutableMap<Long, RoadSegment> = java.util.concurrent.ConcurrentHashMap()
    var scannedRegions: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    var generated: GeneratedChunkTracker = GeneratedChunkTracker()
    var frozenCrossroads: MutableList<Crossroad> = ArrayList()

    @Transient
    private var adjacency: MutableMap<Long, MutableSet<Long>> = HashMap()

    @Transient
    private var edgeIndex: MutableMap<Long, Long> = HashMap()

    @Transient
    @Volatile
    var chunkIndex: RoadChunkIndex = RoadChunkIndex.EMPTY
        private set

    fun rebuildRuntime() {
        if (nodes !is java.util.concurrent.ConcurrentHashMap<*, *>) {
            nodes = java.util.concurrent.ConcurrentHashMap(nodes)
        }
        if (segments !is java.util.concurrent.ConcurrentHashMap<*, *>) {
            segments = java.util.concurrent.ConcurrentHashMap(segments)
        }
        if (scannedRegions !is java.util.concurrent.ConcurrentHashMap.KeySetView<*, *>) {
            val copy = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
            copy.addAll(scannedRegions)
            scannedRegions = copy
        }
        adjacency = HashMap()
        edgeIndex = HashMap()
        for (node in nodes.values) adjacency[node.id] = HashSet()
        for (seg in segments.values) {
            edgeIndex[edgeKey(seg.fromId, seg.toId)] = seg.id
            adjacency.getOrPut(seg.fromId) { HashSet() }.add(seg.id)
            adjacency.getOrPut(seg.toId) { HashSet() }.add(seg.id)
        }
        chunkIndex = RoadChunkIndex.build(segments.values, frozenCrossroads)
        initialized = initialized || nodes.isNotEmpty() || segments.isNotEmpty() || scannedRegions.isNotEmpty()
    }

    fun rebuildChunkIndex() {
        chunkIndex = RoadChunkIndex.build(segments.values, frozenCrossroads)
    }

    fun addNode(
        x: Int, y: Int, z: Int, structureType: String, exits: List<IntArray>,
        structureBounds: IntArray?, buildingBoxes: IntArray?, mergeRadius: Int
    ): RoadNode {
        val r2 = mergeRadius.toLong() * mergeRadius
        for (existing in nodes.values) {
            if (existing.isJunction()) continue
            val dx = existing.x - x
            val dz = existing.z - z
            if (dx.toLong() * dx + dz.toLong() * dz <= r2) return existing
        }
        val node = RoadNode(
            nextNodeId++, x, y, z, structureType, exits.toList(),
            structureBounds?.takeIf { it.size == 4 }?.copyOf() ?: IntArray(0),
            buildingBoxes?.takeIf { it.size >= 4 && it.size % 4 == 0 }?.copyOf() ?: IntArray(0)
        )
        nodes[node.id] = node
        adjacency[node.id] = HashSet()
        return node
    }

    fun addJunctionNode(x: Int, y: Int, z: Int): RoadNode {
        val node = RoadNode(nextNodeId++, x, y, z, "junction")
        nodes[node.id] = node
        adjacency[node.id] = HashSet()
        return node
    }

    fun addPlannedSegment(from: Long, to: Long, style: RoadStyle, width: Int, quality: Int, paletteSeed: Int): RoadSegment? {
        if (from == to || !nodes.containsKey(from) || !nodes.containsKey(to)) return null
        val key = edgeKey(from, to)
        edgeIndex[key]?.let { return segments[it] }
        val seg = RoadSegment(
            nextSegmentId++, min(from, to), max(from, to), RoadStatus.PLANNED,
            style, width.coerceAtLeast(1), quality.coerceIn(1, 9), paletteSeed
        )
        segments[seg.id] = seg
        edgeIndex[key] = seg.id
        adjacency.getOrPut(seg.fromId) { HashSet() }.add(seg.id)
        adjacency.getOrPut(seg.toId) { HashSet() }.add(seg.id)
        return seg
    }

    fun removeIsolatedNode(nodeId: Long): Boolean {
        if (segmentsForNode(nodeId).isNotEmpty()) return false
        nodes.remove(nodeId)
        adjacency.remove(nodeId)
        return true
    }

    fun removePlannedSegment(segmentId: Long): Boolean {
        val seg = segments[segmentId] ?: return false
        if (!seg.isPlanned) return false
        segments.remove(segmentId)
        edgeIndex.remove(edgeKey(seg.fromId, seg.toId))
        adjacency[seg.fromId]?.remove(segmentId)
        adjacency[seg.toId]?.remove(segmentId)
        return true
    }

    fun splitSegmentAt(segmentId: Long, waypointIndex: Int, minEndDistance: Double): RoadNode? {
        val seg = segments[segmentId] ?: return null
        if (!seg.isReady || seg.waypointCount < 3 || !seg.hasElevationProfile()) return null
        val count = seg.waypointCount
        if (seg.modes.size != count) return null
        if (waypointIndex <= 0 || waypointIndex >= count - 1) return null
        if (seg.waypointMode(waypointIndex) != RoadMode.SURFACE) return null
        var distStart = 0.0
        for (i in 0 until waypointIndex) {
            distStart += Geometry.distance(seg.waypointX(i), seg.waypointZ(i), seg.waypointX(i + 1), seg.waypointZ(i + 1))
        }
        var distEnd = 0.0
        for (i in waypointIndex until count - 1) {
            distEnd += Geometry.distance(seg.waypointX(i), seg.waypointZ(i), seg.waypointX(i + 1), seg.waypointZ(i + 1))
        }
        if (distStart < minEndDistance || distEnd < minEndDistance) return null

        val junction = addJunctionNode(
            seg.waypointX(waypointIndex), seg.waypointY(waypointIndex), seg.waypointZ(waypointIndex)
        )
        val firstWaypoints = seg.waypoints.copyOfRange(0, (waypointIndex + 1) * 2)
        val secondWaypoints = seg.waypoints.copyOfRange(waypointIndex * 2, count * 2)
        val hasElevations = seg.elevations.size == count
        val hasModes = seg.modes.size == count
        val firstElevations = if (hasElevations) seg.elevations.copyOfRange(0, waypointIndex + 1) else IntArray(0)
        val secondElevations = if (hasElevations) seg.elevations.copyOfRange(waypointIndex, count) else IntArray(0)
        val firstModes = if (hasModes) seg.modes.copyOfRange(0, waypointIndex + 1) else IntArray(0)
        val secondModes = if (hasModes) seg.modes.copyOfRange(waypointIndex, count) else IntArray(0)

        val first = RoadSegment(
            nextSegmentId++, seg.fromId, junction.id, RoadStatus.READY,
            seg.style, seg.width, seg.quality, seg.paletteSeed,
            firstWaypoints, firstElevations, firstModes,
            seg.startExclusion, 0, seg.startIsJunction, true, ""
        )
        val second = RoadSegment(
            nextSegmentId++, junction.id, seg.toId, RoadStatus.READY,
            seg.style, seg.width, seg.quality, seg.paletteSeed,
            secondWaypoints, secondElevations, secondModes,
            0, seg.endExclusion, true, seg.endIsJunction, ""
        )
        segments.remove(seg.id)
        edgeIndex.remove(edgeKey(seg.fromId, seg.toId))
        adjacency[seg.fromId]?.remove(seg.id)
        adjacency[seg.toId]?.remove(seg.id)
        segments[first.id] = first
        segments[second.id] = second
        edgeIndex[edgeKey(first.fromId, first.toId)] = first.id
        edgeIndex[edgeKey(second.fromId, second.toId)] = second.id
        adjacency.getOrPut(first.fromId) { HashSet() }.add(first.id)
        adjacency.getOrPut(first.toId) { HashSet() }.add(first.id)
        adjacency.getOrPut(second.fromId) { HashSet() }.add(second.id)
        adjacency.getOrPut(second.toId) { HashSet() }.add(second.id)
        return junction
    }

    fun completeSegment(
        segmentId: Long, waypoints: IntArray, elevations: IntArray, modes: IntArray,
        startExclusion: Int, endExclusion: Int, startIsJunction: Boolean, endIsJunction: Boolean
    ): Boolean {
        val seg = segments[segmentId] ?: return false
        segments[segmentId] = seg.withPath(
            waypoints, elevations, modes, startExclusion, endExclusion, startIsJunction, endIsJunction
        )
        return true
    }

    fun failSegment(segmentId: Long, reason: String): Boolean {
        val seg = segments[segmentId] ?: return false
        segments[segmentId] = seg.asFailed(reason)
        return true
    }

    fun hasEdge(a: Long, b: Long): Boolean = edgeIndex.containsKey(edgeKey(a, b))
    fun getSegment(id: Long): RoadSegment? = segments[id]
    fun getNode(id: Long): RoadNode? = nodes[id]
    fun allNodes(): Collection<RoadNode> = nodes.values
    fun allSegments(): Collection<RoadSegment> = segments.values
    fun nodeCount(): Int = nodes.size
    fun settlementCount(): Int = nodes.values.count { !it.isJunction() }
    fun allSettlements(): Collection<RoadNode> = nodes.values.filter { !it.isJunction() }
    fun segmentCount(): Int = segments.size
    fun countByStatus(status: RoadStatus): Int = segments.values.count { it.status == status }
    fun segmentsForNode(nodeId: Long): List<RoadSegment> =
        adjacency[nodeId]?.mapNotNull { segments[it] } ?: emptyList()

    fun isRegionScanned(rx: Int, rz: Int): Boolean = scannedRegions.contains(Geometry.packRegion(rx, rz))
    fun markRegionScanned(rx: Int, rz: Int): Boolean = scannedRegions.add(Geometry.packRegion(rx, rz))
    fun scannedRegionCount(): Int = scannedRegions.size

    fun markChunkGenerated(cx: Int, cz: Int) { generated.mark(cx, cz) }
    fun isChunkGenerated(cx: Int, cz: Int): Boolean = generated.isGenerated(cx, cz)
    fun generatedChunkCount(): Int = generated.count()

    fun resolveEndpoints(seg: RoadSegment): Pair<RoadNode, RoadNode>? {
        val from = nodes[seg.fromId] ?: return null
        val to = nodes[seg.toId] ?: return null
        return from to to
    }

    fun collectReachableReadyNodeDistances(destNodeId: Long, maxRoadDist: Double): Map<Long, Double> {
        val dists = HashMap<Long, Double>()
        val queue = java.util.PriorityQueue<Pair<Long, Double>>(compareBy { it.second })
        dists[destNodeId] = 0.0
        queue.add(destNodeId to 0.0)
        while (queue.isNotEmpty()) {
            val (id, dist) = queue.poll()
            if (dist > dists.getOrDefault(id, Double.MAX_VALUE)) continue
            if (dist > maxRoadDist) break
            for (seg in segmentsForNode(id)) {
                if (!seg.isReady) continue
                val other = if (seg.fromId == id) seg.toId else seg.fromId
                val nd = dist + seg.totalLength
                if (nd <= maxRoadDist && nd < dists.getOrDefault(other, Double.MAX_VALUE)) {
                    dists[other] = nd
                    queue.add(other to nd)
                }
            }
        }
        return dists
    }

    companion object {
        fun edgeKey(a: Long, b: Long): Long {
            val lo = min(a, b)
            val hi = max(a, b)
            return (lo shl 32) or (hi and 0xFFFFFFFFL)
        }
    }
}

class SubSegment(
    val segmentId: Long,
    val x0: Int, val y0: Int, val z0: Int,
    val x1: Int, val y1: Int, val z1: Int,
    val mode: Int,
    val length: Double,
    val distFromStart: Double,
    val anchorX: Int, val anchorY: Int, val anchorZ: Int,
    val spanStart: Boolean,
    val spanEnd: Boolean,
    val spanStartDist: Double,
    val spanLength: Double
) {
    val isBridge: Boolean get() = mode == RoadMode.BRIDGE
    val isTunnel: Boolean get() = mode == RoadMode.TUNNEL
    val isWater: Boolean get() = mode == RoadMode.WATER
    val hasValidY: Boolean get() = y0 != Int.MIN_VALUE && y1 != Int.MIN_VALUE
}

class CrossroadBranch(val direction: Int = Compass.NORTH, val distanceMeters: Int = 0)

class Crossroad(
    val x: Int = 0,
    val z: Int = 0,
    val radius: Int = 4,
    val artificial: Boolean = false,
    val postX: Int = 0,
    val postZ: Int = 0,
    val branches: List<CrossroadBranch> = emptyList()
)

class RoadChunkIndex private constructor(
    private val byChunk: Map<Long, Array<SubSegment>>,
    private val crossroadsByChunk: Map<Long, Array<Crossroad>>,
    val allCrossroads: List<Crossroad>
) {
    fun subSegments(cx: Int, cz: Int): Array<SubSegment> =
        byChunk[Geometry.packChunk(cx, cz)] ?: EMPTY_SUBS

    fun crossroads(cx: Int, cz: Int): Array<Crossroad> =
        crossroadsByChunk[Geometry.packChunk(cx, cz)] ?: EMPTY_CROSSROADS

    val indexedChunkCount: Int get() = byChunk.size
    val crossroadCount: Int get() = allCrossroads.size

    companion object {
        private val EMPTY_SUBS = emptyArray<SubSegment>()
        private val EMPTY_CROSSROADS = emptyArray<Crossroad>()
        val EMPTY = RoadChunkIndex(emptyMap(), emptyMap(), emptyList())

        fun build(segments: Collection<RoadSegment>, frozen: Collection<Crossroad>): RoadChunkIndex {
            val temp = HashMap<Long, MutableList<SubSegment>>()
            for (seg in segments) {
                if (!seg.isReady) continue
                val count = seg.waypointCount
                val hasY = seg.hasElevationProfile()
                val pad = seg.width / 2 + 8
                val subCount = count - 1
                if (subCount <= 0) continue

                val subModes = IntArray(subCount)
                for (i in 0 until subCount) {
                    val m0 = seg.waypointMode(i)
                    val m1 = seg.waypointMode(i + 1)
                    subModes[i] = if (m0 != RoadMode.WATER && m1 != RoadMode.WATER) {
                        if (m0 == m1) m0 else RoadMode.SURFACE
                    } else RoadMode.WATER
                }

                val anchorIdx = IntArray(subCount)
                val spanStart = BooleanArray(subCount)
                val spanEnd = BooleanArray(subCount)
                val subLens = DoubleArray(subCount)
                val subStarts = DoubleArray(subCount)
                val spanStarts = DoubleArray(subCount)
                val spanLengths = DoubleArray(subCount)
                var distAccum = 0.0
                for (i in 0 until subCount) {
                    val len = hypot(
                        (seg.waypointX(i + 1) - seg.waypointX(i)).toDouble(),
                        (seg.waypointZ(i + 1) - seg.waypointZ(i)).toDouble()
                    )
                    subStarts[i] = distAccum
                    if (len >= 0.001) {
                        subLens[i] = len
                        distAccum += len
                    }
                }

                var currentSpanStart = -1
                var currentSpanMode = 0
                for (i in 0 until subCount) {
                    val m = subModes[i]
                    if (m != RoadMode.SURFACE) {
                        if (m != currentSpanMode) {
                            currentSpanStart = i
                            currentSpanMode = m
                            spanStart[i] = true
                        }
                        anchorIdx[i] = currentSpanStart
                        if (i == subCount - 1 || subModes[i + 1] != m) {
                            spanEnd[i] = true
                            val sStart = subStarts[currentSpanStart]
                            val sLen = subStarts[i] + subLens[i] - sStart
                            for (k in currentSpanStart..i) {
                                spanStarts[k] = sStart
                                spanLengths[k] = sLen
                            }
                        }
                    } else {
                        currentSpanStart = -1
                        currentSpanMode = 0
                        anchorIdx[i] = i
                        spanStarts[i] = subStarts[i]
                        spanLengths[i] = subLens[i]
                    }
                }

                for (i in 0 until subCount) {
                    val len = subLens[i]
                    if (len < 0.001) continue
                    val x0 = seg.waypointX(i)
                    val z0 = seg.waypointZ(i)
                    val x1 = seg.waypointX(i + 1)
                    val z1 = seg.waypointZ(i + 1)
                    val y0 = if (hasY) seg.waypointY(i) else Int.MIN_VALUE
                    val y1 = if (hasY) seg.waypointY(i + 1) else Int.MIN_VALUE
                    val aIdx = anchorIdx[i]
                    val sub = SubSegment(
                        seg.id, x0, y0, z0, x1, y1, z1, subModes[i], len, subStarts[i],
                        seg.waypointX(aIdx), if (hasY) seg.waypointY(aIdx) else 64, seg.waypointZ(aIdx),
                        spanStart[i], spanEnd[i], spanStarts[i], spanLengths[i]
                    )
                    val minCx = (min(x0, x1) - pad) shr 4
                    val maxCx = (max(x0, x1) + pad) shr 4
                    val minCz = (min(z0, z1) - pad) shr 4
                    val maxCz = (max(z0, z1) + pad) shr 4
                    for (cx in minCx..maxCx) {
                        for (cz in minCz..maxCz) {
                            if (chunkIntersectsCorridor(cx, cz, x0, z0, x1, z1, pad)) {
                                temp.getOrPut(Geometry.packChunk(cx, cz)) { ArrayList(2) }.add(sub)
                            }
                        }
                    }
                }
            }
            if (temp.isEmpty()) return EMPTY
            val crossroads = detectCrossroads(temp, frozen.toMutableList())
            val byChunk = HashMap<Long, Array<SubSegment>>(temp.size)
            for ((k, v) in temp) byChunk[k] = v.toTypedArray()
            val crossByChunk = HashMap<Long, MutableList<Crossroad>>()
            for (c in crossroads) {
                crossByChunk.getOrPut(Geometry.packChunk(c.postX shr 4, c.postZ shr 4)) { ArrayList() }.add(c)
            }
            val crossArrays = HashMap<Long, Array<Crossroad>>()
            for ((k, v) in crossByChunk) crossArrays[k] = v.toTypedArray()
            return RoadChunkIndex(byChunk, crossArrays, crossroads)
        }

        private fun chunkIntersectsCorridor(cx: Int, cz: Int, x0: Int, z0: Int, x1: Int, z1: Int, pad: Int): Boolean {
            val minX = (cx shl 4) - pad
            val maxX = (cx shl 4) + 15 + pad
            val minZ = (cz shl 4) - pad
            val maxZ = (cz shl 4) + 15 + pad
            return Geometry.segmentIntersectsBox(x0, z0, x1, z1, minX, minZ, maxX, maxZ)
        }

        private fun detectCrossroads(
            byChunk: Map<Long, MutableList<SubSegment>>,
            frozen: MutableList<Crossroad>
        ): List<Crossroad> {
            val config = RoadConfigStore.config
            if (!config.enableCrossroads) return frozen.toList()
            val found = frozen.toMutableList()
            val minSpacing = config.minCrossroadSpacing.coerceAtLeast(16).toDouble()
            val minSpacingSq = minSpacing * minSpacing
            val defaultExcl = config.fallbackExclusion()
            val candidates = ArrayList<Crossroad>()
            val seenPairs = HashSet<Long>()

            for (subs in byChunk.values) {
                if (subs.size < 2) continue
                for (i in subs.indices) {
                    val a = subs[i]
                    if (a.mode != RoadMode.SURFACE) continue
                    for (j in i + 1 until subs.size) {
                        val b = subs[j]
                        if (b.mode != RoadMode.SURFACE || a.segmentId == b.segmentId) continue
                        val adx = (a.x1 - a.x0) / a.length
                        val adz = (a.z1 - a.z0) / a.length
                        val bdx = (b.x1 - b.x0) / b.length
                        val bdz = (b.z1 - b.z0) / b.length
                        if (abs(adx * bdx + adz * bdz) > 0.85) continue
                        val hit = Geometry.closestMidpointIfNear(a, b, 6.0) ?: continue
                        if (!awayFromVillageEndpoints(a, hit.tA, defaultExcl) || !awayFromVillageEndpoints(b, hit.tB, defaultExcl)) continue
                        val branches = buildBranches(a, b)
                        if (branches.isEmpty()) continue
                        val pairKey = if (a.segmentId < b.segmentId) {
                            (a.segmentId shl 32) or (b.segmentId and 0xFFFFFFFFL)
                        } else (b.segmentId shl 32) or (a.segmentId and 0xFFFFFFFFL)
                        if (!seenPairs.add(pairKey)) continue
                        val radius = max(4, max(a.length.toInt(), b.length.toInt()))
                        val post = Geometry.pickCornerPostPosition(hit.x, hit.z, radius, a, b)
                        candidates.add(Crossroad(hit.x, hit.z, radius, false, post[0], post[1], branches))
                    }
                }
            }

            candidates.sortWith(compareBy({ it.x }, { it.z }))
            for (c in candidates) {
                var tooClose = false
                for (existing in found) {
                    val dx = (existing.x - c.x).toLong()
                    val dz = (existing.z - c.z).toLong()
                    val d2 = dx * dx + dz * dz
                    if (d2 <= 256L) {
                        tooClose = true
                        break
                    }
                    if (d2 < minSpacingSq) {
                        tooClose = true
                        break
                    }
                }
                if (!tooClose) found.add(c)
            }
            return found
        }

        private fun awayFromVillageEndpoints(sub: SubSegment, t: Double, exclusion: Int): Boolean {
            val arc = sub.distFromStart + t * sub.length
            return arc > exclusion + 8 && arc < sub.distFromStart + sub.length - exclusion - 8
        }

        private fun buildBranches(a: SubSegment, b: SubSegment): List<CrossroadBranch> {
            val out = ArrayList<CrossroadBranch>(4)
            fun add(dirX: Double, dirZ: Double, distance: Int) {
                val direction = if (abs(dirX) >= abs(dirZ)) {
                    if (dirX >= 0) Compass.EAST else Compass.WEST
                } else {
                    if (dirZ >= 0) Compass.SOUTH else Compass.NORTH
                }
                out.add(CrossroadBranch(direction, distance))
            }
            add((a.x1 - a.x0).toDouble(), (a.z1 - a.z0).toDouble(), (a.distFromStart + a.length).roundToInt())
            add((a.x0 - a.x1).toDouble(), (a.z0 - a.z1).toDouble(), a.distFromStart.roundToInt())
            add((b.x1 - b.x0).toDouble(), (b.z1 - b.z0).toDouble(), (b.distFromStart + b.length).roundToInt())
            add((b.x0 - b.x1).toDouble(), (b.z0 - b.z1).toDouble(), b.distFromStart.roundToInt())
            return out.distinctBy { it.direction }
        }
    }
}
