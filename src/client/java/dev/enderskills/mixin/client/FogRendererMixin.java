package dev.enderskills.mixin.client;

import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;

@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {
	/** The Fog ability closes the caster's view in (after the game worked out its own fog, just before it is uploaded). */
	@Inject(method = "setupFog", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/fog/environment/FogEnvironment;setupFog(Lnet/minecraft/client/renderer/fog/FogData;Lnet/minecraft/client/Camera;Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/client/DeltaTracker;)V", shift = At.Shift.AFTER),
			require = 0)
	private void enderskills$mist(Camera camera, int renderDistance, DeltaTracker delta, float darken, ClientLevel level,
			CallbackInfoReturnable<Vector4f> cir, @Local FogData data) {
		dev.enderskills.client.Mist.apply(data, camera.entity());
	}
}
