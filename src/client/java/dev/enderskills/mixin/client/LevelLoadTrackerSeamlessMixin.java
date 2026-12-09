package dev.enderskills.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.util.Util;

import dev.enderskills.data.EsSettings;

/**
 * P5 phase 2: crossing an Ender portal into another dimension without waiting. Vanilla keeps the world frozen until the section under
 * your feet is drawn, then waits another half second, and only then tells the server you are in (the server holds you until then).
 * After a portal the chunks held for the far side are already handed to the world (RemoteWorldClient), so here the level counts as ready
 * as soon as the chunk you stand in is there, or after a short limit. The player's own tick already does nothing while its chunk is
 * missing, so nobody falls into a void meanwhile.
 */
@Mixin(LevelLoadTracker.class)
public abstract class LevelLoadTrackerSeamlessMixin {
	@Unique
	private long enderskills$seamlessAt;
	@Unique
	private LocalPlayer enderskills$player;
	@Unique
	private ClientLevel enderskills$level;

	@Inject(method = "startClientLoad", at = @At("HEAD"))
	private void enderskills$begin(LocalPlayer player, ClientLevel level, LevelRenderer renderer, CallbackInfo ci) {
		boolean seamless = EsSettings.get().seamlessDimensions && EsSettings.get().portalSeamless && player != null && player.isAlive()
				&& dev.enderskills.client.fx.OriginalFx.justAtPortal();
		enderskills$seamlessAt = seamless ? Util.getMillis() : 0L;
		enderskills$player = seamless ? player : null;
		enderskills$level = seamless ? level : null;
	}

	@Inject(method = "isLevelReady", at = @At("HEAD"), cancellable = true)
	private void enderskills$readyAtOnce(CallbackInfoReturnable<Boolean> cir) {
		if (enderskills$seamlessAt == 0L || enderskills$player == null || enderskills$level == null) {
			return;
		}
		long waited = Util.getMillis() - enderskills$seamlessAt;
		boolean chunk = enderskills$level.hasChunk(enderskills$player.chunkPosition().x, enderskills$player.chunkPosition().z);
		if (chunk || waited > 2500L) {
			dev.enderskills.EnderSkills.LOGGER.info("Ender Skills seamless crossing: ready after {} ms ({})", waited, chunk ? "the chunk under you was there" : "limit reached");
			enderskills$seamlessAt = 0L;
			enderskills$player = null;
			enderskills$level = null;
			cir.setReturnValue(true);
		}
	}
}
