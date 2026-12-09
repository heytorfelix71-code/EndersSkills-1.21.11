package dev.enderskills.logic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import dev.enderskills.data.EsSettings;
import dev.enderskills.network.EsNetwork;

/**
 * The Portal ability's portals, per player: any number of linked pairs (1st and 2nd use make a pair, 3rd and 4th
 * another...), plus the first portal of the next pair, waiting for its partner. Each portal of a pair can be in a
 * different dimension. Managed from the portal menu (sneak + ability key): close pairs, move a portal to typed
 * coordinates (and a dimension), or make a new pair.
 */
public final class Portals {
	static final class Pair {
		final int id;
		ServerLevel levelA;
		ServerLevel levelB;
		Vec3 a;
		Vec3 b;
		final int until;
		Zones.Zone za;
		Zones.Zone zb;
		float yawA;
		float yawB;
		int orientA;
		int orientB;

		Pair(int id, ServerLevel levelA, Vec3 a, ServerLevel levelB, Vec3 b, int until) {
			this.id = id;
			this.levelA = levelA;
			this.a = a;
			this.levelB = levelB;
			this.b = b;
			this.until = until;
		}

		void open() {
			za = new Zones.Zone(levelA, a, 1.0, until, b, 0, levelB != levelA ? levelB : null, null).withYaw(yawA).withOrient(orientA);
			zb = new Zones.Zone(levelB, b, 1.0, until, a, 0, levelA != levelB ? levelA : null, null).withYaw(yawB).withOrient(orientB);
			Zones.add(za);
			Zones.add(zb);
		}

		void shut() {
			Zones.remove(za);
			Zones.remove(zb);
		}
	}

	/** The first portal of the next pair. */
	public record Waiting(ServerLevel level, Vec3 at, Zones.Zone marker, float yaw, int orient) {
	}

	private static final class Mine {
		final List<Pair> pairs = new ArrayList<>();
		Waiting waiting;
		int nextId = 1;
	}

	private static final Map<UUID, Mine> ALL = new HashMap<>();
	private static int now;

	/** A pair the player closed that stays open a few more seconds (portalCloseDelay) before it really shuts. */
	private record Closing(Pair pair, int at) {
	}

	private static final List<Closing> CLOSING = new ArrayList<>();

	private Portals() {
	}

	private static Mine mine(ServerPlayer p) {
		return ALL.computeIfAbsent(p.getUUID(), u -> new Mine());
	}

	/** Something is still open (the player's ability state must be kept). */
	public static boolean any(UUID id) {
		Mine m = ALL.get(id);
		return m != null && (!m.pairs.isEmpty() || m.waiting != null);
	}

	public static Waiting waiting(ServerPlayer p) {
		Mine m = ALL.get(p.getUUID());
		return m == null ? null : m.waiting;
	}

	/** The first portal of a new pair (from aiming). */
	public static void setWaiting(ServerPlayer p, ServerLevel level, Vec3 at) {
		setWaiting(p, level, at, net.minecraft.util.Mth.wrapDegrees(p.getYRot() + 180.0F), Zones.Zone.WALL);
	}

	/** The first portal of a new pair, sitting the way the surface it was aimed at asks (standing, on a floor, under a ceiling). */
	public static void setWaiting(ServerPlayer p, ServerLevel level, Vec3 at, float yaw, int orient) {
		Mine m = mine(p);
		if (m.waiting != null) {
			Zones.remove(m.waiting.marker());
		}
		Zones.Zone marker = new Zones.Zone(level, at, 0.0, Integer.MAX_VALUE, null, 0);
		Zones.add(marker);
		m.waiting = new Waiting(level, at, marker, yaw, orient);
		Zones.flash(level, at);
		level.playSound(null, at.x, at.y, at.z, SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.PLAYERS, Vfx.vol() * 0.7F, 1.2F);
		sync(p);
	}

	/** Links the waiting portal with a new one: a new pair. Past the maximum the oldest pair closes. */
	public static void link(ServerPlayer p, Vec3 second, int until) {
		link(p, second, until, net.minecraft.util.Mth.wrapDegrees(p.getYRot() + 180.0F), Zones.Zone.WALL);
	}

