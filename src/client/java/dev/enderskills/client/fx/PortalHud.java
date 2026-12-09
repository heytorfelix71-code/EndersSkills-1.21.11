package dev.enderskills.client.fx;

import java.util.ArrayList;
import java.util.List;

import org.joml.Matrix4f;
import org.joml.Vector4f;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import dev.enderskills.EnderSkills;
import dev.enderskills.data.EsSettings;

/**
 * The guaranteed portal picture. A shader pack can turn the portal's world faces transparent, white or invisible (it takes over how
 * entity-like shapes are drawn). This draws the same picture (the other side as traced by the server, or the purple galaxy) on the
 * screen layer instead, which a shader pack never touches: each standing portal is projected on the screen with the very matrices the
 * world was drawn with, and filled with thin vertical strips of the picture. A portal behind a wall is not drawn (a few sight lines
 * from the eye decide), and a mob or a block in front of it cannot cover it (the price of a screen layer).
 */
public final class PortalHud {
	public static final Identifier GALAXY = EnderSkills.id("textures/fx/galaxy.png");

	private record Item(Vec3 center, Vec3 t, Vec3 up, double rx, double ry, Identifier texture, int rim, long riftSeed, double time, float alpha) {
	}

	private static final List<Item> ITEMS = new ArrayList<>();
	private static final Matrix4f MODEL_VIEW = new Matrix4f();
	private static final Matrix4f PROJECTION = new Matrix4f();
	private static Vec3 camera = Vec3.ZERO;
	private static boolean captured;
	/** Any error switches the layer off until the game restarts (the world faces stay). */
	private static boolean broken;

	private PortalHud() {
	}

	/** Whether the portals are drawn this way now. */
	public static boolean active() {
		if (broken) {
			return false;
		}
		EsSettings.PortalHud mode = EsSettings.get().portalHud;
		return mode == EsSettings.PortalHud.ALWAYS || mode == EsSettings.PortalHud.AUTO && FxDraw.compat();
	}

	/** The matrices of the frame (called right before the world is drawn). */
	public static void capture(Vec3 cameraPos, Matrix4f modelView, Matrix4f projection) {
		camera = cameraPos;
		MODEL_VIEW.set(modelView);
		PROJECTION.set(projection);
		captured = true;
	}

	/** A standing portal to draw this frame; center is a world position, t the way along its width, up the way along its height. */
	static void submit(Vec3 center, Vec3 t, Vec3 up, double rx, double ry, Identifier texture, int rim, long riftSeed, double time, float alpha) {
		if (ITEMS.size() < 8) {
			ITEMS.add(new Item(center, t, up, rx, ry, texture, rim, riftSeed, time, alpha));
		}
	}

