package dev.vornmc.wayweaver.worldgen

import dev.vornmc.wayweaver.graph.Compass
import dev.vornmc.wayweaver.mixin.SignBlockEntityAccessor
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.world.level.WorldGenLevel
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LanternBlock
import net.minecraft.world.level.block.SignBlock
import net.minecraft.world.level.block.StandingSignBlock
import net.minecraft.world.level.block.entity.SignBlockEntity
import net.minecraft.world.level.block.entity.SignText
import net.minecraft.world.level.block.state.BlockState

object RoadDecorations {
    fun placeFenceWaypoint(level: WorldGenLevel, pos: BlockPos) {
        setIfWritable(level, pos, Blocks.OAK_FENCE.defaultBlockState())
        val above = pos.above()
        if (level.getBlockState(above).isAir) {
            setIfWritable(level, above, Blocks.TORCH.defaultBlockState())
        }
    }

    fun placeLamppost(level: WorldGenLevel, pos: BlockPos, armDir: Direction, wood: WoodAssets) {
        for (dy in 0..2) setIfWritable(level, pos.above(dy), wood.fence.defaultBlockState())
        val arm = pos.above(3).relative(armDir)
        if (arm.x shr 4 != pos.x shr 4 || arm.z shr 4 != pos.z shr 4) return
        setIfWritable(level, arm, wood.fence.defaultBlockState())
        val lanternPos = arm.below()
        if (level.getBlockState(lanternPos).isAir) {
            setIfWritable(level, lanternPos, Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true))
        }
    }

    fun placeWaterBuoy(level: WorldGenLevel, pos: BlockPos) {
        setIfWritable(level, pos, Blocks.OAK_FENCE.defaultBlockState())
        setIfWritable(level, pos.above(), Blocks.LANTERN.defaultBlockState())
    }

    fun placeBridgePier(
        level: WorldGenLevel, deckPos: BlockPos, artificial: Boolean, lantern: Boolean,
        wood: WoodAssets, materials: MaterialSet, floorY: Int
    ) {
        val fill = if (artificial) materials.filler else materials.edge
        var y = deckPos.y - 1
        val bottom = maxOf(level.minY + 2, floorY)
        while (y >= bottom) {
            val p = BlockPos(deckPos.x, y, deckPos.z)
            val existing = level.getBlockState(p)
            if (existing.isAir || existing.canBeReplaced() || !existing.fluidState.isEmpty) {
                setIfWritable(level, p, fill)
            } else {
                break
            }
            y--
        }
        if (lantern) {
            setIfWritable(level, deckPos.above(), Blocks.LANTERN.defaultBlockState())
        } else {
            setIfWritable(level, deckPos.above(), wood.fence.defaultBlockState())
        }
    }

    fun placeRailing(level: WorldGenLevel, pos: BlockPos, wood: WoodAssets) {
        if (level.getBlockState(pos).isAir) {
            setIfWritable(level, pos, wood.fence.defaultBlockState())
        }
    }

    fun placeDistanceSign(
        level: WorldGenLevel, pos: BlockPos, facing: Direction, lines: List<String>, wood: WoodAssets
    ) {
        val rotation = when (facing) {
            Direction.SOUTH -> 0
            Direction.WEST -> 4
            Direction.NORTH -> 8
            Direction.EAST -> 12
            else -> 0
        }
        val state = wood.sign.defaultBlockState()
            .setValue(StandingSignBlock.ROTATION, rotation)
        setIfWritable(level, pos, state)
        writeSign(level, pos, lines)
    }

    fun placeCrossroadSign(
        level: WorldGenLevel, pos: BlockPos, facing: Direction, lines: List<String>, wood: WoodAssets
    ) = placeDistanceSign(level, pos, facing, lines, wood)

    fun placeTunnelPortal(
        level: WorldGenLevel, pos: BlockPos, perpX: Int, perpZ: Int, halfSpan: Int,
        artificial: Boolean, wood: WoodAssets, materials: MaterialSet
    ) {
        val frame = if (artificial) materials.edge else materials.wood.fence.defaultBlockState()
        for (d in -halfSpan..halfSpan) {
            val x = pos.x + perpX * d
            val z = pos.z + perpZ * d
            for (h in 1..3) {
                val p = BlockPos(x, pos.y + h, z)
                if (h == 3 || kotlin.math.abs(d) == halfSpan) setIfWritable(level, p, frame)
            }
        }
        val lintel = BlockPos(pos.x, pos.y + 4, pos.z)
        setIfWritable(level, lintel, if (artificial) materials.stair else materials.slabBottom())
    }

    fun placeTunnelSupportArch(
        level: WorldGenLevel, pos: BlockPos, perpX: Int, perpZ: Int, halfSpan: Int,
        artificial: Boolean, wood: WoodAssets, materials: MaterialSet, lantern: Boolean
    ) {
        val frame = if (artificial) materials.edge else wood.fence.defaultBlockState()
        for (d in -halfSpan..halfSpan) {
            val x = pos.x + perpX * d
            val z = pos.z + perpZ * d
            setIfWritable(level, BlockPos(x, pos.y + 3, z), frame)
            if (kotlin.math.abs(d) == halfSpan) {
                setIfWritable(level, BlockPos(x, pos.y + 1, z), frame)
                setIfWritable(level, BlockPos(x, pos.y + 2, z), frame)
            }
        }
        if (lantern && level.getBlockState(BlockPos(pos.x, pos.y + 2, pos.z)).isAir) {
            setIfWritable(
                level, BlockPos(pos.x, pos.y + 2, pos.z),
                Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true)
            )
        }
    }

    fun placeCrossroadLamp(level: WorldGenLevel, pos: BlockPos, wood: WoodAssets) {
        for (dy in 0..2) setIfWritable(level, pos.above(dy), wood.fence.defaultBlockState())
        setIfWritable(level, pos.above(3), Blocks.LANTERN.defaultBlockState())
    }

    fun compassToDirection(compass: Int): Direction = when (compass) {
        Compass.NORTH -> Direction.NORTH
        Compass.SOUTH -> Direction.SOUTH
        Compass.EAST -> Direction.EAST
        else -> Direction.WEST
    }

    fun directionToCompass(direction: Direction): Int = when (direction) {
        Direction.NORTH -> Compass.NORTH
        Direction.SOUTH -> Compass.SOUTH
        Direction.EAST -> Compass.EAST
        else -> Compass.WEST
    }

    private fun writeSign(level: WorldGenLevel, pos: BlockPos, lines: List<String>) {
        val be = level.getBlockEntity(pos) as? SignBlockEntity ?: return
        val text = buildSignText(lines)
        val accessor = be as? SignBlockEntityAccessor ?: return
        accessor.`roads$setFrontTextDirect`(text)
        accessor.`roads$setBackTextDirect`(text)
    }

    private fun buildSignText(lines: List<String>): SignText {
        val messages = (0 until 4).map { Component.literal(lines.getOrElse(it) { "" }) }
        val dyeClass = Class.forName("net.minecraft.world.item.DyeColor")
        val black = dyeClass.getField("BLACK").get(null)
        val constructor = SignText::class.java.constructors.firstOrNull {
            it.parameterCount == 4 &&
                it.parameterTypes[0] == java.util.List::class.java &&
                it.parameterTypes[1] == java.util.List::class.java
        }
        if (constructor != null) {
            return constructor.newInstance(messages, messages, black, false) as SignText
        }
        var text = SignText::class.java.getDeclaredConstructor().newInstance() as SignText
        val setMessage = SignText::class.java.methods.firstOrNull {
            it.name == "setMessage" && it.parameterCount == 2
        }
        if (setMessage != null) {
            for (i in 0 until 4) {
                text = setMessage.invoke(text, i, messages[i]) as SignText
            }
        }
        return text
    }

    private fun setIfWritable(level: WorldGenLevel, pos: BlockPos, state: BlockState) {
        if (level.ensureCanWrite(pos)) level.setBlock(pos, state, 2)
    }
}
