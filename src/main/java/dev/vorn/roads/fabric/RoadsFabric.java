package dev.vorn.roads.fabric;

import dev.vorn.roads.worldgen.RoadFeature;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

public final class RoadsFabric implements ModInitializer {
    public static final Identifier ROAD_FEATURE_ID = Identifier.fromNamespaceAndPath("roads", "road_feature");
    public static final ResourceKey<PlacedFeature> ROAD_PLACED_KEY = ResourceKey.create(
            Registries.PLACED_FEATURE,
            Identifier.fromNamespaceAndPath("roads", "road_feature_placed")
    );

    @Override
    public void onInitialize() {
        Registry.register(BuiltInRegistries.FEATURE, ROAD_FEATURE_ID, new RoadFeature());
        BiomeModifications.addFeature(
                BiomeSelectors.foundInOverworld(),
                GenerationStep.Decoration.FLUID_SPRINGS,
                ROAD_PLACED_KEY
        );
    }
}
