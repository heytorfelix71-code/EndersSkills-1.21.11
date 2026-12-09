package dev.enderskills.client.fx;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.PerspectiveProjectionMatrixBuffer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.EnderSkills;
import dev.enderskills.data.EsSettings;
import dev.enderskills.mixin.client.CameraAccessor;
import dev.enderskills.mixin.client.GameRendererAccessor;
import dev.enderskills.network.EsNetwork;

/**
 * Live portals (experimental): before the game draws the world, it draws it once more for the nearest portal (or a few), seen from
 * behind the far portal as if you were looking through it, into a picture the size of the screen. The portal's oval then shows that
 * picture at the same spot of the screen, so it is a real window: depth, moving mobs, yourself from behind when the two ends face
 * each other (the "mirror"). A portal to another dimension is drawn the same way from the remote world the server sends around its far
 * end (step P4, with the option remote worlds on), by that world's own renderer. Not with a shader pack. Any error turns it off until the game restarts and the
 * portals go back to the picture traced by the server (or the galaxy).
 */
public final class LivePortals {
	private static final Logger LOG = LoggerFactory.getLogger("enderskills");

	public static final int SAME_DIM = 1;
	public static final int OWN_MOUNT = 2;
	public static final int OWN_FLAT = 4;
	public static final int EXIT_MOUNT = 8;
	public static final int EXIT_FLAT = 16;
	public static final int EXIT_KNOWN = 32;

	private record Link(int view, Vec3 a, float aYaw, Vec3 b, float bYaw, double radius, int flags, long seen) {
	}

	/** Where to put the camera for one portal: its spot and turn, and the far portal's plane (what is behind it is cut away). */
	private record View(Vec3 pos, float yaw, Vec3 planePoint, Vec3 planeNormal) {
	}

	/**
	 * One picture: a render target and the texture the oval samples it through. Each place has two, used every other frame: while one is
	 * drawn, the portals seen inside it show the other (the picture of the frame before), so a portal inside a portal is a real mirror
	 * tunnel without drawing the world even once more.
	 */
	private static final class Slot {
		final TextureTarget target;
		final Identifier id;
		final LiveTexture texture = new LiveTexture();

		Slot(String name, int w, int h) {
			target = new TextureTarget("Ender Skills live portal " + name, w, h, true);
			id = EnderSkills.id("live_portal/" + name);
			Minecraft.getInstance().getTextureManager().register(id, texture);
		}
	}

	/** Lends the render target's picture to the texture manager (it does not own it: closing it leaves the target alone). */
	private static final class LiveTexture extends AbstractTexture {
		LiveTexture() {
			this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		}

		void use(RenderTarget target) {
			this.texture = target.getColorTexture();
			this.textureView = target.getColorTextureView();
		}

		@Override
		public void close() {
			this.texture = null;
			this.textureView = null;
		}
	}

	private static final Map<Integer, Link> LINKS = new HashMap<>();
	/** Portals whose oval was drawn lately (by frame), so only portals really around get a view. */
	private static final Map<Integer, Long> DRAWN = new HashMap<>();
	/** Portals chosen this frame whose far side is drawn from the remote world (another dimension, or this one beyond view distance). */
	private static final java.util.Set<Integer> VIA_REMOTE = new java.util.HashSet<>();
	private static final List<Slot> SLOTS = new ArrayList<>();
	/** The pictures made this frame, by portal. */
	private static Map<Integer, Slot> READY = new HashMap<>();
	/** The pictures of the frame before, by portal: what the portals seen inside a portal's view show. */
	private static Map<Integer, Slot> PREV = new HashMap<>();
	private static RenderTarget capturing;
	private static Vec3 hiddenExit;
	private static boolean broken;
	private static boolean loggedRemoteDraw;
	private static long statsAt;
	private static boolean remoteNow;
	private static String offReason;
	private static long frame;
	private static PerspectiveProjectionMatrixBuffer projection;
	private static long shaderCheckAt;
	private static boolean shaderPack;

