package dev.enderskills.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;

/**
 * Remote worlds: the connection's world is swapped for the remote one for the moment a remote chunk is handled, so the game's own chunk
 * and light code fills the remote world exactly as it fills the normal one (the idea of Immersive Portals' packet redirection).
 */
@Mixin(ClientPacketListener.class)
public interface ClientPacketListenerAccessor {
	@Accessor("level")
	ClientLevel enderskills$level();

	@Accessor("level")
	void enderskills$setLevel(ClientLevel level);
}
