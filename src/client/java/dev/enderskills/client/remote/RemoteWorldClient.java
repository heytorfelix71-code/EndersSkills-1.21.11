package dev.enderskills.client.remote;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.netty.buffer.Unpooled;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;

import dev.enderskills.mixin.client.ClientPacketListenerAccessor;
import dev.enderskills.network.RemotePayloads;

/**
 * Remote worlds (experimental), client side, step P3: a second client world of the dimension on the other side of a portal, filled with
 * the chunks the server sends (blocks and light), handled by the game's own chunk code: for the moment a remote chunk is handled the
 * connection's world is swapped for the remote one and then put back, all on the game's own thread (the idea of Immersive Portals'
 * packet redirection, qouteall, Apache-2.0; written for 1.21.11). The remote world is not drawn yet (that is the next step) and never
 * ticks: it only holds the place. Any error switches remote worlds off until the game restarts and is written to the log, never a crash.
 * What happens is written to the log (lines with "remote world").
 */
public final class RemoteWorldClient {
	private static final Logger LOG = LoggerFactory.getLogger("enderskills");

	private static ResourceKey<Level> dim;
	private static ClientLevel remote;
	private static int expected;
	private static int received;
	private static int failed;
	private static boolean reported;
	private static boolean broken;
	/** The remote world's own renderer (step P4), and whether drawing it failed once (then never again until a restart). */
	private static LevelRenderer renderer;
	/** The renderer of the last remote world, kept (empty) for the next one: making a renderer is heavy and caused frame drops. */
	private static LevelRenderer spare;
	private static boolean renderDisabled;
	/** The chunks of the remote world as the server sent them (to hand to the real world when you arrive: step P5). */
	private static java.util.Map<Long, byte[]> raw = new java.util.HashMap<>();
	/** The ones of the view closed last, for a few seconds (the server closes the view as you cross). */
	private static java.util.Map<Long, byte[]> lastRaw = java.util.Map.of();
	private static ResourceKey<Level> lastRawDim;
	private static long lastRawAt;
	/** Arrival (step P5): the chunks still to hand over to the world you arrived in, and for how many more ticks. */
	private static java.util.Map<Long, byte[]> adopting;
	private static int adoptTicks;
	private static ClientLevel seenLevel;
	private static net.minecraft.world.phys.Vec3 seenPos;
	/** The chunk the remote world is centered on. */
	private static int cx;
	private static int cz;

	private RemoteWorldClient() {
	}

	/** The world of the other side, or null (none open, still building, or switched off after an error). */
	public static ClientLevel level() {
		return remote;
	}

	/** The renderer of the world of the other side, or null (none, live portals off, or switched off after an error). */
	public static LevelRenderer renderer() {
		return renderer;
	}

	/**
	 * True when the world of the other side is open around this spot (it is that portal's far end) and can be drawn; sameDim: a far
	 * portal of the dimension you are in (beyond your view distance), else one of another dimension.
	 */
	public static boolean covers(net.minecraft.world.phys.Vec3 at, boolean sameDim) {
		ClientLevel r = remote;
		if (r == null || renderer == null) {
			return false;
		}
		ClientLevel main = Minecraft.getInstance().level;
		if (main == null || (r.dimension() == main.dimension()) != sameDim) {
			return false;
		}
		int x = net.minecraft.core.SectionPos.blockToSectionCoord(at.x);
		int z = net.minecraft.core.SectionPos.blockToSectionCoord(at.z);
		return Math.abs(x - cx) <= 1 && Math.abs(z - cz) <= 1 && r.getChunkSource().hasChunk(x, z);
	}

	/** Why covers(at) is false, in words (for the log). */
	public static String describe(net.minecraft.world.phys.Vec3 at) {
		ClientLevel r = remote;
		if (r == null) {
			return dim == null ? "no remote world is open (is 'remote worlds' on? within 48 blocks?)" : "the remote world could not be made";
		}
		if (renderer == null) {
			return renderDisabled ? "drawing other dimensions was switched off after an error (see above)" : "the remote world has no renderer (live portals off?)";
		}
		int x = net.minecraft.core.SectionPos.blockToSectionCoord(at.x);
		int z = net.minecraft.core.SectionPos.blockToSectionCoord(at.z);
		if (Math.abs(x - cx) > 1 || Math.abs(z - cz) > 1) {
			return "the remote world open is another place (chunk " + cx + " " + cz + ", far end in chunk " + x + " " + z + ")";
		}
		return "the far end's chunk " + x + " " + z + " is not in the remote world yet";
	}

