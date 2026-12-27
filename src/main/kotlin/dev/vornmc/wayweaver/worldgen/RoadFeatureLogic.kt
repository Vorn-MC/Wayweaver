package dev.vornmc.wayweaver.worldgen

import dev.vornmc.wayweaver.config.RoadConfig
import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.graph.Compass
import dev.vornmc.wayweaver.graph.Crossroad
import dev.vornmc.wayweaver.graph.RoadMode
import dev.vornmc.wayweaver.graph.RoadSegment
import dev.vornmc.wayweaver.graph.RoadStyle
import dev.vornmc.wayweaver.graph.SubSegment
import dev.vornmc.wayweaver.math.Geometry
import dev.vornmc.wayweaver.network.RoadNetworkManager
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.Holder
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.util.RandomSource
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.WorldGenLevel
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.SaplingBlock
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.SlabType
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class RoadFeatureLogic {
    fun place(level: WorldGenLevel, origin: BlockPos): Boolean {
        val serverLevel = try {
            level.level
        } catch (_: Throwable) {
            null
        } ?: return false
        val manager = RoadNetworkManager.get(serverLevel) ?: return false
        val chunkPos = ChunkPos.containing(origin)
        manager.network.markChunkGenerated(chunkPos.x, chunkPos.z)
        val index = manager.network.chunkIndex
        val subs = index.subSegments(chunkPos.x, chunkPos.z)
        val crossroads = index.crossroads(chunkPos.x, chunkPos.z)
        if (subs.isEmpty() && crossroads.isEmpty()) return false
        val config = RoadConfigStore.config
        val structureBoxes = collectChunkStructureBoxes(level, chunkPos)
        val best = arrayOfNulls<ColumnChoice>(256)
        for (sub in subs) {
            val segment = manager.network.getSegment(sub.segmentId) ?: continue
            rasterizeSub(chunkPos, sub, segment, best)
        }

        var placed = false
        val cursor = BlockPos.MutableBlockPos()
        for (idx in 0 until 256) {
            val choice = best[idx] ?: continue
            val x = chunkPos.minBlockX + (idx and 15)
            val z = chunkPos.minBlockZ + (idx shr 4)
            val segment = manager.network.getSegment(choice.sub.segmentId) ?: continue
            val plannedY = if (choice.y == Int.MIN_VALUE) findGroundSurfaceY(level, cursor, x, z) else choice.y
            val y = if (choice.mode == RoadMode.SURFACE && segment.style == RoadStyle.NATURAL && !config.enableRoadTerraces) {
                findGroundSurfaceY(level, cursor, x, z)
            } else plannedY
            val biome = level.getBiome(BlockPos(x, y.coerceIn(level.minY + 1, level.maxY - 1), z))
            val random = RandomSource.create(Geometry.columnHash(x, z, segment.paletteSeed))
            val materials = BiomeRoadPalette.forBiome(biome, segment.style, random)
            val halfWidth = Geometry.computeHalfWidth(
                segment.width,
                Geometry.isCardinal(choice.sub.x0, choice.sub.z0, choice.sub.x1, choice.sub.z1)
            )
            if (isBlockedByStructure(x, y, z, structureBoxes)) continue
            placeColumn(level, cursor, x, z, y, choice, segment, materials, halfWidth, config)
            placed = true
        }

        val chunkBiome = level.getBiome(origin)
        for (sub in subs) {
            val segment = manager.network.getSegment(sub.segmentId) ?: continue
            if (placeDecorationsForSub(level, chunkPos, sub, segment, chunkBiome, structureBoxes)) placed = true
        }
        for (cross in crossroads) {
            if (placeCrossroad(level, chunkPos, cross)) placed = true
        }
        return placed
    }

    private data class ColumnChoice(
        val sub: SubSegment,
        val distance: Double,
        val signedPerp: Double,
        val y: Int,
        val mode: Int
    )

    private fun rasterizeSub(
        chunkPos: ChunkPos,
        sub: SubSegment,
        segment: RoadSegment,
        best: Array<ColumnChoice?>
    ) {
        val dx = sub.x1 - sub.x0
        val dz = sub.z1 - sub.z0
        val lenSq = dx.toDouble() * dx + dz.toDouble() * dz
        if (lenSq < 1.0e-6) return
        val len = kotlin.math.sqrt(lenSq)
        val halfWidth = Geometry.computeHalfWidth(segment.width, Geometry.isCardinal(sub.x0, sub.z0, sub.x1, sub.z1))
        val maxDist = halfWidth + when (sub.mode) {
            RoadMode.TUNNEL -> 2.0
            RoadMode.BRIDGE -> 1.2
            else -> 0.0
        }
        val pad = ceil(maxDist).toInt() + 1
        val minX = max(chunkPos.minBlockX, min(sub.x0, sub.x1) - pad)
        val maxX = min(chunkPos.maxBlockX, max(sub.x0, sub.x1) + pad)
        val minZ = max(chunkPos.minBlockZ, min(sub.z0, sub.z1) - pad)
        val maxZ = min(chunkPos.maxBlockZ, max(sub.z0, sub.z1) + pad)
        if (minX > maxX || minZ > maxZ) return
        val orthoX = -dz / len
        val orthoZ = dx / len
        for (x in minX..maxX) {
            for (z in minZ..maxZ) {
                var t = ((x - sub.x0) * dx + (z - sub.z0) * dz) / lenSq
                t = t.coerceIn(0.0, 1.0)
                val px = sub.x0 + dx * t
                val pz = sub.z0 + dz * t
                val ddx = x - px
                val ddz = z - pz
                val dist = hypot(ddx, ddz)
                if (dist > maxDist) continue
                val signed = ddx * orthoX + ddz * orthoZ
                val y = if (sub.hasValidY) (sub.y0 + (sub.y1 - sub.y0) * t).roundToInt() else Int.MIN_VALUE
                val idx = (x - chunkPos.minBlockX) + (z - chunkPos.minBlockZ) * 16
                val old = best[idx]
                if (old == null || dist < old.distance - 1.0e-4) {
                    best[idx] = ColumnChoice(sub, dist, signed, y, sub.mode)
                }
            }
        }
    }

    private fun placeColumn(
        level: WorldGenLevel,
        cursor: BlockPos.MutableBlockPos,
        x: Int, z: Int, y: Int,
        choice: ColumnChoice,
        segment: RoadSegment,
        materials: MaterialSet,
        halfWidth: Double,
        config: RoadConfig
    ) {
        val absPerp = abs(choice.signedPerp)
        val random = Geometry.columnHash(x, z, segment.paletteSeed)

        when (choice.mode) {
            RoadMode.TUNNEL -> placeTunnelColumn(level, cursor, x, z, y, absPerp, halfWidth, materials, random)
            RoadMode.BRIDGE -> placeBridgeColumn(level, cursor, x, z, y, absPerp, halfWidth, materials, config, random)
            RoadMode.WATER -> placeWaterColumn(level, cursor, x, z, y, absPerp, halfWidth, materials, random)
            else -> placeSurfaceColumn(
                level, cursor, x, z, y, absPerp, halfWidth, segment, materials, config, random
            )
        }
    }

    private fun placeSurfaceColumn(
        level: WorldGenLevel, cursor: BlockPos.MutableBlockPos, x: Int, z: Int, y: Int,
        absPerp: Double, halfWidth: Double, segment: RoadSegment, materials: MaterialSet,
        config: RoadConfig, random: Long
    ) {
        val outer = absPerp > halfWidth * 0.55
        if (segment.style == RoadStyle.NATURAL && outer) {
            val density = if (absPerp > halfWidth * 0.9) config.naturalRoadEdgeDensityPercent else config.naturalRoadDensityPercent
            if (Math.floorMod((random xor (random ushr 32)).toInt(), 100) >= density) return
        }
        val natural = segment.style == RoadStyle.NATURAL
        var top = if (!natural && outer) materials.edge else materials.top
        if (config.enableRoadSlabs && Math.floorMod(random.toInt(), 100) < 18) {
            top = materials.slabBottom()
        }
        if (natural) {
            val accentChance = 14 + segment.quality * 3
            if (Math.floorMod((random ushr 12).toInt(), 100) < accentChance) top = materials.accent
        } else if (config.roadWeatheringPercent < 100 && Math.floorMod((random ushr 8).toInt(), 100) >= config.roadWeatheringPercent) {
            top = if (Math.floorMod(random.toInt(), 3) == 0) materials.accent else materials.filler
        }
        val localSurfaceY = findGroundSurfaceY(level, cursor, x, z)
        val desiredTop = if (config.enableRoadTerraces) y - 1 else RoadPlacement.roadTopY(segment.style, y, localSurfaceY)
        // Deeper fills are planned as bridges; the cap keeps legacy plans from becoming walls.
        val topY = max(desiredTop, localSurfaceY - config.maxOpenCutDepth)
            .coerceAtMost(localSurfaceY + config.maxRoadFillDepth)
        if (topY < level.minY + 2) return
        cursor.set(x, topY, z)
        val existing = level.getBlockState(cursor)
        if (isProtectedBlock(existing)) return
        level.setBlock(cursor, top, 2)
        val needsFoundation = segment.style == RoadStyle.ARTIFICIAL || config.enableRoadTerraces
        if (needsFoundation && config.enableRoadFoundations && topY > localSurfaceY - 1) {
            fillColumnDown(level, cursor, x, z, localSurfaceY - 1, topY - 1, materials.filler)
        }
        clearHeadroom(level, cursor, x, topY + 1, z, config.roadHeadroomHeight)
        if (config.enableRetainingWalls && outer && localSurfaceY > topY) {
            val wallTop = min(localSurfaceY, topY + config.retainingWallHeight)
            for (wy in topY + 1..wallTop) {
                cursor.set(x, wy, z)
                val wallSpace = level.getBlockState(cursor)
                if (wallSpace.isAir || wallSpace.canBeReplaced()) {
                    level.setBlock(cursor, materials.wall, 2)
                }
            }
        }
    }

    private fun placeBridgeColumn(
        level: WorldGenLevel, cursor: BlockPos.MutableBlockPos, x: Int, z: Int, y: Int,
        absPerp: Double, halfWidth: Double, materials: MaterialSet,
        config: RoadConfig, random: Long
    ) {
        val deckY = y - 1
        if (absPerp <= halfWidth) {
            val top = if (config.enableBridgeSlabs && Math.floorMod(random.toInt(), 100) < 50) {
                materials.slabBottom()
            } else materials.top
            level.setBlock(cursor.set(x, deckY, z), top, 2)
            clearHeadroom(level, cursor, x, y, z, config.roadHeadroomHeight)
        } else if (config.enableBridgeRailings && absPerp <= halfWidth + 1.2) {
            val rail = materials.wood.fence.defaultBlockState()
            level.setBlock(cursor.set(x, y, z), rail, 2)
            updateRailingShape(level, BlockPos(x, y, z))
        }
    }

    private fun placeWaterColumn(
        level: WorldGenLevel, cursor: BlockPos.MutableBlockPos, x: Int, z: Int, y: Int,
        absPerp: Double, halfWidth: Double, materials: MaterialSet, random: Long
    ) {
        if (absPerp > halfWidth) return
        val top = if (Math.floorMod(random.toInt(), 5) == 0) {
            materials.wood.slabBottom()
        } else {
            materials.wood.planks.defaultBlockState()
        }
        level.setBlock(cursor.set(x, y - 1, z), top, 2)
    }

    private fun placeTunnelColumn(
        level: WorldGenLevel, cursor: BlockPos.MutableBlockPos, x: Int, z: Int, y: Int,
        absPerp: Double, halfWidth: Double, materials: MaterialSet, random: Long
    ) {
        if (absPerp <= halfWidth) {
            level.setBlock(cursor.set(x, y - 1, z), materials.filler, 2)
            for (dy in 0..3) {
                val p = cursor.set(x, y + dy, z)
                val state = level.getBlockState(p)
                if (!state.isAir && !isProtectedBlock(state)) level.setBlock(p, Blocks.AIR.defaultBlockState(), 2)
            }
        } else if (absPerp <= halfWidth + 2.0) {
            for (dy in -1..2) {
                val p = cursor.set(x, y + dy, z)
                if (level.getBlockState(p).isAir || level.getBlockState(p).canBeReplaced()) {
                    level.setBlock(p, materials.edge, 2)
                }
            }
        }
        if (Math.floorMod(random.toInt(), 11) == 0 && absPerp <= halfWidth) {
            val p = cursor.set(x, y + 2, z)
            if (level.getBlockState(p).isAir) level.setBlock(p, Blocks.LANTERN.defaultBlockState(), 2)
        }
    }

    private fun placeDecorationsForSub(
        level: WorldGenLevel, chunkPos: ChunkPos, sub: SubSegment, segment: RoadSegment,
        biome: Holder<Biome>, structureBoxes: List<BoundingBox>
    ): Boolean {
        val config = RoadConfigStore.config
        val segLen = segment.totalLength
        val activeStart = segment.effectiveStartExclusion(config.fallbackExclusion()) + 4.0
        val activeEnd = segLen - segment.effectiveEndExclusion(config.fallbackExclusion()) - 4.0
        if (activeEnd <= activeStart + 12) return false
        val subStart = sub.distFromStart
        val subEnd = subStart + sub.length
        if (subEnd < activeStart || subStart > activeEnd) return false
        val invLen = 1.0 / sub.length
        val dirX = (sub.x1 - sub.x0) * invLen
        val dirZ = (sub.z1 - sub.z0) * invLen
        val orthoX = -dirZ
        val orthoZ = dirX
        val cardinal = Geometry.isCardinal(sub.x0, sub.z0, sub.x1, sub.z1)
        val halfWidth = Geometry.computeHalfWidth(segment.width, cardinal)
        val sideOffset = halfWidth + if (cardinal) 1.05 else 1.15
        val wood = WoodSelector.forBiome(biome)
        val materials = BiomeRoadPalette.forBiome(
            biome, segment.style, RandomSource.create(Geometry.columnHash(sub.anchorX, sub.anchorZ, segment.paletteSeed))
        )
        var placed = false

        if (sub.isTunnel && sub.hasValidY) {
            val perpStepX = -Integer.signum(sub.z1 - sub.z0)
            val perpStepZ = Integer.signum(sub.x1 - sub.x0)
            val halfSpan = max(2, (segment.width + 1) / 2 + 1)
            if (config.enableTunnelPortals) {
                val steps = max(1, sub.length.roundToInt())
                for (s in 0..steps) {
                    val t = s.toDouble() / steps
                    val cx = (sub.x0 + (sub.x1 - sub.x0) * t).roundToInt()
                    val cz = (sub.z0 + (sub.z1 - sub.z0) * t).roundToInt()
                    if (cx shr 4 != chunkPos.x || cz shr 4 != chunkPos.z) continue
                    val roadY = (sub.y0 + (sub.y1 - sub.y0) * t).roundToInt()
                    if (isBlockedByStructure(cx, roadY, cz, structureBoxes)) continue
                    val surf = findGroundSurfaceY(level, BlockPos(cx, roadY, cz))
                    if (surf - roadY >= 6) {
                        val prevT = ((s - 1).toDouble() / steps).coerceIn(0.0, 1.0)
                        val nextT = ((s + 1).toDouble() / steps).coerceIn(0.0, 1.0)
                        val prevX = (sub.x0 + (sub.x1 - sub.x0) * prevT).roundToInt()
                        val prevZ = (sub.z0 + (sub.z1 - sub.z0) * prevT).roundToInt()
                        val nextX = (sub.x0 + (sub.x1 - sub.x0) * nextT).roundToInt()
                        val nextZ = (sub.z0 + (sub.z1 - sub.z0) * nextT).roundToInt()
                        val prevOver = findGroundSurfaceY(level, BlockPos(prevX, roadY, prevZ)) - roadY
                        val nextOver = findGroundSurfaceY(level, BlockPos(nextX, roadY, nextZ)) - roadY
                        if ((prevOver < 6 && nextOver >= 6) || (nextOver < 6 && prevOver >= 6)) {
                            RoadDecorations.placeTunnelPortal(
                                level, BlockPos(cx, roadY, cz), perpStepX, perpStepZ, halfSpan,
                                segment.style == RoadStyle.ARTIFICIAL, wood, materials
                            )
                            placed = true
                        }
                    }
                }
            }
            if (config.enableTunnelSupports) {
                val spacing = max(2, config.tunnelSupportSpacing)
                forEachMilestone(sub, spacing, max(subStart, activeStart), min(subEnd, activeEnd)) { d ->
                    val t = (d - subStart) * invLen
                    val ax = (sub.x0 + (sub.x1 - sub.x0) * t).roundToInt()
                    val az = (sub.z0 + (sub.z1 - sub.z0) * t).roundToInt()
                    if (ax shr 4 == chunkPos.x && az shr 4 == chunkPos.z) {
                        val roadY = (sub.y0 + (sub.y1 - sub.y0) * t).roundToInt()
                        if (!isBlockedByStructure(ax, roadY, az, structureBoxes) &&
                            findGroundSurfaceY(level, BlockPos(ax, roadY, az)) - roadY >= 6
                        ) {
                            RoadDecorations.placeTunnelSupportArch(
                                level, BlockPos(ax, roadY, az), perpStepX, perpStepZ, halfSpan,
                                segment.style == RoadStyle.ARTIFICIAL, wood, materials,
                                config.enableTunnelLanterns
                            )
                            placed = true
                        }
                    }
                }
            }
            return placed
        }

        if (sub.isBridge && sub.hasValidY) {
            val pierSpacing = if (sub.spanLength >= config.minViaductLength) {
                max(2, config.viaductPierSpacing)
            } else {
                max(2, config.bridgePierSpacing)
            }
            val spanStart = sub.spanStartDist
            val spanEnd = sub.spanStartDist + sub.spanLength
            forEachMilestone(sub, pierSpacing, max(spanStart, activeStart), min(spanEnd, activeEnd)) { d ->
                val t = (d - subStart) * invLen
                val cx = sub.x0 + (sub.x1 - sub.x0) * t
                val cz = sub.z0 + (sub.z1 - sub.z0) * t
                for (side in intArrayOf(-1, 1)) {
                    val px = (cx + orthoX * side * (halfWidth + 0.6)).roundToInt()
                    val pz = (cz + orthoZ * side * (halfWidth + 0.6)).roundToInt()
                    if (px shr 4 != chunkPos.x || pz shr 4 != chunkPos.z) continue
                    val roadY = (sub.y0 + (sub.y1 - sub.y0) * t).roundToInt()
                    if (isBlockedByStructure(px, roadY, pz, structureBoxes)) continue
                    val floorY = findFloorY(level, px, pz)
                    RoadDecorations.placeBridgePier(
                        level, BlockPos(px, roadY, pz), segment.style == RoadStyle.ARTIFICIAL,
                        config.enableBridgeLanterns, wood, materials, floorY
                    )
                    placed = true
                }
            }
            return placed
        }

        if (sub.isWater) {
            if (!config.enableWaterBuoys) return false
            forEachMilestone(sub, max(1, config.distanceBetweenBuoys), max(subStart, activeStart), min(subEnd, activeEnd)) { d ->
                val t = (d - subStart) * invLen
                val bx = (sub.x0 + (sub.x1 - sub.x0) * t).roundToInt()
                val bz = (sub.z0 + (sub.z1 - sub.z0) * t).roundToInt()
                if (bx shr 4 == chunkPos.x && bz shr 4 == chunkPos.z) {
                    val surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, bx, bz)
                    if (!isBlockedByStructure(bx, surfaceY, bz, structureBoxes) &&
                        isOpenWaterForBuoy(level, BlockPos(bx, surfaceY, bz))
                    ) {
                        RoadDecorations.placeWaterBuoy(level, BlockPos(bx, surfaceY, bz))
                        placed = true
                    }
                }
            }
            return placed
        }

        if (config.placeWaypointsOnly) {
            forEachMilestone(sub, max(1, config.waypointSpacing), max(subStart, activeStart), min(subEnd, activeEnd)) { d ->
                val t = (d - subStart) * invLen
                val wx = (sub.x0 + (sub.x1 - sub.x0) * t).roundToInt()
                val wz = (sub.z0 + (sub.z1 - sub.z0) * t).roundToInt()
                if (wx shr 4 == chunkPos.x && wz shr 4 == chunkPos.z) {
                    val sy = findGroundSurfaceY(level, BlockPos(wx, 0, wz))
                    if (!isBlockedByStructure(wx, sy, wz, structureBoxes)) {
                        RoadDecorations.placeFenceWaypoint(level, BlockPos(wx, sy, wz))
                        placed = true
                    }
                }
            }
            return placed
        }

        if (config.enableDistanceSigns) {
            val startSign = activeStart + 8.0
            val endSign = activeEnd - 8.0
            val totalMeters = segLen.roundToInt()
            if (!segment.startIsJunction && containsMilestone(startSign, subStart, subEnd)) {
                placed = tryPlaceSign(
                    level, chunkPos, sub, startSign, dirX, dirZ, orthoX, orthoZ, sideOffset,
                    true, totalMeters, wood, structureBoxes
                ) || placed
            }
            if (!segment.endIsJunction && containsMilestone(endSign, subStart, subEnd)) {
                placed = tryPlaceSign(
                    level, chunkPos, sub, endSign, dirX, dirZ, orthoX, orthoZ, sideOffset,
                    false, totalMeters, wood, structureBoxes
                ) || placed
            }
        }

        if (config.enableLampposts) {
            val qualityScale = 1.25 - (segment.quality - 1) * 0.055
            val step = max(1, (config.lamppostSpacing * qualityScale).roundToInt())
            val lampMin = activeStart + 18.0
            val lampMax = activeEnd - 18.0
            if (lampMax > lampMin) {
                var index = 0L
                forEachMilestone(sub, step, max(subStart, lampMin), min(subEnd, lampMax)) { d ->
                    val t = (d - subStart) * invLen
                    val cx = sub.x0 + (sub.x1 - sub.x0) * t
                    val cz = sub.z0 + (sub.z1 - sub.z0) * t
                    val side = if (index++ % 2L == 0L) 1.0 else -1.0
                    val px = (cx + orthoX * sideOffset * side).roundToInt()
                    val pz = (cz + orthoZ * sideOffset * side).roundToInt()
                    if (px shr 4 == chunkPos.x && pz shr 4 == chunkPos.z &&
                        cx.roundToInt() shr 4 == chunkPos.x && cz.roundToInt() shr 4 == chunkPos.z
                    ) {
                        val roadY = findGroundSurfaceY(level, BlockPos(cx.roundToInt(), 0, cz.roundToInt()))
                        val postY = findGroundSurfaceY(level, BlockPos(px, 0, pz))
                        if (abs(postY - roadY) <= 2 && findWaterSurfaceY(level, px, postY, pz) == Int.MIN_VALUE &&
                            !isBlockedByStructure(px, postY, pz, structureBoxes)
                        ) {
                            if (segment.style == RoadStyle.ARTIFICIAL) {
                                val arm = toCardinal(-orthoX * side, -orthoZ * side)
                                RoadDecorations.placeLamppost(level, BlockPos(px, postY, pz), arm, wood)
                            } else {
                                RoadDecorations.placeFenceWaypoint(level, BlockPos(px, postY, pz))
                            }
                            placed = true
                        }
                    }
                }
            }
        }
        return placed
    }

    private fun tryPlaceSign(
        level: WorldGenLevel, chunkPos: ChunkPos, sub: SubSegment, d: Double,
        dirX: Double, dirZ: Double, orthoX: Double, orthoZ: Double, sideOffset: Double,
        startSign: Boolean, totalMeters: Int, wood: WoodAssets, structureBoxes: List<BoundingBox>
    ): Boolean {
        val t = (d - sub.distFromStart) / sub.length
        if (t !in 0.0..1.0) return false
        val cx = sub.x0 + (sub.x1 - sub.x0) * t
        val cz = sub.z0 + (sub.z1 - sub.z0) * t
        val px = (cx + orthoX * sideOffset).roundToInt()
        val pz = (cz + orthoZ * sideOffset).roundToInt()
        if (px shr 4 != chunkPos.x || pz shr 4 != chunkPos.z) return false
        val sy = findGroundSurfaceY(level, BlockPos(px, 0, pz))
        if (isBlockedByStructure(px, sy, pz, structureBoxes)) return false
        val config = RoadConfigStore.config
        val lines = if (startSign) {
            config.welcomeSignText.split('/')
        } else {
            config.nextVillageSignText.split('/').map { it.replace("%d", totalMeters.toString()) }
        }
        val facing = if (dirX * dirX + dirZ * dirZ > 0) toCardinal(dirX, dirZ) else Direction.SOUTH
        RoadDecorations.placeDistanceSign(level, BlockPos(px, sy, pz), facing, lines, wood)
        return true
    }

    private fun placeCrossroad(level: WorldGenLevel, chunkPos: ChunkPos, cross: Crossroad): Boolean {
        if (cross.postX shr 4 != chunkPos.x || cross.postZ shr 4 != chunkPos.z) return false
        val config = RoadConfigStore.config
        val sy = findGroundSurfaceY(level, BlockPos(cross.postX, 0, cross.postZ))
        val wood = WoodSelector.forBiome(level.getBiome(BlockPos(cross.postX, sy, cross.postZ)))
        if (config.enableCrossroadLamps) {
            RoadDecorations.placeCrossroadLamp(level, BlockPos(cross.postX, sy, cross.postZ), wood)
        }
        if (config.enableCrossroadSigns) {
            val lines = ArrayList<String>()
            lines.add("Crossroads")
            for (branch in cross.branches.take(3)) {
                val dirName = when (branch.direction) {
                    Compass.NORTH -> "N"
                    Compass.SOUTH -> "S"
                    Compass.EAST -> "E"
                    else -> "W"
                }
                lines.add("$dirName ${branch.distanceMeters}m")
            }
            val signPos = BlockPos(cross.postX + 1, sy, cross.postZ)
            if (signPos.x shr 4 == chunkPos.x && signPos.z shr 4 == chunkPos.z &&
                level.getBlockState(signPos).isAir
            ) {
                RoadDecorations.placeCrossroadSign(level, signPos, Direction.SOUTH, lines, wood)
            }
        }
        return true
    }

    private inline fun forEachMilestone(
        sub: SubSegment, spacing: Int, start: Double, end: Double, action: (Double) -> Unit
    ) {
        if (spacing <= 0 || end < start) return
        var k = ceil(start / spacing)
        val last = floor(end / spacing)
        while (k <= last) {
            val d = k * spacing
            if (containsMilestone(d, sub.distFromStart, sub.distFromStart + sub.length)) action(d)
            k += 1.0
        }
    }

    private fun containsMilestone(d: Double, start: Double, end: Double): Boolean = d >= start && d < end

    private fun fillColumnDown(
        level: WorldGenLevel, cursor: BlockPos.MutableBlockPos, x: Int, z: Int,
        minFillY: Int, fillTopY: Int, fillBlock: BlockState
    ) {
        val bottom = max(level.minY + 2, minFillY)
        for (y in fillTopY downTo bottom) {
            cursor.set(x, y, z)
            val existing = level.getBlockState(cursor)
            if (!existing.isAir && !existing.canBeReplaced() && existing.fluidState.isEmpty &&
                !existing.`is`(Blocks.GRASS_BLOCK) && !existing.`is`(Blocks.DIRT_PATH) &&
                !existing.`is`(Blocks.ICE) && (isProtectedBlock(existing) || !isNonGroundSurfaceBlock(existing))
            ) break
            level.setBlock(cursor, fillBlock, 2)
        }
    }

    private fun clearHeadroom(
        level: WorldGenLevel, cursor: BlockPos.MutableBlockPos, x: Int, baseY: Int, z: Int, height: Int
    ) {
        for (dy in 0 until height) {
            cursor.set(x, baseY + dy, z)
            val above = level.getBlockState(cursor)
            if (!above.isAir && above.fluidState.isEmpty && !isProtectedBlock(above)) {
                level.setBlock(cursor, Blocks.AIR.defaultBlockState(), 2)
            }
        }
    }

    private fun isStartValid(start: net.minecraft.world.level.levelgen.structure.StructureStart): Boolean {
        val method = start.javaClass.methods.firstOrNull {
            it.name == "isValid" && it.parameterCount == 0
        } ?: start.javaClass.methods.firstOrNull {
            it.name == "canBeReferenced" && it.parameterCount == 0
        }
        return try {
            method?.invoke(start) as? Boolean ?: true
        } catch (_: Throwable) {
            true
        }
    }

    private fun isProtectedBlock(state: BlockState): Boolean =
        state.`is`(Blocks.BEDROCK) || state.`is`(BlockTags.LOGS) || state.`is`(BlockTags.PLANKS) ||
            state.`is`(BlockTags.WOODEN_FENCES) || state.`is`(BlockTags.FENCES) || state.`is`(BlockTags.WALLS) ||
            state.`is`(BlockTags.STAIRS) || state.`is`(BlockTags.SLABS) || state.`is`(BlockTags.DOORS) ||
            state.`is`(BlockTags.BEDS) || state.`is`(BlockTags.ALL_SIGNS) || state.`is`(Blocks.LANTERN) ||
            state.`is`(Blocks.SOUL_LANTERN) || state.`is`(Blocks.TORCH) || state.`is`(Blocks.WALL_TORCH) ||
            state.`is`(Blocks.CHEST) || state.`is`(Blocks.GLASS) || state.`is`(Blocks.GLASS_PANE)

    private fun isNonGroundSurfaceBlock(state: BlockState): Boolean =
        state.isAir || state.canBeReplaced() || state.`is`(BlockTags.LEAVES) || state.`is`(BlockTags.LOGS) ||
            state.`is`(BlockTags.FLOWERS) || state.block is SaplingBlock || state.`is`(BlockTags.CROPS) ||
            state.`is`(BlockTags.WOOL_CARPETS) || state.`is`(Blocks.SNOW) || state.`is`(Blocks.POWDER_SNOW) ||
            state.`is`(BlockTags.FENCES) || state.`is`(BlockTags.FENCE_GATES) || state.`is`(BlockTags.WALLS) ||
            state.`is`(BlockTags.ALL_SIGNS) || state.`is`(BlockTags.BANNERS) || state.`is`(BlockTags.BUTTONS) ||
            state.`is`(Blocks.LANTERN) || state.`is`(Blocks.SOUL_LANTERN) || state.`is`(Blocks.TORCH) ||
            state.`is`(Blocks.WALL_TORCH) || state.`is`(Blocks.RED_MUSHROOM_BLOCK) || state.`is`(Blocks.BROWN_MUSHROOM_BLOCK) ||
            state.`is`(Blocks.MUSHROOM_STEM) || state.`is`(Blocks.BAMBOO) || state.`is`(Blocks.SUGAR_CANE) ||
            state.`is`(Blocks.CACTUS) || state.`is`(Blocks.VINE) || state.`is`(Blocks.GLOW_LICHEN) ||
            state.`is`(Blocks.MOSS_CARPET) || state.`is`(Blocks.AZALEA) || state.`is`(Blocks.FLOWERING_AZALEA) ||
            state.`is`(Blocks.LILY_PAD) || state.`is`(Blocks.COBWEB) ||
            (state.block is SlabBlock && state.getValue(SlabBlock.TYPE) == SlabType.BOTTOM)

    fun findGroundSurfaceY(level: WorldGenLevel, pos: BlockPos): Int =
        findGroundSurfaceY(level, BlockPos.MutableBlockPos(), pos.x, pos.z)

    fun findGroundSurfaceY(level: WorldGenLevel, cursor: BlockPos.MutableBlockPos, x: Int, z: Int): Int {
        val y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)
        val minY = level.minY + 2
        cursor.set(x, y - 1, z)
        var safety = 48
        while (cursor.y > minY && safety-- > 0) {
            val state = level.getBlockState(cursor)
            if (!isNonGroundSurfaceBlock(state)) return cursor.y + 1
            cursor.move(Direction.DOWN)
        }
        return cursor.y + 1
    }

    private fun findFloorY(level: WorldGenLevel, x: Int, z: Int): Int =
        level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z)

    private fun findWaterSurfaceY(level: WorldGenLevel, x: Int, localSurfaceY: Int, z: Int): Int {
        val topWaterY = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z)
        val cursor = BlockPos.MutableBlockPos()
        if (topWaterY > level.minY + 2) {
            cursor.set(x, topWaterY - 1, z)
            if (level.getFluidState(cursor).`is`(FluidTags.WATER)) return topWaterY
            if (level.getBlockState(cursor).`is`(Blocks.ICE)) {
                cursor.set(x, topWaterY - 2, z)
                if (level.getFluidState(cursor).`is`(FluidTags.WATER)) return topWaterY
            }
        }
        cursor.set(x, localSurfaceY, z)
        if (!level.getFluidState(cursor).`is`(FluidTags.WATER)) return Int.MIN_VALUE
        var y = localSurfaceY
        val maxY = min(level.maxY - 1, localSurfaceY + 16)
        while (y < maxY && level.getFluidState(cursor.set(x, y, z)).`is`(FluidTags.WATER)) y++
        return y
    }

    private fun isOpenWaterForBuoy(level: WorldGenLevel, surfacePos: BlockPos): Boolean {
        val waterPos = surfacePos.below()
        if (!level.getFluidState(waterPos).`is`(FluidTags.WATER)) return false
        var neighbors = 0
        for (dir in arrayOf(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST)) {
            val neighbor = waterPos.relative(dir)
            if (neighbor.x shr 4 != waterPos.x shr 4 || neighbor.z shr 4 != waterPos.z shr 4) continue
            if (level.getFluidState(neighbor).`is`(FluidTags.WATER)) neighbors++
        }
        return neighbors >= 3
    }

    private fun updateRailingShape(level: WorldGenLevel, pos: BlockPos) {
        val localX = pos.x and 15
        val localZ = pos.z and 15
        if (localX == 0 || localX == 15 || localZ == 0 || localZ == 15) return
        if (!level.ensureCanWrite(pos)) return
        val current = level.getBlockState(pos)
        if (current.`is`(BlockTags.FENCES) || current.`is`(BlockTags.WALLS)) {
            val updated = Block.updateFromNeighbourShapes(current, level, pos)
            if (updated != current) level.setBlock(pos, updated, 2)
        }
    }

    private fun collectChunkStructureBoxes(level: WorldGenLevel, chunkPos: ChunkPos): List<BoundingBox> {
        val center = level.getChunk(chunkPos.x, chunkPos.z)
        val refs = center.allReferences
        if (refs.isEmpty()) return emptyList()
        val minX = chunkPos.minBlockX - 1
        val minZ = chunkPos.minBlockZ - 1
        val maxX = chunkPos.maxBlockX + 1
        val maxZ = chunkPos.maxBlockZ + 1
        val boxes = ArrayList<BoundingBox>(8)
        for ((structure, packedChunks) in refs) {
            val it = packedChunks.iterator()
            while (it.hasNext()) {
                val packed = it.nextLong()
                val scx = ChunkPos.getX(packed)
                val scz = ChunkPos.getZ(packed)
                if (!level.hasChunk(scx, scz)) continue
                val startChunk = try {
                    level.getChunk(scx, scz, ChunkStatus.STRUCTURE_STARTS, false)
                } catch (ignored: Throwable) {
                    null
                } ?: continue
                val start = startChunk.getStartForStructure(structure) ?: continue
                if (!isStartValid(start)) continue
                for (piece in start.pieces) {
                    if (piece is PoolElementStructurePiece && isStreetOrTerminator(piece)) continue
                    val box = piece.boundingBox
                    if (box.intersects(minX, minZ, maxX, maxZ)) {
                        boxes.add(box.inflatedBy(1, 0, 1))
                    }
                }
            }
        }
        return boxes
    }

    private fun isStreetOrTerminator(piece: PoolElementStructurePiece): Boolean {
        val desc = piece.getElement().toString().lowercase()
        return desc.contains("/streets/") || desc.contains("street") ||
            desc.contains("/roads/") || desc.contains("/paths/") ||
            desc.contains("/terminators/") || desc.contains("terminator")
    }

    private fun isBlockedByStructure(x: Int, y: Int, z: Int, boxes: List<BoundingBox>): Boolean {
        for (box in boxes) {
            if (x >= box.minX() && x <= box.maxX() && z >= box.minZ() && z <= box.maxZ() &&
                y >= box.minY() - 2 && y <= box.maxY() + 4
            ) return true
        }
        return false
    }

    private fun toCardinal(dx: Double, dz: Double): Direction =
        if (abs(dx) >= abs(dz)) {
            if (dx >= 0) Direction.EAST else Direction.WEST
        } else {
            if (dz >= 0) Direction.SOUTH else Direction.NORTH
        }
}
