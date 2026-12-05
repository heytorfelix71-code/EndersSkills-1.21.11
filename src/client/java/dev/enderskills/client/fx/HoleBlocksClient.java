package dev.enderskills.client.fx;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.network.EsNetwork;

/**
 * The blocks a Black Hole tears out, flying into it: falling blocks that live only on this client (the server already removed the real
 * block), steered into the hole and gone when they reach it. Nothing is sent back and forth while they fly, and there are never many.
 */
public final class HoleBlocksClient {
	private static final int MAX = 160;
	private static final List<Flying> FLYING = new ArrayList<>();
	private static int nextId = -1_000_000;

	private record Flying(FallingBlockEntity block, Vec3 to, float speed, int[] age) {
	}

	private HoleBlocksClient() {
	}

	public static void receive(EsNetwork.HoleBlocks p) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		Vec3 to = new Vec3(p.x(), p.y(), p.z());
		List<Integer> d = p.data();
		for (int i = 0; i + 3 < d.size() && FLYING.size() < MAX; i += 4) {
			BlockState state = Block.stateById(d.get(i + 3));
			if (state.isAir()) {
				continue;
			}
			FallingBlockEntity fb = new FallingBlockEntity(EntityType.FALLING_BLOCK, level);
			((dev.enderskills.mixin.FallingBlockEntityAccessor) fb).enderskills$setBlockState(state);
			fb.setId(nextId--);
			if (nextId < -2_000_000_000) {
				nextId = -1_000_000;
			}
			fb.setPos(d.get(i) + 0.5, d.get(i + 1), d.get(i + 2) + 0.5);
			fb.setOldPosAndRot();
			fb.setNoGravity(true);
			fb.noPhysics = true;
			level.addEntity(fb);
			FLYING.add(new Flying(fb, to, p.speed(), new int[] {0}));
		}
	}

	public static void tick(Minecraft mc) {
		if (FLYING.isEmpty()) {
			return;
		}
		for (Iterator<Flying> it = FLYING.iterator(); it.hasNext();) {
			Flying f = it.next();
			FallingBlockEntity fb = f.block();
			Vec3 d = f.to().subtract(fb.position());
			double dist = d.length();
			if (!fb.isAlive() || fb.level() != mc.level || dist < 1.3 || ++f.age()[0] > 100) {
				fb.discard(); // swallowed by the hole
				it.remove();
				continue;
			}
			fb.setDeltaMovement(d.scale(1.0 / dist).scale(Math.min(1.6, (0.3 + dist * 0.03) * f.speed())));
		}
	}

	public static void reset() {
		FLYING.clear();
	}
}
