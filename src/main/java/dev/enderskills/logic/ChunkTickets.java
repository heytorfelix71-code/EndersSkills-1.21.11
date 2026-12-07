package dev.enderskills.logic;

import dev.enderskills.EnderSkills;
import dev.enderskills.data.EsSettings;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.TicketStorage;

/**
 * Chunk tickets that must never pile up in the save.
 * <ul>
 * <li>{@link #PRELOAD}: what Ender used vanilla PORTAL for (15 s, loads, runs, keeps the dimension awake), but NOT written to the
 * world file. Vanilla PORTAL has the "persist" flag, so tickets alive when the world closed came back, and loaded far places again,
 * at the next start.</li>
 * <li>{@link #sweep}: Voxy World Gen V2 (2.2.x) puts a permanent FORCED ticket of radius 0 on every chunk it is generating and takes
 * it away when that chunk is done; on shutdown it drops its queue of removals, so every chunk being generated at that moment stays
 * force-loaded in the save forever (seen: 41 of them in a one-day-old world). More far travel = more generation in flight = more of
 * them, and every start loads them all again. Vanilla /forceload uses another level ({@link ChunkMap#FORCED_TICKET_LEVEL}), so it is
 * never touched.</li>
 * </ul>
 */
public final class ChunkTickets {
	private ChunkTickets() {}

	public static final TicketType PRELOAD = Registry.register(BuiltInRegistries.TICKET_TYPE, EnderSkills.id("portal_preload"),
			new TicketType(300L, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION | TicketType.FLAG_KEEP_DIMENSION_ACTIVE));

	/** Level of a FORCED ticket of radius 0 (what Voxy World Gen adds); /forceload uses {@link ChunkMap#FORCED_TICKET_LEVEL}. */
	private static final int RADIUS_0_LEVEL = 33;

	public static void init() {}

	/**
	 * Whether a chunk is really there: loaded AND finished. On the server, Level.hasChunk/hasChunkAt only say the chunk has been asked
	 * for (its ticket level), not that it is done: right after a ticket is added they say yes while the chunk is still being generated,
	 * and reading a block there (or putting someone there) then makes the server wait for the generation. Seen: a portal to the End
	 * put the player there one tick after asking for the chunk, and the server stood still 15 s while the End's terrain was made.
	 */
	public static boolean ready(net.minecraft.world.level.Level level, int cx, int cz) {
		return level instanceof ServerLevel s ? s.getChunkSource().getChunkNow(cx, cz) != null : level.hasChunk(cx, cz);
	}

	/** {@link #ready(net.minecraft.world.level.Level, int, int)} for the chunk holding pos. */
	public static boolean ready(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
		return ready(level, pos.getX() >> 4, pos.getZ() >> 4);
	}

	/** On start (cleans what earlier sessions left) and on stop (before the final save writes them). */
	public static void sweep(MinecraftServer server, String when) {
		if (!EsSettings.get().cleanStuckChunks || !FabricLoader.getInstance().isModLoaded("voxyworldgenv2")) return;
		int total = 0;
		for (ServerLevel level : server.getAllLevels()) {
			TicketStorage storage = level.getDataStorage().get(TicketStorage.TYPE);
			if (storage == null || !storage.hasTickets()) continue;
			LongArrayList stuck = new LongArrayList();
			// only a walk over the tickets: nothing is removed here (the predicate always says no)
			storage.removeTicketIf((ticket, pos) -> {
				if (ticket.getType() == TicketType.FORCED && ticket.getTicketLevel() == RADIUS_0_LEVEL
						&& RADIUS_0_LEVEL != ChunkMap.FORCED_TICKET_LEVEL) stuck.add(pos);
				return false;
			}, null);
			for (int i = 0; i < stuck.size(); i++)
				level.getChunkSource().removeTicketWithRadius(TicketType.FORCED, new ChunkPos(stuck.getLong(i)), 0);
			total += stuck.size();
		}
		if (total > 0) EnderSkills.LOGGER.info("{}: freed {} chunk(s) left force-loaded by Voxy World Gen generation", when, total);
	}
}
