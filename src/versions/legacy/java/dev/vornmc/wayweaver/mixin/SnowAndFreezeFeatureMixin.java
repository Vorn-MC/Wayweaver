package dev.vornmc.wayweaver.mixin;

import dev.vornmc.wayweaver.network.RoadNetworkManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SnowAndFreezeFeature.class)
public abstract class SnowAndFreezeFeatureMixin {
    @Inject(method = "place", at = @At("RETURN"))
    private void roads$clearSnowOnRoads(
            FeaturePlaceContext<NoneFeatureConfiguration> context,
            CallbackInfoReturnable<Boolean> cir
    ) {
        WorldGenLevel level = context.level();
        ServerLevel serverLevel;
        try {
            serverLevel = level.getLevel();
        } catch (Throwable ignored) {
            return;
        }
        if (serverLevel == null || serverLevel.dimension() != Level.OVERWORLD) return;
        RoadNetworkManager manager = RoadNetworkManager.get(serverLevel);
        if (manager == null) return;
        ChunkPos chunkPos = new ChunkPos(context.origin().getX() >> 4, context.origin().getZ() >> 4);
        manager.clearSnowInChunk(level, chunkPos);
    }
}
