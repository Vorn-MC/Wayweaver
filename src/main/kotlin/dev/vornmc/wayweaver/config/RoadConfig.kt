package dev.vornmc.wayweaver.config

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Configuration mirrors Countered's Settlement Roads' option set so existing
 * knowledge of the original mod transfers directly. All values are clamped on
 * load; a malformed file never prevents the server from starting.
 */
data class RoadConfig(
    // locating
    var structuresToConnect: String = "#minecraft:village",
    var initialScanRadius: Int = 2500,
    var maxTrackedSettlements: Int = 0,
    var settlementMergeRadius: Int = 48,
    var defaultSettlementClearance: Int = 40,
    var enableDynamicDiscovery: Boolean = true,
    var dynamicDiscoveryRadius: Int = 2048,
    var dynamicScanIntervalSeconds: Int = 2,
    // network layout
    var maxConnectionDistance: Int = 2000,
    var enableSecondaryRoads: Boolean = true,
    var secondaryRoadDistancePercent: Int = 60,
    var maxRoadsPerSettlement: Int = 3,
    var secondaryMinDetourPercent: Int = 165,
    var enableJunctionSnapping: Boolean = true,
    var enableBranchRoads: Boolean = true,
    var branchMaxDistance: Int = 600,
    var branchMinLength: Int = 60,
    var branchMinAngleDegrees: Int = 30,
    var maxBranchRoadsPerSettlement: Int = 1,
    // performance
    var pathfindingThreads: Int = 0,
    // pathfinding
    var maxHeightStep: Int = 4,
    var avoidLoadedChunks: Boolean = true,
    var buildingAvoidanceMargin: Int = 5,
    var waterAvoidanceStrength: Int = 100,
    var slopeAvoidanceStrength: Int = 100,
    var roadStraightness: Int = 100,
    var pathfindingStepSize: Int = 4,
    var pathfindingMaxExpansions: Int = 20000,
    var enableTerrainAdaptiveRoads: Boolean = true,
    var maxRoadGradePercent: Int = 25,
    var terrainReliefAvoidance: Int = 100,
    var enableSwitchbacks: Boolean = true,
    var switchbackGradePercent: Int = 15,
    var switchbackStepSize: Int = 8,
    var minSwitchbackClimb: Int = 8,
    var maxSwitchbackAmplitude: Int = 48,
    var curveSmoothingPasses: Int = 2,
    // roads
    var allowArtificialRoads: Boolean = true,
    var allowNaturalRoads: Boolean = true,
    var artificialRoadChancePercent: Int = 50,
    var roadWidth: Int = 3,
    var enableRoadTerraces: Boolean = true,
    var minRoadTerraceLength: Int = 5,
    var maxOpenCutDepth: Int = 4,
    var maxRoadFillDepth: Int = 4,
    var enableRetainingWalls: Boolean = true,
    var retainingWallHeight: Int = 3,
    var enableRoadVariation: Boolean = true,
    var enableRoadSlabs: Boolean = false,
    var enableRoadFoundations: Boolean = true,
    var roadWeatheringPercent: Int = 100,
    var naturalRoadDensityPercent: Int = 50,
    var naturalRoadEdgeDensityPercent: Int = 40,
    var placeWaypointsOnly: Boolean = false,
    var waypointSpacing: Int = 24,
    // world protection
    var clearSnowOnRoads: Boolean = true,
    var preventTreesOnRoads: Boolean = true,
    var treeClearanceMargin: Double = 2.2,
    var roadHeadroomHeight: Int = 4,
    // bridges
    var enableBridges: Boolean = true,
    var enableBridgeSlabs: Boolean = false,
    var minBridgeDrop: Int = 5,
    var bridgeMinWaterDepth: Int = 2,
    var minBridgeLength: Int = 10,
    var maxBridgeLength: Int = 80,
    var maxBridgeArchHeight: Int = 5,
    var bridgePierSpacing: Int = 9,
    var enableBridgeRailings: Boolean = true,
    var enableBridgeLanterns: Boolean = true,
    var enableViaducts: Boolean = true,
    var minViaductDrop: Int = 18,
    var minViaductLength: Int = 24,
    var maxViaductLength: Int = 160,
    var maxViaductRimDelta: Int = 6,
    var viaductArchHeight: Int = 8,
    var viaductPierSpacing: Int = 16,
    // tunnels
    var enableMountainTunnels: Boolean = false,
    var minTunnelMountainHeight: Int = 8,
    var maxTunnelHeightDiff: Int = 8,
    var maxTunnelLength: Int = 50,
    var enableTunnelPortals: Boolean = true,
    var enableTunnelSupports: Boolean = true,
    var tunnelSupportSpacing: Int = 8,
    var enableTunnelLanterns: Boolean = true,
    // decorations
    var enableLampposts: Boolean = true,
    var lamppostSpacing: Int = 56,
    var enableWaterBuoys: Boolean = true,
    var distanceBetweenBuoys: Int = 20,
    var enableDistanceSigns: Boolean = true,
    var nextVillageSignText: String = "----------/Next Village/%d m/----------",
    var welcomeSignText: String = "----------/Welcome/Traveller/----------",
    var enableCrossroads: Boolean = true,
    var minCrossroadSpacing: Int = 80,
    var enableCrossroadLamps: Boolean = true,
    var enableCrossroadSigns: Boolean = true,
    var crossroadSignText: String = "-> %s/Village/%d m/----------"
) {
    fun normalized(): RoadConfig = copy(
        structuresToConnect = structuresToConnect.ifBlank { "#minecraft:village" },
        initialScanRadius = initialScanRadius.coerceAtLeast(256),
        maxTrackedSettlements = maxTrackedSettlements.coerceAtLeast(0),
        settlementMergeRadius = settlementMergeRadius.coerceAtLeast(0),
        defaultSettlementClearance = defaultSettlementClearance.coerceAtLeast(0),
        dynamicDiscoveryRadius = dynamicDiscoveryRadius.coerceAtLeast(256),
        dynamicScanIntervalSeconds = dynamicScanIntervalSeconds.coerceAtLeast(1),
        maxConnectionDistance = maxConnectionDistance.coerceAtLeast(0),
        secondaryRoadDistancePercent = secondaryRoadDistancePercent.coerceIn(0, 100),
        maxRoadsPerSettlement = maxRoadsPerSettlement.coerceAtLeast(1),
        secondaryMinDetourPercent = secondaryMinDetourPercent.coerceAtLeast(100),
        branchMaxDistance = branchMaxDistance.coerceAtLeast(0),
        branchMinLength = branchMinLength.coerceAtLeast(0),
        branchMinAngleDegrees = branchMinAngleDegrees.coerceIn(0, 89),
        maxBranchRoadsPerSettlement = maxBranchRoadsPerSettlement.coerceAtLeast(0),
        pathfindingThreads = pathfindingThreads.coerceIn(0, 16),
        maxHeightStep = maxHeightStep.coerceAtLeast(1),
        buildingAvoidanceMargin = buildingAvoidanceMargin.coerceAtLeast(0),
        waterAvoidanceStrength = waterAvoidanceStrength.coerceAtLeast(0),
        slopeAvoidanceStrength = slopeAvoidanceStrength.coerceAtLeast(0),
        roadStraightness = roadStraightness.coerceAtLeast(0),
        pathfindingStepSize = pathfindingStepSize.coerceIn(1, 16),
        pathfindingMaxExpansions = pathfindingMaxExpansions.coerceAtLeast(100),
        maxRoadGradePercent = maxRoadGradePercent.coerceIn(1, 100),
        terrainReliefAvoidance = terrainReliefAvoidance.coerceAtLeast(0),
        switchbackGradePercent = switchbackGradePercent.coerceIn(1, 100),
        switchbackStepSize = switchbackStepSize.coerceIn(2, 16),
        minSwitchbackClimb = minSwitchbackClimb.coerceAtLeast(1),
        maxSwitchbackAmplitude = maxSwitchbackAmplitude.coerceIn(8, 128),
        curveSmoothingPasses = curveSmoothingPasses.coerceIn(0, 4),
        artificialRoadChancePercent = artificialRoadChancePercent.coerceIn(0, 100),
        roadWidth = roadWidth.coerceIn(1, 9),
        minRoadTerraceLength = minRoadTerraceLength.coerceIn(1, 32),
        maxOpenCutDepth = maxOpenCutDepth.coerceIn(0, 16),
        maxRoadFillDepth = maxRoadFillDepth.coerceIn(0, 32),
        retainingWallHeight = retainingWallHeight.coerceIn(1, 8),
        roadWeatheringPercent = roadWeatheringPercent.coerceIn(0, 100),
        naturalRoadDensityPercent = naturalRoadDensityPercent.coerceIn(0, 100),
        naturalRoadEdgeDensityPercent = naturalRoadEdgeDensityPercent.coerceIn(0, 100),
        waypointSpacing = waypointSpacing.coerceAtLeast(1),
        treeClearanceMargin = treeClearanceMargin.coerceAtLeast(0.0),
        roadHeadroomHeight = roadHeadroomHeight.coerceAtLeast(2),
        minBridgeDrop = minBridgeDrop.coerceAtLeast(1),
        bridgeMinWaterDepth = bridgeMinWaterDepth.coerceAtLeast(1),
        minBridgeLength = minBridgeLength.coerceAtLeast(4),
        maxBridgeLength = maxBridgeLength.coerceAtLeast(minBridgeLength),
        maxBridgeArchHeight = maxBridgeArchHeight.coerceAtLeast(0),
        bridgePierSpacing = bridgePierSpacing.coerceAtLeast(2),
        minViaductDrop = minViaductDrop.coerceAtLeast(1),
        minViaductLength = minViaductLength.coerceAtLeast(4),
        maxViaductLength = maxViaductLength.coerceAtLeast(minViaductLength),
        maxViaductRimDelta = maxViaductRimDelta.coerceAtLeast(0),
        viaductArchHeight = viaductArchHeight.coerceAtLeast(0),
        viaductPierSpacing = viaductPierSpacing.coerceAtLeast(2),
        minTunnelMountainHeight = minTunnelMountainHeight.coerceAtLeast(2),
        maxTunnelHeightDiff = maxTunnelHeightDiff.coerceAtLeast(1),
        maxTunnelLength = maxTunnelLength.coerceAtLeast(8),
        tunnelSupportSpacing = tunnelSupportSpacing.coerceAtLeast(2),
        lamppostSpacing = lamppostSpacing.coerceAtLeast(1),
        distanceBetweenBuoys = distanceBetweenBuoys.coerceAtLeast(1),
        minCrossroadSpacing = minCrossroadSpacing.coerceAtLeast(16)
    )

    fun fallbackExclusion(): Int = defaultSettlementClearance.coerceAtLeast(0)

    companion object {
        private val GSON: Gson = GsonBuilder().setPrettyPrinting().create()

        fun load(path: Path): RoadConfig {
            return try {
                if (Files.exists(path)) {
                    val text = Files.readString(path)
                    GSON.fromJson(text, RoadConfig::class.java)?.normalized() ?: RoadConfig()
                } else {
                    RoadConfig().also { save(path, it) }
                }
            } catch (t: Throwable) {
                RoadConfig()
            }
        }

        fun save(path: Path, config: RoadConfig) {
            try {
                path.parent?.let { Files.createDirectories(it) }
                val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
                Files.writeString(tmp, GSON.toJson(config.normalized()))
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Throwable) {
                // Configuration failures must never take the server down.
            }
        }
    }
}

object RoadConfigStore {
    @Volatile
    var config: RoadConfig = RoadConfig()
        private set

    @Volatile
    var path: Path? = null
        private set

    fun load(configPath: Path): RoadConfig {
        path = configPath
        config = RoadConfig.load(configPath)
        return config
    }

    fun reload(): RoadConfig {
        val p = path ?: return config
        config = RoadConfig.load(p)
        return config
    }

    fun save() {
        path?.let { RoadConfig.save(it, config) }
    }

    /** Test hook. */
    fun installForTests(value: RoadConfig) {
        config = value.normalized()
    }
}