	/** Drawing the remote world failed: the live view of other dimensions is off until the game restarts (the galaxy shows instead). */
	public static void disableRender(String what, Throwable e) {
		renderDisabled = true;
		LOG.warn("Ender Skills remote world: {}; the live view of other dimensions is off until the game restarts (portals show the galaxy)", what, e);
		LevelRenderer own = renderer;
		renderer = null;
		ClientLevel r = remote;
		if (r != null) {
			// the world keeps telling a renderer about changes: give it the normal one back before this one is freed
			try {
				((dev.enderskills.mixin.client.ClientLevelAccessor) r).enderskills$setLevelRenderer(Minecraft.getInstance().levelRenderer);
			} catch (Throwable t) {
				// nothing else to do: the world is dropped with the next view anyway
			}
		}
		closeRenderer(own);
		LevelRenderer kept = spare;
		spare = null;
		closeRenderer(kept);
	}

	private static LevelRenderer newRenderer(Minecraft mc) {
		try {
			LevelRenderer r = new LevelRenderer(mc, mc.getEntityRenderDispatcher(), mc.getBlockEntityRenderDispatcher(), mc.renderBuffers(),
					new net.minecraft.client.renderer.state.LevelRenderState(), mc.gameRenderer.getFeatureRenderDispatcher());
			VoxyGuard.without(r, () -> r.onResourceManagerReload(mc.getResourceManager())); // its sky (Voxy kept off it)
			return r;
		} catch (Throwable e) {
			disableRender("could not make a renderer for the remote world", e);
			return null;
		}
	}

	private static void closeRenderer(LevelRenderer r) {
		if (r == null) {
			return;
		}
		try {
			r.setLevel(null);
		} catch (Throwable e) {
			// freeing what it held: nothing else to do
		}
		try {
			r.close();
		} catch (Throwable e) {
			// as above
		}
	}

	public static void open(RemotePayloads.Open p) {
		Minecraft mc = Minecraft.getInstance();
		if (!mc.isSameThread()) {
			mc.execute(() -> open(p));
			return;
		}
		drop();
		dim = p.dim();
		int side = p.radius() * 2 + 1;
		expected = side * side;
		received = 0;
		failed = 0;
		reported = false;
		LOG.info("Ender Skills remote world: receiving {} around chunk [{}, {}] (radius {})", p.dim().identifier(), p.cx(), p.cz(), p.radius());
		ClientPacketListener connection = mc.getConnection();
		// the same dimension too: a far portal of this dimension beyond your view distance (only the place around it is sent)
		if (broken || connection == null || mc.level == null) {
			return;
		}
		try {
			Holder<DimensionType> type = connection.registryAccess().lookupOrThrow(Registries.DIMENSION_TYPE).get(p.dimType()).orElse(null);
			if (type == null) {
				LOG.warn("Ender Skills remote world: unknown dimension type {}, the chunks are only checked", p.dimType().identifier());
				return;
			}
			ClientLevel.ClientLevelData data = new ClientLevel.ClientLevelData(mc.level.getDifficulty(), mc.level.getLevelData().isHardcore(), false);
			int view = p.radius() + 1;
			// step P4: the remote world gets its own level renderer (with Sodium, its own Sodium renderer too), so its changed sections
			// are rebuilt there and the live portal can draw it. Without one (live portals off, or it failed) the normal renderer is told,
			// which only rebuilds sections of the normal world: harmless
			LevelRenderer own = null;
			if (!renderDisabled && dev.enderskills.data.EsSettings.get().livePortals) {
				own = spare != null ? spare : newRenderer(mc);
				spare = null;
			}
			remote = new ClientLevel(connection, data, p.dim(), type, view, view, own != null ? own : mc.levelRenderer, false, p.hashedSeed(),
					p.seaLevel());
			remote.getChunkSource().updateViewCenter(p.cx(), p.cz());
			cx = p.cx();
			cz = p.cz();
			LOG.info("Ender Skills remote world: client world of {} created", p.dim().identifier());
			if (own != null) {
				try {
					LevelRenderer taking = own;
					VoxyGuard.without(taking, () -> taking.setLevel(remote)); // Voxy stays on the normal renderer only
					renderer = own;
					LOG.info("Ender Skills remote world: renderer of {} ready (live view through the portal)", p.dim().identifier());
				} catch (Throwable e) {
					disableRender("its renderer could not take the world of " + p.dim().identifier(), e);
					closeRenderer(own);
				}
			}
		} catch (Throwable e) {
			fail("could not create the client world of " + p.dim().identifier(), e);
		}
	}

