package dev.enderskills.logic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Portals placed in the world: a Portal sends to its exit, an Unstable Portal to a random spot nearby. */
public final class Zones {
	/**
	 * @param radius       reach of the portal (0 = only a visual marker, like a portal exit)
	 * @param exit         where a Portal sends you (null for unstable portals and markers)
	 * @param displacement how far an Unstable Portal throws you
	 */
	public record Zone(ServerLevel level, Vec3 center, double radius, int until, Vec3 exit, double displacement,
			ServerLevel exitLevel, java.util.function.Consumer<net.minecraft.server.level.ServerPlayer> onUse, float yaw, int orient) {
		/** How the portal sits: standing on a wall / on the ground, lying on a floor, or lying under a ceiling. */
		public static final int WALL = 0;
		public static final int FLOOR = 1;
		public static final int CEILING = 2;
		/** Standing on a wall: flush against it, turned away from it (only its front side is open). */
		public static final int MOUNT = 3;

		public Zone(ServerLevel level, Vec3 center, double radius, int until, Vec3 exit, double displacement) {
			this(level, center, radius, until, exit, displacement, null, null, 0F, WALL);
		}

		public Zone(ServerLevel level, Vec3 center, double radius, int until, Vec3 exit, double displacement, ServerLevel exitLevel,
				java.util.function.Consumer<net.minecraft.server.level.ServerPlayer> onUse) {
			this(level, center, radius, until, exit, displacement, exitLevel, onUse, 0F, WALL);
		}

		/** The same portal turned to face this way (yaw like a player's: 0 = south). */
		public Zone withYaw(float newYaw) {
			return new Zone(level, center, radius, until, exit, displacement, exitLevel, onUse, newYaw, orient);
		}

		public Zone withOrient(int newOrient) {
			return new Zone(level, center, radius, until, exit, displacement, exitLevel, onUse, yaw, newOrient);
		}

		/** Lying flat (on a floor or under a ceiling). */
		public boolean horizontal() {
			return orient == FLOOR || orient == CEILING;
		}

		/** The way the portal faces: up for a floor portal, down for a ceiling one, horizontal for a standing one. */
		public Vec3 normal() {
			return orient == FLOOR ? new Vec3(0, 1, 0) : orient == CEILING ? new Vec3(0, -1, 0) : Vec3.directionFromRotation(0, yaw);
		}

		/** Standing portals (on the ground or on a wall) have one face: they are entered only from the side they face (normal()). */
		public boolean oneSided() {
			return orient == MOUNT || (!horizontal() && dev.enderskills.data.EsSettings.get().portalFrontOnly);
		}

		/** The horizontal way it is turned (where things come out toward). */
		public Vec3 facing() {
			return Vec3.directionFromRotation(0, yaw);
		}
	}

	/** Half width of the visible oval of a portal with this ring size (the client draws the same). */
	public static double ovalRx(double r) {
		return Math.max(0.6, r);
	}

	/** Half height of the visible oval. */
	public static double ovalRy(double r) {
		return Math.max(1.1, Math.min(r, 2.2));
	}

	/** The middle of the visible oval of a portal standing at c (or lying, for a flat one) facing n. The client draws it there. */
	public static Vec3 ovalMiddle(Vec3 c, Vec3 n, boolean flat, double r) {
		return flat ? c.add(0, n.y >= 0 ? 0.1 : -0.1, 0) : c.add(0, ovalRy(Math.max(0.5, r)) + 0.02, 0);
	}

	/**
	 * How far along a look (eye, unit direction dir) it meets the visible oval of a portal, or -1 when it does not. The server and the
	 * client use this same test (hitting through portals).
	 */
	public static double ovalHit(Vec3 c, Vec3 n, boolean flat, double r, Vec3 eye, Vec3 dir) {
		double size = Math.max(0.5, r);
		double rx = ovalRx(size);
		double ry = ovalRy(size);
		Vec3 mid = ovalMiddle(c, n, flat, r);
		double den = dir.dot(n);
		if (Math.abs(den) < 1.0E-4) {
			return -1;
		}
		double t = mid.subtract(eye).dot(n) / den;
		if (t <= 0) {
			return -1;
		}
		Vec3 h = eye.add(dir.scale(t)).subtract(mid);
		if (flat) {
			double rr = Math.max(rx, ry);
			return h.x * h.x + h.z * h.z <= rr * rr ? t : -1;
		}
		double lateral = h.x * -n.z + h.z * n.x;
		return lateral * lateral / (rx * rx) + h.y * h.y / (ry * ry) <= 1.0 ? t : -1;
	}

	/** The open portals of the Portal ability (they have a far end): a copy, safe to go through while portals open and close. */
	static List<Zone> linked() {
		List<Zone> out = new ArrayList<>();
		for (Zone z : ZONES) {
			if (z.exit() != null && z.radius() > 0) {
				out.add(z);
			}
		}
		return out;
	}

