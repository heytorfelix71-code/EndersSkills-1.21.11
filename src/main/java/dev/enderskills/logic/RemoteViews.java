package dev.enderskills.logic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import dev.enderskills.EnderSkills;
import dev.enderskills.data.EsSettings;
import dev.enderskills.network.RemotePayloads;

/**
 * Remote worlds (experimental, off by default), server side. A player standing near a portal that leads to another dimension gets the
 * chunks around its far end, nearest first, a few per tick (so neither the server nor the connection ever stalls). The far end is kept
 * loaded with a portal ticket that is refreshed while someone is near and expires on its own afterwards (nothing to clean up, nothing
 * that can leak). Only chunks that are already fully loaded are sent; the rest are tried again next tick. The client cannot ask for
 * anything: what is sent depends only on where the player stands and the portals that are open.
 * The same idea as Immersive Portals' remote chunk loading (qouteall, Apache-2.0); written for 1.21.11.
 */
public final class RemoteViews {
	/** A custom payload may carry at most 1 MiB: a chunk bigger than this (full of block entities) is skipped, never sent. */
	private static final int MAX_BYTES = 900_000;
	/** How close to a portal a player must be for its far end to be sent. */
	private static final double NEAR = 48.0;

	private static final class View {
		final ResourceKey<Level> dim;
		final ChunkPos center;
		final int radius;
		final LongOpenHashSet sent = new LongOpenHashSet();
		boolean logged;

		View(ResourceKey<Level> dim, ChunkPos center, int radius) {
			this.dim = dim;
			this.center = center;
			this.radius = radius;
		}

		boolean same(ResourceKey<Level> d, ChunkPos c, int r) {
			return dim == d && center.equals(c) && radius == r;
		}
	}

	private static final Map<UUID, View> VIEWS = new HashMap<>();
	/**
	 * Keeps the place around a far portal loaded (blocks and light, so it can be sent) without running it: no mobs, no growing, no
	 * redstone there, so a player standing near a portal costs the server almost nothing. Expires 15 s after the last refresh.
	 */
	public static final TicketType VIEW_TICKET = net.minecraft.core.Registry.register(net.minecraft.core.registries.BuiltInRegistries.TICKET_TYPE,
			EnderSkills.id("remote_view"), new TicketType(300L, TicketType.FLAG_LOADING));
	/** A view already open is kept while the player is within this distance of its portal (no opening and closing at the edge). */
	private static final double KEEP = NEAR + 24.0;

	/** Registers the ticket type (must happen while the game starts). */
	public static void init() {
	}
	/** Chunk offsets around the center, nearest first. */
	private static int[][] order = new int[0][];
	private static int orderRadius = -1;

	private RemoteViews() {
	}

