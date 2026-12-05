package dev.enderskills.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerSeamlessMixin {
	/**
	 * Walking through an Ender portal into another dimension: no loading screen. The new world is already there and its chunks
	 * arrive around you (the server keeps the far end loaded while someone is near the portal). The game still waits for the
	 * chunks before letting you move, exactly as behind the screen.
	 */
	@WrapOperation(method = "startWaitingForNewLevel", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/Minecraft;setScreenAndShow(Lnet/minecraft/client/gui/screens/Screen;)V"), require = 0)
	private void enderskills$noLoadingScreen(Minecraft minecraft, Screen screen, Operation<Void> original) {
		if (dev.enderskills.data.EsSettings.get().seamlessDimensions && minecraft.player != null && minecraft.player.isAlive()
				&& dev.enderskills.client.fx.OriginalFx.justAtPortal()) {
			return;
		}
		original.call(minecraft, screen);
	}
}