	private LivePortals() {
	}

	public static void receive(EsNetwork.PortalLink p) {
		List<Double> d = p.data();
		if (d.size() < 9) {
			return;
		}
		for (Double x : d) {
			if (x == null || !Double.isFinite(x)) {
				return;
			}
		}
		if (LINKS.size() > 256 && !LINKS.containsKey(p.view())) {
			return;
		}
		LINKS.put(p.view(), new Link(p.view(), new Vec3(d.get(0), d.get(1), d.get(2)), d.get(3).floatValue(),
				new Vec3(d.get(4), d.get(5), d.get(6)), d.get(7).floatValue(), d.get(8), p.flags(), System.currentTimeMillis()));
	}

	/**
	 * The portal (of the Portal ability) a look meets first within max blocks: its view id in out[0] and the distance in out[1], or
	 * false. The same oval test as the server's (Zones.ovalHit).
	 */
	public static boolean aimed(Vec3 eye, Vec3 dir, double max, double[] out) {
		boolean found = false;
		double best = max;
		long now = System.currentTimeMillis();
		for (Link l : LINKS.values()) {
			if (now - l.seen > 3000) {
				continue; // a portal no longer sent is gone
			}
			boolean flat = (l.flags & OWN_FLAT) != 0;
			Vec3 n = flat ? new Vec3(0, 1, 0) : Vec3.directionFromRotation(0, l.aYaw);
			double t = dev.enderskills.logic.Zones.ovalHit(l.a, n, flat, l.radius, eye, dir);
			if (t >= 0 && t <= best) {
				best = t;
				out[0] = l.view;
				out[1] = t;
				found = true;
			}
		}
		return found;
	}

	public static void reset() {
		LINKS.clear();
		DRAWN.clear();
		READY.clear();
		PREV.clear();
		capturing = null;
		hiddenExit = null;
	}

	/** While the world is drawn for a portal: the picture it goes into (the game's own screen picture otherwise). */
	public static RenderTarget capturing() {
		return capturing;
	}

	/** The far portal is not drawn in its own view (the camera stands right behind it). */
	public static boolean hidden(Vec3 portalBase) {
		return hiddenExit != null && portalBase.distanceToSqr(hiddenExit) < 0.25;
	}

	/** This portal is entered only from its front (as its server said); not known yet = the local setting. */
	public static boolean frontOnly(int view) {
		Link l = LINKS.get(view);
		return l != null ? (l.flags & OWN_MOUNT) != 0 : dev.enderskills.data.EsSettings.get().portalFrontOnly;
	}

	/** The oval of this portal is being drawn now (called by the portal's drawing). */
	public static void mark(int view) {
		if (capturing == null) {
			DRAWN.put(view, frame);
		}
	}

	/**
	 * The live picture for this portal this frame, or null (then the usual look). Inside a portal's view: the picture of the frame before
	 * (never the one being drawn), so portals seen through portals are live too, one inside the other, at no cost.
	 */
	public static Identifier texture(int view) {
		Slot s = capturing != null ? PREV.get(view) : READY.get(view);
		return s != null && s.target != capturing ? s.id : null;
	}

	/** The farthest a portal still shows the mirror (blocks): the setting, never more than 200. */
	public static double mirrorRange() {
		return Math.max(4, Math.min(200, EsSettings.get().livePortalNear));
	}

	/**
	 * The portal at this distance (blocks, from the camera) is in "mirror mode": it shows only its front (the live view of the other side),
	 * its sides and back are invisible. False when mirrors are off (Low level, option off, shader pack, error) or the portal is farther than the
	 * mirror reaches: then it is the plain 3D galaxy portal, which costs nothing.
	 */
	public static boolean mirrorMode(double distance) {
		return !broken && EsSettings.get().livePortals && dev.enderskills.logic.Quality.livePortals() && !shaderPackOn() && distance <= mirrorRange();
	}

