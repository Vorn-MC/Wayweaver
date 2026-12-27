package dev.vornmc.wayweaver.structure

import dev.vornmc.wayweaver.Wayweaver
import dev.vornmc.wayweaver.terrain.MinecraftTerrainSampler
import net.minecraft.core.Holder
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.StructurePiece
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement

class StructureLocator(
    private val level: ServerLevel,
    private val terrain: MinecraftTerrainSampler
) {
    data class LocatedStructure(
        val x: Int, val y: Int, val z: Int,
        val structureId: String,
        val exits: List<IntArray>,
        val structureBounds: IntArray,
        val buildingBoxes: IntArray
    )

    data class RegionScanResult(val structures: List<LocatedStructure>, val completedRegions: List<Long>)

    private val structureState = level.chunkSource.generatorState
    private val seed = structureState.levelSeed
    private val generator = level.chunkSource.generator
    private val randomState = level.chunkSource.randomState()
    private val templateManager: Any = level.javaClass.methods
        .firstOrNull {
            it.parameterCount == 0 && it.returnType.name.endsWith("StructureTemplateManager")
        }
        ?.invoke(level) ?: error("No structure template manager accessor")

    fun scanRegions(
        entries: List<StructureSelector.Entry>,
        packedRegions: List<Long>,
        regionShift: Int,
        focusX: Int,
        focusZ: Int,
        deadlineNanos: Long
    ): RegionScanResult {
        if (entries.isEmpty() || packedRegions.isEmpty()) return RegionScanResult(emptyList(), emptyList())
        val regionSize = 1 shl regionShift
        val found = ArrayList<LocatedStructure>(packedRegions.size * 2)
        val completed = ArrayList<Long>(packedRegions.size)
        val biomeProbeCache = HashMap<Long, Array<Holder<Biome>?>>()

        for (regionKey in packedRegions) {
            if (Thread.currentThread().isInterrupted) break
            if (deadlineNanos != Long.MAX_VALUE && System.nanoTime() >= deadlineNanos) break
            val rx = (regionKey shr 32).toInt()
            val rz = regionKey.toInt()
            val minX = rx shl regionShift
            val minZ = rz shl regionShift
            val maxX = minX + regionSize - 1
            val maxZ = minZ + regionSize - 1
            val finished = scanBounds(entries, minX, minZ, maxX, maxZ, focusX, focusZ, deadlineNanos, biomeProbeCache, found)
            if (!finished) break
            completed.add(regionKey)
        }
        return RegionScanResult(found, completed)
    }

    private fun scanBounds(
        entries: List<StructureSelector.Entry>,
        minBlockX: Int, minBlockZ: Int, maxBlockX: Int, maxBlockZ: Int,
        focusX: Int, focusZ: Int,
        deadlineNanos: Long,
        biomeProbeCache: MutableMap<Long, Array<Holder<Biome>?>>,
        out: MutableList<LocatedStructure>
    ): Boolean {
        data class ChunkCandidates(val chunkPos: ChunkPos, val entries: MutableList<StructureSelector.Entry>, val distSq: Long)
        val candidatesByChunk = HashMap<Long, ChunkCandidates>()
        val minChunkX = minBlockX shr 4
        val maxChunkX = maxBlockX shr 4
        val minChunkZ = minBlockZ shr 4
        val maxChunkZ = maxBlockZ shr 4

        for (entry in entries) {
            val spacing = entry.placement.spacing()
            if (spacing <= 0) continue
            val minRx = Math.floorDiv(minChunkX, spacing) - 1
            val maxRx = Math.floorDiv(maxChunkX, spacing) + 1
            val minRz = Math.floorDiv(minChunkZ, spacing) - 1
            val maxRz = Math.floorDiv(maxChunkZ, spacing) + 1
            for (rx in minRx..maxRx) {
                for (rz in minRz..maxRz) {
                    if (Thread.currentThread().isInterrupted) return false
                    val candidate = entry.placement.getPotentialStructureChunk(seed, rx * spacing, rz * spacing)
                    val cx = candidate.x
                    val cz = candidate.z
                    if (cx !in minChunkX..maxChunkX || cz !in minChunkZ..maxChunkZ) continue
                    val chunkKey = pack(cx, cz)
                    val existing = candidatesByChunk[chunkKey]
                    if (existing != null && existing.entries.contains(entry)) continue
                    if (!entry.placement.isStructureChunk(structureState, cx, cz)) continue
                    val minX = candidate.minBlockX
                    val minZ = candidate.minBlockZ
                    val probes = biomeProbeCache.getOrPut(chunkKey) { arrayOfNulls(BIOME_PROBE_OFFSETS.size) }
                    var biomeMatches = false
                    for (p in BIOME_PROBE_OFFSETS.indices) {
                        var b = probes[p]
                        if (b == null) {
                            val px = minX + BIOME_PROBE_OFFSETS[p][0]
                            val pz = minZ + BIOME_PROBE_OFFSETS[p][1]
                            val py = terrain.sampleSurfaceHeight(px, pz)
                            b = terrain.biomeHolder(px, py, pz)
                            probes[p] = b
                        }
                        if (entry.structure.biomes().contains(b)) {
                            biomeMatches = true
                            break
                        }
                    }
                    if (biomeMatches) {
                        val target = existing ?: run {
                            val dx = (candidate.middleBlockX - focusX).toLong()
                            val dz = (candidate.middleBlockZ - focusZ).toLong()
                            ChunkCandidates(candidate, ArrayList(4), dx * dx + dz * dz).also {
                                candidatesByChunk[chunkKey] = it
                            }
                        }
                        target.entries.add(entry)
                    }
                }
            }
        }

        if (candidatesByChunk.isEmpty()) return true
        val sorted = candidatesByChunk.values.sortedBy { it.distSq }
        for (chunkCand in sorted) {
            if (Thread.currentThread().isInterrupted) return false
            if (deadlineNanos != Long.MAX_VALUE && System.nanoTime() >= deadlineNanos) return false
            val matchedPlacements = HashSet<Any>()
            for (entry in chunkCand.entries) {
                if (matchedPlacements.contains(entry.placement)) continue
                val verified = verifyCandidate(chunkCand.chunkPos, entry) ?: continue
                matchedPlacements.add(entry.placement)
                out.add(verified)
            }
        }
        return true
    }

    private fun verifyCandidate(chunkPos: ChunkPos, entry: StructureSelector.Entry): LocatedStructure? {
        return try {
            val start = generateStructure(chunkPos, entry) as? StructureStart
                ?: return null
            if (!isValidStart(start)) return null
            val box = start.boundingBox
            val center = box.center
            val centerY = terrain.sampleSurfaceHeight(center.x, center.z)
            val buildingBoxes = ArrayList<BoundingBox>()
            val streetBoxes = ArrayList<BoundingBox>()
            for (piece in start.pieces) {
                if (piece is PoolElementStructurePiece) {
                    if (isStreetElement(piece.element)) {
                        streetBoxes.add(piece.boundingBox)
                    } else if (!isStreetOrTerminatorElement(piece.element)) {
                        buildingBoxes.add(piece.boundingBox)
                    }
                } else {
                    buildingBoxes.add(piece.boundingBox)
                }
            }
            val exits = extractOutermostStreetExits(streetBoxes, buildingBoxes, center.x, center.z)
            LocatedStructure(
                center.x, centerY, center.z, entry.structureId, exits,
                intArrayOf(box.minX(), box.minZ(), box.maxX(), box.maxZ()),
                packBuildingBoxes(buildingBoxes, 64)
            )
        } catch (t: Throwable) {
            Wayweaver.LOGGER.warn("[Wayweaver] Skipped structure verification at {} due to exception", chunkPos, t)
            null
        }
    }

    private fun generateStructure(chunkPos: ChunkPos, entry: StructureSelector.Entry): Any? {
        val predicate = java.util.function.Predicate<Holder<Biome>> { biome ->
            entry.structure.biomes().contains(biome)
        }
        val climateSampler = try {
            randomState.javaClass.methods
                .firstOrNull { it.name == "sampler" && it.parameterCount == 0 }
                ?.invoke(randomState)
                ?: run {
                    val contextClass = Class.forName("net.minecraft.world.level.levelgen.densityfunction.SamplerContext")
                    val empty = contextClass.getField("EMPTY_UNCACHED").get(null)
                    randomState.javaClass.methods
                        .first { it.name == "createClimateSampler" && it.parameterCount == 1 }
                        .invoke(randomState, empty)
                }
        } catch (_: Throwable) {
            null
        }
        val base = arrayOf<Any?>(
            entry.holder,
            level.dimension(),
            level.registryAccess(),
            generator,
            generator.biomeSource,
            climateSampler,
            randomState,
            templateManager,
            seed,
            chunkPos,
            0,
            level,
            predicate
        )
        val candidates = listOf(
            base,
            arrayOf<Any?>(
                entry.holder, level.dimension(), level.registryAccess(), generator, generator.biomeSource,
                randomState, templateManager, seed, chunkPos, 0, level, predicate
            ),
            arrayOf<Any?>(
                entry.holder, level.dimension(), level.registryAccess(), generator, generator.biomeSource,
                climateSampler, randomState, templateManager, seed, chunkPos, level, predicate
            )
        )
        for (args in candidates) {
            val method = entry.structure.javaClass.methods.firstOrNull {
                it.name == "generate" && it.parameterCount == args.size
            } ?: continue
            try {
                return method.invoke(entry.structure, *args)
            } catch (_: Throwable) {
                // Try the next known signature for another Minecraft version.
            }
        }
        return null
    }

    private fun isValidStart(start: Any): Boolean {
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

    private fun extractOutermostStreetExits(
        streetBoxes: List<BoundingBox>,
        buildingBoxes: List<BoundingBox>,
        cx: Int,
        cz: Int
    ): List<IntArray> {
        if (streetBoxes.isEmpty()) return emptyList()
        val sectorBest = arrayOfNulls<IntArray>(8)
        val sectorBestDistSq = DoubleArray(8)
        val seaLevel = terrain.seaLevel()

        for (sb in streetBoxes) {
            val midX = (sb.minX() + sb.maxX()) / 2
            val midZ = (sb.minZ() + sb.maxZ()) / 2
            val edgePoints = arrayOf(
                intArrayOf(sb.minX(), midZ), intArrayOf(sb.maxX(), midZ),
                intArrayOf(midX, sb.minZ()), intArrayOf(midX, sb.maxZ())
            )
            var bestX = 0
            var bestZ = 0
            var bestY = 0
            var bestDistSq = -1.0
            for (pt in edgePoints) {
                val px = pt[0]
                val pz = pt[1]
                val dx = (px - cx).toDouble()
                val dz = (pz - cz).toDouble()
                val d2 = dx * dx + dz * dz
                if (d2 <= bestDistSq || d2 < 4.0 || isInsideAnyBox(px, pz, buildingBoxes)) continue
                val floorY = terrain.sampleFloorHeight(px, pz)
                if (floorY < seaLevel) continue
                val inv = 1.0 / Math.sqrt(d2)
                val outX = px + Math.round(dx * inv * 6.0).toInt()
                val outZ = pz + Math.round(dz * inv * 6.0).toInt()
                if (isInsideAnyBox(outX, outZ, buildingBoxes)) continue
                val outFloorY = terrain.sampleFloorHeight(outX, outZ)
                if (outFloorY >= seaLevel && Math.abs(outFloorY - floorY) <= 4) {
                    bestDistSq = d2
                    bestX = px
                    bestZ = pz
                    bestY = floorY
                }
            }
            if (bestDistSq < 0.0) continue
            val angle = Math.atan2((bestZ - cz).toDouble(), (bestX - cx).toDouble())
            val sector = (Math.floor((angle + Math.PI) / (Math.PI * 2.0) * 8.0).toInt()) and 7
            if (bestDistSq > sectorBestDistSq[sector]) {
                sectorBestDistSq[sector] = bestDistSq
                sectorBest[sector] = intArrayOf(bestX, bestY, bestZ)
            }
        }
        return sectorBest.filterNotNull()
    }

    private fun packBuildingBoxes(boxes: List<BoundingBox>, limit: Int): IntArray {
        if (boxes.isEmpty()) return IntArray(0)
        val count = minOf(boxes.size, limit)
        val packed = IntArray(count * 4)
        for (i in 0 until count) {
            val b = boxes[i]
            packed[i * 4] = b.minX()
            packed[i * 4 + 1] = b.minZ()
            packed[i * 4 + 2] = b.maxX()
            packed[i * 4 + 3] = b.maxZ()
        }
        return packed
    }

    companion object {
        private val BIOME_PROBE_OFFSETS = arrayOf(
            intArrayOf(0, 0), intArrayOf(8, 8), intArrayOf(-8, 8), intArrayOf(8, -8), intArrayOf(-8, -8),
            intArrayOf(12, 0), intArrayOf(-12, 0), intArrayOf(0, 12), intArrayOf(0, -12)
        )

        fun isStreetOrTerminatorElement(element: StructurePoolElement): Boolean {
            val desc = element.toString().lowercase()
            return desc.contains("/streets/") || desc.contains("street") ||
                desc.contains("/roads/") || desc.contains("/paths/") ||
                desc.contains("/terminators/") || desc.contains("terminator")
        }

        fun isStreetElement(element: StructurePoolElement): Boolean {
            val desc = element.toString().lowercase()
            return desc.contains("/streets/") || desc.contains("street") ||
                desc.contains("/roads/") || desc.contains("/paths/")
        }

        private fun isInsideAnyBox(x: Int, z: Int, boxes: List<BoundingBox>): Boolean {
            for (b in boxes) {
                if (x >= b.minX() - 1 && x <= b.maxX() + 1 && z >= b.minZ() - 1 && z <= b.maxZ() + 1) return true
            }
            return false
        }

        private fun pack(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)
    }
}
