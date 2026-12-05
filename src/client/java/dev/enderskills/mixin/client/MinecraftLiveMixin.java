package dev.enderskills.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.pipeline.RenderTarget;

import net.minecraft.client.Minecraft;

@Mixin(Minecraft.class)
public abstract class MinecraftLiveMixin {
	/** While the world is drawn for a live portal, everything that draws "on the screen" draws into the portal's picture. */
	@ModifyReturnValue(method = "getMainRenderTarget", at = @At("RETURN"), require = 0)
	private RenderTarget enderskills$livePortal(RenderTarget original) {
		RenderTarget portal = dev.enderskills.client.fx.LivePortals.capturing();
		return portal != null ? portal : original;
	}
}
