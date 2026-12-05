package dev.enderskills.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.renderer.GameRenderer;

@Mixin(GameRenderer.class)
public interface GameRendererAccessor {
	/** Copies the camera into what the world drawing reads (done again after the camera moved for a live portal). */
	@Invoker("extractCamera")
	void enderskills$extractCamera(float partial);
}