	public static void link(ServerPlayer p, Vec3 second, int until, float yaw2, int orient2) {
		Mine m = mine(p);
		Waiting w = m.waiting;
		if (w == null) {
			return;
		}
		Zones.remove(w.marker());
		m.waiting = null;
		pair(p, w.level(), w.at(), w.level(), second, until, w.yaw(), yaw2, w.orient(), orient2);
	}

	/** A new pair of linked portals right away, each in its own dimension. */
	public static void pair(ServerPlayer p, ServerLevel levelA, Vec3 a, ServerLevel levelB, Vec3 b, int until) {
		pair(p, levelA, a, levelB, b, until, p.getYRot(), p.getYRot());
	}

	/** Same, each portal turned to face its own way. */
	public static void pair(ServerPlayer p, ServerLevel levelA, Vec3 a, ServerLevel levelB, Vec3 b, int until, float yawA, float yawB) {
		pair(p, levelA, a, levelB, b, until, yawA, yawB, Zones.Zone.WALL, Zones.Zone.WALL);
	}

	public static void pair(ServerPlayer p, ServerLevel levelA, Vec3 a, ServerLevel levelB, Vec3 b, int until, float yawA, float yawB, int orientA, int orientB) {
		Mine m = mine(p);
		Pair pair = new Pair(m.nextId++, levelA, a, levelB, b, until);
		pair.yawA = yawA;
		pair.yawB = yawB;
		pair.orientA = orientA;
		pair.orientB = orientB;
		pair.open();
		m.pairs.add(pair);
		int max = Math.max(1, EsSettings.get().portalMaxPairs);
		while (m.pairs.size() > max) {
			closeSoft(m.pairs.remove(0), Zones.FADE); // the oldest pair fades away
		}
		Zones.flash(levelA, a);
		Zones.flash(levelB, b);
		levelB.playSound(null, b.x, b.y, b.z, SoundEvents.END_PORTAL_FRAME_FILL, SoundSource.PLAYERS, Vfx.vol() * 0.8F, 0.8F);
		sync(p);
	}

	/** The pair stays open for this many ticks (it fades away over the last stretch), then it shuts; 0 shuts it at once. */
	private static void closeSoft(Pair pair, int delay) {
		if (delay > 0) {
			CLOSING.add(new Closing(pair, now + delay));
			Zones.endAt(pair.za, now + delay, false);
			Zones.endAt(pair.zb, now + delay, false);
		} else {
			pair.shut();
		}
	}

	/** Closes one pair (id), or everything (id -1, the waiting portal too). */
	public static void close(ServerPlayer p, int id) {
		Mine m = ALL.get(p.getUUID());
		if (m == null) {
			return;
		}
		// closing takes a moment: the portal stays open (and usable) for a few seconds, so a trip already started is not cut off
		int delay = (int) Math.round(20.0 * Math.max(0.0, Math.min(10.0, EsSettings.get().portalCloseDelay)));
		for (java.util.Iterator<Pair> it = m.pairs.iterator(); it.hasNext();) {
			Pair pair = it.next();
			if (id == -1 || pair.id == id) {
				closeSoft(pair, delay);
				it.remove(); // gone from the menu at once
			}
		}
		if (id == -1 && m.waiting != null) {
			Zones.remove(m.waiting.marker());
			m.waiting = null;
		}
		if (delay <= 0) {
			p.level().playSound(null, p.blockPosition(), SoundEvents.ENDER_EYE_DEATH, SoundSource.PLAYERS, Vfx.vol() * 0.6F, 1.2F);
		}
		sync(p);
	}

	/** Takes the waiting portal away. */
	public static void cancelWaiting(ServerPlayer p) {
		Mine m = ALL.get(p.getUUID());
		if (m != null && m.waiting != null) {
			Zones.remove(m.waiting.marker());
			m.waiting = null;
		}
		sync(p);
	}

