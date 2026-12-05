package dev.enderskills.mixin.client;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;

@Mixin(GameRenderer.class)
public abstract class GameRendererLiveMixin {
	/** Right before the world is drawn: the live portals draw it once more from behind the far portal. */
	@WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V"),
			require = 0)
	private void enderskills$livePortals(LevelRenderer levelRenderer, GraphicsResourceAllocator pool, DeltaTracker delta, boolean outline,
			Camera camera, Matrix4f rotation, Matrix4f projection, Matrix4f cull, GpuBufferSlice fog, Vector4f fogColor, boolean sky,
			Operation<Void> original) {
		dev.enderskills.client.fx.PortalHud.capture(camera.position(), rotation, projection);
		dev.enderskills.client.fx.LivePortals.beforeLevel((GameRenderer) (Object) this, levelRenderer, pool, delta, camera, projection, cull, fog,
				fogColor, sky);
		original.call(levelRenderer, pool, delta, outline, camera, rotation, projection, cull, fog, fogColor, sky);
	}
}
