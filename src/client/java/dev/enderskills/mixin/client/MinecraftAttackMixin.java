package dev.enderskills.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.Minecraft;

/**
 * Hitting and mining through a portal: while you aim at a portal (closer than anything of this side), the attack button acts on the
 * other side (see PortalReachClient) instead of on what is behind the portal here.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftAttackMixin {
	@Inject(method = "startAttack", at = @At("HEAD"), cancellable = true, require = 0)
	private void enderskills$attackThroughPortal(CallbackInfoReturnable<Boolean> cir) {
		if (dev.enderskills.client.PortalReachClient.act((Minecraft) (Object) this, true)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true, require = 0)
	private void enderskills$mineThroughPortal(boolean leftClick, CallbackInfo ci) {
		if (leftClick && dev.enderskills.client.PortalReachClient.act((Minecraft) (Object) this, false)) {
			ci.cancel();
		}
	}
}
