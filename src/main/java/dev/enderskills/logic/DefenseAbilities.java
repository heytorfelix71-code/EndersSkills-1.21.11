package dev.enderskills.logic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.data.EsSettings;
import dev.enderskills.registry.ModContent;

/** The Defense class: Light, Earth, Electric and Fire trees. */
public final class DefenseAbilities {
	/** Damage over time: per second, until a tick, from whom. */
	private record Dot(ServerPlayer owner, float perSecond, int until) {
	}

	private record Timed(ServerPlayer owner, int until, double value) {
	}

	private record Ring(ServerLevel level, Vec3 center, double radius, int until, ServerPlayer owner, double dot, int dotTicks) {
	}

	private record Golem(IronGolem golem, ServerPlayer owner, int until, int stun, double mirror) {
	}

	private static final Map<LivingEntity, List<Dot>> DOTS = new WeakHashMap<>();
	private record Burn(ServerPlayer owner, float perSecond, int until) {
	}

	/** Creatures burning with black fire: nothing puts it out (water, snow, rain, lava): only immunity, or the time running out. */
	private static final Map<LivingEntity, Burn> BLACK_BURN = new WeakHashMap<>();
	private static final String[] BLACK_SKILLS = {"black_flame_ball", "black_scouring_flame", "black_blessing_flame", "black_raging_flame_ball",
			"black_volley_flame", "black_flare_flame"};
	private static final Map<Mob, Timed> CHARMED = new WeakHashMap<>();
	private static final Map<Mob, Timed> DRAINED = new WeakHashMap<>();
	private static final Map<Mob, Timed> TAUNTED = new WeakHashMap<>();
	private static final Map<LivingEntity, Timed> INVINCIBLE = new WeakHashMap<>();
	private static final Map<LivingEntity, Timed> FIRE_IMMUNE = new WeakHashMap<>();
	private static final Map<LivingEntity, Timed> BOOSTED = new WeakHashMap<>();
	private static final Map<Mob, Timed> PULLED = new WeakHashMap<>();
	private static final Map<UUID, Timed> SENTINELS = new HashMap<>();
	/** What the player chose to summon at the top level (Shift + the skill key): player and skill to the count. */
	private static final Map<UUID, Map<String, Integer>> SUMMON_CHOICE = new HashMap<>();
	private static final List<Ring> RINGS = new ArrayList<>();
	private static final List<Golem> GOLEMS = new ArrayList<>();
	/** Scoreboard tag of every golem summoned by the Animated Stone Golem. */
	private static final String GOLEM_TAG = "enderskills_golem";
	private static final Map<UUID, Integer> FLARE_NEXT = new HashMap<>();
	private static final Map<UUID, Integer> STAR_NEXT = new HashMap<>();
	private static int now;
	static net.minecraft.server.MinecraftServer server;

	private DefenseAbilities() {
	}

	// ------------------------------------------------------------------ helpers

	/** Players (and their tamed pets) are on the same side; everything else is an enemy. */
	public static boolean isAlly(ServerPlayer caster, Entity e) {
		if (e == caster) {
			return true;
		}
		if (e instanceof Player) {
			return !EsSettings.get().partyOnlyAllies || Parties.same(caster, e);
		}
		if (e instanceof OwnableEntity o) {
			Entity owner = o.getOwner();
			if (owner == caster || (owner instanceof Player && isAlly(caster, owner))) {
				return true;
			}
		}
		return e instanceof IronGolem g && GOLEMS.stream().anyMatch(x -> x.golem() == g);
	}

	/** True at the last level of an ability (the level where the area versions of the Light skills start). */
	/** A duration in ticks, never longer than the cap in the settings (seconds; 0 = no cap). */
	private static int capped(int ticks, double capSeconds) {
		return capSeconds > 0.0 ? Math.min(ticks, (int) Math.round(capSeconds * 20.0)) : ticks;
	}

	/** Most that can be chosen for a summon skill (golems, sentinels). */
	public static int choiceMax(String skill) {
		EsSettings c = EsSettings.get();
		return Math.max(1, Math.min(skill.equals("animated_stone_golem") ? 20 : 40, skill.equals("animated_stone_golem") ? c.golemChoiceMax : c.sentinelChoiceMax));
	}

	/** How many to summon: below the top level one; at the top level what the player chose (the set count until they choose). */
	private static int summonCount(ServerPlayer p, String skill, int standard) {
		if (!top(p, skill)) {
			return 1;
		}
		Map<String, Integer> mine = SUMMON_CHOICE.get(p.getUUID());
		int chosen = mine != null && mine.containsKey(skill) ? mine.get(skill) : standard;
		return Math.max(1, Math.min(choiceMax(skill), chosen));
	}

	/** The player picked how many golems or sentinels to summon (the screen of Shift + the skill key); only at the top level. */
	public static void chooseSummon(ServerPlayer p, String skill, int count) {
		if (!skill.equals("animated_stone_golem") && !skill.equals("voltaic_sentinel")) {
			return;
		}
		if (!top(p, skill)) {
			p.displayClientMessage(net.minecraft.network.chat.Component.translatable("enderskills.summon.locked"), true);
			return;
		}
		int n = Math.max(1, Math.min(choiceMax(skill), count));
		SUMMON_CHOICE.computeIfAbsent(p.getUUID(), u -> new HashMap<>()).put(skill, n);
		p.displayClientMessage(net.minecraft.network.chat.Component.translatable("enderskills.summon." + skill, n), true);
	}

	private static boolean top(ServerPlayer p, String skill) {
		return Progression.data(p).level(skill) >= Math.max(1, Math.min(50, dev.enderskills.dsl.SkillConfigs.maxLevel(skill)));
	}

	/**
	 * The creature the player aims at: the one under the crosshair or, when the aim is a little off, the one nearest to the line of sight
	 * (within about 20 degrees). Only the ones the filter accepts.
	 */
	private static LivingEntity aimed(ServerPlayer p, double range, java.util.function.Predicate<LivingEntity> ok) {
		LivingEntity direct = AbilityManager.lookTarget(p, range);
		if (direct != null && ok.test(direct)) {
			return direct;
		}
		Vec3 eye = p.getEyePosition();
		Vec3 look = Aim.look(p);
		LivingEntity best = null;
		double bestDot = 0.93;
		for (LivingEntity e : p.level().getEntitiesOfClass(LivingEntity.class, p.getBoundingBox().inflate(range),
				x -> x != p && x.isAlive() && !x.isSpectator() && ok.test(x))) {
			Vec3 to = e.getEyePosition().subtract(eye);
			double d = to.length();
			if (d < 0.5 || d > range) {
				continue;
			}
			double dot = to.scale(1.0 / d).dot(look);
			if (dot > bestDot && p.hasLineOfSight(e)) {
				bestDot = dot;
				best = e;
			}
		}
		return best;
	}

