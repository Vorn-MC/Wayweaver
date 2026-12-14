package dev.vornmc.wayweaver

import com.google.gson.GsonBuilder
import dev.vornmc.wayweaver.config.RoadConfig
import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.graph.RoadMode
import dev.vornmc.wayweaver.graph.RoadNetwork
import dev.vornmc.wayweaver.graph.RoadSavedData
import dev.vornmc.wayweaver.graph.RoadStyle
import dev.vornmc.wayweaver.math.Geometry
import dev.vornmc.wayweaver.planning.RoadPathfinder
import dev.vornmc.wayweaver.terrain.BiomeKind
import dev.vornmc.wayweaver.terrain.TerrainSampler
import dev.vornmc.wayweaver.worldgen.RoadPlacement
import net.minecraft.nbt.ByteArrayTag
import net.minecraft.nbt.NbtOps
import net.minecraft.nbt.StringTag
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class CoreTest {
    private class FlatSampler(
        private val height: Int = 64,
        private val waterMinX: Int = Int.MAX_VALUE,
        private val waterMaxX: Int = Int.MIN_VALUE
    ) : TerrainSampler {
        override fun seaLevel() = 63
        override fun minY() = -64
        override fun maxY() = 320
        override fun sampleSurfaceHeight(x: Int, z: Int) = maxOf(seaLevel(), sampleFloorHeight(x, z))
        override fun sampleFloorHeight(x: Int, z: Int) =
            if (x in waterMinX..waterMaxX) 50 else height
        override fun sampleExactFloorHeight(x: Int, z: Int) = sampleFloorHeight(x, z)
        override fun sampleExactHeight(x: Int, z: Int) = sampleSurfaceHeight(x, z)
        override fun sampleBiomeKind(x: Int, y: Int, z: Int) =
            if (x in waterMinX..waterMaxX) BiomeKind.OCEAN else BiomeKind.TEMPERATE
    }

    @BeforeEach
    fun setUp() {
        RoadConfigStore.installForTests(
            RoadConfig(
                maxConnectionDistance = 4000,
                pathfindingMaxExpansions = 50000,
                enableMountainTunnels = false,
                enableBridges = true,
                minBridgeLength = 10,
                maxBridgeLength = 120,
                bridgeMinWaterDepth = 2,
                enableRoadFoundations = true,
                roadWidth = 3
            )
        )
    }

    @Test
    fun geometryPacksAndProjects() {
        val packed = Geometry.packXZ(-1234, 5678)
        assertEquals(-1234, Geometry.unpackX(packed))
        assertEquals(5678, Geometry.unpackZ(packed))
        assertEquals(25.0, Geometry.pointToSegmentDistSq(5.0, 5.0, 0.0, 0.0, 10.0, 0.0), 1e-9)
        assertEquals(1.1, Geometry.computeHalfWidth(3, true), 1e-9)
        assertTrue(Geometry.isCardinal(0, 0, 100, 0))
        assertFalse(Geometry.isCardinal(0, 0, 100, 100))
    }

    @Test
    fun roadTopUsesLocalGroundForNaturalRoads() {
        assertEquals(63, RoadPlacement.roadTopY(RoadStyle.NATURAL, 68, 64))
        assertEquals(67, RoadPlacement.roadTopY(RoadStyle.ARTIFICIAL, 68, 64))
    }

    @Test
    fun configNormalizesUnsafeValues() {
        val cfg = RoadConfig(
            initialScanRadius = 1,
            roadWidth = 99,
            pathfindingStepSize = 0,
            artificialRoadChancePercent = 500,
            treeClearanceMargin = -4.0
        ).normalized()
        assertEquals(256, cfg.initialScanRadius)
        assertEquals(9, cfg.roadWidth)
        assertEquals(1, cfg.pathfindingStepSize)
        assertEquals(100, cfg.artificialRoadChancePercent)
        assertEquals(0.0, cfg.treeClearanceMargin, 1e-9)
    }

    @Test
    fun pathfinderBuildsFlatRoad() {
        val outcome = RoadPathfinder.findRoadPath(
            FlatSampler(), RoadStyle.ARTIFICIAL,
            0, 0, 240, 0,
            0, 0, null, null, null, IntArray(0)
        )
        assertNotNull(outcome.plan, outcome.failureReason)
        val plan = outcome.plan!!
        assertTrue(plan.waypoints.size >= 4)
        assertTrue(plan.elevations.all { it >= 63 })
    }

    @Test
    fun pathfinderCrossesWater() {
        val outcome = RoadPathfinder.findRoadPath(
            FlatSampler(waterMinX = 60, waterMaxX = 140), RoadStyle.ARTIFICIAL,
            0, 0, 220, 0,
            0, 0, null, null, null, IntArray(0)
        )
        assertNotNull(outcome.plan, outcome.failureReason)
        val modes = outcome.plan!!.modes
        assertTrue(
            modes.any { it == RoadMode.BRIDGE || it == RoadMode.WATER },
            "Expected a bridge or plank crossing, got ${modes.toList()}"
        )
    }

    @Test
    fun networkComputesLengthAndChunkIndex() {
        val net = RoadNetwork()
        val a = net.addNode(
            0, 64, 0, "minecraft:village_plains",
            listOf(intArrayOf(10, 64, 0, 3)), intArrayOf(-16, 0, 16, 16), IntArray(0), 48
        )
        val b = net.addNode(
            200, 64, 0, "minecraft:village_plains",
            listOf(intArrayOf(190, 64, 0, 1)), intArrayOf(184, 0, 216, 16), IntArray(0), 48
        )
        val seg = net.addPlannedSegment(a.id, b.id, RoadStyle.ARTIFICIAL, 3, 5, 42)!!
        assertTrue(net.completeSegment(
            seg.id,
            intArrayOf(10, 0, 200, 0),
            intArrayOf(64, 64),
            intArrayOf(RoadMode.SURFACE, RoadMode.SURFACE),
            0, 0, false, false
        ))
        net.rebuildRuntime()
        assertEquals(190.0, net.getSegment(seg.id)!!.totalLength, 1e-6)
        assertTrue(net.chunkIndex.subSegments(0, 0).isNotEmpty())
        assertTrue(net.chunkIndex.subSegments(12, 0).isNotEmpty())
        assertEquals(1, net.segmentCount())
    }

    @Test
    fun savedDataCodecStoresLargeNetworksAsBytesAndReadsOldStrings() {
        val net = RoadNetwork()
        for (i in 0 until 1000) {
            net.addNode(i * 100, 64, 0, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        }
        val data = RoadSavedData(net)
        val encoded = RoadSavedData.CODEC.encodeStart(NbtOps.INSTANCE, data).getOrThrow()
        assertTrue(encoded is ByteArrayTag, "Large networks must not use the NBT string cap")
        val decoded = RoadSavedData.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow()
        assertEquals(1000, decoded.network.nodeCount())

        val json = GsonBuilder().serializeSpecialFloatingPointValues().create().toJson(net)
        val legacy = RoadSavedData.CODEC.parse(NbtOps.INSTANCE, StringTag.valueOf(json)).getOrThrow()
        assertEquals(1000, legacy.network.nodeCount())
    }

    @Test
    fun gsonRoundTripKeepsGraph() {
        val gson = GsonBuilder().serializeSpecialFloatingPointValues().create()
        val net = RoadNetwork()
        val a = net.addNode(0, 64, 0, "minecraft:village_plains", emptyList(), IntArray(4), IntArray(0), 48)
        val b = net.addNode(120, 64, 80, "minecraft:village_taiga", emptyList(), IntArray(4), IntArray(0), 48)
        val seg = net.addPlannedSegment(a.id, b.id, RoadStyle.NATURAL, 3, 4, 7)!!
        net.completeSegment(
            seg.id,
            intArrayOf(0, 0, 120, 80),
            intArrayOf(64, 66),
            intArrayOf(RoadMode.SURFACE, RoadMode.SURFACE),
            0, 0, false, false
        )
        net.markRegionScanned(2, -3)
        net.markChunkGenerated(4, 5)
        net.rebuildRuntime()

        val json = gson.toJson(net)
        val back = gson.fromJson(json, RoadNetwork::class.java)
        assertNotNull(back)
        back.rebuildRuntime()
        assertEquals(2, back.nodeCount())
        assertEquals(1, back.segmentCount())
        assertEquals(120, back.getSegment(seg.id)!!.waypointX(1))
        assertTrue(back.isRegionScanned(2, -3))
        assertTrue(back.isChunkGenerated(4, 5))
        assertTrue(back.chunkIndex.subSegments(0, 0).isNotEmpty())
    }
}