	/** True while the world is being drawn for a portal's view. */
	public static boolean inView() {
		return capturing != null;
	}

	/** True while another dimension (the remote world) is being drawn for a portal's view. */
	public static boolean inRemoteView() {
		return capturing != null && remoteNow;
	}

	private static boolean shaderPackOn() {
		long now = System.nanoTime();
		if (shaderCheckAt == 0 || now - shaderCheckAt > 1_000_000_000L) {
			shaderCheckAt = now;
			try {
				Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
				Object instance = api.getMethod("getInstance").invoke(null);
				shaderPack = (Boolean) api.getMethod("isShaderPackInUse").invoke(instance);
			} catch (Throwable t) {
				shaderPack = false;
			}
		}
		return shaderPack;
	}

	private static Vec3 facing(float yaw) {
		return Vec3.directionFromRotation(0, yaw);
	}

	/** Turns a vector around the vertical by an angle in degrees, the way a player's yaw turns. */
	private static Vec3 turn(Vec3 v, double degrees) {
		double r = Math.toRadians(degrees);
		double c = Math.cos(r);
		double s = Math.sin(r);
		return new Vec3(v.x * c - v.z * s, v.y, v.x * s + v.z * c);
	}

	private static boolean usable(Link l, long now) {
		return ((l.flags & SAME_DIM) != 0 || remote(l)) && (l.flags & EXIT_KNOWN) != 0 && (l.flags & (OWN_FLAT | EXIT_FLAT)) == 0
				&& now - l.seen < 3000;
	}

	/** A portal to another dimension whose far side is the remote world held now (step P4): drawn by that world's own renderer. */
	private static boolean remote(Link l) {
		return (l.flags & SAME_DIM) == 0 && dev.enderskills.client.remote.RemoteWorldClient.covers(l.b, false);
	}

	/** The camera behind the far portal: where you stand and look, carried from this portal to the other one (as you would come out). */
	private static View view(Link l, Vec3 cam, float yaw) {
		Vec3 na = facing(l.aYaw);
		double side = (cam.x - l.a.x) * na.x + (cam.z - l.a.z) * na.z >= 0 ? 1.0 : -1.0;
		if ((l.flags & OWN_MOUNT) != 0) {
			if (side < 0) {
				return null; // a portal on a wall is closed from behind
			}
			side = 1.0;
		}
		double out = (l.flags & EXIT_MOUNT) != 0 ? 1.0 : side;
		// walking in along -side * na you come out along out * nb: the turn maps na onto -side * out * nb
		double k = -side * out;
		double delta = l.bYaw + (k < 0 ? 180.0 : 0.0) - l.aYaw;
		Vec3 pos = l.b.add(turn(cam.subtract(l.a), delta));
		Vec3 nb = facing(l.bYaw);
		double dv = (pos.x - l.b.x) * nb.x + (pos.z - l.b.z) * nb.z;
		Vec3 away = dv > 0 ? nb.scale(-1) : nb; // from the camera into what it should see
		return new View(pos, (float) (yaw + delta), l.b, away);
	}

	/** The projection with its near plane moved onto the far portal: what stands behind it (a wall it hangs on) is cut away. */
	private static Matrix4f oblique(Matrix4f proj, Matrix4f rot, Vec3 cam, View v) {
		Matrix4f m = new Matrix4f(proj);
		Vector3f n = rot.transformDirection(new Vector3f((float) v.planeNormal.x, (float) v.planeNormal.y, (float) v.planeNormal.z));
		Vector3f p = rot.transformPosition(new Vector3f((float) (v.planePoint.x - cam.x), (float) (v.planePoint.y - cam.y),
				(float) (v.planePoint.z - cam.z)));
		float d = -n.dot(p);
		if (d > -0.05F) {
			return m; // the camera is (almost) on the plane: nothing to cut
		}
		Vector4f c = new Vector4f(n.x, n.y, n.z, d);
		Matrix4f inv = new Matrix4f(m).invert();
		Vector4f q = inv.transform(new Vector4f(Math.signum(c.x), Math.signum(c.y), 1F, 1F));
		float dot = c.dot(q);
		if (Math.abs(dot) < 1.0E-6F || !Float.isFinite(dot)) {
			return m;
		}
		c.mul(2F / dot);
		Vector4f row3 = m.getRow(3, new Vector4f());
		m.setRow(2, c.sub(row3));
		return m;
	}

