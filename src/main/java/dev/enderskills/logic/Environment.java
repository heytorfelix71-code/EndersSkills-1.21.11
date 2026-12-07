package dev.enderskills.logic;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.data.EsSettings;

/** What abilities do to the world: black fire and blood that go away by themselves, and holes blown into the ground. */
public final class Environment {
	private Environment() {
	}

	/** Puts a temporary block (black fire, blood) on the ground at or just below a spot; gone after the given ticks. */
	public static void place(ServerLevel level, BlockPos at, Block block, int ticks) {
		if (!EsSettings.get().modifyEnvironment) {
			return;
		}
		for (int dy = 1; dy >= -3; dy--) {
			BlockPos pos = at.above(dy);
			BlockState here = level.getBlockState(pos);
			BlockPos below = pos.below();
			if ((here.isAir() || (here.canBeReplaced() && here.getFluidState().isEmpty() && !here.is(block)))
					&& level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) {
				level.setBlockAndUpdate(pos, block.defaultBlockState());
				level.scheduleTick(pos, block, Math.max(20, ticks) + level.getRandom().nextInt(20));
				return;
			}
		}
	}

	public static void place(ServerLevel level, BlockPos at, Block block) {
		place(level, at, block, 20 * Math.max(1, EsSettings.get().environmentSeconds));
	}

	/** A few temporary blocks scattered in a circle. */
	public static void spread(ServerLevel level, Vec3 center, double radius, Block block, int count, int ticks) {
		if (!EsSettings.get().modifyEnvironment) {
			return;
		}
		for (int i = 0; i < count; i++) {
			double a = level.getRandom().nextDouble() * Math.PI * 2;
			double d = Math.sqrt(level.getRandom().nextDouble()) * radius;
			place(level, BlockPos.containing(center.x + Math.cos(a) * d, center.y + 0.2, center.z + Math.sin(a) * d), block, ticks);
		}
	}

	/** Covers every column of a circle (on the ground at each one, so it follows hills and steps). */
	public static void fill(ServerLevel level, Vec3 center, double radius, Block block, int ticks) {
		if (!EsSettings.get().modifyEnvironment) {
			return;
		}
		int r = (int) Math.ceil(Math.min(12, radius));
		for (int x = -r; x <= r; x++) {
			for (int z = -r; z <= r; z++) {
				if (x * x + z * z <= radius * radius) {
					place(level, BlockPos.containing(center.x + x, center.y + 0.2, center.z + z), block, ticks);
				}
			}
		}
	}

	/**
	 * Like fill, but shaped like a real spill: the edge wobbles (a few lobes that reach out and a few bays), the rim is ragged and some drops
	 * lie around it, instead of a perfect disc of squares.
	 */
	public static void spill(ServerLevel level, Vec3 center, double radius, Block block, int ticks) {
		if (!EsSettings.get().modifyEnvironment) {
			return;
		}
		double base = Math.min(12, radius);
		int r = (int) Math.ceil(base * 1.35) + 1;
		java.util.Random rnd = new java.util.Random(Double.doubleToLongBits(center.x * 31 + center.z) ^ level.getGameTime());
		double p1 = rnd.nextDouble() * 6.28, p2 = rnd.nextDouble() * 6.28, p3 = rnd.nextDouble() * 6.28;
		for (int x = -r; x <= r; x++) {
			for (int z = -r; z <= r; z++) {
				double d = Math.sqrt(x * x + z * z);
				double a = Math.atan2(z, x);
				double edge = base * (0.82 + 0.17 * Math.sin(a * 2 + p1) + 0.12 * Math.sin(a * 3 + p2) + 0.07 * Math.sin(a * 5 + p3));
				boolean in = d <= edge * 0.78 || (d <= edge && rnd.nextDouble() < 0.7) || (d <= edge + 1.6 && d > edge && rnd.nextDouble() < 0.07);
				if (in) {
					place(level, BlockPos.containing(center.x + x, center.y + 0.2, center.z + z), block, ticks);
				}
			}
		}
	}

	/** A ball being broken, nearest blocks first, a few hundred a tick. */
	private static final class Blast {
		final ServerLevel level;
		final BlockPos center;
		final int[] offsets; // packed dx, dy, dz (10 bits each, +512), nearest first
		int cursor;
		int drops;
		int crumbs;

