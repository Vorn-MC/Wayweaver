package dev.vornmc.wayweaver.worldgen

import dev.vornmc.wayweaver.graph.RoadStyle

object RoadPlacement {
    fun roadTopY(style: RoadStyle, plannedSurfaceY: Int, localGroundY: Int): Int =
        (if (style == RoadStyle.NATURAL) localGroundY else plannedSurfaceY) - 1
}