	public static void chunk(RemotePayloads.Chunk p) {
		Minecraft mc = Minecraft.getInstance();
		if (!mc.packetProcessor().isSameThread()) {
			mc.execute(() -> chunk(p)); // the swap below must happen on the game's own thread, never on the network one
			return;
		}
		if (dim == null || p.dim() != dim) {
			return; // left over from a view that was replaced
		}
		ClientPacketListener connection = mc.getConnection();
		if (connection == null) {
			return;
		}
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(p.data()), connection.registryAccess());
		ClientboundLevelChunkWithLightPacket packet;
		try {
			packet = ClientboundLevelChunkWithLightPacket.STREAM_CODEC.decode(buf);
		} catch (RuntimeException e) {
			if (failed++ == 0) {
				LOG.warn("Ender Skills remote world: a chunk of {} did not decode", p.dim().identifier(), e);
			}
			packet = null;
		} finally {
			buf.release();
		}
		if (packet != null && (packet.getX() != p.x() || packet.getZ() != p.z())) {
			failed++;
			packet = null;
		}
		if (packet != null) {
			received++;
			if (raw.size() < 400) {
				raw.put(net.minecraft.world.level.ChunkPos.asLong(p.x(), p.z()), p.data());
			}
			if (remote != null) {
				load(connection, packet);
			}
		}
		if (!reported && received + failed >= expected) {
			reported = true;
			ClientLevel r = remote;
			LOG.info("Ender Skills remote world: {} chunks of {} received ({} bad){}", received, dim.identifier(), failed,
					r != null ? ", " + r.getChunkSource().getLoadedChunksCount() + " held in the client world" : "");
		}
	}

	/** Hands the chunk to the game's own code with the remote world in place of the normal one, then puts the normal one back. */
	private static void load(ClientPacketListener connection, ClientboundLevelChunkWithLightPacket packet) {
		ClientPacketListenerAccessor access = (ClientPacketListenerAccessor) connection;
		ClientLevel normal = access.enderskills$level();
		ClientLevel r = remote;
		access.enderskills$setLevel(r);
		try {
			connection.handleLevelChunkWithLight(packet);
			for (int i = 0; i < 64; i++) { // its light is queued to run later: run it now, while the remote world is in place
				r.pollLightUpdates();
			}
			r.getChunkSource().getLightEngine().runLightUpdates();
		} catch (Throwable e) {
			fail("a chunk could not be put in the client world of " + dim.identifier(), e);
		} finally {
			access.enderskills$setLevel(normal);
		}
	}

	public static void close(RemotePayloads.Close p) {
		Minecraft mc = Minecraft.getInstance();
		if (!mc.isSameThread()) {
			mc.execute(() -> close(p));
			return;
		}
		if (p.dim() == dim) {
			LOG.info("Ender Skills remote world: view of {} closed ({} chunks received)", dim.identifier(), received);
			drop(); // (dim still set: the chunks are kept a few seconds for the arrival)
			dim = null;
		}
	}

	/**
	 * Step P5, crossing with no waiting: when you arrive somewhere new (another dimension, or far away in this one) and the remote world
	 * held that place, its chunks are handed to the real world right away (a few per tick), so the ground is there at once instead of
	 * after the server sends it again (no long loading screen, no falling into an empty world). The server's own chunks still come and
	 * simply replace these. Called every client tick.
	 */
	public static void clientTick() {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level == null || mc.player == null || mc.getConnection() == null) {
			seenLevel = null;
			adopting = null;
			return;
		}
		net.minecraft.world.phys.Vec3 at = mc.player.position();
		boolean arrived = level != seenLevel || (seenPos != null && at.distanceToSqr(seenPos) > 48.0 * 48.0);
		seenLevel = level;
		seenPos = at;
		if (arrived && dev.enderskills.data.EsSettings.get().portalSeamless) {
			java.util.Map<Long, byte[]> from = null;
			if (dim == level.dimension() && near(raw, at)) {
				from = raw;
			} else if (lastRawDim == level.dimension() && System.currentTimeMillis() - lastRawAt < 10_000 && near(lastRaw, at)) {
				from = lastRaw;
			}
			if (from != null && !from.isEmpty()) {
				adopting = new java.util.HashMap<>(from);
				adoptTicks = 100;
				LOG.info("Ender Skills remote world: arrived in {}: handing {} chunks held for the far side to the world", level.dimension().identifier(),
						adopting.size());
			}
		}
		if (adopting != null) {
			if (adoptTicks-- <= 0 || adopting.isEmpty()) {
				adopting = null;
			} else {
				adopt(mc, level);
			}
		}
	}

	/** True when the player stands among these chunks. */
	private static boolean near(java.util.Map<Long, byte[]> chunks, net.minecraft.world.phys.Vec3 at) {
		return chunks.containsKey(net.minecraft.world.level.ChunkPos.asLong(net.minecraft.core.SectionPos.blockToSectionCoord(at.x),
				net.minecraft.core.SectionPos.blockToSectionCoord(at.z)));
	}

	private static void adopt(Minecraft mc, ClientLevel level) {
		ClientPacketListener connection = mc.getConnection();
		int pcx = net.minecraft.core.SectionPos.blockToSectionCoord(mc.player.getX());
		int pcz = net.minecraft.core.SectionPos.blockToSectionCoord(mc.player.getZ());
		// the world's view centered on you now (the server sends the same in a moment): the chunks around you fit in it
		level.getChunkSource().updateViewCenter(pcx, pcz);
		int budget = 12; // a few per tick: never a hitch
		boolean any = false;
		for (java.util.Iterator<java.util.Map.Entry<Long, byte[]>> it = adopting.entrySet().iterator(); it.hasNext() && budget > 0;) {
			java.util.Map.Entry<Long, byte[]> e = it.next();
			int x = net.minecraft.world.level.ChunkPos.getX(e.getKey());
			int z = net.minecraft.world.level.ChunkPos.getZ(e.getKey());
			if (level.getChunkSource().hasChunk(x, z) || Math.max(Math.abs(x - pcx), Math.abs(z - pcz)) > 4) {
				it.remove(); // the server's own came first (or it is not around you): nothing to do
				continue;
			}
			RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(e.getValue()), connection.registryAccess());
			try {
				connection.handleLevelChunkWithLight(ClientboundLevelChunkWithLightPacket.STREAM_CODEC.decode(buf));
				any = true;
			} catch (Throwable t) {
				it.remove(); // a bad one is just left to the server
				continue;
			} finally {
				buf.release();
			}
			budget--;
			it.remove();
		}
		if (any) {
			for (int i = 0; i < 64; i++) { // its light, now (during a loading screen the world does not do it by itself)
				level.pollLightUpdates();
			}
			level.getChunkSource().getLightEngine().runLightUpdates();
		}
	}

	/** A block of the remote world (null when there is none or the place is not received): for tests and the next steps. */
	public static net.minecraft.world.level.block.state.BlockState blockAt(BlockPos pos) {
		ClientLevel r = remote;
		return r == null || !r.hasChunkAt(pos) ? null : r.getBlockState(pos);
	}

	private static void fail(String what, Throwable e) {
		broken = true;
		LOG.warn("Ender Skills remote world: {}; remote worlds are off until the game restarts", what, e);
		drop();
	}

	private static void drop() {
		if (!raw.isEmpty() && dim != null) {
			lastRaw = raw;
			lastRawDim = dim;
			lastRawAt = System.currentTimeMillis();
		}
		raw = new java.util.HashMap<>();
		LevelRenderer own = renderer;
		renderer = null;
		if (own != null && !renderDisabled && spare == null) {
			try {
				own.setLevel(null); // emptied (its chunk meshes freed), kept for the next remote world
				spare = own;
				own = null;
			} catch (Throwable e) {
				// could not be emptied: freed below
			}
		}
		closeRenderer(own);
		ClientLevel r = remote;
		remote = null;
		if (r != null) {
			try {
				r.close();
			} catch (Throwable e) {
				// a world that was never shown: nothing else to free
			}
		}
	}

	public static void reset() {
		lastRaw = java.util.Map.of();
		lastRawDim = null;
		adopting = null;
		seenLevel = null;
		dim = null;
		received = 0;
		failed = 0;
		drop();
		LevelRenderer kept = spare; // leaving the server: nothing kept
		spare = null;
		closeRenderer(kept);
	}
}
