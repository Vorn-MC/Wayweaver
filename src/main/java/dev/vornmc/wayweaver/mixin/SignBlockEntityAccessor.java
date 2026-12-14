package dev.vornmc.wayweaver.mixin;

import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SignBlockEntity.class)
public interface SignBlockEntityAccessor {
    @Accessor("frontText")
    void roads$setFrontTextDirect(SignText text);

    @Accessor("backText")
    void roads$setBackTextDirect(SignText text);
}