	/** The nearest open portal of the Portal ability within reach of this player that leads to another dimension, or null. */
	/**
	 * The nearest portal whose far end the player's game does not have: one to another dimension, or one of this dimension whose far end
	 * is beyond the player's view distance and within sameDimMax blocks (0 = only other dimensions).
	 */
	static Zone nearestOtherDimension(ServerPlayer p, double reach, int sameDimMax, double slack) {
		Zone best = null;
		double bestD = reach * reach;
		int view = Math.min(p.requestedViewDistance(), p.level().getServer().getPlayerList().getViewDistance());
		double seen = Math.max(1, view - 2) * 16.0 - slack;
		for (Zone z : ZONES) {
			if (z.level() != p.level() || z.exit() == null || z.radius() <= 0 || z.horizontal()) {
				continue;
			}
			if (z.exitLevel() == null || z.exitLevel() == z.level()) {
				double far = Math.max(Math.abs(z.exit().x - p.getX()), Math.abs(z.exit().z - p.getZ()));
				if (sameDimMax <= 0 || far <= seen || z.exit().distanceTo(z.center()) > sameDimMax) {
					continue; // the player's game has that place already (or it is too far to be sent)
				}
			}
			double d = z.center().distanceToSqr(p.position());
			if (d < bestD) {
				bestD = d;
				best = z;
			}
		}
		return best;
	}

	/** The portal standing at this spot (its partner's end), or null. */
	public static Zone zoneAt(ServerLevel level, Vec3 spot) {
		return at(level, spot);
	}

	private static Zone at(ServerLevel level, Vec3 spot) {
		for (Zone z : ZONES) {
			if (z.level() == level && z.center().distanceToSqr(spot) < 0.25) {
				return z;
			}
		}
		return null;
	}

	private static boolean viewDirty = true;
	private static final Map<Integer, Zone> VIEWS = new HashMap<>();
	/** The open portals; every change marks the view index as old. */
	private static final List<Zone> ZONES = new ArrayList<>() {
		@Override
		public boolean add(Zone z) {
			viewDirty = true;
			return super.add(z);
		}

		@Override
		public boolean remove(Object o) {
			viewDirty = true;
			return super.remove(o);
		}

		@Override
				public boolean removeIf(java.util.function.Predicate<? super Zone> filter) {
			boolean changed = super.removeIf(filter);
			viewDirty |= changed;
			return changed;
		}

		@Override
		public void clear() {
			viewDirty = true;
			super.clear();
		}
	};
	/** Entities that just went through a portal (no ping-pong). */
	private static final Map<UUID, Integer> RECENT = new HashMap<>();

	private Zones() {
	}

	/** Unstable portals and the ways back they open (not the pairs of the Portal ability). */
	public static List<Zone> unstableZones() {
		List<Zone> out = new ArrayList<>();
		for (Zone z : ZONES) {
			if ((z.exit() == null && z.radius() > 0) || z.onUse() != null) {
				out.add(z);
			}
		}
		return out;
	}

	public static int idOf(Zone z) {
		return -2 - (System.identityHashCode(z) & 0x3FFFFFFF);
	}

	/** Closes one of them by the id the portal menu got. */
	public static boolean closeUnstable(int id) {
		for (Zone z : unstableZones()) {
			if (idOf(z) == id) {
				ZONES.remove(z);
				flash(z.level(), z.center());
				return true;
			}
		}
		return false;
	}

	public static void closeAllUnstable() {
		for (Zone z : unstableZones()) {
			ZONES.remove(z);
			flash(z.level(), z.center());
		}
	}

	/** The portal whose view id (what the clients know it by) is this, or null. */
	public static Zone byView(int view) {
		if (viewDirty) {
			VIEWS.clear();
			for (Zone z : ZONES) {
				VIEWS.put(System.identityHashCode(z), z);
			}
			viewDirty = false;
		}
		return VIEWS.get(view);
	}

	public static void remove(Zone zone) {
		ZONES.remove(zone);
	}

	public static void add(Zone zone) {
		ZONES.add(zone);
	}

	/** Server stopping. */
	static void clear() {
		ZONES.clear();
		RECENT.clear();
		INSIDE.clear();
	}

	/** Entities that are standing inside a portal right now (they go through only when they step in). */
	private static final java.util.Set<UUID> INSIDE = new java.util.HashSet<>();
	/**
	 * Which side of each standing portal everything near it was on last tick (key: portal and entity). A player's previous position is
	 * already updated when portals run, so it cannot tell where they came from: this can. Entries older than a second are dropped.
	 */
	private static final Map<Long, double[]> SIDES = new HashMap<>();
	/** How many projectile crossings were written to the log this session (a few, to find out what happens). */
	private static int SHOT_LOGS;
	/**
	 * Projectiles going round and round between portals (two portals facing each other): the speed they had when they first went
	 * through, when they last went through, and whether they floated already. From the second crossing on they fly straight and level at
	 * that speed (no gravity, no slowing down), so they keep going through until they hit someone (or something); 3 s after their last
	 * crossing (the portals closed, or it flew off) they fall normally again.
	 */
	private record Loop(net.minecraft.world.entity.Entity e, double speed, int last, boolean floated) {
	}

	private static final Map<UUID, Loop> LOOPS = new HashMap<>();

	/** Moves a player, to another dimension when needed. */
	/** No portal takes this one again until that server tick (after an unstable trip: 2 s). */
	static void rest(UUID id, int until) {
		RECENT.merge(id, until, Math::max);
	}

