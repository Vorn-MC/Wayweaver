package dev.vornmc.wayweaver.worldgen

import dev.vornmc.wayweaver.graph.RoadStyle
import net.minecraft.core.Holder
import net.minecraft.tags.BiomeTags
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.Biomes
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.SlabType
import net.minecraft.util.RandomSource

class WoodAssets(
    val planks: Block,
    val slab: Block,
    val stairs: Block,
    val fence: Block,
    val log: Block,
    val strippedLog: Block,
    val sign: Block
) {
    fun slabBottom(): BlockState = slab.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
}

class MaterialSet(
    val top: BlockState,
    val filler: BlockState,
    val edge: BlockState,
    val accent: BlockState,
    val slab: BlockState,
    val stair: BlockState,
    val wall: BlockState,
    val fence: BlockState,
    val wood: WoodAssets
) {
    fun slabBottom(): BlockState = slab.setValue(SlabBlock.TYPE, SlabType.BOTTOM)
    fun slabTop(): BlockState = slab.setValue(SlabBlock.TYPE, SlabType.TOP)
    fun stairsFacing(direction: net.minecraft.core.Direction): BlockState =
        stair.setValue(StairBlock.FACING, direction)
}

object WoodSelector {
    fun forBiome(biome: Holder<Biome>): WoodAssets {
        val key = biome.unwrapKey().orElse(null)
        return when {
            key == Biomes.CHERRY_GROVE -> WoodAssets(
                Blocks.CHERRY_PLANKS, Blocks.CHERRY_SLAB, Blocks.CHERRY_STAIRS, Blocks.CHERRY_FENCE,
                Blocks.CHERRY_LOG, Blocks.STRIPPED_CHERRY_LOG, Blocks.CHERRY_SIGN
            )
            key == Biomes.PALE_GARDEN -> WoodAssets(
                Blocks.PALE_OAK_PLANKS, Blocks.PALE_OAK_SLAB, Blocks.PALE_OAK_STAIRS, Blocks.PALE_OAK_FENCE,
                Blocks.PALE_OAK_LOG, Blocks.STRIPPED_PALE_OAK_LOG, Blocks.PALE_OAK_SIGN
            )
            key == Biomes.MANGROVE_SWAMP -> WoodAssets(
                Blocks.MANGROVE_PLANKS, Blocks.MANGROVE_SLAB, Blocks.MANGROVE_STAIRS, Blocks.MANGROVE_FENCE,
                Blocks.MANGROVE_LOG, Blocks.STRIPPED_MANGROVE_LOG, Blocks.MANGROVE_SIGN
            )
            biome.`is`(BiomeTags.IS_JUNGLE) -> WoodAssets(
                Blocks.JUNGLE_PLANKS, Blocks.JUNGLE_SLAB, Blocks.JUNGLE_STAIRS, Blocks.JUNGLE_FENCE,
                Blocks.JUNGLE_LOG, Blocks.STRIPPED_JUNGLE_LOG, Blocks.JUNGLE_SIGN
            )
            biome.`is`(BiomeTags.IS_TAIGA) -> WoodAssets(
                Blocks.SPRUCE_PLANKS, Blocks.SPRUCE_SLAB, Blocks.SPRUCE_STAIRS, Blocks.SPRUCE_FENCE,
                Blocks.SPRUCE_LOG, Blocks.STRIPPED_SPRUCE_LOG, Blocks.SPRUCE_SIGN
            )
            biome.`is`(BiomeTags.IS_SAVANNA) || biome.`is`(BiomeTags.IS_BADLANDS) -> WoodAssets(
                Blocks.ACACIA_PLANKS, Blocks.ACACIA_SLAB, Blocks.ACACIA_STAIRS, Blocks.ACACIA_FENCE,
                Blocks.ACACIA_LOG, Blocks.STRIPPED_ACACIA_LOG, Blocks.ACACIA_SIGN
            )
            biome.`is`(BiomeTags.IS_FOREST) -> WoodAssets(
                Blocks.BIRCH_PLANKS, Blocks.BIRCH_SLAB, Blocks.BIRCH_STAIRS, Blocks.BIRCH_FENCE,
                Blocks.BIRCH_LOG, Blocks.STRIPPED_BIRCH_LOG, Blocks.BIRCH_SIGN
            )
            else -> WoodAssets(
                Blocks.OAK_PLANKS, Blocks.OAK_SLAB, Blocks.OAK_STAIRS, Blocks.OAK_FENCE,
                Blocks.OAK_LOG, Blocks.STRIPPED_OAK_LOG, Blocks.OAK_SIGN
            )
        }
    }
}

