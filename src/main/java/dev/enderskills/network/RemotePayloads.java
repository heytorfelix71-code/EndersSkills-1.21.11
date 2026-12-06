package dev.enderskills.network;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import dev.enderskills.EnderSkills;

/**
 * Remote worlds (experimental): the server sends the client the chunks around the far end of a portal that leads to another dimension,
 * so the client can keep that place loaded (and later show it live and step into it with no loading). Server to client only: the client
 * never chooses a dimension or a place.
 */
public final class RemotePayloads {
	private RemotePayloads() {
	}

	/**
	 * A remote view starts: chunks of this dimension around this chunk are coming. Also what the client needs to build a world of that
	 * dimension: its dimension type, its sea level and the hashed seed (the same one vanilla sends when you enter a dimension).
	 */
	public record Open(ResourceKey<Level> dim, ResourceKey<net.minecraft.world.level.dimension.DimensionType> dimType, int cx, int cz, int radius,
			long hashedSeed, int seaLevel) implements CustomPacketPayload {
		public static final Type<Open> TYPE = new Type<>(EnderSkills.id("remote_open"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Open> CODEC = StreamCodec.composite(
				ResourceKey.streamCodec(Registries.DIMENSION), Open::dim, ResourceKey.streamCodec(Registries.DIMENSION_TYPE), Open::dimType,
				ByteBufCodecs.VAR_INT, Open::cx, ByteBufCodecs.VAR_INT, Open::cz, ByteBufCodecs.VAR_INT, Open::radius,
				ByteBufCodecs.LONG, Open::hashedSeed, ByteBufCodecs.VAR_INT, Open::seaLevel, Open::new);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** One chunk of the remote dimension: the vanilla chunk packet (blocks and light), already encoded. */
	public record Chunk(ResourceKey<Level> dim, int x, int z, byte[] data) implements CustomPacketPayload {
		public static final Type<Chunk> TYPE = new Type<>(EnderSkills.id("remote_chunk"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Chunk> CODEC = StreamCodec.composite(
				ResourceKey.streamCodec(Registries.DIMENSION), Chunk::dim, ByteBufCodecs.VAR_INT, Chunk::x, ByteBufCodecs.VAR_INT, Chunk::z,
				ByteBufCodecs.BYTE_ARRAY, Chunk::data, Chunk::new);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** The remote view of this dimension is over (you walked away, the portal closed, or the option was switched off). */
	public record Close(ResourceKey<Level> dim) implements CustomPacketPayload {
		public static final Type<Close> TYPE = new Type<>(EnderSkills.id("remote_close"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Close> CODEC = StreamCodec.composite(
				ResourceKey.streamCodec(Registries.DIMENSION), Close::dim, Close::new);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}
}
