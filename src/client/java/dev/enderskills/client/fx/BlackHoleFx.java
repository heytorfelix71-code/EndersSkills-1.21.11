package dev.enderskills.client.fx;

import org.joml.Matrix4f;

import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.world.phys.Vec3;

/**
 * A black hole that looks like the real thing: a perfectly black event horizon, a bright photon ring, a tilted accretion
 * disk that glows from white-hot to deep red and swirls (one side brighter), the gravitational lens that bends its far side
 * over the top and under the bottom of the hole, blue-white jets and a hot halo. Everything is drawn with colored quads
 * (additive for the light, opaque black for the horizon), positions relative to the camera.
 */
public final class BlackHoleFx {
	/** Disk colors from the inner edge to the outer one: white-hot, yellow, orange, red, deep red. */
	private static final int[] STOPS = {0xFFFFF2, 0xFFF0A0, 0xFFC040, 0xFF8418, 0xC8421A, 0x5A1E14};

	private BlackHoleFx() {
	}

	private interface Shade {
		int at(double t, double angle);
	}

	private static int grad(double t) {
		double x = Math.max(0.0, Math.min(1.0, t)) * (STOPS.length - 1);
		int i = Math.min(STOPS.length - 2, (int) x);
		double f = x - i;
		int a = STOPS[i];
		int b = STOPS[i + 1];
		int r = (int) ((a >> 16 & 255) * (1 - f) + (b >> 16 & 255) * f);
		int g = (int) ((a >> 8 & 255) * (1 - f) + (b >> 8 & 255) * f);
		int bl = (int) ((a & 255) * (1 - f) + (b & 255) * f);
		return r << 16 | g << 8 | bl;
	}

	private static void vert(VertexConsumer vc, Matrix4f m, Vec3 p, int argb) {
		vc.addVertex(m, (float) p.x, (float) p.y, (float) p.z).setColor(argb);
	}

	private static Vec3 at(Vec3 c, Vec3 u, Vec3 v, double r, double angle) {
		return c.add(u.scale(Math.cos(angle) * r)).add(v.scale(Math.sin(angle) * r));
	}

	/**
	 * A flat ring in the plane (u, v). With hideAxis set, the parts that are behind the black center as seen from the camera
	 * (the camera is at the origin) are not drawn: the horizon covers them.
	 */
	private static void annulus(VertexConsumer vc, Matrix4f m, Vec3 c, Vec3 u, Vec3 v, double rIn, double rOut, int rings, int segs,
			Vec3 hideAxis, double hideRadius, Shade shade) {
		for (int i = 0; i < rings; i++) {
			double t0 = i / (double) rings;
			double t1 = (i + 1) / (double) rings;
			double r0 = rIn + (rOut - rIn) * Math.pow(t0, 1.5);
			double r1 = rIn + (rOut - rIn) * Math.pow(t1, 1.5);
			for (int j = 0; j < segs; j++) {
				double a0 = Math.PI * 2 * j / segs;
				double a1 = Math.PI * 2 * (j + 1) / segs;
				Vec3 p00 = at(c, u, v, r0, a0);
				Vec3 p10 = at(c, u, v, r1, a0);
				Vec3 p11 = at(c, u, v, r1, a1);
				Vec3 p01 = at(c, u, v, r0, a1);
				if (hideAxis != null) {
					Vec3 mid = p00.add(p11).scale(0.5).subtract(c);
					double along = mid.dot(hideAxis);
					if (along > 0 && mid.subtract(hideAxis.scale(along)).length() < hideRadius) {
						continue;
					}
				}
				vert(vc, m, p00, shade.at(t0, a0));
				vert(vc, m, p10, shade.at(t1, a0));
				vert(vc, m, p11, shade.at(t1, a1));
				vert(vc, m, p01, shade.at(t0, a1));
			}
		}
	}

