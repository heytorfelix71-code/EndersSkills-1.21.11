package dev.enderskills.logic;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.data.EsSettings;

/**
 * Wall and Dome: temporary walls made of the ground's own blocks. Small blocks in the way (slabs, carpets, grass,
 * flowers...) are removed and put back when the wall goes away; broken wall blocks drop nothing.
 */
public final class EarthStructures {
	private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

	private static final class Structure {
		final UUID owner;
		final String skill;
		final ServerLevel level;
		final Map<BlockPos, BlockState> original = new LinkedHashMap<>();
		final Map<BlockPos, BlockState> placed = new LinkedHashMap<>();
		int until;
		/** Dome only: where the shell is (so its gaps can be found and filled). */
		BlockPos domeCenter;
		int domeRadius;
		int roofY;
		int sealStage;
		int sealAt = Integer.MAX_VALUE;

		Structure(UUID owner, String skill, ServerLevel level, int until) {
			this.owner = owner;
			this.skill = skill;
			this.level = level;
			this.until = until;
		}
	}

	private static final List<Structure> STRUCTURES = new ArrayList<>();
	private static int now;

	private EarthStructures() {
	}

	public static boolean has(ServerPlayer p, String skill) {
		return find(p.getUUID(), skill) != null;
	}

	private static Structure find(UUID owner, String skill) {
		for (Structure s : STRUCTURES) {
			if (s.owner.equals(owner) && s.skill.equals(skill)) {
				return s;
			}
		}
		return null;
	}

	/** Toggle mode from the configured level on: the wall stays until the ability is used again. */
	public static boolean toggleMode(ServerPlayer p, String skill) {
		return Progression.data(p).level(skill) >= EsSettings.get().earthToggleLevel;
	}

	/** Builds the Wall (in front of the player) or the Dome (around the player). */
	public static boolean build(ServerPlayer p, String skill) {
		EsSettings cfg = EsSettings.get();
		ServerLevel level = (ServerLevel) p.level();
		Structure old = find(p.getUUID(), skill);
		if (old != null) {
			dissolve(old);
			STRUCTURES.remove(old);
		}
		// toggle mode: stays until used again, but goes away by itself after the configured time so it is never forgotten
		int toggleTicks = 20 * Math.max(0, cfg.earthToggleMaxSeconds);
		int duration = toggleMode(p, skill) ? (toggleTicks > 0 ? now + toggleTicks : Integer.MAX_VALUE)
				: now + (int) Math.max(20, AbilityManager.value(p, skill, "DURATION"));
		Structure s = new Structure(p.getUUID(), skill, level, duration);
		double force = AbilityManager.value(p, skill, "FORCE");
		if (skill.equals("wall")) {
			int width = size(cfg.wallWidth, AbilityManager.value(p, skill, "WIDTH"), cfg.wallSizeScale, cfg.wallMaxWidth);
			int height = size(cfg.wallHeight, AbilityManager.value(p, skill, "HEIGHT"), cfg.wallSizeScale, cfg.wallMaxHeight);
			double range = cfg.wallDistance > 0 ? cfg.wallDistance : Math.min(AbilityManager.value(p, skill, "RANGE"), 6.0);
			Vec3 look = Aim.look(p);
			Vec3 fwd = new Vec3(look.x, 0, look.z);
			fwd = fwd.lengthSqr() < 1.0E-4 ? new Vec3(0, 0, 1) : fwd.normalize();
			// snap to the main axes so the wall is straight, like a real wall
			Vec3 n = Math.abs(fwd.x) > Math.abs(fwd.z) ? new Vec3(Math.signum(fwd.x), 0, 0) : new Vec3(0, 0, Math.signum(fwd.z));
			Vec3 side = new Vec3(-n.z, 0, n.x);
			Vec3 center = p.position().add(n.scale(range));
			int half = Math.max(0, (width - 1) / 2);
			for (int w = -half; w <= half; w++) {
				for (int t = 0; t < Math.max(1, cfg.wallThickness); t++) {
					Vec3 at = center.add(side.scale(w)).add(n.scale(t));
					column(s, p, BlockPos.containing(at.x, p.getY(), at.z), height, force);
				}
			}
			for (int k = 1; k <= Math.max(0, cfg.wallWings); k++) { // side walls folded towards the player
				for (int sign = -1; sign <= 1; sign += 2) {
					Vec3 at = center.add(side.scale(sign * half)).subtract(n.scale(k));
					column(s, p, BlockPos.containing(at.x, p.getY(), at.z), height, force);
				}
			}
		} else {
			int r = size(cfg.domeRadius, AbilityManager.value(p, skill, "WIDTH"), cfg.domeSizeScale, cfg.domeMaxRadius);
			int height = size(cfg.domeHeight, AbilityManager.value(p, skill, "HEIGHT"), cfg.domeSizeScale, cfg.domeMaxHeight);
			BlockPos c = p.blockPosition();
			for (int x = -r; x <= r; x++) {
				for (int z = -r; z <= r; z++) {
					double d = Math.sqrt(x * x + z * z);
					if (d > r + 0.5) {
						continue;
					}
					if (d >= r - 0.5) {
						column(s, p, c.offset(x, 0, z), height, force);
					} else if (cfg.domeRoof) {
						BlockPos roof = c.offset(x, height, z);
						set(s, roof, material(level, c.offset(x, 0, z)));
					}
				}
			}
		}
		if (s.placed.isEmpty()) {
			return false;
		}
		if (skill.equals("dome")) {
			BlockPos c0 = p.blockPosition();
			s.domeCenter = c0;
			s.domeRadius = size(cfg.domeRadius, AbilityManager.value(p, skill, "WIDTH"), cfg.domeSizeScale, cfg.domeMaxRadius);
			s.roofY = c0.getY() + size(cfg.domeHeight, AbilityManager.value(p, skill, "HEIGHT"), cfg.domeSizeScale, cfg.domeMaxHeight);
			seal(s); // gaps right away; again a moment later, when the blocks and the ground have settled
			s.sealAt = now + 10;
		}
		STRUCTURES.add(s);
		if (duration == Integer.MAX_VALUE) {
			AbilityManager.setActive(p, skill, Integer.MAX_VALUE);
		} else {
			AbilityManager.setActive(p, skill, duration - now);
		}
		return true;
	}

