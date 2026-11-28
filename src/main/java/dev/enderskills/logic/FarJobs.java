package dev.enderskills.logic;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.EnderSkills;

/**
 * Long teleports without freezing the game: what is already loaded is read right away; otherwise the height of the terrain along the
 * aim is asked to the world generator OFF the server thread, only the one arrival chunk is loaded in the background, and the player
 * lands when it is ready. One far teleport per player at a time.
 */
public final class FarJobs {
	private static final class Job {
		final ServerLevel level;
		final Vec3 end;
		final boolean groundOnly;
		int waited;

		Job(ServerLevel level, Vec3 end, boolean groundOnly) {
			this.level = level;
			this.end = end;
			this.groundOnly = groundOnly;
		}
	}

	private static final Map<UUID, Job> JOBS = new HashMap<>();
	private static final Set<UUID> PENDING = ConcurrentHashMap.newKeySet();

	public static final int FAILED = 0, NOW = 1, ASYNC = 2;

	private FarJobs() {
	}

	/** NOW: the player already moved (caller charges); ASYNC: on its way (charged on arrival); FAILED: nowhere to land. */
	public static int begin(ServerLevel level, ServerPlayer p, Vec3 eye, Vec3 dir, double dist, boolean groundOnly) {
		UUID id = p.getUUID();
		if (JOBS.containsKey(id) || PENDING.contains(id)) {
			return FAILED; // the last one is still on its way
		}
		FarTeleport.Plan plan = FarTeleport.plan(level, p, eye, dir, dist, groundOnly);
		if (plan.spot() != null) {
			return AbilityManager.arrive(level, p, plan.spot()) ? NOW : FAILED;
		}
		if (plan.failed()) {
			return FAILED;
		}
		PENDING.add(id);
		p.displayClientMessage(Component.translatable("enderskills.teleport.loading"), true);
		double from = plan.frontier();
		MinecraftServer server = level.getServer();
		CompletableFuture.supplyAsync(() -> FarTeleport.marchTerrain(level, eye, dir, from, dist), Util.backgroundExecutor())
				.whenComplete((meet, error) -> server.execute(() -> {
					PENDING.remove(id);
					ServerPlayer now = server.getPlayerList().getPlayer(id);
					if (now == null || !now.isAlive() || now.level() != level) {
						return;
					}
					double m = error != null || meet == null || meet < 0 ? dist : meet;
					Vec3 end = eye.add(dir.scale(m));
					if (!level.getWorldBorder().isWithinBounds(BlockPos.containing(end.x, 0, end.z))) {
						now.displayClientMessage(Component.translatable("enderskills.teleport.no_target"), true);
						return;
					}
					level.getChunkSource().addTicketAndLoadWithRadius(TicketType.PORTAL, new ChunkPos(BlockPos.containing(end)), 0);
					JOBS.put(id, new Job(level, end, groundOnly));
				}));
		return ASYNC;
	}

	public static void tick(MinecraftServer server) {
		if (JOBS.isEmpty()) {
			return;
		}
		for (Iterator<Map.Entry<UUID, Job>> it = JOBS.entrySet().iterator(); it.hasNext();) {
			Map.Entry<UUID, Job> e = it.next();
			Job job = e.getValue();
			ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
			if (p == null || !p.isAlive() || p.level() != job.level) {
				it.remove();
				continue;
			}
			job.waited++;
			BlockPos bp = BlockPos.containing(job.end);
			if (job.level.getChunkSource().getChunkNow(bp.getX() >> 4, bp.getZ() >> 4) != null) {
				it.remove();
				Vec3 spot = FarTeleport.landIn(job.level, p, job.end.x, job.end.y, job.end.z, job.groundOnly);
				if (spot == null || !AbilityManager.arrive(job.level, p, spot)) {
					p.displayClientMessage(Component.translatable("enderskills.teleport.no_target"), true);
				}
			} else if (job.waited > 20 * 30) {
				it.remove();
				p.displayClientMessage(Component.translatable("enderskills.teleport.no_target"), true);
			}
		}
	}

	public static void clear() {
		JOBS.clear();
		PENDING.clear();
		
	}
}