	private static List<Link> choose(Camera camera, Matrix4f proj) {
		long now = System.currentTimeMillis();
		Vec3 cam = camera.position();
		// a mirror only up close: farther away the portal shows its galaxy and no world is drawn for it
		double far = mirrorRange();
		VIA_REMOTE.clear();
		List<Link> out = new ArrayList<>();
		LINKS.values().removeIf(l -> now - l.seen > 10_000);
		net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
		Matrix4f rot = new Matrix4f().rotation(camera.rotation().conjugate(new Quaternionf()));
		float tx = 1F / Math.max(1.0E-4F, Math.abs(proj.m00()));
		float ty = 1F / Math.max(1.0E-4F, Math.abs(proj.m11()));
		for (Link l : LINKS.values()) {
			Long drawn = DRAWN.get(l.view);
			if ((l.flags & SAME_DIM) == 0) {
				explain(l, now, drawn); // step P4 test: why a portal to another dimension is (not) drawn live, in the log
			}
			if (!usable(l, now) || drawn == null || frame - drawn > 2) {
				continue;
			}
			// the far side must be in the chunks your game has: beyond your render distance there is nothing to draw, and the portal
			// would show an empty sky (it looked invisible). Then it keeps the usual picture, and no world is drawn for nothing
			boolean other = (l.flags & SAME_DIM) == 0; // another dimension: its chunks were checked by remote(l) in usable(l)
			// the far side must also be well inside your render distance: past its edge only coarse far-terrain pictures (Voxy) are
			// there, and the view looked pixelated. Then the remote world of the far portal (only the place around it), or the galaxy
			double reach = Math.max(1, Minecraft.getInstance().options.getEffectiveRenderDistance() - 2) * 16.0;
			boolean here = other || (level != null && level.getChunkSource().hasChunk(net.minecraft.core.SectionPos.blockToSectionCoord(l.b.x),
					net.minecraft.core.SectionPos.blockToSectionCoord(l.b.z)) && Math.abs(l.b.x - cam.x) <= reach && Math.abs(l.b.z - cam.z) <= reach);
			boolean viaRemote = other || !here;
			if (!here && !dev.enderskills.client.remote.RemoteWorldClient.covers(l.b, true)) {
				continue;
			}
			double ry = Math.max(1.1, Math.min(l.radius, 2.2));
			double rx = Math.max(0.6, l.radius);
			Vec3 mid = l.a.add(0, ry + 0.02, 0).subtract(cam);
			if (mid.length() > far) {
				continue; // too far
			}
			// on the screen at all? (a portal beside or behind you is not drawn, so its view is not needed either)
			Vector3f v = rot.transformPosition(new Vector3f((float) mid.x, (float) mid.y, (float) mid.z));
			float depth = -v.z;
			float margin = (float) Math.max(rx, ry) * 1.2F;
			if (depth < -margin || Math.abs(v.x) - margin > tx * Math.max(0F, depth) || Math.abs(v.y) - margin > ty * Math.max(0F, depth)) {
				continue;
			}
			out.add(l);
			if (viaRemote) {
				VIA_REMOTE.add(l.view);
			}
		}
		out.sort((x, y) -> Double.compare(x.a.distanceToSqr(cam), y.a.distanceToSqr(cam)));
		int max = Math.max(1, Math.min(3, dev.enderskills.logic.Quality.livePortalMax(EsSettings.get().livePortalCount)));
		return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
	}

