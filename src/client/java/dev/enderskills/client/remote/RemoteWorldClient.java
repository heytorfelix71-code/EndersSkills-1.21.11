package dev.enderskills.client.remote;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.netty.buffer.Unpooled;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import dev.enderskills.network.RemotePayloads;

/**
 * Remote worlds (experimental), client side, first step: receives the chunks of the far end of a portal to another dimension and checks
 * that each one decodes into a real chunk packet (blocks and light). They are not kept or shown yet: the next step builds a second
 * client world from them. What happens is written to the log, so a test shows at once whether the chunks arrive.
 */
public final class RemoteWorldClient {
	private static final Logger LOG = LoggerFactory.getLogger("enderskills");

	private static ResourceKey<Level> dim;
	private static int expected;
	private static int received;
	private static int failed;
	private static boolean reported;

	private RemoteWorldClient() {
	}

	public static void open(RemotePayloads.Open p) {
		dim = p.dim();
		int side = p.radius() * 2 + 1;
		expected = side * side;
		received = 0;
		failed = 0;
		reported = false;
		LOG.info("Ender Skills remote world: receiving {} around chunk [{}, {}] (radius {})", p.dim().identifier(), p.cx(), p.cz(), p.radius());
	}

	public static void chunk(RemotePayloads.Chunk p) {
		if (dim == null || p.dim() != dim) {
			return; // left over from a view that was replaced
		}
		ClientPacketListener connection = Minecraft.getInstance().getConnection();
		if (connection == null) {
			return;
		}
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(p.data()), connection.registryAccess());
		try {
			ClientboundLevelChunkWithLightPacket packet = ClientboundLevelChunkWithLightPacket.STREAM_CODEC.decode(buf);
			if (packet.getX() != p.x() || packet.getZ() != p.z()) {
				failed++;
			} else {
				received++;
			}
		} catch (RuntimeException e) {
			if (failed++ == 0) {
				LOG.warn("Ender Skills remote world: a chunk of {} did not decode", p.dim().identifier(), e);
			}
		} finally {
			buf.release();
		}
		if (!reported && received + failed >= expected) {
			reported = true;
			LOG.info("Ender Skills remote world: {} chunks of {} received ({} bad)", received, dim.identifier(), failed);
		}
	}

	public static void close(RemotePayloads.Close p) {
		if (p.dim() == dim) {
			LOG.info("Ender Skills remote world: view of {} closed ({} chunks received)", dim.identifier(), received);
			dim = null;
		}
	}

	public static void reset() {
		dim = null;
		received = 0;
		failed = 0;
	}
}
