package dev.enderskills.client.remote;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.LevelRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps Voxy off the remote world's own level renderer. Voxy (0.2.x) builds a whole render system of its own (a 4 GB geometry buffer)
 * at the end of every level renderer's reload, on the same LOD engine as the normal one. Two of them on one engine fight: the far LODs
 * flicker, and Voxy prints "Tried processing request ... but its type was a request" on the screen every time a far portal opens.
 * So while the remote renderer takes its world, Voxy's public "enabled" switch is off for that instant, and if a render system was made
 * anyway it is shut down at once (only on the remote renderer: the normal one keeps its own). Only reflection on Voxy's public
 * members, nothing of Voxy is copied; without Voxy it does nothing.
 */
final class VoxyGuard {
	private static final Logger LOG = LoggerFactory.getLogger("enderskills");
	private static final boolean PRESENT = FabricLoader.getInstance().isModLoaded("voxy");
	private static java.lang.reflect.Field config;
	private static java.lang.reflect.Field enabled;
	private static boolean failed;

	private VoxyGuard() {
	}

	/** Runs work with Voxy's renderer creation off, then removes any Voxy render system that got onto r anyway. */
	static void without(LevelRenderer r, Runnable work) {
		Object cfg = null;
		boolean was = false;
		if (PRESENT && !failed) {
			try {
				if (config == null) {
					Class<?> c = Class.forName("me.cortex.voxy.client.config.VoxyConfig");
					config = c.getField("CONFIG");
					enabled = c.getField("enabled");
				}
				cfg = config.get(null);
				if (cfg != null) {
					was = enabled.getBoolean(cfg);
					enabled.setBoolean(cfg, false);
				}
			} catch (Throwable e) {
				failed = true;
				cfg = null;
				LOG.warn("Ender Skills remote world: could not keep Voxy off the remote renderer ({})", e.toString());
			}
		}
		try {
			work.run();
		} finally {
			if (cfg != null) {
				try {
					enabled.setBoolean(cfg, was);
				} catch (Throwable e) {
					failed = true;
				}
			}
			detach(r);
		}
	}

	/** Shuts down a Voxy render system sitting on r (the remote renderer), if there is one. */
	static void detach(LevelRenderer r) {
		if (!PRESENT || r == null) {
			return;
		}
		try {
			java.lang.reflect.Method get = r.getClass().getMethod("getVoxyRenderSystem");
			if (get.invoke(r) != null) {
				r.getClass().getMethod("shutdownRenderer").invoke(r);
				LOG.info("Ender Skills remote world: Voxy's renderer taken off the remote world (it stays on the normal one)");
			}
		} catch (NoSuchMethodException e) {
			// another Voxy version: nothing to take off
		} catch (Throwable e) {
			LOG.warn("Ender Skills remote world: could not take Voxy off the remote renderer ({})", e.toString());
		}
	}
}
