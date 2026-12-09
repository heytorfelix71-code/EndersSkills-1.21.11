package dev.enderskills.client.fx;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;
import org.joml.Vector3fc;

import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;

import dev.enderskills.data.EsSettings;
import dev.enderskills.network.EsNetwork;

/**
 * The look of the original Ender Skills (1.12.2) abilities: the cosmic "universe" shaders (black hole, gas cloud, rifts,
 * solar beams), the glow sprites with the original textures, the black fists of Shadow Jab, auras and icons.
 */
public final class OriginalFx {
	private static final int CAST = 0;
	private static final int ZONE = 1;
	private static final int BOLT = 2;
	private static final int HIT = 3;
	private static final int END = 4;

	private static final int FIRE = 0xFFE077;
	private static final int VOID = 0x5C1F66; // the original shader tint (0.36, 0.12, 0.4)
	private static final int[] CLOUD_COLORS = {0x1E0034, 0x260742, 0x30104F, 0x38185B, 0x401E68, 0x472476, 0x4E2A84, 0x5B3C8C,
		0x684C96, 0x765E9F, 0x836EA9};

	private static final class Fx {
		String skill;
		int phase;
		int id;
		int entity;
		Vec3 pos;
		Vec3 to;
		Vec3 dest;
		float radius;
		int life;
		int age;
		int lastSeen;
		/** A portal that is closing: the age it is gone at, and how long its fade lasts (0 = not closing). */
		int dieAt;
		int dieLen;
		boolean ended;
		long seed;
		net.minecraft.world.entity.monster.zombie.Zombie creature;
		Vec3 origin;
		Vec3 dir;
		final ArrayDeque<Vec3> trail = new ArrayDeque<>();
	}

	private static final class Sprite {
		String tex;
		boolean add;
		double x, y, z, px, py, pz, vx, vy, vz;
		int rgb;
		float alpha;
		float half;
		int age;
		int life;
		float gravity;
		boolean shrink = true;
		float roll;
		/** > 0: the texture is a strip of this many animation frames (Minecraft's fire). */
		int frames;
		int frame0;
		/** Drawn as a fire block (four leaning planes) instead of a square facing the camera. */
		boolean block;
	}

	private static final class Fist {
		Vec3 pos;
		Vec3 prev;
		Vec3 motion;
		int age;
	}

	private static final List<Fx> EFFECTS = new ArrayList<>();
	/** Reused every frame (no new memory per frame). */
	private static final FxBuffers BUFFERS = new FxBuffers();
	private static final Map<Integer, Fx> BOLTS = new HashMap<>();
	private static final List<Sprite> SPRITES = new ArrayList<>();
	private static final List<Fist> FISTS = new ArrayList<>();

	/** A jagged electric arc between two points (the original Lightning effect). */
	private static final class Arc {
		Vec3 a;
		Vec3 b;
		int color;
		int age;
		int life;
		long seed;
	}

	private static final List<Arc> ARCS = new ArrayList<>();
	private static final java.util.Set<String> ELECTRIC = java.util.Set.of("shocking_aura", "electric_pulse", "magnetic_pull",
			"power_drain", "energize", "voltaic_sentinel");
	private static final RandomSource R = RandomSource.create();
	private static int clock;

	/** When the local player last stood at a linked portal (milliseconds). */
	private static long nearPortalAt;

	/** The local player stood at a linked portal a moment ago, so a dimension change now is a walk through it. */
	public static boolean justAtPortal() {
		return net.minecraft.util.Util.getMillis() - nearPortalAt < 2000L;
	}

	private OriginalFx() {
	}

	/** Set by the ability keys: the local player is holding jump to hover right now. */
	public static boolean localHovering;

	private static boolean hovering(Entity e) {
		if (e == null || e.onGround()) {
			return false;
		}
		if (e == Minecraft.getInstance().player) {
			return localHovering;
		}
		return Math.abs(e.getDeltaMovement().y) < 0.2;
	}

	/** The original-style effects are on (they draw the Black Hole). */
	public static boolean active() {
		return enabled();
	}

	private static boolean enabled() {
		return EsSettings.get().vfxStyle != EsSettings.VfxStyle.CURRENT;
	}

	public static void reset() {
		FRAMES.clear();
		EFFECTS.clear();
		BOLTS.clear();
		SPRITES.clear();
		FISTS.clear();
		ARCS.clear();
	}

	// ------------------------------------------------------------------ incoming

	public static void add(EsNetwork.SkillFx p) {
		Minecraft mc = Minecraft.getInstance();
		if (!enabled() || mc.level == null) {
			return;
		}
		if (p.phase() == BOLT) {
			Fx b = BOLTS.get(p.id());
			if (b == null) {
				b = fx(p);
				BOLTS.put(p.id(), b);
			} else {
				b.pos = new Vec3(p.x(), p.y(), p.z());
				b.to = new Vec3(p.tx(), p.ty(), p.tz());
			}
			b.lastSeen = clock;
			b.trail.addFirst(b.pos);
			while (b.trail.size() > 12) {
				b.trail.removeLast();
			}
			return;
		}
		if (p.phase() == END) {
			if (p.id() != 0) {
				Fx b = BOLTS.remove(p.id());
				if (b != null) {
					boltEnd(mc.level, b, new Vec3(p.x(), p.y(), p.z()));
				}
			} else {
				EFFECTS.removeIf(e -> e.skill.equals(p.skill()) && e.entity == p.entity());
			}
			return;
		}
		if (p.skill().endsWith("_view") && p.id() != 0) {
			// a portal ring that is kept alive by the server: refresh it instead of stacking a new one
			for (Fx old : EFFECTS) {
				if (old.id == p.id() && old.skill.equals(p.skill())) {
					old.pos = new Vec3(p.x(), p.y(), p.z());
					if (old.skill.equals("sentinel_view")) {
						old.to = new Vec3(p.tx(), p.ty(), p.tz()); // the server tick, to place the sentinels exactly where the server has them
						old.lastSeen = clock;
					}
					old.radius = Math.max(0.3F, p.radius());
					if (p.ticks() < 0) { // closing: the server says how long is left, the portal fades away over it
						markDying(old, -p.ticks());
					} else {
						old.life = old.age + Math.max(10, p.ticks());
					}
					return;
				}
			}
		}
		Fx e = fx(p);
		if (p.phase() == HIT) {
			e.life = 20;
			hit(mc.level, e);
		} else {
			e.life = p.ticks() > 0 ? p.ticks() : 20;
			if (p.ticks() < 0 && p.skill().endsWith("_view")) {
				markDying(e, -p.ticks());
			}
			Entity caster = mc.level.getEntity(p.entity());
			e.dest = caster != null ? caster.position() : e.pos;
			start(mc.level, e);
		}
		if (EFFECTS.size() < 400) {
			EFFECTS.add(e);
		}
	}

	/** A closing portal: it is gone `left` ticks from now; its fade-out starts at the first message and lasts until then. */
	private static void markDying(Fx e, int left) {
		left = Math.max(1, left);
		if (e.dieLen == 0) {
			e.dieLen = left;
		}
		e.dieAt = e.age + left;
		e.life = e.dieAt + 2;
	}

	private static Fx fx(EsNetwork.SkillFx p) {
		Fx e = new Fx();
		e.skill = p.skill();
		e.phase = p.phase();
		e.id = p.id();
		e.entity = p.entity();
		e.pos = new Vec3(p.x(), p.y(), p.z());
		e.to = new Vec3(p.tx(), p.ty(), p.tz());
		e.radius = Math.max(0.3F, p.radius());
		e.seed = R.nextLong();
		e.lastSeen = clock;
		Minecraft mc = Minecraft.getInstance();
		Entity caster = mc.level == null ? null : mc.level.getEntity(p.entity());
		if (caster != null && p.phase() == CAST) {
			e.origin = caster.getEyePosition().add(0, -0.4, 0);
			e.dir = dev.enderskills.client.CrosshairAim.look(caster, 1F).normalize();
		}
		return e;
	}

	// ------------------------------------------------------------------ amounts and colors

	private static int n(String skill, int count) {
		EsSettings s = EsSettings.get();
		double k = s.vfxDensity * s.skillParticles.getOrDefault(skill, 1.0) * dev.enderskills.logic.Quality.particles();
		if (k <= 0) {
			return 0;
		}
		return Math.max(1, Math.min(Math.max(1, s.maxParticlesPerEffect), (int) Math.round(count * k)));
	}

	private static int color(String skill, int def) {
		Integer c = EsSettings.get().skillColors.get(skill);
		return c == null ? def : c;
	}

	private static Sprite sprite(String tex, boolean add, double x, double y, double z, double vx, double vy, double vz, int rgb, float half, int life) {
		Sprite s = new Sprite();
		s.tex = tex;
		s.add = add;
		s.x = s.px = x;
		s.y = s.py = y;
		s.z = s.pz = z;
		s.vx = vx;
		s.vy = vy;
		s.vz = vz;
		s.rgb = rgb;
		s.alpha = 1F;
		s.half = half;
		s.life = Math.max(1, life);
		s.roll = R.nextFloat() * 6.28F;
		if (SPRITES.size() < 4000) {
			SPRITES.add(s);
		}
		return s;
	}

	/** Original "luminescence" glow (scale like the original: half size = 0.1 x scale). */
	private static Sprite glow(double x, double y, double z, double vx, double vy, double vz, int rgb, float scale, int life) {
		return sprite("glow_particle", true, x, y, z, vx, vy, vz, rgb, scale * 0.1F, life);
	}

	/**
	 * One flame of a fire ability. ORIGINAL style: Minecraft's own animated fire (as it is for the normal Fire class, only tinted when the
	 * skill has a custom color) and its black version for the Black Flame class. LIGHT style: the soft glow sprites of before.
	 */
	private static void flame(String skill, boolean black, double x, double y, double z, double vx, double vy, double vz, float scale, int life) {
		EsSettings cfg = EsSettings.get();
		Integer custom = cfg.skillColors.get(skill);
		extras(black, custom, x, y, z, scale);
		if (cfg.flameStyle != EsSettings.FlameStyle.ORIGINAL) {
			if (black) {
				dark(x, y, z, vx, vy, vz, scale, life);
			} else {
				glow(x, y, z, vx, vy, vz, custom == null ? FIRE : custom, scale, life);
			}
			return;
		}
		// Minecraft's own fire texture (the one of your resource pack, an improved-fire pack included), on a fire-block shape; the Black Flame
		// class uses the same fire tinted dark violet (a custom color of the skill replaces the tint)
		// the Black Flame class uses the mod's own gray fire texture darkened to black (no violet): the same fire block shape
		String texture = black ? "enderskills:textures/fx/black_flame_" + (R.nextBoolean() ? 1 : 0) + ".png" : "minecraft:textures/block/fire_" + (R.nextBoolean() ? 1 : 0) + ".png";
		int tint = custom != null ? custom : 0xFFFFFF; // the black flame texture already is black with white details
		Sprite s = sprite("id:" + texture, false, x, y, z, vx, vy + 0.012, vz, tint, scale * 0.11F, life);
		s.roll = 0F;
		s.block = true;
		s.frames = framesOf(texture);
		s.frame0 = R.nextInt(s.frames);
	}

	/**
	 * What makes a flame look alive: sparks that fly up and cool down, a wisp of smoke and a soft glow that lights the air around it. Fire sparks
	 * go from yellow to orange; the Black Flame has dark-gray embers and black smoke (no color).
	 */
	private static void extras(boolean black, Integer custom, double x, double y, double z, float scale) {
		if (EsSettings.get().vfxDensity <= 0) {
			return;
		}
		float k = Math.min(2.5F, scale * 0.18F);
		if (R.nextInt(3) == 0) {
			int spark = custom != null ? custom : black ? (R.nextBoolean() ? 0x6A6A74 : 0xB8B8C4) : (R.nextBoolean() ? 0xFFC04A : 0xFF7A1A);
			Sprite s = mote(x + rr() * 0.3, y + R.nextDouble() * 0.3, z + rr() * 0.3, rr() * 0.04, 0.05 + R.nextDouble() * 0.06, rr() * 0.04, spark, 0.7F + k * 0.4F, 16 + R.nextInt(14));
			s.gravity = -0.002F;
			s.shrink = true;
		}
		if (R.nextInt(5) == 0) {
			var level = Minecraft.getInstance().level;
			if (level != null) {
				vanilla(level, black ? ParticleTypes.LARGE_SMOKE : ParticleTypes.SMOKE, x, y + 0.3, z, rr() * 0.01, 0.04, rr() * 0.01);
			}
		}
		if (!black && R.nextInt(3) == 0) { // the glow of the fire on the air around it
			Sprite g = glow(x, y + 0.2, z, 0, 0.01, 0, custom != null ? custom : 0xFF8A2A, 3F + k * 2F, 10);
			s_dim(g);
		}
	}

	private static void s_dim(Sprite s) {
		s.shrink = true;
	}

	private static final Map<String, Integer> FRAMES = new HashMap<>();

	/** How many animation frames a fire texture strip has (its height over its width; the pack may use a bigger or longer one): 32 when unknown. */
	private static int framesOf(String texture) {
		return FRAMES.computeIfAbsent(texture, id -> {
			try {
				net.minecraft.resources.Identifier ident = net.minecraft.resources.Identifier.tryParse(id);
				var res = ident == null ? java.util.Optional.<net.minecraft.server.packs.resources.Resource>empty() : Minecraft.getInstance().getResourceManager().getResource(ident);
				if (res.isPresent()) {
					try (java.io.InputStream in = res.get().open()) {
						byte[] head = in.readNBytes(24);
						if (head.length == 24) {
							int w = (head[16] & 255) << 24 | (head[17] & 255) << 16 | (head[18] & 255) << 8 | (head[19] & 255);
							int h = (head[20] & 255) << 24 | (head[21] & 255) << 16 | (head[22] & 255) << 8 | (head[23] & 255);
							if (w > 0 && h >= w) {
								return Math.max(1, Math.min(256, h / w));
							}
						}
					}
				}
			} catch (java.io.IOException | RuntimeException e) {
				// the usual 32 frames below
			}
			return 32;
		});
	}

	private static Sprite dark(double x, double y, double z, double vx, double vy, double vz, float scale, int life) {
		return sprite("glow_particle_negative", false, x, y, z, vx, vy, vz, 0xFFFFFF, scale * 0.1F, life);
	}

	private static Sprite mote(double x, double y, double z, double vx, double vy, double vz, int rgb, float scale, int life) {
		return sprite("mote", true, x, y, z, vx, vy, vz, rgb, scale * 0.1F, life);
	}

	private static void icon(String tex, double x, double y, double z, int rgb) {
		Sprite s = sprite(tex, false, x + (R.nextDouble() - 0.5) * 0.6, y + R.nextDouble() * 0.4, z + (R.nextDouble() - 0.5) * 0.6,
				0, 0.04, 0, rgb, 0.18F, 20);
		s.shrink = false;
		s.roll = 0;
	}

	private static void vanilla(ClientLevel level, ParticleOptions p, double x, double y, double z, double vx, double vy, double vz) {
		level.addParticle(p, x, y, z, vx, vy, vz);
	}

	private static double g() {
		return R.nextGaussian();
	}

	private static double rr() {
		return R.nextDouble() - 0.5;
	}

	// ------------------------------------------------------------------ one-shot effects

