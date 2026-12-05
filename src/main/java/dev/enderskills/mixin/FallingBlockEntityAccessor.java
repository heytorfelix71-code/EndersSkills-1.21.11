package dev.enderskills.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Lets the client make its own (picture only) falling blocks for the Black Hole. */
@Mixin(FallingBlockEntity.class)
public interface FallingBlockEntityAccessor {
	@Accessor("blockState")
	void enderskills$setBlockState(BlockState state);
}
