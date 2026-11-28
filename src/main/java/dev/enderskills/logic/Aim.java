package dev.enderskills.logic;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * The direction abilities aim along. Normally the player's own look; but with a camera that is not the player's view (Shoulder Surfing
 * and similar mods) the crosshair is somewhere else, and the client sends where it really points. That direction is used while it is
 * fresh (the client repeats it a few times a second while it differs).
 */
public final class Aim {
	private record Entry(Vec3 dir, int tick) {
	}

	private static final Map<UUID, Entry> OVERRIDE = new HashMap<>();

	private Aim() {
	}

	/** From the client. */
	public static void set(ServerPlayer p, float x, float y, float z) {
		if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
			return;
		}
		Vec3 v = new Vec3(x, y, z);
		if (v.lengthSqr() < 0.25) {
			OVERRIDE.remove(p.getUUID()); // zero: the crosshair is where the character looks
			return;
		}
		OVERRIDE.put(p.getUUID(), new Entry(v.normalize(), p.level().getServer().getTickCount()));
	}

	/** Where this entity aims: the crosshair for a player who sent one, else its look. */
	public static Vec3 look(Entity e) {
		if (e instanceof ServerPlayer p) {
			Entry en = OVERRIDE.get(p.getUUID());
			if (en != null && p.level().getServer().getTickCount() - en.tick() <= 30) {
				return en.dir();
			}
		}
		return e.getViewVector(1.0F);
	}

	public static void forget(ServerPlayer p) {
		OVERRIDE.remove(p.getUUID());
	}
}
