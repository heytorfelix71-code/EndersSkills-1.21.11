package dev.enderskills.logic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.data.EsSettings;

/**
 * The Unstable Portal throws players ridiculously far: to a random place, sometimes to another dimension. The destination
 * chunk is requested in the background (so the server never freezes), a safe spot is found there, and when it is far from the
 * portal a portal back is opened where you land: going through it dissipates it and the original portal stays.
 */
public final class UnstableTravel {
	/** One far place that is being loaded. */
	private static final class Cand {
		final ServerLevel level;
		final double x;
		final double z;
		final int cx;
		final int cz;

		Cand(ServerLevel level, double x, double z) {
			this.level = level;
			this.x = x;
			this.z = z;
			this.cx = (int) Math.floor(x) >> 4;
			this.cz = (int) Math.floor(z) >> 4;
		}
	}

	/**
	 * Several far places are requested at the same time (the chunks generate in parallel) and the first one that is ready and safe
	 * is used, so one slow chunk, an ocean or a void does not make you wait for another full generation.
	 */
	private static final class Job {
		final Zones.Zone origin;
		final List<Cand> cands = new ArrayList<>();
		/** The place used (set when it was found). */
		Cand chosen;
		int waited;
		int tries;
		/** A portal back where you land (not for the caster's enemies). */
		boolean wayBack = true;

		Job(Zones.Zone origin) {
			this.origin = origin;
		}
	}

	private static final Map<UUID, Job> JOBS = new HashMap<>();
	/** Length of a portal that stays open until you come back (12 hours of ticks). */
	public static final int PIN = 20 * 3600 * 12;

	private UnstableTravel() {
	}

	/** Destinations picked ahead for the open unstable portals, so the way there is already loaded when someone steps in. */
	private static final Map<Zones.Zone, Job> PREP = new java.util.IdentityHashMap<>();

	/** Who opened each unstable portal (identity: a portal is one object for its whole life). */
	private static final Map<Zones.Zone, UUID> OWNERS = new java.util.IdentityHashMap<>();

	public static void owner(Zones.Zone zone, UUID caster) {
		OWNERS.put(zone, caster);
	}

	/** A tamed animal of the portal's caster: it is not thrown far (it only hops, as before). */
	static boolean ownedByCaster(net.minecraft.world.entity.LivingEntity e, Zones.Zone origin) {
		UUID o = OWNERS.get(origin);
		return o != null && e instanceof net.minecraft.world.entity.OwnableEntity pet && pet.getOwnerReference() != null
				&& o.equals(pet.getOwnerReference().getUUID());
	}

	/**
	 * An enemy of the caster: on another scoreboard team, or fighting the caster in the last 20 seconds (hit them or was hit by them).
	 * Enemies are thrown far like everyone, but get no portal back.
	 */
	private static boolean enemy(MinecraftServer server, Zones.Zone origin, ServerPlayer p) {
		UUID o = OWNERS.get(origin);
		if (o == null || o.equals(p.getUUID())) {
			return false;
		}
		ServerPlayer caster = server.getPlayerList().getPlayer(o);
		if (caster == null) {
			return false;
		}
		if (caster.getTeam() != null && p.getTeam() != null && !caster.isAlliedTo(p)) {
			return true;
		}
		return (caster.getLastHurtByMob() == p && caster.tickCount - caster.getLastHurtByMobTimestamp() < 400)
				|| (p.getLastHurtByMob() == caster && p.tickCount - p.getLastHurtByMobTimestamp() < 400);
	}

