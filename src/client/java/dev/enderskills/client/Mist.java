package dev.enderskills.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.world.entity.Entity;

import dev.enderskills.data.EsSettings;

/** The Fog ability seen from inside: the view closes in to a few blocks (smoothly) while it is on. */
public final class Mist {
	private static float strength;

	private Mist() {
	}

	public static void apply(FogData data, Entity camera) {
		boolean mine = camera != null && camera == Minecraft.getInstance().player && ClientAbilities.fogActive();
		strength += ((mine ? 1.0F : 0.0F) - strength) * 0.08F;
		if (strength < 0.01F) {
			strength = 0.0F;
			return;
		}
		float end = (float) Math.max(2.0, EsSettings.get().fogViewDistance) / strength; // gets to the set distance as the strength reaches 1
		float start = Math.min(end * 0.1F, 2.0F);
		data.environmentalEnd = Math.min(data.environmentalEnd, end);
		data.environmentalStart = Math.min(data.environmentalStart, start);
		data.renderDistanceEnd = Math.min(data.renderDistanceEnd, end);
		data.renderDistanceStart = Math.min(data.renderDistanceStart, start);
	}
}