object BiomeRoadPalette {
    fun forBiome(biome: Holder<Biome>, style: RoadStyle, random: RandomSource): MaterialSet {
        val wood = WoodSelector.forBiome(biome)
        val key = biome.unwrapKey().orElse(null)

        if (style == RoadStyle.ARTIFICIAL) {
            return when {
                key == Biomes.DESERT || key == Biomes.BEACH -> MaterialSet(
                    Blocks.SMOOTH_SANDSTONE.defaultBlockState(),
                    Blocks.SANDSTONE.defaultBlockState(),
                    Blocks.CUT_SANDSTONE.defaultBlockState(),
                    Blocks.CHISELED_SANDSTONE.defaultBlockState(),
                    Blocks.SMOOTH_SANDSTONE_SLAB.defaultBlockState(),
                    Blocks.SANDSTONE_STAIRS.defaultBlockState(),
                    Blocks.SANDSTONE_WALL.defaultBlockState(),
                    Blocks.ACACIA_FENCE.defaultBlockState(),
                    wood
                )
                biome.`is`(BiomeTags.IS_BADLANDS) -> MaterialSet(
                    Blocks.SMOOTH_RED_SANDSTONE.defaultBlockState(),
                    Blocks.RED_SANDSTONE.defaultBlockState(),
                    Blocks.CUT_RED_SANDSTONE.defaultBlockState(),
                    Blocks.CHISELED_RED_SANDSTONE.defaultBlockState(),
                    Blocks.SMOOTH_RED_SANDSTONE_SLAB.defaultBlockState(),
                    Blocks.RED_SANDSTONE_STAIRS.defaultBlockState(),
                    Blocks.RED_SANDSTONE_WALL.defaultBlockState(),
                    Blocks.ACACIA_FENCE.defaultBlockState(),
                    wood
                )
                key == Biomes.SNOWY_PLAINS || key == Biomes.ICE_SPIKES || biome.`is`(BiomeTags.IS_MOUNTAIN) -> MaterialSet(
                    Blocks.STONE_BRICKS.defaultBlockState(),
                    Blocks.STONE.defaultBlockState(),
                    Blocks.COBBLESTONE.defaultBlockState(),
                    Blocks.CRACKED_STONE_BRICKS.defaultBlockState(),
                    Blocks.STONE_BRICK_SLAB.defaultBlockState(),
                    Blocks.STONE_BRICK_STAIRS.defaultBlockState(),
                    Blocks.STONE_BRICK_WALL.defaultBlockState(),
                    Blocks.SPRUCE_FENCE.defaultBlockState(),
                    wood
                )
                biome.`is`(BiomeTags.IS_JUNGLE) || key == Biomes.SWAMP || key == Biomes.MANGROVE_SWAMP -> MaterialSet(
                    Blocks.MOSSY_STONE_BRICKS.defaultBlockState(),
                    Blocks.COBBLESTONE.defaultBlockState(),
                    Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                    Blocks.MOSS_BLOCK.defaultBlockState(),
                    Blocks.MOSSY_STONE_BRICK_SLAB.defaultBlockState(),
                    Blocks.MOSSY_STONE_BRICK_STAIRS.defaultBlockState(),
                    Blocks.MOSSY_COBBLESTONE_WALL.defaultBlockState(),
                    wood.fence.defaultBlockState(),
                    wood
                )
                else -> MaterialSet(
                    Blocks.STONE_BRICKS.defaultBlockState(),
                    Blocks.COBBLESTONE.defaultBlockState(),
                    Blocks.ANDESITE.defaultBlockState(),
                    Blocks.CRACKED_STONE_BRICKS.defaultBlockState(),
                    Blocks.STONE_BRICK_SLAB.defaultBlockState(),
                    Blocks.STONE_BRICK_STAIRS.defaultBlockState(),
                    Blocks.COBBLESTONE_WALL.defaultBlockState(),
                    wood.fence.defaultBlockState(),
                    wood
                )
            }
        }

        return when {
            key == Biomes.DESERT || key == Biomes.BEACH -> MaterialSet(
                Blocks.SAND.defaultBlockState(),
                Blocks.SANDSTONE.defaultBlockState(),
                Blocks.CUT_SANDSTONE.defaultBlockState(),
                Blocks.SMOOTH_SANDSTONE.defaultBlockState(),
                Blocks.SANDSTONE_SLAB.defaultBlockState(),
                Blocks.SANDSTONE_STAIRS.defaultBlockState(),
                Blocks.SANDSTONE_WALL.defaultBlockState(),
                Blocks.ACACIA_FENCE.defaultBlockState(),
                wood
            )
            biome.`is`(BiomeTags.IS_BADLANDS) -> MaterialSet(
                Blocks.RED_SAND.defaultBlockState(),
                Blocks.RED_SANDSTONE.defaultBlockState(),
                Blocks.CUT_RED_SANDSTONE.defaultBlockState(),
                Blocks.SMOOTH_RED_SANDSTONE.defaultBlockState(),
                Blocks.RED_SANDSTONE_SLAB.defaultBlockState(),
                Blocks.RED_SANDSTONE_STAIRS.defaultBlockState(),
                Blocks.RED_SANDSTONE_WALL.defaultBlockState(),
                Blocks.ACACIA_FENCE.defaultBlockState(),
                wood
            )
            key == Biomes.SNOWY_PLAINS || key == Biomes.ICE_SPIKES || key == Biomes.SNOWY_TAIGA -> MaterialSet(
                Blocks.SNOW_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.PACKED_ICE.defaultBlockState(),
                Blocks.STONE_BRICK_SLAB.defaultBlockState(),
                Blocks.STONE_BRICK_STAIRS.defaultBlockState(),
                Blocks.COBBLESTONE_WALL.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                wood
            )
            key == Biomes.SWAMP || key == Biomes.MANGROVE_SWAMP -> MaterialSet(
                Blocks.MUD.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                Blocks.MOSS_BLOCK.defaultBlockState(),
                Blocks.MUD_BRICK_SLAB.defaultBlockState(),
                Blocks.MUD_BRICK_STAIRS.defaultBlockState(),
                Blocks.MUD_BRICK_WALL.defaultBlockState(),
                wood.fence.defaultBlockState(),
                wood
            )
            biome.`is`(BiomeTags.IS_JUNGLE) -> MaterialSet(
                Blocks.DIRT_PATH.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                Blocks.MOSS_BLOCK.defaultBlockState(),
                Blocks.MUD_BRICK_SLAB.defaultBlockState(),
                Blocks.MUD_BRICK_STAIRS.defaultBlockState(),
                Blocks.MOSSY_COBBLESTONE_WALL.defaultBlockState(),
                wood.fence.defaultBlockState(),
                wood
            )
            biome.`is`(BiomeTags.IS_TAIGA) -> MaterialSet(
                Blocks.PODZOL.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                Blocks.COBBLESTONE_SLAB.defaultBlockState(),
                Blocks.COBBLESTONE_STAIRS.defaultBlockState(),
                Blocks.COBBLESTONE_WALL.defaultBlockState(),
                wood.fence.defaultBlockState(),
                wood
            )
            key == Biomes.PALE_GARDEN -> MaterialSet(
                Blocks.PALE_MOSS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                Blocks.COBBLESTONE_SLAB.defaultBlockState(),
                Blocks.COBBLESTONE_STAIRS.defaultBlockState(),
                Blocks.COBBLESTONE_WALL.defaultBlockState(),
                wood.fence.defaultBlockState(),
                wood
            )
            else -> MaterialSet(
                Blocks.DIRT_PATH.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.GRAVEL.defaultBlockState(),
                Blocks.COBBLESTONE_SLAB.defaultBlockState(),
                Blocks.COBBLESTONE_STAIRS.defaultBlockState(),
                Blocks.COBBLESTONE_WALL.defaultBlockState(),
                wood.fence.defaultBlockState(),
                wood
            )
        }
    }
}