	/** Part of a ring in the plane (u, v), from angle a0 to a1, with its radii changing along the way (the bent image of the disk). */
	private static void arc(VertexConsumer vc, Matrix4f m, Vec3 c, Vec3 u, Vec3 v, double a0, double a1, int rings, int segs,
			java.util.function.DoubleUnaryOperator rIn, java.util.function.DoubleUnaryOperator rOut, Shade shade) {
		for (int j = 0; j < segs; j++) {
			double b0 = a0 + (a1 - a0) * j / segs;
			double b1 = a0 + (a1 - a0) * (j + 1) / segs;
			for (int i = 0; i < rings; i++) {
				double t0 = i / (double) rings;
				double t1 = (i + 1) / (double) rings;
				double r00 = rIn.applyAsDouble(b0) + (rOut.applyAsDouble(b0) - rIn.applyAsDouble(b0)) * t0;
				double r10 = rIn.applyAsDouble(b0) + (rOut.applyAsDouble(b0) - rIn.applyAsDouble(b0)) * t1;
				double r11 = rIn.applyAsDouble(b1) + (rOut.applyAsDouble(b1) - rIn.applyAsDouble(b1)) * t1;
				double r01 = rIn.applyAsDouble(b1) + (rOut.applyAsDouble(b1) - rIn.applyAsDouble(b1)) * t0;
				vert(vc, m, at(c, u, v, r00, b0), shade.at(t0, b0));
				vert(vc, m, at(c, u, v, r10, b0), shade.at(t1, b0));
				vert(vc, m, at(c, u, v, r11, b1), shade.at(t1, b1));
				vert(vc, m, at(c, u, v, r01, b1), shade.at(t0, b1));
			}
		}
	}

	private static void ribbon(VertexConsumer vc, Matrix4f m, Vec3 p0, Vec3 p1, Vec3 side, double w0, double w1, int c0, int c1) {
		vert(vc, m, p0.subtract(side.scale(w0)), c0);
		vert(vc, m, p0.add(side.scale(w0)), c0);
		vert(vc, m, p1.add(side.scale(w1)), c1);
		vert(vc, m, p1.subtract(side.scale(w1)), c1);
	}

