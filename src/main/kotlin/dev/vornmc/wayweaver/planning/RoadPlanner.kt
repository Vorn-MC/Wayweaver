package dev.vornmc.wayweaver.planning

import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.graph.RoadNetwork
import dev.vornmc.wayweaver.graph.RoadNode
import dev.vornmc.wayweaver.graph.RoadSegment
import dev.vornmc.wayweaver.graph.RoadStatus
import dev.vornmc.wayweaver.graph.RoadStyle
import dev.vornmc.wayweaver.math.Geometry
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object RoadPlanner {
    private const val MIN_FORK_ANGLE_COS = 0.6691306063588582 // cos(48 degrees)
    private const val MIN_NODE_CLEARANCE_SQ = 19600.0

    fun planNetwork(
        network: RoadNetwork,
        worldSeed: Long,
        protectedSegmentIds: Set<Long> = emptySet()
    ): List<RoadSegment> {
        val nodes = network.allSettlements().toList()
        if (nodes.size < 2) return emptyList()
        val config = RoadConfigStore.config
        val maxDist = config.maxConnectionDistance
        if (maxDist <= 0) return emptyList()
        val maxDistSq = maxDist.toLong() * maxDist
        val secondaryRatio = config.secondaryRoadDistancePercent.coerceIn(0, 100) / 100.0
        val secondaryMaxDist = Math.round(maxDist * secondaryRatio)
        val secondaryMaxDistSq = secondaryMaxDist * secondaryMaxDist

        pruneObsoletePlannedSegments(network, nodes, maxDistSq, protectedSegmentIds)
        val candidates = ArrayList<CandidateEdge>()
        for (i in nodes.indices) {
            val a = nodes[i]
            for (j in i + 1 until nodes.size) {
                val b = nodes[j]
                val d2 = xzDistSq(a, b)
                if (d2 in 1..maxDistSq) candidates.add(CandidateEdge(d2, a, b))
            }
        }
        candidates.sortBy { it.distSq }
        val uf = UnionFind()
        for (n in nodes) uf.makeSet(n.id)
        for (seg in network.allSegments()) {
            if (seg.status != RoadStatus.FAILED) uf.union(seg.fromId, seg.toId)
        }

        val newlyPlanned = ArrayList<RoadSegment>()
        val width = config.roadWidth
        for (edge in candidates) {
            if (network.hasEdge(edge.a.id, edge.b.id)) continue
            if (liesBehindAnotherSettlement(nodes, edge.a, edge.b)) continue
            if (crossesExistingEdge(network, edge.a, edge.b)) continue
            if (uf.find(edge.a.id) == uf.find(edge.b.id)) continue
            uf.union(edge.a.id, edge.b.id)
            if (isEdgeNeighborhoodScanned(network, edge.a, edge.b)) {
                createSegment(network, edge.a, edge.b, worldSeed, width, true)?.let { newlyPlanned.add(it) }
            }
        }

        if (config.enableSecondaryRoads && secondaryMaxDistSq > 0) {
            val maxDeg = config.maxRoadsPerSettlement.coerceAtLeast(1)
            val minDetourRatio = config.secondaryMinDetourPercent.coerceAtLeast(100) / 100.0
            for (edge in candidates) {
                if (edge.distSq > secondaryMaxDistSq) break
                if (network.hasEdge(edge.a.id, edge.b.id)) continue
                if (!isEdgeNeighborhoodScanned(network, edge.a, edge.b)) continue
                if (hasAcuteFork(network, edge.a, edge.b) || hasAcuteFork(network, edge.b, edge.a)) continue
                if (crossesExistingEdge(network, edge.a, edge.b)) continue
                if (liesBehindAnotherSettlement(nodes, edge.a, edge.b)) continue
                if (activeDegree(network, edge.a.id) >= maxDeg || activeDegree(network, edge.b.id) >= maxDeg) continue
                val directDist = sqrt(edge.distSq.toDouble())
                val minNeededDetour = directDist * minDetourRatio
                if (existingNetworkDistance(network, edge.a, edge.b, minNeededDetour) < minNeededDetour) continue
                createSegment(network, edge.a, edge.b, worldSeed, width, false)?.let { newlyPlanned.add(it) }
            }
        }
        if (config.enableBranchRoads && config.enableTerrainAdaptiveRoads) {
            newlyPlanned.addAll(planBranches(network, nodes, worldSeed, width, protectedSegmentIds))
        }
        return newlyPlanned
    }

    private data class BranchCandidate(val segment: RoadSegment, val waypointIndex: Int, val distance: Double)

    private fun planBranches(
        network: RoadNetwork,
        settlements: List<RoadNode>,
        worldSeed: Long,
        baseWidth: Int,
        protectedSegmentIds: Set<Long>
    ): List<RoadSegment> {
        val config = RoadConfigStore.config
        if (config.maxBranchRoadsPerSettlement <= 0 || config.branchMaxDistance <= 0 ||
            config.branchMinLength <= 0 || (!config.allowArtificialRoads && !config.allowNaturalRoads)
        ) return emptyList()
        val planned = ArrayList<RoadSegment>()
        for (settlement in settlements.sortedBy { it.id }) {
            if (activeDegree(network, settlement.id) >= config.maxRoadsPerSettlement) continue
            repeat(config.maxBranchRoadsPerSettlement) {
                if (activeDegree(network, settlement.id) >= config.maxRoadsPerSettlement) return@repeat
                val candidate = findBranchCandidate(network, settlement, protectedSegmentIds) ?: return@repeat
                val junction = network.splitSegmentAt(
                    candidate.segment.id, candidate.waypointIndex, config.branchMinLength / 2.0
                ) ?: return@repeat
                val branch = createSegment(network, settlement, junction, worldSeed, baseWidth, false)
                if (branch == null) {
                    network.removeIsolatedNode(junction.id)
                    return@repeat
                }
                planned.add(branch)
            }
        }
        return planned
    }

    private fun findBranchCandidate(
        network: RoadNetwork,
        settlement: RoadNode,
        protectedSegmentIds: Set<Long>
    ): BranchCandidate? {
        val config = RoadConfigStore.config
        val maxDistance = config.branchMaxDistance.toDouble()
        val minLength = config.branchMinLength.toDouble()
        val minDot = kotlin.math.cos(Math.toRadians(config.branchMinAngleDegrees.coerceIn(0, 89).toDouble()))
        var best: BranchCandidate? = null
        var bestDistance = Double.MAX_VALUE
        for (seg in network.allSegments()) {
            if (!seg.isReady || seg.id in protectedSegmentIds) continue
            if (seg.fromId == settlement.id || seg.toId == settlement.id) continue
            if (seg.waypointCount < 3 || !seg.hasElevationProfile() || seg.modes.size != seg.waypointCount) continue
            val minEndDistance = minLength / 2.0
            for (i in 1 until seg.waypointCount - 1) {
                if (seg.waypointMode(i) != dev.vornmc.wayweaver.graph.RoadMode.SURFACE) continue
                val jx = seg.waypointX(i)
                val jz = seg.waypointZ(i)
                val dist = Geometry.distance(settlement.blockX(), settlement.blockZ(), jx, jz)
                if (dist < minLength || dist > maxDistance || dist >= bestDistance) continue
                var distStart = 0.0
                for (k in 0 until i) {
                    distStart += Geometry.distance(seg.waypointX(k), seg.waypointZ(k), seg.waypointX(k + 1), seg.waypointZ(k + 1))
                }
                if (distStart < minEndDistance) continue
                var distEnd = 0.0
                for (k in i until seg.waypointCount - 1) {
                    distEnd += Geometry.distance(seg.waypointX(k), seg.waypointZ(k), seg.waypointX(k + 1), seg.waypointZ(k + 1))
                }
                if (distEnd < minEndDistance) continue
                val roadX = (seg.waypointX(i + 1) - seg.waypointX(i - 1)).toDouble()
                val roadZ = (seg.waypointZ(i + 1) - seg.waypointZ(i - 1)).toDouble()
                val branchX = (jx - settlement.blockX()).toDouble()
                val branchZ = (jz - settlement.blockZ()).toDouble()
                if (abs(Geometry.angleDot(branchX, branchZ, roadX, roadZ)) > minDot) continue
                if (crossesOtherSegment(network, settlement, seg, i, jx, jz)) continue
                best = BranchCandidate(seg, i, dist)
                bestDistance = dist
            }
        }
        return best
    }

    private fun crossesOtherSegment(
        network: RoadNetwork,
        settlement: RoadNode,
        target: RoadSegment,
        junctionIndex: Int,
        junctionX: Int, junctionZ: Int
    ): Boolean {
        for (other in network.allSegments()) {
            if (other.id == target.id || other.fromId == settlement.id || other.toId == settlement.id) continue
            if (other.waypointCount < 2) continue
            for (i in 0 until other.waypointCount - 1) {
                if (Geometry.segmentsIntersect(
                        settlement.blockX(), settlement.blockZ(), junctionX, junctionZ,
                        other.waypointX(i), other.waypointZ(i), other.waypointX(i + 1), other.waypointZ(i + 1)
                    )
                ) return true
            }
        }
        // The branch ends on the target at the junction; crossing it anywhere
        // else would create a second, unintended intersection.
        for (i in 0 until target.waypointCount - 1) {
            if (i == junctionIndex - 1 || i == junctionIndex) continue
            if (Geometry.segmentsIntersect(
                    settlement.blockX(), settlement.blockZ(), junctionX, junctionZ,
                    target.waypointX(i), target.waypointZ(i), target.waypointX(i + 1), target.waypointZ(i + 1)
                )
            ) return true
        }
        return false
    }

    fun isEdgeNeighborhoodScanned(network: RoadNetwork, a: RoadNode, b: RoadNode): Boolean {
        if (network.scannedRegionCount() == 0) return true
        val ax = a.blockX()
        val az = a.blockZ()
        val bx = b.blockX()
        val bz = b.blockZ()
        val aRx = ax shr 9
        val aRz = az shr 9
        val bRx = bx shr 9
        val bRz = bz shr 9
        if (!network.isRegionScanned(aRx, aRz) || !network.isRegionScanned(bRx, bRz)) return false
        val distSqAB = (bx - ax).toDouble() * (bx - ax) + (bz - az).toDouble() * (bz - az)
        if (distSqAB < 1.0) return true
        val distAB = sqrt(distSqAB)
        val config = RoadConfigStore.config
        val maxConfigScan = max(config.initialScanRadius, config.dynamicDiscoveryRadius).toDouble()
        val maxHorizon = max(256.0, maxConfigScan - 512.0)
        val rLat = min(max(140.0, distAB * 0.6), maxHorizon)
        val rLatSq = rLat * rLat
        val mx = (ax + bx) * 0.5
        val mz = (az + bz) * 0.5
        val minRx = Math.floor(mx - rLat).toInt() shr 9
        val maxRx = Math.floor(mx + rLat).toInt() shr 9
        val minRz = Math.floor(mz - rLat).toInt() shr 9
        val maxRz = Math.floor(mz + rLat).toInt() shr 9
        for (rx in minRx..maxRx) {
            val cellMinX = rx shl 9
            val cellMaxX = cellMinX + 511
            for (rz in minRz..maxRz) {
                if (!network.isRegionScanned(rx, rz)) {
                    val cellMinZ = rz shl 9
                    val cellMaxZ = cellMinZ + 511
                    if (Geometry.pointToBoxDistSq(mx, mz, cellMinX, cellMinZ, cellMaxX, cellMaxZ) <= rLatSq &&
                        Geometry.pointToBoxDistSq(ax.toDouble(), az.toDouble(), cellMinX, cellMinZ, cellMaxX, cellMaxZ) < distSqAB &&
                        Geometry.pointToBoxDistSq(bx.toDouble(), bz.toDouble(), cellMinX, cellMinZ, cellMaxX, cellMaxZ) < distSqAB
                    ) return false
                }
            }
        }
        return true
    }

    private fun pruneObsoletePlannedSegments(
        network: RoadNetwork, nodes: List<RoadNode>, maxDistSq: Long, protectedSegmentIds: Set<Long>
    ) {
        val toPrune = ArrayList<Long>()
        for (seg in network.allSegments()) {
            if (!seg.isPlanned || seg.id in protectedSegmentIds) continue
            if (network.getNode(seg.fromId)?.isJunction() == true || network.getNode(seg.toId)?.isJunction() == true) continue
            val pair = network.resolveEndpoints(seg) ?: continue
            val d2 = xzDistSq(pair.first, pair.second)
            if (d2 > maxDistSq || liesBehindAnotherSettlement(nodes, pair.first, pair.second) ||
                isDominatedByIntermediateSettlement(network, nodes, pair.first, pair.second, d2)
            ) toPrune.add(seg.id)
        }
        for (id in toPrune) network.removePlannedSegment(id)
    }

    private fun isDominatedByIntermediateSettlement(
        network: RoadNetwork, nodes: List<RoadNode>, a: RoadNode, b: RoadNode, distSqAB: Long
    ): Boolean {
        for (other in nodes) {
            if (other.id == a.id || other.id == b.id) continue
            val dAO = xzDistSq(a, other)
            if (dAO < distSqAB) {
                val dOB = xzDistSq(other, b)
                if (dOB < distSqAB && !hasFailedEdge(network, a.id, other.id) && !hasFailedEdge(network, other.id, b.id)) return true
            }
        }
        return false
    }

    private fun hasFailedEdge(network: RoadNetwork, aId: Long, bId: Long): Boolean =
        network.segmentsForNode(aId).any { it.isFailed && (it.fromId == bId || it.toId == bId) }

    private fun createSegment(
        network: RoadNetwork, a: RoadNode, b: RoadNode, worldSeed: Long, baseWidth: Int, primaryTrunk: Boolean
    ): RoadSegment? {
        val config = RoadConfigStore.config
        val pairHash = Geometry.mix64(worldSeed xor (a.id * 31L + b.id * 997L))
        val style = RoadStyle.choose(worldSeed, pairHash) ?: return null
        val paletteSeed = (pairHash xor (pairHash ushr 32)).toInt()
        var width = max(1, baseWidth)
        var quality = 5
        if (config.enableRoadVariation) {
            val varHash = Geometry.mix64(pairHash xor 5871781006564002453L)
            val widthRoll = Math.floorMod(varHash.toInt(), 100)
            if (style == RoadStyle.ARTIFICIAL) {
                if (primaryTrunk && widthRoll < 28) width += 2 else if (widthRoll < 62) width++
            } else if (widthRoll < 30) width++
            val qRaw = 1 + Math.floorMod((varHash ushr 16).toInt(), 9)
            quality = when {
                primaryTrunk && style == RoadStyle.ARTIFICIAL -> (qRaw + 1).coerceIn(4, 9)
                !primaryTrunk && style == RoadStyle.NATURAL -> (qRaw - 1).coerceIn(1, 6)
                else -> qRaw
            }
        }
        return network.addPlannedSegment(a.id, b.id, style, width, quality, paletteSeed)
    }

    private fun activeDegree(network: RoadNetwork, nodeId: Long): Int =
        network.segmentsForNode(nodeId).count { !it.isFailed }

    private fun hasAcuteFork(network: RoadNetwork, origin: RoadNode, target: RoadNode): Boolean {
        val vx = (target.blockX() - origin.blockX()).toDouble()
        val vz = (target.blockZ() - origin.blockZ()).toDouble()
        val vLen = hypot(vx, vz)
        if (vLen < 1.0) return true
        for (existing in network.segmentsForNode(origin.id)) {
            if (existing.isFailed) continue
            val otherId = if (existing.fromId == origin.id) existing.toId else existing.fromId
            val other = network.getNode(otherId) ?: continue
            if (existing.isReady && existing.waypointCount >= 2) {
                val count = existing.waypointCount
                val sx = existing.waypointX(0)
                val sz = existing.waypointZ(0)
                val ex = existing.waypointX(count - 1)
                val ez = existing.waypointZ(count - 1)
                val dStart = hypot((sx - origin.blockX()).toDouble(), (sz - origin.blockZ()).toDouble())
                val dEnd = hypot((ex - origin.blockX()).toDouble(), (ez - origin.blockZ()).toDouble())
                val depX: Double
                val depZ: Double
                if (dStart <= dEnd) {
                    depX = sx - origin.blockX().toDouble()
                    depZ = sz - origin.blockZ().toDouble()
                } else {
                    depX = ex - origin.blockX().toDouble()
                    depZ = ez - origin.blockZ().toDouble()
                }
                if (Geometry.angleDot(vx, vz, depX, depZ) > MIN_FORK_ANGLE_COS) return true
            }
            val ux = (other.blockX() - origin.blockX()).toDouble()
            val uz = (other.blockZ() - origin.blockZ()).toDouble()
            if (Geometry.angleDot(vx, vz, ux, uz) > MIN_FORK_ANGLE_COS) return true
        }
        return false
    }

    private fun existingNetworkDistance(network: RoadNetwork, a: RoadNode, b: RoadNode, cutoff: Double): Double {
        val best = HashMap<Long, Double>()
        val pq = java.util.PriorityQueue<Pair<Long, Double>>(compareBy { it.second })
        best[a.id] = 0.0
        pq.add(a.id to 0.0)
        while (pq.isNotEmpty()) {
            val (id, dist) = pq.poll()
            if (dist >= cutoff) return cutoff
            if (id == b.id) return dist
            if (dist > best.getOrDefault(id, Double.MAX_VALUE)) continue
            val curNode = network.getNode(id) ?: continue
            for (seg in network.segmentsForNode(id)) {
                if (seg.isFailed) continue
                val nextId = if (seg.fromId == id) seg.toId else seg.fromId
                val nextNode = network.getNode(nextId) ?: continue
                val euclid = hypot((curNode.blockX() - nextNode.blockX()).toDouble(), (curNode.blockZ() - nextNode.blockZ()).toDouble())
                val edgeLen = if (seg.isReady) max(seg.totalLength, euclid) else euclid
                val nd = dist + edgeLen
                if (nd < cutoff && nd < best.getOrDefault(nextId, Double.MAX_VALUE)) {
                    best[nextId] = nd
                    pq.add(nextId to nd)
                }
            }
        }
        return cutoff
    }

    private fun crossesExistingEdge(network: RoadNetwork, a: RoadNode, b: RoadNode): Boolean {
        for (seg in network.allSegments()) {
            if (seg.isFailed || seg.fromId == a.id || seg.fromId == b.id || seg.toId == a.id || seg.toId == b.id) continue
            val pair = network.resolveEndpoints(seg) ?: continue
            if (Geometry.segmentsIntersect(
                    a.blockX(), a.blockZ(), b.blockX(), b.blockZ(),
                    pair.first.blockX(), pair.first.blockZ(), pair.second.blockX(), pair.second.blockZ()
                )
            ) return true
        }
        return false
    }

    private fun liesBehindAnotherSettlement(nodes: List<RoadNode>, a: RoadNode, b: RoadNode): Boolean {
        val ax = a.blockX().toDouble()
        val az = a.blockZ().toDouble()
        val bx = b.blockX().toDouble()
        val bz = b.blockZ().toDouble()
        val dx = bx - ax
        val dz = bz - az
        val lenSq = dx * dx + dz * dz
        if (lenSq < 1.0) return false
        val distAB = sqrt(lenSq)
        for (other in nodes) {
            if (other.id == a.id || other.id == b.id) continue
            val ox = other.blockX().toDouble()
            val oz = other.blockZ().toDouble()
            val distAO = hypot(ox - ax, oz - az)
            val distOB = hypot(bx - ox, bz - oz)
            if (distAO < distAB && distOB < distAB && distAO + distOB < distAB * 1.2) return true
            val t = ((ox - ax) * dx + (oz - az) * dz) / lenSq
            if (t > 0.05 && t < 0.95) {
                val px = ax + t * dx
                val pz = az + t * dz
                val rx = ox - px
                val rz = oz - pz
                if (rx * rx + rz * rz < MIN_NODE_CLEARANCE_SQ) return true
            }
        }
        return false
    }

    private fun xzDistSq(a: RoadNode, b: RoadNode): Long {
        val dx = (a.blockX() - b.blockX()).toLong()
        val dz = (a.blockZ() - b.blockZ()).toLong()
        return dx * dx + dz * dz
    }

    private data class CandidateEdge(val distSq: Long, val a: RoadNode, val b: RoadNode)

    private class UnionFind {
        private val parent = HashMap<Long, Long>()
        private val rank = HashMap<Long, Int>()

        fun makeSet(id: Long) {
            parent.putIfAbsent(id, id)
            rank.putIfAbsent(id, 0)
        }

        fun find(id: Long): Long {
            var p = parent.getOrDefault(id, id)
            if (p != id) {
                p = find(p)
                parent[id] = p
            }
            return p
        }

        fun union(a: Long, b: Long): Boolean {
            val ra = find(a)
            val rb = find(b)
            if (ra == rb) return false
            val rankA = rank.getOrDefault(ra, 0)
            val rankB = rank.getOrDefault(rb, 0)
            when {
                rankA < rankB -> parent[ra] = rb
                rankA > rankB -> parent[rb] = ra
                else -> {
                    parent[rb] = ra
                    rank[ra] = rankA + 1
                }
            }
            return true
        }
    }
}
