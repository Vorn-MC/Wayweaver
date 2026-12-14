package dev.vornmc.wayweaver.terrain

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import net.minecraft.core.Holder
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.BiomeTags
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.Biomes
import net.minecraft.world.level.levelgen.Heightmap

/**
 * Terrain sampler backed by the live chunk generator. A 4x4 floor cache keeps
 * A* and structure scanning from re-evaluating the same noise columns.
 */
class MinecraftTerrainSampler(private val level: ServerLevel) : TerrainSampler {
    private val generator = level.chunkSource.generator
    private val biomeSource = generator.biomeSource
    private val randomState = level.chunkSource.randomState()
    private val seaLevel = generator.seaLevel
    private val minY = generator.minY
    private val maxY = level.minY + level.height

    private val floorStripes = Array(64) {
        Long2IntOpenHashMap(256).also { it.defaultReturnValue(Int.MIN_VALUE) }
    }
    private val floorLocks = Array(64) { Any() }

    override fun seaLevel(): Int = seaLevel
    override fun minY(): Int = minY
    override fun maxY(): Int = maxY

    override fun sampleFloorHeight(x: Int, z: Int): Int {
        val qx = x shr 2
        val qz = z shr 2
        val key = pack(qx, qz)
        val stripe = stripe(key, 63)
        synchronized(floorLocks[stripe]) {
            val cached = floorStripes[stripe].get(key)
            if (cached != Int.MIN_VALUE) return cached
        }
        val sx = (qx shl 2) + 2
        val sz = (qz shl 2) + 2
        val y = generator.getBaseHeight(sx, sz, Heightmap.Types.OCEAN_FLOOR_WG, level, randomState)
        synchronized(floorLocks[stripe]) {
            val map = floorStripes[stripe]
            if (map.size >= 8192) map.clear()
            map.put(key, y)
        }
        return y
    }

    override fun sampleSurfaceHeight(x: Int, z: Int): Int = maxOf(sampleFloorHeight(x, z), seaLevel)

    override fun sampleExactFloorHeight(x: Int, z: Int): Int =
        generator.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, randomState)

    override fun sampleExactHeight(x: Int, z: Int): Int = maxOf(sampleExactFloorHeight(x, z), seaLevel)

    fun biomeHolder(x: Int, y: Int, z: Int): Holder<Biome> {
        val qx = x shr 2
        val qy = y shr 2
        val qz = z shr 2
        return biomeSource.getNoiseBiome(qx, qy, qz, randomState.sampler())
    }

    override fun sampleBiomeKind(x: Int, y: Int, z: Int): BiomeKind = classify(biomeHolder(x, y, z))

    private fun classify(biome: Holder<Biome>): BiomeKind {
        val key = biome.unwrapKey().orElse(null)
        if (key == Biomes.DESERT) return BiomeKind.DESERT
        if (key == Biomes.PALE_GARDEN) return BiomeKind.PALE_GARDEN
        if (key == Biomes.SWAMP || key == Biomes.MANGROVE_SWAMP) return BiomeKind.SWAMP
        if (biome.`is`(BiomeTags.IS_OCEAN) || biome.`is`(BiomeTags.IS_DEEP_OCEAN)) return BiomeKind.OCEAN
        if (biome.`is`(BiomeTags.IS_RIVER)) return BiomeKind.RIVER
        if (biome.`is`(BiomeTags.IS_BADLANDS)) return BiomeKind.BADLANDS
        if (biome.`is`(BiomeTags.IS_JUNGLE)) return BiomeKind.JUNGLE
        if (biome.`is`(BiomeTags.IS_SAVANNA)) return BiomeKind.SAVANNA
        if (biome.`is`(BiomeTags.IS_TAIGA)) return BiomeKind.TAIGA
        if (biome.`is`(BiomeTags.IS_MOUNTAIN)) return BiomeKind.MOUNTAIN
        if (key == Biomes.SNOWY_PLAINS || key == Biomes.ICE_SPIKES || key == Biomes.GROVE ||
            key == Biomes.SNOWY_SLOPES || key == Biomes.FROZEN_PEAKS || key == Biomes.JAGGED_PEAKS
        ) return BiomeKind.SNOWY
        return BiomeKind.TEMPERATE
    }

    private fun stripe(key: Long, mask: Int): Int {
        var mixed = key xor (key ushr 32)
        mixed = mixed xor (mixed ushr 16)
        return (mixed.toInt() and mask)
    }

    private fun pack(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)

    fun clear() {
        for (i in floorStripes.indices) {
            synchronized(floorLocks[i]) { floorStripes[i].clear() }
        }
    }
}