	/** Last reason written for each portal to another dimension, so the log gets one line per change (not one per frame). */
	private static final Map<Integer, String> EXPLAINED = new HashMap<>();

	private static void explain(Link l, long now, Long drawn) {
		String why;
		if ((l.flags & EXIT_KNOWN) == 0) {
			why = "its far portal is not known to the server";
		} else if ((l.flags & (OWN_FLAT | EXIT_FLAT)) != 0) {
			why = "one of its ends lies flat (floor or ceiling)";
		} else if (now - l.seen >= 3000) {
			why = "no news from the server for 3 s";
		} else if (!dev.enderskills.client.remote.RemoteWorldClient.covers(l.b, false)) {
			why = dev.enderskills.client.remote.RemoteWorldClient.describe(l.b);
		} else if (drawn == null || frame - drawn > 2) {
			why = "its oval was not drawn lately (off the screen or too far)";
		} else {
			why = "ready";
		}
		if (!why.equals(EXPLAINED.put(l.view, why))) {
			LOG.info("Ender Skills remote world: portal to another dimension (far end {} {} {}): {}", Math.round(l.b.x), Math.round(l.b.y),
					Math.round(l.b.z), why);
		}
	}

	private static Slot slot(int i, int w, int h) {
		while (SLOTS.size() <= i) {
			int k = SLOTS.size();
			SLOTS.add(new Slot((k / 2) + ((k & 1) == 0 ? "a" : "b"), w, h));
		}
		Slot s = SLOTS.get(i);
		if (s.target.width != w || s.target.height != h) {
			s.target.resize(w, h);
		}
		return s;
	}

