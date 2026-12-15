package dev.vornmc.wayweaver.worldgen

import com.mojang.serialization.MapCodec
import net.minecraft.core.BlockPos
import net.minecraft.util.RandomSource
import net.minecraft.world.level.WorldGenLevel
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.levelgen.feature.Feature

class RoadFeature : Feature {
    private val logic = RoadFeatureLogic()

    override fun codec(): MapCodec<out Feature> = MapCodec.unit(this)

    override fun place(
        level: WorldGenLevel,
        chunkGenerator: ChunkGenerator,
        random: RandomSource,
        origin: BlockPos
    ): Boolean = logic.place(level, origin)
}