	static void sendPlayer(ServerPlayer p, ServerLevel level, Vec3 at) {
		sendPlayer(p, level, at, p.getYRot());
	}

	/** Moves a player and turns them to this yaw (coming out of a portal facing out of it). */
	static void sendPlayer(ServerPlayer p, ServerLevel level, Vec3 at, float yaw) {
		if (p.level() == level && yaw == p.getYRot()) {
			p.teleportTo(at.x, at.y, at.z);
		} else {
			p.teleportTo(level, at.x, at.y, at.z, java.util.Set.of(), yaw, p.getXRot(), true);
		}
	}

	/** Turns a vector around the vertical by an angle in degrees, the way a yaw turns. */
	static Vec3 turn(Vec3 v, double degrees) {
		double r = Math.toRadians(degrees);
		double c = Math.cos(r);
		double s = Math.sin(r);
		return new Vec3(v.x * c - v.z * s, v.y, v.x * s + v.z * c);
	}

	/**
	 * How much going through two standing portals turns you: walking into one you come out of the other facing out of it (the same turn
	 * the live view of the portal shows). Two portals facing each other do not turn you at all.
	 */
	static float turnThrough(Zone a, Zone b, LivingEntity e) {
		return turnThrough(a, b, e.position());
	}

	/** The same, for something coming from the point from (the side of portal a it enters by). */
	static float turnThrough(Zone a, Zone b, Vec3 from) {
		Vec3 na = a.normal();
		Vec3 c = a.center();
		double side = a.oneSided() ? 1.0 : ((from.x - c.x) * na.x + (from.z - c.z) * na.z >= 0 ? 1.0 : -1.0);
		double out = b.oneSided() ? 1.0 : side;
		double k = -side * out;
		return net.minecraft.util.Mth.wrapDegrees((float) (b.yaw() + (k < 0 ? 180.0 : 0.0) - a.yaw()));
	}

	/** The turn for something that may come in by either side of portal a (a projectile): it always comes out of b's front when b is one-sided. */
	static float turnEitherSide(Zone a, Zone b, Vec3 from) {
		Vec3 na = a.normal();
		Vec3 c = a.center();
		double side = a.orient() == Zone.MOUNT ? 1.0 : ((from.x - c.x) * na.x + (from.z - c.z) * na.z >= 0 ? 1.0 : -1.0);
		double out = b.oneSided() ? 1.0 : side;
		double k = -side * out;
		return net.minecraft.util.Mth.wrapDegrees((float) (b.yaw() + (k < 0 ? 180.0 : 0.0) - a.yaw()));
	}

	/** Tells the players around where this portal leads, so their game can show the other side live. */
	private static void sendLink(Zone z, double size) {
		ServerLevel target = z.exitLevel() != null ? z.exitLevel() : z.level();
		Zone other = at(target, z.exit());
		Vec3 c = z.center();
		Vec3 b = other != null ? other.center() : z.exit();
		int flags = (target == z.level() ? 1 : 0) | (z.oneSided() ? 2 : 0) | (z.horizontal() ? 4 : 0)
				| (other != null && other.oneSided() ? 8 : 0) | (other != null && other.horizontal() ? 16 : 0) | (other != null ? 32 : 0);
		dev.enderskills.network.EsNetwork.PortalLink link = new dev.enderskills.network.EsNetwork.PortalLink(System.identityHashCode(z), flags,
				java.util.List.of(c.x, c.y, c.z, (double) z.yaw(), b.x, b.y, b.z, other != null ? (double) other.yaw() : 0.0, size));
		for (ServerPlayer p : z.level().players()) {
			if (p.distanceToSqr(c) < 160 * 160 && net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(p, dev.enderskills.network.EsNetwork.PortalLink.TYPE)) {
				net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(p, link);
			}
		}
	}

	/** Bright burst so a new portal shows up at once. */
	public static void flash(ServerLevel level, Vec3 c) {
		level.sendParticles(ParticleTypes.REVERSE_PORTAL, c.x, c.y + 1.0, c.z, Vfx.n(60), 0.4, 0.8, 0.4, 0.15);
		level.sendParticles(ParticleTypes.END_ROD, c.x, c.y + 1.0, c.z, Vfx.n(20), 0.3, 0.7, 0.3, 0.05);
	}

