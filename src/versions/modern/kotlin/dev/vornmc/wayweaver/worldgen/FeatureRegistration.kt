package dev.vornmc.wayweaver.worldgen

import dev.vornmc.wayweaver.fabric.WayweaverFabric
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries

object FeatureRegistration {
    @JvmStatic
    fun register() {
        Registry.register(BuiltInRegistries.FEATURE_TYPE, WayweaverFabric.ROAD_FEATURE_ID, RoadFeature().codec())
    }
}