	/** The screen layer: draws what the world pass handed in. */
	public static void render(GuiGraphics g, DeltaTracker delta) {
		List<Item> items = List.copyOf(ITEMS);
		ITEMS.clear();
		if (items.isEmpty() || !captured || broken) {
			return;
		}
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc.level == null || mc.player == null || mc.options.hideGui) {
				return;
			}
			Vec3 eye = camera;
			for (Item it : items) {
				if (eye.distanceTo(it.center) < 0.9 || eye.distanceTo(it.center) > 96 || !visible(mc, eye, it)) {
					continue;
				}
				draw(g, it);
			}
		} catch (RuntimeException ex) {
			broken = true;
			org.slf4j.LoggerFactory.getLogger("enderskills").warn("Portal screen layer turned off after an error", ex);
		}
	}

	/** At least 3 of 5 sight lines from the eye to the oval (middle and four points) reach it: it is not behind something. */
	private static boolean visible(Minecraft mc, Vec3 eye, Item it) {
		Vec3[] pts = {it.center, it.center.add(it.t.scale(it.rx * 0.6)), it.center.subtract(it.t.scale(it.rx * 0.6)),
				it.center.add(it.up.scale(it.ry * 0.6)), it.center.subtract(it.up.scale(it.ry * 0.6))};
		int seen = 0;
		for (Vec3 p : pts) {
			HitResult hit = mc.level.clip(new ClipContext(eye, p, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, mc.player));
			if (hit.getType() == HitResult.Type.MISS || hit.getLocation().distanceTo(p) < 0.7) {
				seen++;
			}
		}
		return seen >= 3;
	}

	private static double[] project(Vec3 p, int w, int h) {
		Vector4f v = new Vector4f((float) (p.x - camera.x), (float) (p.y - camera.y), (float) (p.z - camera.z), 1F);
		MODEL_VIEW.transform(v);
		PROJECTION.transform(v);
		if (v.w <= 0.05F) {
			return null;
		}
		return new double[] {(v.x / v.w * 0.5 + 0.5) * w, (0.5 - v.y / v.w * 0.5) * h};
	}

	private static void draw(GuiGraphics g, Item it) {
		int w = g.guiWidth();
		int h = g.guiHeight();
		// the outline: an oval, or the dimensional rift of the High level (the same corners the world faces use)
		boolean rift = it.riftSeed != 0L;
		double[] rad = rift ? Rift.radii(it.riftSeed, it.time) : null;
		double reach = rift ? 1.2 : 1.0;
		int cols = rift ? 34 : 28;
		for (int i = 0; i < cols; i++) {
			double x0 = -reach + 2.0 * reach * i / cols;
			double x1 = -reach + 2.0 * reach * (i + 1) / cols;
			double xm = (x0 + x1) * 0.5;
			double low;
			double high;
			if (rift) {
				double[] span = Rift.span(rad, xm);
				if (span == null) {
					continue;
				}
				low = span[0];
				high = span[1];
			} else {
				high = Math.sqrt(Math.max(0.0, 1.0 - xm * xm));
				low = -high;
			}
			Vec3 col = it.center.add(it.t.scale(xm * it.rx));
			double[] top = project(col.add(it.up.scale(high * it.ry)), w, h);
			double[] bottom = project(col.add(it.up.scale(low * it.ry)), w, h);
			double[] l = project(it.center.add(it.t.scale(x0 * it.rx)), w, h);
			double[] r = project(it.center.add(it.t.scale(x1 * it.rx)), w, h);
			if (top == null || bottom == null || l == null || r == null) {
				continue;
			}
			boolean flipped = r[0] < l[0];
			int left = (int) Math.floor(Math.min(l[0], r[0]));
			int right = Math.max(left + 1, (int) Math.ceil(Math.max(l[0], r[0])));
			int yTop = (int) Math.floor(Math.min(top[1], bottom[1]));
			int yBottom = Math.max(yTop + 1, (int) Math.ceil(Math.max(top[1], bottom[1])));
			if (right < 0 || left > w || yBottom < 0 || yTop > h) {
				continue;
			}
			float u0 = (float) Math.max(0.0, Math.min(1.0, 0.5 + 0.5 * x0));
			float u1 = (float) Math.max(0.0, Math.min(1.0, 0.5 + 0.5 * x1));
			float uLeft = flipped ? 1F - u1 : u0;
			float uRight = flipped ? 1F - u0 : u1;
			float vTop = (float) Math.max(0.0, Math.min(1.0, 0.5 - 0.5 * high));
			float vBottom = (float) Math.max(0.0, Math.min(1.0, 0.5 - 0.5 * low));
			if (it.alpha >= 0.99F) {
				g.blit(it.texture, left, yTop, right, yBottom, uLeft, uRight, vTop, vBottom);
			} else {
				// fading (a portal opening or closing): the same strip, with its transparency; the uv go in as a region of a 65536-wide texture
				int sc = 65536;
				g.blit(RenderPipelines.GUI_TEXTURED, it.texture, left, yTop, uLeft * sc, vTop * sc, right - left, yBottom - yTop,
						Math.round((uRight - uLeft) * sc), Math.round((vBottom - vTop) * sc), sc, sc, ((int) (255F * it.alpha) << 24) | 0xFFFFFF);
			}
		}
		// the glowing edge
		int rim = (((int) (230F * Math.max(0F, Math.min(1F, it.alpha)))) << 24) | (it.rim & 0xFFFFFF);
		int dots = rift ? 96 : 48;
		for (int k = 0; k < dots; k++) {
			double a = Math.PI * 2 * k / dots;
			double kk = rift ? Rift.radiusAt(rad, a) : 1.0;
			double[] p = project(it.center.add(it.t.scale(Math.cos(a) * it.rx * kk)).add(it.up.scale(Math.sin(a) * it.ry * kk)), w, h);
			if (p != null) {
				int x = (int) p[0];
				int y = (int) p[1];
				g.fill(x - 1, y - 1, x + 2, y + 2, rim);
			}
		}
	}
}
