package dev.enderskills.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

import dev.enderskills.logic.AbilityManager;
import dev.enderskills.logic.DefenseAbilities;

@Mixin(Mob.class)
public abstract class MobMixin {
	/** Charm, Power Drain and Fog: some mobs can't pick certain targets (the old target stays until the abilities clear it). */
	@Inject(method = "setTarget", at = @At("HEAD"), cancellable = true, require = 0)
	private void enderskills$noTarget(LivingEntity target, CallbackInfo ci) {
		if (target != null) {
			Mob self = (Mob) (Object) this;
			if (DefenseAbilities.blocksTarget(self, target) || AbilityManager.fogHides(self, target)) {
				ci.cancel();
			}
		}
	}
}
