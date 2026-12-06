package dev.enderskills.client;

import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import dev.enderskills.data.EsSettings;
import dev.enderskills.network.WindowPayloads;

/**
 * The client side of hitting and mining through portals: when the attack button is pressed (or held) while you aim at a portal that is
 * closer than whatever you aim at on this side, it tells the server which portal; the server decides what is hit on the other side.
 */
public final class PortalReachClient {
	private static final double[] AIM = new double[2];

	private PortalReachClient() {
	}

	/** True when this attack was sent through a portal (the vanilla attack is then skipped). */
	public static boolean act(Minecraft mc, boolean start) {
		if (mc.player == null || mc.level == null || mc.screen != null || mc.player.isSpectator() || !EsSettings.get().portalActThrough
				|| !ClientPlayNetworking.canSend(WindowPayloads.Reach.TYPE)) {
			return false;
		}
		if (start && mc.player.isUsingItem()) {
			return false;
		}
		Vec3 eye = mc.player.getEyePosition();
		Vec3 dir = mc.player.getViewVector(1F);
		double max = Math.max(mc.player.blockInteractionRange(), mc.player.entityInteractionRange());
		if (!dev.enderskills.client.fx.LivePortals.aimed(eye, dir, max, AIM)) {
			return false;
		}
		HitResult here = mc.hitResult;
		if (here != null && here.getType() != HitResult.Type.MISS && here.getLocation().distanceTo(eye) < AIM[1]) {
			return false; // something of this side is closer than the portal
		}
		if (mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock(); // a block behind the portal being mined here: stop that
		}
		ClientPlayNetworking.send(new WindowPayloads.Reach((int) AIM[0], start));
		if (start) {
			mc.player.swing(InteractionHand.MAIN_HAND);
		}
		return true;
	}
}