	static void tick(MinecraftServer server, int now) {
		EsSettings cfg = EsSettings.get();
		if (!cfg.remoteWorlds) {
			if (!VIEWS.isEmpty()) {
				for (ServerPlayer p : server.getPlayerList().getPlayers()) {
					close(p);
				}
				VIEWS.clear();
			}
			return;
		}
		int radius = Math.max(1, Math.min(6, cfg.remoteRadius));
		int budget = Math.max(1, Math.min(8, cfg.remoteChunksPerTick));
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			if (!ServerPlayNetworking.canSend(p, RemotePayloads.Chunk.TYPE)) {
				continue;
			}
			View v = VIEWS.get(p.getUUID());
			if (v == null || (now + p.getId()) % 5 == 0) { // which portal: looked up a few times a second, not every tick
				Zones.Zone z = Zones.nearestOtherDimension(p, NEAR, Math.max(0, cfg.remoteSameDimension), 0.0);
				if (z == null && v != null) {
					// the open view stays while you are still around its portal: walking along the edge of the distance opened and
					// closed it again and again, and every opening rebuilt the whole picture on your game (frame drops)
					Zones.Zone kept = Zones.nearestOtherDimension(p, KEEP, Math.max(0, cfg.remoteSameDimension), 48.0);
					if (kept != null && v.same(kept.exitLevel() != null ? kept.exitLevel().dimension() : kept.level().dimension(),
							new ChunkPos(BlockPos.containing(kept.exit())), radius)) {
						z = kept;
					}
				}
				if (z == null) {
					close(p);
					continue;
				}
				ServerLevel far = z.exitLevel() != null ? z.exitLevel() : z.level();
				ChunkPos c = new ChunkPos(BlockPos.containing(z.exit()));
				if (v == null || !v.same(far.dimension(), c, radius)) {
					close(p);
					v = new View(far.dimension(), c, radius);
					VIEWS.put(p.getUUID(), v);
					java.util.Optional<ResourceKey<net.minecraft.world.level.dimension.DimensionType>> type = far.dimensionTypeRegistration().unwrapKey();
					if (type.isEmpty()) {
						VIEWS.remove(p.getUUID());
						continue; // a dimension type that is not registered: the client could not build that world
					}
					ServerPlayNetworking.send(p, new RemotePayloads.Open(v.dim, type.get(), c.x, c.z, radius,
							net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(far.getSeed()), far.getSeaLevel()));
					far.getChunkSource().addTicketWithRadius(VIEW_TICKET, c, radius);
				}
			}
			ServerLevel far = server.getLevel(v.dim);
			if (far == null) {
				close(p);
				continue;
			}
			if (now % 60 == 0) {
				far.getChunkSource().addTicketWithRadius(VIEW_TICKET, v.center, v.radius); // kept loaded (not running) while near
			}
			send(server, p, far, v, budget);
		}
	}

	private static void send(MinecraftServer server, ServerPlayer p, ServerLevel far, View v, int budget) {
		int[][] offsets = offsets(v.radius);
		if (v.sent.size() >= offsets.length) {
			return;
		}
		int left = budget;
		for (int[] o : offsets) {
			if (left <= 0) {
				break;
			}
			int x = v.center.x + o[0];
			int z = v.center.z + o[1];
			long key = ChunkPos.asLong(x, z);
			if (v.sent.contains(key)) {
				continue;
			}
			LevelChunk chunk = far.getChunkSource().getChunkNow(x, z);
			if (chunk == null) {
				continue; // not loaded yet: next tick
			}
			v.sent.add(key);
			byte[] data = encode(server, far, chunk);
			if (data == null) {
				continue;
			}
			ServerPlayNetworking.send(p, new RemotePayloads.Chunk(v.dim, x, z, data));
			left--;
		}
		if (!v.logged && v.sent.size() >= offsets.length) {
			v.logged = true;
			EnderSkills.LOGGER.info("Ender Skills remote world: sent {} chunks of {} around chunk {}", v.sent.size(), v.dim.identifier(), v.center);
		}
	}

	/** The vanilla chunk packet as bytes, or null when it is too big for one payload. */
	private static byte[] encode(MinecraftServer server, ServerLevel far, LevelChunk chunk) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), server.registryAccess());
		try {
			ClientboundLevelChunkWithLightPacket.STREAM_CODEC.encode(buf, new ClientboundLevelChunkWithLightPacket(chunk, far.getLightEngine(), null, null));
			if (buf.readableBytes() > MAX_BYTES) {
				return null;
			}
			byte[] data = new byte[buf.readableBytes()];
			buf.readBytes(data);
			return data;
		} finally {
			buf.release();
		}
	}

	private static int[][] offsets(int radius) {
		if (radius != orderRadius) {
			List<int[]> list = new ArrayList<>();
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					list.add(new int[] {dx, dz});
				}
			}
			list.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
			order = list.toArray(new int[0][]);
			orderRadius = radius;
		}
		return order;
	}

	private static void close(ServerPlayer p) {
		View v = VIEWS.remove(p.getUUID());
		if (v != null && !v.logged) {
			// closed before everything was sent (the far end not loaded in time, or the player walked away): say how far it got
			EnderSkills.LOGGER.info("Ender Skills remote world: view of {} closed after sending {} of {} chunks", v.dim.identifier(), v.sent.size(),
					offsets(v.radius).length);
		}
		if (v != null && ServerPlayNetworking.canSend(p, RemotePayloads.Close.TYPE)) {
			ServerPlayNetworking.send(p, new RemotePayloads.Close(v.dim));
		}
	}

	/** The player left: forget their view (its ticket expires on its own). */
	public static void forget(ServerPlayer p) {
		VIEWS.remove(p.getUUID());
	}

	/** Server stopping: nothing may keep a level of the old world. */
	public static void clear() {
		VIEWS.clear();
	}
}