	/**
	 * Teleport: the mobs and players next to the arrival are paralyzed for a couple of seconds (more at the top level): they can't move, hit
	 * or pick a target, so they can't turn on you the instant you appear behind them.
	 */
	public static void paralyzeAround(ServerPlayer p, Vec3 spot) {
		EsSettings c = EsSettings.get();
		if (!c.teleportParalyze || !(p.level() instanceof ServerLevel level)) {
			return;
		}
		int ticks = (int) Math.max(0.0, 20.0 * (top(p, "teleport") ? c.teleportParalyzeMaxSeconds : c.teleportParalyzeSeconds));
		if (ticks <= 0) {
			return;
		}
		double r = Math.max(1.0, c.teleportParalyzeRadius);
		for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, new AABB(spot, spot).inflate(r),
				x -> x != p && x.isAlive() && !x.isSpectator() && x.distanceToSqr(spot) <= r * r
						&& !(x instanceof Player pl && (pl.isCreative() || Parties.same(p, pl)))
						&& (x instanceof Player || !isAlly(p, x))
						&& (c.teleportParalyzeBosses || !(x.getType().is(net.fabricmc.fabric.api.tag.convention.v2.ConventionalEntityTypeTags.BOSSES)
								|| x instanceof net.minecraft.world.entity.boss.wither.WitherBoss || x instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon
								|| x instanceof net.minecraft.world.entity.monster.warden.Warden)))) {
			AbilityManager.stun(e, ticks);
			if (e instanceof Mob mob) {
				DRAINED.put(mob, new Timed(p, now + ticks, 0)); // no target for the time: it doesn't even see you
				mob.setTarget(null);
				mob.setLastHurtByMob(null);
			}
			level.sendParticles(ParticleTypes.END_ROD, e.getX(), e.getY(0.6), e.getZ(), 10, 0.3, 0.4, 0.3, 0.03);
		}
	}

	private static void say(ServerPlayer p, String key, Object... args) {
		p.displayClientMessage(net.minecraft.network.chat.Component.translatable("enderskills.defense." + key, args), true);
	}

	/**
	 * Mixin hook (Mob.setTarget): a charmed mob can't pick its charmer's side as a target, and a drained one can't pick anybody.
	 */
	public static boolean blocksTarget(Mob mob, LivingEntity target) {
		Timed d = DRAINED.get(mob);
		if (d != null && d.until() > now) {
			return true;
		}
		Timed c = CHARMED.get(mob);
		return c != null && c.until() > now && isAlly(c.owner(), target);
	}

	/**
	 * Passive and neutral mobs are only a target when the setting allows it, or when they are already hostile (angry at
	 * someone, or with a target): the original behavior.
	 */
	public static boolean worthHitting(ServerPlayer caster, LivingEntity e) {
		if (dev.enderskills.data.EsSettings.get().damagePassiveMobs || e instanceof net.minecraft.world.entity.monster.Enemy) {
			return true;
		}
		if (e instanceof net.minecraft.world.entity.NeutralMob n && n.isAngry()) {
			return true;
		}
		return e instanceof net.minecraft.world.entity.Mob m && m.getTarget() != null;
	}

	private static List<LivingEntity> around(ServerPlayer p, Vec3 center, double range, boolean allies) {
		return p.level().getEntitiesOfClass(LivingEntity.class, new AABB(center, center).inflate(range),
				e -> e.isAlive() && !e.isSpectator() && e.distanceToSqr(center) <= range * range && isAlly(p, e) == allies
						&& (allies || worthHitting(p, e)));
	}

	private static double v(ServerPlayer p, String skill, String property) {
		return AbilityManager.value(p, skill, property);
	}

	private static void fx(ServerLevel level, Vec3 at, SimpleParticleType particle, int count, double spread, SoundEvent sound, float pitch) {
		level.sendParticles(particle, at.x, at.y + 1.0, at.z, Vfx.n(count + count / 2), spread, 0.6, spread, 0.05);
		level.sendParticles(Vfx.halo(particle), at.x, at.y + 1.0, at.z, Vfx.n(count / 2 + 2), spread + 0.2, 0.7, spread + 0.2, 0.01);
		if (spread >= 1.0) {
			Vfx.shockwave(level, at, spread * 2, particle);
		}
		if (sound != null) {
			level.playSound(null, at.x, at.y, at.z, sound, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.8F, pitch);
		}
	}

	private static void heal(LivingEntity e, double percentOfMax) {
		e.heal((float) (e.getMaxHealth() * percentOfMax));
	}

	/** Pushes an entity away from a point (negative force pulls). */
	private static void push(LivingEntity e, Vec3 from, double force) {
		Vec3 d = e.position().subtract(from);
		d = new Vec3(d.x, 0, d.z);
		d = d.lengthSqr() < 1.0E-4 ? new Vec3(0, 0, 0) : d.normalize();
		e.setDeltaMovement(e.getDeltaMovement().add(d.x * force * 0.5, force > 0 ? 0.3 : 0.1, d.z * force * 0.5));
		e.hurtMarked = true;
	}

	/** Sets an entity on fire with a damage over time (Overheat makes it stronger). */
	public static void ignite(ServerPlayer owner, LivingEntity target, double totalDamage, int ticks) {
		if (AbilityManager.isActive(owner, "overheat")) {
			totalDamage *= 1.0 + v(owner, "overheat", "DAMAGE");
		}
		target.igniteForSeconds(Math.max(1, ticks / 20F));
		dot(owner, target, totalDamage * AbilityManager.power(owner), ticks);
	}

	/** Immune to black fire: a player with a Black Flame skill, anything under fire immunity (Fire Resistance, the fire skills) or born immune to fire. */
	public static boolean blackFireImmune(LivingEntity e) {
		if (e.hasEffect(MobEffects.FIRE_RESISTANCE) || e.fireImmune()) {
			return true;
		}
		Timed immune = FIRE_IMMUNE.get(e);
		if (immune != null && immune.until() > now) {
			return true;
		}
		if (e instanceof ServerPlayer sp) {
			for (String skill : BLACK_SKILLS) {
				if (Progression.data(sp).owns(skill)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Sets the creature on black fire: it burns for the set time (30 s), refreshed by every hit, taking damage every second. */
	public static void blackBurn(ServerPlayer owner, LivingEntity target, double perSecond) {
		EsSettings c = EsSettings.get();
		if (perSecond <= 0 || blackFireImmune(target)) {
			return;
		}
		int ticks = (int) Math.max(20, Math.round(c.blackFireSeconds * 20.0));
		target.addEffect(new MobEffectInstance(dev.enderskills.registry.ModEffects.BLACK_FLAME, ticks, 0, false, true, true));
		Burn old = BLACK_BURN.get(target);
		float dps = (float) (perSecond * Math.max(0.0, c.blackFireDamage));
		BLACK_BURN.put(target, new Burn(owner, old == null ? dps : Math.max(old.perSecond(), dps), now + ticks));
	}

	public static void dot(ServerPlayer owner, LivingEntity target, double totalDamage, int ticks) {
		if (ticks <= 0 || totalDamage <= 0) {
			return;
		}
		DOTS.computeIfAbsent(target, t -> new ArrayList<>()).add(new Dot(owner, (float) (totalDamage * 20.0 / ticks), now + ticks));
	}

	/** Ability power boost from Power Boost (added to the Ability Power attribute). */
	public static double boost(LivingEntity e) {
		Timed t = BOOSTED.get(e);
		return t != null && t.until() > now ? t.value() : 0.0;
	}

	// ------------------------------------------------------------------ using

	/** Runs a Defense ability; false when nothing happened (no target...). */
	public static boolean use(ServerPlayer p, String skill) {
		ServerLevel level = (ServerLevel) p.level();
		double power = AbilityManager.power(p);
		Vec3 pos = p.position();
		switch (skill) {
			// ---------------- Light
			case "charm" -> {
				// one mob in sight: it stops fighting you and fights your enemies for you. At the top level every enemy around
				// (the whole range) is confused: they ignore you and attack each other.
				boolean all = top(p, skill);
				int until = now + (int) v(p, skill, "DURATION");
				List<Mob> picked = new ArrayList<>();
				if (all) {
					for (LivingEntity e : around(p, pos, v(p, skill, "RANGE"), false)) {
						if (e instanceof Mob m) {
							picked.add(m);
						}
					}
				}
				if (picked.isEmpty()) {
					LivingEntity t = aimed(p, v(p, skill, "RANGE"), x -> x instanceof Mob && !isAlly(p, x));
					if (t instanceof Mob m) {
						picked.add(m);
					}
				}
				if (picked.isEmpty()) {
					say(p, "no_target");
					return false;
				}
				for (Mob mob : picked) {
					CHARMED.put(mob, new Timed(p, until, all ? 1 : 0));
					mob.setTarget(null);
					if (mob.getLastHurtByMob() == p) {
						mob.setLastHurtByMob(null);
					}
					fx(level, mob.position(), ParticleTypes.HEART, 8, 0.4, null, 1);
				}
				Vfx.ring(level, pos, all ? Math.min(6.0, v(p, skill, "RANGE")) : 1.6, ParticleTypes.HEART, all ? 40 : 20);
				level.playSound(null, p.blockPosition(), SoundEvents.ALLAY_AMBIENT_WITH_ITEM, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.9F, 1.2F);
				say(p, all ? "confused" : "charmed", picked.size());
			}
			case "heal_aura" -> {
				for (LivingEntity e : around(p, pos, v(p, skill, "RANGE"), true)) {
					heal(e, v(p, skill, "HEAL") * power);
					fx(level, e.position(), ParticleTypes.HAPPY_VILLAGER, 10, 0.4, null, 1);
				}
				fx(level, pos, ParticleTypes.END_ROD, 30, v(p, skill, "RANGE") / 2, SoundEvents.AMETHYST_BLOCK_CHIME, 1.4F);
			}
			case "power_boost" -> {
				LivingEntity t = AbilityManager.lookTarget(p, v(p, skill, "RANGE"));
				LivingEntity target = t != null && isAlly(p, t) ? t : p;
				BOOSTED.put(target, new Timed(p, now + (int) v(p, skill, "DURATION"), v(p, skill, "POWER")));
				fx(level, target.position(), ParticleTypes.ENCHANT, 30, 0.4, SoundEvents.BEACON_POWER_SELECT, 1.4F);
			}
			case "heal_other" -> {
				// one ally in sight (a little off the crosshair is fine); at the top level also every ally within the radius around you
				boolean all = top(p, skill);
				double radius = Math.max(1.0, EsSettings.get().healAllRadius);
				java.util.Set<LivingEntity> healed = new java.util.LinkedHashSet<>();
				LivingEntity t = aimed(p, v(p, skill, "RANGE"), x -> x != p && isAlly(p, x));
				if (t != null) {
					healed.add(t);
				}
				if (all) {
					for (LivingEntity e : around(p, pos, radius, true)) {
						if (e != p) {
							healed.add(e);
						}
					}
				}
				if (healed.isEmpty() && !all) {
					say(p, "no_ally");
					return false;
				}
				for (LivingEntity e : healed) {
					heal(e, v(p, skill, "HEAL") * power);
					fx(level, e.position(), ParticleTypes.HEART, 8, 0.4, null, 1);
				}
				if (all) {
					Vfx.ring(level, pos, Math.min(radius, 10.0), ParticleTypes.HAPPY_VILLAGER, 40);
					Vfx.shockwave(level, pos, Math.min(radius, 10.0), ParticleTypes.HEART);
				}
				level.playSound(null, p.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.9F, 1.6F);
				say(p, "healed", healed.size());
			}
			case "heal_self" -> {
				heal(p, v(p, skill, "HEAL") * power);
				fx(level, pos, ParticleTypes.HEART, 8, 0.4, SoundEvents.AMETHYST_BLOCK_CHIME, 1.6F);
			}
			case "nearby_invincibility" -> {
				int duration = (int) v(p, skill, "DURATION");
				int until = now + duration;
				// the caster is always protected for as long as the ability is active (and it shows as active), then the allies around
				INVINCIBLE.put(p, new Timed(p, until, 0));
				AbilityManager.setActive(p, skill, duration);
				fx(level, p.position(), ParticleTypes.TOTEM_OF_UNDYING, 30, 0.5, null, 1);
				for (LivingEntity e : around(p, pos, v(p, skill, "RANGE"), true)) {
					INVINCIBLE.put(e, new Timed(p, until, 0));
					fx(level, e.position(), ParticleTypes.TOTEM_OF_UNDYING, 20, 0.4, null, 1);
				}
				level.playSound(null, p.blockPosition(), SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 1.0F, 1.3F);
			}
			// ---------------- Earth
			case "taunt" -> {
				int until = now + (int) v(p, skill, "DURATION");
				for (LivingEntity e : around(p, pos, v(p, skill, "RANGE"), false)) {
					if (e instanceof Mob mob) {
						TAUNTED.put(mob, new Timed(p, until, 0));
						mob.setTarget(p);
						fx(level, e.position(), ParticleTypes.ANGRY_VILLAGER, 3, 0.3, null, 1);
					}
				}
				level.playSound(null, p.blockPosition(), SoundEvents.RAVAGER_ROAR, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.8F, 1.2F);
			}
			case "wall", "dome" -> {
				if (!EarthStructures.build(p, skill)) {
					return false;
				}
				level.playSound(null, p.blockPosition(), SoundEvents.STONE_PLACE, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 1.0F, 0.6F);
			}
			case "thorny" -> {
				AbilityManager.setActive(p, skill, (int) v(p, skill, "DURATION"));
				fx(level, pos, ParticleTypes.CRIT, 20, 0.5, SoundEvents.SWEET_BERRY_BUSH_PLACE, 0.8F);
			}
			case "shockwave" -> {
				// an earthquake: the blocks around you rise first and, when they come down, the ring around those rises, and so on out to the
				// radius (10 blocks at most), like dominoes; the enemies are thrown and stunned as the quake reaches them
				EsSettings cfgS = EsSettings.get();
				Quake q = new Quake();
				q.owner = p;
				q.level = level;
				q.center = pos;
				q.radius = (int) Math.max(2, Math.floor(Math.min(Math.max(1.0, cfgS.shockwaveMaxRadius), v(p, skill, "RANGE"))));
				q.step = Math.max(2, cfgS.shockwaveRingTicks);
				q.next = now + 1;
				q.force = v(p, skill, "FORCE");
				q.stun = (int) v(p, skill, "STUN");
				QUAKES.add(q);
				fx(level, pos, ParticleTypes.EXPLOSION, 3, 1.0, SoundEvents.GENERIC_EXPLODE.value(), 0.8F);
			}
			case "animated_stone_golem" -> {
				// at the top level four golems (the set count), otherwise one; the earlier ones of this caster crumble, so never more than that
				EsSettings cfgG = EsSettings.get();
				int count = summonCount(p, skill, cfgG.golemMaxCount);
				for (Iterator<Golem> it = GOLEMS.iterator(); it.hasNext();) {
					Golem old = it.next();
					if (old.owner() == p) {
						if (old.golem().isAlive()) {
							old.golem().discard();
						}
						it.remove();
					}
				}
				double health = v(p, skill, "HEALTH") * power;
				int made = 0;
				for (int i = 0; i < count; i++) {
					IronGolem golem = EntityType.IRON_GOLEM.create(level, EntitySpawnReason.MOB_SUMMONED);
					if (golem == null) {
						continue;
					}
					double angle = Math.toRadians(p.getYRot()) + Math.PI * 2 * i / count;
					Vec3 at = count == 1 ? pos.add(Aim.look(p).multiply(2, 0, 2)) : pos.add(-Math.sin(angle) * 2.6, 0, Math.cos(angle) * 2.6);
					golem.snapTo(at.x, pos.y, at.z, p.getYRot(), 0);
					if (!level.noCollision(golem, golem.getBoundingBox())) {
						golem.snapTo(pos.x, pos.y, pos.z, p.getYRot(), 0); // no room there: next to you
					}
					golem.setPlayerCreated(true);
					golem.getAttribute(Attributes.MAX_HEALTH).setBaseValue(health);
					golem.setHealth((float) health);
					golem.getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(v(p, skill, "DAMAGE") * power);
					golem.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.25 * Math.max(0.5, cfgG.golemSpeedFactor)); // a little faster than a normal one
					golem.addTag(GOLEM_TAG); // saved with the golem: if the game ends while it is out, it is removed when the world is loaded again
					level.addFreshEntity(golem);
					GOLEMS.add(new Golem(golem, p, now + capped((int) v(p, skill, "DURATION"), cfgG.golemMaxSeconds), (int) v(p, skill, "STUN"), v(p, skill, "DAMAGE_MIRROR")));
					fx(level, golem.position(), ParticleTypes.CLOUD, 20, 0.6, null, 1);
					made++;
				}
				if (made == 0) {
					return false;
				}
				level.playSound(null, p.blockPosition(), SoundEvents.IRON_GOLEM_REPAIR, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.9F, 0.7F);
			}
			// ---------------- Electric
			case "electric_pulse" -> {
				int stun = (int) v(p, skill, "STUN");
				for (LivingEntity e : around(p, pos, v(p, skill, "RANGE"), false)) {
					push(e, pos, v(p, skill, "FORCE"));
					slow(e, stun);
					fx(level, e.position(), ParticleTypes.ELECTRIC_SPARK, 15, 0.3, null, 1);
				}
				fx(level, pos, ParticleTypes.ELECTRIC_SPARK, 40, v(p, skill, "RANGE") / 2, SoundEvents.LIGHTNING_BOLT_IMPACT, 1.8F);
			}
			case "magnetic_pull" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				int until = now + (int) v(p, skill, "DURATION");
				int stun = (int) v(p, skill, "STUN");
				boolean any = false;
				for (LivingEntity e : around(p, at, v(p, skill, "SIZE"), false)) {
					if (e instanceof Mob mob) {
						PULLED.put(mob, new Timed(p, until, v(p, skill, "FORCE")));
					} else {
						push(e, pos, -v(p, skill, "FORCE") * 2);
					}
					slow(e, stun);
					any = true;
				}
				fx(level, at, ParticleTypes.ELECTRIC_SPARK, 30, v(p, skill, "SIZE") / 2, SoundEvents.BEACON_DEACTIVATE, 1.6F);
				return any;
			}
			case "power_drain" -> {
				// everything around is drained: it can't move, hits for almost nothing and picks no target while it lasts; you get energy.
				// It is always "used" (the wave shows, the cooldown starts), even when nothing was in range.
				int stun = (int) v(p, skill, "STUN");
				double range = v(p, skill, "RANGE");
				double gained = 0;
				int n = 0;
				for (LivingEntity e : around(p, pos, range, false)) {
					AbilityManager.stun(e, stun);
					if (e instanceof Mob mob) {
						DRAINED.put(mob, new Timed(p, now + stun, 0));
						mob.setTarget(null);
					}
					gained += v(p, skill, "POWER");
					n++;
					fx(level, e.position(), ParticleTypes.ELECTRIC_SPARK, 15, 0.3, null, 1);
					line(level, e.getEyePosition(), p.getEyePosition().add(0, -0.3, 0), ParticleTypes.ELECTRIC_SPARK);
				}
				Vfx.ring(level, pos, Math.min(range, 12.0), ParticleTypes.ELECTRIC_SPARK, 48);
				fx(level, pos, ParticleTypes.ELECTRIC_SPARK, 30, Math.min(range, 12.0) / 2, SoundEvents.BEACON_POWER_SELECT, 0.6F);
				if (gained > 0) {
					AbilityManager.addEndurance(p, gained);
				}
				say(p, "drained", n, (int) gained);
			}
			case "energize" -> {
				LivingEntity t = AbilityManager.lookTarget(p, v(p, skill, "RANGE"));
				if (!(t instanceof ServerPlayer other)) {
					return false;
				}
				double amount = Math.min(v(p, skill, "POWER"), AbilityManager.endurance(p));
				AbilityManager.addEndurance(p, -amount);
				AbilityManager.addEndurance(other, amount);
				fx(level, other.position(), ParticleTypes.ELECTRIC_SPARK, 30, 0.4, SoundEvents.BEACON_POWER_SELECT, 1.6F);
			}
			case "voltaic_sentinel" -> {
				// one sentinel, four at the top level (the set count): little hexagonal blocks that float around you and zap the enemies
				SENTINELS.put(p.getUUID(), new Timed(p, now + capped((int) v(p, skill, "DURATION"), EsSettings.get().sentinelMaxSeconds),
						summonCount(p, skill, EsSettings.get().sentinelMaxCount)));
				AbilityManager.setActive(p, skill, capped((int) v(p, skill, "DURATION"), EsSettings.get().sentinelMaxSeconds));
				fx(level, pos, ParticleTypes.ELECTRIC_SPARK, 40, 0.5, SoundEvents.BEACON_ACTIVATE, 1.8F);
			}
			// ---------------- Fire
			case "ring_of_fire" -> {
				Vec3 at = AbilityManager.aim(level, p, v(p, skill, "RANGE"));
				RINGS.add(new Ring(level, at, v(p, skill, "RING_RANGE"), now + (int) v(p, skill, "RING_DURATION"), p,
						v(p, skill, "DOT"), (int) v(p, skill, "DOT_DURATION")));
				double ringR = v(p, skill, "RING_RANGE");
				for (int i = 0; i < 16; i++) { // the ring really burns: flames on the ground all around it
					double a = Math.PI * 2 * i / 16;
					Environment.place(level, net.minecraft.core.BlockPos.containing(at.x + Math.cos(a) * ringR, at.y + 0.2, at.z + Math.sin(a) * ringR), dev.enderskills.registry.ModContent.FLAME,
							(int) Math.max(40, v(p, skill, "RING_DURATION")));
				}
				level.playSound(null, at.x, at.y, at.z, SoundEvents.FIRECHARGE_USE, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 1.0F, 0.8F);
			}
			case "overheat" -> {
				AbilityManager.setActive(p, skill, (int) v(p, skill, "DURATION"));
				fx(level, pos, ParticleTypes.FLAME, 30, 0.5, SoundEvents.BLAZE_AMBIENT, 1.0F);
			}
			case "warm_heart" -> {
				int ticks = (int) v(p, skill, "HEAL_DURATION");
				double total = p.getMaxHealth() * v(p, skill, "HEAL") * power;
				// heal the total over the duration
				AbilityManager.setActive(p, skill, ticks);
				HEALS.put(p, new Timed(p, now + ticks, total * 20.0 / Math.max(1, ticks)));
				fx(level, pos, ParticleTypes.HEART, 6, 0.4, SoundEvents.BLAZE_SHOOT, 1.6F);
			}
			case "home_star" -> {
				int duration = (int) v(p, skill, "DURATION");
				AbilityManager.setActive(p, skill, duration);
				STAR_NEXT.put(p.getUUID(), now);
				for (LivingEntity e : around(p, pos, v(p, skill, "RANGE"), true)) {
					FIRE_IMMUNE.put(e, new Timed(p, now + duration, 0));
					AbilityManager.status(e, null, MobEffects.FIRE_RESISTANCE, duration, 0);
				}
				fx(level, pos, ParticleTypes.FLAME, 60, v(p, skill, "RANGE") / 2, SoundEvents.BLAZE_AMBIENT, 0.6F);
			}
			default -> {
				return false;
			}
		}
		return true;
	}

	private static final Map<LivingEntity, Timed> HEALS = new WeakHashMap<>();

	/**
	 * A charmed mob fights for the caster: it keeps its target while that target is an enemy, otherwise it picks the nearest enemy monster
	 * around (confused ones, from the top level, also go for each other) and, with nobody to fight, a single charmed mob stays close to you.
	 */
	private static void charmStep(Mob mob, Timed t) {
		ServerPlayer owner = t.owner();
		boolean confused = t.value() > 0;
		LivingEntity cur = mob.getTarget();
		if (cur == null || !cur.isAlive() || isAlly(owner, cur) || (!confused && CHARMED.containsKey(cur))) {
			LivingEntity next = null;
			double best = 16.0 * 16.0;
			for (Mob o : mob.level().getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(16.0),
					x -> x != mob && x.isAlive() && x instanceof net.minecraft.world.entity.monster.Enemy && !isAlly(owner, x)
							&& (confused || !CHARMED.containsKey(x)))) {
				double d = mob.distanceToSqr(o);
				if (d < best) {
					best = d;
					next = o;
				}
			}
			mob.setTarget(next);
			mob.getBrain().eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ANGRY_AT);
			if (next == null && !confused && mob.distanceToSqr(owner) > 25.0) {
				mob.getNavigation().moveTo(owner, 1.1);
			}
		}
		if (now % 10 == 0) {
			((ServerLevel) mob.level()).sendParticles(ParticleTypes.HEART, mob.getX(), mob.getY(1.0) + 0.3, mob.getZ(), 1, 0.2, 0.1, 0.2, 0);
		}
	}

	/**
	 * The golems fight for the caster before anything reaches them: every mob near that is hostile (or hunting the caster or their allies) is
	 * a target, the closest first, those hunting the caster before the others and creepers before they can swell (an iron golem alone ignores
	 * creepers). Next to a creeper the golem smashes it hard, so it dies before it explodes.
	 */
	private static void golemThink(Golem g) {
		IronGolem golem = g.golem();
		ServerPlayer owner = g.owner();
		EsSettings cfg = EsSettings.get();
		LivingEntity current = golem.getTarget();
		if (current != null && (!current.isAlive() || isAlly(owner, current) || current.distanceToSqr(golem) > 28.0 * 28.0)) {
			golem.setTarget(null);
			current = null;
		}
		LivingEntity best = null;
		double bestScore = Double.MAX_VALUE;
		for (Mob m : golem.level().getEntitiesOfClass(Mob.class, owner.getBoundingBox().inflate(20.0).minmax(golem.getBoundingBox().inflate(14.0)),
				x -> x.isAlive() && x != golem && !isAlly(owner, x))) {
			boolean hunting = m.getTarget() != null && (m.getTarget() == owner || isAlly(owner, m.getTarget()));
			boolean hostile = m instanceof Enemy;
			if (!hostile && !hunting && !cfg.golemAttackPassive) {
				continue;
			}
			double score = m.distanceToSqr(golem);
			if (hunting) {
				score *= 0.25;
			}
			if (m instanceof net.minecraft.world.entity.monster.Creeper) {
				score *= 0.4;
			}
			if (score < bestScore) {
				bestScore = score;
				best = m;
			}
		}
		if (best != null && best != current) {
			golem.setTarget(best);
		}
		LivingEntity target = golem.getTarget();
		if (target instanceof net.minecraft.world.entity.monster.Creeper creeper && golem.distanceToSqr(creeper) <= 3.6 * 3.6 && now % 10 == 0) {
			creeper.setSwellDir(-1);
			golem.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
			AbilityManager.damage(owner, creeper, (float) (golem.getAttributeValue(Attributes.ATTACK_DAMAGE) * 3.0 + 6.0));
		}
	}

	/** An earthquake of the Shockwave: a ring of blocks rises, comes down, and the next ring rises. */
	private static final class Quake {
		ServerPlayer owner;
		ServerLevel level;
		Vec3 center;
		int radius;
		int step;
		int ring = 1;
		int next;
		double force;
		int stun;
		final java.util.Set<UUID> hit = new java.util.HashSet<>();
	}

	private static final List<Quake> QUAKES = new ArrayList<>();

	/** A block of the ground that was thrown up by a Shockwave: where it belongs and what it is, so it can be put back whatever happens. */
	private record Launched(net.minecraft.world.entity.item.FallingBlockEntity entity, BlockPos pos, BlockState state, int deadline) {
	}

	private static final List<Launched> LAUNCHED = new ArrayList<>();

	/** A plain block (no chest or furnace, nothing unbreakable, no leaves) that can be thrown up and put back as it was. */
	private static boolean launchable(ServerLevel level, BlockPos pos, BlockState state) {
		return !state.isAir() && state.getFluidState().isEmpty() && !state.hasBlockEntity() && state.getDestroySpeed(level, pos) >= 0
				&& state.isCollisionShapeFullBlock(level, pos) && state.getBlock() != ModContent.EARTH && !state.is(net.minecraft.tags.BlockTags.LEAVES)
				&& !(state.getBlock() instanceof dev.enderskills.block.AltarBlock) && state.getBlock().getExplosionResistance() < 600.0F;
	}

	/** The blocks of one ring (the ground there, a block high, for a moment) and the enemies it reaches. */
	private static void quakeRing(Quake q) {
		ServerLevel level = q.level;
		int r = q.ring;
		double lo = r - 0.5;
		double hi = r + 0.5;
		int cx = (int) Math.floor(q.center.x);
		int cz = (int) Math.floor(q.center.z);
		int baseY = (int) Math.floor(q.center.y);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int sounds = 0;
		for (int dx = -r - 1; dx <= r + 1; dx++) {
			for (int dz = -r - 1; dz <= r + 1; dz++) {
				double d = Math.hypot(cx + dx + 0.5 - q.center.x, cz + dz + 0.5 - q.center.z);
				if (d < lo || d >= hi || !ChunkTickets.ready(level, (cx + dx) >> 4, (cz + dz) >> 4)) {
					continue;
				}
				int x = cx + dx;
				int z = cz + dz;
				int floor = Integer.MIN_VALUE;
				for (int y = baseY + 3; y >= baseY - 4; y--) {
					pos.set(x, y, z);
					BlockState below = level.getBlockState(pos);
					pos.set(x, y + 1, z);
					BlockState above = level.getBlockState(pos);
					if (!below.isAir() && below.getFluidState().isEmpty() && !below.getCollisionShape(level, pos.below()).isEmpty()
							&& below.getBlock() != ModContent.EARTH && (above.isAir() || above.canBeReplaced()) && above.getFluidState().isEmpty()) {
						floor = y;
						break;
					}
				}
				if (floor == Integer.MIN_VALUE) {
					continue;
				}
				BlockPos groundPos = new BlockPos(x, floor, z);
				BlockState ground = level.getBlockState(groundPos);
				boolean taken = false;
				for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, new AABB(x, floor + 1, z, x + 1, floor + 3, z + 1), x2 -> x2.isAlive() && !x2.isSpectator())) {
					taken = true; // somebody stands there: the block stays (it would come back down inside them); an enemy is thrown up instead
					if (!isAlly(q.owner, e)) {
						e.setDeltaMovement(e.getDeltaMovement().x, 0.6, e.getDeltaMovement().z);
						e.hurtMarked = true;
					}
				}
				if (!taken && LAUNCHED.size() < 280 && launchable(level, groundPos, ground)) {
					// the block of the ground itself is thrown up (it leaves its place and comes back down to it), plants over it just go
					BlockPos up = groundPos.above();
					BlockState over = level.getBlockState(up);
					if (!over.isAir() && over.canBeReplaced()) {
						level.setBlock(up, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
					}
					net.minecraft.world.entity.item.FallingBlockEntity fb = net.minecraft.world.entity.item.FallingBlockEntity.fall(level, groundPos, ground);
					fb.disableDrop(); // if it can not land it is put back by hand (see below), never dropped as an item
					fb.setDeltaMovement(0.0, Math.sqrt(2.0 * 0.04 * Math.max(0.5, Math.min(8.0, EsSettings.get().shockwaveHeight))) * 1.03, 0.0);
					fb.hurtMarked = true;
					LAUNCHED.add(new Launched(fb, groundPos, ground, now + 70));
				}
				level.sendParticles(new net.minecraft.core.particles.BlockParticleOption(ParticleTypes.BLOCK, ground), x + 0.5, floor + 1.1, z + 0.5, 5, 0.3, 0.1, 0.3, 0.08);
				if (sounds < 2 && level.getRandom().nextInt(6) == 0) {
					sounds++;
					level.playSound(null, x + 0.5, floor + 1, z + 0.5, SoundEvents.DEEPSLATE_BREAK, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.9F, 0.6F);
				}
			}
		}
		// the enemies the quake reaches are thrown away and stunned (once each)
		for (LivingEntity e : around(q.owner, q.center, hi + 0.5, false)) {
			if (q.hit.add(e.getUUID())) {
				push(e, q.center, q.force);
				AbilityManager.stun(e, q.stun);
			}
		}
	}

	/**
	 * Where sentinel number i of n floats: the first one stays close above the caster, the others patrol around up to the set distance, at
	 * different heights. Both the server (the zaps) and the clients (the look) work it out from the same time, so they agree.
	 */
	public static Vec3 sentinelPos(Vec3 base, int ownerId, int i, int n, double time, EsSettings c) {
		double phase = ownerId * 0.7;
		if (i == 0) {
			double a = time * 0.06 + phase;
			return base.add(Math.cos(a) * 1.7, 2.3 + 0.2 * Math.sin(time * 0.1), Math.sin(a) * 1.7);
		}
		double reach = Math.max(2.0, c.sentinelPatrolRadius);
		double a = time * (0.025 + 0.007 * i) * (i % 2 == 0 ? 1 : -1) + phase + i * 2.1;
		double r = reach * (0.45 + 0.55 * (0.5 + 0.5 * Math.sin(time * 0.018 + i * 1.9)));
		double y = 1.2 + 1.2 * (0.5 + 0.5 * Math.sin(time * 0.031 + i * 2.7));
		return base.add(Math.cos(a) * r, y, Math.sin(a) * r);
	}

	/** Sentinel id (owner id * 16 + number) to the id of the creature it has locked on. */
	private static final Map<Integer, Integer> SENTINEL_LOCKS = new HashMap<>();

	/**
	 * The enemy a sentinel goes for: the nearest one around it, but the ones that have not noticed the owner yet (no target, or hunting
	 * someone else) come before the ones already attacking the owner, and the ones another sentinel took come last.
	 */
	private static LivingEntity sentinelTarget(ServerPlayer p, Vec3 orb, double range, java.util.Set<Integer> claimed) {
		LivingEntity best = null;
		double bestScore = Double.MAX_VALUE;
		for (LivingEntity e : around(p, orb, range, false)) {
			double score = Math.sqrt(e.distanceToSqr(orb));
			if (e instanceof net.minecraft.world.entity.Mob m && m.getTarget() == p) {
				score += 6.0; // it already knows about the owner
			}
			if (claimed.contains(e.getId())) {
				score += 5.0;
			}
			if (score < bestScore) {
				bestScore = score;
				best = e;
			}
		}
		return best;
	}

	private static void slow(LivingEntity e, int ticks) {
		AbilityManager.status(e, dev.enderskills.registry.ModEffects.ELECTRIFIED, MobEffects.SLOWNESS, ticks, 2);
	}

	private static void raise(ServerLevel level, ServerPlayer p, BlockPos column, int height, int duration, double force) {
		for (int y = 0; y < height; y++) {
			place(level, column.above(y), duration);
		}
		for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, new AABB(column).expandTowards(0, height, 0))) {
			if (!isAlly(p, e)) {
				e.setDeltaMovement(e.getDeltaMovement().add(0, force * 0.15, 0));
				e.hurtMarked = true;
			}
		}
	}

	private static void place(ServerLevel level, BlockPos pos, int duration) {
		BlockState state = level.getBlockState(pos);
		if (state.isAir() || state.canBeReplaced()) {
			level.setBlockAndUpdate(pos, ModContent.EARTH.defaultBlockState());
			level.scheduleTick(pos, ModContent.EARTH, Math.max(20, duration));
		}
	}

	// ------------------------------------------------------------------ toggles (auras)

	/** Called every tick for each player with an aura switched on. */
	static void aura(ServerPlayer p, String skill) {
		Vfx.skill = skill;
		ServerLevel level = (ServerLevel) p.level();
		Vec3 pos = p.position();
		switch (skill) {
			case "shocking_aura" -> {
				if (now % 10 == 0) {
					for (LivingEntity e : around(p, pos, v(p, skill, "RANGE"), false)) {
						slow(e, 40);
						level.sendParticles(ParticleTypes.ELECTRIC_SPARK, e.getX(), e.getY(0.5), e.getZ(), 3, 0.3, 0.3, 0.3, 0.05);
					}
					level.sendParticles(ParticleTypes.ELECTRIC_SPARK, pos.x, pos.y + 1, pos.z, 4, 0.6, 0.6, 0.6, 0.05);
				}
			}
			case "blazing_aura" -> {
				if (now % 10 == 0) {
					for (LivingEntity e : around(p, pos, v(p, skill, "RANGE"), false)) {
						if (e.getRemainingFireTicks() <= 0) {
							ignite(p, e, v(p, skill, "DOT"), (int) v(p, skill, "DOT_DURATION"));
						}
					}
					level.sendParticles(ParticleTypes.FLAME, pos.x, pos.y + 0.5, pos.z, 4, 0.6, 0.4, 0.6, 0.01);
				}
			}
			case "flares" -> {
				int next = FLARE_NEXT.getOrDefault(p.getUUID(), 0);
				if (now >= next) {
					FLARE_NEXT.put(p.getUUID(), now + (int) Math.max(5, v(p, skill, "INTERVAL")));
					List<LivingEntity> enemies = around(p, pos, v(p, skill, "RANGE"), false);
					if (!enemies.isEmpty()) {
						LivingEntity t = enemies.get(level.getRandom().nextInt(enemies.size()));
						line(level, p.getEyePosition(), t.getEyePosition(), ParticleTypes.FLAME);
						AbilityManager.damage(p, t, (float) (v(p, skill, "DAMAGE") * AbilityManager.power(p)));
						t.igniteForSeconds(2);
						level.playSound(null, t.blockPosition(), SoundEvents.FIRECHARGE_USE, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.5F, 1.4F);
					}
				}
			}
			default -> {
			}
		}
	}

	private static void line(ServerLevel level, Vec3 from, Vec3 to, SimpleParticleType particle) {
		Vfx.beam(level, from, to, particle, 0.3);
	}

	// ------------------------------------------------------------------ tick

	static void tick(int tick) {
		now = tick;
		// damage over time, once a second
		if (now % 20 == 0) {
			for (Iterator<Map.Entry<LivingEntity, Burn>> it = BLACK_BURN.entrySet().iterator(); it.hasNext();) {
				Map.Entry<LivingEntity, Burn> e = it.next();
				LivingEntity victim = e.getKey();
				if (!victim.isAlive() || e.getValue().until() <= now) {
					it.remove();
				} else if (blackFireImmune(victim)) {
					victim.removeEffect(dev.enderskills.registry.ModEffects.BLACK_FLAME);
					it.remove();
				} else {
					AbilityManager.damage(e.getValue().owner(), victim, e.getValue().perSecond());
					if (!victim.hasEffect(dev.enderskills.registry.ModEffects.BLACK_FLAME)) { // the effect is the look: it stays as long as the fire
						victim.addEffect(new MobEffectInstance(dev.enderskills.registry.ModEffects.BLACK_FLAME, Math.max(20, e.getValue().until() - now), 0, false, true, true));
					}
				}
			}
			for (Iterator<Map.Entry<LivingEntity, List<Dot>>> it = DOTS.entrySet().iterator(); it.hasNext();) {
				Map.Entry<LivingEntity, List<Dot>> e = it.next();
				e.getValue().removeIf(d -> d.until() < now);
				LivingEntity target = e.getKey();
				if (e.getValue().isEmpty() || !target.isAlive()) {
					it.remove();
					continue;
				}
				for (Dot d : List.copyOf(e.getValue())) {
					AbilityManager.damage(d.owner(), target, d.perSecond());
				}
			}
			for (Iterator<Map.Entry<LivingEntity, Timed>> it = HEALS.entrySet().iterator(); it.hasNext();) {
				Map.Entry<LivingEntity, Timed> e = it.next();
				if (e.getValue().until() < now || !e.getKey().isAlive()) {
					it.remove();
				} else {
					e.getKey().heal((float) e.getValue().value());
				}
			}
		}
		CHARMED.entrySet().removeIf(e -> e.getValue().until() <= now || !e.getKey().isAlive());
		DRAINED.entrySet().removeIf(e -> e.getValue().until() <= now || !e.getKey().isAlive());
		if (now % 5 == 0) {
			for (Map.Entry<Mob, Timed> e : CHARMED.entrySet()) {
				charmStep(e.getKey(), e.getValue());
			}
			for (Map.Entry<Mob, Timed> e : DRAINED.entrySet()) {
				Mob mob = e.getKey();
				mob.setTarget(null);
				mob.setLastHurtByMob(null);
				mob.getNavigation().stop();
				mob.getBrain().eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ATTACK_TARGET);
				if (now % 10 == 0) {
					((ServerLevel) mob.level()).sendParticles(ParticleTypes.ELECTRIC_SPARK, mob.getX(), mob.getY(1.0) + 0.4, mob.getZ(), 4, 0.3, 0.3, 0.3, 0.05);
				}
			}
		}
		TAUNTED.entrySet().removeIf(e -> e.getValue().until() <= now || !e.getKey().isAlive() || !e.getValue().owner().isAlive());
		TAUNTED.forEach((mob, t) -> {
			if (mob.getTarget() != t.owner()) {
				mob.setTarget(t.owner());
			}
		});
		PULLED.entrySet().removeIf(e -> e.getValue().until() <= now || !e.getKey().isAlive());
		PULLED.forEach((mob, t) -> {
			Vec3 d = t.owner().position().subtract(mob.position());
			if (d.lengthSqr() > 4) {
				Vec3 n = d.normalize().scale(t.value() * 0.12);
				mob.setDeltaMovement(mob.getDeltaMovement().add(n.x, 0.0, n.z));
			}
		});
		if (now % 10 == 0) { // a faint shimmer on whoever is invulnerable
			for (Map.Entry<LivingEntity, Timed> inv : INVINCIBLE.entrySet()) {
				LivingEntity who = inv.getKey();
				if (inv.getValue().until() > now && who.isAlive() && who.level() instanceof ServerLevel lv) {
					lv.sendParticles(ParticleTypes.END_ROD, who.getX(), who.getY(1.0), who.getZ(), 2, 0.4, 0.7, 0.4, 0.01);
				}
			}
		}
		INVINCIBLE.entrySet().removeIf(e -> e.getValue().until() <= now);
		FIRE_IMMUNE.entrySet().removeIf(e -> e.getValue().until() <= now);
		BOOSTED.entrySet().removeIf(e -> e.getValue().until() <= now);

		// voltaic sentinels: little hexagonal blocks floating around the caster (the first one close, the others patrolling up to the set
		// distance); each one zaps the nearest enemy near it every second with white-yellow lightning
		Vfx.skill = "voltaic_sentinel";
		for (Iterator<Timed> it = SENTINELS.values().iterator(); it.hasNext();) {
			Timed t = it.next();
			ServerPlayer p = t.owner();
			if (t.until() <= now || !p.isAlive()) {
				it.remove();
				continue;
			}
			ServerLevel level = (ServerLevel) p.level();
			EsSettings cfg = EsSettings.get();
			int n = (int) t.value();
			if (now % 10 == 0) {
				// the clients draw the blocks (kept alive by this); the position holds the server tick, so the blocks are drawn exactly where the zaps start
				Fx.send(level, "sentinel_view", Fx.ZONE, p.getId() + 1, p.getId(), p.position(), new Vec3(now, 0, 0), n, 20);
			}
			int every = Math.max(5, (int) Math.round(20.0 * Math.max(0.25, cfg.sentinelZapSeconds)));
			int stormEvery = Math.max(20, (int) Math.round(20.0 * Math.max(1.0, cfg.sentinelStormSeconds)));
			double range = v(p, "voltaic_sentinel", "RANGE");
			boolean stormLevel = Progression.data(p).level("voltaic_sentinel") >= cfg.sentinelStormLevel;
			float damage = (float) (v(p, "voltaic_sentinel", "DAMAGE") * AbilityManager.power(p));
			for (int i = 0; i < n; i++) {
				Vec3 orb = sentinelPos(p.position(), p.getId(), i, n, now, cfg);
				int key = p.getId() * 16 + i;
				boolean fire = (now + i * 4) % every == 0;
				// each sentinel keeps its own target (looked at again every few ticks): the enemies that have not noticed the owner yet come first
				LivingEntity target = null;
				if ((now + i * 3) % 4 == 0 || fire) {
					java.util.Set<Integer> claimed = new java.util.HashSet<>();
					for (int j = 0; j < n; j++) {
						Integer other = j == i ? null : SENTINEL_LOCKS.get(p.getId() * 16 + j);
						if (other != null) {
							claimed.add(other);
						}
					}
					target = sentinelTarget(p, orb, range, claimed);
					if (target == null) {
						SENTINEL_LOCKS.remove(key);
					} else {
						SENTINEL_LOCKS.put(key, target.getId());
					}
				} else if (SENTINEL_LOCKS.get(key) != null && level.getEntity(SENTINEL_LOCKS.get(key)) instanceof LivingEntity locked
						&& locked.isAlive() && locked.distanceToSqr(orb) <= range * range * 1.5) {
					target = locked;
				}
				// the sentinel's own crackle: tiny thin bolts and sparks around it, so it can be told apart
				if ((now + i) % 5 == 0) {
					Fx.send(level, "sentinel_spark", Fx.ZONE, 0, p.getId(), orb, null, i + 1, 6);
				}
				// level 40 and up: now and then they all strike together at a strong enemy (a lot of health) or at a crowd, with lightning from the sky
				if (stormLevel && (now - i * 2) % stormEvery == 0) {
					List<LivingEntity> foes = new ArrayList<>(around(p, p.position(), range + 4.0, false));
					foes.sort((a, b) -> Float.compare(b.getMaxHealth(), a.getMaxHealth()));
					boolean strong = !foes.isEmpty() && foes.get(0).getMaxHealth() >= 40.0F;
					if (!foes.isEmpty() && (strong || foes.size() >= 3)) {
						LivingEntity prey = strong && i % 2 == 0 ? foes.get(0) : foes.get(i % foes.size());
						Fx.send(level, "sentinel_storm", Fx.ZONE, 0, p.getId(), orb, prey.getEyePosition(), i + 1, 8);
						prey.invulnerableTime = 0;
						AbilityManager.damage(p, prey, damage * 1.6F);
						AbilityManager.stun(prey, 12);
						slow(prey, 60);
						level.playSound(null, prey.blockPosition(), SoundEvents.LIGHTNING_BOLT_THUNDER, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.35F, 1.6F + 0.1F * i);
						continue;
					}
				}
				if (target == null) {
					continue;
				}
				if (now % 3 == 0) { // a thin tether from the sentinel to the one it has locked on
					Fx.send(level, "sentinel_link", Fx.ZONE, 0, p.getId(), orb, target.getEyePosition(), i + 1, 4);
				}
				if (fire) {
					Fx.send(level, "sentinel_zap", Fx.ZONE, 0, p.getId(), orb, target.getEyePosition(), i + 1, 6);
					target.invulnerableTime = 0; // every sentinel's zap counts, even right after another one
					AbilityManager.damage(p, target, damage);
					slow(target, 40);
					level.playSound(null, target.blockPosition(), SoundEvents.LIGHTNING_BOLT_IMPACT, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.3F, 2.0F);
				}
			}
		}

		// ring of fire: enemies inside can't leave and burn
		Vfx.skill = "ring_of_fire";
		RINGS.removeIf(r -> r.until() <= now);
		for (Ring r : RINGS) {
			if (now % 4 == 0) {
				for (int i = 0; i < 16; i++) {
					double a = Math.PI * 2 * i / 16 + now * 0.05;
					r.level().sendParticles(ParticleTypes.FLAME, r.center().x + Math.cos(a) * r.radius(), r.center().y + 0.1,
							r.center().z + Math.sin(a) * r.radius(), 1, 0, 0.2, 0, 0.01);
				}
			}
			for (LivingEntity e : r.level().getEntitiesOfClass(LivingEntity.class, new AABB(r.center(), r.center()).inflate(r.radius() + 1.5, 3, r.radius() + 1.5),
					x -> x.isAlive() && !isAlly(r.owner(), x))) {
				Vec3 d = e.position().subtract(r.center());
				double dist = Math.sqrt(d.x * d.x + d.z * d.z);
				if (dist <= r.radius()) {
					if (e.getRemainingFireTicks() <= 0) {
						ignite(r.owner(), e, r.dot(), r.dotTicks());
					}
					if (dist > r.radius() - 0.8) { // keep them inside
						e.setDeltaMovement(-d.x / dist * 0.3, e.getDeltaMovement().y, -d.z / dist * 0.3);
						e.hurtMarked = true;
					}
				}
			}
		}

		// shockwave: one ring of the earthquake after the other
		for (Iterator<Quake> it = QUAKES.iterator(); it.hasNext();) {
			Quake q = it.next();
			if (!q.owner.isAlive() || q.owner.level() != q.level) {
				it.remove();
			} else if (now >= q.next) {
				Vfx.skill = "shockwave";
				quakeRing(q);
				q.ring++;
				q.next = now + q.step;
				if (q.ring > q.radius) {
					it.remove();
				}
			}
		}

		// blocks thrown by a Shockwave: when one has landed (or took too long, or was lost) its place is checked and the block put back if it is empty
		for (Iterator<Launched> it = LAUNCHED.iterator(); it.hasNext();) {
			Launched l = it.next();
			net.minecraft.world.entity.item.FallingBlockEntity fb = l.entity();
			boolean over = fb.isRemoved();
			if (!over && now < l.deadline()) {
				continue;
			}
			it.remove();
			if (fb.getRemovalReason() == net.minecraft.world.entity.Entity.RemovalReason.UNLOADED_TO_CHUNK) {
				continue; // its chunk went away: it is saved with the block and lands when the chunk is back
			}
			if (!over) {
				fb.discard();
			}
			if (fb.level() instanceof ServerLevel lv && lv.isInWorldBounds(l.pos()) && ChunkTickets.ready(lv, l.pos()) && lv.getBlockState(l.pos()).isAir()) {
				lv.setBlockAndUpdate(l.pos(), l.state());
			}
		}

		// golems of an earlier game (the list is gone, the saved golem is not): they crumble as soon as they are seen near a player
		if (now % 40 == 7) {
			for (ServerPlayer near : server == null ? List.<ServerPlayer>of() : server.getPlayerList().getPlayers()) {
				ServerLevel lv = (ServerLevel) near.level();
				for (IronGolem lost : lv.getEntitiesOfClass(IronGolem.class, near.getBoundingBox().inflate(128), e -> e.getTags().contains(GOLEM_TAG))) {
					if (GOLEMS.stream().noneMatch(x -> x.golem() == lost)) {
						lv.sendParticles(ParticleTypes.CLOUD, lost.getX(), lost.getY(1), lost.getZ(), 20, 0.5, 0.8, 0.5, 0.02);
						lost.discard();
					}
				}
			}
		}

		// golems
		for (Iterator<Golem> it = GOLEMS.iterator(); it.hasNext();) {
			Golem g = it.next();
			if (g.until() <= now || !g.golem().isAlive()) {
				if (g.golem().isAlive()) {
					((ServerLevel) g.golem().level()).sendParticles(ParticleTypes.CLOUD, g.golem().getX(), g.golem().getY(1), g.golem().getZ(), 20, 0.5, 0.8, 0.5, 0.02);
					g.golem().discard();
				}
				it.remove();
			} else if (now % 5 == 0) {
					golemThink(g);
				}
		}

		// home star: heat waves from the caster
		Vfx.skill = "home_star";
		for (Iterator<Map.Entry<UUID, Integer>> it = STAR_NEXT.entrySet().iterator(); it.hasNext();) {
			Map.Entry<UUID, Integer> e = it.next();
			ServerPlayer p = AbilityManager.player(e.getKey());
			if (p == null || !AbilityManager.isActive(p, "home_star")) {
				it.remove();
				continue;
			}
			if (now >= e.getValue()) {
				e.setValue(now + (int) Math.max(10, v(p, "home_star", "PULSE_INTERVAL")));
				ServerLevel level = (ServerLevel) p.level();
				for (LivingEntity ally : around(p, p.position(), v(p, "home_star", "RANGE"), true)) {
					for (LivingEntity enemy : around(p, ally.position(), v(p, "home_star", "PULSE_RANGE"), false)) {
						AbilityManager.damage(p, enemy, (float) (v(p, "home_star", "PULSE_DAMAGE") * AbilityManager.power(p)));
						ignite(p, enemy, v(p, "home_star", "PULSE_DOT"), (int) v(p, "home_star", "PULSE_DOT_DURATION"));
					}
					level.sendParticles(ParticleTypes.FLAME, ally.getX(), ally.getY(0.5), ally.getZ(), 30,
							v(p, "home_star", "PULSE_RANGE") / 2, 0.3, v(p, "home_star", "PULSE_RANGE") / 2, 0.02);
				}
				level.playSound(null, p.blockPosition(), SoundEvents.BLAZE_SHOOT, SoundSource.PLAYERS, dev.enderskills.logic.Vfx.vol() * 0.6F, 0.6F);
			}
		}
	}

	// ------------------------------------------------------------------ damage hooks

	/** False cancels the hit (Nearby Invincibility, Home Star fire immunity). */
	public static boolean allowDamage(LivingEntity victim, DamageSource source) {
		if (Parties.blocksDamage(victim, source)) {
			return false;
		}
		Timed t = INVINCIBLE.get(victim);
		if (t != null && t.until() > now && !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
			return false;
		}
		Timed f = FIRE_IMMUNE.get(victim);
		return f == null || f.until() <= now || !source.is(DamageTypeTags.IS_FIRE);
	}

	/** After a hit: Thorny strikes back, the stone golem stuns and mirrors damage. */
	public static void afterDamage(LivingEntity victim, DamageSource source, float taken) {
		Entity attacker = source.getEntity();
		if (victim instanceof ServerPlayer p && attacker instanceof LivingEntity a && source.getDirectEntity() == attacker
				&& AbilityManager.isActive(p, "thorny") && !AbilityManager.skillDamage) {
			AbilityManager.damage(p, a, (float) (v(p, "thorny", "DAMAGE") * AbilityManager.power(p)));
			((ServerLevel) p.level()).sendParticles(ParticleTypes.CRIT, a.getX(), a.getY(0.5), a.getZ(), 6, 0.3, 0.3, 0.3, 0.1);
		}
		if (attacker instanceof IronGolem golem && !AbilityManager.skillDamage) {
			for (Golem g : GOLEMS) {
				if (g.golem() == golem) {
					AbilityManager.stun(victim, g.stun());
					float mirror = (float) (g.owner().getAttributeValue(Attributes.ATTACK_DAMAGE) * g.mirror());
					AbilityManager.damage(g.owner(), victim, mirror);
				}
			}
		}
	}
}
