package dev.enderskills.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;

/**
 * Remote worlds (step P4): a remote world tells its own renderer about changed blocks. If that renderer has to be dropped after an
 * error, the world is pointed back at the game's normal renderer first.
 */
@Mixin(ClientLevel.class)
public interface ClientLevelAccessor {
	@Mutable
	@Accessor("levelRenderer")
	void enderskills$setLevelRenderer(LevelRenderer renderer);
}
