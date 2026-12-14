package dev.vornmc.wayweaver.network

import dev.vornmc.wayweaver.Wayweaver
import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.graph.RoadNetwork
import dev.vornmc.wayweaver.graph.RoadNode
import dev.vornmc.wayweaver.graph.RoadSavedData
import dev.vornmc.wayweaver.graph.RoadSegment
import dev.vornmc.wayweaver.graph.RoadStatus
import dev.vornmc.wayweaver.math.Geometry
import dev.vornmc.wayweaver.planning.PathOutcome
import dev.vornmc.wayweaver.planning.RoadPathfinder
import dev.vornmc.wayweaver.planning.RoadPlanner
import dev.vornmc.wayweaver.structure.StructureLocator
import dev.vornmc.wayweaver.structure.StructureSelector
import dev.vornmc.wayweaver.terrain.MinecraftTerrainSampler
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.Level
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class RoadNetworkManager private constructor(val level: ServerLevel) {
    val sampler = MinecraftTerrainSampler(level)
    val data: RoadSavedData = RoadSavedData.get(level)
    val network: RoadNetwork get() = data.network
    private val selector = StructureSelector.parse(RoadConfigStore.config.structuresToConnect)
    private var entries: List<StructureSelector.Entry> = emptyList()
    private val locator = StructureLocator(level, sampler)

    private val scanRunning = AtomicBoolean(false)
    private val scanToken = AtomicLong()
    private val generating = AtomicBoolean(false)
    @Volatile
    private var activeGenerationId: Long = -1L
    @Volatile
    private var generationFuture: CompletableFuture<*>? = null
    @Volatile
    private var lastDynamicScanTick: Long = 0L
    private var tickCounter: Long = 0L
    private var currentScanRegions: List<Long> = emptyList()
    private var scanIndex: Int = 0

    init {
        network.rebuildRuntime()
        entries = try {
            selector.resolve(level)
        } catch (t: Throwable) {
            Wayweaver.LOGGER.warn("[Wayweaver] Could not resolve configured structures", t)
            emptyList()
        }
    }

    fun tick() {
        tickCounter++
        if (tickCounter % 20L != 0L) return
        if (!network.initialized && !scanRunning.get()) {
            startInitialScan()
        }
        if (scanRunning.get()) return

        if (!network.initialized) return
        val protectedIds = if (activeGenerationId >= 0) setOf(activeGenerationId) else emptySet()
        val planned = RoadPlanner.planNetwork(network, level.seed, protectedIds)
        if (planned.isNotEmpty()) {
            network.rebuildChunkIndex()
            save()
        }
        if (!generating.get()) {
            val next = nextPlannedSegment()
            if (next != null) generateSegment(next)
        }
        maybeDynamicScan()
    }

    fun startInitialScan(force: Boolean = false) {
        if (scanRunning.get()) return
        if (!force && network.initialized && network.scannedRegionCount() > 0) return
        val config = RoadConfigStore.config
        val radius = config.initialScanRadius
        val spawn = level.respawnData.pos()
        val centerX = spawn.x
        val centerZ = spawn.z
        val regionShift = 9
        val regionSize = 1 shl regionShift
        val minRx = Math.floorDiv(centerX - radius, regionSize)
        val maxRx = Math.floorDiv(centerX + radius, regionSize)
        val minRz = Math.floorDiv(centerZ - radius, regionSize)
        val maxRz = Math.floorDiv(centerZ + radius, regionSize)
        val regions = ArrayList<Long>()
        for (rx in minRx..maxRx) {
            for (rz in minRz..maxRz) {
                val key = Geometry.packRegion(rx, rz)
                if (force || !network.isRegionScanned(rx, rz)) regions.add(key)
            }
        }
        regions.sortBy {
            val rx = (it shr 32).toInt()
            val rz = it.toInt()
            val cx = (rx shl regionShift) + regionSize / 2
            val cz = (rz shl regionShift) + regionSize / 2
            val dx = (cx - centerX).toLong()
            val dz = (cz - centerZ).toLong()
            dx * dx + dz * dz
        }
        currentScanRegions = regions
        scanIndex = 0
        scanRunning.set(true)
        val token = scanToken.incrementAndGet()
        submitNextScanBatch(force, token)
    }

    private fun submitNextScanBatch(force: Boolean, token: Long) {
        if (scanToken.get() != token) return
        if (scanIndex >= currentScanRegions.size) {
            scanRunning.set(false)
            network.initialized = true
            network.rebuildChunkIndex()
            save()
            notifyPlayers("Settlement scan complete: ${network.settlementCount()} settlements")
            return
        }
        val end = min(currentScanRegions.size, scanIndex + SCAN_BATCH_REGIONS)
        val batch = currentScanRegions.subList(scanIndex, end)
        scanIndex = end
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        val center = level.respawnData.pos()
        val future = CompletableFuture.supplyAsync({
            locator.scanRegions(entries, batch, 9, center.x, center.z, deadline)
        }, executor)
        future.whenComplete { result, error ->
            level.server.execute {
                if (scanToken.get() != token) return@execute
                try {
                    if (error != null) {
                        Wayweaver.LOGGER.warn("[Wayweaver] Settlement scan failed", error)
                    } else if (result != null) {
                        val maxTracked = RoadConfigStore.config.maxTrackedSettlements
                        for (structure in result.structures) {
                            if (maxTracked > 0 && network.settlementCount() >= maxTracked) break
                            network.addNode(
                                structure.x, structure.y, structure.z, structure.structureId,
                                structure.exits, structure.structureBounds, structure.buildingBoxes,
                                RoadConfigStore.config.settlementMergeRadius
                            )
                        }
                        for (region in result.completedRegions) {
                            network.markRegionScanned((region shr 32).toInt(), region.toInt())
                        }
                        network.rebuildRuntime()
                        save()
                    }
                } finally {
                    if (scanToken.get() == token) submitNextScanBatch(force, token)
                }
            }
        }
    }

    private fun maybeDynamicScan() {
        val config = RoadConfigStore.config
        if (!config.enableDynamicDiscovery) return
        val intervalTicks = config.dynamicScanIntervalSeconds * 20L
        if (tickCounter - lastDynamicScanTick < intervalTicks) return
        lastDynamicScanTick = tickCounter
        if (scanRunning.get()) return
        val center = level.players().firstOrNull()?.blockPosition() ?: return
        val radius = config.dynamicDiscoveryRadius
        val regionSize = 512
        val minRx = Math.floorDiv(center.x - radius, regionSize)
        val maxRx = Math.floorDiv(center.x + radius, regionSize)
        val minRz = Math.floorDiv(center.z - radius, regionSize)
        val maxRz = Math.floorDiv(center.z + radius, regionSize)
        val candidates = ArrayList<Long>()
        for (rx in minRx..maxRx) {
            for (rz in minRz..maxRz) {
                if (!network.isRegionScanned(rx, rz)) candidates.add(Geometry.packRegion(rx, rz))
            }
        }
        if (candidates.isEmpty()) return
        candidates.sortBy {
            val rx = (it shr 32).toInt()
            val rz = it.toInt()
            val cx = (rx shl 9) + 256
            val cz = (rz shl 9) + 256
            val dx = (cx - center.x).toLong()
            val dz = (cz - center.z).toLong()
            dx * dx + dz * dz
        }
        val batch = candidates.take(4)
        val token = scanToken.get()
        scanRunning.set(true)
        CompletableFuture.supplyAsync({
            locator.scanRegions(entries, batch, 9, center.x, center.z, System.nanoTime() + TimeUnit.SECONDS.toNanos(5))
        }, executor).whenComplete { result, error ->
            level.server.execute {
                if (scanToken.get() != token) return@execute
                try {
                    if (error != null) {
                        Wayweaver.LOGGER.warn("[Wayweaver] Dynamic scan failed", error)
                    } else if (result != null) {
                        val maxTracked = RoadConfigStore.config.maxTrackedSettlements
                        for (structure in result.structures) {
                            if (maxTracked > 0 && network.settlementCount() >= maxTracked) break
                            network.addNode(
                                structure.x, structure.y, structure.z, structure.structureId,
                                structure.exits, structure.structureBounds, structure.buildingBoxes,
                                RoadConfigStore.config.settlementMergeRadius
                            )
                        }
                        for (region in result.completedRegions) {
                            network.markRegionScanned((region shr 32).toInt(), region.toInt())
                        }
                        network.rebuildRuntime()
                        save()
                    }
                } finally {
                    scanRunning.set(false)
                }
            }
        }
    }

    private fun nextPlannedSegment(): RoadSegment? =
        network.allSegments()
            .filter { it.isPlanned }
            .minByOrNull { it.id }

    fun generateSegment(segment: RoadSegment) {
        if (!generating.compareAndSet(false, true)) return
        activeGenerationId = segment.id
        val from = network.getNode(segment.fromId)
        val to = network.getNode(segment.toId)
        if (from == null || to == null) {
            activeGenerationId = -1L
            generating.set(false)
            return
        }
        val startExit = from.pickExitToward(to.x, to.z)
        val endExit = to.pickExitToward(from.x, from.z)
        val startX = startExit?.get(0) ?: from.x
        val startZ = startExit?.get(2) ?: from.z
        val endX = endExit?.get(0) ?: to.x
        val endZ = endExit?.get(2) ?: to.z
        val startExclusion = if (startExit != null) 0 else from.fallbackExclusionRadius()
        val endExclusion = if (endExit != null) 0 else to.fallbackExclusionRadius()
        val startIsJunction = startExit == null
        val endIsJunction = endExit == null
        val boxes = combineBoxes(from.buildingBoxes, to.buildingBoxes)
        val avoidance = buildRoadAvoidanceMap(network, RoadPathfinder.effectiveStepSize())
        val goals = buildGoalJunctions(network, segment.fromId, segment.toId)
        val blocked = if (RoadConfigStore.config.avoidLoadedChunks) {
            { cx: Int, cz: Int -> network.isChunkGenerated(cx, cz) }
        } else null

        val future = CompletableFuture.supplyAsync({
            RoadPathfinder.findRoadPath(
                sampler, segment.style, startX, startZ, endX, endZ,
                startExclusion, endExclusion, avoidance, goals, blocked, boxes
            )
        }, executor)
        generationFuture = future
        future.whenComplete { outcome, error ->
            level.server.execute {
                try {
                    if (future.isCancelled || error is java.util.concurrent.CancellationException) {
                        return@execute
                    }
                    if (error != null) {
                        Wayweaver.LOGGER.warn("[Wayweaver] Pathfinding failed for segment {}", segment.id, error)
                        network.failSegment(segment.id, "Pathfinding exception: ${error.message}")
                    } else if (outcome != null) {
                        applyOutcome(
                            segment, outcome, startIsJunction, endIsJunction,
                            startExclusion, endExclusion
                        )
                    }
                } finally {
                    generating.set(false)
                    if (activeGenerationId == segment.id) activeGenerationId = -1L
                    network.rebuildChunkIndex()
                    if (!future.isCancelled && error !is java.util.concurrent.CancellationException) save()
                }
            }
        }
    }

    private fun applyOutcome(
        segment: RoadSegment, outcome: PathOutcome, startJunction: Boolean, endJunction: Boolean,
        startExclusion: Int, endExclusion: Int
    ) {
        val plan = outcome.plan
        if (plan == null) {
            network.failSegment(segment.id, outcome.failureReason.ifBlank { "No path found" })
            Wayweaver.LOGGER.info("[Wayweaver] Road {} failed: {}", segment.id, outcome.failureReason)
            return
        }
        val finalEndExclusion = if (plan.snappedToJunction) 0 else endExclusion
        val changed = network.completeSegment(
            segment.id, plan.waypoints, plan.elevations, plan.modes,
            startExclusion, finalEndExclusion,
            startJunction, endJunction || plan.snappedToJunction
        )
        if (!changed) return
        network.rebuildChunkIndex()
        val updated = network.getSegment(segment.id)
        if (updated != null) {
            Wayweaver.LOGGER.info(
                "[Wayweaver] Road {} ready: {} m, {} waypoints, bridge {} m, tunnel {} m",
                updated.id, updated.totalLength.roundToInt(), updated.waypointCount,
                updated.bridgeLengthMeters, updated.tunnelLengthMeters
            )
        }
    }

    fun forceGenerateNow(): Boolean {
        val protectedIds = if (activeGenerationId >= 0) setOf(activeGenerationId) else emptySet()
        val planned = RoadPlanner.planNetwork(network, level.seed, protectedIds)
        if (planned.isNotEmpty()) network.rebuildChunkIndex()
        val next = nextPlannedSegment() ?: return false
        generateSegment(next)
        return true
    }

    fun rescan(clear: Boolean) {
        if (clear) {
            clearNetwork()
        }
        startInitialScan(force = true)
    }

    fun stop() {
        scanToken.incrementAndGet()
        scanRunning.set(false)
        generationFuture?.cancel(true)
        generating.set(false)
        activeGenerationId = -1L
        sampler.clear()
    }

    fun clearNetwork() {
        scanToken.incrementAndGet()
        scanRunning.set(false)
        generationFuture?.cancel(true)
        generating.set(false)
        activeGenerationId = -1L
        network.nodes.clear()
        network.segments.clear()
        network.scannedRegions.clear()
        network.frozenCrossroads.clear()
        network.nextNodeId = 0
        network.nextSegmentId = 0
        network.initialized = false
        network.rebuildRuntime()
        save()
    }

    fun reloadConfig() {
        val cfg = RoadConfigStore.reload()
        entries = try {
            StructureSelector.parse(cfg.structuresToConnect).resolve(level)
        } catch (t: Throwable) {
            emptyList()
        }
        network.rebuildRuntime()
        save()
    }

    fun save() {
        data.setDirty()
        level.dataStorage.scheduleSave()
    }

    fun statusLines(): List<String> {
        val cfg = RoadConfigStore.config
        val ready = network.countByStatus(RoadStatus.READY)
        val planned = network.countByStatus(RoadStatus.PLANNED)
        val failed = network.countByStatus(RoadStatus.FAILED)
        return listOf(
            "Settlements: ${network.settlementCount()}",
            "Wayweaver: $ready ready, $planned planned, $failed failed",
            "Scanned regions: ${network.scannedRegionCount()}",
            "Generated chunks: ${network.generatedChunkCount()}",
            "Indexed chunks: ${network.chunkIndex.indexedChunkCount}",
            "Crossroads: ${network.chunkIndex.crossroadCount}",
            "Pathfinding: ${if (generating.get()) "running" else "idle"}",
            "Scanning: ${if (scanRunning.get()) "running" else "idle"}",
            "Structures: ${cfg.structuresToConnect}"
        )
    }

    fun settlementLines(): List<String> = network.allSettlements().sortedBy { it.id }.map { node ->
        val degree = network.segmentsForNode(node.id).count { !it.isFailed }
        "#${node.id} ${node.structureType} @ ${node.x}, ${node.y}, ${node.z} (${degree} roads, ${node.exits.size} exits)"
    }

    fun roadLines(): List<String> = network.allSegments().sortedBy { it.id }.map { seg ->
        val from = network.getNode(seg.fromId)
        val to = network.getNode(seg.toId)
        val desc = when (seg.status) {
            RoadStatus.READY -> "${seg.totalLength.roundToInt()}m, ${seg.waypointCount} pts, ${seg.style}"
            RoadStatus.PLANNED -> "planned ${seg.style}"
            RoadStatus.FAILED -> "failed: ${seg.failureReason}"
        }
        "#${seg.id} ${from?.structureType ?: "?"} -> ${to?.structureType ?: "?"} | $desc"
    }

    fun debugSegment(id: Long): List<String> {
        val seg = network.getSegment(id) ?: return listOf("Unknown road #$id")
        val from = network.getNode(seg.fromId)
        val to = network.getNode(seg.toId)
        val lines = ArrayList<String>()
        lines.add("Road #${seg.id}: ${from?.x},${from?.z} -> ${to?.x},${to?.z}")
        lines.add("Status: ${seg.status}, style: ${seg.style}, width: ${seg.width}, quality: ${seg.quality}")
        lines.add("Length: ${seg.totalLength.roundToInt()} m, bridge: ${seg.bridgeLengthMeters} m, tunnel: ${seg.tunnelLengthMeters} m")
        lines.add("Waypoints: ${seg.waypointCount}")
        if (seg.isReady) {
            val count = min(seg.waypointCount, 12)
            for (i in 0 until count) {
                lines.add("  [${seg.waypointX(i)}, ${seg.waypointY(i)}, ${seg.waypointZ(i)}] mode=${seg.waypointMode(i)}")
            }
        }
        return lines
    }

    fun deleteNearestRoad(x: Int, z: Int): Boolean {
        var best: RoadSegment? = null
        var bestD = Double.MAX_VALUE
        for (seg in network.allSegments()) {
            if (!seg.isReady) continue
            var localBest = Double.MAX_VALUE
            for (i in 0 until seg.waypointCount) {
                val dx = (seg.waypointX(i) - x).toDouble()
                val dz = (seg.waypointZ(i) - z).toDouble()
                localBest = min(localBest, dx * dx + dz * dz)
            }
            if (localBest < bestD) {
                bestD = localBest
                best = seg
            }
        }
        if (best != null && bestD <= 128.0 * 128.0) {
            val endpoints = listOfNotNull(network.getNode(best.fromId), network.getNode(best.toId))
            network.segments.remove(best.id)
            for (node in endpoints) if (node.isJunction()) network.removeIsolatedNode(node.id)
            network.rebuildRuntime()
            save()
            return true
        }
        return false
    }

    private fun combineBoxes(a: IntArray, b: IntArray): IntArray {
        if (a.isEmpty()) return b.copyOf()
        if (b.isEmpty()) return a.copyOf()
        return a + b
    }

    private fun buildRoadAvoidanceMap(network: RoadNetwork, step: Int): Map<Long, Byte> {
        val map = HashMap<Long, Byte>()
        fun mark(x: Int, z: Int, value: Byte) {
            val key = Geometry.packXZ(Math.floorDiv(x, step), Math.floorDiv(z, step))
            val old = map[key]
            if (old == null || old.toInt() > value.toInt()) map[key] = value
        }
        for (seg in network.allSegments()) {
            if (!seg.isReady) continue
            for (i in 0 until seg.waypointCount - 1) {
                val x0 = seg.waypointX(i)
                val z0 = seg.waypointZ(i)
                val x1 = seg.waypointX(i + 1)
                val z1 = seg.waypointZ(i + 1)
                val len = kotlin.math.hypot((x1 - x0).toDouble(), (z1 - z0).toDouble())
                val steps = max(1, kotlin.math.ceil(len / step).toInt())
                for (s in 0..steps) {
                    val t = s.toDouble() / steps
                    val x = (x0 + (x1 - x0) * t).roundToInt()
                    val z = (z0 + (z1 - z0) * t).roundToInt()
                    mark(x, z, 1)
                    mark(x + step, z, 2); mark(x - step, z, 2)
                    mark(x, z + step, 2); mark(x, z - step, 2)
                }
            }
        }
        for (cross in network.chunkIndex.allCrossroads) {
            mark(cross.x, cross.z, 1)
            mark(cross.x + step, cross.z, 2); mark(cross.x - step, cross.z, 2)
            mark(cross.x, cross.z + step, 2); mark(cross.x, cross.z - step, 2)
        }
        return map
    }

    private fun buildGoalJunctions(network: RoadNetwork, fromId: Long, toId: Long): Map<Long, IntArray> {
        val step = RoadPathfinder.effectiveStepSize()
        val target = network.getNode(toId)
        if (target?.isJunction() == true) {
            return mapOf(
                Geometry.packXZ(Math.floorDiv(target.x, step), Math.floorDiv(target.z, step)) to
                    intArrayOf(target.x, target.y, target.z)
            )
        }
        val goals = HashMap<Long, IntArray>()
        for (node in network.allSettlements()) {
            if (node.id == fromId || node.id == toId) continue
            if (network.segmentsForNode(node.id).isEmpty()) continue
            goals[Geometry.packXZ(Math.floorDiv(node.x, step), Math.floorDiv(node.z, step))] =
                intArrayOf(node.x, node.y, node.z)
        }
        for (cross in network.chunkIndex.allCrossroads) {
            val y = sampler.sampleSurfaceHeight(cross.x, cross.z)
            goals[Geometry.packXZ(Math.floorDiv(cross.x, step), Math.floorDiv(cross.z, step))] =
                intArrayOf(cross.x, y, cross.z)
        }
        return goals
    }

    fun shouldPreventTree(x: Int, y: Int, z: Int): Boolean {
        val config = RoadConfigStore.config
        if (!config.preventTreesOnRoads || config.placeWaypointsOnly) return false
        val index = network.chunkIndex
        val margin = config.treeClearanceMargin.coerceAtLeast(0.0)
        val cx = x shr 4
        val cz = z shr 4
        for (dcx in -1..1) {
            for (dcz in -1..1) {
                val subs = index.subSegments(cx + dcx, cz + dcz)
                for (sub in subs) {
                    if (sub.mode == dev.vornmc.wayweaver.graph.RoadMode.TUNNEL || sub.mode == dev.vornmc.wayweaver.graph.RoadMode.WATER) continue
                    val seg = network.getSegment(sub.segmentId) ?: continue
                    val half = Geometry.computeHalfWidth(seg.width, Geometry.isCardinal(sub.x0, sub.z0, sub.x1, sub.z1))
                    val d2 = Geometry.pointToSegmentDistSq(
                        x.toDouble(), z.toDouble(), sub.x0.toDouble(), sub.z0.toDouble(), sub.x1.toDouble(), sub.z1.toDouble()
                    )
                    val radius = half + margin
                    if (d2 <= radius * radius) {
                        if (!sub.hasValidY) return true
                        val roadY = sub.y0
                        if (y >= roadY - 4 && y <= roadY + 10) return true
                    }
                }
                for (cross in index.crossroads(cx + dcx, cz + dcz)) {
                    val dx = x - cross.postX
                    val dz = z - cross.postZ
                    if (dx.toLong() * dx + dz.toLong() * dz <= 6L) return true
                }
            }
        }
        return false
    }

    fun clearSnowInChunk(level: net.minecraft.world.level.WorldGenLevel, chunkPos: net.minecraft.world.level.ChunkPos) {
        val config = RoadConfigStore.config
        if (!config.clearSnowOnRoads || config.placeWaypointsOnly) return
        val index = network.chunkIndex
        val subs = index.subSegments(chunkPos.x, chunkPos.z)
        if (subs.isEmpty()) return
        val cursor = net.minecraft.core.BlockPos.MutableBlockPos()
        for (idx in 0 until 256) {
            val x = chunkPos.minBlockX + (idx and 15)
            val z = chunkPos.minBlockZ + (idx shr 4)
            var matchedY = Int.MIN_VALUE
            var matched = false
            for (sub in subs) {
                if (sub.mode == dev.vornmc.wayweaver.graph.RoadMode.TUNNEL || sub.mode == dev.vornmc.wayweaver.graph.RoadMode.WATER) continue
                val seg = network.getSegment(sub.segmentId) ?: continue
                val half = Geometry.computeHalfWidth(seg.width, Geometry.isCardinal(sub.x0, sub.z0, sub.x1, sub.z1))
                val d2 = Geometry.pointToSegmentDistSq(
                    x.toDouble(), z.toDouble(), sub.x0.toDouble(), sub.z0.toDouble(), sub.x1.toDouble(), sub.z1.toDouble()
                )
                if (d2 <= (half + 0.35) * (half + 0.35)) {
                    matched = true
                    matchedY = if (sub.hasValidY) sub.y0 else Int.MIN_VALUE
                    break
                }
            }
            if (!matched) continue
            val surfaceY = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)
            if (matchedY == Int.MIN_VALUE || kotlin.math.abs(surfaceY - matchedY) <= 3) {
                clearSnowAt(level, cursor, x, surfaceY, z)
                clearSnowAt(level, cursor, x, surfaceY - 1, z)
            }
            val motionY = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z)
            if (motionY != surfaceY && matchedY != Int.MIN_VALUE && kotlin.math.abs(motionY - matchedY) <= 3) {
                clearSnowAt(level, cursor, x, motionY, z)
                clearSnowAt(level, cursor, x, motionY - 1, z)
            }
        }
    }

    private fun clearSnowAt(
        level: net.minecraft.world.level.WorldGenLevel,
        cursor: net.minecraft.core.BlockPos.MutableBlockPos,
        x: Int, y: Int, z: Int
    ) {
        if (y <= level.minY + 1) return
        cursor.set(x, y, z)
        if (level.getBlockState(cursor).`is`(net.minecraft.world.level.block.Blocks.SNOW)) {
            level.setBlock(cursor, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2)
            cursor.set(x, y - 1, z)
            val below = level.getBlockState(cursor)
            if (below.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.SNOWY) &&
                below.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.SNOWY)
            ) {
                level.setBlock(
                    cursor,
                    below.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.SNOWY, false),
                    2
                )
            }
        }
    }

    fun notifyPlayers(message: String) {
        level.server.playerList.broadcastSystemMessage(
            Component.literal("[Wayweaver] $message").withStyle(ChatFormatting.GRAY), false
        )
    }

    companion object {
        private const val SCAN_BATCH_REGIONS = 16
        private val instances = ConcurrentHashMap<ResourceKey<Level>, RoadNetworkManager>()
        private val executor: ExecutorService by lazy {
            val threads = RoadConfigStore.config.pathfindingThreads.takeIf { it > 0 }
                ?: max(2, min(4, Runtime.getRuntime().availableProcessors() / 2))
            Executors.newFixedThreadPool(threads) { r ->
                Thread(r, "Wayweaver-Pathfinder").apply { isDaemon = true }
            }
        }

        @JvmStatic
        fun onLevelLoad(level: ServerLevel) {
            if (level.dimension() != Level.OVERWORLD) return
            val manager = instances.computeIfAbsent(level.dimension()) { RoadNetworkManager(level) }
            manager.network.rebuildRuntime()
        }

        @JvmStatic
        fun onLevelUnload(level: ServerLevel) {
            val manager = instances.remove(level.dimension()) ?: return
            manager.stop()
        }

        @JvmStatic
        fun get(level: ServerLevel): RoadNetworkManager? = instances[level.dimension()]

        @JvmStatic
        fun getOrCreate(level: ServerLevel): RoadNetworkManager =
            instances.computeIfAbsent(level.dimension()) { RoadNetworkManager(level) }

        @JvmStatic
        fun all(): Collection<RoadNetworkManager> = instances.values

        @JvmStatic
        fun clearAll() {
            for (manager in instances.values) {
                manager.stop()
            }
            instances.clear()
        }
    }
}
