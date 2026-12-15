package dev.vornmc.wayweaver.mixin;

import dev.vornmc.wayweaver.network.RoadNetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(TreeFeature.class)
public abstract class TreeFeatureMixin {
    @Inject(method = "place", at = @At("HEAD"), cancellable = true)
    private void roads$preventTreeInRoadCorridor(
            WorldGenLevel level,
            ChunkGenerator generator,
            RandomSource random,
            BlockPos origin,
            CallbackInfoReturnable<Boolean> cir
    ) {
        ServerLevel serverLevel;
        try {
            serverLevel = level.getLevel();
        } catch (Throwable ignored) {
            return;
        }
        if (serverLevel == null || serverLevel.dimension() != Level.OVERWORLD) return;
        RoadNetworkManager manager = RoadNetworkManager.get(serverLevel);
        if (manager == null) return;
        if (manager.shouldPreventTree(origin.getX(), origin.getY(), origin.getZ())) {
            cir.setReturnValue(false);
        }
    }
}
