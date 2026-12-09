package dev.enderskills.logic;

import dev.enderskills.data.EsSettings;

/**
 * Graphics level of the mod: LOW for weak computers, MEDIUM for most, HIGH for strong ones. Everything heavy asks here how much it may do:
 * live portal views, particles, trails, and how fast the black hole digs its crater.
 *
 * <p>The client sets the level every tick; in single player the game's own server (same program) reads it too. A dedicated server never
 * gets one, so there everything stays as configured ({@link #particles()} = 1, normal crater speed).
 *
 * <p>AUTO: starts from a guess by the computer (processor cores, memory Java may use), then drops from HIGH to MEDIUM when the frame rate stays low
 * for 10 seconds (never to LOW, which only the player can choose). It never climbs back up inside a world (the lighter level itself raises the frame rate, so it would go up and down
 * forever); each world starts from the guess again.
 */
public final class Quality {
	public enum Tier { LOW, MEDIUM, HIGH }

	/** Ticks after entering a world that are not measured (loading the world is always slow). */
	private static final int WARMUP_TICKS = 600;
	/** Ticks the frame rate must stay under the bar before AUTO drops a level. */
	private static final int SLOW_TICKS = 200;
	/** AUTO drops HIGH to MEDIUM under this frame rate (it never drops below MEDIUM by itself). */
	private static final int HIGH_MIN_FPS = 45;
	private static final Tier GUESS = guess();

	/** null until a client has set it (dedicated server): then nothing is scaled. */
	private static volatile Tier tier;
	private static Tier autoTier = GUESS;
	private static int slowTicks;
	private static int warmup;

	private Quality() {
	}

	private static Tier guess() {
		int cores = Runtime.getRuntime().availableProcessors();
		long memGb = Runtime.getRuntime().maxMemory() / (1024L * 1024L * 1024L);
		if (cores >= 8 && memGb >= 6) {
			return Tier.HIGH;
		}
		return cores >= 4 && memGb >= 3 ? Tier.MEDIUM : Tier.LOW; // a weak computer still starts on LOW; AUTO only ever drops from HIGH to MEDIUM
	}

	/** The level in use, or null on a dedicated server. */
	public static Tier tier() {
		return tier;
	}

	/** Live portal views (drawing the world again for a portal) are allowed: not on LOW. */
	public static boolean livePortals() {
		return tier != Tier.LOW;
	}

	/** How many portals may show the live view at once: the setting on HIGH, one on MEDIUM. */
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

	/** Called by the client every tick with its frames per second; paused = in a menu (nothing is measured). */
	public static void clientTick(int fps, boolean paused, boolean inWorld) {
		EsSettings.Quality mode = EsSettings.get().quality;
		if (mode != EsSettings.Quality.AUTO) {
			tier = mode == EsSettings.Quality.LOW ? Tier.LOW : mode == EsSettings.Quality.MEDIUM ? Tier.MEDIUM : Tier.HIGH;
			return;
		}
		if (!inWorld) {
			warmup = 0;
			slowTicks = 0;
			autoTier = GUESS; // judged again in each world
		} else if (warmup < WARMUP_TICKS) {
			warmup++;
		} else if (!paused && fps > 0 && autoTier == Tier.HIGH) {
			int min = HIGH_MIN_FPS;
			slowTicks = fps < min ? slowTicks + 1 : 0;
			if (slowTicks >= SLOW_TICKS) {
				autoTier = Tier.MEDIUM; // AUTO never goes to LOW: that level switches the live portal views off, and a frame rate dip while terrain generates must not do that
				slowTicks = 0;
				dev.enderskills.EnderSkills.LOGGER.info("Ender Skills: graphics level lowered to {} (the game ran under {} FPS)", autoTier, min);
			}
		}
		tier = autoTier;
	}
}
