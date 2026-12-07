package dev.enderskills.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.entity.projectile.Projectile;

/**
 * Lets a projectile sent back at its shooter by a portal hit them: the game keeps a fresh shot from hitting whoever fired it until it
 * has flown clear of them ("left the owner"); one that came out of a portal next to its shooter has long left them.
 */
@Mixin(Projectile.class)
public interface ProjectileAccessor {
	@Accessor("leftOwner")
	void enderskills$setLeftOwner(boolean left);

	@Accessor("leftOwnerChecked")
	void enderskills$setLeftOwnerChecked(boolean checked);
}
