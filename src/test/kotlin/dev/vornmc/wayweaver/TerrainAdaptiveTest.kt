package dev.vornmc.wayweaver

import com.google.gson.GsonBuilder
import dev.vornmc.wayweaver.config.RoadConfig
import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.graph.RoadMode
import dev.vornmc.wayweaver.graph.RoadNetwork
import dev.vornmc.wayweaver.graph.RoadStyle
import dev.vornmc.wayweaver.planning.ElevationPlanner
import dev.vornmc.wayweaver.planning.PathPlan
import dev.vornmc.wayweaver.planning.PlanValidator
import dev.vornmc.wayweaver.planning.RoadPathfinder
import dev.vornmc.wayweaver.planning.RoadPlanner
import dev.vornmc.wayweaver.math.Geometry
import dev.vornmc.wayweaver.terrain.BiomeKind
import dev.vornmc.wayweaver.terrain.TerrainSampler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class TerrainAdaptiveTest {
    private open class SyntheticSampler : TerrainSampler {
        override fun seaLevel() = 63
        override fun minY() = -64
        override fun maxY() = 320
        override fun sampleSurfaceHeight(x: Int, z: Int) = maxOf(seaLevel(), sampleFloorHeight(x, z))
        override fun sampleFloorHeight(x: Int, z: Int) = 64
        override fun sampleExactFloorHeight(x: Int, z: Int) = sampleFloorHeight(x, z)
        override fun sampleExactHeight(x: Int, z: Int) = sampleSurfaceHeight(x, z)
        override fun sampleBiomeKind(x: Int, y: Int, z: Int) = BiomeKind.TEMPERATE
    }

    private class CliffGapSampler : SyntheticSampler() {
        override fun sampleFloorHeight(x: Int, z: Int): Int {
            if (x in 80..120 && (z < 30 || z > 50)) return 90
            return 64
        }
    }

    private class ChasmSampler : SyntheticSampler() {
        override fun sampleFloorHeight(x: Int, z: Int): Int {
            if (x in 100..140) return 50
            return 64
        }
    }

    private class SwitchbackSampler : SyntheticSampler() {
        override fun sampleFloorHeight(x: Int, z: Int): Int {
            if (z < 20) return 64
            if (z < 60) return if (x in 10..30) 64 + (z - 20) / 4 else 100
            if (z < 64) return if (x in -30..30) 74 else 100
            if (z < 100) return if (x in -30..-10) 74 + (z - 64) / 4 else 100
            if (z <= 120) return if (x in -30..30) 84 else 100
            return 100
        }
    }

    private class RidgeSampler : SyntheticSampler() {
        override fun sampleFloorHeight(x: Int, z: Int): Int {
            val ridge = 28 - (kotlin.math.abs(x - 100) + kotlin.math.abs(z)) / 2
            return 64 + maxOf(0, ridge)
        }
    }

    @BeforeEach
    fun setUp() {
        RoadConfigStore.installForTests(
            RoadConfig(
                maxConnectionDistance = 4000,
                pathfindingMaxExpansions = 50000,
                pathfindingStepSize = 4,
                maxHeightStep = 4,
                enableBridges = true,
                enableMountainTunnels = false,
                minBridgeLength = 10,
                maxBridgeLength = 120,
                maxRoadGradePercent = 25,
                curveSmoothingPasses = 2,
                roadWidth = 3
            )
        )
    }

    private fun path(sampler: TerrainSampler, x0: Int, z0: Int, x1: Int, z1: Int) =
        RoadPathfinder.findRoadPath(
            sampler, RoadStyle.NATURAL, x0, z0, x1, z1,
            0, 0, null, null, null, IntArray(0)
        )

    @Test
    fun missingConfigFieldsUseTerrainAdaptiveDefaults() {
        val cfg = GsonBuilder().create().fromJson("{}", RoadConfig::class.java).normalized()
        assertTrue(cfg.enableTerrainAdaptiveRoads)
        assertEquals(25, cfg.maxRoadGradePercent)
        assertEquals(100, cfg.terrainReliefAvoidance)
        assertTrue(cfg.enableSwitchbacks)
        assertEquals(15, cfg.switchbackGradePercent)
        assertEquals(8, cfg.switchbackStepSize)
        assertEquals(4, cfg.maxOpenCutDepth)
        assertEquals(4, cfg.maxRoadFillDepth)
        assertTrue(cfg.enableRetainingWalls)
        assertTrue(cfg.enableViaducts)
        assertEquals(18, cfg.minViaductDrop)
        assertEquals(2, cfg.curveSmoothingPasses)
        assertTrue(cfg.enableBranchRoads)
        assertEquals(600, cfg.branchMaxDistance)
        assertEquals(60, cfg.branchMinLength)
        assertEquals(30, cfg.branchMinAngleDegrees)
        assertEquals(1, cfg.maxBranchRoadsPerSettlement)
    }

    @Test
    fun strictRouteDetoursAroundCliffThroughGap() {
        val outcome = path(CliffGapSampler(), 0, 0, 200, 0)
        assertNotNull(outcome.plan, outcome.failureReason)
        val plan = outcome.plan!!
        assertTrue(plan.modes.all { it == RoadMode.SURFACE }, "Strict route used ${plan.modes.toList()}")
        for (i in 0 until plan.waypoints.size / 2) {
            val x = plan.waypoints[i * 2]
            val z = plan.waypoints[i * 2 + 1]
            assertFalse(x in 80..120 && (z < 30 || z > 50), "Waypoint $x,$z is inside the cliff")
        }
    }

    @Test
    fun strictRouteFailsAcrossChasmWithoutBridgesOrTunnels() {
        RoadConfigStore.installForTests(
            RoadConfigStore.config.copy(enableBridges = false, enableMountainTunnels = false)
        )
        val outcome = path(ChasmSampler(), 0, 0, 220, 0)
        assertNull(outcome.plan)
        assertTrue(outcome.failureReason.contains("disabled") || outcome.failureReason.contains("No terrain-only"))
    }

    @Test
    fun bridgeFallbackCrossesChasm() {
        val outcome = path(ChasmSampler(), 0, 0, 220, 0)
        assertNotNull(outcome.plan, outcome.failureReason)
        val plan = outcome.plan!!
        assertTrue(
            plan.modes.any { it == RoadMode.BRIDGE || it == RoadMode.WATER },
            "Expected a bridge fallback, got ${plan.modes.toList()}"
        )
    }

    @Test
    fun branchGoalCanEnterAGeneratedChunk() {
        val target = intArrayOf(200, 64, 0)
        val goals = mapOf(Geometry.packXZ(50, 0) to target)
        val blocked: (Int, Int) -> Boolean = { cx, cz -> cx == (200 shr 4) && cz == 0 }
        val outcome = RoadPathfinder.findRoadPath(
            SyntheticSampler(), RoadStyle.NATURAL,
            0, 0, -200, -200,
            0, 0, null, goals, blocked, IntArray(0)
        )
        assertNotNull(outcome.plan, outcome.failureReason)
        val plan = outcome.plan!!
        assertEquals(200, plan.waypoints[plan.waypoints.size - 2])
        assertEquals(0, plan.waypoints[plan.waypoints.size - 1])
        assertTrue(plan.snappedToJunction)
    }

    @Test
    fun sustainedGradeIsRejectedByValidator() {
        val steep = PathPlan(
            intArrayOf(0, 0, 16, 0, 32, 0),
            intArrayOf(64, 72, 80),
            intArrayOf(RoadMode.SURFACE, RoadMode.SURFACE, RoadMode.SURFACE),
            false
        )
        assertEquals(
            "Sustained grade exceeds limit",
            PlanValidator.validate(steep, RoadStyle.NATURAL, 0, 0, 32, 0, 0, 0, null, null, true)
        )
        val acceptable = PathPlan(
            intArrayOf(0, 0, 16, 0, 32, 0),
            intArrayOf(64, 68, 72),
            intArrayOf(RoadMode.SURFACE, RoadMode.SURFACE, RoadMode.SURFACE),
            false
        )
        assertNull(PlanValidator.validate(acceptable, RoadStyle.NATURAL, 0, 0, 32, 0, 0, 0, null, null, true))
    }

    @Test
    fun ridgeRouteIsLongerThanStraightLineAndKeepsGrade() {
        val outcome = path(RidgeSampler(), 0, 0, 200, 0)
        assertNotNull(outcome.plan, outcome.failureReason)
        val plan = outcome.plan!!
        assertTrue(plan.modes.all { it == RoadMode.SURFACE }, "Strict ridge route used ${plan.modes.toList()}")
        var length = 0.0
        for (i in 0 until plan.waypoints.size / 2 - 1) {
            length += kotlin.math.hypot(
                (plan.waypoints[(i + 1) * 2] - plan.waypoints[i * 2]).toDouble(),
                (plan.waypoints[(i + 1) * 2 + 1] - plan.waypoints[i * 2 + 1]).toDouble()
            )
        }
        assertTrue(length > 200.0, "Expected a contour detour, length=$length")
        assertNull(
            PlanValidator.validate(
                plan, RoadStyle.NATURAL, 0, 0, 200, 0, 0, 0, null, null, true
            )
        )
    }

    @Test
    fun switchbackUsesAReversingTraverse() {
        val outcome = path(SwitchbackSampler(), 0, 0, 0, 120)
        assertNotNull(outcome.plan, outcome.failureReason)
        val plan = outcome.plan!!
        assertTrue(
            plan.modes.all { it == RoadMode.SURFACE || it == RoadMode.BRIDGE },
            "Switchback route used unexpected modes ${plan.modes.toList()}"
        )
        var length = 0.0
        var positiveX = false
        var negativeX = false
        for (i in 0 until plan.waypoints.size / 2 - 1) {
            val dx = plan.waypoints[(i + 1) * 2] - plan.waypoints[i * 2]
            val dz = plan.waypoints[(i + 1) * 2 + 1] - plan.waypoints[i * 2 + 1]
            length += kotlin.math.hypot(dx.toDouble(), dz.toDouble())
            if (dx > 0) positiveX = true
            if (dx < 0) negativeX = true
        }
        assertTrue(length > 120.0, "Expected a switchback, length=$length")
        assertTrue(positiveX && negativeX, "Expected a direction reversal")
    }

    @Test
    fun branchSplitsExistingSegmentAtJunction() {
        RoadConfigStore.installForTests(
            RoadConfigStore.config.copy(
                maxConnectionDistance = 50,
                enableBranchRoads = true,
                branchMaxDistance = 200,
                branchMinLength = 60,
                branchMinAngleDegrees = 30,
                maxBranchRoadsPerSettlement = 1,
                maxRoadsPerSettlement = 3
            )
        )
        val net = RoadNetwork()
        val a = net.addNode(0, 64, 0, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        val b = net.addNode(200, 64, 0, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        val c = net.addNode(100, 64, 100, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        val original = net.addPlannedSegment(a.id, b.id, RoadStyle.NATURAL, 3, 5, 7)!!
        net.completeSegment(
            original.id,
            intArrayOf(0, 0, 100, 0, 200, 0),
            intArrayOf(64, 64, 64),
            intArrayOf(RoadMode.SURFACE, RoadMode.SURFACE, RoadMode.SURFACE),
            0, 0, false, false
        )
        net.rebuildRuntime()

        val planned = RoadPlanner.planNetwork(net, 12345L)
        assertEquals(1, planned.size)
        assertNull(net.getSegment(original.id))
        assertEquals(3, net.settlementCount())
        val junction = net.allNodes().single { it.isJunction() }
        assertEquals(100, junction.x)
        assertEquals(0, junction.z)
        assertEquals(3, net.segmentCount())
        assertEquals(1, net.segmentsForNode(c.id).count { !it.isFailed })
    }

    @Test
    fun branchDisabledDoesNotSplitSegment() {
        RoadConfigStore.installForTests(
            RoadConfigStore.config.copy(
                maxConnectionDistance = 50,
                enableBranchRoads = false,
                branchMaxDistance = 200,
                branchMinLength = 60
            )
        )
        val net = RoadNetwork()
        val a = net.addNode(0, 64, 0, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        val b = net.addNode(200, 64, 0, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        net.addNode(100, 64, 100, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        val original = net.addPlannedSegment(a.id, b.id, RoadStyle.NATURAL, 3, 5, 7)!!
        net.completeSegment(
            original.id,
            intArrayOf(0, 0, 100, 0, 200, 0),
            intArrayOf(64, 64, 64),
            intArrayOf(RoadMode.SURFACE, RoadMode.SURFACE, RoadMode.SURFACE),
            0, 0, false, false
        )
        net.rebuildRuntime()

        assertTrue(RoadPlanner.planNetwork(net, 12345L).isEmpty())
        assertNotNull(net.getSegment(original.id))
        assertFalse(net.allNodes().any { it.isJunction() })
    }

    @Test
    fun legacyModeDoesNotCreateBranches() {
        RoadConfigStore.installForTests(
            RoadConfigStore.config.copy(
                enableTerrainAdaptiveRoads = false,
                maxConnectionDistance = 50,
                enableBranchRoads = true,
                branchMaxDistance = 200,
                branchMinLength = 60
            )
        )
        val net = RoadNetwork()
        val a = net.addNode(0, 64, 0, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        val b = net.addNode(200, 64, 0, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        net.addNode(100, 64, 100, "minecraft:village_plains", emptyList(), IntArray(0), IntArray(0), 48)
        val original = net.addPlannedSegment(a.id, b.id, RoadStyle.NATURAL, 3, 5, 7)!!
        net.completeSegment(
            original.id,
            intArrayOf(0, 0, 100, 0, 200, 0),
            intArrayOf(64, 64, 64),
            intArrayOf(RoadMode.SURFACE, RoadMode.SURFACE, RoadMode.SURFACE),
            0, 0, false, false
        )
        net.rebuildRuntime()
        assertTrue(RoadPlanner.planNetwork(net, 12345L).isEmpty())
        assertNotNull(net.getSegment(original.id))
        assertFalse(net.allNodes().any { it.isJunction() })
    }

    @Test
    fun legacyModeStillCrossesWater() {
        RoadConfigStore.installForTests(
            RoadConfigStore.config.copy(
                enableTerrainAdaptiveRoads = false,
                enableBridges = false,
                enableMountainTunnels = false
            )
        )
        val outcome = path(ChasmSampler(), 0, 0, 220, 0)
        assertNotNull(outcome.plan, outcome.failureReason)
        assertTrue(outcome.plan!!.modes.any { it == RoadMode.WATER || it == RoadMode.BRIDGE })
    }
    @Test
    fun terraceProfileKeepsFiveBlockFlatRuns() {
        RoadConfigStore.installForTests(
            RoadConfig(
                pathfindingStepSize = 4,
                maxHeightStep = 4,
                maxRoadGradePercent = 25,
                enableRoadTerraces = true,
                minRoadTerraceLength = 5,
                enableBridges = false,
                enableMountainTunnels = false,
                curveSmoothingPasses = 0
            )
        )
        val sampler = object : SyntheticSampler() {
            override fun sampleFloorHeight(x: Int, z: Int) = 64 + x / 3
        }
        val xz = IntArray(61 * 2) { i ->
            if (i % 2 == 0) i / 2 else 0
        }
        val profile = ElevationPlanner.plan(
            xz, RoadStyle.NATURAL, sampler, 0, 0, Int.MIN_VALUE,
            null, IntArray(0), allowStructures = false, maxGrade = 0.25
        )
        var lastChange = -1
        var changes = 0
        for (i in 1 until profile.elevations.size) {
            if (profile.elevations[i] != profile.elevations[i - 1]) {
                if (lastChange >= 0) {
                    assertTrue(i - lastChange >= 5, "Terrace step at $i after only ${i - lastChange} blocks")
                }
                lastChange = i
                changes++
            }
        }
        assertTrue(changes > 0, "Expected terraced elevation changes")
    }

    @Test
    fun viaductSpansDeepValleyInsteadOfDescending() {
        RoadConfigStore.installForTests(
            RoadConfig(
                pathfindingStepSize = 4,
                maxHeightStep = 4,
                maxRoadGradePercent = 25,
                enableBridges = true,
                enableViaducts = true,
                minViaductDrop = 18,
                minViaductLength = 24,
                maxViaductLength = 160,
                maxViaductRimDelta = 6,
                enableMountainTunnels = false
            )
        )
        val sampler = object : SyntheticSampler() {
            override fun sampleFloorHeight(x: Int, z: Int) = if (x in 80..160) 50 else 82
        }
        val xz = IntArray(241 * 2) { i -> if (i % 2 == 0) i / 2 else 0 }
        val profile = ElevationPlanner.plan(
            xz, RoadStyle.NATURAL, sampler, 0, 0, Int.MIN_VALUE,
            null, IntArray(0), allowStructures = true, maxGrade = 0.25
        )
        assertTrue(profile.modes.any { it == RoadMode.BRIDGE }, "Expected a viaduct over the valley")
        assertTrue(profile.elevations[120] >= 80, "Viaduct deck should stay near the rims")
    }

    @Test
    fun deepCausewayIsBuiltAsViaductInsteadOfWall() {
        RoadConfigStore.installForTests(
            RoadConfig(
                pathfindingStepSize = 4,
                maxHeightStep = 4,
                maxRoadGradePercent = 5,
                enableRoadTerraces = false,
                enableBridges = true,
                enableViaducts = true,
                minBridgeLength = 10,
                maxViaductLength = 160,
                maxRoadFillDepth = 4,
                roadWidth = 3,
                enableMountainTunnels = false,
                curveSmoothingPasses = 0
            )
        )
        val sampler = object : SyntheticSampler() {
            override fun sampleFloorHeight(x: Int, z: Int) = when {
                x < 40 -> 160
                x < 60 -> 160 - (x - 40) * 9 / 2
                else -> 70
            }
        }
        val xz = IntArray(201 * 2) { i -> if (i % 2 == 0) i / 2 else 0 }
        val profile = ElevationPlanner.plan(
            xz, RoadStyle.NATURAL, sampler, 0, 0, Int.MIN_VALUE,
            null, IntArray(0), allowStructures = true, maxGrade = 0.05
        )
        assertTrue(profile.modes.any { it == RoadMode.BRIDGE }, "Expected the deep fill to become a bridge")
        for (i in profile.modes.indices) {
            if (profile.modes[i] != RoadMode.SURFACE) continue
            val ground = sampler.sampleSurfaceHeight(xz[i * 2], xz[i * 2 + 1])
            assertTrue(
                profile.elevations[i] - ground <= 4,
                "Surface fill at waypoint $i is ${profile.elevations[i] - ground} blocks deep"
            )
        }
        for (i in 1 until profile.elevations.size) {
            assertTrue(
                kotlin.math.abs(profile.elevations[i] - profile.elevations[i - 1]) <= 4,
                "Bridge deck jumps ${profile.elevations[i - 1]} -> ${profile.elevations[i]} at waypoint $i"
            )
        }
    }

    @Test
    fun syntheticSwitchbackHandlesSteepUniformSlope() {
        RoadConfigStore.installForTests(
            RoadConfig(
                pathfindingStepSize = 4,
                maxHeightStep = 4,
                maxRoadGradePercent = 25,
                switchbackGradePercent = 15,
                switchbackStepSize = 8,
                minSwitchbackClimb = 8,
                maxSwitchbackAmplitude = 48,
                enableBridges = false,
                enableMountainTunnels = false,
                curveSmoothingPasses = 0
            )
        )
        val sampler = object : SyntheticSampler() {
            override fun sampleFloorHeight(x: Int, z: Int) = 64 + z / 3
        }
        val outcome = path(sampler, 0, 0, 0, 120)
        assertNotNull(outcome.plan, outcome.failureReason)
        val plan = outcome.plan!!
        var length = 0.0
        var positiveX = false
        var negativeX = false
        for (i in 0 until plan.waypoints.size / 2 - 1) {
            val dx = plan.waypoints[(i + 1) * 2] - plan.waypoints[i * 2]
            val dz = plan.waypoints[(i + 1) * 2 + 1] - plan.waypoints[i * 2 + 1]
            length += kotlin.math.hypot(dx.toDouble(), dz.toDouble())
            if (dx > 0) positiveX = true
            if (dx < 0) negativeX = true
        }
        assertTrue(length > 120.0, "Expected a switchback, length=$length")
        assertTrue(positiveX && negativeX, "Expected alternating traverses")
    }

}
