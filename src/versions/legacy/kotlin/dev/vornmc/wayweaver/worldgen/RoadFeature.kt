package dev.vornmc.wayweaver.worldgen

import net.minecraft.world.level.levelgen.feature.Feature
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration

class RoadFeature : Feature<NoneFeatureConfiguration>(NoneFeatureConfiguration.CODEC) {
    private val logic = RoadFeatureLogic()

    override fun place(context: FeaturePlaceContext<NoneFeatureConfiguration>): Boolean =
        logic.place(context.level(), context.origin())
}
