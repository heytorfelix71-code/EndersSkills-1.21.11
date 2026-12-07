package dev.enderskills.logic;

import java.util.Map;

/**
 * Writes what every thread is doing into the log when the game or its server stops answering for a while (a freeze with no crash
 * report leaves nothing to go by otherwise). It only reads: it never stops or changes anything. One dump per freeze.
 */
public final class Watchdog {
	private static final long STALL_NANOS = 15_000_000_000L;
	private static volatile long serverBeat;
	private static volatile long clientBeat;
	private static volatile boolean serverOn;
	private static volatile boolean clientPaused;
	private static volatile net.minecraft.server.MinecraftServer server;
	private static boolean dumpedServer;
	private static boolean dumpedClient;
	private static Thread thread;

	private Watchdog() {
	}

	public static synchronized void start() {
		if (thread != null) {
			return;
		}
		thread = new Thread(Watchdog::watch, "Ender Skills watchdog");
		thread.setDaemon(true);
		thread.setPriority(Thread.MIN_PRIORITY);
		thread.start();
	}

	public static void serverStarted(net.minecraft.server.MinecraftServer s) {
		server = s;
		serverBeat = System.nanoTime();
		serverOn = true;
	}

	public static void serverStopping() {
		serverOn = false;
		server = null;
	}

	public static void serverTick() {
		serverBeat = System.nanoTime();
	}

	/**
	 * Called by the client every tick; paused = the single-player game is paused (its server does not tick then); inWorld = in a world
	 * with no loading screen. Outside a world the game is only watched again once back in one: loading the game's resources at start
	 * (or after F3+T) holds the ticks for a long time by design, and was reported as a freeze with a dump of every thread.
	 */
	public static void clientTick(boolean paused, boolean inWorld) {
		clientBeat = inWorld ? System.nanoTime() : 0L;
		clientPaused = paused;
		if (paused) {
			serverBeat = clientBeat; // a paused game's server rests: coming back from the menu is not a stall (it reported 464 s once)
		}
	}

	private static void watch() {
		while (true) {
			try {
				Thread.sleep(2000);
				long t = System.nanoTime();
				net.minecraft.server.MinecraftServer s = server;
				boolean serverStuck = serverOn && s != null && !clientPaused && s.getPlayerCount() > 0 && t - serverBeat > STALL_NANOS;
				if (serverStuck && !dumpedServer) {
					dumpedServer = true;
					dump("the server has not ticked for " + (t - serverBeat) / 1_000_000_000L + " s");
				} else if (!serverStuck) {
					dumpedServer = false;
				}
				boolean clientStuck = clientBeat != 0 && t - clientBeat > STALL_NANOS;
				if (clientStuck && !dumpedClient) {
					dumpedClient = true;
					dump("the game has not ticked for " + (t - clientBeat) / 1_000_000_000L + " s");
				} else if (!clientStuck) {
					dumpedClient = false;
				}
			} catch (InterruptedException e) {
				return;
			} catch (Throwable e) {
				// never let the watchdog itself break anything
			}
		}
	}

	private static void dump(String why) {
		StringBuilder b = new StringBuilder("Ender Skills watchdog: ").append(why).append(". What every thread is doing (send this log to the mod author):");
		for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
			Thread th = e.getKey();
			StackTraceElement[] st = e.getValue();
			if (st.length == 0) {
				continue;
			}
			b.append("\n\"").append(th.getName()).append("\" ").append(th.getState());
			for (int i = 0; i < Math.min(48, st.length); i++) {
				b.append("\n    at ").append(st[i]);
			}
		}
		dev.enderskills.EnderSkills.LOGGER.warn(b.toString());
	}
}
