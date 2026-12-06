package dev.enderskills.client;

import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import dev.enderskills.network.AimPayload;

/**
 * Where the crosshair really points. With the player's own view that is where the character looks, but cameras like Shoulder Surfing
 * put the camera beside the character: the crosshair is the camera's ray, and abilities must aim at what it shows. Every tick the
 * direction from the character's eye to the point the camera ray meets is worked out; when it differs from the character's look it is
 * sent to the server (and repeated now and then), and the server aims the abilities along it.
 */
public final class CrosshairAim {
	/** The crosshair direction from the eye (unit), or null while it is the same as the character's look. */
	private static Vec3 current;
	private static Vec3 sent;
	private static int clock;
	private static int lastSend;

	private CrosshairAim() {
	}

	/** Where the local player's crosshair points (for what is drawn), or the entity's own look. */
	public static Vec3 look(Entity e, float partial) {
		if (e == Minecraft.getInstance().player && current != null) {
			return current;
		}
		return e.getViewVector(partial);
	}

	public static void tick(Minecraft mc) {
		clock++;
		LocalPlayer p = mc.player;
		current = null;
		if (p == null || mc.level == null || mc.options.getCameraType() == CameraType.THIRD_PERSON_FRONT) {
			clear();
			return;
		}
		net.minecraft.client.Camera camera = mc.gameRenderer.getMainCamera();
		if (!camera.isInitialized()) {
			return;
		}
		if (mc.options.getCameraType() == CameraType.FIRST_PERSON && camera.position().distanceToSqr(p.getEyePosition()) < 0.01) {
			clear(); // first person, camera at the eye: the crosshair is the look itself (no ray of 256 blocks every tick for nothing)
			return;
		}
		Vec3 look = p.getViewVector(1.0F);
		var l = camera.leftVector();
		var u = camera.upVector();
		Vec3 fwd = new Vec3(l.x(), l.y(), l.z()).cross(new Vec3(u.x(), u.y(), u.z()));
		if (fwd.lengthSqr() < 1.0E-8) {
			clear();
			return;
		}
		fwd = fwd.normalize();
		if (fwd.dot(look) < 0) {
			fwd = fwd.scale(-1.0); // the camera looks the same way as the character, whatever the sign of the vectors
		}
		Vec3 from = camera.position();
		Vec3 eye = p.getEyePosition();
		double far = 256.0;
		BlockHitResult hit = mc.level.clip(new ClipContext(from, from.add(fwd.scale(far)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
		Vec3 target = hit.getType() == HitResult.Type.MISS ? from.add(fwd.scale(far)) : hit.getLocation();
		Vec3 aim = target.subtract(eye);
		if (aim.lengthSqr() < 1.0E-4 || aim.normalize().dot(fwd) < 0.2) {
			aim = from.add(fwd.scale(far)).subtract(eye); // the hit is behind the character: use the far point of the ray
		}
		aim = aim.normalize();
		if (aim.dot(look) > Math.cos(Math.toRadians(0.7))) {
			clear(); // the same as the character's look: nothing to send
			return;
		}
		current = aim;
		if (sent == null || sent.dot(aim) < Math.cos(Math.toRadians(0.25)) || clock - lastSend >= 8) {
			send(aim);
		}
	}

	private static void clear() {
		if (sent != null) {
			if (ClientPlayNetworking.canSend(AimPayload.TYPE)) {
				ClientPlayNetworking.send(new AimPayload(0F, 0F, 0F));
			}
			sent = null;
		}
	}

	private static void send(Vec3 aim) {
		if (!ClientPlayNetworking.canSend(AimPayload.TYPE)) {
			return;
		}
		ClientPlayNetworking.send(new AimPayload((float) aim.x, (float) aim.y, (float) aim.z));
		sent = aim;
		lastSend = clock;
	}

	public static void reset() {
		current = null;
		sent = null;
	}
}