	/**
	 * Moves one portal of a pair (which 0 = A, 1 = B) to new coordinates, in any dimension; false when both would stay in
	 * the same dimension but too far apart.
	 */
	public static boolean move(ServerPlayer p, int id, int which, ServerLevel newLevel, Vec3 to, double range) {
		Mine m = ALL.get(p.getUUID());
		if (m == null) {
			return false;
		}
		for (Pair pair : m.pairs) {
			if (pair.id != id) {
				continue;
			}
			if (!newLevel.getWorldBorder().isWithinBounds(BlockPos.containing(to))) {
				return false;
			}
			ServerLevel otherLevel = which == 0 ? pair.levelB : pair.levelA;
			Vec3 other = which == 0 ? pair.b : pair.a;
			if (otherLevel == newLevel && other.distanceTo(to) > range) {
				return false;
			}
			pair.shut();
			if (which == 0) {
				pair.orientA = Zones.Zone.WALL;
				pair.a = to;
				pair.levelA = newLevel;
			} else {
				pair.orientB = Zones.Zone.WALL;
				pair.b = to;
				pair.levelB = newLevel;
			}
			pair.open();
			Zones.flash(newLevel, to);
			sync(p);
			return true;
		}
		return false;
	}

	/** Pairs that ran out of time are dropped (their zones are removed by Zones). */
	static void tick(int tick) {
		now = tick;
		if (!CLOSING.isEmpty()) {
			CLOSING.removeIf(c -> {
				if (c.at() > now) {
					return false;
				}
				c.pair().shut();
				c.pair().levelA.playSound(null, c.pair().a.x, c.pair().a.y, c.pair().a.z, SoundEvents.ENDER_EYE_DEATH, SoundSource.PLAYERS,
						Vfx.vol() * 0.6F, 1.2F);
				c.pair().levelB.playSound(null, c.pair().b.x, c.pair().b.y, c.pair().b.z, SoundEvents.ENDER_EYE_DEATH, SoundSource.PLAYERS,
						Vfx.vol() * 0.6F, 1.2F);
				return true;
			});
		}
		for (Map.Entry<UUID, Mine> e : ALL.entrySet()) {
			if (e.getValue().pairs.removeIf(pair -> pair.until <= now)) {
				ServerPlayer p = AbilityManager.player(e.getKey());
				if (p != null) {
					sync(p);
				}
			}
		}
		ALL.values().removeIf(m -> m.pairs.isEmpty() && m.waiting == null);
	}

	/** Server stopping: nothing may keep a level of the old world. */
	public static void clear() {
		ALL.clear();
		CLOSING.clear();
		Zones.clear();
	}

	private static String dimId(ServerLevel level) {
		return level.dimension().identifier().toString();
	}

	/** Sends the list to the player (shown by the portal menu when it is open). */
	public static void sync(ServerPlayer p) {
		if (!ServerPlayNetworking.canSend(p, EsNetwork.PortalList.TYPE)) {
			return;
		}
		Mine m = ALL.get(p.getUUID());
		List<double[]> list = new ArrayList<>();
		List<String[]> pairDims = new ArrayList<>();
		double[] wait = new double[0];
		if (m != null) {
			for (Pair pair : m.pairs) {
				double left = pair.until == Integer.MAX_VALUE ? -1 : Math.max(0, (pair.until - now) / 20.0);
				list.add(new double[] {pair.id, pair.a.x, pair.a.y, pair.a.z, pair.b.x, pair.b.y, pair.b.z, left});
				pairDims.add(new String[] {dimId(pair.levelA), dimId(pair.levelB)});
			}
			if (m.waiting != null) {
				wait = new double[] {m.waiting.at().x, m.waiting.at().y, m.waiting.at().z};
			}
		}
		// the unstable portals (and their ways back) that are still open: negative ids, closable from the menu
		for (Zones.Zone z : Zones.unstableZones()) {
			double left = z.until() - now > UnstableTravel.PIN / 2 ? -1 : Math.max(0, (z.until() - now) / 20.0);
			list.add(new double[] {Zones.idOf(z), z.center().x, z.center().y, z.center().z, z.center().x, z.center().y, z.center().z, left});
			pairDims.add(new String[] {dimId(z.level()), dimId(z.level())});
		}
		List<String> dims = new ArrayList<>();
		for (ServerLevel l : p.level().getServer().getAllLevels()) {
			dims.add(dimId(l));
		}
		ServerPlayNetworking.send(p, new EsNetwork.PortalList(list, wait, dims, pairDims));
	}
}