	private static void start(ClientLevel level, Fx e) {
		Vec3 c = e.pos;
		Vec3 t = e.to;
		Vec3 d = e.dest;
		switch (e.skill) {
			case "sentinel_zap" -> {
				// lightning from the little block to the enemy it zaps, in that sentinel's own tint, with a flash at the block
				int zap = sentinelTint(Math.round(e.radius));
				for (int i = 0; i < 2; i++) {
					bolt(e.pos, e.to, zap, 5);
				}
				strike(e.to, 1.0, zap);
				glow(e.pos.x, e.pos.y, e.pos.z, 0, 0, 0, zap, 5F, 6);
			}
			case "sentinel_link" -> {
				// the thin tether: this sentinel is locked on that enemy
				arc(e.pos, e.to, sentinelTint(Math.round(e.radius)), 3);
			}
			case "sentinel_spark" -> {
				// the sentinel's own crackle: a few tiny thin bolts and a spark
				int tint = sentinelTint(Math.round(e.radius));
				for (int i = 0; i < 1 + R.nextInt(2); i++) {
					arc(e.pos, e.pos.add(g() * 0.9, g() * 0.9, g() * 0.9), tint, 3);
				}
				mote(e.pos.x + rr() * 0.2, e.pos.y + rr() * 0.2, e.pos.z + rr() * 0.2, g() * 0.03, g() * 0.03, g() * 0.03, tint, 1.2F, 8);
			}
			case "sentinel_storm" -> {
				// all the sentinels strike together: a thick bolt from each block, lightning from the sky on the target and a burst of sparks
				int tint = sentinelTint(Math.round(e.radius));
				for (int i = 0; i < 3; i++) {
					bolt(e.pos, e.to, tint, 7);
				}
				for (int i = 0; i < 2; i++) {
					strike(e.to, 0.6, 0xFFFFFF);
				}
				glow(e.pos.x, e.pos.y, e.pos.z, 0, 0, 0, tint, 7F, 8);
				for (int i = 0; i < n("voltaic_sentinel", 8); i++) {
					mote(e.to.x + rr() * 0.6, e.to.y + rr() * 0.6, e.to.z + rr() * 0.6, g() * 0.1, g() * 0.1, g() * 0.1, tint, 2F, 12);
				}
			}
			case "teleport", "warp" -> {
				for (Vec3 end : new Vec3[] {c, d}) {
					for (int i = 0; i < n(e.skill, 20); i++) { // a ring of light that spreads out on the ground and a spiral that climbs
						double a = Math.PI * 2 * i / 20.0;
						mote(end.x, end.y + 0.1, end.z, Math.cos(a) * 0.16, 0.0, Math.sin(a) * 0.16, 0xE070FF, 1.6F, 12);
						mote(end.x + Math.cos(a) * 0.7, end.y + i * 0.12, end.z + Math.sin(a) * 0.7, -Math.sin(a) * 0.05, 0.05, Math.cos(a) * 0.05, 0xFFFFFF, 1.2F, 18);
					}
					for (int i = 0; i < n(e.skill, 14); i++) {
						glow(end.x + rr() * 1.6, end.y + R.nextDouble() * 2.8, end.z + rr() * 1.6, g() * 0.03, 0.02 + R.nextDouble() * 0.03, g() * 0.03,
								R.nextBoolean() ? 0xE070FF : 0xFFFFFF, 1.5F + R.nextFloat() * 2F, 30 + R.nextInt(20));
					}
				}
			}
			case "explode" -> {
				for (int i = 0; i < n(e.skill, 25); i++) {
					glow(d.x + rr(), d.y + 1 + rr(), d.z + rr(), g() * 0.25, g() * 0.25, g() * 0.25, color(e.skill, FIRE), 3F + R.nextFloat() * 3F, 20);
				}
			}
			case "heal_self", "heal_other", "nearby_invincibility", "heal_aura" -> {
				Vec3 at = e.skill.equals("heal_other") ? t : d;
				for (int i = 0; i < n(e.skill, 6); i++) {
					icon("plus", at.x, at.y + 1.2, at.z, color(e.skill, 0x5CFF5C));
				}
			}
			case "taunt", "charm" -> {
				for (int i = 0; i < n(e.skill, 5); i++) {
					icon("angry", t.x, t.y + 1.6, t.z, 0xFFFFFF);
				}
			}
			case "sacrifice" -> {
				for (int i = 0; i < n(e.skill, 6); i++) {
					icon("cross", d.x, d.y + 1.2, d.z, color(e.skill, 0xC00010));
				}
			}
			case "dash", "shockwave" -> {
				BlockState ground = level.getBlockState(BlockPos.containing(c.x, c.y - 0.5, c.z));
				if (!ground.isAir()) {
					BlockParticleOption crack = new BlockParticleOption(ParticleTypes.BLOCK, ground);
					int count = e.skill.equals("dash") ? 20 : 60;
					for (int i = 0; i < n(e.skill, count); i++) {
						double a = R.nextDouble() * Math.PI * 2;
						double r = e.skill.equals("dash") ? R.nextDouble() * 0.6 : R.nextDouble() * e.radius;
						vanilla(level, crack, c.x + Math.cos(a) * r, c.y + 0.1, c.z + Math.sin(a) * r, Math.cos(a) * 0.2, 0.3, Math.sin(a) * 0.2);
					}
				}
			}
			case "extra_jump" -> {
				for (int i = 0; i < n(e.skill, 16); i++) {
					double a = Math.PI * 2 * i / 16;
					vanilla(level, ParticleTypes.CLOUD, d.x, d.y, d.z, Math.cos(a) * 0.15, -0.05, Math.sin(a) * 0.15);
				}
			}
			case "push", "pull" -> {
				boolean push = e.skill.equals("push");
				for (int i = 0; i < n(e.skill, 30); i++) {
					double a = R.nextDouble() * Math.PI * 2;
					double r = push ? 0.5 : e.radius;
					double sp = push ? 0.5 : -0.4;
					mote(d.x + Math.cos(a) * r, d.y + 1 + rr(), d.z + Math.sin(a) * r, Math.cos(a) * sp, 0, Math.sin(a) * sp,
							color(e.skill, 0xE8F6FF), 4F, 12);
				}
			}
			case "syphon" -> {
				for (int i = 0; i < n(e.skill, 20); i++) {
					double a = R.nextDouble() * Math.PI * 2;
					Vec3 from = d.add(Math.cos(a) * e.radius, 1 + rr(), Math.sin(a) * e.radius);
					Vec3 v = d.add(0, 1, 0).subtract(from).scale(1 / 15.0);
					mote(from.x, from.y, from.z, v.x, v.y, v.z, color(e.skill, 0xB00010), 3F, 15);
				}
			}
			case "energize", "power_boost", "overheat", "warm_heart", "hasten" -> {
				int col = switch (e.skill) {
					case "energize" -> 0x8FE8FF;
					case "power_boost" -> 0xB070FF;
					case "hasten" -> 0xFFFFFF;
					default -> 0xFF8A2A;
				};
				for (int i = 0; i < n(e.skill, 16); i++) {
					double a = R.nextDouble() * Math.PI * 2;
					mote(d.x + Math.cos(a) * 0.6, d.y + R.nextDouble() * 0.4, d.z + Math.sin(a) * 0.6, 0, 0.08 + R.nextDouble() * 0.06, 0,
							color(e.skill, col), 2.5F, 20);
				}
			}
			case "invisibility", "fog" -> {
				for (int i = 0; i < n(e.skill, 30); i++) {
					vanilla(level, ParticleTypes.LARGE_SMOKE, d.x + rr() * 2, d.y + R.nextDouble() * 2, d.z + rr() * 2, 0, 0.02, 0);
				}
			}
			default -> {
			}
		}
	}

	private static void hit(ClientLevel level, Fx e) {
		Vec3 c = e.pos;
		double h = Math.max(0.5, e.radius);
		if (ELECTRIC.contains(e.skill)) { // the bolt that hits a mob
			int col = color(e.skill, 0x9FEFFF);
			for (int i = 0; i < 2; i++) {
				bolt(c.add(g() * 0.8, 8, g() * 0.8), c.add(0, Math.max(0.5, h * 0.5), 0), col, 5);
			}
		}
		switch (e.skill) {
			case "bleed", "blood_pool" -> {
				for (int i = 0; i < n(e.skill, 3); i++) {
					icon("minus", c.x, c.y + h + 0.2, c.z, color(e.skill, 0xC00010));
				}
			}
			case "contaminate" -> {
				for (int i = 0; i < n(e.skill, 2); i++) {
					icon("skull", c.x, c.y + h + 0.2, c.z, color(e.skill, 0x7CFF4A));
				}
			}
			case "life_steal" -> {
				for (int i = 0; i < n(e.skill, 8); i++) {
					mote(c.x + rr(), c.y + h * 0.6 + rr(), c.z + rr(), 0, 0.06, 0, color(e.skill, 0xB00010), 3F, 16);
				}
			}
			case "fireball", "flaming_breath", "flaming_rain", "focus_flame", "fire_spirit" -> {
				for (int i = 0; i < n(e.skill, 6); i++) {
					flame(e.skill, false, c.x + rr() * 0.6, c.y + h * 0.5 + rr(), c.z + rr() * 0.6, 0, 0.04, 0, 4F, 12);
				}
			}
			case "black_scouring_flame", "black_volley_flame", "black_flame_ball" -> {
				for (int i = 0; i < n(e.skill, 3); i++) {
					mote(c.x + rr() * 0.4, c.y + h * 0.5 + rr() * 0.6, c.z + rr() * 0.4, g() * 0.03, 0.03, g() * 0.03, color(e.skill, 0x4A4A54), 2.4F, 12);
				}
			}
			case "black_raging_flame_ball", "black_flare_flame",
					"black_blessing_flame" -> {
				for (int i = 0; i < n(e.skill, 6); i++) {
					flame(e.skill, true, c.x + rr() * 0.6, c.y + h * 0.5 + rr(), c.z + rr() * 0.6, 0, 0.04, 0, 5F, 14);
				}
			}
			case "gloom", "grasp", "shadow_jab", "shadow" -> {
				for (int i = 0; i < n(e.skill, 4); i++) {
					vanilla(level, ParticleTypes.SQUID_INK, c.x + rr() * 0.5, c.y + h * 0.5 + rr(), c.z + rr() * 0.5, 0, 0.02, 0);
				}
			}
			default -> {
			}
		}
	}

	private static void boltEnd(ClientLevel level, Fx b, Vec3 at) {
		switch (b.skill) {
			case "fireball" -> {
				vanilla(level, ParticleTypes.EXPLOSION, at.x, at.y, at.z, 0, 0, 0);
				for (int i = 0; i < n(b.skill, 20); i++) {
					flame(b.skill, false, at.x, at.y, at.z, g() * 0.2, g() * 0.2, g() * 0.2, 4F + R.nextFloat() * 4F, 18);
				}
			}
			case "black_volley_flame", "black_scouring_flame", "black_flame_ball" -> {
				vanilla(level, ParticleTypes.SMOKE, at.x, at.y, at.z, 0, 0.03, 0);
				for (int i = 0; i < n(b.skill, 4); i++) {
					mote(at.x + rr() * 0.2, at.y + rr() * 0.2, at.z + rr() * 0.2, g() * 0.05, g() * 0.05, g() * 0.05, color(b.skill, 0x4A4A54), 2.2F, 12);
				}
			}
			case "black_raging_flame_ball" -> {
				vanilla(level, ParticleTypes.LARGE_SMOKE, at.x, at.y, at.z, 0, 0.05, 0);
				for (int i = 0; i < n(b.skill, 20); i++) {
					flame(b.skill, true, at.x, at.y, at.z, g() * 0.15, g() * 0.15, g() * 0.15, 6F + R.nextFloat() * 4F, 20);
				}
			}
			default -> {
			}
		}
	}

	// ------------------------------------------------------------------ tick

	public static void tick(Minecraft mc) {
		ClientLevel level = mc.level;
		if (level == null || mc.isPaused()) {
			return;
		}
		clock++;
		if (mc.player != null) {
			// standing at a linked portal: a dimension change in the next moments comes from it (see ClientPacketListenerSeamlessMixin)
			for (Fx e : EFFECTS) {
				double reach = e.radius + 3.0;
				if (e.skill.equals("portal_view") && e.pos.distanceToSqr(mc.player.position()) < reach * reach) {
					nearPortalAt = net.minecraft.util.Util.getMillis();
					break;
				}
			}
		}
		if (clock % 2 == 0) {
			for (Entity burning : level.entitiesForRendering()) { // creatures burning with black fire: black flames with white details all over them
				if (burning instanceof net.minecraft.world.entity.LivingEntity living && living.isAlive() && living.distanceToSqr(mc.gameRenderer.getMainCamera().position()) < 48.0 * 48.0
						&& living.hasEffect(dev.enderskills.registry.ModEffects.BLACK_FLAME)) {
					blackBurning(living);
				}
			}
		}
		for (Iterator<Fx> it = EFFECTS.iterator(); it.hasNext();) {
			Fx e = it.next();
			e.age++;
			if (e.age > e.life) {
				if (e.skill.equals("rain_ball")) {
					rainSplash(e.to);
				}
				it.remove();
				continue;
			}
			emit(level, e);
			if (e.skill.equals("portal_view") && Math.abs(e.to.y - e.pos.y) < 0.5) {
				PortalWindowClient.want(e.id, e.pos.add(0, Math.max(1.1, Math.min(e.radius, 2.2)) + 0.02, 0));
			}
		}
		for (Iterator<Fx> it = BOLTS.values().iterator(); it.hasNext();) {
			Fx b = it.next();
			if (clock - b.lastSeen > 4) {
				it.remove();
				continue;
			}
			b.age++;
			emitBolt(level, b);
		}
		for (Iterator<Sprite> it = SPRITES.iterator(); it.hasNext();) {
			Sprite s = it.next();
			s.px = s.x;
			s.py = s.y;
			s.pz = s.z;
			s.x += s.vx;
			s.y += s.vy;
			s.z += s.vz;
			s.vy -= s.gravity;
			if (++s.age >= s.life) {
				it.remove();
			}
		}
		ARCS.removeIf(a -> ++a.age > a.life);
		for (Iterator<Fist> it = FISTS.iterator(); it.hasNext();) {
			Fist f = it.next();
			f.prev = f.pos;
			f.pos = f.pos.add(f.motion);
			if (++f.age > 5) {
				it.remove();
			}
		}
	}

	private static void arc(Vec3 a, Vec3 b, int color, int life) {
		if (ARCS.size() < 300) {
			Arc arc = new Arc();
			arc.a = a;
			arc.b = b;
			arc.color = color;
			arc.life = life;
			arc.seed = R.nextLong();
			ARCS.add(arc);
		}
	}

	private static Vec3 around(Vec3 c, double r) {
		double a = R.nextDouble() * Math.PI * 2;
		double d = r * (0.5 + R.nextDouble() * 0.5);
		return c.add(Math.cos(a) * d, R.nextDouble() * 1.8, Math.sin(a) * d);
	}

	/** Electric arcs of the Electric tree. */
	private static void electric(Fx e, Vec3 c) {
		int col = color(e.skill, 0x9FEFFF);
		Vec3 mid = c.add(0, 1, 0);
		float r = Math.max(1.5F, Math.min(8F, e.radius));
		switch (e.skill) {
			case "shocking_aura" -> {
				for (int i = 0; i < n(e.skill, 3); i++) {
					bolt(mid, around(c, r), col, 3);
				}
				if (e.age % 4 == 0) {
					strike(c, r, col);
				}
				if (e.age % 5 == 0) {
					chain(mid, r, col);
				}
			}
			case "electric_pulse" -> {
				if (e.age < 10) {
					for (int i = 0; i < n(e.skill, 8); i++) {
						bolt(mid, around(c, r * Math.min(1.0, e.age / 6.0 + 0.3)), col, 4);
					}
					if (e.age % 2 == 0) {
						strike(c, r, col);
					}
				}
				if (e.age == 0 || e.age == 4) {
					chain(mid, r, col);
				}
			}
			case "magnetic_pull" -> {
				for (int i = 0; i < n(e.skill, 3); i++) {
					bolt(around(c, r), mid, col, 3);
				}
				if (e.age % 6 == 0) {
					strike(c, 0.5, col);
				}
			}
			case "power_drain" -> {
				if (e.age % 2 == 0) {
					bolt(e.to.add(0, 1, 0), mid, col, 3);
					bolt(e.to.add(0, 1.5, 0), mid.add(0, 0.4, 0), col, 3);
				}
			}
			case "energize" -> {
				if (e.age < 40 && e.age % 2 == 0) {
					bolt(c.add(0, 0.1, 0), c.add((R.nextDouble() - 0.5) * 1.6, 2.2, (R.nextDouble() - 0.5) * 1.6), col, 3);
					if (e.age % 6 == 0) {
						strike(c, 1.5, col);
					}
				}
			}
			case "voltaic_sentinel" -> {
				// the sentinels themselves are drawn by the "sentinel_view" the server keeps refreshing, and their zaps are "sentinel_zap"
			}
			default -> {
			}
		}
	}