	/** Called right before the game draws the world (with what it is about to draw it with). */
	public static void beforeLevel(GameRenderer gameRenderer, LevelRenderer levelRenderer, GraphicsResourceAllocator pool, DeltaTracker delta,
			Camera camera, Matrix4f proj, Matrix4f cull, GpuBufferSlice fog, Vector4f fogColor, boolean sky) {
		frame++;
		Map<Integer, Slot> old = PREV;
		PREV = READY; // what was made last frame is what the portals inside this frame's views show
		READY = old;
		READY.clear();
		if (capturing != null || LINKS.isEmpty()) {
			return;
		}
		String off = broken ? "live portals were switched off after an error"
				: !EsSettings.get().livePortals ? "the option live portals is off"
				: !dev.enderskills.logic.Quality.livePortals() ? "the graphics level is Low"
				: shaderPackOn() ? "a shader pack is on" : null;
		if (!java.util.Objects.equals(off, offReason)) {
			offReason = off;
			if (off != null) {
				LOG.info("Ender Skills: live portals are not drawn now: {}", off);
			}
		}
		if (off != null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null || !camera.isInitialized() || levelRenderer.getCapturedFrustum() != null) {
			return;
		}
		List<Link> pick = choose(camera, proj);
		if (pick.isEmpty()) {
			return;
		}
		RenderTarget main = mc.getMainRenderTarget();
		float partial = delta.getGameTimeDeltaPartialTick(true);
		CameraAccessor access = (CameraAccessor) camera;
		Vec3 pos0 = camera.position();
		float yaw0 = camera.yRot();
		float pitch0 = camera.xRot();
		boolean detached0 = camera.isDetached();
		Quaternionf rot0 = new Quaternionf(camera.rotation());
		Vector3f forwards0 = new Vector3f(access.enderskills$forwards());
		Vector3f up0 = new Vector3f(access.enderskills$up());
		Vector3f left0 = new Vector3f(access.enderskills$left());
		GpuBufferSlice proj0 = RenderSystem.getProjectionMatrixBuffer();
		ProjectionType type0 = RenderSystem.getProjectionType();
		try {
			for (int i = 0; i < pick.size(); i++) {
				Link l = pick.get(i);
				View v = view(l, pos0, yaw0);
				if (v == null) {
					continue;
				}
				// a lighter picture: drawn at a part of the screen's resolution (the portal reads it by screen position, any size fits)
				double scale = Math.max(25, Math.min(100, EsSettings.get().livePortalResolution)) / 100.0;
				Slot s = slot(i * 2 + (int) (frame & 1), Math.max(1, (int) (main.width * scale)), Math.max(1, (int) (main.height * scale)));
				access.enderskills$setRotation(v.yaw, pitch0);
				access.enderskills$setPosition(v.pos);
				access.enderskills$setDetached(true); // so you see yourself through it
				((GameRendererAccessor) gameRenderer).enderskills$extractCamera(partial);
				Matrix4f rot = new Matrix4f().rotation(camera.rotation().conjugate(new Quaternionf()));
				Matrix4f clipped = oblique(proj, rot, v.pos, v);
				if (projection == null) {
					projection = new PerspectiveProjectionMatrixBuffer("enderskills live portal");
				}
				RenderSystem.setProjectionMatrix(projection.getBuffer(clipped), ProjectionType.PERSPECTIVE);
				// the same dimension: the game's own renderer; another one: the remote world's own renderer (step P4)
				boolean other = VIA_REMOTE.contains(l.view);
				LevelRenderer drawer = other ? dev.enderskills.client.remote.RemoteWorldClient.renderer() : levelRenderer;
				if (drawer == null) {
					continue;
				}
				capturing = s.target;
				hiddenExit = l.b;
				remoteNow = other;
				// Voxy would take this camera for the main world's far terrain (flicker, clashing requests): kept out while drawing
				Object voxy = dev.enderskills.client.remote.VoxyGuard.hideMain(levelRenderer);
				try {
					drawer.renderLevel(pool, delta, false, camera, rot, clipped, cull, fog, fogColor, sky);
				} catch (Throwable t) {
					if (!other) {
						throw t;
					}
					// only the other dimension's view is given up: live portals in this dimension go on
					dev.enderskills.client.remote.RemoteWorldClient.disableRender("drawing the remote world failed", t);
					continue;
				} finally {
					dev.enderskills.client.remote.VoxyGuard.restoreMain(levelRenderer, voxy);
					capturing = null;
					hiddenExit = null;
					remoteNow = false;
				}
				if (other && !loggedRemoteDraw) {
					loggedRemoteDraw = true;
					LOG.info("Ender Skills remote world: drawn live through the portal for the first time");
					statsAt = System.currentTimeMillis() + 5000;
				}
				if (other && statsAt > 0 && System.currentTimeMillis() > statsAt) {
					// what the far side's renderer really holds after a few seconds (sections built and drawn): tells whether its terrain is there
					statsAt = 0;
					LOG.info("Ender Skills remote world: far side after 5 s: {} | {}", drawer.getSectionStatistics(), drawer.getEntityStatistics());
				}
				s.texture.use(s.target);
				READY.put(l.view, s);
			}
		} catch (Throwable t) {
			broken = true;
			READY.clear();
			LOG.error("Ender Skills: live portals turned off after an error (the portals show the usual picture now)", t);
		} finally {
			capturing = null;
			hiddenExit = null;
			access.enderskills$setRotation(yaw0, pitch0);
			access.enderskills$setPosition(pos0);
			access.enderskills$setDetached(detached0);
			camera.rotation().set(rot0);
			access.enderskills$forwards().set(forwards0);
			access.enderskills$up().set(up0);
			access.enderskills$left().set(left0);
			try {
				((GameRendererAccessor) gameRenderer).enderskills$extractCamera(partial);
			} catch (Throwable t) {
				broken = true;
			}
			RenderSystem.setProjectionMatrix(proj0, type0);
		}
	}
}