	/**
	 * A mob that touched the portal, thrown far at once: to the place the portal has ready (its far chunks, loading since it opened)
	 * when it is loaded, else to a place among the chunks loaded now. Never a search of its own (a crowd of mobs would make the
	 * server generate far land for each one). No way back. False when there is no place right now (it only hops then).
	 */
	static boolean throwMob(net.minecraft.world.entity.LivingEntity e, Zones.Zone origin) {
		ServerLevel dest = null;
		Vec3 spot = null;
		Job ready = PREP.get(origin);
		if (ready != null) {
			for (Cand c : ready.cands) {
				if (c.level.getChunkSource().getChunkNow(c.cx, c.cz) != null) {
					// a few blocks from the player's spot, but inside the same (ready) chunk: the one next to it may still be generating
					double mx = Math.max(c.cx * 16 + 3, Math.min(c.cx * 16 + 12, c.x + e.getRandom().nextInt(9) - 4));
					double mz = Math.max(c.cz * 16 + 3, Math.min(c.cz * 16 + 12, c.z + e.getRandom().nextInt(9) - 4));
					spot = landing(e, c.level, mx, mz);
					if (spot != null) {
						dest = c.level;
						break;
					}
				}
			}
		}
		if (spot == null) {
			int reach = Math.max(4, Math.min(origin.level().getServer().getPlayerList().getViewDistance(), 12) - 2) * 16;
			for (int k = 0; k < 16 && spot == null; k++) {
				Cand c = nearer(e, origin, 48.0, Math.max(64.0, reach));
				if (c != null && c.level.getChunkSource().getChunkNow(c.cx, c.cz) != null) {
					spot = landing(e, c.level, c.x, c.z);
					dest = c.level;
				}
			}
		}
		if (spot == null) {
			return false;
		}
		if (dest == e.level()) {
			e.teleportTo(spot.x, spot.y, spot.z);
		} else {
			e.teleport(new net.minecraft.world.level.portal.TeleportTransition(dest, spot, Vec3.ZERO, e.getYRot(), e.getXRot(),
					net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
		}
		e.resetFallDistance();
		Zones.flash(dest, spot);
		return true;
	}

	/** Called every tick for an open unstable portal: picks its destination once and keeps its chunks loaded. */
	static void prepare(MinecraftServer server, Zones.Zone zone, int now) {
		Job job = PREP.get(zone);
		if (job == null) {
			job = new Job(zone);
			if (pick(server, server.overworld().getRandom(), job)) {
				PREP.put(zone, job);
			}
		} else if (now % 200 == 0) {
			for (Cand c : job.cands) {
				c.level.getChunkSource().addTicketAndLoadWithRadius(ChunkTickets.PRELOAD, new ChunkPos(c.cx, c.cz), 0);
			}
		}
	}

	static void forgetClosed(List<Zones.Zone> open) {
		if (!PREP.isEmpty()) {
			PREP.keySet().removeIf(z -> !open.contains(z));
		}
		if (!OWNERS.isEmpty()) {
			OWNERS.keySet().removeIf(z -> !open.contains(z));
		}
	}

	public static boolean busy(UUID id) {
		return JOBS.containsKey(id);
	}

	private static void say(ServerPlayer p, String key, Object... args) {
		p.displayClientMessage(Component.translatable(key, args), true);
	}

	public static void start(ServerPlayer p, Zones.Zone origin) {
		Job job = new Job(origin);
		boolean back = !enemy(p.level().getServer(), origin, p);
		job.wayBack = back;
		Job ready = PREP.remove(origin);
		if (ready != null) {
			ready.waited = 0; // the destination was picked and its chunks loading since the portal opened
			ready.wayBack = back;
			JOBS.put(p.getUUID(), ready);
			say(p, "enderskills.unstable.travel");
			return;
		}
		if (!pick(p.level().getServer(), p.getRandom(), job)) {
			say(p, "enderskills.unstable.no_place");
			return;
		}
		JOBS.put(p.getUUID(), job);
		say(p, "enderskills.unstable.travel");
	}

	/** Random destinations (a random dimension now and then) and their chunks requested, all at once. */
	private static boolean pick(MinecraftServer server, RandomSource rnd, Job job) {
		EsSettings c = EsSettings.get();
		job.cands.clear();
		int want = Math.max(1, Math.min(8, c.unstableCandidates));
		for (int k = 0; k < want; k++) {
			Cand cand = pickOne(server, rnd, job.origin, c);
			if (cand != null) {
				job.cands.add(cand);
				cand.level.getChunkSource().addTicketAndLoadWithRadius(ChunkTickets.PRELOAD, new ChunkPos(cand.cx, cand.cz), 0);
			}
		}
		job.waited = 0;
		return !job.cands.isEmpty();
	}

	private static Cand pickOne(MinecraftServer server, RandomSource rnd, Zones.Zone origin, EsSettings c) {
		ServerLevel current = origin.level();
		ServerLevel dest = current;
		if (c.unstableRandomDimension && rnd.nextDouble() < c.unstableDimensionChance) {
			List<ServerLevel> others = new ArrayList<>();
			for (ServerLevel l : server.getAllLevels()) {
				if (l != current) {
					others.add(l);
				}
			}
			if (!others.isEmpty()) {
				dest = others.get(rnd.nextInt(others.size()));
			}
		}
		double a = rnd.nextDouble() * Math.PI * 2;
		double x;
		double z;
		if (dest.dimension() == Level.END) { // the main island: everything else out there is void
			double r = rnd.nextDouble() * 70.0;
			x = Math.cos(a) * r;
			z = Math.sin(a) * r;
		} else {
			double min = Math.max(0, c.unstableMinDistance);
			double max = Math.max(min + 1, c.unstableMaxDistance);
			double d = min + rnd.nextDouble() * (max - min);
			x = origin.center().x + Math.cos(a) * d;
			z = origin.center().z + Math.sin(a) * d;
		}
		for (int i = 0; i < 60 && (Math.abs(x) > 29_999_000.0 || Math.abs(z) > 29_999_000.0
				|| !dest.getWorldBorder().isWithinBounds(BlockPos.containing(x, 0, z))); i++) {
			x *= 0.9; // back inside the world and its border
			z *= 0.9;
		}
		if (!dest.getWorldBorder().isWithinBounds(BlockPos.containing(x, 0, z))) {
			return null;
		}
		return new Cand(dest, x, z);
	}

	/** A random place between min and max blocks from the portal, in its own dimension (inside the world border), or null. */
	private static Cand nearer(net.minecraft.world.entity.LivingEntity p, Zones.Zone origin, double min, double max) {
		ServerLevel level = origin.level();
		double a = p.getRandom().nextDouble() * Math.PI * 2;
		double d = min + p.getRandom().nextDouble() * Math.max(1.0, max - min);
		double x = origin.center().x + Math.cos(a) * d;
		double z = origin.center().z + Math.sin(a) * d;
		return level.getWorldBorder().isWithinBounds(BlockPos.containing(x, 0, z)) ? new Cand(level, x, z) : null;
	}

	static void tick(MinecraftServer server) {
		if (JOBS.isEmpty()) {
			return;
		}
		for (Iterator<Map.Entry<UUID, Job>> it = JOBS.entrySet().iterator(); it.hasNext();) {
			Map.Entry<UUID, Job> e = it.next();
			Job job = e.getValue();
			ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
			if (p == null || !p.isAlive()) {
				it.remove();
				continue;
			}
			job.waited++;
			boolean done = false;
			for (Iterator<Cand> ci = job.cands.iterator(); ci.hasNext();) {
				Cand cand = ci.next();
				if (cand.level.getChunkSource().getChunkNow(cand.cx, cand.cz) == null) {
					continue; // still loading: the others go on meanwhile
				}
				Vec3 spot = landing(p, cand.level, cand.x, cand.z);
				if (spot == null) {
					ci.remove(); // nowhere safe here (void, lava...)
					continue;
				}
				job.chosen = cand;
				done = true;
				it.remove();
				arrive(p, job, spot, server);
				break;
			}
			if (done) {
				continue;
			}
			// never a long wait: far places need new ground generated, which can queue behind world pre-generators (Voxy World Gen,
			// C2ME) for minutes. After 3 s, nearer places (usually generated already) join the race; after 10 s, a place among the
			// chunks loaded right now is taken at once
			if (job.waited == 60) {
				for (int k = 0; k < 2; k++) {
					Cand near = nearer(p, job.origin, 300.0, 1500.0);
					if (near != null) {
						job.cands.add(near);
						near.level.getChunkSource().addTicketAndLoadWithRadius(ChunkTickets.PRELOAD, new ChunkPos(near.cx, near.cz), 0);
					}
				}
			}
			if (job.waited >= 200) {
				Cand here = null;
				Vec3 spot = null;
				int reach = Math.max(4, Math.min(p.level().getServer().getPlayerList().getViewDistance(), 12) - 2) * 16;
				for (int k = 0; k < 24 && spot == null; k++) {
					Cand c = nearer(p, job.origin, 48.0, Math.max(64.0, reach));
					if (c != null && c.level.getChunkSource().getChunkNow(c.cx, c.cz) != null) {
						here = c;
						spot = landing(p, c.level, c.x, c.z);
					}
				}
				if (spot != null) {
					job.chosen = here;
					it.remove();
					arrive(p, job, spot, server);
					continue;
				}
			}
			if (job.cands.isEmpty()) {
				if (++job.tries < 4 && pick(server, p.getRandom(), job)) {
					continue; // every place was bad: another set
				}
				it.remove();
				say(p, "enderskills.unstable.no_place");
			} else if (job.waited > 20 * 90) {
				it.remove();
				say(p, "enderskills.unstable.timeout");
			} else if (job.waited % 40 == 0) {
				say(p, "enderskills.unstable.travel");
			}
		}
	}

	private static void arrive(ServerPlayer p, Job job, Vec3 spot, MinecraftServer server) {
		EsSettings c = EsSettings.get();
		ServerLevel level = job.chosen.level;
		Zones.rest(p.getUUID(), server.getTickCount() + 40); // 2 s before a portal (the way back next to you) takes you again
		Zones.sendPlayer(p, level, spot);
		p.resetFallDistance();
		Zones.flash(level, spot);
		say(p, "enderskills.unstable.arrived", (long) spot.x, (long) spot.y, (long) spot.z, level.dimension().identifier().getPath());
		// the caster (and anyone not their enemy) always gets the way back, however far it went: when the far place took too long a
		// nearer one is used, and that used to leave you with no portal back (it was only opened beyond unstableReturnDistance)
		if (job.wayBack) {
			openReturn(p, job, spot, server);
		}
	}

	/** The way back: a portal next to where you landed, to the original portal. Using it dissipates it; the original stays. */
	private static void openReturn(ServerPlayer p, Job job, Vec3 spot, MinecraftServer server) {
		EsSettings c = EsSettings.get();
		Vec3 at = null;
		int[][] offsets = {{3, 0}, {-3, 0}, {0, 3}, {0, -3}, {4, 4}, {-4, -4}};
		for (int[] o : offsets) {
			int x = (int) Math.floor(spot.x) + o[0];
			int z = (int) Math.floor(spot.z) + o[1];
			if (!ChunkTickets.ready(job.chosen.level, x >> 4, z >> 4)) {
				continue; // the next chunk is not there yet: reading it would make the server wait for it to be generated
			}
			Vec3 cand = standing(p, job.chosen.level, x, z);
			if (cand != null) {
				at = cand;
				break;
			}
		}
		if (at == null) {
			at = spot.add(2, 0, 0);
		}
		Zones.Zone[] self = new Zones.Zone[1];
		int tick = server.getTickCount();
		// at the top level both portals stay open until you come back; then the one out here closes, and the first one soon after
		boolean pinned = job.origin.until() - tick > PIN / 2;
		int until = pinned ? tick + PIN : tick + 20 * Math.max(5, c.unstableReturnSeconds);
		self[0] = new Zones.Zone(job.chosen.level, at, 1.0, until, job.origin.center(), 0, job.origin.level(), who -> {
			Zones.remove(self[0]);
			if (pinned) {
				Zones.Zone o = job.origin;
				Zones.remove(o);
				Zones.Zone again = new Zones.Zone(o.level(), o.center(), o.radius(), server.getTickCount() + 20 * 15, o.exit(), o.displacement(),
						o.exitLevel(), o.onUse()).withYaw(o.yaw()).withOrient(o.orient());
				Zones.add(again);
				UUID caster = OWNERS.get(o);
				if (caster != null) {
					OWNERS.put(again, caster);
				}
			}
		}).withYaw((float) Math.toDegrees(Math.atan2(-(spot.x - at.x), spot.z - at.z))); // its front (the way in) faces you
		Zones.add(self[0]);
		Zones.flash(job.chosen.level, at);
		if (pinned) {
			say(p, "enderskills.unstable.return_open");
		} else {
			say(p, "enderskills.unstable.return", Math.max(5, c.unstableReturnSeconds));
		}
	}

	// ---- a safe place to stand in the loaded destination chunk

	private static Vec3 landing(net.minecraft.world.entity.Entity p, ServerLevel level, double x, double z) {
		// inside the loaded chunk only: reading its neighbors would generate them one by one
		int bx = Math.max(((int) Math.floor(x) & ~15) + 3, Math.min(((int) Math.floor(x) & ~15) + 12, (int) Math.floor(x)));
		int bz = Math.max(((int) Math.floor(z) & ~15) + 3, Math.min(((int) Math.floor(z) & ~15) + 12, (int) Math.floor(z)));
		for (int r = 0; r <= 2; r++) {
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
						continue;
					}
					Vec3 s = standing(p, level, bx + dx, bz + dz);
					if (s != null) {
						return s;
					}
				}
			}
		}
		return null;
	}

	private static boolean safe(net.minecraft.world.entity.Entity p, ServerLevel level, Vec3 at) {
		AABB box = p.getBoundingBox().move(at.subtract(p.position()));
		if (!level.noCollision(p, box)) {
			return false;
		}
		BlockPos feet = BlockPos.containing(at);
		for (BlockPos q : new BlockPos[] {feet, feet.above(), feet.below()}) {
			if (level.getFluidState(q).is(FluidTags.LAVA)) {
				return false;
			}
			BlockState st = level.getBlockState(q);
			if (st.is(BlockTags.FIRE) || st.is(Blocks.MAGMA_BLOCK) || st.is(Blocks.CACTUS)) {
				return false;
			}
		}
		AABB below = new AABB(box.minX, box.minY - 0.6, box.minZ, box.maxX, box.minY, box.maxZ);
		return !level.noCollision(p, below) || level.containsAnyLiquid(below.inflate(0, 0.01, 0));
	}

	private static Vec3 standing(net.minecraft.world.entity.Entity p, ServerLevel level, int x, int z) {
		int min = level.getMinY() + 1;
		int max = level.getMaxY() - 2;
		if (level.dimensionType().hasCeiling()) {
			int from = Math.max(min, Math.min(max, 70));
			for (int y = from; y >= min; y--) {
				Vec3 at = new Vec3(x + 0.5, y, z + 0.5);
				if (safe(p, level, at)) {
					return at;
				}
			}
			for (int y = from + 1; y <= max; y++) {
				Vec3 at = new Vec3(x + 0.5, y, z + 0.5);
				if (safe(p, level, at)) {
					return at;
				}
			}
			return null;
		}
		int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
		for (int y = Math.max(min, top); y <= Math.min(max, top + 8); y++) {
			Vec3 at = new Vec3(x + 0.5, y, z + 0.5);
			if (safe(p, level, at)) {
				return at;
			}
		}
		return null;
	}

	/** Server stopping. */
	public static void clear() {
		JOBS.clear();
		PREP.clear();
		OWNERS.clear();
	}
}
