package dev.enderskills.block;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Something an ability leaves on the ground for a while (black fire, blood); it goes away by itself. */
public class TempBlock extends Block {
	public static final MapCodec<TempBlock> CODEC = simpleCodec(p -> new TempBlock(p, 0));
	private static final VoxelShape FLAT = Block.box(0, 0, 0, 16, 1, 16);
	private static final VoxelShape FIRE = Block.box(0, 0, 0, 16, 1, 16);
	/** 0 = flat (blood), 1 = black fire, 2 = flame (the fire of the Fire abilities). */
	private final int kind;
	private final boolean fire;

	public TempBlock(Properties properties, int kind) {
		super(properties);
		this.kind = kind;
		this.fire = kind != 0;
	}

	@Override
	protected MapCodec<? extends Block> codec() {
		return CODEC;
	}

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return fire ? FIRE : FLAT;
	}

	@Override
	protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
		return level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), net.minecraft.core.Direction.UP);
	}

	@Override
	protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
		level.removeBlock(pos, false);
	}

	@Override
	protected void entityInside(BlockState state, Level level, BlockPos pos, Entity entity, InsideBlockEffectApplier applier, boolean intersects) {
		// players are never hurt by it (like the abilities themselves, which never damage players): it was burning its own caster
		if (fire && level instanceof ServerLevel server && entity instanceof LivingEntity living && !(living instanceof net.minecraft.world.entity.player.Player) && living.tickCount % 10 == 0) {
			living.hurtServer(server, server.damageSources().inFire(), 1.0F);
			if (kind == 2) {
				living.igniteForSeconds(3.0F);
			} else {
				living.addEffect(new net.minecraft.world.effect.MobEffectInstance(dev.enderskills.registry.ModEffects.BLACK_FLAME, 40, 0));
			}
		}
	}
}
