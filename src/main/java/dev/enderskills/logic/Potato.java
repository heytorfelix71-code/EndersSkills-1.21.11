package dev.enderskills.logic;

import dev.enderskills.data.EsSettings;

/**
 * Light mode for weak computers. The client measures its frame rate every tick and sets {@link #lite}; in single player the game's own
 * server (same program) reads it too, so the particles it sends shrink as well. A dedicated server never sets it.
 */
public final class Potato {
	/** Below this the game counts as struggling, above {@link #FAST} as fine again (the gap keeps it from flickering). */
	private static final int SLOW = 30;
	// high on purpose: the light mode itself raises the frame rate, and a low bar would switch it off and on again every few seconds
	private static final int FAST = 90;
	/** Ticks the frame rate must stay on one side before AUTO switches (10 s down, 30 s back up). */
	private static final int DOWN_TICKS = 200;
	private static final int UP_TICKS = 600;
	/** Ticks after entering a world that are not measured (loading the world is always slow). */
	private static final int WARMUP_TICKS = 600;
	private static volatile boolean lite;
	private static boolean autoLite;
	private static int slowTicks;
	private static int fastTicks;
	private static int warmup;

	private Potato() {
	}

	/** True while the light mode is on. */
	public static boolean lite() {
		return lite;
	}

	/** Particle amounts are multiplied by this (1 = normal). */
	public static double particles() {
		return lite ? 0.35 : 1.0;
	}

	/** Called by the client every tick with its current frames per second; paused = in a menu or out of a world (nothing is measured). */
	public static void clientTick(int fps, boolean paused, boolean inWorld) {
		if (!inWorld) {
			warmup = 0;
			autoLite = false; // judged again in each world
		} else if (warmup < WARMUP_TICKS) {
			warmup++;
			paused = true;
		}
		EsSettings.Potato mode = EsSettings.get().potatoMode;
		if (mode == EsSettings.Potato.ON) {
			lite = true;
			return;
		}
		if (mode == EsSettings.Potato.OFF) {
			lite = false;
			autoLite = false;
			slowTicks = 0;
			fastTicks = 0;
			return;
		}
		if (!paused && fps > 0) {
			if (fps < SLOW) {
				slowTicks++;
				fastTicks = 0;
			} else if (fps > FAST) {
				fastTicks++;
				slowTicks = 0;
			} else {
				slowTicks = 0;
				fastTicks = 0;
			}
			if (!autoLite && slowTicks >= DOWN_TICKS) {
				autoLite = true;
			} else if (autoLite && fastTicks >= UP_TICKS) {
				autoLite = false;
			}
		}
		lite = autoLite;
	}
}