	/** A column of wall from the ground up, pushing enemies standing in it upwards. */
	private static void column(Structure s, ServerPlayer p, BlockPos foot, int height, double force) {
		ServerLevel level = s.level;
		BlockPos base = foot;
		// stand on the ground: go down through air / small blocks, up out of solid ground
		for (int i = 0; i < 4 && isSoft(level, base) && isSoft(level, base.below()); i++) {
			base = base.below();
		}
		for (int i = 0; i < 4 && !isSoft(level, base); i++) {
			base = base.above();
		}
		BlockState mat = material(level, base);
		for (int y = 0; y < height; y++) {
			set(s, base.above(y), mat);
		}
		for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, new AABB(base).expandTowards(0, height, 0))) {
			if (!DefenseAbilities.isAlly(p, e)) {
				e.setDeltaMovement(e.getDeltaMovement().add(0, force * 0.15, 0));
				e.hurtMarked = true;
			}
		}
		Vec3 c = Vec3.atBottomCenterOf(base);
		level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, mat), c.x, c.y + 0.2, c.z, Vfx.n(8), 0.4, 0.2, 0.4, 0.1);
	}

	/** Air, liquids and small blocks (slabs, carpets, grass, flowers, snow...) that the wall may take the place of. */
	private static boolean isSoft(Level level, BlockPos pos) {
		BlockState st = level.getBlockState(pos);
		return st.isAir() || st.canBeReplaced() || isSmall(level, pos, st);
	}

	/**
	 * A block that is much lower than a whole block (slab, carpet, snow layer, pressure plate...). Mud, soul sand, farmland and paths are a few
	 * pixels low but they are ground: they count as full blocks, so the wall stands on them (it used to sink into them).
	 */
	private static boolean isSmall(Level level, BlockPos pos, BlockState st) {
		net.minecraft.world.phys.shapes.VoxelShape shape = st.getCollisionShape(level, pos);
		return !shape.isEmpty() && shape.max(net.minecraft.core.Direction.Axis.Y) < 0.8;
	}

	/** A block with a footprint of a whole block and at least 0.8 high: usable as a wall block (mud, soul sand, farmland, paths, gravel...). */
	private static boolean wallable(Level level, BlockPos pos, BlockState st) {
		if (st.isAir() || st.canBeReplaced() || st.hasBlockEntity() || !st.getFluidState().isEmpty()) {
			return false;
		}
		net.minecraft.world.phys.shapes.VoxelShape shape = st.getCollisionShape(level, pos);
		if (shape.isEmpty()) {
			return false;
		}
		net.minecraft.world.phys.AABB b = shape.bounds();
		return b.minX <= 0.01 && b.minZ <= 0.01 && b.maxX >= 0.99 && b.maxZ >= 0.99 && b.minY <= 0.01 && b.maxY >= 0.8;
	}

	/** The block to build with: the ground below, or the fallback block when the ground can't be used. */
	private static BlockState fallbackBlock() {
		Block fallback = BuiltInRegistries.BLOCK.getValue(Identifier.tryParse(EsSettings.get().earthFallbackBlock));
		return fallback == null || fallback == Blocks.AIR ? Blocks.COBBLED_DEEPSLATE.defaultBlockState() : fallback.defaultBlockState();
	}

	private static BlockState material(Level level, BlockPos foot) {
		EsSettings cfg = EsSettings.get();
		if (cfg.earthCopyGround) {
			for (int i = 0; i <= 4; i++) {
				BlockPos below = foot.below(i);
				BlockState st = level.getBlockState(below);
				if (st.isAir() || st.canBeReplaced()) {
					continue;
				}
				if (wallable(level, below, st)) {
					return st.getBlock().defaultBlockState(); // any ground: gravel and sand too (if they fall, the gaps are filled again)
				}
				break;
			}
		}
		Block fallback = BuiltInRegistries.BLOCK.getValue(Identifier.tryParse(cfg.earthFallbackBlock));
		return fallback == null || fallback == Blocks.AIR ? Blocks.COBBLED_DEEPSLATE.defaultBlockState() : fallback.defaultBlockState();
	}

	private static void set(Structure s, BlockPos pos, BlockState mat) {
		ServerLevel level = s.level;
		BlockState st = level.getBlockState(pos);
		boolean soft = st.isAir() || st.canBeReplaced() || (EsSettings.get().earthReplaceSmall && isSmall(level, pos, st));
		if (!soft || st.hasBlockEntity() || owned(level, pos)) {
			return;
		}
		if (mat.getBlock() instanceof FallingBlock && FallingBlock.isFree(level.getBlockState(pos.below()))) {
			mat = fallbackBlock(); // nothing holds a gravel / sand block here (the dome's roof): a solid one instead
		}
		s.original.put(pos.immutable(), st);
		s.placed.put(pos.immutable(), mat);
		level.setBlock(pos, mat, FLAGS);
	}

	private static boolean owned(Level level, BlockPos pos) {
		for (Structure s : STRUCTURES) {
			if (s.level == level && s.placed.containsKey(pos)) {
				return true;
			}
		}
		for (Structure s : LEFTOVER) {
			if (s.level == level && s.placed.containsKey(pos)) {
				return true;
			}
		}
		return false;
	}

	/** Puts back what was there before (only where the wall block is still in place). */
	private static void dissolve(Structure s) {
		for (Iterator<Map.Entry<BlockPos, BlockState>> it = s.placed.entrySet().iterator(); it.hasNext();) {
			Map.Entry<BlockPos, BlockState> e = it.next();
			BlockPos pos = e.getKey();
			if (!ChunkTickets.ready(s.level, pos)) {
				continue; // far away and not loaded: kept to be put back as soon as the chunk is loaded
			}
			// same block counts (a grass block turns into dirt under the wall, doors/stairs change their state...)
			if (s.level.getBlockState(pos).is(e.getValue().getBlock())) {
				s.level.setBlock(pos, s.original.get(pos), FLAGS);
				if (s.level.getRandom().nextInt(3) == 0) {
					s.level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, e.getValue()),
							pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 4, 0.3, 0.3, 0.3, 0.05);
				}
			}
			it.remove();
		}
		if (!s.placed.isEmpty()) {
			LEFTOVER.add(s);
		}
	}

	/** Structures with blocks still in chunks that were not loaded when they went away. */
	private static final List<Structure> LEFTOVER = new ArrayList<>();

	/** Ability used again in toggle mode: the wall goes away. */
	public static void remove(ServerPlayer p, String skill) {
		Structure s = find(p.getUUID(), skill);
		if (s != null) {
			dissolve(s);
			STRUCTURES.remove(s);
		}
	}

	static void tick(int tick) {
		now = tick;
		if (!LEFTOVER.isEmpty() && tick % 20 == 0) {
			for (Structure s : List.copyOf(LEFTOVER)) {
				LEFTOVER.remove(s);
				dissolve(s); // goes back to LEFTOVER if some chunk is still not loaded
			}
		}
		if (tick % 5 == 0) {
			for (Structure s : STRUCTURES) {
				fill(s);
				if (s.domeCenter != null && s.sealStage < 3 && now >= s.sealAt) {
					seal(s);
					s.sealStage++;
					s.sealAt = now + 50;
				}
			}
		}
		for (Iterator<Structure> it = STRUCTURES.iterator(); it.hasNext();) {
			Structure s = it.next();
			if (s.until <= now) {
				dissolve(s);
				it.remove();
			}
		}
	}

	/** A cell the dome may take the place of (air, replaceable blocks, small blocks if the setting allows it). */
	private static boolean open(Level level, BlockPos pos) {
		BlockState st = level.getBlockState(pos);
		return st.isAir() || st.canBeReplaced() || (EsSettings.get().earthReplaceSmall && isSmall(level, pos, st));
	}

	/**
	 * Fills the gaps of a dome: from the inside it floods through every open cell (the dome is not always whole: ground that dips below the wall,
	 * a roof cell that was taken, a column that stopped short) and wherever the flood reaches the shell, that open shell cell is filled. Nothing
	 * is built where the flood does not reach, so ground and obstacles are left alone.
	 */
	private static void seal(Structure s) {
		if (s.domeCenter == null) {
			return;
		}
		ServerLevel level = s.level;
		BlockPos c = s.domeCenter;
		int r = s.domeRadius;
		int floorY = c.getY() - 12;
		java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
		java.util.HashSet<Long> seen = new java.util.HashSet<>();
		for (BlockPos seed : new BlockPos[] {c, c.above()}) {
			if (open(level, seed) && seen.add(seed.asLong())) {
				queue.add(seed);
			}
		}
		int plugged = 0;
		while (!queue.isEmpty() && seen.size() < 400_000 && plugged < 4000) {
			BlockPos p = queue.poll();
			for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
				BlockPos n = p.relative(dir);
				if (seen.contains(n.asLong()) || !ChunkTickets.ready(level, n) || !open(level, n)) {
					continue;
				}
				int dx = n.getX() - c.getX();
				int dz = n.getZ() - c.getZ();
				double d = Math.sqrt(dx * dx + dz * dz);
				if (d < r - 0.5 && n.getY() < s.roofY && n.getY() >= floorY) {
					seen.add(n.asLong());
					queue.add(n); // still inside
				} else if (n.getY() >= floorY && n.getY() <= s.roofY && d < r + 0.5) {
					seen.add(n.asLong());
					int before = s.placed.size();
					set(s, n, material(level, n)); // a gap of the shell: filled
					if (s.placed.size() > before) {
						plugged++;
					}
				}
			}
		}
	}

	/**
	 * Gaps are filled: a wall block that fell (gravel, sand...) or vanished goes back as a solid block, so the wall and the dome stay whole.
	 * Only where the chunk is loaded; blocks a player broke are not here any more (onBreak takes them out).
	 */
	private static void fill(Structure s) {
		BlockState solid = fallbackBlock();
		for (Map.Entry<BlockPos, BlockState> e : s.placed.entrySet()) {
			BlockPos pos = e.getKey();
			if (!ChunkTickets.ready(s.level, pos)) {
				continue;
			}
			BlockState now = s.level.getBlockState(pos);
			if (now.isAir() || now.canBeReplaced()) {
				s.level.setBlock(pos, solid, FLAGS);
				e.setValue(solid);
			}
		}
	}

	/** A wall block broken by a player: no drop, the original block comes back. False cancels the vanilla break. */
	public static boolean onBreak(Level level, BlockPos pos) {
		for (Structure s : STRUCTURES) {
			if (s.level == level && s.placed.containsKey(pos)) {
				BlockState original = s.original.remove(pos);
				s.placed.remove(pos);
				level.setBlock(pos, original == null ? Blocks.AIR.defaultBlockState() : original, Block.UPDATE_ALL);
				return false;
			}
		}
		return true;
	}

	/** Server stopping: put everything back so no wall stays in the world. */
	public static void restoreAll() {
		for (Structure s : STRUCTURES) {
			dissolve(s);
		}
		STRUCTURES.clear();
		LEFTOVER.clear();
	}

	/** Fixed size, or the skill's size times the multiplier, never above the limit (0 = no limit) and never below 1. */
	private static int size(int fixed, double auto, double scale, int max) {
		int v = fixed > 0 ? fixed : (int) Math.round(auto * Math.max(0.0, scale));
		if (max > 0) {
			v = Math.min(v, max);
		}
		return Math.max(1, v);
	}
}
