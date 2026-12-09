package dev.enderskills.logic;

import dev.enderskills.data.EsSettings;

/**
 * Graphics level of the mod, chosen by the player (the default is LOW, the lightest). Everything heavy asks here how much it may do:
 * live portal views, the shape of the portals, particles, trails, and how fast the black hole digs its crater.
 *
 * <p>LOW: portals show the purple galaxy (no live view). MEDIUM: round portals with the live view of the other side. HIGH: dimensional
 * rift portals (a jagged, waving 3D shape) with the live view. There is no automatic level any more: the game never changes it by itself.
 *
 * <p>The client sets the level every tick; in single player the game's own server (same program) reads it too. A dedicated server never
 * gets one, so there everything stays as configured ({@link #particles()} = 1, normal crater speed).
 */
public final class Quality {
	public enum Tier { LOW, MEDIUM, HIGH }

	/** null until a client has set it (dedicated server): then nothing is scaled. */
	private static volatile Tier tier;

	private Quality() {
	}

	/** The level in use, or null on a dedicated server. */
	public static Tier tier() {
		return tier;
	}

	/** Live portal views (drawing the world again for a portal) are allowed: not on LOW. */
	public static boolean livePortals() {
		return tier != Tier.LOW;
	}

	/** Portals are drawn as dimensional rifts (the jagged, waving shape): HIGH only. */
	public static boolean rifts() {
		return tier == Tier.HIGH;
	}

	/** How many portals may show the live view at once: the setting on HIGH, two on MEDIUM. */
	public static int livePortalMax(int setting) {
		// MEDIUM: both ends of a pair at most (each live portal is one more drawing of the world)
		return tier == Tier.HIGH ? setting : Math.min(setting, 2);
	}

	/** Trails behind players: not on LOW. */
	public static boolean trails() {
		return tier != Tier.LOW;
	}

	/** Particle amounts are multiplied by this. */
	public static double particles() {
		Tier t = tier;
		return t == Tier.LOW ? 0.35 : t == Tier.MEDIUM ? 0.7 : 1.0;
	}

	/** Time the black hole may spend digging per tick: less on LOW (it still reaches full size, more slowly), more on HIGH (faster). */
	public static long carveNanos(long base) {
		Tier t = tier;
		return t == Tier.LOW ? base * 6 / 10 : t == Tier.HIGH ? base * 16 / 10 : base;
	}

	/** Called by the client every tick: takes the level from the settings. */
	public static void clientTick() {
		EsSettings.Quality mode = EsSettings.get().quality;
		tier = mode == EsSettings.Quality.MEDIUM ? Tier.MEDIUM : mode == EsSettings.Quality.HIGH ? Tier.HIGH : Tier.LOW;
	}
}
