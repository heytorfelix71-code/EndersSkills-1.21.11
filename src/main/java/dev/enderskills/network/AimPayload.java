package dev.enderskills.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import dev.enderskills.EnderSkills;

/**
 * Where the crosshair really points, as a direction from the player's eye. With cameras that are not the player's own view (Shoulder
 * Surfing and the like) the crosshair is not where the character looks: the abilities aim along this direction instead. A zero
 * vector means "no difference": use the character's own look.
 */
public record AimPayload(float x, float y, float z) implements CustomPacketPayload {
	public static final Type<AimPayload> TYPE = new Type<>(EnderSkills.id("crosshair_aim"));
	public static final StreamCodec<RegistryFriendlyByteBuf, AimPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.FLOAT, AimPayload::x, ByteBufCodecs.FLOAT, AimPayload::y, ByteBufCodecs.FLOAT, AimPayload::z, AimPayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
