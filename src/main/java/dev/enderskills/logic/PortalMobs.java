package dev.enderskills.logic;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.data.EsSettings;

/**
 * Mobs that see you through a portal. Once a second, for each open portal with a player standing near it, the hostile mobs around its
 * far end that can see that far end (nothing solid in between) and are not busy with a target walk to it and come through; endermen
 * teleport straight into it now and then. While this happens the far end keeps running (mobs there move) like a vanilla Nether portal
 * keeps its far side running. A mob that comes out of a portal goes for the nearest player there.
 */
public final class PortalMobs {
	private static final double LOOK = 16.0;
	private static final int MAX_PER_PORTAL = 4;

	private PortalMobs() {
	}

	static void tick(MinecraftServer server, int now) {
		EsSettings cfg = EsSettings.get();
		if (!cfg.portalMobsSee || now % 20 != 0) {
			return;
		}
		for (Zones.Zone z : Zones.linked()) {
			ServerLevel here = z.level();
			Vec3 c = z.center();
			Player seen = here.getNearestPlayer(c.x, c.y, c.z, LOOK, EntitySelector.NO_CREATIVE_OR_SPECTATOR);
			if (seen == null) {
				continue;
			}
			ServerLevel far = z.exitLevel() != null ? z.exitLevel() : here;
			if (far != here && !cfg.portalMobsCross) {
				continue; // they could not come through anyway
			}
			Zones.Zone other = Zones.zoneAt(far, z.exit());
			Vec3 door = other != null ? other.center() : z.exit();
			if (!far.hasChunkAt(BlockPos.containing(door))) {
				continue;
			}
			// the far end runs (its mobs move) while someone stands near, like the far side of a vanilla Nether portal
			far.getChunkSource().addTicketWithRadius(TicketType.PORTAL, new ChunkPos(BlockPos.containing(door)), 3);
			Vec3 eyeOfDoor = door.add(0, 1.0, 0);
			int sent = 0;
			for (Mob m : far.getEntitiesOfClass(Mob.class, new AABB(door, door).inflate(LOOK, 8.0, LOOK),
					x -> x.isAlive() && x.getTarget() == null && x.canUsePortal(false) && (x instanceof Enemy || x instanceof AbstractPiglin))) {
				if (sent >= MAX_PER_PORTAL) {
					break;
				}
				if (far.clip(new ClipContext(m.getEyePosition(), eyeOfDoor, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, m))
						.getType() != HitResult.Type.MISS) {
					continue; // it cannot see the portal
				}
				sent++;
				if (m instanceof EnderMan ender) {
					if (m.distanceToSqr(door) > 9.0 && far.getRandom().nextInt(3) == 0) {
						ender.randomTeleport(door.x, door.y, door.z, true); // straight into the portal
					}
					continue;
				}
				m.getNavigation().moveTo(door.x, door.y, door.z, 1.1);
			}
		}
	}

	/** Something just came out of a portal: a hostile mob goes for the nearest player there. */
	static void arrived(Entity e, ServerLevel level) {
		if (!EsSettings.get().portalMobsSee || !(e instanceof Mob m) || !(m instanceof Enemy || m instanceof AbstractPiglin)) {
			return;
		}
		Player p = level.getNearestPlayer(m.getX(), m.getY(), m.getZ(), LOOK, EntitySelector.NO_CREATIVE_OR_SPECTATOR);
		if (p != null && m.getTarget() == null) {
			m.setTarget(p);
		}
	}
}
