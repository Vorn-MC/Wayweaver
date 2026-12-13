package dev.vorn.roads.fabric;

import dev.vorn.roads.command.RoadCommands;
import dev.vorn.roads.config.RoadConfigStore;
import dev.vorn.roads.network.RoadNetworkManager;
import dev.vorn.roads.worldgen.RoadFeature;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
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
        RoadConfigStore.INSTANCE.load(FabricLoader.getInstance().getConfigDir().resolve("roads.json"));

        Registry.register(BuiltInRegistries.FEATURE, ROAD_FEATURE_ID, new RoadFeature());
        BiomeModifications.addFeature(
                BiomeSelectors.foundInOverworld(),
                GenerationStep.Decoration.FLUID_SPRINGS,
                ROAD_PLACED_KEY
        );

        ServerLevelEvents.LOAD.register((server, level) -> RoadNetworkManager.onLevelLoad(level));
        ServerLevelEvents.UNLOAD.register((server, level) -> RoadNetworkManager.onLevelUnload(level));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (server.overworld() != null) {
                RoadNetworkManager.onLevelLoad(server.overworld());
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            for (RoadNetworkManager manager : RoadNetworkManager.all()) {
                manager.save();
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> RoadNetworkManager.clearAll());
        ServerTickEvents.END_LEVEL_TICK.register(level -> {
            RoadNetworkManager manager = RoadNetworkManager.get(level);
            if (manager != null) manager.tick();
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                RoadCommands.INSTANCE.register(dispatcher)
        );
    }
}