	/**
	 * @param glow   additive colored quads (RenderTypes.lightning)
	 * @param dark   opaque black quads, replayed before the glow (RenderTypes.debugQuads)
	 * @param radius the radius of the whole hole (the accretion disk reaches it)
	 */
	public static void draw(VertexConsumer glow, VertexConsumer dark, Matrix4f m, double cx, double cy, double cz, double radius,
			double time, float fade, float grow) {
		double core = Math.max(0.8, radius * 0.3) * grow * (1 + 0.015 * Math.sin(time * 0.3));
		if (core < 0.05 || fade <= 0.01F) {
			return;
		}
		float a = Math.min(1F, fade);
		Vec3 c = new Vec3(cx, cy, cz);
		double dist = Math.max(1.0E-3, c.length());
		Vec3 axis = c.scale(1.0 / dist);
		Vec3 right = axis.cross(new Vec3(0, 1, 0));
		if (right.lengthSqr() < 1.0E-6) {
			right = new Vec3(1, 0, 0);
		}
		right = right.normalize();
		Vec3 up = right.cross(axis).normalize();

		// 1. the event horizon: perfectly black, with only a faint warm halo around everything
		FxDraw.sphere(dark, m, cx, cy, cz, core, 0xFF000000, 28);
		FxDraw.sphere(glow, m, cx, cy, cz, core * 4.2, FxDraw.argb(0xFF5A10, 0.012F * a), 14);
		FxDraw.sphere(glow, m, cx, cy, cz, core * 2.8, FxDraw.argb(0xFF8A24, 0.022F * a), 16);
		FxDraw.sphere(glow, m, cx, cy, cz, core * 1.8, FxDraw.argb(0xFFC060, 0.030F * a), 16);

		// 2. the accretion disk: a wide, thin band almost edge-on (like the reference pictures), white-hot at the inside fading to orange and
		// brown outside, streaked with fine concentric filaments, much brighter on the side that comes towards you, hidden behind the horizon
		double incl = Math.toRadians(74); // almost edge-on, a little open
		double roll = Math.toRadians(24); // the band leans across the screen
		Vec3 n = up.scale(Math.sin(incl) * Math.cos(roll)).add(right.scale(Math.sin(incl) * Math.sin(roll))).add(axis.scale(Math.cos(incl))).normalize();
		Vec3 u = n.cross(axis).normalize();
		Vec3 v = n.cross(u).normalize();
		double inner = core * 1.15;
		double outer = core * 7.0;
		annulus(glow, m, c, u, v, inner, outer, 44, 170, axis, core * 1.02, (t, ang) -> {
			double spin = time * 0.04 / (0.2 + t); // the inside turns faster than the outside
			double filaments = 0.5 + 0.5 * Math.sin(t * 150 + 2.5 * Math.sin((ang + spin) * 2) - time * 0.15);
			double swirl = 0.5 + 0.5 * Math.sin((ang + spin) * 3 + Math.sqrt(t) * 12);
			double doppler = 0.40 + 0.60 * (0.5 + 0.5 * Math.cos(ang - 0.7)); // one side brighter
			double light = (0.30 + 0.35 * filaments + 0.25 * swirl) * doppler * Math.pow(1 - t, 0.8) + 0.55 * Math.pow(1 - t, 7);
			return FxDraw.argb(grad(Math.pow(t, 0.7)), (float) Math.min(1.0, light * 1.25) * a);
		});

		// 3. the gravitational lens (the picture always faces you): a thin, very bright photon ring right at the edge of the horizon, the far side
		// of the disk bent OVER the top of the hole (large and bright) and UNDER the bottom (smaller and fainter)
		annulus(glow, m, c, right, up, core * 1.0, core * 1.045, 2, 128, null, 0,
				(t, ang) -> FxDraw.argb(0xFFFFFF, (float) (0.9 + 0.1 * Math.cos(ang - 0.7)) * a));
		Shade bent = (t, ang) -> {
			double doppler = 0.35 + 0.65 * (0.5 + 0.5 * Math.cos(ang - 0.7));
			double filaments = 0.6 + 0.4 * Math.sin(t * 60 + ang * 4 - time * 0.2);
			return FxDraw.argb(grad(0.04 + 0.6 * t), (float) (Math.pow(1 - t, 1.25) * 1.0 * doppler * filaments) * a);
		};
		// over the top: from the left end of the disk to the right end, swelling in the middle
		arc(glow, m, c, right, up, 0.0, Math.PI, 14, 120, ang -> core * 1.05,
				ang -> core * (1.7 + 1.1 * Math.sin(ang)), bent);
		// under the bottom: the same, smaller
		arc(glow, m, c, right, up, Math.PI, Math.PI * 2, 10, 100, ang -> core * 1.05,
				ang -> core * (1.6 + 0.7 * Math.sin(ang - Math.PI)), (t, ang) -> {
					double doppler = 0.3 + 0.7 * (0.5 + 0.5 * Math.cos(ang - 0.7));
					return FxDraw.argb(grad(0.08 + 0.6 * t), (float) (Math.pow(1 - t, 1.3) * 0.8 * doppler) * a);
				});

		// 4. the jets along the spin axis (the white line under the hole, and the one above it): they give the black hole its presence
		Vec3 side1 = n.cross(axis);
		if (side1.lengthSqr() < 1.0E-6) {
			side1 = right;
		}
		side1 = side1.normalize();
		Vec3 side2 = n.cross(side1).normalize();
		int steps = 14;
		for (int sign = -1; sign <= 1; sign += 2) {
			for (int k = 0; k < steps; k++) {
				double t0 = k / (double) steps;
				double t1 = (k + 1) / (double) steps;
				Vec3 p0 = c.add(n.scale(sign * (core + core * 6.5 * t0)));
				Vec3 p1 = c.add(n.scale(sign * (core + core * 6.5 * t1)));
				double w0 = core * (0.07 + 0.22 * t0);
				double w1 = core * (0.07 + 0.22 * t1);
				float a0 = (float) (Math.pow(1 - t0, 1.4) * 0.65) * a;
				float a1 = (float) (Math.pow(1 - t1, 1.4) * 0.65) * a;
				ribbon(glow, m, p0, p1, side1, w0, w1, FxDraw.argb(0xEAF2FF, a0), FxDraw.argb(0xEAF2FF, a1));
				ribbon(glow, m, p0, p1, side2, w0, w1, FxDraw.argb(0xEAF2FF, a0), FxDraw.argb(0xEAF2FF, a1));
			}
		}
	}
}
