package dev.enderskills.logic;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** The Offense class: Void, Blood, Wind, Fire, Light and Black Flame trees. */
public final class OffenseAbilities {
	/** A projectile simulated on the server (no entity): flies, hits living things, ends on a wall or at its range. */
	private static final class Bolt {
		ServerPlayer owner;
		ServerLevel level;
		Vec3 pos;
		Vec3 dir;
		double speed = 1.5;
		double left;
		double radius = 0.5;
		int pierce = 1;
		int wait;
		LivingEntity homing;
		ParticleOptions particle = ParticleTypes.CRIT;
		BiConsumer<LivingEntity, Vec3> onHit = (e, at) -> { };
		Consumer<Vec3> onEnd = at -> { };
		final Set<LivingEntity> hit = new HashSet<>();
		final String skill = Vfx.skill;
	}

	/** An area on the ground that does something to the enemies inside every few ticks. */
	/** A creature held by Grasp: where it is pinned, and until when. */
	private record Held(Vec3 anchor, int until) {
	}

	private static final java.util.Map<LivingEntity, Held> HELD = new java.util.WeakHashMap<>();

	private record Zone(ServerPlayer owner, ServerLevel level, Vec3 center, double radius, int until, int every,
			ParticleOptions particle, Consumer<LivingEntity> action, String skill, double height, double down) {
	}

	private record Delayed(int at, Runnable run, String skill) {
	}

	/** A cast that lasts a few ticks (breath, punches, volleys, beams). */
	private record Channel(ServerPlayer owner, int until, int every, Runnable step, String skill) {
	}

	private static final List<Bolt> BOLTS = new ArrayList<>();
	private static final List<Zone> ZONES = new ArrayList<>();
	private static final List<Delayed> DELAYED = new ArrayList<>();
	private static final List<Channel> CHANNELS = new ArrayList<>();
	private static final List<Bolt> NEW_BOLTS = new ArrayList<>();
	private static int now;

	private OffenseAbilities() {
	}

	// ------------------------------------------------------------------ helpers

	private static double v(ServerPlayer p, String skill, String property) {
		return AbilityManager.value(p, skill, property);
	}

	private static boolean enemy(ServerPlayer p, LivingEntity e) {
		return e.isAlive() && !e.isSpectator() && !DefenseAbilities.isAlly(p, e) && DefenseAbilities.worthHitting(p, e);
	}

	/** Enemies in a tall column that starts at the center and goes up (the rain falls from high above). */
	private static List<LivingEntity> column(ServerPlayer p, Vec3 base, double radius, double height) {
		return column(p, base, radius, height, 1.0);
	}

	/** A column that reaches "down" blocks below the center and "height" above it (air, water and caves count). */
	private static List<LivingEntity> column(ServerPlayer p, Vec3 base, double radius, double height, double down) {
		return p.level().getEntitiesOfClass(LivingEntity.class, new AABB(base.x - radius, base.y - down, base.z - radius, base.x + radius, base.y + height, base.z + radius),
				e -> enemy(p, e) && (e.getX() - base.x) * (e.getX() - base.x) + (e.getZ() - base.z) * (e.getZ() - base.z) <= radius * radius);
	}

	/** How tall Flaming Rain is at this level: from the first height to the last one (settings). */
	static double rainHeight(ServerPlayer p, String skill) {
		dev.enderskills.data.EsSettings c = dev.enderskills.data.EsSettings.get();
		int cap = Math.max(1, Math.min(50, dev.enderskills.dsl.SkillConfigs.maxLevel(skill)));
		double f = Math.min(1.0, Math.max(0, Progression.data(p).level(skill)) / (double) cap);
		return Math.max(4.0, c.flamingRainHeightStart + (c.flamingRainHeightMax - c.flamingRainHeightStart) * f);
	}

	private static List<LivingEntity> enemies(ServerPlayer p, Vec3 center, double radius) {
		return p.level().getEntitiesOfClass(LivingEntity.class, new AABB(center, center).inflate(radius),
				e -> enemy(p, e) && e.distanceToSqr(center) <= radius * radius);
	}

	/** Ability damage: a flat part and a part in percent of the target's max health ("Damage+"). */
	private static void hit(ServerPlayer p, LivingEntity t, double damage, double truePercent) {
		Fx.hit(t);
		// the percent-of-max-health part is not multiplied by the power (it would melt bosses)
		AbilityManager.damage(p, t, (float) (damage * AbilityManager.power(p) + Math.min(0.25, truePercent) * t.getMaxHealth()));
	}

	private static void bleed(LivingEntity t, double ticks) {
		if (t.level() instanceof ServerLevel level && level.getRandom().nextInt(3) == 0) {
			Environment.place(level, t.blockPosition(), dev.enderskills.registry.ModContent.BLOOD);
		}
		AbilityManager.status(t, dev.enderskills.registry.ModEffects.BLEEDING, null, (int) Math.max(20, ticks), 0);
	}

	private static void dot(ServerPlayer p, LivingEntity t, double dot, double truePercent, double ticks) {
		Fx.hit(t);
		if (truePercent > 0 || Vfx.skill.startsWith("black_")) {
			Environment.place((ServerLevel) p.level(), t.blockPosition(), dev.enderskills.registry.ModContent.BLACK_FIRE);
		}
		if (Vfx.skill.startsWith("black_")) {
			// black fire: it keeps burning (30 s by default, refreshed by every hit) and nothing puts it out; the damage per second is the skill's own
			double total = dot * AbilityManager.power(p) + Math.min(0.25, truePercent) * t.getMaxHealth();
			DefenseAbilities.blackBurn(p, t, total * 20.0 / Math.max(20.0, ticks));
			return;
		}
		if (truePercent > 0) {
			AbilityManager.status(t, dev.enderskills.registry.ModEffects.BLACK_FLAME, null, (int) Math.max(20, ticks), 0);
		}
		DefenseAbilities.dot(p, t, dot * AbilityManager.power(p) + Math.min(0.25, truePercent) * t.getMaxHealth(), (int) ticks);
	}

	private static void burn(ServerPlayer p, LivingEntity t, String skill) {
		Fx.hit(t);
		Environment.place((ServerLevel) p.level(), t.blockPosition(), dev.enderskills.registry.ModContent.FLAME);
		DefenseAbilities.ignite(p, t, v(p, skill, "DOT") + v(p, skill, "TRUE_DOT") * t.getMaxHealth(), (int) v(p, skill, "DOT_DURATION"));
	}

	private static void sound(ServerLevel level, Vec3 at, SoundEvent sound, float volume, float pitch) {
		level.playSound(null, at.x, at.y, at.z, sound, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * volume, pitch);
	}

	private static void burst(ServerLevel level, Vec3 at, ParticleOptions particle, int count, double spread) {
		level.sendParticles(particle, at.x, at.y + 0.5, at.z, Vfx.n(count + count / 2), spread, spread / 2, spread, 0.05);
		level.sendParticles(Vfx.halo(particle), at.x, at.y + 0.5, at.z, Vfx.n(count / 2 + 2), spread + 0.2, spread / 2 + 0.1, spread + 0.2, 0.01);
		if (spread >= 0.6) {
			Vfx.shockwave(level, at, Math.max(1.5, spread * 2), particle);
		}
	}

	/** Light skills: Glowing; hitting an already glowing target makes it burst (original "Glowing" effect). */
	private static void glow(ServerPlayer p, LivingEntity t) {
		if (t.hasEffect(MobEffects.GLOWING)) {
			t.removeEffect(MobEffects.GLOWING);
			for (LivingEntity e : enemies(p, t.position(), 2.0)) {
				hit(p, e, 16.0 * 0.25, 0);
			}
			burst((ServerLevel) p.level(), t.position(), ParticleTypes.END_ROD, 20, 0.6);
		} else {
			t.addEffect(new MobEffectInstance(MobEffects.GLOWING, 100, 0, false, false, true));
		}
	}

	private static Bolt bolt(ServerPlayer p, Vec3 dir, double range) {
		Bolt b = new Bolt();
		b.owner = p;
		b.level = (ServerLevel) p.level();
		b.pos = p.getEyePosition().add(0, -0.2, 0);
		b.dir = dir.normalize();
		b.left = range;
		NEW_BOLTS.add(b);
		return b;
	}

	private static Bolt bolt(ServerPlayer p, double range) {
		return bolt(p, Aim.look(p), range);
	}

	private static void zone(ServerPlayer p, Vec3 center, double radius, int duration, int every, ParticleOptions particle,
			Consumer<LivingEntity> action) {
		zone(p, center, radius, duration, every, particle, action, 0.0);
	}

	/** height > 0: a tall column (Flaming Rain) instead of a round spot. */
	private static void zone(ServerPlayer p, Vec3 center, double radius, int duration, int every, ParticleOptions particle,
			Consumer<LivingEntity> action, double height) {
		zone(p, center, radius, duration, every, particle, action, height, 1.0);
	}

	private static void zone(ServerPlayer p, Vec3 center, double radius, int duration, int every, ParticleOptions particle,
			Consumer<LivingEntity> action, double height, double down) {
		duration = (int) Math.max(1, duration * Math.max(0.1, dev.enderskills.data.EsSettings.get().areaDurationMultiplier));
		ZONES.add(new Zone(p, (ServerLevel) p.level(), center, radius, now + Math.max(1, duration), Math.max(1, every), particle, action, Vfx.skill, height, down));
		Fx.zone(p, center, radius, Math.max(1, duration), height > 0 && down <= 1.0 ? center.add(0, height, 0) : null);
	}

	/** Extra radius from the level: nothing at the start, the configured top bonus at the last level (grows with the square). */
	private static double holeBonus(ServerPlayer p, String skill) {
		int cap = Math.max(1, Math.min(50, dev.enderskills.dsl.SkillConfigs.maxLevel(skill)));
		double f = Math.min(1.0, Math.max(0, Progression.data(p).level(skill)) / (double) cap);
		return Math.max(0.0, Math.min(1000.0, dev.enderskills.data.EsSettings.get().blackHoleTopBonus)) * f * f;
	}

	/** Ticks of the last Black Hole cast (its cooldown starts when it is gone). */
	public static int lastHoleTicks;