		Blast(ServerLevel level, BlockPos center, int[] offsets) {
			this.level = level;
			this.center = center;
			this.offsets = offsets;
		}
	}

	private static final java.util.List<Blast> BLASTS = new java.util.ArrayList<>();
	/** A whole ball only drops this many items (thousands of items on the ground were a big part of the lag). */
	private static final int MAX_DROPS = 16;
	/** And only this many blocks show their breaking (each one is a message to every player around). */
	private static final int MAX_CRUMBS = 40;

	/**
	 * Breaks the blocks in a ball (Black Hole, Explode, Fireball) when "destroy the environment" is on. Hard blocks stay. It no longer happens
	 * in one tick (tens of thousands of block breaks at once froze the game): the ball is broken from the middle outwards, a few hundred blocks
	 * a tick and never more than a few milliseconds, with plain block changes (no chain of neighbor updates), a few drops and a few crumbs.
	 */
	public static void blast(ServerLevel level, Vec3 center, double radius) {
		if (!EsSettings.get().destroyEnvironment) {
			return;
		}
		double r = Math.max(1.0, Math.min(20.0, radius));
		int ri = (int) Math.ceil(r);
		int side = 2 * ri + 1;
		long[] order = new long[side * side * side];
		int n = 0;
		for (int x = -ri; x <= ri; x++) {
			for (int y = -ri; y <= ri; y++) {
				for (int z = -ri; z <= ri; z++) {
					double d = Math.sqrt(x * x + y * y + z * z);
					if (d > r - level.getRandom().nextDouble() * 0.8) {
						continue;
					}
					int packed = (x + 512) << 20 | (y + 512) << 10 | (z + 512);
					order[n++] = (long) (d * 1024) << 32 | packed;
				}
			}
		}
		java.util.Arrays.sort(order, 0, n);
		int[] offsets = new int[n];
		for (int i = 0; i < n; i++) {
			offsets[i] = (int) order[i];
		}
		BLASTS.add(new Blast(level, BlockPos.containing(center), offsets));
	}

	/** Called every server tick (by the abilities' tick). */
	static void tick() {
		if (BLASTS.isEmpty()) {
			return;
		}
		long stop = System.nanoTime() + 3_000_000L;
		int perTick = Math.max(50, EsSettings.get().blackHoleBlocksPerTick);
		BlockState air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
		int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (java.util.Iterator<Blast> it = BLASTS.iterator(); it.hasNext();) {
			Blast b = it.next();
			int done = 0;
			while (b.cursor < b.offsets.length && done < perTick && System.nanoTime() < stop) {
				int o = b.offsets[b.cursor++];
				pos.set(b.center.getX() + ((o >> 20 & 1023) - 512), b.center.getY() + ((o >> 10 & 1023) - 512), b.center.getZ() + ((o & 1023) - 512));
				if (!ChunkTickets.ready(b.level, pos.getX() >> 4, pos.getZ() >> 4)) {
					continue;
				}
				BlockState state = b.level.getBlockState(pos);
				if (state.isAir() || state.getDestroySpeed(b.level, pos) < 0 || state.getBlock().getExplosionResistance() > 600.0F
						|| !state.getFluidState().isEmpty()) {
					continue;
				}
				if (b.crumbs < MAX_CRUMBS && b.level.getRandom().nextInt(8) == 0) {
					b.crumbs++;
					b.level.levelEvent(2001, pos, Block.getId(state));
				}
				if (b.drops < MAX_DROPS && !state.hasBlockEntity() && b.level.getRandom().nextInt(4) == 0) {
					b.drops++;
					Block.dropResources(state, b.level, pos.immutable());
				}
				if (state.hasBlockEntity()) {
					b.level.destroyBlock(pos, true); // a chest and the like: its contents must not vanish
				} else {
					b.level.setBlock(pos, air, flags);
				}
				done++;
			}
			if (b.cursor >= b.offsets.length) {
				it.remove();
			}
		}
	}

	/** Server stopping: nothing may keep a level of the old world. */
	public static void clear() {
		BLASTS.clear();
	}
}
