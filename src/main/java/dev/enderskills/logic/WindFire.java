package dev.enderskills.logic;

import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.data.EsSettings;
import dev.enderskills.dsl.SkillConfigs;

/**
 * The wind puts fire out: the abilities of the Wind trees (attack and mobility) blow out burning blocks and burning creatures where
 * they are aimed. Fire blocks (and lit campfires) are removed and creatures stop burning. Can be switched off in the settings.
 */
public final class WindFire {
	/** Aimed along the look: the line and what it reaches. */
	private static final Set<String> LINE = Set.of("slash", "push", "pull");
	/** Aimed at a spot: an area where the look ends. */
	private static final Set<String> SPOT = Set.of("crush", "updraft", "suffocate");
	/** Around the player: the wind of the movement itself. */
	private static final Set<String> SELF = Set.of("dash", "extra_jump", "fog", "smash", "hasten", "speed_boost");

	private WindFire() {
	}

	public static boolean isWind(String skill) {
		return LINE.contains(skill) || SPOT.contains(skill) || SELF.contains(skill);
	}

	/** Called when a wind ability was used. */
	public static void douse(ServerPlayer p, String skill) {
		if (!EsSettings.get().windPutsOutFire || !isWind(skill) || !(p.level() instanceof ServerLevel level)) {
			return;
		}
		Vec3 eye = p.getEyePosition();
		Vec3 look = p.getViewVector(1.0F);
		int out = 0;
		if (SELF.contains(skill)) {
			double r = skill.equals("fog") ? Math.max(2.0, EsSettings.get().fogRadius) : skill.equals("smash") ? 4.0 : 2.5;
			out += area(level, p, p.position().add(0, 0.9, 0), Math.min(r, 8.0));
			if (p.isOnFire()) { // the wind of your own movement puts you out too
				p.clearFire();
				out++;
			}
		} else {
			double range = Math.max(4.0, Math.min(64.0, AbilityManager.value(p, skill, "RANGE")));
			BlockHitResult hit = level.clip(new ClipContext(eye, eye.add(look.scale(range)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
			Vec3 end = hit.getType() == HitResult.Type.MISS ? eye.add(look.scale(range)) : hit.getLocation();
			double size = SkillConfigs.get(skill).map.containsKey("SIZE") ? Math.max(1.0, AbilityManager.value(p, skill, "SIZE") / 2.0) : 1.5;
			double r = Math.max(1.5, Math.min(6.0, size));
			if (skill.equals("updraft")) {
				// the rising air carries the fire away: everything burning in the column above the spot goes out
				for (double dy = 0; dy <= 20; dy += 2) {
					out += area(level, p, end.add(0, dy, 0), Math.min(r, 4.5));
				}
			} else if (SPOT.contains(skill)) {
				out += area(level, p, end, r);
			} else {
				// along the line: every spot of it, a little wide
				double len = eye.distanceTo(end);
				for (double d = 1.0; d <= len; d += 1.5) {
					out += area(level, p, eye.add(look.scale(d)), Math.min(r, 2.5));
				}
			}
		}
		if (out > 0) {
			level.playSound(null, p.blockPosition(), SoundEvents.FIRE_EXTINGUISH, SoundSource.PLAYERS, 0.7F, 1.2F);
		}
	}

	/** Puts out the fire blocks and the burning creatures within r of a spot. Returns how many things were put out. */
	private static int area(ServerLevel level, ServerPlayer p, Vec3 c, double r) {
		int count = 0;
		int ri = (int) Math.ceil(r);
		BlockPos mid = BlockPos.containing(c);
		for (int dx = -ri; dx <= ri; dx++) {
			for (int dy = -ri; dy <= ri; dy++) {
				for (int dz = -ri; dz <= ri; dz++) {
					if (dx * dx + dy * dy + dz * dz > r * r) {
						continue;
					}
					BlockPos pos = mid.offset(dx, dy, dz);
					if (!level.hasChunkAt(pos)) {
						continue;
					}
					BlockState st = level.getBlockState(pos);
					if (st.is(BlockTags.FIRE) || st.is(dev.enderskills.registry.ModContent.FLAME) || st.is(dev.enderskills.registry.ModContent.BLACK_FIRE)) {
						if (level.mayInteract(p, pos)) {
							level.removeBlock(pos, false);
							level.sendParticles(ParticleTypes.CLOUD, pos.getX() + 0.5, pos.getY() + 0.4, pos.getZ() + 0.5, 3, 0.2, 0.2, 0.2, 0.02);
							count++;
						}
					} else if (st.getBlock() instanceof CampfireBlock && st.getValue(CampfireBlock.LIT) && level.mayInteract(p, pos)) {
						level.setBlock(pos, st.setValue(CampfireBlock.LIT, false), 3);
						level.sendParticles(ParticleTypes.LARGE_SMOKE, pos.getX() + 0.5, pos.getY() + 0.8, pos.getZ() + 0.5, 4, 0.2, 0.1, 0.2, 0.02);
						count++;
					}
				}
			}
		}
		for (Entity e : level.getEntities((Entity) null, new AABB(c, c).inflate(r), x -> x.isOnFire() && x.position().add(0, x.getBbHeight() / 2, 0).distanceToSqr(c) <= (r + 1) * (r + 1))) {
			e.clearFire();
			level.sendParticles(ParticleTypes.CLOUD, e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ(), 6, 0.3, 0.4, 0.3, 0.03);
			count++;
		}
		return count;
	}
}