	private static boolean pullable(ServerPlayer p, net.minecraft.world.entity.Entity x) {
		if (x instanceof net.minecraft.world.entity.player.Player || x instanceof net.minecraft.world.entity.decoration.ArmorStand
				|| x instanceof dev.enderskills.entity.ShadowEntity) {
			return false;
		}
		if (x instanceof LivingEntity) {
			return !DefenseAbilities.isAlly(p, x);
		}
		return x instanceof net.minecraft.world.entity.item.ItemEntity || x instanceof net.minecraft.world.entity.ExperienceOrb
				|| x instanceof net.minecraft.world.entity.projectile.Projectile;
	}

	/** One tick of a Black Hole: pulls everything around it, hurts the mobs once a second, tears blocks out of the ground. */
	private static void blackHoleTick(ServerPlayer p, ServerLevel level, Vec3 at, double reach, double r, double damage, int[] age,
			List<net.minecraft.world.entity.item.FallingBlockEntity> bag, boolean last) {
		age[0]++;
		dev.enderskills.data.EsSettings cfg = dev.enderskills.data.EsSettings.get();
		for (net.minecraft.world.entity.Entity x : level.getEntities((net.minecraft.world.entity.Entity) null, new AABB(at, at).inflate(reach),
				x -> x != p && x.isAlive() && !x.isSpectator() && x.distanceToSqr(at) <= reach * reach && pullable(p, x))) {
			Vec3 d = at.subtract(x.position().add(0, x.getBbHeight() * 0.5, 0));
			double dist = d.length();
			if (x instanceof LivingEntity inside && dist < Math.max(0.8, r * 0.3) + inside.getBbWidth() * 0.5) {
				// inside the pitch-black middle: blind (besides the damage)
				inside.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.BLINDNESS, 60, 0, false, false, true), p);
			}
			if (dist < 0.4) {
				continue;
			}
			double f = 0.14 + Math.min(0.5, reach * 0.004) + 0.12 * (1.0 - Math.min(1.0, dist / reach));
			Vec3 pull = d.scale(1.0 / dist).scale(f);
			if (x instanceof LivingEntity) {
				x.setDeltaMovement(x.getDeltaMovement().scale(0.7).add(pull.scale(1.4)));
			} else {
				x.setDeltaMovement(x.getDeltaMovement().scale(0.8).add(pull));
			}
			x.hurtMarked = true;
			if (x instanceof net.minecraft.world.entity.projectile.Projectile && dist < 1.0) {
				x.discard(); // swallowed
			}
		}
		if (age[0] % 10 == 1) {
			for (LivingEntity e : enemies(p, at, reach)) {
				hit(p, e, damage * Math.max(0.0, cfg.blackHoleDamagePerSecond) * 0.5, 0); // continuous damage: twice a second
			}
		}
		if (cfg.destroyEnvironment) {
			if (cfg.blackHoleSuckWater) {
				drainWater(level, at, reach, cfg, age, last);
			}
			carve(p, level, at, reach, cfg, age, bag, last);
		}
		for (java.util.Iterator<net.minecraft.world.entity.item.FallingBlockEntity> it = bag.iterator(); it.hasNext();) {
			net.minecraft.world.entity.item.FallingBlockEntity fb = it.next();
			Vec3 d = at.subtract(fb.position());
			double dist = d.length();
			if (!fb.isAlive() || last || dist < 1.3 || fb.tickCount > 200) {
				fb.discard(); // swallowed by the hole: the ground stays torn (a crater)
				it.remove();
				continue;
			}
			fb.setDeltaMovement(d.scale(1.0 / dist).scale(Math.min(1.6, (0.3 + dist * 0.03) * Math.max(0.1, cfg.blackHoleSuctionSpeed))));
			fb.hurtMarked = true;
		}
	}

	/** The crater of a Black Hole: its columns, worked out once, from the middle outwards. */
	private static final class Crater {
		int[] x;
		int[] z;
		int[] top;
		int[] depth;
		/** How far each column is from the middle, as (distance / radius) squared. */
		float[] e2;
		/** How deep each column is dug already. */
		int[] dug;
		int n;
		int cursor;
		int removed;
		int budget;
		/** Blocks the whole bowl may take (its columns' depths, at most the budget): what is paced over the hole's life. */
		int volume;
		int deepest;
		/** The crater grows as a bowl, wider and deeper together: round r of rounds digs the bowl of that size. */
		int round = 1;
		int rounds;
	}

	private static final java.util.Map<int[], Crater> CRATERS = new java.util.WeakHashMap<>();

	/** A crater still collapsing after its hole closed. */
	private record Collapse(Crater crater, ServerLevel level, Vec3 at, int until) {
	}

	private static final List<Collapse> COLLAPSING = new ArrayList<>();

	/** Most nanoseconds a tick of carving may take on the server (the light and the client drawing of the changes come on top). */
	private static final long CARVE_NANOS = 3_000_000L;
	/** When the crater is behind the hole's time: a little more, so it still reaches its full size when the hole closes. */
	private static final long CARVE_NANOS_BEHIND = 7_000_000L;

	/** Server stopping: no crater may keep a level of the old world. */
	public static void clearCraters() {
		COLLAPSING.clear();
		CRATERS.clear();
		DRAINS.clear();
		Environment.clear();
	}

	/**
	 * Carves the crater without lag, the way a beam that erases the ground works: the columns are listed once (nearest to the middle first), each
	 * tick removes a few hundred blocks (never more than a few milliseconds of work) with plain block changes that wake no neighbor (no falling
	 * sand, no flowing water, no drops), and only a handful of them are shown flying into the hole: as pictures drawn by the clients
	 * themselves (no real entity, nothing to keep in step over the network). What the hole had no time to take keeps collapsing for a few
	 * seconds after it closed. Size and depth grow with the level of the ability.
	 */
	private static void carve(ServerPlayer p, ServerLevel level, Vec3 at, double reach, dev.enderskills.data.EsSettings cfg, int[] age,
			List<net.minecraft.world.entity.item.FallingBlockEntity> bag, boolean last) {
		Crater c = CRATERS.get(age);
		if (last) {
			CRATERS.remove(age);
			if (c != null && c.round <= c.rounds && c.removed < c.budget && cfg.blackHoleCollapseSeconds > 0) {
				COLLAPSING.add(new Collapse(c, level, at, now + (int) Math.round(20.0 * cfg.blackHoleCollapseSeconds)));
			}
			return;
		}
		if (c == null) {
			c = new Crater();
			CRATERS.put(age, c);
			int cap = Math.max(1, Math.min(50, dev.enderskills.dsl.SkillConfigs.maxLevel("black_hole")));
			double share = Math.min(1.0, Math.max(0, Progression.data(p).level("black_hole")) / (double) cap);
			int depthMax = 3 + (int) Math.round(Math.max(0, cfg.blackHoleCraterDepth - 3) * share);
			c.budget = (int) (Math.max(0, cfg.blackHoleMaxBlocks) * share * share) + 150;
			double rb = Math.min(Math.max(2.0, cfg.blackHoleMaxBlockRadius), Math.max(2.0, reach));
			// a bowl: depth D at the middle, nothing at the edge, so its volume is about pi * rc^2 * D / 2
			double rc = Math.max(2.0, Math.min(rb, Math.sqrt(c.budget / (Math.PI * depthMax / 2.0))));
			int ir = (int) Math.ceil(rc);
			int cap2 = (2 * ir + 1) * (2 * ir + 1);
			int[] xs = new int[cap2];
			int[] zs = new int[cap2];
			int[] tops = new int[cap2];
			int[] deps = new int[cap2];
			long[] order = new long[cap2];
			int n = 0;
			for (int dx = -ir; dx <= ir; dx++) {
				for (int dz = -ir; dz <= ir; dz++) {
					double d = Math.sqrt(dx * dx + dz * dz);
					int bx = (int) Math.floor(at.x) + dx;
					int bz = (int) Math.floor(at.z) + dz;
					if (d > rc || !ChunkTickets.ready(level, bx >> 4, bz >> 4)) {
						continue; // never loads chunks just to tear them
					}
					xs[n] = bx;
					zs[n] = bz;
					// with the water being taken, the crater starts at the floor under it (not at the water surface)
					tops[n] = level.getHeight(cfg.blackHoleSuckWater ? net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR
							: net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, bx, bz) - 1;
					double edge = d / rc;
					deps[n] = Math.max(1, (int) Math.round(depthMax * (1.0 - edge * edge)));
					order[n] = ((long) (int) ((d + level.getRandom().nextDouble() * 3.0) * 64) << 32) | n;
					n++;
				}
			}
			java.util.Arrays.sort(order, 0, n);
			c.x = new int[n];
			c.z = new int[n];
			c.top = new int[n];
			c.depth = new int[n];
			c.e2 = new float[n];
			c.dug = new int[n];
			long vol = 0;
			for (int i = 0; i < n; i++) {
				vol += deps[i];
				int k = (int) (order[i] & 0xFFFFFFFFL);
				c.x[i] = xs[k];
				c.z[i] = zs[k];
				c.top[i] = tops[k];
				c.depth[i] = deps[k];
				double ddx = xs[k] - Math.floor(at.x);
				double ddz = zs[k] - Math.floor(at.z);
				c.e2[i] = (float) ((ddx * ddx + ddz * ddz) / (rc * rc));
			}
			c.n = n;
			c.volume = (int) Math.min(c.budget, vol);
			c.deepest = depthMax;
			c.rounds = Math.max(4, Math.min(16, depthMax / 3));
		}
		// the crater grows with the hole's life: the bowl that may be dug now follows the time gone, so it is at its full size when the
		// hole closes (not done in the first seconds, nor left half dug); what this tick needs to keep up is dug, whatever the setting
		int span = Math.max(1, age[1] - 6);
		int maxRound = Math.max(1, Math.min(c.rounds, 1 + (int) ((long) c.rounds * age[0] / span)));
		int ticksLeft = Math.max(1, span - age[0]);
		int perTick = Math.max(Math.max(1, cfg.blackHoleBlocksPerTick), (int) Math.ceil(1.5 * Math.max(0, c.volume - c.removed) / ticksLeft));
		boolean behind = c.round < maxRound;
		carveStep(level, at, c, perTick, true, maxRound, Quality.carveNanos(behind ? CARVE_NANOS_BEHIND : CARVE_NANOS));
	}

	/** One tick of carving; true when the crater is complete. Flying = the hole is still open (the blocks are shown flying into it). */
	private static boolean carveStep(ServerLevel level, Vec3 at, Crater c, int perTick, boolean flying, int maxRound, long nanos) {
		long stop = System.nanoTime() + nanos;
		int done = 0;
		int shown = 0;
		List<Integer> pictures = new ArrayList<>();
		net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos();
		net.minecraft.world.level.block.state.BlockState air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
		int flags = net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE;
		int sweeps = 0;
		while (c.round <= c.rounds && done < perTick && c.removed < c.budget && System.nanoTime() < stop) {
			if (c.cursor >= c.n) { // this size of bowl is done: the next, a little wider and deeper
				if (c.round >= maxRound && c.round < c.rounds) {
					break; // the next size when its time comes
				}
				c.cursor = 0;
				c.round++;
				if (++sweeps > 2) {
					break; // nothing left to dig in these rounds (all columns blocked): go on next tick
				}
				continue;
			}
			int i = c.cursor++;
			// the bowl of this round: (distance / radius)^2 + depth / deepest < t, so it widens and deepens together
			double t = c.round / (double) c.rounds;
			int target = c.round >= c.rounds ? c.depth[i] : Math.min(c.depth[i], (int) Math.ceil(c.deepest * (t - c.e2[i])));
			if (target <= c.dug[i]) {
				continue;
			}
			if (!ChunkTickets.ready(level, c.x[i] >> 4, c.z[i] >> 4)) {
				c.dug[i] = c.depth[i];
				continue; // unloaded since: never loads chunks just to tear them
			}
			int from = c.dug[i];
			c.dug[i] = target;
			if (from == 0) {
				// grass, flowers, ferns, bushes and the like above the ground go too (the ground under them is being torn out: they would hang in the air)
				clearPlants(level, c.x[i], c.z[i], c.top[i], pos, air, flags);
			}
			for (int y = c.top[i] - from; y > c.top[i] - target && y >= level.getMinY(); y--) {
				pos.set(c.x[i], y, c.z[i]);
				net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos);
				if (state.isAir() || state.getDestroySpeed(level, pos) < 0 || state.getBlock().getExplosionResistance() > 600.0F
						|| state.hasBlockEntity()
						|| state.getBlock() instanceof dev.enderskills.block.AltarBlock) {
					continue;
				}
				if (flying && shown < 8 && level.getRandom().nextInt(6) == 0) {
					pictures.add(pos.getX());
					pictures.add(pos.getY());
					pictures.add(pos.getZ());
					pictures.add(net.minecraft.world.level.block.Block.getId(state));
					shown++;
				} else if (!flying && shown < 2 && level.getRandom().nextInt(60) == 0) {
					level.levelEvent(2001, pos, net.minecraft.world.level.block.Block.getId(state)); // the ground crumbling in
					shown++;
				}
				level.setBlock(pos, air, flags);
				done++;
				c.removed++;
			}
		}
		if (!pictures.isEmpty()) {
			sendHolePictures(level, at, pictures);
		}
		return c.round > c.rounds || c.removed >= c.budget;
	}

	private static void sendHolePictures(ServerLevel level, Vec3 at, List<Integer> pictures) {
		dev.enderskills.network.EsNetwork.HoleBlocks pk = new dev.enderskills.network.EsNetwork.HoleBlocks(at.x, at.y, at.z,
				(float) Math.max(0.1, dev.enderskills.data.EsSettings.get().blackHoleSuctionSpeed), pictures);
		for (ServerPlayer viewer : level.players()) {
			if (viewer.distanceToSqr(at) < 160 * 160 && net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(viewer, dev.enderskills.network.EsNetwork.HoleBlocks.TYPE)) {
				net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(viewer, pk);
			}
		}
	}

	private static void clearPlants(ServerLevel level, int x, int z, int top, net.minecraft.core.BlockPos.MutableBlockPos pos,
			net.minecraft.world.level.block.state.BlockState air, int flags) {
		for (int y = top + 1; y <= top + 4; y++) {
			pos.set(x, y, z);
			net.minecraft.world.level.block.state.BlockState plant = level.getBlockState(pos);
			if (!plant.isAir() && plant.getFluidState().isEmpty() && !plant.hasBlockEntity() && plant.getDestroySpeed(level, pos) >= 0
					&& (plant.canBeReplaced() || plant.getCollisionShape(level, pos).isEmpty())) {
				level.setBlock(pos, air, flags);
			}
		}
	}

	/** The craters that keep collapsing after their hole closed. */
	private static void collapseTick() {
		if (COLLAPSING.isEmpty()) {
			return;
		}
		int perTick = Math.max(1, dev.enderskills.data.EsSettings.get().blackHoleBlocksPerTick);
		for (Iterator<Collapse> it = COLLAPSING.iterator(); it.hasNext();) {
			Collapse k = it.next();
			if (now > k.until() || carveStep(k.level(), k.at(), k.crater(), perTick, false, Integer.MAX_VALUE, Quality.carveNanos(CARVE_NANOS))) {
				it.remove();
			}
		}
	}

	/** The water of a Black Hole: its columns, worked out once, from the middle outwards. */
	private static final class Drain {
		int[] x;
		int[] z;
		int n;
		int cursor;
		/** Liquid blocks removed in the pass running now, and when (hole tick) the next pass may start. */
		int found;
		int nextPass;
		boolean scheduled;
	}

	private static final java.util.Map<int[], Drain> DRAINS = new java.util.WeakHashMap<>();

	/**
	 * The Black Hole takes the water and the lava around it: the columns near the middle first, a few hundred a tick, every water block in each column
	 * (inside the pull) is removed with cheap block changes (no neighbor updates, so the water around doesn't rush back in while the hole
	 * lasts) and a few droplets are shown streaming into the hole.
	 */
	private static void drainWater(ServerLevel level, Vec3 at, double reach, dev.enderskills.data.EsSettings cfg, int[] age, boolean last) {
		Drain d = DRAINS.get(age);
		if (last) {
			DRAINS.remove(age);
			return;
		}
		double rw = Math.max(2.0, Math.min(reach, cfg.blackHoleWaterRadius));
		if (d == null) {
			d = new Drain();
			DRAINS.put(age, d);
			int ir = (int) Math.ceil(rw);
			int cap = (2 * ir + 1) * (2 * ir + 1);
			int[] xs = new int[cap];
			int[] zs = new int[cap];
			long[] order = new long[cap];
			int n = 0;
			for (int dx = -ir; dx <= ir; dx++) {
				for (int dz = -ir; dz <= ir; dz++) {
					double dist = Math.sqrt(dx * dx + dz * dz);
					int bx = (int) Math.floor(at.x) + dx;
					int bz = (int) Math.floor(at.z) + dz;
					if (dist > rw || !ChunkTickets.ready(level, bx >> 4, bz >> 4)) {
						continue; // never loads chunks just to empty them
					}
					xs[n] = bx;
					zs[n] = bz;
					order[n] = ((long) (int) (dist * 64) << 32) | n;
					n++;
				}
			}
			java.util.Arrays.sort(order, 0, n);
			d.x = new int[n];
			d.z = new int[n];
			for (int i = 0; i < n; i++) {
				int k = (int) (order[i] & 0xFFFFFFFFL);
				d.x[i] = xs[k];
				d.z[i] = zs[k];
			}
			d.n = n;
		}
		if (d.cursor >= d.n && age[0] >= d.nextPass) {
			// the last pass is over: liquid that flowed back in is deleted on the next one (at once if the last pass still found some)
			d.cursor = 0;
			d.found = 0;
			d.scheduled = false;
		}
		int limit = Math.max(1, cfg.blackHoleWaterPerTick);
		int removed = 0;
		int columns = 0;
		int[] droplets = {0};
		net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos();
		long stop = System.nanoTime() + Quality.carveNanos(CARVE_NANOS);
		while (d.cursor < d.n && removed < limit && columns < 600 && System.nanoTime() < stop) {
			int i = d.cursor++;
			columns++;
			int x = d.x[i];
			int z = d.z[i];
			double horizontal = (x + 0.5 - at.x) * (x + 0.5 - at.x) + (z + 0.5 - at.z) * (z + 0.5 - at.z);
			double dy = Math.sqrt(Math.max(0.0, rw * rw - horizontal));
			int top = Math.min(level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z) - 1, (int) Math.floor(at.y + dy));
			int bottom = Math.max(level.getMinY(), (int) Math.floor(at.y - dy));
			boolean seen = false;
			int skipped = 0;
			for (int y = top; y >= bottom; y--) {
				pos.set(x, y, z);
				net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos);
				if (state.getFluidState().is(net.minecraft.tags.FluidTags.WATER) || state.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) {
					seen = true;
					if (state.getFluidState().is(net.minecraft.tags.FluidTags.WATER) && state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED)) {
						// a waterlogged block (a slab, stairs, a fence...) keeps its shape, only the water goes
						level.setBlock(pos, state.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, false),
								net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
					} else {
						level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),
								net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
					}
					removed++;
					d.found++;
					if (droplets[0] < 25 && level.getRandom().nextInt(50) == 0) {
						droplets[0]++;
						Vec3 to = at.subtract(x + 0.5, y + 0.5, z + 0.5);
						double len = Math.max(0.5, to.length());
						// count 0: the offset is the direction and the last number the speed (droplets streaming into the hole)
						level.sendParticles(state.getFluidState().is(net.minecraft.tags.FluidTags.LAVA) ? ParticleTypes.SMOKE : ParticleTypes.SPLASH, x + 0.5, y + 0.5, z + 0.5, 0, to.x / len, to.y / len, to.z / len, 0.9);
					}
				} else if (seen) {
					break; // the floor under the water
				} else if (!state.isAir() && ++skipped > 8) {
					break; // nothing but solid blocks here
				}
			}
		}
		if (d.cursor >= d.n && !d.scheduled) {
			d.scheduled = true;
			d.nextPass = age[0] + (d.found > 0 ? 1 : 20);
		}
	}

	private static void later(int ticks, Runnable run) {
		DELAYED.add(new Delayed(now + Math.max(1, ticks), run, Vfx.skill));
	}

	private static void channel(ServerPlayer p, int duration, int every, Runnable step) {
		CHANNELS.add(new Channel(p, now + Math.max(1, duration), Math.max(1, every), step, Vfx.skill));
	}

	/** Enemies in a cone in front of the player. */
	private static List<LivingEntity> cone(ServerPlayer p, double range, double cos) {
		Vec3 eye = p.getEyePosition();
		Vec3 look = Aim.look(p);
		return p.level().getEntitiesOfClass(LivingEntity.class, p.getBoundingBox().inflate(range), e -> enemy(p, e)
				&& e.distanceToSqr(p) <= range * range && e.getEyePosition().subtract(eye).normalize().dot(look) >= cos);
	}

	/** A straight beam: every enemy along it (up to a count), stops at walls. */
	private static List<LivingEntity> beam(ServerPlayer p, Vec3 from, Vec3 dir, double range, double width, int max, ParticleOptions particle) {
		return beam(p, from, dir, range, width, max, particle, true);
	}

	/** particles = false: only finds who is in the beam (the look of it is drawn constantly by the clients). */
	private static List<LivingEntity> beam(ServerPlayer p, Vec3 from, Vec3 dir, double range, double width, int max, ParticleOptions particle, boolean particles) {
		ServerLevel level = (ServerLevel) p.level();
		Vec3 end = from.add(dir.scale(range));
		BlockHitResult wall = level.clip(new ClipContext(from, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
		if (wall.getType() != HitResult.Type.MISS) {
			end = wall.getLocation();
		}
		double len = from.distanceTo(end);
		if (particles) {
			Vfx.beam(level, from, from.add(dir.scale(len)), particle, width);
		}
		List<LivingEntity> found = new ArrayList<>();
		final Vec3 e2 = end;
		for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, new AABB(from, e2).inflate(width), x -> enemy(p, x))) {
			if (e.getBoundingBox().inflate(width / 2).clip(from, e2).isPresent()) {
				found.add(e);
			}
		}
		found.sort((a, b) -> Double.compare(a.distanceToSqr(from), b.distanceToSqr(from)));
		return found.size() > max ? found.subList(0, max) : found;
	}

	// ------------------------------------------------------------------ passives (melee hits)

	/** A player hit something in melee: Bleed, Life Steal, Fire Spirit, Shadow, Black Blessing Flame. */
	public static void onMelee(ServerPlayer p, LivingEntity target, float damage) {
		if (!enemy(p, target)) {
			return;
		}
		if (AbilityManager.tryPassive(p, "bleed")) {
			dot(p, target, v(p, "bleed", "DOT"), 0, v(p, "bleed", "DOT_DURATION"));
			bleed(target, v(p, "bleed", "DOT_DURATION"));
			burst((ServerLevel) p.level(), target.position(), ParticleTypes.DAMAGE_INDICATOR, 6, 0.3);
		}
		if (AbilityManager.tryPassive(p, "life_steal")) {
			p.heal((float) (damage * v(p, "life_steal", "HEAL") * AbilityManager.power(p)));
			Fx.hit(target);
		}
		if (AbilityManager.tryPassive(p, "fire_spirit")) {
			burn(p, target, "fire_spirit");
		}
		if (AbilityManager.isActive(p, "black_blessing_flame")) {
			dot(p, target, v(p, "black_blessing_flame", "DOT"), v(p, "black_blessing_flame", "TRUE_DOT"),
					v(p, "black_blessing_flame", "DOT_DURATION"));
			burst((ServerLevel) p.level(), target.position(), ParticleTypes.LARGE_SMOKE, 8, 0.3);
		}
		if (AbilityManager.tryPassive(p, "shadow")) {
			float mirror = (float) (damage * v(p, "shadow", "DAMAGE_MIRROR"));
			later(6, () -> {
				if (target.isAlive()) {
					AbilityManager.damage(p, target, mirror);
					burst((ServerLevel) p.level(), target.position(), ParticleTypes.SQUID_INK, 8, 0.3);
				}
			});
		}
	}

	// ------------------------------------------------------------------ shadows that use powers

	/**
	 * A shadow minion uses one of its owner's Shadow powers (Gloom or Shadow Jab) on a target: a weaker copy of the power (damage x factor)
	 * that starts at the shadow and costs the owner nothing extra (the shadows already cost energy every second). True when it was cast.
	 */
	public static boolean shadowCast(ServerPlayer owner, LivingEntity shadow, String skill, LivingEntity target, double factor) {
		ServerLevel level = (ServerLevel) owner.level();
		Vfx.skill = skill;
		switch (skill) {
			case "gloom" -> {
				Vec3 from = shadow.getEyePosition();
				Bolt b = bolt(owner, target.getEyePosition().subtract(from).normalize(), v(owner, skill, "RANGE"));
				b.pos = from;
				b.speed = 3.0;
				b.homing = target;
				b.particle = ParticleTypes.SQUID_INK;
				b.onHit = (e, at) -> {
					hit(owner, e, v(owner, skill, "DAMAGE") * factor, 0);
					dot(owner, e, v(owner, skill, "DOT") * factor, 0, v(owner, skill, "DOT_DURATION"));
					AbilityManager.status(e, null, MobEffects.DARKNESS, 60, 0);
				};
				sound(level, shadow.position(), SoundEvents.WARDEN_SONIC_CHARGE, 0.4F, 1.8F);
				return true;
			}
			case "shadow_jab" -> {
				int punches = 3;
				for (int i = 0; i < punches; i++) {
					later(1 + i * 3, () -> {
						if (target.isAlive()) {
							hit(owner, target, v(owner, skill, "DAMAGE") * factor / punches, 0);
							burst(level, target.position(), ParticleTypes.SQUID_INK, 4, 0.3);
						}
					});
				}
				dot(owner, target, v(owner, skill, "DOT") * factor, 0, v(owner, skill, "DOT_DURATION"));
				Fx.send(level, "jab_view", Fx.ZONE, target.getId(), owner.getId(), target.position(), null, target.getBbWidth(), 12);
				sound(level, shadow.position(), SoundEvents.PLAYER_ATTACK_STRONG, 0.5F, 1.4F);
				return true;
			}
			default -> {
				return false;
			}
		}
	}

	// ------------------------------------------------------------------ using

	public static boolean use(ServerPlayer p, String skill) {
		ServerLevel level = (ServerLevel) p.level();
		Vec3 look = Aim.look(p);
		switch (skill) {
			// ---------------- Void
			case "gloom" -> {
				// from level 30 on it becomes a volley: one shot more every few levels, each aimed at another mob in front
				dev.enderskills.data.EsSettings cfgG = dev.enderskills.data.EsSettings.get();
				int lvl = Progression.data(p).level(skill);
				int shots = 1;
				if (lvl >= cfgG.gloomVolleyLevel) {
					int span = Math.max(1, Math.min(50, dev.enderskills.dsl.SkillConfigs.maxLevel(skill)) - cfgG.gloomVolleyLevel);
					shots = 2 + (int) Math.round((cfgG.gloomMaxShots - 2) * Math.min(1.0, (lvl - cfgG.gloomVolleyLevel) / (double) span));
				}
				// at the top level it counts the mobs around you (every direction, within the range): one shot for each, no more, no less,
				// each going to its own mob and hitting it squarely (they home in); a single mob gets a single shot
				boolean smart = lvl >= Math.max(1, Math.min(50, dev.enderskills.dsl.SkillConfigs.maxLevel(skill)));
				List<LivingEntity> targets = new ArrayList<>(smart ? enemies(p, p.position(), v(p, skill, "RANGE")) : cone(p, v(p, skill, "RANGE"), 0.6));
				targets.sort((a, c) -> Double.compare(a.distanceToSqr(p), c.distanceToSqr(p)));
				if (smart) {
					shots = targets.isEmpty() ? 1 : Math.min(Math.max(1, cfgG.gloomSmartCap), targets.size());
				}
				for (int i = 0; i < shots; i++) {
					Vec3 dir = look;
					LivingEntity target = i < targets.size() ? targets.get(i) : null;
					if (target != null) {
						dir = target.getEyePosition().subtract(p.getEyePosition()).normalize();
					} else if (i > 0) {
						dir = look.yRot((float) Math.toRadians((i % 2 == 0 ? 1 : -1) * 7.0 * ((i + 1) / 2))).normalize();
					}
					Bolt b = bolt(p, dir, v(p, skill, "RANGE"));
					b.speed = 3.0;
					b.homing = target;
					b.particle = ParticleTypes.SQUID_INK;
					b.onHit = (e, at) -> {
						hit(p, e, v(p, skill, "DAMAGE"), 0);
						dot(p, e, v(p, skill, "DOT"), 0, v(p, skill, "DOT_DURATION"));
						AbilityManager.status(e, null, MobEffects.DARKNESS, 60, 0);
					};
				}
				sound(level, p.position(), SoundEvents.WARDEN_SONIC_CHARGE, 0.5F, 1.8F);
			}
			case "shadow_jab" -> {
				double range = v(p, skill, "RANGE");
				int duration = (int) v(p, skill, "DURATION");
				int hits = Math.max(1, duration / 3);
				boolean around = AbilityManager.jabAround(p); // high level: all around you, not only in front
				boolean top = AbilityManager.jabMax(p); // top level: shadow fists around every mob within the big radius
				dev.enderskills.data.EsSettings cfgJ = dev.enderskills.data.EsSettings.get();
				channel(p, duration, 3, () -> {
					List<LivingEntity> victims;
					if (top) {
						victims = new ArrayList<>(enemies(p, p.position().add(0, p.getBbHeight() * 0.5, 0), Math.max(range, cfgJ.shadowJabMaxRadius)));
						victims.sort((a, c) -> Double.compare(a.distanceToSqr(p), c.distanceToSqr(p)));
						if (victims.size() > Math.max(1, cfgJ.shadowJabMaxTargets)) {
							victims = victims.subList(0, Math.max(1, cfgJ.shadowJabMaxTargets));
						}
					} else {
						victims = around ? enemies(p, p.position().add(0, p.getBbHeight() * 0.5, 0), range) : cone(p, range, 0.6);
					}
					for (LivingEntity e : victims) {
						hit(p, e, v(p, skill, "DAMAGE") / hits, 0);
						dot(p, e, v(p, skill, "DOT"), 0, v(p, skill, "DOT_DURATION"));
						burst(level, e.position(), ParticleTypes.SQUID_INK, 4, 0.3);
						if (top) { // the clients draw small black arms punching this mob (kept alive by the refresh)
							Fx.send(level, "jab_view", Fx.ZONE, e.getId(), p.getId(), e.position(), null, e.getBbWidth(), 8);
						}
					}
					sound(level, p.position(), SoundEvents.PLAYER_ATTACK_STRONG, 0.6F, 1.4F);
				});
			}
			case "gas_cloud" -> {
				Bolt b = bolt(p, v(p, skill, "RANGE"));
				b.particle = ParticleTypes.SNEEZE;
				b.onEnd = at -> {
					double r = v(p, skill, "SIZE") / 2 * Math.max(0.1, dev.enderskills.data.EsSettings.get().gasCloudSize);
					int hold = (int) (20 * Math.max(0, dev.enderskills.data.EsSettings.get().gasCloudHoldSeconds));
					Shapes.send(level, Shapes.CLOUD, at, r, r, null, Shapes.color(skill, 0x7A3CC8), (int) Math.max(40, v(p, skill, "DURATION")), -1);
					for (LivingEntity e : enemies(p, at, r)) {
						hit(p, e, v(p, skill, "DAMAGE"), 0);
					}
					zone(p, at, r, (int) Math.max(40, v(p, skill, "DURATION")), 10, ParticleTypes.SNEEZE, e -> {
						if (!e.hasEffect(dev.enderskills.registry.ModEffects.GASSED) && !e.hasEffect(MobEffects.POISON)) {
							dot(p, e, v(p, skill, "DOT"), 0, v(p, skill, "DOT_DURATION"));
							AbilityManager.status(e, dev.enderskills.registry.ModEffects.GASSED, MobEffects.POISON, (int) v(p, skill, "DOT_DURATION"), 0);
							// caught in the cloud: held in place and blinded for a moment
							if (hold > 0) {
								AbilityManager.status(e, dev.enderskills.registry.ModEffects.ROOTED, MobEffects.SLOWNESS, hold, 10);
								AbilityManager.status(e, null, MobEffects.BLINDNESS, hold + 20, 0);
								if (e instanceof net.minecraft.world.entity.Mob mob) {
									mob.setTarget(null);
								}
							}
						}
					});
					sound(level, at, SoundEvents.GENERIC_EXPLODE.value(), 0.6F, 1.6F);
				};
			}
			case "grasp" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				dev.enderskills.data.EsSettings cfgGr = dev.enderskills.data.EsSettings.get();
				zone(p, at, v(p, skill, "SIZE") / 2, (int) v(p, skill, "DURATION"), 10, ParticleTypes.SCULK_SOUL, e -> {
					// held by the arms: paralyzed, withering, and the clients draw the arms around this one (kept alive by the refresh)
					AbilityManager.status(e, dev.enderskills.registry.ModEffects.ROOTED, MobEffects.SLOWNESS, 15, 10);
					AbilityManager.stun(e, 16);
					AbilityManager.status(e, null, MobEffects.WITHER, 30, 1);
					HELD.compute(e, (k, old) -> new Held(old != null ? old.anchor() : e.position(), now + 14)); // pinned right where it was caught: in the air, on water, anywhere
					if (e instanceof net.minecraft.world.entity.Mob held) { // a held mob does not attack anyone
						held.setTarget(null);
						held.getNavigation().stop();
					}
					Fx.send(level, "grasp_view", Fx.ZONE, e.getId(), p.getId(), e.position(), null, e.getBbWidth(), 14);
					e.setDeltaMovement(0, Math.min(0, e.getDeltaMovement().y), 0);
					if (now % 20 == 0) {
						dot(p, e, v(p, skill, "DOT"), 0, v(p, skill, "DOT_DURATION"));
					}
				}, Math.max(1.0, cfgGr.graspUp), Math.max(1.0, cfgGr.graspDown));
				sound(level, at, SoundEvents.SCULK_SHRIEKER_SHRIEK, 0.6F, 0.8F);
			}
			case "black_hole" -> {
				dev.enderskills.data.EsSettings cfgB = dev.enderskills.data.EsSettings.get();
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE")).add(0, 1.0, 0);
				double r = v(p, skill, "SIZE") * Math.max(0.1, cfgB.blackHoleSize) + holeBonus(p, skill);
				double reach = r * Math.max(1.0, cfgB.blackHolePullRange); // it pulls and hurts farther than it looks
				int life = (int) (v(p, skill, "DURATION") * Math.max(0.1, cfgB.blackHoleDuration));
				int total = (int) Math.max(1, life * Math.max(0.1, cfgB.areaDurationMultiplier));
				lastHoleTicks = total;
				// at the last level the hole is black and white; below it, purple with a galaxy (dir.x / the effect id say which)
				int capB = Math.max(1, Math.min(50, dev.enderskills.dsl.SkillConfigs.maxLevel(skill)));
				boolean top = Progression.data(p).level(skill) >= capB;
				Shapes.send(level, Shapes.BLACK_HOLE, at, Math.max(0.8, r * 0.3), r, new Vec3(top ? 1 : 0, 0, 0), Shapes.color(skill, 0x8A3CFF), total, -1);
				for (LivingEntity e : enemies(p, at, reach)) {
					hit(p, e, v(p, skill, "DAMAGE"), 0);
					dot(p, e, v(p, skill, "DOT"), 0, v(p, skill, "DOT_DURATION"));
				}
				Fx.zoneId = top ? 1 : 0;
				try {
					zone(p, at, r, total, 20, ParticleTypes.REVERSE_PORTAL, e -> { // the same life as the pull and the crater
					});
				} finally {
					Fx.zoneId = 0;
				}
				// every tick: pulls everything around (mobs, items, xp, arrows) and, with "destroy the environment", rips blocks out of the ground
				double damage = v(p, skill, "DAMAGE");
				int[] age = {0, total};
				List<net.minecraft.world.entity.item.FallingBlockEntity> bag = new ArrayList<>();
				channel(p, total, 1, () -> blackHoleTick(p, level, at, reach, r, damage, age, bag, age[0] >= total - 2));
				sound(level, at, SoundEvents.END_PORTAL_SPAWN, 0.6F, 0.5F);
				later(total, () -> Environment.blast(level, at, Math.min(20.0, reach * 0.8))); // collapses and tears the ground
			}
			// ---------------- Blood
			case "blood_pool" -> {
				Vec3 at = AbilityManager.aim(level, p, 8);
				double pool = v(p, skill, "POOL_RANGE") / 2 * Math.max(0.1, dev.enderskills.data.EsSettings.get().bloodPoolSize);
				int poolTicks = (int) (v(p, skill, "POOL_DURATION") * Math.max(0.1, dev.enderskills.data.EsSettings.get().areaDurationMultiplier));
				Environment.spill(level, at, pool, dev.enderskills.registry.ModContent.BLOOD, poolTicks); // an irregular spill that follows the ground
				zone(p, at, pool, (int) v(p, skill, "POOL_DURATION"), 20, ParticleTypes.DAMAGE_INDICATOR,
						e -> {
							dot(p, e, v(p, skill, "DOT") / Math.max(1, v(p, skill, "DOT_DURATION") / 20), 0, 20);
							bleed(e, 30);
						});
				sound(level, at, SoundEvents.HONEY_BLOCK_SLIDE, 1.0F, 0.6F);
			}
			case "contaminate" -> {
				Bolt b = bolt(p, v(p, skill, "RANGE"));
				b.particle = ParticleTypes.DAMAGE_INDICATOR;
				b.onHit = (e, at) -> {
					hit(p, e, v(p, skill, "DAMAGE"), 0);
					dot(p, e, v(p, skill, "DOT"), 0, v(p, skill, "DURATION"));
					bleed(e, v(p, skill, "DURATION"));
				};
				sound(level, p.position(), SoundEvents.LLAMA_SPIT, 1.0F, 0.8F);
			}
			case "syphon" -> {
				LivingEntity t = AbilityManager.lookTarget(p, v(p, skill, "RANGE"));
				if (t == null || !enemy(p, t)) {
					return false;
				}
				float amount = (float) (t.getMaxHealth() * v(p, skill, "HEAL") * AbilityManager.power(p));
				amount = Math.min(amount, t.getHealth());
				AbilityManager.damage(p, t, amount);
				p.heal(amount);
				beam(p, t.getEyePosition(), p.getEyePosition().subtract(t.getEyePosition()).normalize(),
						t.distanceTo(p), 0.2, 0, ParticleTypes.DAMAGE_INDICATOR);
				sound(level, p.position(), SoundEvents.WITCH_DRINK, 1.0F, 0.6F);
			}
			case "sacrifice" -> {
				float cost = (float) (p.getMaxHealth() * v(p, skill, "HEAL"));
				if (p.getHealth() <= cost + 1) {
					return false;
				}
				p.setHealth(p.getHealth() - cost);
				AbilityManager.setActive(p, skill, (int) v(p, skill, "DURATION"));
				burst(level, p.position(), ParticleTypes.DAMAGE_INDICATOR, 20, 0.5);
				sound(level, p.position(), SoundEvents.WITHER_SPAWN, 0.4F, 1.6F);
			}
			// ---------------- Wind
			case "slash" -> {
				Bolt b = bolt(p, look, v(p, skill, "RANGE")); // follows where you look, up and down too: flying enemies can be hit
				b.radius = v(p, skill, "SIZE") / 2;
				b.pierce = 99;
				b.speed = 1.2;
				b.particle = ParticleTypes.SWEEP_ATTACK;
				b.onHit = (e, at) -> hit(p, e, v(p, skill, "DAMAGE"), 0);
				sound(level, p.position(), SoundEvents.PLAYER_ATTACK_SWEEP, 1.0F, 1.2F);
			}
			case "push", "pull" -> {
				Bolt b = bolt(p, v(p, skill, "RANGE"));
				b.radius = skill.equals("push") ? v(p, skill, "SIZE") / 2 : 0.5;
				b.speed = 2.0;
				b.particle = ParticleTypes.GUST;
				b.onHit = (e, at) -> {
					Vec3 d = e.position().subtract(p.position()).normalize();
					if (skill.equals("push")) {
						double f = v(p, skill, "FORCE") * 0.12;
						e.setDeltaMovement(d.x * f, 0.4, d.z * f);
					} else {
						double dist = e.distanceTo(p);
						e.setDeltaMovement(-d.x * dist * 0.18, 0.35, -d.z * dist * 0.18);
					}
					e.hurtMarked = true;
					AbilityManager.stun(e, (int) v(p, skill, "STUN"));
				};
				sound(level, p.position(), SoundEvents.BREEZE_SHOOT, 1.0F, skill.equals("push") ? 1.0F : 1.5F);
			}
			case "crush" -> {
				Bolt b = bolt(p, v(p, skill, "RANGE"));
				b.speed = 1.6;
				b.particle = ParticleTypes.GUST;
				b.onEnd = at -> {
					for (LivingEntity e : enemies(p, at, v(p, skill, "SIZE") / 2)) {
						hit(p, e, v(p, skill, "DAMAGE"), 0);
						AbilityManager.stun(e, 20);
					}
					sound(level, at, SoundEvents.WIND_CHARGE_BURST.value(), 1.0F, 0.7F);
				};
				b.onHit = (e, at) -> b.left = 0;
			}
			case "updraft" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				boolean any = false;
				for (LivingEntity e : enemies(p, at, v(p, skill, "SIZE") / 2 + 0.5)) {
					e.setDeltaMovement(e.getDeltaMovement().x, v(p, skill, "FORCE") * 0.06, e.getDeltaMovement().z);
					e.hurtMarked = true;
					any = true;
				}
				burst(level, at, ParticleTypes.GUST, 6, v(p, skill, "SIZE") / 2);
				// a column of air that rises for about a second and a half: streaks of cloud and ash going up, thicker at the base
				double ur = Math.max(0.8, v(p, skill, "SIZE") / 2);
				double uh = Math.max(5.0, v(p, skill, "FORCE") * 0.5 + 4.0);
				channel(p, 30, 1, () -> {
					for (int i = 0; i < 7; i++) {
						double a = level.getRandom().nextDouble() * Math.PI * 2;
						double d = Math.sqrt(level.getRandom().nextDouble()) * ur;
						double y = level.getRandom().nextDouble() * uh * 0.35;
						level.sendParticles(ParticleTypes.CLOUD, at.x + Math.cos(a) * d, at.y + 0.1 + y, at.z + Math.sin(a) * d, 0,
								0.0, 0.35 + level.getRandom().nextDouble() * 0.35, 0.0, 1.0);
					}
					for (int i = 0; i < 3; i++) {
						double a = level.getRandom().nextDouble() * Math.PI * 2;
						level.sendParticles(ParticleTypes.WHITE_ASH, at.x + Math.cos(a) * ur, at.y + 0.2, at.z + Math.sin(a) * ur, 0, 0.0, 0.5, 0.0, 1.0);
					}
					level.sendParticles(ParticleTypes.GUST, at.x, at.y + 0.5 + level.getRandom().nextDouble() * 2.0, at.z, 1, ur * 0.4, 0.2, ur * 0.4, 0.0);
				});
				sound(level, at, SoundEvents.BREEZE_JUMP, 1.0F, 0.8F);
				return any || true;
			}
			case "suffocate" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				double r = v(p, skill, "SIZE") / 2;
				for (LivingEntity e : enemies(p, at, r)) {
					hit(p, e, v(p, skill, "DAMAGE"), 0);
				}
				zone(p, at, r, (int) v(p, skill, "DURATION"), 10, ParticleTypes.WHITE_ASH, e -> {
					e.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 15, 5, false, false, true));
					e.setAirSupply(Math.max(0, e.getAirSupply() - 30));
					if (now % 20 == 0) {
						dot(p, e, v(p, skill, "DOT"), 0, v(p, skill, "DOT_DURATION"));
					}
				});
				sound(level, at, SoundEvents.BREEZE_INHALE, 1.0F, 0.6F);
			}
			// ---------------- Fire
			case "flaming_breath" -> {
				double range = v(p, skill, "RANGE");
				channel(p, (int) Math.max(10, v(p, skill, "DURATION") * Math.max(0.1, dev.enderskills.data.EsSettings.get().breathDurationMultiplier)), 2, () -> {
					Vec3 eye = p.getEyePosition();
					Vec3 l = Aim.look(p);
					level.sendParticles(ParticleTypes.FLAME, eye.x + l.x, eye.y + l.y - 0.2, eye.z + l.z, 8, 0.1, 0.1, 0.1, 0.0);
					for (int i = 1; i <= 6; i++) {
						Vec3 at = eye.add(l.scale(range * i / 6.0));
						level.sendParticles(ParticleTypes.FLAME, at.x, at.y - 0.2, at.z, 2, 0.2 * i / 3, 0.2 * i / 3, 0.2 * i / 3, 0.01);
					}
					for (LivingEntity e : cone(p, range + 1, 0.7)) {
						if (e.getRemainingFireTicks() <= 0) {
							burn(p, e, skill);
						}
					}
					if (now % 4 == 0) {
						// flames on the ground (and on the face of what it hits) everywhere the breath touches, up to where it stops
						BlockHitResult stop = level.clip(new ClipContext(eye, eye.add(l.scale(range)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
						double reach = stop.getType() == HitResult.Type.MISS ? range : eye.distanceTo(stop.getLocation());
						int life = 20 * Math.max(1, dev.enderskills.data.EsSettings.get().environmentSeconds);
						for (int i = 1; i <= 8; i++) {
							double wide = 0.25 * i / 4.0;
							Vec3 at = eye.add(l.scale(reach * i / 8.0)).add((level.getRandom().nextDouble() - 0.5) * wide, 0, (level.getRandom().nextDouble() - 0.5) * wide);
							Environment.place(level, net.minecraft.core.BlockPos.containing(at), dev.enderskills.registry.ModContent.FLAME, life);
						}
						if (stop.getType() != HitResult.Type.MISS) {
							Environment.place(level, stop.getBlockPos().relative(stop.getDirection()), dev.enderskills.registry.ModContent.FLAME, life);
						}
					}
				});
				sound(level, p.position(), SoundEvents.BLAZE_SHOOT, 1.0F, 0.8F);
			}
			case "flaming_rain" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				double r = v(p, skill, "SIZE") / 2;
				double rainH = rainHeight(p, skill);
				Shapes.send(level, Shapes.FIRE_RAIN, at, r, rainH, null, Shapes.color(skill, 0xFFB030), (int) v(p, skill, "DURATION"), -1);
				zone(p, at, r, (int) v(p, skill, "DURATION"), 10, ParticleTypes.LAVA, e -> {
					if (e.getRemainingFireTicks() <= 0) {
						burn(p, e, skill);
					}
				}, rainH);
				dev.enderskills.data.EsSettings cfgR = dev.enderskills.data.EsSettings.get();
				channel(p, (int) v(p, skill, "DURATION"), 2, () -> {
					// little balls of fire that fall from the sky and light a fire where they land (the setting can switch the fire off)
					double expected = Math.max(0, cfgR.flamingRainBalls) / 10.0;
					int balls = (int) expected + (level.getRandom().nextDouble() < expected - (int) expected ? 1 : 0);
					for (int k = 0; k < balls; k++) {
						double a = level.getRandom().nextDouble() * Math.PI * 2;
						double d = Math.sqrt(level.getRandom().nextDouble()) * r;
						double bx = at.x + Math.cos(a) * d;
						double bz = at.z + Math.sin(a) * d;
						BlockHitResult ground = level.clip(new ClipContext(new Vec3(bx, at.y + 8, bz), new Vec3(bx, at.y - 10, bz), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
						if (ground.getType() == HitResult.Type.MISS) {
							continue;
						}
						Vec3 land = ground.getLocation();
						Vec3 from = new Vec3(bx, land.y + Math.min(rainH, 24.0) + 4.0, bz);
						int fall = (int) Math.max(4, Math.ceil((from.y - land.y) / 0.9));
						Fx.send(level, "rain_ball", Fx.ZONE, 0, p.getId(), from, land, 1.0, fall);
						later(fall, () -> {
							if (cfgR.flamingRainBallsFire) {
								int life = 20 * Math.max(1, cfgR.environmentSeconds);
								Environment.place(level, net.minecraft.core.BlockPos.containing(land.x, land.y + 0.05, land.z), dev.enderskills.registry.ModContent.FLAME, life);
								for (LivingEntity e : enemies(p, land, 1.6)) {
									if (e.getRemainingFireTicks() <= 0) {
										burn(p, e, skill);
									}
								}
							}
							level.sendParticles(ParticleTypes.FLAME, land.x, land.y + 0.1, land.z, 6, 0.2, 0.05, 0.2, 0.04);
						});
					}
					level.sendParticles(ParticleTypes.FALLING_LAVA, at.x, at.y + Math.min(rainH, 24.0), at.z, 6, r / 2, 0.2, r / 2, 0);
					if (now % 10 == 0) {
						Environment.spread(level, at, r, dev.enderskills.registry.ModContent.FLAME, 3, 20 * Math.max(1, dev.enderskills.data.EsSettings.get().environmentSeconds));
					}
				});
				sound(level, at, SoundEvents.FIRECHARGE_USE, 1.0F, 0.6F);
			}
			case "focus_flame" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				double r = Math.max(1.0, v(p, skill, "SIZE") / 2);
				Set<LivingEntity> damaged = new HashSet<>();
				zone(p, at, r, (int) v(p, skill, "DURATION"), 5, ParticleTypes.FLAME, e -> {
					if (damaged.add(e)) {
						hit(p, e, v(p, skill, "DAMAGE"), 0);
					}
					if (e.getRemainingFireTicks() <= 0) {
						burn(p, e, skill);
					}
				});
				channel(p, (int) v(p, skill, "DURATION"), 2, () -> {
					if (now % 10 == 0) {
						Environment.spread(level, at, r, dev.enderskills.registry.ModContent.FLAME, 2, 20 * Math.max(1, dev.enderskills.data.EsSettings.get().environmentSeconds));
					}
					for (int y = 0; y < 8; y++) {
						double a = now * 0.4 + y;
						level.sendParticles(ParticleTypes.FLAME, at.x + Math.cos(a) * r, at.y + y * 0.6, at.z + Math.sin(a) * r, 1, 0, 0, 0, 0);
					}
				});
				sound(level, at, SoundEvents.BLAZE_SHOOT, 1.0F, 0.5F);
			}
			case "fireball" -> {
				Bolt b = bolt(p, v(p, skill, "RANGE"));
				b.particle = ParticleTypes.FLAME;
				b.speed = 1.4;
				b.onHit = (e, at) -> b.left = 0;
				b.onEnd = at -> {
					for (LivingEntity e : enemies(p, at, v(p, skill, "SIZE") / 2 + 0.5)) {
						hit(p, e, v(p, skill, "DAMAGE"), 0);
						burn(p, e, skill);
					}
					burst(level, at, ParticleTypes.EXPLOSION, 3, v(p, skill, "SIZE") / 3);
					Shapes.send(level, Shapes.SPHERE, at, v(p, skill, "SIZE") / 2 + 0.5, 0, null, Shapes.color(skill, 0xFF8A2A), 8, -1);
					sound(level, at, SoundEvents.GENERIC_EXPLODE.value(), 0.8F, 1.2F);
					Environment.blast(level, at, v(p, skill, "SIZE") / 3);
				};
				sound(level, p.position(), SoundEvents.BLAZE_SHOOT, 1.0F, 1.0F);
			}
			case "explode" -> {
				double r = v(p, skill, "RANGE");
				for (LivingEntity e : enemies(p, p.position(), r)) {
					hit(p, e, v(p, skill, "DAMAGE"), 0);
					burn(p, e, skill);
					Vec3 d = e.position().subtract(p.position()).normalize();
					e.setDeltaMovement(d.x * 1.2, 0.6, d.z * 1.2);
					e.hurtMarked = true;
				}
				burst(level, p.position(), ParticleTypes.EXPLOSION_EMITTER, 1, 0);
				Shapes.send(level, Shapes.SPHERE, p.position().add(0, 1, 0), r, 0, null, Shapes.color(skill, 0xFF6A1A), 12, -1);
				burst(level, p.position(), ParticleTypes.FLAME, 80, r / 2);
				sound(level, p.position(), SoundEvents.GENERIC_EXPLODE.value(), 1.5F, 0.8F);
				Environment.blast(level, p.position().add(0, -0.5, 0), r * 0.5);
				Environment.spread(level, p.position(), Math.min(r, 12.0) * 0.8, dev.enderskills.registry.ModContent.FLAME, 14,
						20 * Math.max(1, dev.enderskills.data.EsSettings.get().environmentSeconds));
			}
			// ---------------- Light
			case "radiant_ray" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				double r = v(p, skill, "SIZE") / 2 + 0.5;
				later((int) Math.max(5, v(p, skill, "DURATION")), () -> {
					Shapes.send(level, Shapes.BEAM_UP, at, r, 28, null, Shapes.color(skill, 0x8FEAFF), 16, -1);
					for (double y = 0; y < 12; y += 0.5) {
						level.sendParticles(ParticleTypes.END_ROD, at.x, at.y + y, at.z, 2, r / 3, 0.1, r / 3, 0);
					}
					for (LivingEntity e : enemies(p, at, r)) {
						hit(p, e, v(p, skill, "DAMAGE"), 0);
						glow(p, e);
					}
					sound(level, at, SoundEvents.BEACON_DEACTIVATE, 1.0F, 1.8F);
				});
				level.sendParticles(ParticleTypes.END_ROD, at.x, at.y + 0.2, at.z, 10, r / 2, 0.05, r / 2, 0);
			}
			case "lumen_wave" -> {
				Bolt b = bolt(p, look, v(p, skill, "RANGE")); // follows where you look, up and down too
				b.radius = v(p, skill, "SIZE");
				b.pierce = 99;
				b.particle = ParticleTypes.END_ROD;
				b.onHit = (e, at) -> {
					hit(p, e, v(p, skill, "DAMAGE"), 0);
					e.setDeltaMovement(e.getDeltaMovement().x, v(p, skill, "FORCE") * 0.1, e.getDeltaMovement().z);
					e.hurtMarked = true;
					AbilityManager.stun(e, (int) v(p, skill, "STUN"));
					glow(p, e);
				};
				sound(level, p.position(), SoundEvents.AMETHYST_BLOCK_RESONATE, 1.0F, 1.4F);
			}
			case "gleam_flash" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				double r = v(p, skill, "SIZE") / 2;
				channel(p, (int) v(p, skill, "DELAY"), 4, () -> level.sendParticles(ParticleTypes.END_ROD, at.x, at.y + 0.3, at.z, 4, r / 2, 0.1, r / 2, 0));
				later((int) v(p, skill, "DELAY"), () -> {
					for (LivingEntity e : enemies(p, at, r)) {
						hit(p, e, v(p, skill, "DAMAGE"), 0);
						AbilityManager.status(e, null, MobEffects.BLINDNESS, 40, 0);
						glow(p, e);
					}
					burst(level, at, ParticleTypes.FIREWORK, 30, 0.6);
					Shapes.send(level, Shapes.SPHERE, at, r, 0, null, Shapes.color(skill, 0xFFFBE0), 7, -1);
					burst(level, at, ParticleTypes.END_ROD, 40, r / 2);
					sound(level, at, SoundEvents.FIREWORK_ROCKET_BLAST, 1.0F, 1.2F);
				});
			}
			case "solar_lance" -> {
				Shapes.send(level, Shapes.BEAM_LINE, p.getEyePosition().add(0, -0.2, 0), Math.max(0.25, v(p, skill, "SIZE") / 4), v(p, skill, "RANGE"),
						look, Shapes.color(skill, 0xFFE38A), 10, -1);
				for (LivingEntity e : beam(p, p.getEyePosition(), look, v(p, skill, "RANGE"), v(p, skill, "SIZE") / 2,
						(int) v(p, skill, "PIERCING"), ParticleTypes.END_ROD)) {
					hit(p, e, v(p, skill, "DAMAGE"), 0);
					glow(p, e);
				}
				sound(level, p.position(), SoundEvents.TRIDENT_THUNDER.value(), 0.6F, 1.8F);
			}
			case "barrage_wisps" -> {
				LivingEntity target = AbilityManager.lookTarget(p, v(p, skill, "RANGE"));
				int amount = (int) v(p, skill, "AMOUNT");
				for (int i = 0; i < amount; i++) {
					double spread = (i - (amount - 1) / 2.0) * 0.25;
					Vec3 dir = look.yRot((float) spread).add(0, 0.4, 0);
					Bolt b = bolt(p, dir, v(p, skill, "RANGE") + 8);
					b.speed = 0.4;
					b.wait = 20;
					b.homing = target;
					b.radius = v(p, skill, "SIZE") / 2;
					b.particle = ParticleTypes.END_ROD;
					b.onHit = (e, at) -> {
						hit(p, e, v(p, skill, "DAMAGE"), 0);
						glow(p, e);
						b.left = 0;
					};
				}
				sound(level, p.position(), SoundEvents.ALLAY_THROW, 1.0F, 1.2F);
			}
			case "final_flash" -> {
				int delay = (int) v(p, skill, "DELAY");
				channel(p, delay, 2, () -> {
					Vec3 eye = p.getEyePosition().add(Aim.look(p));
					level.sendParticles(ParticleTypes.END_ROD, eye.x, eye.y, eye.z, 4, 0.3, 0.3, 0.3, 0.02);
				});
				sound(level, p.position(), SoundEvents.BEACON_POWER_SELECT, 1.0F, 0.6F);
				dev.enderskills.data.EsSettings flashCfg = dev.enderskills.data.EsSettings.get();
				double flashSize = Math.max(0.3, flashCfg.finalFlashSize);
				double flashPower = Math.max(0.1, flashCfg.finalFlashPower);
				later(delay, () -> {
					sound(level, p.position(), SoundEvents.BEACON_ACTIVATE, 1.5F, 1.8F);
					// the beam is constant: the clients draw it every frame from the caster's aim (no particle shots any more); the damage
					// is every 5 ticks. The simple 3D look (not the original one) is refreshed every 2 ticks so it never blinks.
					channel(p, (int) v(p, skill, "DURATION"), 1, () -> {
						if ((now & 1) == 0) {
							// the caster's id: the clients draw this beam from the caster's aim every frame (it follows where you look)
							Shapes.send(level, Shapes.BEAM_LINE, p.getEyePosition().add(0, -0.2, 0), v(p, skill, "SIZE") / 3 * flashSize, v(p, skill, "RANGE"),
									Aim.look(p), Shapes.color(skill, 0xFFF6C8), 5, p.getId());
						}
						if (now % 5 != 0) {
							return;
						}
						for (LivingEntity e : beam(p, p.getEyePosition(), Aim.look(p), v(p, skill, "RANGE"),
								v(p, skill, "SIZE") / 2 * flashSize, 99, ParticleTypes.END_ROD, false)) {
							hit(p, e, v(p, skill, "DOT") / 4 * flashPower, 0);
							glow(p, e);
						}
					});
				});
			}
			// ---------------- Black Flame
			case "black_flame_ball", "black_raging_flame_ball" -> {
				boolean raging = skill.equals("black_raging_flame_ball");
				Bolt b = bolt(p, v(p, skill, "RANGE"));
				b.particle = ParticleTypes.LARGE_SMOKE;
				b.radius = raging ? 1.0 : 0.6;
				b.onHit = (e, at) -> b.left = 0;
				b.onEnd = at -> {
					double r = v(p, skill, "SIZE") / 2 + 0.5;
					for (LivingEntity e : enemies(p, at, r)) {
						hit(p, e, v(p, skill, "DAMAGE"), v(p, skill, "TRUE_DAMAGE"));
						dot(p, e, v(p, skill, "DOT"), v(p, skill, "TRUE_DOT"), v(p, skill, "DOT_DURATION"));
					}
					burst(level, at, ParticleTypes.LARGE_SMOKE, raging ? 120 : 30, r / 2);
					Shapes.send(level, Shapes.SPHERE, at, r, 0, null, Shapes.color(skill, 0x1E1E24), raging ? 14 : 8, -1);
					sound(level, at, SoundEvents.GENERIC_EXPLODE.value(), raging ? 1.2F : 0.6F, 0.7F);
					if (raging) {
						zone(p, at, r, (int) v(p, skill, "DURATION"), 20, ParticleTypes.LARGE_SMOKE,
								e -> dot(p, e, v(p, skill, "DOT"), v(p, skill, "TRUE_DOT"), v(p, skill, "DOT_DURATION")));
					}
				};
				sound(level, p.position(), SoundEvents.BLAZE_SHOOT, 1.0F, 0.5F);
			}
			case "black_scouring_flame" -> {
				int amount = (int) v(p, skill, "AMOUNT");
				for (int i = 0; i < amount; i++) {
					double angle = (i - (amount - 1) / 2.0) * 0.22;
					int index = i;
					later(1 + (int) (v(p, skill, "INTERVAL") * index / 2), () -> blackBolt(p, skill, look.yRot((float) angle)));
				}
				sound(level, p.position(), SoundEvents.BLAZE_SHOOT, 1.0F, 0.4F);
			}
			case "black_volley_flame" -> {
				int every = (int) Math.max(2, v(p, skill, "INTERVAL"));
				channel(p, (int) (v(p, skill, "DURATION") * Math.max(0.1, dev.enderskills.data.EsSettings.get().breathDurationMultiplier)), every, () -> {
					blackBolt(p, skill, Aim.look(p));
					sound(level, p.position(), SoundEvents.BLAZE_SHOOT, 0.5F, 1.4F);
				});
			}
			case "black_blessing_flame" -> {
				int blessing = (int) Math.max(60, v(p, skill, "DURATION") * 10);
				AbilityManager.setActive(p, skill, blessing);
				Shapes.onPlayer(p, Shapes.RUNES_BLACK, blessing, AbilityManager.runeRings(p, skill), true);
				burst(level, p.position(), ParticleTypes.LARGE_SMOKE, 40, 0.5);
				Environment.spread(level, p.position(), 2.0, dev.enderskills.registry.ModContent.BLACK_FIRE, 4,
						20 * Math.max(1, dev.enderskills.data.EsSettings.get().environmentSeconds));
				sound(level, p.position(), SoundEvents.SOUL_ESCAPE.value(), 1.0F, 0.6F);
			}
			case "black_flare_flame" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				double r = v(p, skill, "SIZE") / 4;
				int delay = (int) v(p, skill, "DELAY");
				channel(p, delay, 2, () -> level.sendParticles(ParticleTypes.LARGE_SMOKE, at.x, at.y + 0.3, at.z, 10, r / 2, 0.1, r / 2, 0.02));
				later(delay, () -> {
					for (LivingEntity e : enemies(p, at, r)) {
						hit(p, e, v(p, skill, "DAMAGE"), v(p, skill, "TRUE_DAMAGE"));
						dot(p, e, v(p, skill, "DOT"), v(p, skill, "TRUE_DOT"), v(p, skill, "DOT_DURATION"));
					}
					burst(level, at, ParticleTypes.EXPLOSION_EMITTER, 1, 0);
					Shapes.send(level, Shapes.SPHERE, at, r, 0, null, Shapes.color(skill, 0x1E1E24), 16, -1);
					burst(level, at, ParticleTypes.LARGE_SMOKE, 200, r / 2);
					Environment.spread(level, at, Math.min(r, 12.0), dev.enderskills.registry.ModContent.BLACK_FIRE, 14,
							20 * Math.max(1, dev.enderskills.data.EsSettings.get().environmentSeconds));
					sound(level, at, SoundEvents.GENERIC_EXPLODE.value(), 2.0F, 0.5F);
				});
			}
			default -> {
				return false;
			}
		}
		return true;
	}

	private static void blackBolt(ServerPlayer p, String skill, Vec3 dir) {
		Bolt b = bolt(p, dir, v(p, skill, "RANGE"));
		b.particle = ParticleTypes.LARGE_SMOKE;
		b.speed = 1.8;
		b.onHit = (e, at) -> {
			hit(p, e, v(p, skill, "DAMAGE"), v(p, skill, "TRUE_DAMAGE"));
			dot(p, e, v(p, skill, "DOT"), v(p, skill, "TRUE_DOT"), v(p, skill, "DOT_DURATION"));
			b.left = 0;
		};
	}

	// ------------------------------------------------------------------ tick

	/** Black Hole blocks found floating after a long absence: {entity, tick they act}. */
	private static final List<Object[]> STRAY = new ArrayList<>();

	/** A flying block of a Black Hole loaded from the save (its hole is long gone): it vanishes or falls after a moment. */
	public static void strayHoleBlock(net.minecraft.world.entity.item.FallingBlockEntity fb) {
		STRAY.add(new Object[] {fb, now + (int) (20 * Math.max(0.0, dev.enderskills.data.EsSettings.get().blackHoleLeftoverSeconds))});
	}

	static void tick(int tick) {
		now = tick;
		if (!HELD.isEmpty()) {
			// every tick: what Grasp holds stays exactly where it is (flying mobs too: their own movement would carry them out)
			for (java.util.Iterator<java.util.Map.Entry<LivingEntity, Held>> it = HELD.entrySet().iterator(); it.hasNext();) {
				java.util.Map.Entry<LivingEntity, Held> h = it.next();
				LivingEntity held = h.getKey();
				if (h.getValue().until() < now || !held.isAlive()) {
					it.remove();
					continue;
				}
				Vec3 a = h.getValue().anchor();
				held.setDeltaMovement(0, 0, 0);
				if (held.distanceToSqr(a) > 0.0025) {
					held.teleportTo(a.x, a.y, a.z);
				}
			}
		}
		collapseTick();
		Environment.tick();
		if (!STRAY.isEmpty()) {
			for (Iterator<Object[]> it = STRAY.iterator(); it.hasNext();) {
				Object[] s = it.next();
				net.minecraft.world.entity.item.FallingBlockEntity fb = (net.minecraft.world.entity.item.FallingBlockEntity) s[0];
				if (!fb.isAlive()) {
					it.remove();
				} else if (now >= (Integer) s[1]) {
					if (dev.enderskills.data.EsSettings.get().blackHoleLeftover == dev.enderskills.data.EsSettings.HoleBlocks.DROP) {
						fb.setNoGravity(false);
						fb.noPhysics = false;
						fb.setDeltaMovement(fb.getDeltaMovement().scale(0.2));
						fb.hurtMarked = true;
					} else {
						fb.discard();
					}
					it.remove();
				}
			}
		}
		BOLTS.addAll(NEW_BOLTS);
		NEW_BOLTS.clear();
		for (Iterator<Bolt> it = BOLTS.iterator(); it.hasNext();) {
			Bolt b = it.next();
			Vfx.skill = b.skill;
			if (!b.owner.isAlive() || b.owner.level() != b.level) {
				Fx.boltEnd(b.level, b.skill, b, b.pos);
				it.remove();
				continue;
			}
			Fx.bolt(b.level, b.skill, b, b.pos, b.dir.scale(b.speed), b.radius);
			if (b.wait > 0) {
				b.wait--;
				b.pos = b.pos.add(b.dir.scale(b.speed * 0.3));
				b.level.sendParticles(b.particle, b.pos.x, b.pos.y, b.pos.z, 1, 0, 0, 0, 0);
				continue;
			}
			if (b.homing != null && b.homing.isAlive()) {
				b.dir = b.homing.getEyePosition().subtract(b.pos).normalize();
				if (!b.skill.equals("gloom")) {
					b.speed = 1.0; // Gloom shots stay fast, like a shot
				}
			}
			if (!step(b)) {
				Fx.boltEnd(b.level, b.skill, b, b.pos);
				if (b.skill.startsWith("black_")) {
					Environment.spread(b.level, b.pos, 1.5, dev.enderskills.registry.ModContent.BLACK_FIRE, 3,
							20 * Math.max(1, dev.enderskills.data.EsSettings.get().environmentSeconds));
				} else if (b.skill.equals("fireball")) {
					Environment.spread(b.level, b.pos, 2.0, dev.enderskills.registry.ModContent.FLAME, 5,
							20 * Math.max(1, dev.enderskills.data.EsSettings.get().environmentSeconds));
				}
				b.onEnd.accept(b.pos);
				it.remove();
			}
		}
		DELAYED.removeIf(d -> {
			if (d.at() <= now) {
				Vfx.skill = d.skill();
				d.run().run();
				return true;
			}
			return false;
		});
		CHANNELS.removeIf(c -> {
			if (c.until() < now || !c.owner().isAlive()) {
				return true;
			}
			if ((c.until() - now) % c.every() == 0) {
				Vfx.skill = c.skill();
				c.step().run();
			}
			return false;
		});
		ZONES.removeIf(z -> z.until() <= now || !z.owner().isAlive());
		for (Zone z : List.copyOf(ZONES)) {
			Vfx.skill = z.skill();
			if (now % 4 == 0) {
				z.level().sendParticles(z.particle(), z.center().x, z.center().y + 0.3, z.center().z, Vfx.n(8), z.radius() / 2, 0.2, z.radius() / 2, 0.01);
				Vfx.ring(z.level(), z.center(), z.radius(), Vfx.halo(z.particle()), (int) (z.radius() * 8 + 6));
			}
			if (now % z.every() == 0) {
				for (LivingEntity e : z.height() > 0 ? column(z.owner(), z.center(), z.radius() + 0.5, z.height(), z.down()) : enemies(z.owner(), z.center().add(0, 0.5, 0), z.radius() + 0.5)) {
					z.action().accept(e);
				}
			}
		}
	}

	/** Moves a bolt one tick; false when it is done. */
	private static boolean step(Bolt b) {
		Vec3 next = b.pos.add(b.dir.scale(b.speed));
		BlockHitResult wall = b.level.clip(new ClipContext(b.pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, b.owner));
		boolean blocked = wall.getType() != HitResult.Type.MISS;
		Vec3 end = blocked ? wall.getLocation() : next;
		for (LivingEntity e : b.level.getEntitiesOfClass(LivingEntity.class, new AABB(b.pos, end).inflate(b.radius), x -> enemy(b.owner, x))) {
			if (b.hit.contains(e) || b.hit.size() >= b.pierce) {
				continue;
			}
			if (e.getBoundingBox().inflate(b.radius).clip(b.pos, end).isPresent() || e.getBoundingBox().inflate(b.radius).contains(b.pos)) {
				b.hit.add(e);
				b.onHit.accept(e, e.position());
				if (b.left <= 0) {
					b.pos = e.position().add(0, e.getBbHeight() / 2, 0);
					return false;
				}
			}
		}
		for (double d = 0; d < b.speed; d += 0.5) {
			Vec3 at = b.pos.add(b.dir.scale(d));
			Vfx.glow(b.level, at, b.particle, b.radius / 4);
		}
		b.left -= b.pos.distanceTo(end);
		b.pos = end;
		return !blocked && b.left > 0;
	}
}
