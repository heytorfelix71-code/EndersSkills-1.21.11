package dev.enderskills.logic;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;

import dev.enderskills.data.EsSettings;

/**
 * Hitting and mining through a portal. The client only says "my attack button is down on portal #view"; everything else is worked out
 * here from the player's own eyes and look: where the look meets the portal's oval, the same look carried out of the far portal (turned
 * the way going through turns you), and what it meets there within the player's normal reach (counted from the eyes, through the portal).
 * Mobs are hit like a normal hit; blocks crack and break at the normal speed for the tool in hand, with drops, events, spawn protection
 * and adventure mode respected. Nothing of this side may stand between the eyes and the portal.
 */
public final class PortalReach {
	private static final class Mining {
		final ServerLevel level;
		final BlockPos pos;
		float progress;
		int stage = -1;
		int lastTick;

		Mining(ServerLevel level, BlockPos pos) {
			this.level = level;
			this.pos = pos;
		}
	}

	private static final Map<UUID, Mining> MINING = new HashMap<>();
	private static final Map<UUID, Integer> LAST = new HashMap<>();

	private PortalReach() {
	}

	public static void reach(ServerPlayer p, int view, boolean start) {
		if (!EsSettings.get().portalActThrough || p.isSpectator() || !p.isAlive()) {
			return;
		}
		int now = p.level().getServer().getTickCount();
		Integer last = LAST.put(p.getUUID(), now);
		if (!start && last != null && last == now) {
			return; // at most one mining step per tick, whatever the client sends
		}
		Zones.Zone z = Zones.byView(view);
		if (z == null || z.exit() == null || z.radius() <= 0 || z.level() != p.level()) {
			stop(p);
			return;
		}
		Vec3 eye = p.getEyePosition();
		Vec3 dir = p.getViewVector(1F);
		double reachBlocks = p.blockInteractionRange();
		double reachMobs = p.entityInteractionRange();
		double max = Math.max(reachBlocks, reachMobs);
		double t = Zones.ovalHit(z.center(), z.normal(), z.horizontal(), z.radius(), eye, dir);
		if (t < 0 || t > max) {
			stop(p);
			return;
		}
		Vec3 hit = eye.add(dir.scale(t));
		BlockHitResult near = p.level().clip(new ClipContext(eye, hit, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, p));
		if (near.getType() != HitResult.Type.MISS) {
			stop(p); // something of this side is in the way
			return;
		}
		ServerLevel far = z.exitLevel() != null ? z.exitLevel() : z.level();
		Zones.Zone other = Zones.zoneAt(far, z.exit());
		Vec3 off = hit.subtract(Zones.ovalMiddle(z.center(), z.normal(), z.horizontal(), z.radius()));
		Vec3 farMid;
		Vec3 farDir = dir;
		if (other != null && !z.horizontal() && !other.horizontal()) {
			float turned = Zones.turnThrough(z, other, p);
			off = Zones.turn(off, turned);
			farDir = Zones.turn(dir, turned);
			farMid = Zones.ovalMiddle(other.center(), other.normal(), false, other.radius());
		} else if (other != null) {
			farMid = Zones.ovalMiddle(other.center(), other.normal(), other.horizontal(), other.radius());
		} else {
			farMid = z.exit().add(0, 1.0, 0);
		}
		Vec3 from = farMid.add(off).add(farDir.scale(0.05));
		double left = max - t;
		Vec3 to = from.add(farDir.scale(left));
		BlockHitResult block = far.clip(new ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, p));
		double blockD = block.getType() == HitResult.Type.MISS ? Double.MAX_VALUE : from.distanceTo(block.getLocation());
		Entity target = null;
		double targetD = Math.min(left, blockD);
		for (Entity e : far.getEntities(p, new AABB(from, to).inflate(1.0), x -> x.isAlive() && x.isPickable() && !x.isSpectator())) {
			Optional<Vec3> o = e.getBoundingBox().inflate(e.getPickRadius()).clip(from, to);
			if (o.isPresent()) {
				double d = from.distanceTo(o.get());
				if (d < targetD) {
					targetD = d;
					target = e;
				}
			}
		}
		if (target != null) {
			stop(p);
			if (start && t + targetD <= reachMobs) {
				hitThrough(p, far, target, farDir);
			}
			return;
		}
		if (blockD != Double.MAX_VALUE && t + blockD <= reachBlocks) {
			mine(p, far, block.getBlockPos(), start, now);
			return;
		}
		stop(p);
	}

	private static void hitThrough(ServerPlayer p, ServerLevel far, Entity target, Vec3 dir) {
		p.swing(InteractionHand.MAIN_HAND, true);
		if (far == p.level()) {
			p.attack(target); // the same world: the vanilla hit, sweeps and all
			return;
		}
		// another dimension: a plain hit (no sweep, which would look around in the player's own world)
		float strength = p.getAttackStrengthScale(0.5F);
		ItemStack weapon = p.getWeaponItem();
		DamageSource src = p.damageSources().playerAttack(p);
		float damage = (float) p.getAttributeValue(Attributes.ATTACK_DAMAGE);
		damage = EnchantmentHelper.modifyDamage(far, weapon, target, src, damage);
		damage *= 0.2F + strength * strength * 0.8F;
		p.resetAttackStrengthTicker();
		if (damage <= 0 || !target.hurtServer(far, src, damage)) {
			return;
		}
		if (target instanceof LivingEntity living) {
			living.knockback(0.4 * strength, -dir.x, -dir.z);
			ItemStack held = p.getMainHandItem();
			if (!held.isEmpty() && held.hurtEnemy(living, p)) {
				held.postHurtEnemy(living, p);
			}
		}
		EnchantmentHelper.doPostAttackEffects(far, target, src);
		p.setLastHurtMob(target);
	}

	private static void mine(ServerPlayer p, ServerLevel far, BlockPos pos, boolean start, int now) {
		UUID id = p.getUUID();
		Mining m = MINING.get(id);
		if (m == null || m.level != far || !m.pos.equals(pos)) {
			stop(p);
			m = new Mining(far, pos.immutable());
			MINING.put(id, m);
		}
		m.lastTick = now;
		BlockState state = far.getBlockState(pos);
		if (state.isAir() || p.blockActionRestricted(far, pos, p.gameMode()) || !far.mayInteract(p, pos)
				|| !p.getMainHandItem().canDestroyBlock(state, far, pos, p)) {
			stop(p);
			return;
		}
		if (start) {
			p.swing(InteractionHand.MAIN_HAND, true);
		}
		if (p.isCreative()) {
			if (start) {
				breakBlock(p, far, pos);
			}
			stop(p);
			return;
		}
		float step = state.getDestroyProgress(p, far, pos);
		if (step <= 0F) {
			return; // unbreakable (bedrock and the like)
		}
		m.progress += step;
		if (m.progress >= 1F) {
			stop(p);
			breakBlock(p, far, pos);
			return;
		}
		int stage = (int) (m.progress * 10F);
		if (stage != m.stage) {
			m.stage = stage;
			far.destroyBlockProgress(p.getId(), pos, stage);
		}
	}

	private static void breakBlock(ServerPlayer p, ServerLevel far, BlockPos pos) {
		if (far == p.level()) {
			p.gameMode.destroyBlock(pos); // the same world: the vanilla way, everything included
			return;
		}
		BlockState state = far.getBlockState(pos);
		BlockEntity be = far.getBlockEntity(pos);
		if (!PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(far, p, pos, state, be)) {
			return;
		}
		ItemStack tool = p.getMainHandItem();
		ItemStack used = tool.copy();
		BlockState removed = state.getBlock().playerWillDestroy(far, pos, state, p);
		boolean gone = far.removeBlock(pos, false);
		if (gone) {
			removed.getBlock().destroy(far, pos, removed);
		}
		if (!p.isCreative()) {
			tool.mineBlock(far, removed, pos, p);
			if (gone && p.hasCorrectToolForDrops(removed)) {
				removed.getBlock().playerDestroy(far, p, pos, removed, be, used);
			}
		}
		if (gone) {
			PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(far, p, pos, state, be);
		}
	}

	private static void stop(ServerPlayer p) {
		Mining m = MINING.remove(p.getUUID());
		if (m != null && m.stage >= 0) {
			m.level.destroyBlockProgress(p.getId(), m.pos, -1);
		}
	}

	/** Mining that is no longer held (the button let go, the player looked away) stops and its cracks go. */
	static void tick(MinecraftServer server) {
		if (MINING.isEmpty()) {
			return;
		}
		int now = server.getTickCount();
		for (Iterator<Map.Entry<UUID, Mining>> it = MINING.entrySet().iterator(); it.hasNext();) {
			Map.Entry<UUID, Mining> e = it.next();
			Mining m = e.getValue();
			if (now - m.lastTick > 3) {
				ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
				if (m.stage >= 0) {
					m.level.destroyBlockProgress(p != null ? p.getId() : 0, m.pos, -1);
				}
				it.remove();
			}
		}
	}

	public static void forget(ServerPlayer p) {
		stop(p);
		LAST.remove(p.getUUID());
	}

	public static void clear() {
		MINING.clear();
		LAST.clear();
	}
}