	static void tick(int now) {
		if (!LOOPS.isEmpty() && now % 10 == 0) {
			LOOPS.values().removeIf(l -> {
				if (l.e().isRemoved()) {
					return true;
				}
				if (now - l.last() > 60) {
					l.e().setNoGravity(l.floated()); // out of the loop: it falls as it did before
					return true;
				}
				return false;
			});
		}
		if (ZONES.isEmpty()) {
			INSIDE.clear();
			return;
		}
		ZONES.removeIf(z -> z.until() <= now);
		if (now % 100 == 0) {
			UnstableTravel.forgetClosed(unstableZones());
		}
		RECENT.values().removeIf(t -> t <= now);
		if (now % 20 == 0) {
			SIDES.values().removeIf(v -> now - v[1] > 20);
		}
		java.util.Set<UUID> insideNow = new java.util.HashSet<>();
		for (Zone z : List.copyOf(ZONES)) {
			Vfx.skill = z.exit() != null ? "portal" : "unstable_portal";
			if (z.level().getNearestPlayer(z.center().x, z.center().y, z.center().z, 160.0, false) == null) {
				continue; // standby: nobody near, so no particles, collisions or chunk work; it wakes up when someone comes close
			}
			if (z.exit() == null && z.radius() > 0 && dev.enderskills.data.EsSettings.get().unstableFar && dev.enderskills.data.EsSettings.get().unstablePreload
					&& z.level().getNearestPlayer(z.center().x, z.center().y, z.center().z, 64.0, false) != null) { // only when someone is close: no far chunks for nothing
				UnstableTravel.prepare(z.level().getServer(), z, now);
			}
			Vec3 c = z.center();
			dev.enderskills.data.EsSettings es = dev.enderskills.data.EsSettings.get();
			// the visible oval: an Unstable Portal's size grows with the level, so it is capped
			double ring = z.exit() == null ? Math.min(z.radius(), Math.max(0.5, es.unstableMaxRadius)) : z.radius();
			double r = Math.max(0.5, ring);
			double rx = ovalRx(r);
			double ry = ovalRy(r);
			boolean flat = z.horizontal();
			double flatR = Math.max(rx, ry); // a flat portal is a round disc
			double cy = flat ? (z.orient() == Zone.FLOOR ? 0.1 : -0.1) : ry + 0.02; // the middle of the oval above (below) the surface it sits on
			Vec3 n = z.normal();
			if (now % 10 == 0 && z.radius() > 0) {
				// the client draws a solid oval at this spot, facing this way: the "to" carries the facing (center + normal)
				Fx.send(z.level(), z.exit() != null ? "portal_view" : "unstable_view", Fx.ZONE, System.identityHashCode(z), -1, c, c.add(n), r, 22);
				if (z.exit() != null) {
					sendLink(z, r);
				}
			}
			// standby of a far exit: it is not kept loaded just because someone is around (that loaded a far-away place again and again,
			// every few seconds); only when someone is right at the portal, about to go through. Arriving never needs it: when the exit
			// is not loaded yet the crossing waits a tick for it (safeArrival)
			if (z.exit() != null && now % 60 == 0 && z.radius() > 0
					&& z.level().getNearestPlayer(c.x, c.y, c.z, 8.0, false) != null) {
				// the far end is loaded while someone is near, so arriving never waits and never drops you in the void: only the exit's chunk and
				// its 8 neighbors (the landing search looks up to 8 blocks away). Before, 7x7 chunks were kept running, which in another
				// dimension meant generating and ticking a whole area there for nothing
				ServerLevel far = z.exitLevel() != null ? z.exitLevel() : z.level();
				net.minecraft.world.level.ChunkPos exitChunk = new net.minecraft.world.level.ChunkPos(net.minecraft.core.BlockPos.containing(z.exit()));
				far.getChunkSource().addTicketAndLoadWithRadius(dev.enderskills.logic.ChunkTickets.PRELOAD, exitChunk, 1);
			}
			double portalDensity = Math.max(0.0, Math.min(1.0, es.portalParticleDensity)) * Quality.particles();
			int particleEvery = portalDensity <= 0.0 ? 0 : (int) Math.round(4.0 / portalDensity);
			if (particleEvery > 0 && now % particleEvery == 0) { // few particles: they cost frames
				z.level().sendParticles(z.exit() == null && z.radius() > 0 ? ParticleTypes.REVERSE_PORTAL : ParticleTypes.PORTAL,
						c.x, c.y + cy, c.z, Vfx.n(2), (flat ? flatR : rx) / 2, flat ? 0.1 : 0.7, (flat ? flatR : rx) / 2, 0.2);
				// the white sparks orbiting the oval are drawn by the clients (OriginalFx.portalSolid), so they really turn around it
			}
			if (z.radius() <= 0) {
				continue;
			}
			dev.enderskills.data.EsSettings cfg = dev.enderskills.data.EsSettings.get();
			// the oval is a thin slab: you go through when you step into it, from either side
			double share = Math.max(0.1, Math.min(1.0, z.exit() != null ? cfg.portalReach : cfg.unstableReach));
			double reach = Math.max(0.3, (flat ? flatR : ring) * share);
			double tx = -n.z;
			double tz = n.x;
			final boolean flatF = flat;
			final int orient = z.orient();
			for (LivingEntity e : z.level().getEntitiesOfClass(LivingEntity.class,
					new AABB(c.x - reach - 3, c.y - 3.0, c.z - reach - 3, c.x + reach + 3, c.y + (flat ? 3.0 : 2.5), c.z + reach + 3),
					x -> {
						if (!x.isAlive() || x.isSpectator()) {
							return false;
						}
						if (cfg.portalVehicles && !flatF && x.getVehicle() instanceof net.minecraft.world.entity.vehicle.VehicleEntity) {
							return false; // riding a minecart or a boat: it crosses with its vehicle (below)
						}
						if (flatF) {
							// lying flat: you go through by stepping on it (floor) or by reaching it with your head (ceiling)
							double dy = orient == Zone.FLOOR ? x.getY() - c.y : (x.getY() + x.getBbHeight()) - c.y;
							double dxz = Math.hypot(x.getX() - c.x, x.getZ() - c.z);
							return dxz <= reach && dy > -0.6 && dy < 0.6;
						}
						if (x.getY() < c.y - 0.5 || x.getY() > c.y + 2.0) {
							return false;
						}
						double sideNow = (x.getX() - c.x) * n.x + (x.getZ() - c.z) * n.z;
						long key = ((long) System.identityHashCode(z) << 32) | (x.getId() & 0xFFFFFFFFL);
						double[] last = SIDES.put(key, new double[] {sideNow, now});
						double before = last != null && now - last[1] <= 2 ? last[0] : (x.xo - c.x) * n.x + (x.zo - c.z) * n.z;
						// only by the front: crossed its plane coming from the front since last tick (a fast mover skips the slab), or touching
						// its front face while moving toward it. Someone who came round from behind and is now on the front side, walking
						// away, is never taken (before, being in front inside the slab was enough, so walking through from behind still sent you)
						if (!z.oneSided()) { // both sides open (option off): inside the slab, or went from one side to the other
							return (Math.abs(sideNow) < 0.4 + x.getBbWidth() * 0.5 || (sideNow * before < 0 && Math.abs(before) < 4.0))
									&& Math.abs((x.getX() - c.x) * tx + (x.getZ() - c.z) * tz) <= reach;
						}
						boolean crossed = before >= 0 && sideNow < 0 && before < 4.0;
						boolean touching = sideNow >= 0 && sideNow < 0.4 + x.getBbWidth() * 0.5 && before > sideNow + 1.0E-3;
						boolean through = crossed || touching;
						return through && Math.abs((x.getX() - c.x) * tx + (x.getZ() - c.z) * tz) <= reach;
					})) {
				UUID id = e.getUUID();
				insideNow.add(id);
				if (INSIDE.contains(id) || RECENT.containsKey(id) || UnstableTravel.busy(id)) {
					continue; // already standing in a portal: no ping-pong
				}
				if (z.exit() == null && cfg.unstableFar && e instanceof ServerPlayer thrown) {
					RECENT.put(id, now + 40);
					flash(z.level(), c);
					UnstableTravel.start(thrown, z); // far away: a random place (or dimension), with a way back (not for the caster's enemies)
					continue;
				}
				if (z.exit() == null && cfg.unstableFar && cfg.unstableMobsFar && !(e instanceof net.minecraft.world.entity.player.Player)
						&& e.canUsePortal(false) && !e.isPassenger() && !e.isVehicle() && !UnstableTravel.ownedByCaster(e, z)
						&& UnstableTravel.throwMob(e, z)) {
					// a mob (never a boss, never the caster's own pet) is thrown far too, at once and with no way back
					RECENT.put(id, now + 40);
					flash(z.level(), c);
					continue;
				}
				ServerLevel target = z.exitLevel() != null ? z.exitLevel() : z.level();
				if (target != z.level() && !(e instanceof ServerPlayer) && !(cfg.portalMobsCross && e.canUsePortal(false))) {
					continue; // to another dimension: players, and mobs when the option is on (never bosses)
				}
				Vec3 to;
				float turned = 0F;
				if (z.exit() != null) {
					Zone other = at(target, z.exit());
					Vec3 spot = exitSpot(z, other, e, cfg);
					if (other != null && !z.horizontal() && !other.horizontal()) {
						// two standing portals: you come out facing out of the far one, as far to the side as you went in (like a window)
						turned = turnThrough(z, other, e);
						Vec3 nb = other.normal();
						Vec3 off = turn(e.position().subtract(c), turned);
						double lateral = off.x * -nb.z + off.z * nb.x;
						lateral = Math.max(-ovalRx(r) * 0.8, Math.min(ovalRx(r) * 0.8, lateral));
						spot = spot.add(-nb.z * lateral, 0, nb.x * lateral);
					}
					to = safeArrival(target, e, spot);
					if (to == null) {
						insideNow.remove(id); // the far end is still loading: try again next tick
						continue;
					}
				} else {
					to = randomSpot(z, e);
					if (to == null) {
						continue;
					}
					to = safeArrival(target, e, to);
					if (to == null) {
						insideNow.remove(id);
						continue;
					}
				}
				// coming out next to an Unstable Portal (the way back leads to one): 2 s before any portal takes you again, or the
				// unstable one threw you off at once
				Zone landedBy = z.exit() != null ? at(target, z.exit()) : null;
				RECENT.put(id, now + (landedBy != null && landedBy.exit() == null ? 40 : 6));
				Vec3 motion = turned != 0F ? turn(e.getDeltaMovement(), turned) : e.getDeltaMovement();
				if (e instanceof ServerPlayer traveller) {
					sendPlayer(traveller, target, to, turned != 0F ? traveller.getYRot() + turned : traveller.getYRot());
				} else if (target != z.level()) {
					net.minecraft.world.entity.Entity moved = e.teleport(new net.minecraft.world.level.portal.TeleportTransition(target, to, motion,
							e.getYRot() + turned, e.getXRot(), net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
					if (moved != null) {
						moved.resetFallDistance();
						PortalMobs.arrived(moved, target);
					}
				} else {
					e.teleportTo(to.x, to.y, to.z);
					PortalMobs.arrived(e, target);
				}
				e.setDeltaMovement(motion);
				e.resetFallDistance();
				flash(target, to);
				dev.enderskills.registry.ModEffects.play(target, to, "portal_active");
				if (z.onUse() != null && e instanceof ServerPlayer used) {
					z.onUse().accept(used);
				}
			}
			if (cfg.portalProjectiles && z.exit() != null && !flat) {
				crossers(z, now, c, n, rx, ry, insideNow, net.minecraft.world.entity.projectile.Projectile.class,
						x -> !(x instanceof net.minecraft.world.entity.projectile.FishingHook), false);
			}
			if (cfg.portalVehicles && z.exit() != null && !flat) {
				crossers(z, now, c, n, rx, ry, insideNow, net.minecraft.world.entity.vehicle.VehicleEntity.class, x -> true, true);
			}
		}
		INSIDE.clear();
		INSIDE.addAll(insideNow);
		INSIDE.addAll(RECENT.keySet());
	}

	/**
	 * Projectiles (arrows, tridents, snowballs, fireballs, pearls...) and vehicles (minecarts, boats, with whoever rides them) that go
	 * through a standing portal come out of the far one (also standing), at the same spot of the oval and with the same speed, turned the
	 * way a player would be. A fast one moves several blocks a tick, so the test is whether its path since the last tick crossed the oval,
	 * not where it is now. Fishing hooks stay (their line would snap).
	 */
	private static <T extends net.minecraft.world.entity.Entity> void crossers(Zone z, int now, Vec3 c, Vec3 n, double rx, double ry,
			java.util.Set<UUID> insideNow, Class<T> type, java.util.function.Predicate<T> which, boolean vehicle) {
		ServerLevel target = z.exitLevel() != null ? z.exitLevel() : z.level();
		Zone other = at(target, z.exit());
		if (other == null || other.horizontal()) {
			return;
		}
		double midY = c.y + ry + 0.02;
		double tx = -n.z;
		double tz = n.x;
		AABB box = new AABB(c.x - rx - 6, c.y - 6, c.z - rx - 6, c.x + rx + 6, midY + ry + 6, c.z + rx + 6);
		for (T p : z.level().getEntitiesOfClass(type, box, x -> x.isAlive() && !x.isPassenger() && which.test(x))) {
			UUID id = p.getUUID();
			if (RECENT.containsKey(id)) {
				insideNow.add(id);
				continue;
			}
			Vec3 from = new Vec3(p.xo, p.yo, p.zo);
			Vec3 to = p.position();
			double before = (from.x - c.x) * n.x + (from.z - c.z) * n.z;
			double after = (to.x - c.x) * n.x + (to.z - c.z) * n.z;
			if (before == 0 || before * after > 0) {
				continue; // did not cross the portal's plane this tick
			}
			// vehicles enter a one-sided portal only by its front, like people. Arrows, tridents and the like by either side (a portal is
			// also a shield: the enemy's arrows hit the back of the portal you face); only one on a wall is closed from behind (the wall)
			if (before < 0 && (z.orient() == Zone.MOUNT || (vehicle && z.oneSided()))) {
				continue;
			}
			Vec3 hit = from.add(to.subtract(from).scale(before / (before - after)));
			if (vehicle) {
				hit = hit.add(0, p.getBbHeight() * 0.5, 0); // a vehicle goes through by its middle (its bottom is on the ground)
			}
			double lat = (hit.x - c.x) * tx + (hit.z - c.z) * tz;
			double up = hit.y - midY;
			boolean inOval = (lat * lat) / (rx * rx) + (up * up) / (ry * ry) <= 1.0;
			boolean farLoaded = target.hasChunkAt(net.minecraft.core.BlockPos.containing(other.center()));
			if (!vehicle && SHOT_LOGS < 40) { // evidence for "arrows only cross by one side": what each one that reached the plane did
				SHOT_LOGS++;
				dev.enderskills.EnderSkills.LOGGER.info("portal shot: {} from the {} (front faces {}), {}", p.getType().toShortString(),
						before > 0 ? "FRONT" : "BACK", net.minecraft.core.Direction.getApproximateNearest(n.x, 0, n.z).getName(),
						!inOval ? String.format(java.util.Locale.ROOT, "missed the oval (side %.2f, height %.2f of %.2f x %.2f)", lat, up, rx, ry)
								: !farLoaded ? "far end not loaded" : "sent through");
			}
			if (!inOval) {
				continue; // went past the oval, not through it
			}
			if (!farLoaded) {
				continue; // the far end is not loaded: it goes on its way here
			}
			float turned = vehicle ? turnThrough(z, other, from) : turnEitherSide(z, other, from);
			Vec3 motion = turn(p.getDeltaMovement(), turned);
			Loop was = vehicle ? null : LOOPS.get(id);
			// went through a portal a moment ago and now through one again: two portals facing each other. It goes round at the speed it
			// first had, straight and level, until it hits someone
			boolean looping = was != null && now - was.last() <= 100 && dev.enderskills.data.EsSettings.get().portalProjectileLoop;
			double speed = was != null ? was.speed() : p.getDeltaMovement().length();
			if (looping) {
				Vec3 level = new Vec3(motion.x, 0, motion.z);
				if (level.lengthSqr() > 1.0E-6) {
					motion = level.normalize().scale(speed);
				}
			}
			// the same spot of the far oval (its size may differ: kept inside it), a little out of it along the flight
			double orx = ovalRx(Math.max(0.5, other.radius()));
			double ory = ovalRy(Math.max(0.5, other.radius()));
			Vec3 nb = other.normal();
			Vec3 off = turn(new Vec3(hit.x - c.x, 0, hit.z - c.z), turned);
			double lb = Math.max(-orx * 0.9, Math.min(orx * 0.9, off.x * -nb.z + off.z * nb.x));
			double ub = Math.max(-ory * 0.9, Math.min(ory * 0.9, up));
			Vec3 oc = other.center();
			Vec3 dir = motion.lengthSqr() > 1.0E-6 ? motion.normalize() : nb;
			Vec3 flatDir = new Vec3(dir.x, 0, dir.z).lengthSqr() > 1.0E-6 ? new Vec3(dir.x, 0, dir.z).normalize() : nb;
			Vec3 out = vehicle
					// on the ground in front of the far portal, out of the oval by its own half width (never back into it)
					? new Vec3(oc.x - nb.z * lb, oc.y + 0.05, oc.z + nb.x * lb).add(flatDir.scale(p.getBbWidth() * 0.5 + 0.6))
					: new Vec3(oc.x - nb.z * lb, oc.y + ory + 0.02 + ub, oc.z + nb.x * lb).add(dir.scale(0.6));
			RECENT.put(id, now + (vehicle ? 10 : 4));
			insideNow.add(id);
			for (net.minecraft.world.entity.Entity rider : p.getIndirectPassengers()) {
				RECENT.put(rider.getUUID(), now + 10); // whoever rides it is not sent again by the portal on their own
				insideNow.add(rider.getUUID());
			}
			float yaw = p.getYRot() + turned;
			if (target != z.level() || vehicle) {
				// (a vehicle always this way: the game brings its passengers along, also to another dimension)
				net.minecraft.world.entity.Entity moved = p.teleport(new net.minecraft.world.level.portal.TeleportTransition(target, out, motion, yaw,
						p.getXRot(), net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
				if (moved != null) {
					RECENT.put(moved.getUUID(), now + 4);
					moved.setDeltaMovement(motion);
					moved.hurtMarked = true; // tell the clients the new speed
					if (!vehicle) {
						loop(moved, id, was, looping, speed, now);
					}
				}
			} else {
				p.teleportTo(out.x, out.y, out.z);
				p.setYRot(yaw);
				p.yRotO = yaw;
				p.setDeltaMovement(motion);
				p.hurtMarked = true;
				if (!vehicle) {
					loop(p, id, was, looping, speed, now);
				}
			}
		}
	}

	/** Remembers a projectile that went through (for the loop between two facing portals); from its second crossing on it floats. */
	private static void loop(net.minecraft.world.entity.Entity e, UUID before, Loop was, boolean looping, double speed, int now) {
		boolean floated = was != null ? was.floated() : e.isNoGravity();
		if (looping) {
			e.setNoGravity(true);
		}
		LOOPS.remove(before);
		LOOPS.put(e.getUUID(), new Loop(e, speed, now, floated));
	}

	/**
	 * Where something comes out of the far portal. A standing portal: a little in front of it (or behind, the side you came from).
	 * A portal on a floor: 3 to 4 blocks away to the side it is turned to, so what comes out never falls back in. A portal under a
	 * ceiling: hanging just below it, 1 to 2 blocks away, and brought down onto the ground from there.
	 */
	private static Vec3 exitSpot(Zone entrance, Zone other, LivingEntity e, dev.enderskills.data.EsSettings cfg) {
		Vec3 base = entrance.exit();
		if (other == null || !other.horizontal()) {
			// out of the far portal's front (a one-sided portal has only one face); with both sides open, on the side you went in by
			double side = 1.0;
			if (!entrance.horizontal() && !entrance.oneSided() && (other == null || !other.oneSided())) {
				Vec3 n = entrance.normal();
				Vec3 c = entrance.center();
				side = ((e.getX() - c.x) * n.x + (e.getZ() - c.z) * n.z) >= 0 ? 1.0 : -1.0;
			}
			Vec3 on = other != null ? other.normal() : entrance.facing();
			double out = other != null && other.orient() == Zone.MOUNT ? 1.1 : 0.9;
			return base.add(on.x * out * side, 0, on.z * out * side);
		}
		Vec3 dir = other.facing();
		if (other.orient() == Zone.FLOOR) {
			double d = Math.max(1.0, cfg.portalFloorExit);
			return base.add(dir.x * d, 0.1, dir.z * d);
		}
		double d = Math.max(0.5, cfg.portalCeilingExit);
		return base.add(dir.x * d, -e.getBbHeight() - 0.05, dir.z * d);
	}

	private static boolean hazard(ServerLevel level, net.minecraft.core.BlockPos feet) {
		for (net.minecraft.core.BlockPos q : new net.minecraft.core.BlockPos[] {feet, feet.above(), feet.below()}) {
			net.minecraft.world.level.block.state.BlockState st = level.getBlockState(q);
			if (level.getFluidState(q).is(net.minecraft.tags.FluidTags.LAVA) || st.is(net.minecraft.tags.BlockTags.FIRE)
					|| st.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK) || st.is(net.minecraft.world.level.block.Blocks.CACTUS)
					|| st.is(net.minecraft.world.level.block.Blocks.SWEET_BERRY_BUSH) || st.is(net.minecraft.world.level.block.Blocks.WITHER_ROSE)) {
				return true;
			}
		}
		return false;
	}

	private static boolean standable(ServerLevel level, LivingEntity e, Vec3 at) {
		AABB box = e.getBoundingBox().move(at.subtract(e.position()));
		return level.noCollision(e, box) && !hazard(level, net.minecraft.core.BlockPos.containing(at))
				&& (!level.noCollision(e, box.move(0, -0.25, 0)) || level.containsAnyLiquid(box.move(0, -0.25, 0)));
	}

	/**
	 * Where you really stand after a portal: never inside blocks, never in the air (you are brought down to the ground or to the top
	 * of the water, so a portal made in the sky does not drop you down a mountain or into the ocean), never on lava, fire, magma or
	 * cactus (the closest safe column within 8 blocks is used). With no ground at all (the void) you get a slow fall instead.
	 * Only reads chunks that are loaded; the portals keep the far end loaded while someone stands near.
	 */
	static Vec3 safeArrival(ServerLevel level, LivingEntity e, Vec3 at) {
		if (!level.hasChunkAt(net.minecraft.core.BlockPos.containing(at))) {
			// not loaded yet: ask for it without waiting (a synchronous load here froze the server while c2me was generating a
			// new dimension); the caller waits a tick and tries again
			level.getChunkSource().addTicketAndLoadWithRadius(dev.enderskills.logic.ChunkTickets.PRELOAD,
					new net.minecraft.world.level.ChunkPos(net.minecraft.core.BlockPos.containing(at)), 1);
			return null;
		}
		AABB base = e.getBoundingBox().move(at.subtract(e.position()));
		double y = at.y;
		boolean free = level.noCollision(e, base);
		// inside blocks (a tree, its leaves, a wall): first to the side at the same height, then a little up (never up and onto a
		// canopy: that put people on top of trees); from there it falls down to the ground below
		for (int r = 1; r <= 3 && !free; r++) {
			for (int dx = -r; dx <= r && !free; dx++) {
				for (int dz = -r; dz <= r && !free; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
						continue;
					}
					AABB side = base.move(dx, 0, dz);
					if (level.noCollision(e, side)) {
						free = true;
						base = side;
						at = at.add(dx, 0, dz);
					}
				}
			}
		}
		for (int up = 1; up <= 2 && !free; up++) {
			if (level.noCollision(e, base.move(0, up, 0))) {
				free = true;
				y = at.y + up;
			}
		}
		if (free) {
			for (int i = 0; i < 400 && y > level.getMinY(); i++) { // down onto the ground (or the water surface)
				AABB box = base.move(0, y - at.y, 0);
				if (!level.noCollision(e, box.move(0, -0.25, 0)) || level.containsAnyLiquid(box.move(0, -0.25, 0))) {
					Vec3 spot = new Vec3(at.x, y, at.z);
					if (!hazard(level, net.minecraft.core.BlockPos.containing(spot))) {
						return spot;
					}
					break;
				}
				y -= 0.5;
			}
			if (y <= level.getMinY()) {
				e.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.SLOW_FALLING, 200, 0, false, false));
				return at; // the void: nowhere to land
			}
		}
		for (int r = 1; r <= 8; r++) { // a hazard here: the closest safe column
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
						continue;
					}
					int bx = (int) Math.floor(at.x) + dx;
					int bz = (int) Math.floor(at.z) + dz;
					if (!level.hasChunkAt(new net.minecraft.core.BlockPos(bx, 0, bz))) {
						continue;
					}
					int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
					Vec3 spot = new Vec3(bx + 0.5, top, bz + 0.5);
					if (standable(level, e, spot)) {
						return spot;
					}
				}
			}
		}
		return at;
	}

	private static Vec3 randomSpot(Zone z, LivingEntity e) {
		var random = z.level().getRandom();
		for (int i = 0; i < 12; i++) {
			double angle = random.nextDouble() * Math.PI * 2;
			double dist = z.displacement() * (0.5 + random.nextDouble() * 0.5);
			for (int up = 0; up <= 4; up++) {
				Vec3 spot = new Vec3(z.center().x + Math.cos(angle) * dist, e.getY() + up, z.center().z + Math.sin(angle) * dist);
				if (z.level().noCollision(e, e.getBoundingBox().move(spot.subtract(e.position())))) {
					return spot;
				}
			}
		}
		return null;
	}
}