	/** A bolt with a couple of forks. */
	/**
	 * The Voltaic Sentinels: little 3D hexagonal blocks, white with a bit of yellow, floating around the caster with a soft glow, now and then
	 * crackling. Their places are worked out from the time exactly like on the server (the first close above, the others patrolling).
	 */
	private static void sentinels(MultiBufferSource buffers, Matrix4f m, net.minecraft.client.Camera camera, Vec3 cam, Fx e, float partial, float fade, double time) {
		Minecraft mc = Minecraft.getInstance();
		Entity owner = mc.level == null ? null : mc.level.getEntity(e.entity);
		if (owner == null || !owner.isAlive()) {
			return;
		}
		Vec3 base = owner.getPosition(partial);
		time = e.to.x + (clock - e.lastSeen) + partial; // the server's tick: the same positions the zaps start from
		int n = Math.max(1, Math.round(e.radius));
		EsSettings cfg = EsSettings.get();
		VertexConsumer solid = buffers.getBuffer(FxDraw.dark());
		VertexConsumer glow = buffers.getBuffer(FxDraw.additive("glow_particle"));
		double size = Math.max(0.05, cfg.sentinelSize);
		int custom = color("voltaic_sentinel", -1);
		int top = custom == -1 ? 0xFFFFF4 : custom;
		int sideA = custom == -1 ? 0xFFF7C8 : custom;
		int sideB = custom == -1 ? 0xFFE98C : custom;
		for (int i = 0; i < n; i++) {
			Vec3 p = dev.enderskills.logic.DefenseAbilities.sentinelPos(base, owner.getId(), i, n, time, cfg).subtract(cam);
			double flicker = 0.75 + 0.25 * Math.sin(time * 0.7 + i * 2.0);
			switch (cfg.sentinelShape) {
				case HEXAGON -> FxDraw.hexPrism(solid, m, p, size, size * 0.8, time * 0.09 + i * 1.3, 0.35, FxDraw.argb(top, 1F), FxDraw.argb(sideA, 1F), FxDraw.argb(sideB, 1F));
				case SQUARE -> {
					double a = time * 0.08 + i * 1.7;
					FxDraw.box(solid, m, p, new Vec3(Math.cos(a), 0.6, Math.sin(a)), size * 1.5, size * 1.5, FxDraw.argb(sideA, 1F));
				}
				default -> { // a small glowing orb: a bright white-yellow core with a soft halo
					VertexConsumer orb = buffers.getBuffer(net.minecraft.client.renderer.rendertype.RenderTypes.lightning());
					FxDraw.sphere(orb, m, p.x, p.y, p.z, size * 0.75, FxDraw.argb(top, 1F), 12);
					FxDraw.sphere(orb, m, p.x, p.y, p.z, size * 1.15, FxDraw.argb(sentinelTint(i + 1), (float) (0.35 * flicker) * fade), 10);
				}
			}
			FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), p.x, p.y, p.z, size * 3.0, 0F,
				FxDraw.argb(sentinelTint(i + 1), (float) (0.45 * flicker) * fade));
		}
	}

	/** One tint for each sentinel (so its bolts and its halo match): white-yellow, ice blue, pink-white, pale green; a custom color replaces them. */
	private static int sentinelTint(int number) {
		int custom = color("voltaic_sentinel", -1);
		if (custom != -1) {
			return custom;
		}
		return new int[] {0xFFF2B8, 0xBDEBFF, 0xFFC8F2, 0xC8FFC0}[Math.floorMod(number - 1, 4)];
	}

	/** Flames of the black fire on a burning creature: spread over its body, rising, about the size of the creature. */
	private static void blackBurning(net.minecraft.world.entity.LivingEntity e) {
		net.minecraft.world.phys.AABB box = e.getBoundingBox();
		double xs = box.getXsize();
		double ys = box.getYsize();
		float scale = (float) (1.0 + 0.9 * Math.max(xs, ys));
		int count = Math.max(1, Math.min(3, (int) Math.round(xs * ys * 0.8)));
		for (int i = 0; i < n("black_flame_ball", count); i++) {
			flame("black_flame_ball", true, box.minX + R.nextDouble() * xs, box.minY + R.nextDouble() * ys * 0.9, box.minZ + R.nextDouble() * box.getZsize(),
					0, 0.015, 0, scale, 9 + R.nextInt(6));
		}
	}

	/** Where a falling ball of Flaming Rain is at this moment (it falls in a straight line, a little faster at the end). */
	private static Vec3 rainBallAt(Fx e, double age) {
		double t = Math.max(0.0, Math.min(1.0, age / Math.max(1, e.life)));
		return e.pos.lerp(e.to, t * t * 0.3 + t * 0.7);
	}

	/** A little ball of fire (round or cube, in 3D) with a short fire trail, falling from the sky. */
	private static void rainBall(MultiBufferSource buffers, Matrix4f m, net.minecraft.client.Camera camera, Vec3 cam, Fx e, float partial, double time) {
		Vec3 p = rainBallAt(e, e.age + partial).subtract(cam);
		boolean cube = EsSettings.get().flamingRainBallShape == EsSettings.RainBallShape.CUBE;
		VertexConsumer vc = buffers.getBuffer(net.minecraft.client.renderer.rendertype.RenderTypes.lightning());
		VertexConsumer glow = buffers.getBuffer(FxDraw.additive("glow_particle"));
		Vec3 up = e.pos.subtract(e.to).normalize();
		for (int k = 5; k >= 1; k--) { // the trail: fading, shrinking embers behind (above) the ball
			Vec3 q = p.add(up.scale(0.42 * k));
			double f = 1.0 - k / 6.0;
			FxDraw.sphere(vc, m, q.x, q.y, q.z, 0.2 * f, FxDraw.argb(k < 3 ? 0xFF9A20 : 0xFF4A10, (float) (0.5 * f)), 8);
		}
		if (cube) {
			FxDraw.cube(vc, m, p.x, p.y, p.z, 0.17, time * 0.16, time * 0.11, FxDraw.argb(0xFFE9A0, 1F));
			FxDraw.cube(vc, m, p.x, p.y, p.z, 0.27, -time * 0.1, time * 0.14, FxDraw.argb(0xFF8A20, 0.55F));
		} else {
			FxDraw.sphere(vc, m, p.x, p.y, p.z, 0.17, FxDraw.argb(0xFFF0B0, 1F), 12);
			FxDraw.sphere(vc, m, p.x, p.y, p.z, 0.27, FxDraw.argb(0xFF8A20, 0.55F), 12);
		}
		FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), p.x, p.y, p.z, 1.2, 0F, FxDraw.argb(0xFFA030, 0.45F));
	}

	/** Where the ball lands: a puff of flames, embers and smoke. */
	private static void rainSplash(Vec3 at) {
		for (int i = 0; i < n("flaming_rain", 4); i++) {
			flame("flaming_rain", false, at.x + rr() * 0.3, at.y + 0.1, at.z + rr() * 0.3, rr() * 0.05, 0.07 + R.nextDouble() * 0.05, rr() * 0.05, 2.4F + R.nextFloat() * 1.6F, 10);
		}
		for (int i = 0; i < n("flaming_rain", 6); i++) {
			mote(at.x, at.y + 0.1, at.z, rr() * 0.12, 0.1 + R.nextDouble() * 0.12, rr() * 0.12, R.nextBoolean() ? 0xFFC04A : 0xFF7A1A, 1.0F, 14);
		}
	}

	private static void bolt(Vec3 a, Vec3 b, int col, int life) {
		arc(a, b, col, life);
		for (int i = 0; i < 2; i++) {
			if (R.nextInt(3) == 0) {
				continue;
			}
			Vec3 p = a.lerp(b, 0.2 + R.nextDouble() * 0.6);
			arc(p, p.add(g() * 0.9, g() * 0.7, g() * 0.9), col, life);
		}
	}

	/** A bolt from the sky onto the ground around a spot. */
	private static void strike(Vec3 c, double r, int col) {
		Vec3 ground = around(c, r);
		bolt(ground.add((R.nextDouble() - 0.5) * 2, 9 + R.nextDouble() * 3, (R.nextDouble() - 0.5) * 2), ground, col, 4);
	}

	/** Arcs jumping from the middle to the mobs around. */
	private static void chain(Vec3 mid, double r, int col) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return;
		}
		int count = 0;
		for (Entity en : mc.level.getEntities((Entity) null, new net.minecraft.world.phys.AABB(mid, mid).inflate(r),
				x -> x instanceof net.minecraft.world.entity.LivingEntity && x != mc.player && x.isAlive())) {
			bolt(mid, en.position().add(0, en.getBbHeight() * 0.6, 0), col, 4);
			if (++count >= 5) {
				break;
			}
		}
	}

	/** Particles an effect makes while it lasts (zones, channels, auras). */
	private static void emit(ClientLevel level, Fx e) {
		if (e.phase == HIT) {
			return; // a hit only makes its burst (hit()), not the whole ability again on the target
		}
		Entity caster = level.getEntity(e.entity);
		Vec3 c = e.phase == ZONE ? e.pos : (caster != null ? caster.position() : e.dest);
		float r = e.radius;
		if (ELECTRIC.contains(e.skill)) {
			electric(e, c);
		}
		switch (e.skill) {
			case "rain_ball" -> {
				Vec3 at = rainBallAt(e, e.age);
				mote(at.x + rr() * 0.1, at.y + 0.3, at.z + rr() * 0.1, 0, 0.02, 0, R.nextBoolean() ? 0xFFB040 : 0xFF6A18, 0.9F, 10);
			}
			case "portal_view", "unstable_view" -> {
				if (e.age % 10 == 0 && e.dieAt == 0) { // no new sparks while it closes
					double a = R.nextDouble() * Math.PI * 2;
					double rx = Math.max(0.6, e.radius);
					double ry = Math.max(1.1, Math.min(e.radius, 2.2));
					double k = 0.9 * R.nextDouble();
					int rgb = e.skill.equals("portal_view") ? 0xB8A0FF : 0xFF90E0;
					if (Math.abs(e.to.y - e.pos.y) >= 0.5) { // lying flat: a round disc
						double rr0 = Math.max(rx, ry) * k;
						glow(e.pos.x + Math.cos(a) * rr0, e.pos.y + (e.to.y > e.pos.y ? 0.1 : -0.1), e.pos.z + Math.sin(a) * rr0,
								g() * 0.01, (e.to.y > e.pos.y ? 1 : -1) * (0.01 + R.nextDouble() * 0.02), g() * 0.01, rgb, 1.2F + R.nextFloat() * 1.5F, 25 + R.nextInt(15));
					} else {
						double yawR = Math.atan2(-(e.to.x - e.pos.x), e.to.z - e.pos.z);
						double along = Math.cos(a) * rx * k;
						glow(e.pos.x + Math.cos(yawR) * -along, e.pos.y + ry + 0.02 + Math.sin(a) * ry * k, e.pos.z + Math.sin(yawR) * -along + rr() * 0.1,
								g() * 0.01, 0.01 + R.nextDouble() * 0.02, g() * 0.01, rgb, 1.2F + R.nextFloat() * 1.5F, 25 + R.nextInt(15));
					}
				}
			}
			case "shadow_jab" -> {
				if (caster != null) {
					for (int i = 0; i < Math.max(1, n(e.skill, 1)); i++) {
						fist(caster, Math.max(2.0, Math.min(8.0, r)), e.id == 1);
					}
				}
			}
			case "gas_cloud" -> {
				for (int i = 0; i < n(e.skill, 2); i++) {
					Sprite s = glow(c.x + rr() * r * 1.2, c.y + 0.5 + R.nextDouble() * r * 0.8, c.z + rr() * r * 1.2, 0, 0.005, 0,
							CLOUD_COLORS[R.nextInt(CLOUD_COLORS.length)] | 0x404040, 2F + (float) Math.abs(g()) * 3F, 40 + R.nextInt(40));
					s.shrink = true;
				}
			}
			case "flaming_rain" -> {
				// the rain falls from the whole height of the column (the server sends its top in "to"), not only from 4 blocks up
				double tall = Math.max(6.0, e.to.y - e.pos.y);
				for (int i = 0; i < n(e.skill, 2 + (int) (tall / 6)); i++) {
					double x = c.x + rr() * r * 2;
					double z = c.z + rr() * r * 2;
					double top = c.y + 4 + R.nextDouble() * (tall - 4);
					Sprite s = sprite("rain", true, x, top + R.nextDouble() * 1.4, z, 0, -0.5, 0, color(e.skill, FIRE), 1.5F, 12);
					s.roll = 0;
					s.shrink = false;
					glow(x, top, z, 0, -0.45, 0, color(e.skill, 0xFFD070), 1.6F, 9); // small bright sparks instead of the big discs
					if (R.nextInt(2) == 0) {
						mote(x + rr() * 0.3, c.y + 0.1, z + rr() * 0.3, rr() * 0.03, 0.06 + R.nextDouble() * 0.06, rr() * 0.03, R.nextBoolean() ? 0xFFB040 : 0xFF6A18, 1.0F, 12); // embers jumping up from the ground
					}
				}
			}
			case "focus_flame", "ring_of_fire" -> {
				for (int i = 0; i < n(e.skill, 3); i++) {
					double a = R.nextDouble() * Math.PI * 2;
					double d = e.skill.equals("ring_of_fire") ? r : R.nextDouble() * r;
					flame(e.skill, false, c.x + Math.cos(a) * d, c.y + 0.2, c.z + Math.sin(a) * d, 0, 0.05 + R.nextDouble() * 0.05, 0,
							3F + R.nextFloat() * 3F, 16);
				}
			}
			case "flaming_breath" -> {
				if (caster != null) {
					// a breath of fire: a white-yellow core, orange body and red edges that spread out like a cone, with embers and smoke at its end
					Vec3 eye = caster.getEyePosition();
					Vec3 look = dev.enderskills.client.CrosshairAim.look(caster, 1F);
					Vec3 mouth = eye.add(look.scale(0.6)).add(0, -0.25, 0);
					for (int i = 0; i < n(e.skill, 7); i++) {
						int pick = R.nextInt(10);
						int col = pick < 3 ? 0xFFF3B8 : pick < 7 ? 0xFFA82A : 0xFF5A14;
						double spread = 0.05 + (pick < 3 ? 0.03 : pick < 7 ? 0.08 : 0.15); // the core is narrow, the edges wide
						Vec3 dir = look.add(g() * spread, g() * spread * 0.8 + 0.02, g() * spread).normalize();
						double speed = 0.5 + R.nextDouble() * 0.55;
						float size = pick < 3 ? 2.4F + R.nextFloat() * 1.4F : 3.6F + R.nextFloat() * 3.6F;
						glow(mouth.x, mouth.y, mouth.z, dir.x * speed, dir.y * speed, dir.z * speed, col, size, 9 + R.nextInt(6));
					}
					if (R.nextInt(2) == 0) {
						Vec3 d2 = look.add(g() * 0.3, g() * 0.3 + 0.1, g() * 0.3).normalize().scale(0.4 + R.nextDouble() * 0.5);
						Sprite ember = mote(mouth.x + look.x * 2, mouth.y + look.y * 2, mouth.z + look.z * 2, d2.x, d2.y, d2.z, R.nextBoolean() ? 0xFFC04A : 0xFF7A1A, 0.8F + R.nextFloat() * 0.6F, 14 + R.nextInt(10));
						ember.gravity = -0.002F;
					}
					if (e.age % 2 == 0) {
						double far = 3.0 + R.nextDouble() * 4.0;
						vanilla(level, ParticleTypes.SMOKE, mouth.x + look.x * far, mouth.y + look.y * far + 0.2, mouth.z + look.z * far, look.x * 0.03, 0.04, look.z * 0.03);
					}
				}
			}
			case "updraft" -> {
				for (int i = 0; i < n(e.skill, 4); i++) {
					double a = e.age * 0.4 + i * 1.6;
					mote(c.x + Math.cos(a) * r * 0.6, c.y + R.nextDouble() * 0.5, c.z + Math.sin(a) * r * 0.6, 0, 0.3, 0,
							color(e.skill, 0xE8F6FF), 3F, 14);
				}
			}
			case "blood_pool" -> {
				for (int i = 0; i < n(e.skill, 2); i++) {
					if (R.nextInt(3) == 0) { // drops thrown up out of the pool, falling back in
						int[] reds = {0x7A0010, 0xB00010, 0xD01828};
						Sprite s = sprite("droplet", false, c.x + rr() * r * 1.6, c.y + 0.1, c.z + rr() * r * 1.6, rr() * 0.02, 0.08 + R.nextDouble() * 0.16, rr() * 0.02,
								color(e.skill, reds[R.nextInt(3)]), 0.1F + R.nextFloat() * 0.1F, 16);
						s.gravity = 0.025F;
						s.roll = 0;
					}
				}
			}
			case "hover" -> {
				if (hovering(caster) && R.nextInt(2) == 0) {
					vanilla(level, ParticleTypes.PORTAL, c.x + rr(), c.y, c.z + rr(), rr() * 0.5, -0.3, rr() * 0.5);
				}
			}
			case "flares" -> {
				for (int i = 0; i < 3; i++) {
					double a = e.age * 0.15 + i * Math.PI * 2 / 3;
					glow(c.x + Math.cos(a) * 1.2, c.y + 1.2, c.z + Math.sin(a) * 1.2, 0, 0, 0, color(e.skill, FIRE), 4F, 4);
				}
			}
			case "speed_boost" -> {
				if (caster != null && R.nextInt(2) == 0) {
					mote(c.x + rr() * 0.6, c.y + R.nextDouble() * 1.8, c.z + rr() * 0.6, 0, 0, 0, color(e.skill, 0xFF4A2A), 2F, 8);
				}
			}
			case "syphon", "power_drain" -> {
				if (e.age % 3 == 0) {
					double a = R.nextDouble() * Math.PI * 2;
					Vec3 from = c.add(Math.cos(a) * r, 1, Math.sin(a) * r);
					Vec3 v = c.add(0, 1, 0).subtract(from).scale(1 / 12.0);
					mote(from.x, from.y, from.z, v.x, v.y, v.z, color(e.skill, e.skill.equals("syphon") ? 0xB00010 : 0x8FE8FF), 3F, 12);
				}
			}
			default -> {
			}
		}
	}

	private static void emitBolt(ClientLevel level, Fx b) {
		Vec3 p = b.pos;
		Vec3 v = b.to.subtract(b.pos);
		switch (b.skill) {
			case "fireball", "barrage_wisps" -> {
				int col = color(b.skill, b.skill.equals("fireball") ? FIRE : 0xFFFBE0);
				for (int i = 0; i < n(b.skill, 3); i++) {
					if (b.skill.equals("fireball")) {
						// embers flying off the fireball (the fire trail is drawn with the ball itself)
						Sprite ember = mote(p.x + rr() * 0.35, p.y + rr() * 0.35, p.z + rr() * 0.35, -v.x * 0.02 + rr() * 0.04, rr() * 0.04 + 0.01, -v.z * 0.02 + rr() * 0.04,
								R.nextBoolean() ? 0xFFC04A : 0xFF6A18, 1.0F + R.nextFloat(), 12 + R.nextInt(8));
						ember.gravity = -0.001F;
					} else {
						glow(p.x + rr() * 0.3, p.y + rr() * 0.3, p.z + rr() * 0.3, v.x * 0.025, v.y * 0.025, v.z * 0.025, col,
								5F + R.nextFloat() * 5F, 10);
					}
				}
				vanilla(level, ParticleTypes.SMOKE, p.x, p.y, p.z, 0, 0, 0);
			}
			case "black_scouring_flame", "black_volley_flame", "black_flame_ball" -> {
				// each projectile is a small black fireball drawn in drawBolt(); here only a faint violet spark and a wisp of smoke fall off it
				if (n(b.skill, 1) > 0) {
					mote(p.x + rr() * 0.12, p.y + rr() * 0.12, p.z + rr() * 0.12, 0, 0.005, 0, color(b.skill, 0x4A4A54), 1.6F, 8);
					if (R.nextInt(3) == 0) {
						vanilla(level, ParticleTypes.SMOKE, p.x, p.y, p.z, 0, 0, 0);
					}
				}
			}
			case "black_raging_flame_ball", "black_flare_flame" -> {
				for (int i = 0; i < n(b.skill, 3); i++) {
					flame(b.skill, true, p.x + rr() * 0.3, p.y + rr() * 0.3, p.z + rr() * 0.3, 0, 0, 0, 6F + R.nextFloat() * 4F, 10);
				}
				vanilla(level, ParticleTypes.SMOKE, p.x, p.y, p.z, 0, 0, 0);
			}
			case "contaminate" -> {
				Sprite s = sprite("spit", true, p.x, p.y, p.z, 0, 0, 0, color(b.skill, 0x7CFF4A), 0.35F, 6);
				s.shrink = true;
			}
			case "gloom" -> {
				// drawn as a cosmic tube in render()
			}
			default -> {
				int col = switch (b.skill) {
					case "crush", "slash", "push", "pull", "updraft", "suffocate" -> 0xE8F6FF;
					case "bleed", "blood_pool", "syphon", "sacrifice" -> 0xB00010;
					case "lumen_wave", "gleam_flash", "solar_lance", "radiant_ray", "final_flash" -> 0xFFFBE0;
					case "electric_pulse", "magnetic_pull", "power_drain", "energize" -> 0x8FE8FF;
					case "grasp", "black_hole", "gas_cloud" -> 0x9A6BFF;
					default -> FIRE;
				};
				for (int i = 0; i < n(b.skill, 4); i++) {
					double off = 0.3;
					mote(p.x + rr() * off, p.y + rr() * off, p.z + rr() * off, 0, 0, 0, color(b.skill, col), 3F, 25);
				}
			}
		}
	}

	private static void fist(Entity caster, double range, boolean around) {
		Vec3 dir = dev.enderskills.client.CrosshairAim.look(caster, 1F);
		// random direction inside a 40 degree cone, like the original; all around the player at the high level
		double yaw = Math.toRadians(around ? R.nextDouble() * 360 : (R.nextDouble() * 2 - 1) * 40);
		double pitch = Math.toRadians((R.nextDouble() * 2 - 1) * (around ? 70 : 40));
		dir = dir.yRot((float) yaw).xRot((float) pitch * 0.5F).normalize();
		Vec3 eye = caster.getEyePosition();
		Fist f = new Fist();
		f.pos = eye.add(dir);
		f.prev = f.pos;
		Vec3 end = eye.add(dir.scale(range));
		f.motion = end.subtract(f.pos).scale(1 / 5.0);
		if (FISTS.size() < 400) {
			FISTS.add(f);
		}
	}

	// ------------------------------------------------------------------ rendering

	public static void render(WorldRenderContext ctx) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || !enabled()) {
			return;
		}
		if (LivePortals.inRemoteView()) {
			return; // the view of another dimension: this world's effects (at this world's places) do not belong there
		}
		if (EFFECTS.isEmpty() && BOLTS.isEmpty() && FISTS.isEmpty() && ARCS.isEmpty() && SPRITES.isEmpty()) {
			return; // nothing to draw: no work at all this frame (it used to set up its buffers every frame anyway)
		}
		FxBuffers buffers = BUFFERS;
		if (buffers == null) {
			return;
		}
		float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
		Camera camera = mc.gameRenderer.getMainCamera();
		Vec3 cam = camera.position();
		Matrix4f m = new Matrix4f();
		double time = clock + partial;
		buffers.getBuffer(dev.enderskills.client.fx.FxDraw.dark()); // first: black shapes are replayed before the glowing ones

		for (Fx e : EFFECTS) {
			draw(mc.level, buffers, m, camera, cam, e, partial, time);
		}
		for (Fx b : BOLTS.values()) {
			drawBolt(buffers, m, camera, cam, b, time);
		}
		if (!FISTS.isEmpty()) {
			VertexConsumer black = buffers.getBuffer(dev.enderskills.client.fx.FxDraw.dark());
			for (Fist f : FISTS) {
				Vec3 at = f.prev.lerp(f.pos, partial).subtract(cam);
				FxDraw.box(black, m, at, f.motion, 0.25, 0.75, 0xFF000000);
			}
		}
		if (!ARCS.isEmpty()) {
			VertexConsumer vc = buffers.getBuffer(RenderTypes.lightning());
			for (Arc a : ARCS) {
				drawArc(vc, m, camera, cam, a);
			}
		}
		drawSprites(buffers, m, camera, cam, partial);
		buffers.submit(ctx);
	}

	private static float fade(Fx e, float partial) {
		float age = e.age + partial;
		float in = Math.min(1F, age / 5F);
		float out = e.life >= Integer.MAX_VALUE / 2 ? 1F : Math.min(1F, (e.life - age) / 8F);
		if (e.dieAt > 0) { // a closing portal: a long, soft fade (smoothstep) instead of the short one
			float s = Math.max(0F, Math.min(1F, (e.dieAt - age) / e.dieLen));
			out = Math.min(out, s * s * (3F - 2F * s));
		}
		return Math.max(0F, Math.min(in, out));
	}

	private static void draw(ClientLevel level, MultiBufferSource buffers, Matrix4f m, Camera camera, Vec3 cam, Fx e, float partial, double time) {
		if (e.phase == HIT && !e.skill.equals("slash")) {
			return;
		}
		Entity caster = level.getEntity(e.entity);
		Vec3 follow = caster != null ? caster.getPosition(partial) : e.dest;
		float f = fade(e, partial);
		float r = e.radius;
		double life = (e.age + partial) / Math.max(1.0, e.life);
		switch (e.skill) {
			case "black_hole" -> {
				if (e.phase == CAST) {
					return; // only where it lands (the cast event sits on the caster)
				}
				Vec3 c = e.pos.add(0, 1, 0).subtract(cam);
				// id 1: cast at the last level (black and white); below it the hole is purple
				BlackHoleFx.draw(buffers.getBuffer(!FxDraw.compat() ? FxDraw.glowSoft() : e.id == 1 ? RenderTypes.lightning() : FxDraw.glow()), buffers.getBuffer(dev.enderskills.client.fx.FxDraw.dark()),
						color("black_hole", 0x8A3CFF), e.id == 1, m, c.x, c.y, c.z, r, time, Math.min(1F, (e.age + partial) / 5F), // the closing shrink makes it vanish, no extra fade-out
						(float) Math.min(1F, (e.age + partial) / 10F) * (e.life >= Integer.MAX_VALUE / 2 ? 1F : BlackHoleFx.shrink(e.life - e.age - partial)));
			}
			case "gas_cloud" -> {
				if (e.phase == CAST) {
					return; // only where it lands (the cast event sits on the caster)
				}
				Vec3 c = e.pos.add(0, Math.max(0.6, r * 0.45), 0).subtract(cam);
				VertexConsumer vc = buffers.getBuffer(FxDraw.universe());
				int tint = FxDraw.argb(color(e.skill, VOID), 0.82F * f);
				RandomSource seeded = RandomSource.create(e.seed);
				double grow = Math.min(1.0, (e.age + partial) / 12.0);
				FxDraw.sphere(vc, m, c.x, c.y, c.z, r * 0.62 * grow, tint, 10);
				for (int i = 0; i < 6; i++) {
					double a = seeded.nextDouble() * Math.PI * 2;
					double d = r * (0.3 + seeded.nextDouble() * 0.35);
					double y = (seeded.nextDouble() - 0.4) * r * 0.4;
					double wob = Math.sin(time * 0.05 + i) * 0.08 * r;
					FxDraw.sphere(vc, m, c.x + Math.cos(a) * d, c.y + y + wob, c.z + Math.sin(a) * d, r * (0.32 + seeded.nextDouble() * 0.2) * grow,
							tint, 8);
				}
			}
			case "grasp" -> {
				// nothing big in the middle any more: the small arms from the ground (grasp_view) are the whole look
			}
			case "grasp_view" -> graspArms(buffers, m, cam, e, partial, f, time);
			case "jab_view" -> jabFists(buffers, m, cam, e, partial, time);
			case "sentinel_view" -> sentinels(buffers, m, camera, cam, e, partial, f, time);
			case "rain_ball" -> rainBall(buffers, m, camera, cam, e, partial, time);
			case "unstable_portal" -> {
				// the ring itself is drawn by the portal view the server keeps refreshing
			}
			case "portal_view", "unstable_view" -> {
				boolean normal = e.skill.equals("portal_view");
				double rx = Math.max(0.6, e.radius);
				double ry = Math.max(1.1, Math.min(e.radius, 2.2));
				// fixed in the world: it sits the way the server says (e.to is the middle plus the facing), it does not follow you
				Vec3 face = e.to.subtract(e.pos);
				if (Math.abs(face.y) >= 0.5) {
					// lying on a floor or under a ceiling: a round disc with a galaxy on both faces
					double dir = face.y > 0 ? 1.0 : -1.0;
					double rd = Math.max(rx, ry);
					portalSolid(buffers, m, e.pos.add(0, 0.1 * dir, 0).subtract(cam), new Vec3(0, dir, 0), new Vec3(1, 0, 0), new Vec3(0, 0, 1),
							rd, rd, 0.18, null, false, f, time, normal ? color("portal", 0x7A5CFF) : 0xFF4FD8, riftSeed(e), false);
				} else {
					if (normal && LivePortals.hidden(e.pos)) {
						return; // the far portal, in its own live view: the camera stands right behind it
					}
					if (normal) {
						LivePortals.mark(e.id);
					}
					double yawP = Math.atan2(-(e.to.x - e.pos.x), e.to.z - e.pos.z);
					Vec3 nrm = new Vec3(-Math.sin(yawP), 0, Math.cos(yawP));
					// mirror mode (the live view is available: not on Low, and within the mirror's range, 200 blocks at most): the portal is
					// ONLY its front, the picture of the other side; its sides and its back are invisible. Farther away, or with mirrors off,
					// it is the plain 3D galaxy portal.
					boolean mirror = normal && LivePortals.mirrorMode(e.pos.add(0, ry, 0).distanceTo(cam));
					if (mirror && (cam.x - e.pos.x) * nrm.x + (cam.z - e.pos.z) * nrm.z < 0) {
						if (LivePortals.frontOnly(e.id)) {
							return; // its back is invisible
						}
						nrm = nrm.scale(-1); // entered from both sides: the face you see is its front
					}
					// a portal entered only by its front shows the other side only on its front: from behind (its back) it is the closed
					// galaxy, never the traced picture of the other side (that picture used to show on both faces)
					boolean back = normal && (cam.x - e.pos.x) * nrm.x + (cam.z - e.pos.z) * nrm.z < 0 && LivePortals.frontOnly(e.id);
					net.minecraft.resources.Identifier live = mirror && !back ? LivePortals.texture(e.id) : null;
					net.minecraft.resources.Identifier view = live != null ? live : mirror && !back ? PortalWindowClient.texture(e.id) : null;
					if (live == null && f > 0.02F && PortalHud.active() && !LivePortals.inView()) {
						// the guaranteed picture: drawn on the screen layer, where no shader pack can hide it
						PortalHud.submit(e.pos.add(0, ry + 0.02, 0), new Vec3(-nrm.z, 0, nrm.x), new Vec3(0, 1, 0), rx, ry,
								view != null ? view : PortalHud.GALAXY, normal ? color("portal", 0x7A5CFF) : 0xFF4FD8, riftSeed(e), time, f);
					}
					portalSolid(buffers, m, e.pos.add(0, ry + 0.02, 0).subtract(cam), nrm, new Vec3(-nrm.z, 0, nrm.x), new Vec3(0, 1, 0),
							rx, ry, riftSeed(e) != 0L ? 0.3 : 0.24, view, live != null, f, time, normal ? color("portal", 0x7A5CFF) : 0xFF4FD8, riftSeed(e), mirror);
				}
			}
			case "black_raging_flame_ball" -> {
				// the ball itself is drawn with the bolt
			}
			case "hover" -> {
				// a small platform of end sky under the feet, with a cosmic rim; only while really hovering
				if (!hovering(caster)) {
					return;
				}
				Vec3 c = follow.subtract(cam);
				galaxyDisc(buffers, m, c.x, c.y + 0.02, c.z, 0.95, f, time, color(e.skill, 0xC84CFF));
			}
			case "teleport", "warp" -> {
				if (life < 1) {
					// a crack in reality: opens fast, stays a moment, closes (about 2 seconds in all)
					double t = Math.max(0.0, Math.min(1.0, life));
					double up = Math.min(1.0, t / 0.3);
					double down = Math.min(1.0, (1.0 - t) / 0.4);
					double open = (1 - Math.pow(1 - up, 3)) * (1 - Math.pow(1 - down, 2)); // quick, soft opening; gentle closing
					double h = e.skill.equals("warp") ? 1.9 : 1.5;
										Vec3 travel = new Vec3(e.dest.x - e.pos.x, 0, e.dest.z - e.pos.z);
					Vec3 face = travel.lengthSqr() < 1.0E-4 ? new Vec3(0, 0, 1) : travel.normalize(); // the crack stands across your way
					for (int end = 0; end < 2; end++) {
						Vec3 at = (end == 0 ? e.pos : e.dest).add(0, h, 0).subtract(cam);
						long sd = end == 0 ? e.seed : e.seed ^ 0x5DEECE66DL;
						galaxy(buffers, m, at.add(face.scale(0.06)), sd, 0.95, h, (float) open, 1F, time, 0xFFFFFF, 0xC84CFF, 9, face);
						galaxy(buffers, m, at.add(face.scale(-0.06)), sd, 0.95, h, (float) open, 1F, time, 0xB0A0D0, 0xC84CFF, 9, face);
					}
				}
			}
			case "solar_lance", "final_flash" -> {
				if (caster != null) {
					Vec3 eye = caster.getEyePosition(partial).add(0, -0.2, 0);
					Vec3 look = dev.enderskills.client.CrosshairAim.look(caster, partial);
					double len = Math.max(4, r);
					boolean flash = e.skill.equals("final_flash");
					// Final Flash is on from the moment it is used: a thin, growing beam while it charges (the server sends the charge
					// ticks in id), then the full beam; it follows your aim every frame and never blinks
					double charge = flash && e.id > 0 ? Math.min(1.0, (e.age + partial) / e.id) : 1.0;
					double w = (flash ? 0.9 * Math.max(0.3, EsSettings.get().finalFlashSize) : 0.45) * (0.12 + 0.88 * charge * charge);
					Vec3[] p = new Vec3[8];
					double[] rad = new double[8];
					for (int i = 0; i < 8; i++) {
						double t = i / 7.0;
						p[i] = eye.add(look.scale(0.6 + t * len)).subtract(cam);
						rad[i] = w * (i == 0 ? 0.4 : 1.0) * (1 + 0.08 * Math.sin(time * 0.8 + i));
					}
					FxDraw.tube(buffers.getBuffer(FxDraw.universeWhite()), m, p, rad, FxDraw.argb(0xFFFFFF, f), 14);
					if (flash) { // a wide soft glow around the beam: it looks stronger
						double[] halo = new double[8];
						for (int i = 0; i < 8; i++) {
							halo[i] = rad[i] * 1.7;
						}
						FxDraw.tube(buffers.getBuffer(FxDraw.additive("glowing")), m, p, halo, FxDraw.argb(color(e.skill, 0xFFF6C8), 0.3F * f), 14);
					}
					if (flash) {
						VertexConsumer glow = buffers.getBuffer(FxDraw.additive("fire_spirit_"));
						Vec3 hand = eye.add(look.scale(0.8)).subtract(cam);
						FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), hand.x, hand.y, hand.z, w * 1.6 + 0.15, (float) time * 0.1F,
								FxDraw.argb(color(e.skill, 0xFFF6C8), f));
					}
				}
			}
			case "radiant_ray" -> {
				Vec3 c = e.to.subtract(cam);
				double h = 28 * Math.min(1.0, (e.age + partial) / 4.0);
				VertexConsumer vc = buffers.getBuffer(FxDraw.additive("shocking_aura2"));
				float scroll = (float) (time * 0.05);
				FxDraw.texCylinder(vc, m, c.x, c.y, c.z, Math.max(0.6, r * 0.5), h, FxDraw.argb(color(e.skill, 0xFFF4C0), f), 20, 3F, scroll,
						scroll + 6F);
				FxDraw.texCylinder(vc, m, c.x, c.y, c.z, Math.max(0.3, r * 0.25), h, FxDraw.argb(0xFFFFFF, f), 16, 2F, -scroll, -scroll + 4F);
			}
			case "explode" -> {
				Vec3 c = follow.add(0, 1, 0).subtract(cam);
				double s = Math.max(1.0, r) * Math.min(1.0, life * 2.5);
				FxDraw.texSphere(buffers.getBuffer(FxDraw.additive("explode")), m, c.x, c.y, c.z, s, FxDraw.argb(color(e.skill, FIRE),
						0.7F * (float) (1 - life)), 12, 4F, (float) (time * 0.02));
			}
			case "gleam_flash" -> {
				Vec3 c = e.to.add(0, 1, 0).subtract(cam);
				double s = Math.max(1.0, r) * Math.min(1.0, life * 3);
				FxDraw.texSphere(buffers.getBuffer(FxDraw.additive("glowing")), m, c.x, c.y, c.z, s,
						FxDraw.argb(color(e.skill, 0xFFFBE0), (float) (1 - life)), 12, 2F, 0F);
			}
			case "electric_pulse", "power_drain", "blazing_aura" -> {
				Vec3 c = (e.skill.equals("power_drain") ? e.to : follow).add(0, 1, 0).subtract(cam);
				boolean aura = e.skill.equals("blazing_aura");
				double s = aura ? 1.3 : Math.max(1.0, r) * Math.min(1.0, life * 2);
				int col = color(e.skill, aura ? 0xFF8A2A : 0x8FE8FF);
				FxDraw.texSphere(buffers.getBuffer(FxDraw.additive("shocking_aura")), m, c.x, c.y, c.z, s,
						FxDraw.argb(col, (aura ? 0.8F : (float) (1 - life)) * f), 12, 3F, (float) (time * 0.07));
			}
			case "shocking_aura" -> {
				Vec3 c = follow.add(0, 0.05, 0).subtract(cam);
				int frame = (int) (time / 2) % 8;
				VertexConsumer vc = buffers.getBuffer(FxDraw.additive("electric_ring"));
				FxDraw.texFlat(vc, m, c.x, c.y, c.z, Math.max(1.5, r), time * 0.05, FxDraw.argb(color(e.skill, 0x8FE8FF), f), frame / 8F,
						(frame + 1) / 8F);
			}
			case "thorny" -> {
				Vec3 c = follow.add(0, 1, 0).subtract(cam);
				// oak-wood look: layers of light, medium and dark brown with the bark texture sliding at different speeds
				VertexConsumer wood = buffers.getBuffer(FxDraw.alpha("thorny"));
				FxDraw.texSphere(wood, m, c.x, c.y, c.z, 1.14, FxDraw.argb(color(e.skill, 0x6B4A25), 0.7F * f), 10, 4F, (float) (time * 0.004));
				FxDraw.texSphere(wood, m, c.x, c.y, c.z, 1.1, FxDraw.argb(color(e.skill, 0xB8864B), 0.7F * f), 10, 3F, (float) (-time * 0.006));
				FxDraw.texSphere(wood, m, c.x, c.y, c.z, 1.06, FxDraw.argb(0xD9B27A, 0.45F * f), 10, 5F, (float) (time * 0.003));
			}
			case "nearby_invincibility" -> {
				Vec3 c = follow.add(0, 1, 0).subtract(cam);
				FxDraw.texSphere(buffers.getBuffer(FxDraw.additive("nearby_invincibility")), m, c.x, c.y, c.z, Math.max(1.5, r),
						FxDraw.argb(color(e.skill, 0xFFF0A0), 0.6F * f), 14, 4F, (float) (time * 0.01));
			}
			case "heal_aura" -> {
				Vec3 c = follow.subtract(cam);
				VertexConsumer vc = buffers.getBuffer(FxDraw.additive("heal_aura"));
				FxDraw.texCylinder(vc, m, c.x, c.y, c.z, Math.max(1.5, r), 1.2, FxDraw.argb(color(e.skill, 0x7CFF7C), 0.7F * f), 24, 6F, 0F, 1F);
			}
			case "magnetic_pull" -> {
				Vec3 c = follow.subtract(cam);
				int frame = (int) (time / 2) % 8;
				double s = Math.max(1.0, r) * (1 - life * 0.7);
				FxDraw.texCylinder(buffers.getBuffer(FxDraw.additive("magnetic_pull")), m, c.x, c.y, c.z, s, 2.2,
						FxDraw.argb(color(e.skill, 0x8FE8FF), f), 20, 6F, frame / 8F, (frame + 1) / 8F);
			}
			case "taunt", "lumen_wave" -> {
				Vec3 c = follow.add(0, 0.1, 0).subtract(cam);
				double s = Math.max(1.0, r) * Math.min(1.0, life * 1.5);
				String tex = e.skill.equals("taunt") ? "taunt" : "lumen_wave";
				FxDraw.texFlat(buffers.getBuffer(FxDraw.additive(tex)), m, c.x, c.y, c.z, s, 0,
						FxDraw.argb(color(e.skill, e.skill.equals("taunt") ? 0xFF4040 : 0xFFFBE0), (float) (1 - life)), 0F, 1F);
			}
			case "slash" -> {
				// a standing blade of wind that flies forward from in front of you (not around you); hit mobs get their own cut
				if (e.phase == HIT) {
					Vec3 c = e.pos.add(0, Math.max(0.5, r) * 0.6, 0).subtract(cam);
					Vec3 side = new Vec3(camera.leftVector().x(), camera.leftVector().y(), camera.leftVector().z());
					Vec3 up = new Vec3(camera.upVector().x(), camera.upVector().y(), camera.upVector().z());
					double tilt = (e.seed & 1) == 0 ? 0.6 : -0.6;
					FxDraw.plane(buffers.getBuffer(FxDraw.additive("slash")), m, c, side.scale(0.9).add(up.scale(tilt * 0.9)),
							up.scale(0.9).subtract(side.scale(tilt * 0.9)), FxDraw.argb(color(e.skill, 0xFFFFFF), (float) (1 - life)));
				} else if (e.dir != null) {
					double travel = 1.6 + Math.min(1.0, life * 2.5) * Math.max(3.0, r);
					Vec3 c = e.origin.add(e.dir.scale(travel)).subtract(cam);
					Vec3 right = new Vec3(-e.dir.z, 0, e.dir.x).normalize();
					Vec3 up = right.cross(e.dir).normalize();
					double w = Math.max(1.2, r * 0.45);
					// tilted a little, like a sword swing
					FxDraw.plane(buffers.getBuffer(FxDraw.additive("slash")), m, c, right.scale(w).add(up.scale(w * 0.35)),
							up.scale(w * 0.6).subtract(right.scale(w * 0.2)), FxDraw.argb(color(e.skill, 0xFFFFFF), (float) Math.max(0, 1 - life * 1.4)));
				}
			}
			case "suffocate", "crush" -> {
				Vec3 c = e.to.add(0, 1, 0).subtract(cam);
				if (e.skill.equals("crush")) {
					double s = 1.4 * (1 - life * 0.6);
					// textured cube: the plain cube had no texture coordinates on this textured type (broken vertices every frame)
					FxDraw.texCube(buffers.getBuffer(FxDraw.alpha("crush")), m, c.x, c.y, c.z, s, FxDraw.argb(0xFFFFFF, f));
				} else {
					FxDraw.texSphere(buffers.getBuffer(FxDraw.alpha("suffocate")), m, c.x, c.y, c.z, 1.0,
							FxDraw.argb(color(e.skill, 0xFFFFFF), 0.8F * f), 10, 2F, (float) (time * 0.02));
				}
			}
			case "blood_pool" -> {
				if (e.phase == CAST) {
					return; // only where it lands (the cast event sits on the caster)
				}
				if (EsSettings.get().modifyEnvironment) {
					return; // the blood blocks on the ground show the pool (and follow the terrain)
				}
				Vec3 c = e.pos.add(0, 0.05, 0).subtract(cam);
				FxDraw.texFlat(buffers.getBuffer(FxDraw.alpha("blood")), m, c.x, c.y, c.z, Math.max(1.0, r), e.seed % 7,
						FxDraw.argb(color(e.skill, 0xFFFFFF), 0.85F * f), 0F, 1F);
			}
			case "home_star" -> { // Fire Spirit / Black Blessing Flame: their rune circles spin around the player (ShapeRenderer)
				Vec3 c = (e.skill.equals("home_star") ? e.to.add(0, 1.5, 0) : follow.add(0, 1, 0)).subtract(cam);
				String tex = e.skill.equals("black_blessing_flame") ? "fire_spirit_" : "fire_spirit";
				VertexConsumer vc = e.skill.equals("black_blessing_flame") ? buffers.getBuffer(FxDraw.alpha(tex)) : buffers.getBuffer(FxDraw.additive(tex));
				FxDraw.sprite(vc, m, camera.leftVector(), camera.upVector(), c.x, c.y, c.z, 0.9, (float) time * 0.05F,
						FxDraw.argb(color(e.skill, 0xFFFFFF), 0.9F * f));
			}
			case "smash" -> {
				Vec3 c = follow.subtract(cam);
				int frame = (int) (time) % 32;
				double s = Math.max(1.0, r) * Math.min(1.0, life * 2);
				FxDraw.texCylinder(buffers.getBuffer(FxDraw.alpha("smash_sides")), m, c.x, c.y, c.z, s, 1.0,
						FxDraw.argb(0xFFFFFF, (float) (1 - life)), 16, 4F, frame / 32F, (frame + 1) / 32F);
			}
			default -> {
			}
		}
	}

	private static final net.minecraft.resources.Identifier COSMOS = net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/end_portal.png");

	/**
	 * Grasp: a purple creature of the cosmos (shaped like a zombie, arms forward) rises out of the ground in the middle of the
	 * area, holding the mobs around it; drawn by the game's zombie renderer with a starry texture.
	 */
	private static void graspCreature(WorldRenderContext ctx, Minecraft mc, Fx e, Vec3 cam, float partial) {
		if (mc.level == null) {
			return;
		}
		if (e.creature == null) {
			e.creature = new net.minecraft.world.entity.monster.zombie.Zombie(net.minecraft.world.entity.EntityType.ZOMBIE, mc.level);
			e.creature.setAggressive(true);
			e.creature.setNoAi(true);
		}
		net.minecraft.world.entity.monster.zombie.Zombie z = e.creature;
		float age = e.age + partial;
		// faces the nearest enemy in the area, swaying a little
		Entity look = null;
		double best = Double.MAX_VALUE;
		for (Entity other : mc.level.getEntities((Entity) null, new net.minecraft.world.phys.AABB(e.pos, e.pos).inflate(e.radius + 1),
				x -> x instanceof net.minecraft.world.entity.LivingEntity && x != mc.player)) {
			double d = other.distanceToSqr(e.pos);
			if (d < best) {
				best = d;
				look = other;
			}
		}
		float yaw = look == null ? (float) (age * 2) : (float) Math.toDegrees(Math.atan2(-(look.getX() - e.pos.x), look.getZ() - e.pos.z));
		z.setPos(e.pos.x, e.pos.y, e.pos.z);
		z.setYRot(yaw);
		z.yRotO = yaw;
		z.setYHeadRot(yaw);
		z.yHeadRotO = yaw;
		z.yBodyRot = yaw;
		z.yBodyRotO = yaw;
		z.tickCount = (int) age;
		net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
		net.minecraft.client.renderer.entity.state.EntityRenderState state = dispatcher.extractEntity(z, partial);
		state.nameTag = null;
		state.shadowPieces.clear();
		float rise = Math.min(1F, age / 12F);
		float sink = e.life >= Integer.MAX_VALUE / 2 ? 1F : Math.min(1F, (e.life - age) / 12F);
		float scale = 1.25F;
		com.mojang.blaze3d.vertex.PoseStack pose = new com.mojang.blaze3d.vertex.PoseStack();
		pose.translate(e.pos.x - cam.x, e.pos.y - cam.y - 2.4 * (1 - Math.min(rise, sink)), e.pos.z - cam.z);
		pose.scale(scale, scale, scale);
		int tint = FxDraw.argb(color(e.skill, 0xB070FF), 0.92F);
		dispatcher.submit(state, ctx.worldState().cameraRenderState, 0, 0, 0, pose,
				new dev.enderskills.client.TintCollector(ctx.commandQueue(), tint, COSMOS));
	}

	/** Jagged glowing ribbon: a white core and a colored glow, facing the camera. */
	/**
	 * Lightning: a jagged path that is bent most in the middle (and pinned at both ends), re-drawn every tick so it crackles, with a soft wide glow, a
	 * bright colored body and a white-hot core that is thinner at the tips, a couple of forks and a small flare at both ends.
	 */
	private static void drawArc(VertexConsumer vc, Matrix4f m, Camera camera, Vec3 cam, Arc arc) {
		RandomSource seeded = RandomSource.create(arc.seed * 31 + arc.age);
		double length = arc.a.distanceTo(arc.b);
		int seg = Math.max(4, Math.min(22, (int) (length * 3.5)));
		double amp = Math.min(0.55, 0.07 + length * 0.05);
		Vec3[] p = new Vec3[seg + 1];
		for (int i = 0; i <= seg; i++) {
			double t = i / (double) seg;
			Vec3 at = arc.a.lerp(arc.b, t);
			if (i > 0 && i < seg) {
				double k = amp * Math.sin(Math.PI * t);
				at = at.add(seeded.nextGaussian() * k, seeded.nextGaussian() * k, seeded.nextGaussian() * k);
			}
			p[i] = at.subtract(cam);
		}
		float fade = 1F - arc.age / (float) (arc.life + 1);
		float flick = 0.7F + 0.3F * seeded.nextFloat();
		Vec3 view = new Vec3(camera.forwardVector().x(), camera.forwardVector().y(), camera.forwardVector().z());
		ribbon(vc, m, view, p, 0.17, FxDraw.argb(arc.color, 0.16F * fade * flick));
		ribbon(vc, m, view, p, 0.07, FxDraw.argb(arc.color, 0.65F * fade * flick));
		ribbon(vc, m, view, p, 0.026, FxDraw.argb(0xFFFFFF, 1.0F * fade));
		// forks: short thin branches that leave the main bolt
		if (seg >= 5) {
			for (int k = 0; k < 2; k++) {
				if (seeded.nextInt(3) != 0) {
					continue;
				}
				int j = 1 + seeded.nextInt(seg - 1);
				Vec3 dir = new Vec3(seeded.nextGaussian(), seeded.nextGaussian() * 0.6, seeded.nextGaussian()).normalize().scale(Math.max(0.35, length * 0.22));
				Vec3[] f = new Vec3[4];
				for (int i = 0; i < 4; i++) {
					f[i] = p[j].add(dir.scale(i / 3.0)).add(seeded.nextGaussian() * 0.05, seeded.nextGaussian() * 0.05, seeded.nextGaussian() * 0.05);
				}
				ribbon(vc, m, view, f, 0.05, FxDraw.argb(arc.color, 0.5F * fade * flick));
				ribbon(vc, m, view, f, 0.017, FxDraw.argb(0xFFFFFF, 0.9F * fade));
			}
		}
		 // flares at both tips
		for (Vec3 tip : new Vec3[] {p[0], p[seg]}) {
			flare(vc, m, camera, tip, 0.16, FxDraw.argb(arc.color, 0.3F * fade * flick));
			flare(vc, m, camera, tip, 0.07, FxDraw.argb(0xFFFFFF, 0.8F * fade));
		}
	}

	/** A flat ribbon along a path facing the camera, thinner at both ends (the tips of a bolt taper off). */
	private static void ribbon(VertexConsumer vc, Matrix4f m, Vec3 view, Vec3[] p, double width, int col) {
		int n = p.length - 1;
		for (int i = 0; i < n; i++) {
			double w0 = width * (0.35 + 0.65 * Math.sin(Math.PI * i / n));
			double w1 = width * (0.35 + 0.65 * Math.sin(Math.PI * (i + 1) / n));
			Vec3 d = p[i + 1].subtract(p[i]);
			Vec3 side = d.cross(view);
			side = side.lengthSqr() < 1.0E-8 ? new Vec3(1, 0, 0) : side.normalize();
			vc.addVertex(m, (float) (p[i].x - side.x * w0), (float) (p[i].y - side.y * w0), (float) (p[i].z - side.z * w0)).setColor(col);
			vc.addVertex(m, (float) (p[i].x + side.x * w0), (float) (p[i].y + side.y * w0), (float) (p[i].z + side.z * w0)).setColor(col);
			vc.addVertex(m, (float) (p[i + 1].x + side.x * w1), (float) (p[i + 1].y + side.y * w1), (float) (p[i + 1].z + side.z * w1)).setColor(col);
			vc.addVertex(m, (float) (p[i + 1].x - side.x * w1), (float) (p[i + 1].y - side.y * w1), (float) (p[i + 1].z - side.z * w1)).setColor(col);
		}
	}

	/** A small square of light facing the camera. */
	private static void flare(VertexConsumer vc, Matrix4f m, Camera camera, Vec3 c, double s, int col) {
		float lx = camera.leftVector().x() * (float) s, ly = camera.leftVector().y() * (float) s, lz = camera.leftVector().z() * (float) s;
		float ux = camera.upVector().x() * (float) s, uy = camera.upVector().y() * (float) s, uz = camera.upVector().z() * (float) s;
		vc.addVertex(m, (float) c.x + lx + ux, (float) c.y + ly + uy, (float) c.z + lz + uz).setColor(col);
		vc.addVertex(m, (float) c.x - lx + ux, (float) c.y - ly + uy, (float) c.z - lz + uz).setColor(col);
		vc.addVertex(m, (float) c.x - lx - ux, (float) c.y - ly - uy, (float) c.z - lz - uz).setColor(col);
		vc.addVertex(m, (float) c.x + lx - ux, (float) c.y + ly - uy, (float) c.z + lz - uz).setColor(col);
	}

	/**
	 * A jagged, faceted shard filled with a galaxy (nebula and stars), always facing the camera, with a glowing rim.
	 * open = 0 is a thin line, 1 is fully open (the crack of a Warp / Teleport); portals keep it at 1.
	 * center is camera-relative; rx / ry are the half width and height.
	 */
		private static void galaxy(MultiBufferSource buffers, Matrix4f m, Vec3 center, long seed, double rx, double ry, float open, float fade,
			double time, int tint, int rim, int points, Vec3 fixed) {
		if (open <= 0.01F || fade <= 0.01F) {
			return;
		}
		RandomSource rnd = RandomSource.create(seed);
		Vec3 h = new Vec3(center.x, 0, center.z);
				Vec3 right = fixed != null ? new Vec3(-fixed.z, 0, fixed.x) : h.lengthSqr() < 1.0E-6 ? new Vec3(1, 0, 0) : new Vec3(h.z, 0, -h.x).normalize();
		Vec3 toCam = fixed != null ? fixed : h.lengthSqr() < 1.0E-6 ? new Vec3(0, 0, 1) : h.normalize().scale(-1);
		double w = rx * (0.12 + 0.88 * open);
		double hh = ry * open;
		double[] px = new double[points];
		double[] py = new double[points];
		for (int i = 0; i < points; i++) {
			double a = Math.PI * 2 * i / points + (rnd.nextDouble() - 0.5) * 0.5;
			double k = 0.62 + rnd.nextDouble() * 0.38;
			px[i] = Math.cos(a) * k;
			py[i] = Math.sin(a) * k;
		}
		VertexConsumer vc = buffers.getBuffer(FxDraw.galaxy());
		int base = FxDraw.argb(tint, 0.95F * fade);
		for (int i = 0; i < points; i++) {
			int j = (i + 1) % points;
			float shade = 0.72F + 0.28F * (float) ((i * 37L + seed) % 7) / 6F; // each facet a little different
			int col = FxDraw.argb(tint, 0.95F * fade * shade);
			Vec3[] v = {center, vertex(center, right, w, hh, px[i], py[i], toCam, 0), vertex(center, right, w, hh, px[j], py[j], toCam, 0)};
			double drift = 0.06 * Math.sin(time * 0.04);
			float[][] uv = {{0.5F, 0.5F}, {(float) (0.5 + px[i] * 0.42 + drift), (float) (0.5 - py[i] * 0.42)},
					{(float) (0.5 + px[j] * 0.42 + drift), (float) (0.5 - py[j] * 0.42)}};
			for (int q = 0; q < 4; q++) {
				int idx = q == 3 ? 2 : q;
				vc.addVertex(m, (float) v[idx].x, (float) v[idx].y, (float) v[idx].z).setUv(uv[idx][0], uv[idx][1]).setColor(col);
			}
		}
		// glowing rim
		VertexConsumer glow = buffers.getBuffer(FxDraw.glow());
		for (int i = 0; i < points; i++) {
			int j = (i + 1) % points;
			Vec3 a0 = vertex(center, right, w, hh, px[i], py[i], toCam, 0);
			Vec3 a1 = vertex(center, right, w, hh, px[j], py[j], toCam, 0);
			Vec3 b0 = vertex(center, right, w, hh, px[i] * 1.22, py[i] * 1.22, toCam, 0);
			Vec3 b1 = vertex(center, right, w, hh, px[j] * 1.22, py[j] * 1.22, toCam, 0);
			int in = FxDraw.argb(rim, 0.65F * fade * open);
			int outc = FxDraw.argb(rim, 0F);
			glow.addVertex(m, (float) a0.x, (float) a0.y, (float) a0.z).setColor(in);
			glow.addVertex(m, (float) a1.x, (float) a1.y, (float) a1.z).setColor(in);
			glow.addVertex(m, (float) b1.x, (float) b1.y, (float) b1.z).setColor(outc);
			glow.addVertex(m, (float) b0.x, (float) b0.y, (float) b0.z).setColor(outc);
		}
	}

	/** A flat disc of galaxy (nebula and stars) with a glowing, softly pulsing rim: the platform of Hover. */
	private static void galaxyDisc(MultiBufferSource buffers, Matrix4f m, double cx, double cy, double cz, double radius, float fade, double time, int rim) {
		if (fade <= 0.01F) {
			return;
		}
		int seg = 32;
		double spin = time * 0.01;
		// the body: a slab of galaxy with real thickness, the same picture on the top, the side wall and the bottom, a little see-through
		VertexConsumer vc = buffers.getBuffer(FxDraw.galaxyClear());
		double rs = radius * Math.min(1.0, 0.4 + 0.6 * fade);
		double thick = 0.07;
		double yTop = cy + 0.012;
		double yLow = yTop - thick;
		int col = FxDraw.argb(0xFFFFFF, 0.78F * fade);
		int side = FxDraw.argb(mixRgb(0xFFFFFF, rim, 0.25), 0.78F * fade);
		double cs = Math.cos(spin);
		double sn = Math.sin(spin);
		for (int i = 0; i < seg; i++) {
			double a0 = Math.PI * 2 * i / seg;
			double a1 = Math.PI * 2 * (i + 1) / seg;
			double c0 = Math.cos(a0);
			double s0 = Math.sin(a0);
			double c1 = Math.cos(a1);
			double s1 = Math.sin(a1);
			// picture coordinates of the middle and of the edge (turning slowly with the galaxy); the bottom is its mirror
			float um = 0.5F;
			float vm = 0.5F;
			float u0 = (float) (0.5 + 0.42 * (c0 * cs - s0 * sn));
			float v0 = (float) (0.5 + 0.42 * (c0 * sn + s0 * cs));
			float u1 = (float) (0.5 + 0.42 * (c1 * cs - s1 * sn));
			float v1 = (float) (0.5 + 0.42 * (c1 * sn + s1 * cs));
			float u0i = (float) (0.5 + 0.34 * (c0 * cs - s0 * sn));
			float v0i = (float) (0.5 + 0.34 * (c0 * sn + s0 * cs));
			float u1i = (float) (0.5 + 0.34 * (c1 * cs - s1 * sn));
			float v1i = (float) (0.5 + 0.34 * (c1 * sn + s1 * cs));
			float x0 = (float) (cx + c0 * rs);
			float z0 = (float) (cz + s0 * rs);
			float x1 = (float) (cx + c1 * rs);
			float z1 = (float) (cz + s1 * rs);
			// top
			vc.addVertex(m, (float) cx, (float) yTop, (float) cz).setUv(um, vm).setColor(col);
			vc.addVertex(m, x0, (float) yTop, z0).setUv(u0, v0).setColor(col);
			vc.addVertex(m, x1, (float) yTop, z1).setUv(u1, v1).setColor(col);
			vc.addVertex(m, x1, (float) yTop, z1).setUv(u1, v1).setColor(col);
			// side wall: the outer ring of the picture
			vc.addVertex(m, x0, (float) yLow, z0).setUv(u0i, v0i).setColor(side);
			vc.addVertex(m, x1, (float) yLow, z1).setUv(u1i, v1i).setColor(side);
			vc.addVertex(m, x1, (float) yTop, z1).setUv(u1, v1).setColor(side);
			vc.addVertex(m, x0, (float) yTop, z0).setUv(u0, v0).setColor(side);
			// bottom
			vc.addVertex(m, (float) cx, (float) yLow, (float) cz).setUv(um, vm).setColor(col);
			vc.addVertex(m, x1, (float) yLow, z1).setUv(1F - u1, v1).setColor(col);
			vc.addVertex(m, x0, (float) yLow, z0).setUv(1F - u0, v0).setColor(col);
			vc.addVertex(m, x0, (float) yLow, z0).setUv(1F - u0, v0).setColor(col);
		}
		VertexConsumer glow = buffers.getBuffer(FxDraw.glow());
		float pulse = 0.55F + 0.15F * (float) Math.sin(time * 0.2);
		int in = FxDraw.argb(rim, pulse * fade);
		int out = FxDraw.argb(rim, 0F);
		for (int i = 0; i < seg; i++) {
			double a0 = Math.PI * 2 * i / seg;
			double a1 = Math.PI * 2 * (i + 1) / seg;
			double o = radius * 1.28;
			glow.addVertex(m, (float) (cx + Math.cos(a0) * radius * 0.96), (float) (cy + 0.01), (float) (cz + Math.sin(a0) * radius * 0.96)).setColor(in);
			glow.addVertex(m, (float) (cx + Math.cos(a1) * radius * 0.96), (float) (cy + 0.01), (float) (cz + Math.sin(a1) * radius * 0.96)).setColor(in);
			glow.addVertex(m, (float) (cx + Math.cos(a1) * o), (float) (cy + 0.01), (float) (cz + Math.sin(a1) * o)).setColor(out);
			glow.addVertex(m, (float) (cx + Math.cos(a0) * o), (float) (cy + 0.01), (float) (cz + Math.sin(a0) * o)).setColor(out);
		}
		// the same little white sparks as the portals, running around the platform, each with a short tail
		int sparks = 8;
		for (int k = 0; k < sparks; k++) {
			double way = k % 2 == 0 ? 1.0 : -0.8;
			double head = time * 0.06 * way + k * (Math.PI * 2 / sparks);
			double rr = radius * (1.18 + 0.05 * Math.sin(time * 0.1 + k * 1.3));
			for (int tail = 0; tail < 4; tail++) {
				double a = head - tail * 0.08 * way;
				double s = 0.032 * (1.0 - tail * 0.2);
				int sc = FxDraw.argb(0xFFFFFF, (1F - tail * 0.22F) * fade);
				FxDraw.cube(glow, m, cx + Math.cos(a) * rr, cy + 0.07 + 0.04 * Math.sin(time * 0.12 + k), cz + Math.sin(a) * rr, s, a, a * 0.7, sc);
			}
		}
	}

	private static int mixRgb(int a, int b, double t) {
		int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
		int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
		int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
		return (r << 16) | (g << 8) | bl;
	}

		/**
	 * A portal as a solid object: a flat oval with real thickness, standing in the world and facing a fixed way (normal), so walking
	 * around it you see it from the side, from behind and edge-on. Two faces (the view of the other side, or a galaxy, mirrored behind),
	 * a glowing band closing the edge, and a soft halo. center is camera-relative.
	 */
	/** One quad of a galaxy body, both windings (seen from either side whatever the culling). */
	private static void quad(VertexConsumer vc, Matrix4f m, Vec3 a, Vec3 b, Vec3 c, Vec3 d, float ua, float va, float ub, float vb, float uc, float vc2,
			float ud, float vd, int col) {
		Vec3[] p = {a, b, c, d};
		float[][] uv = {{ua, va}, {ub, vb}, {uc, vc2}, {ud, vd}};
		for (int pass = 0; pass < 2; pass++) {
			for (int k = 0; k < 4; k++) {
				int j = pass == 0 ? k : 3 - k;
				vc.addVertex(m, (float) p[j].x, (float) p[j].y, (float) p[j].z).setUv(uv[j][0], uv[j][1]).setColor(col);
			}
		}
	}

	/** The seed of this portal's rift shape on the High graphics level, 0 for the plain oval on the other levels. */
	private static long riftSeed(Fx e) {
		return dev.enderskills.logic.Quality.rifts() ? (long) e.id * 0x9E3779B97FL + 7L : 0L;
	}

	private static float cl(double v) {
		return (float) Math.max(0.02, Math.min(0.98, v));
	}

	private static void portalSolid(MultiBufferSource buffers, Matrix4f m, Vec3 center, Vec3 n, Vec3 t, Vec3 up, double rx, double ry, double depth,
			net.minecraft.resources.Identifier view, boolean live, float fade, double time, int rim, long riftSeed, boolean mirror) {
		if (fade <= 0.01F) {
			return;
		}
		// the outline: an oval, or on the High level a dimensional rift (a jagged shard that waves and changes shape, its edge thicker
		// and thinner as it goes, so it has real 3D relief). ox / oy are the corners (1 = the oval), hv the half thickness at each.
		boolean rift = riftSeed != 0L;
		double[] rad = rift ? Rift.radii(riftSeed, time) : null;
		int seg = rift ? Rift.N : 36;
		double half = depth * 0.5;
		double[] ox = new double[seg + 1];
		double[] oy = new double[seg + 1];
		double[] hv = new double[seg + 1];
		Vec3[] e = new Vec3[seg + 1];
		for (int i = 0; i <= seg; i++) {
			int k = i % seg;
			double a = Math.PI * 2 * k / seg;
			double r = rift ? rad[k] : 1.0;
			ox[i] = Math.cos(a) * r;
			oy[i] = Math.sin(a) * r;
			hv[i] = rift ? half * (1.0 + 0.55 * Math.sin(time * 0.09 + k * 1.3)) : half;
			e[i] = center.add(t.scale(ox[i] * rx)).add(up.scale(oy[i] * ry));
		}
		boolean window = view != null;
		// the same body as Hover's platform (galaxyDisc), standing up: a slab with real depth, the same slowly turning galaxy on
		// the front, the back and the side wall around it. A one-sided portal's front shows the other side (live view or the traced
		// picture) instead, only when you are in front of it; from behind it is the closed galaxy
		boolean camInFront = -(center.x * n.x + center.y * n.y + center.z * n.z) >= 0;
		if (mirror && !camInFront) {
			return; // a mirror portal has no back
		}
		boolean open = (live && camInFront) || (window && !live);
		if (open) {
			// (each buffer is asked for right before it is filled: asking for another kind may close the one asked before)
			VertexConsumer pic = buffers.getBuffer(live ? FxDraw.live(view) : FxDraw.portalFace(view));
			int colPic = FxDraw.argb(0xFFFFFF, 0.97F * fade);
			for (int i = 0; i < seg; i++) {
				double[][] pts = {{0, 0}, {ox[i], oy[i]}, {ox[i + 1], oy[i + 1]}, {ox[i + 1], oy[i + 1]}};
				for (int pass = 0; pass < 2; pass++) {
					for (int k = 0; k < 4; k++) {
						double[] q = pts[pass == 0 ? k : 3 - k];
						Vec3 p = center.add(t.scale(q[0] * rx)).add(up.scale(q[1] * ry)).add(n.scale(half + 0.002));
						// live: the picture fully in the middle, the portal's color creeping in toward the rim
						int c = live ? FxDraw.argb(rim, (q[0] == 0 && q[1] == 0 ? 1F : 0.72F) * fade) : colPic;
						pic.addVertex(m, (float) p.x, (float) p.y, (float) p.z).setUv(cl(0.5 - 0.5 * q[0]), cl(0.5 - 0.5 * q[1])).setColor(c);
					}
				}
			}
		}
		VertexConsumer vc = buffers.getBuffer(FxDraw.galaxyClear());
		double turn = time * 0.01;
		double cs = Math.cos(turn);
		double sn = Math.sin(turn);
		int col = FxDraw.argb(0xFFFFFF, 0.9F * fade);
		int sideCol = FxDraw.argb(mixRgb(0xFFFFFF, rim, 0.25), 0.9F * fade);
		Vec3 front = n.scale(half);
		Vec3 back = n.scale(-half);
		for (int i = 0; i < seg; i++) {
			double c0 = ox[i];
			double s0 = oy[i];
			double c1 = ox[i + 1];
			double s1 = oy[i + 1];
			// picture coordinates as on the platform: the middle, the edge (turning slowly), and a ring a little inside for the side wall
			float u0 = cl(0.5 + 0.42 * (c0 * cs - s0 * sn));
			float v0 = cl(0.5 + 0.42 * (c0 * sn + s0 * cs));
			float u1 = cl(0.5 + 0.42 * (c1 * cs - s1 * sn));
			float v1 = cl(0.5 + 0.42 * (c1 * sn + s1 * cs));
			float u0i = cl(0.5 + 0.34 * (c0 * cs - s0 * sn));
			float v0i = cl(0.5 + 0.34 * (c0 * sn + s0 * cs));
			float u1i = cl(0.5 + 0.34 * (c1 * cs - s1 * sn));
			float v1i = cl(0.5 + 0.34 * (c1 * sn + s1 * cs));
			Vec3 e0 = e[i];
			Vec3 e1 = e[i + 1];
			Vec3 f0 = n.scale(hv[i]);
			Vec3 f1 = n.scale(hv[i + 1]);
			if (!open) { // front face (the middle is a flat fan, the corners follow the wavy edge)
				quad(vc, m, center.add(front), e0.add(f0), e1.add(f1), e1.add(f1), 0.5F, 0.5F, u0, v0, u1, v1, u1, v1, col);
			}
			if (mirror) {
				continue; // only the front: no back face, no side wall
			}
			// back face (the mirror of the picture, like the platform's bottom)
			quad(vc, m, center.add(back), e1.subtract(f1), e0.subtract(f0), e0.subtract(f0), 0.5F, 0.5F, 1F - u1, v1, 1F - u0, v0, 1F - u0, v0, col);
			// side wall: the outer ring of the picture, with a touch of the portal's color
			quad(vc, m, e0.subtract(f0), e1.subtract(f1), e1.add(f1), e0.add(f0), u0i, v0i, u1i, v1i, u1, v1, u0, v0, sideCol);
		}
		VertexConsumer glow = buffers.getBuffer(FxDraw.glow());
		float pulse = 0.55F + 0.15F * (float) Math.sin(time * 0.15);
		int in = FxDraw.argb(rim, pulse * fade);
		int out = FxDraw.argb(rim, 0F);
		for (int i = 0; i < seg && !mirror; i++) { // (a mirror portal has no side: no band around the edge)
			// the band around the edge, from the front face to the back one
			Vec3 fa = e[i].add(n.scale(hv[i]));
			Vec3 fb = e[i + 1].add(n.scale(hv[i + 1]));
			Vec3 ba = e[i].subtract(n.scale(hv[i]));
			Vec3 bb = e[i + 1].subtract(n.scale(hv[i + 1]));
			int edge = FxDraw.argb(rim, Math.min(1F, pulse + 0.25F) * fade);
			for (int pass = 0; pass < 2; pass++) {
				Vec3[] q = pass == 0 ? new Vec3[] {fa, fb, bb, ba} : new Vec3[] {ba, bb, fb, fa};
				for (Vec3 p : q) {
					glow.addVertex(m, (float) p.x, (float) p.y, (float) p.z).setColor(edge);
				}
			}
		}
		if (rift) {
			// the glow around the rift: a soft halo that fades out from the jagged edge, on both faces
			int haloIn = FxDraw.argb(rim, Math.min(1F, pulse + 0.2F) * fade);
			for (int side = 0; side < (mirror ? 1 : 2); side++) {
				for (int i = 0; i < seg; i++) {
					double s0 = side == 0 ? hv[i] : -hv[i];
					double s1 = side == 0 ? hv[i + 1] : -hv[i + 1];
					Vec3 a0 = e[i].add(n.scale(s0));
					Vec3 a1 = e[i + 1].add(n.scale(s1));
					Vec3 b0 = center.add(e[i].subtract(center).scale(1.32)).add(n.scale(s0));
					Vec3 b1 = center.add(e[i + 1].subtract(center).scale(1.32)).add(n.scale(s1));
					for (int pass = 0; pass < 2; pass++) {
						Vec3[] q = pass == 0 ? new Vec3[] {a0, a1, b1, b0} : new Vec3[] {b0, b1, a1, a0};
						int[] cq = pass == 0 ? new int[] {haloIn, haloIn, out, out} : new int[] {out, out, haloIn, haloIn};
						for (int k = 0; k < 4; k++) {
							glow.addVertex(m, (float) q[k].x, (float) q[k].y, (float) q[k].z).setColor(cq[k]);
						}
					}
				}
			}
		}
		// swirling streaks around the edge (three layers, the middle one the other way): only the bright parts are drawn, so the SHAPE
		// itself turns around the middle; that shows even with shader packs that draw every glow plain white. The inside stays still.
		int fine = 120;
		for (int side = 0; side < (mirror ? 1 : 2); side++) {
			double off = side == 0 ? half : -half;
			for (int layer = 0; layer < 3; layer++) {
				int arms = 3 + layer;
				double spin = time * (layer == 1 ? -0.11 : 0.15) + layer * 1.7;
				double r0 = 1.0 + layer * 0.03;
				double r1 = 1.12 + layer * 0.08;
				float strength = pulse * fade * (1F - layer * 0.2F);
				for (int j = 0; j < fine; j++) {
					double a0 = Math.PI * 2 * j / fine;
					double a1 = Math.PI * 2 * (j + 1) / fine;
					float w0 = swirl(a0, arms, spin);
					float w1 = swirl(a1, arms, spin);
					if (w0 < 0.18F && w1 < 0.18F) {
						continue; // a gap between two streaks
					}
					double k0 = rift ? Rift.radiusAt(rad, a0) : 1.0;
					double k1 = rift ? Rift.radiusAt(rad, a1) : 1.0;
					Vec3 i0 = center.add(t.scale(Math.cos(a0) * rx * r0 * k0)).add(up.scale(Math.sin(a0) * ry * r0 * k0)).add(n.scale(off));
					Vec3 i1 = center.add(t.scale(Math.cos(a1) * rx * r0 * k1)).add(up.scale(Math.sin(a1) * ry * r0 * k1)).add(n.scale(off));
					Vec3 o0 = center.add(t.scale(Math.cos(a0) * rx * r1 * k0)).add(up.scale(Math.sin(a0) * ry * r1 * k0)).add(n.scale(off));
					Vec3 o1 = center.add(t.scale(Math.cos(a1) * rx * r1 * k1)).add(up.scale(Math.sin(a1) * ry * r1 * k1)).add(n.scale(off));
					int ci0 = FxDraw.argb(whiter(rim, w0), (0.35F + 0.65F * w0) * strength);
					int ci1 = FxDraw.argb(whiter(rim, w1), (0.35F + 0.65F * w1) * strength);
					int co0 = FxDraw.argb(rim, 0.25F * w0 * strength);
					int co1 = FxDraw.argb(rim, 0.25F * w1 * strength);
					for (int pass = 0; pass < 2; pass++) {
						Vec3[] q = pass == 0 ? new Vec3[] {i0, i1, o1, o0} : new Vec3[] {o0, o1, i1, i0};
						int[] cq = pass == 0 ? new int[] {ci0, ci1, co1, co0} : new int[] {co0, co1, ci1, ci0};
						for (int k = 0; k < 4; k++) {
							glow.addVertex(m, (float) q[k].x, (float) q[k].y, (float) q[k].z).setColor(cq[k]);
						}
					}
				}
			}
		}
		// little white sparks orbiting the portal, each with a short tail (like particles running around it)
		int sparks = (int) Math.round(10 * Math.max(0.0, Math.min(1.0, dev.enderskills.data.EsSettings.get().portalParticleDensity))
				* dev.enderskills.logic.Quality.particles());
		for (int k = 0; k < sparks; k++) {
			double way = k % 2 == 0 ? 1.0 : -0.8;
			double head = time * 0.06 * way + k * (Math.PI * 2 / sparks);
			double rr = 1.1 + 0.05 * Math.sin(time * 0.1 + k * 1.3);
			for (int tail = 0; tail < 5; tail++) {
				double a = head - tail * 0.06 * way;
				double s = 0.055 * (1.0 - tail * 0.17);
				int sc = FxDraw.argb(0xFFFFFF, (1F - tail * 0.18F) * fade);
				double kk = rift ? Rift.radiusAt(rad, a) : 1.0;
				Vec3 p = center.add(t.scale(Math.cos(a) * rx * rr * kk)).add(up.scale(Math.sin(a) * ry * rr * kk));
				for (int side = 0; side < (mirror ? 1 : 2); side++) {
					Vec3 c = p.add(n.scale((side == 0 ? half : -half) * 1.05));
					Vec3[] q = {c.subtract(t.scale(s)).subtract(up.scale(s)), c.add(t.scale(s)).subtract(up.scale(s)), c.add(t.scale(s)).add(up.scale(s)),
							c.subtract(t.scale(s)).add(up.scale(s))};
					for (int pass = 0; pass < 2; pass++) {
						for (int idx = 0; idx < 4; idx++) {
							Vec3 v = q[pass == 0 ? idx : 3 - idx];
							glow.addVertex(m, (float) v.x, (float) v.y, (float) v.z).setColor(sc);
						}
					}
				}
			}
		}
	}

	/** How bright the swirl is at this angle: a few soft streaks that move around as spin grows. */
	private static float swirl(double angle, int arms, double spin) {
		double s = 0.5 + 0.5 * Math.sin(angle * arms - spin);
		return (float) (s * s * s);
	}

	/** The rim color, whiter where the swirl is brightest. */
	private static int whiter(int rgb, float w) {
		float k = w * 0.55F;
		int r = (int) ((rgb >> 16 & 0xFF) + (255 - (rgb >> 16 & 0xFF)) * k);
		int g = (int) ((rgb >> 8 & 0xFF) + (255 - (rgb >> 8 & 0xFF)) * k);
		int b = (int) ((rgb & 0xFF) + (255 - (rgb & 0xFF)) * k);
		return r << 16 | g << 8 | b;
	}

	/** The view of the other side on a smooth oval facing you, with a soft glowing rim that breathes. */
	private static void window(MultiBufferSource buffers, Matrix4f m, Vec3 center, double rx, double ry, net.minecraft.resources.Identifier texture,
			float fade, double time, int rim) {
		if (fade <= 0.01F) {
			return;
		}
		Vec3 h = new Vec3(center.x, 0, center.z);
		Vec3 right = h.lengthSqr() < 1.0E-6 ? new Vec3(1, 0, 0) : new Vec3(h.z, 0, -h.x).normalize();
		int seg = 40;
		VertexConsumer vc = buffers.getBuffer(FxDraw.alphaTex(texture));
		int col = FxDraw.argb(0xFFFFFF, 0.97F * fade);
		for (int i = 0; i < seg; i++) {
			double a0 = Math.PI * 2 * i / seg;
			double a1 = Math.PI * 2 * (i + 1) / seg;
			double[][] pts = {{0, 0}, {Math.cos(a0), Math.sin(a0)}, {Math.cos(a1), Math.sin(a1)}, {Math.cos(a1), Math.sin(a1)}};
			for (double[] q : pts) {
				Vec3 p = vertex(center, right, rx, ry, q[0], q[1], null, 0);
				vc.addVertex(m, (float) p.x, (float) p.y, (float) p.z).setUv((float) (0.5 - 0.5 * q[0]), (float) (0.5 - 0.5 * q[1])).setColor(col);
			}
		}
		VertexConsumer glow = buffers.getBuffer(RenderTypes.lightning());
		float pulse = 0.55F + 0.15F * (float) Math.sin(time * 0.15);
		int in = FxDraw.argb(rim, pulse * fade);
		int out = FxDraw.argb(rim, 0F);
		for (int i = 0; i < seg; i++) {
			double a0 = Math.PI * 2 * i / seg;
			double a1 = Math.PI * 2 * (i + 1) / seg;
			Vec3 p0 = vertex(center, right, rx, ry, Math.cos(a0) * 0.97, Math.sin(a0) * 0.97, null, 0);
			Vec3 p1 = vertex(center, right, rx, ry, Math.cos(a1) * 0.97, Math.sin(a1) * 0.97, null, 0);
			Vec3 q0 = vertex(center, right, rx, ry, Math.cos(a0) * 1.2, Math.sin(a0) * 1.2, null, 0);
			Vec3 q1 = vertex(center, right, rx, ry, Math.cos(a1) * 1.2, Math.sin(a1) * 1.2, null, 0);
			glow.addVertex(m, (float) p0.x, (float) p0.y, (float) p0.z).setColor(in);
			glow.addVertex(m, (float) p1.x, (float) p1.y, (float) p1.z).setColor(in);
			glow.addVertex(m, (float) q1.x, (float) q1.y, (float) q1.z).setColor(out);
			glow.addVertex(m, (float) q0.x, (float) q0.y, (float) q0.z).setColor(out);
		}
	}

	private static Vec3 vertex(Vec3 c, Vec3 right, double w, double hh, double x, double y, Vec3 toCam, double lift) {
		return toCam == null ? c.add(right.scale(x * w)).add(0, y * hh, 0) : c.add(right.scale(x * w)).add(0, y * hh, 0).add(toCam.scale(lift));
	}

	/**
	 * Grasp: blocky arms (4x12 pixels, like the game's own) rise out of the ground around a held creature, bend over it and close their
	 * hands on it. They follow the creature, rise when it is caught and sway a little while it is held.
	 */
	private static final java.util.Set<String> EIGHT_LEGS = java.util.Set.of("spider", "cave_spider");
	private static final java.util.Set<String> FOUR_LEGS = java.util.Set.of("creeper", "pig", "cow", "mooshroom", "sheep", "wolf", "cat", "ocelot",
			"horse", "donkey", "mule", "skeleton_horse", "zombie_horse", "camel", "llama", "trader_llama", "goat", "fox", "panda", "polar_bear",
			"hoglin", "zoglin", "ravager", "sniffer", "armadillo", "rabbit", "turtle", "axolotl", "frog");

	/** How many legs a creature stands on (arms hold one leg each): 8 for spiders, 4 for the four-legged, 2 for everything else. */
	private static int legs(Entity t) {
		String key = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(t.getType()).getPath();
		return EIGHT_LEGS.contains(key) ? 8 : FOUR_LEGS.contains(key) ? 4 : 2;
	}

	/** Top of the ground under a point (the first solid block going down), or the given y when there is none within 48 blocks. */
	private static double groundBelow(ClientLevel level, double x, double y, double z) {
		net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos();
		for (int i = 0; i < 48; i++) {
			pos.set((int) Math.floor(x), (int) Math.floor(y + 0.3) - i, (int) Math.floor(z));
			net.minecraft.world.level.block.state.BlockState st = level.getBlockState(pos);
			if (!st.getCollisionShape(level, pos).isEmpty()) {
				return pos.getY() + st.getCollisionShape(level, pos).max(net.minecraft.core.Direction.Axis.Y);
			}
		}
		return y;
	}

	/**
	 * Grasp: small arms come up out of the GROUND and hold the creature by its legs, one arm for each leg (two, four or eight). They rise when
	 * the creature is caught and then hold on. For a creature in the air the arms are long: they stretch up from the ground to its feet.
	 */
	private static void graspArms(MultiBufferSource buffers, Matrix4f m, Vec3 cam, Fx e, float partial, float fade, double time) {
		Minecraft mc = Minecraft.getInstance();
		Entity target = mc.level == null ? null : mc.level.getEntity(e.id);
		if (target == null || !target.isAlive()) {
			return;
		}
		Vec3 base = target.getPosition(partial);
		double w = Math.max(0.35, target.getBbWidth());
		double h = Math.max(0.4, target.getBbHeight());
		double grow = Math.min(1.0, (e.age + partial) / 7.0);
		grow = 1 - Math.pow(1 - grow, 3);
		float yaw = target instanceof net.minecraft.world.entity.LivingEntity living
				? net.minecraft.util.Mth.rotLerp(partial, living.yBodyRotO, living.yBodyRot) : target.getYRot();
		double yr = Math.toRadians(yaw);
		Vec3 fwd = new Vec3(-Math.sin(yr), 0, Math.cos(yr));
		Vec3 right = new Vec3(Math.cos(yr), 0, Math.sin(yr));
		// a little see-through (not solid): black by default, or the color chosen for Grasp
		VertexConsumer vc = buffers.getBuffer(FxDraw.translucent());
		boolean black = color("grasp", -1) == -1;
		int col = FxDraw.argb(black ? 0x000000 : color("grasp", VOID), 0.78F);
		int n = legs(target);
		for (int i = 0; i < n; i++) {
			double side;
			double front;
			if (n == 2) {
				side = (i == 0 ? -1 : 1) * Math.max(0.12, w * 0.22);
				front = 0;
			} else if (n == 4) {
				side = (i % 2 == 0 ? -1 : 1) * w * 0.24;
				front = (i < 2 ? 1 : -1) * w * 0.3;
			} else {
				double a = Math.PI * 2 * i / n + 0.2;
				side = Math.cos(a) * w * 0.42;
				front = Math.sin(a) * w * 0.42;
			}
			Vec3 leg = base.add(right.scale(side)).add(fwd.scale(front));
			double gy = groundBelow(mc.level, leg.x, base.y, leg.z);
			double hy = Math.max(gy + 0.3, base.y + Math.min(0.45, h * 0.3)); // gripping the lower part of the leg
			double top = gy + (hy - gy) * grow;
			Vec3 root = new Vec3(leg.x, gy - 0.25, leg.z);
			Vec3 hand = new Vec3(leg.x, top, leg.z);
			Vec3 elbow = new Vec3(leg.x + (i % 2 == 0 ? 0.07 : -0.07), gy + (top - gy) * 0.5, leg.z);
			armRod(vc, m, cam, root, elbow, 0.15, col);
			armRod(vc, m, cam, elbow, hand, 0.15, col);
			// the hand around the leg, with two fingers bent in
			FxDraw.texBox(vc, m, hand.subtract(cam), new Vec3(0, 1, 0), 0.24, 0.2, col);
			FxDraw.texBox(vc, m, hand.add(0.1, 0.05, 0).subtract(cam), new Vec3(0, 1, 0), 0.07, 0.16, col);
			FxDraw.texBox(vc, m, hand.add(-0.1, 0.05, 0).subtract(cam), new Vec3(0, 1, 0), 0.07, 0.16, col);
		}
	}

	private static void armRod(VertexConsumer vc, Matrix4f m, Vec3 cam, Vec3 from, Vec3 to, double width, int col) {
		Vec3 d = to.subtract(from);
		double len = d.length();
		if (len < 0.05) {
			return;
		}
		FxDraw.texBox(vc, m, from.add(d.scale(0.5)).subtract(cam), d, width, len + 0.05, col);
	}

	/**
	 * Shadow Jab at its top level: small black arms (a forearm and a fist) come out of the dark around a creature and punch it, again and
	 * again from different sides, each arm on its own beat.
	 */
	private static void jabFists(MultiBufferSource buffers, Matrix4f m, Vec3 cam, Fx e, float partial, double time) {
		Minecraft mc = Minecraft.getInstance();
		Entity target = mc.level == null ? null : mc.level.getEntity(e.id);
		if (target == null || !target.isAlive()) {
			return;
		}
		Vec3 base = target.getPosition(partial);
		double h = Math.max(0.5, target.getBbHeight());
		double w = Math.max(0.3, target.getBbWidth());
		VertexConsumer vc = buffers.getBuffer(FxDraw.dark());
		int arms = h > 1.2 ? 5 : 3;
		for (int i = 0; i < arms; i++) {
			double beat = (time * 0.35 + i * 1.7 + e.id * 0.37) % 1.0; // each arm has its own rhythm
			double punch = Math.sin(beat * Math.PI); // out, in (the hit), out
			double a = (i + (e.id % 7) * 0.31 + Math.floor(time * 0.35 + i * 1.7 + e.id * 0.37) * 0.9) * 2.399963; // a new side every punch
			Vec3 out = new Vec3(Math.cos(a), 0, Math.sin(a));
			double dist = w * 0.5 + 1.1 - punch * 0.85;
			double y = h * (0.3 + 0.4 * ((i * 0.37 + e.id * 0.13) % 1.0));
			Vec3 hand = base.add(out.scale(dist)).add(0, y, 0);
			Vec3 elbow = hand.add(out.scale(0.5));
			Vec3 in = out.scale(-1);
			armPiece(vc, m, cam, elbow, hand, 0.14, 0xFF000000);
			FxDraw.box(vc, m, hand.subtract(cam), in, 0.2, 0.2, 0xFF000000);
		}
	}

	private static void armPiece(VertexConsumer vc, Matrix4f m, Vec3 cam, Vec3 from, Vec3 to, double width, int col) {
		Vec3 d = to.subtract(from);
		double len = d.length();
		if (len < 0.05) {
			return;
		}
		FxDraw.box(vc, m, from.add(d.scale(0.5)).subtract(cam), d, width, len + 0.1, col);
	}

	/**
	 * The Fireball in flight, in the look the settings ask for: GHAST = a real fireball like the ghast's (its fire charge face, a
	 * hot glow around it and the flames of the mod trailing behind), SPHERE = a round 3D ball, DISC = a round flat one.
	 */
	/** A literal ball of fire: a bright core, an orange body and a red glow (round, or a spinning cube), 3D, with a trail of fire behind it. */
	private static void fireBall(MultiBufferSource buffers, Matrix4f m, Camera camera, Vec3 cam, Fx b, double time, boolean cube) {
		Vec3 c = b.pos.subtract(cam);
		VertexConsumer vc = buffers.getBuffer(net.minecraft.client.renderer.rendertype.RenderTypes.lightning());
		VertexConsumer glow = buffers.getBuffer(FxDraw.additive("glow_particle"));
		int col = color(b.skill, 0xFF8A20);
		float pulse = 0.92F + 0.08F * (float) Math.sin(time * 0.6);
		int size = b.trail.size();
		int k = 0;
		for (Vec3 at : b.trail) { // the trail: shrinking balls going from orange to deep red, with a soft glow
			double f = 1.0 - k / (double) Math.max(1, size);
			Vec3 q = at.subtract(cam);
			int tint = k < size / 3 ? col : 0xE03808;
			if (cube) {
				FxDraw.cube(vc, m, q.x, q.y, q.z, 0.34 * f, time * 0.1 + k, time * 0.07, FxDraw.argb(tint, (float) (0.5 * f)));
			} else {
				FxDraw.sphere(vc, m, q.x, q.y, q.z, 0.4 * f, FxDraw.argb(tint, (float) (0.55 * f)), 10);
			}
			FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), q.x, q.y, q.z, 1.1 * f, 0F, FxDraw.argb(0xFF6A18, (float) (0.35 * f)));
			k++;
		}
		if (cube) {
			FxDraw.cube(vc, m, c.x, c.y, c.z, 0.52 * pulse, time * 0.12, time * 0.08, FxDraw.argb(0xE03808, 0.45F));
			FxDraw.cube(vc, m, c.x, c.y, c.z, 0.42 * pulse, -time * 0.1, time * 0.13, FxDraw.argb(col, 0.9F));
			FxDraw.cube(vc, m, c.x, c.y, c.z, 0.26, time * 0.2, time * 0.15, FxDraw.argb(0xFFF4C0, 1F));
		} else {
			FxDraw.sphere(vc, m, c.x, c.y, c.z, 0.66 * pulse, FxDraw.argb(0xE03808, 0.35F), 14);
			FxDraw.sphere(vc, m, c.x, c.y, c.z, 0.5 * pulse, FxDraw.argb(col, 0.85F), 14);
			FxDraw.sphere(vc, m, c.x, c.y, c.z, 0.3, FxDraw.argb(0xFFF4C0, 1F), 12);
		}
		FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), c.x, c.y, c.z, 2.6 * pulse, 0F, FxDraw.argb(0xFF7A1A, 0.5F));
	}

	private static void fireball(MultiBufferSource buffers, Matrix4f m, Camera camera, Vec3 cam, Fx b, double time) {
		Vec3 c = b.pos.subtract(cam);
		int col = color(b.skill, FIRE);
		float pulse = 0.85F + 0.15F * (float) Math.sin(time * 0.5);
		switch (EsSettings.get().fireballStyle) {
			case BALL, CUBE -> fireBall(buffers, m, camera, cam, b, time, EsSettings.get().fireballStyle == EsSettings.FireballStyle.CUBE);
			case SPHERE -> {
				FxDraw.texSphere(buffers.getBuffer(FxDraw.additive("explode")), m, c.x, c.y, c.z, 0.5, FxDraw.argb(col, 0.95F * pulse), 12, 4F, (float) (time * 0.03));
				FxDraw.texSphere(buffers.getBuffer(FxDraw.additive("glowing")), m, c.x, c.y, c.z, 0.32, FxDraw.argb(0xFFF1B0, 0.9F), 10, 2F, 0F);
			}
			case DISC -> {
				VertexConsumer glow = buffers.getBuffer(FxDraw.additive("glowing"));
				FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), c.x, c.y, c.z, 0.62 * pulse, 0F, FxDraw.argb(col, 0.9F));
				FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), c.x, c.y, c.z, 0.34, 0F, FxDraw.argb(0xFFF6D0, 1.0F));
			}
			default -> {
				// ghast fireball: the fire charge face, with a hot glow under it
				VertexConsumer glow = buffers.getBuffer(FxDraw.additive("glowing"));
				FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), c.x, c.y, c.z, 1.15 * pulse, 0F, FxDraw.argb(col, 0.55F));
				VertexConsumer face = buffers.getBuffer(FxDraw.alphaTex(net.minecraft.resources.Identifier.withDefaultNamespace("textures/item/fire_charge.png")));
				FxDraw.sprite(face, m, camera.leftVector(), camera.upVector(), c.x, c.y, c.z, 0.62, 0F, FxDraw.argb(0xFFFFFF, 1.0F));
			}
		}
	}

	private static void drawBolt(MultiBufferSource buffers, Matrix4f m, Camera camera, Vec3 cam, Fx b, double time) {
		switch (b.skill) {
			case "fireball" -> fireball(buffers, m, camera, cam, b, time);
			case "gloom" -> {
				if (b.trail.size() >= 2) {
					Vec3[] p = new Vec3[b.trail.size()];
					double[] rad = new double[p.length];
					int i = 0;
					for (Vec3 at : b.trail) {
						p[i] = at.subtract(cam);
						rad[i] = 0.18 * (1 - i / (double) p.length) + 0.02;
						i++;
					}
					FxDraw.tube(buffers.getBuffer(FxDraw.universe()), m, p, rad, FxDraw.argb(color(b.skill, VOID), 0.9F), 8);
				}
			}
			case "black_volley_flame", "black_scouring_flame", "black_flame_ball" -> {
				// a small black fireball: a pitch-black core, a violet halo and a tapering tail of dark embers behind it
				Vec3 c = b.pos.subtract(cam);
				double ballScale = b.skill.equals("black_flame_ball") ? 1.7 : 1.0; // the lone shot of the first Black Flame skill is bigger than the volley's
				VertexConsumer glow = buffers.getBuffer(FxDraw.additive("glow_particle"));
				VertexConsumer core = buffers.getBuffer(FxDraw.dark());
				int tint = color(b.skill, 0x8C8C99);
				int size = b.trail.size();
				int k = 0;
				for (Vec3 at : b.trail) {
					double f = 1.0 - k / (double) Math.max(1, size);
					Vec3 q = at.subtract(cam);
					FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), q.x, q.y, q.z, 0.55 * ballScale * f, 0F, FxDraw.argb(tint, (float) (0.35 * f)));
					if (k % 2 == 1) {
						FxDraw.sphere(core, m, q.x, q.y, q.z, 0.17 * ballScale * f, 0xFF000000, 8);
					}
					k++;
				}
				FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), c.x, c.y, c.z, 0.95 * ballScale, 0F, FxDraw.argb(tint, 0.5F));
				FxDraw.sphere(core, m, c.x, c.y, c.z, 0.24 * ballScale, 0xFF000000, 12);
				FxDraw.sprite(glow, m, camera.leftVector(), camera.upVector(), c.x, c.y, c.z, 0.38 * ballScale, 0F, FxDraw.argb(0xE4E4EC, 0.55F));
			}
			case "black_raging_flame_ball" -> {
				Vec3 c = b.pos.subtract(cam);
				FxDraw.cube(buffers.getBuffer(FxDraw.universeDark()), m, c.x, c.y, c.z, 0.35, time * 0.2, time * 0.13, 0xFFFFFFFF);
				FxDraw.cube(buffers.getBuffer(FxDraw.universe()), m, c.x, c.y, c.z, 0.5, -time * 0.15, time * 0.1, FxDraw.argb(VOID, 0.7F));
			}
			default -> {
			}
		}
	}

	private static void drawSprites(MultiBufferSource buffers, Matrix4f m, Camera camera, Vec3 cam, float partial) {
		if (SPRITES.isEmpty()) {
			return;
		}
		Vector3fc left = camera.leftVector();
		Vector3fc up = camera.upVector();
		Map<String, List<Sprite>> groups = new HashMap<>();
		for (Sprite s : SPRITES) {
			groups.computeIfAbsent((s.add ? "+" : "-") + s.tex, k -> new ArrayList<>()).add(s);
		}
		for (Map.Entry<String, List<Sprite>> g : groups.entrySet()) {
			String tex = g.getKey().substring(1);
			RenderType type = tex.startsWith("id:") ? FxDraw.alphaTex(net.minecraft.resources.Identifier.tryParse(tex.substring(3)))
					: g.getKey().charAt(0) == '+' ? FxDraw.additive(tex) : FxDraw.alpha(tex);
			VertexConsumer vc = buffers.getBuffer(type);
			for (Sprite s : g.getValue()) {
				float age = (s.age + partial) / s.life;
				float half = s.shrink ? s.half * Math.max(0F, 1F - age) : s.half;
				float alpha = s.alpha * (s.shrink ? 1F : Math.min(1F, (1F - age) * 3F));
				double x = s.px + (s.x - s.px) * partial - cam.x;
				double y = s.py + (s.y - s.py) * partial - cam.y;
				double z = s.pz + (s.z - s.pz) * partial - cam.z;
				if (s.frames > 0) { // Minecraft's animated fire: one frame of the strip, advancing as it ages
					int frame = (s.frame0 + (int) ((s.age + partial) * 0.7F)) % s.frames;
					if (s.block) { // as a fire block: four leaning planes, seen from every side
						FxDraw.fireBlock(vc, m, x, y - half * 0.4, z, half * 2.2, frame, s.frames, FxDraw.argb(s.rgb, Math.min(1F, alpha * 1.1F)));
					} else {
						FxDraw.spriteFrame(vc, m, left, up, x, y, z, half, s.roll, FxDraw.argb(s.rgb, alpha), frame, s.frames);
					}
				} else {
					FxDraw.sprite(vc, m, left, up, x, y, z, half, s.roll, FxDraw.argb(s.rgb, alpha));
				}
			}
		}
	}
}
