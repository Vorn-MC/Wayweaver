package dev.vornmc.wayweaver.terrain

enum class BiomeKind {
    OCEAN,
    RIVER,
    MOUNTAIN,
    BADLANDS,
    DESERT,
    SNOWY,
    SWAMP,
    JUNGLE,
    SAVANNA,
    TAIGA,
    PALE_GARDEN,
    TEMPERATE
}

/**
 * Terrain access used by the pure planning code. Implementations may use the
 * live chunk generator (Minecraft) or a synthetic height map (tests).
 */
interface TerrainSampler {
    fun seaLevel(): Int
    fun minY(): Int
    fun maxY(): Int

    /** Floor height ignoring water, with the sea level applied as a minimum. */
    fun sampleSurfaceHeight(x: Int, z: Int): Int

    /** Floor height ignoring water and sea level. */
    fun sampleFloorHeight(x: Int, z: Int): Int

    /** Exact (non-quantised) floor height ignoring water and sea level. */
    fun sampleExactFloorHeight(x: Int, z: Int): Int

    /** Exact (non-quantised) floor height with the sea level applied. */
    fun sampleExactHeight(x: Int, z: Int): Int

    fun sampleBiomeKind(x: Int, y: Int, z: Int): BiomeKind

    fun isWaterAt(x: Int, z: Int): Boolean = sampleFloorHeight(x, z) < seaLevel()

    fun isOceanAt(x: Int, y: Int, z: Int): Boolean = sampleBiomeKind(x, y, z) == BiomeKind.OCEAN
    fun isRiverAt(x: Int, y: Int, z: Int): Boolean = sampleBiomeKind(x, y, z) == BiomeKind.RIVER
    fun isMountainOrBadlands(x: Int, y: Int, z: Int): Boolean {
        val kind = sampleBiomeKind(x, y, z)
        return kind == BiomeKind.MOUNTAIN || kind == BiomeKind.BADLANDS
    }
}
