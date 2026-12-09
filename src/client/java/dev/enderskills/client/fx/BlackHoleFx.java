package dev.enderskills.client.fx;

import org.joml.Matrix4f;

import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.world.phys.Vec3;

/**
 * A celestial, frightening black hole that is a real 3D object: a perfectly black event horizon, a thin white-gold photon ring, a wide
 * accretion disk that lives in the WORLD (tilted, slowly turning: walk around it and you see it from above, from the side, from below)
 * glowing from white-gold through sky blue and violet to deep indigo with spiral arms and sparkling motes, the gravitational lens that
 * bends the far side of the disk over the top and under the bottom of the hole, long cyan-white jets along the spin axis, crackling violet
 * lightning around the horizon and a huge faint aura. Everything is colored quads (additive for the light, opaque black for the horizon),
 * with positions relative to the camera.
 */
public final class BlackHoleFx {
	/** Disk colors from the inner edge to the outer one: white, gold, sky blue, blue-violet, violet, deep indigo. */
	private static final int[] STOPS = {purple(0xFFFFFF, 0.11), purple(0xFFE8B0, 0.26), purple(0x9AD8FF, 0.34), purple(0x7A78FF, 0.2), 0xB24CFF, purple(0x3A1A8C, 0.12)};
	/** A faint touch of violet over a color (1.79.0): the disk keeps its colors but they lean a little purple. */
	private static int purple(int rgb, double amount) {
		int r = (int) ((rgb >> 16 & 255) * (1 - amount) + 0xA8 * amount);
		int g = (int) ((rgb >> 8 & 255) * (1 - amount) + 0x50 * amount);
		int b = (int) ((rgb & 255) * (1 - amount) + 0xFF * amount);
		return r << 16 | g << 8 | b;
	}
	/** Below the last level: the colors made from the skill's color (purple unless changed in the settings), from white to deep. */
	private static int[] palette(int rgb) {
		return new int[] {0xFFFFFF, mix(rgb, 0xFFFFFF, 0.7), mix(rgb, 0xFFFFFF, 0.35), rgb & 0xFFFFFF, mix(rgb, 0x000000, 0.35), mix(rgb, 0x000000, 0.65)};
	}

	private static int mix(int a, int b, double f) {
		int r = (int) ((a >> 16 & 255) * (1 - f) + (b >> 16 & 255) * f);
		int g = (int) ((a >> 8 & 255) * (1 - f) + (b >> 8 & 255) * f);
		int bl = (int) ((a & 255) * (1 - f) + (b & 255) * f);
		return r << 16 | g << 8 | bl;
	}
	/** The colors of the hole being drawn (draw() runs on the render thread only). */
	private static int[] stops = STOPS;

	private BlackHoleFx() {
	}

	/** How long (ticks) the hole takes to shrink away at the end of its life, just before the skill's cooldown starts (1.81.0). */
	public static final double SHRINK_TICKS = 16.0;

	/**
	 * The size multiplier of the closing animation: 1 while the hole lives, then a short, soft shrink (ease in and out) to 0 over the last
	 * SHRINK_TICKS ticks. Pass the ticks the hole still has left (fractional, with the partial tick).
	 */
	public static float shrink(double ticksLeft) {
		double x = Math.max(0.0, Math.min(1.0, ticksLeft / SHRINK_TICKS));
		return (float) (x * x * (3 - 2 * x));
	}

	private interface Shade {
		int at(double t, double angle);
	}

	private static int grad(double t) {
		double x = Math.max(0.0, Math.min(1.0, t)) * (stops.length - 1);
		int i = Math.min(stops.length - 2, (int) x);
		double f = x - i;
		int a = stops[i];
		int b = stops[i + 1];
		int r = (int) ((a >> 16 & 255) * (1 - f) + (b >> 16 & 255) * f);
		int g = (int) ((a >> 8 & 255) * (1 - f) + (b >> 8 & 255) * f);
		int bl = (int) ((a & 255) * (1 - f) + (b & 255) * f);
		return r << 16 | g << 8 | bl;
	}

	private static void vert(VertexConsumer vc, Matrix4f m, Vec3 p, int argb) {
		vc.addVertex(m, (float) p.x, (float) p.y, (float) p.z).setColor(argb);
	}

	private static void vertUv(VertexConsumer vc, Matrix4f m, Vec3 p, int argb, double r, double angle) {
		vc.addVertex(m, (float) p.x, (float) p.y, (float) p.z).setUv((float) (0.5 + 0.48 * r * Math.cos(angle)), (float) (0.5 + 0.48 * r * Math.sin(angle)))
				.setColor(argb);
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
				// texture coordinates around the ring (the galaxy on the purple hole; plain glow ignores them)
				vertUv(vc, m, p00, shade.at(t0, a0), r0 / rOut, a0);
				vertUv(vc, m, p10, shade.at(t1, a0), r1 / rOut, a0);
				vertUv(vc, m, p11, shade.at(t1, a1), r1 / rOut, a1);
				vertUv(vc, m, p01, shade.at(t0, a1), r0 / rOut, a1);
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

	/** A small square facing the camera (a spark). */
	private static void spark(VertexConsumer vc, Matrix4f m, Vec3 p, Vec3 right, Vec3 up, double s, int argb) {
		vert(vc, m, p.subtract(right.scale(s)).subtract(up.scale(s)), argb);
		vert(vc, m, p.add(right.scale(s)).subtract(up.scale(s)), argb);
		vert(vc, m, p.add(right.scale(s)).add(up.scale(s)), argb);
		vert(vc, m, p.subtract(right.scale(s)).add(up.scale(s)), argb);
	}

	private static double frac(double x) {
		return x - Math.floor(x);
	}

	/**
	 * @param glow   additive colored quads (RenderTypes.lightning)
	 * @param dark   opaque black quads, replayed before the glow (RenderTypes.debugQuads)
	 * @param tint   the skill's color (purple by default): the whole hole is drawn in its shades
	 * @param top    the last level: the hole keeps its original colors (black and white with shader packs)
	 * @param radius the radius of the whole hole (the accretion disk reaches it)
	 */
	public static void draw(VertexConsumer glow, VertexConsumer dark, int tint, boolean top, Matrix4f m, double cx, double cy, double cz,
			double radius, double time, float fade, float grow) {
		stops = top ? STOPS : palette(tint);
		try {
			drawHole(glow, dark, m, cx, cy, cz, radius, time, fade, grow);
		} finally {
			stops = STOPS;
		}
	}

	private static void drawHole(VertexConsumer glow, VertexConsumer dark, Matrix4f m, double cx, double cy, double cz, double radius, double time,
			float fade, float grow) {
		double core = Math.max(0.8, radius * 0.3) * grow * (1 + 0.015 * Math.sin(time * 0.3));
		if (core < 0.05 || fade <= 0.01F) {
			return;
		}
		float a = Math.min(1F, fade);
		// the black ball: a fifth bigger than the core the rest of the hole is sized by (1.82.0); what hugs it moves out with it
		double ball = core * 1.2;
		Vec3 c = new Vec3(cx, cy, cz);
		double dist = Math.max(1.0E-3, c.length());
		Vec3 axis = c.scale(1.0 / dist);
		Vec3 right = axis.cross(new Vec3(0, 1, 0));
		if (right.lengthSqr() < 1.0E-6) {
			right = new Vec3(1, 0, 0);
		}
		right = right.normalize();
		Vec3 up = right.cross(axis).normalize();

		// the disk lives in the world: tilted about 20 degrees, its axis slowly turning (so it really looks 3D from every side)
		double az = time * 0.004;
		double tilt = Math.toRadians(20);
		Vec3 n = new Vec3(Math.sin(tilt) * Math.cos(az), Math.cos(tilt), Math.sin(tilt) * Math.sin(az)).normalize();
		Vec3 u = n.cross(new Vec3(0, 0, 1));
		if (u.lengthSqr() < 1.0E-6) {
			u = new Vec3(1, 0, 0);
		}
		u = u.normalize();
		Vec3 v = n.cross(u).normalize();

		// 1. the event horizon: perfectly black, inside a huge faint aura of sky blue, violet and gold that swells like breathing
		double breath = 1.0 + 0.06 * Math.sin(time * 0.11);
		FxDraw.sphere(dark, m, cx, cy, cz, ball, 0xFF000000, 28); // pitch black, solid: nothing shows through
		FxDraw.sphere(glow, m, cx, cy, cz, core * 7.0 * breath, FxDraw.argb(grad(0.9), 0.008F * a), 14);
		FxDraw.sphere(glow, m, cx, cy, cz, core * 4.4 * breath, FxDraw.argb(grad(0.45), 0.014F * a), 16);
		FxDraw.sphere(glow, m, cx, cy, cz, core * 2.7, FxDraw.argb(grad(0.75), 0.022F * a), 16);
		FxDraw.sphere(glow, m, cx, cy, cz, core * 1.7, FxDraw.argb(grad(0.08), 0.03F * a), 16);

		// 2. the accretion disk: a thick, wide band of light that spins faster at the inside, with spiral arms and fine filaments, much
		// brighter on the side that comes towards you, hidden behind the horizon when the hole is in front of it. Three thin layers give it body.
		double inner = ball * 1.22;
		double outer = core * 8.6;
		Shade diskShade = (t, ang) -> {
			double spin = time * 0.05 / (0.15 + t); // the inside turns faster than the outside
			double filaments = 0.5 + 0.5 * Math.sin(t * 30 + 2.5 * Math.sin((ang + spin) * 2) - time * 0.16);
			double arms = 0.5 + 0.5 * Math.sin((ang + spin) * 2 + Math.pow(t, 0.5) * 16); // two spiral arms
			double doppler = 0.38 + 0.62 * (0.5 + 0.5 * Math.cos(ang - 0.7));
			double light = (0.25 + 0.30 * filaments + 0.45 * arms * arms) * doppler * Math.pow(1 - t, 0.75) + 0.6 * Math.pow(1 - t, 8);
			return FxDraw.argb(grad(Math.pow(t, 0.75)), (float) Math.min(1.0, light * 1.3) * a);
		};
		annulus(glow, m, c, u, v, inner, outer, 34, 140, axis, ball * 1.02, diskShade);
		// the same swirl seen face-on from wherever you look (above, below, the sides): a whirlpool always turned towards you, so the
		// hole looks like a 3D whirl from every side and not a flat plate seen edge-on
		annulus(glow, m, c, right, up, inner, outer * 0.75, 26, 120, null, 0, (t, ang) -> {
			double spin = time * 0.05 / (0.15 + t);
			double arms = 0.5 + 0.5 * Math.sin((ang + spin) * 2 + Math.pow(t, 0.5) * 16);
			double light = (0.2 + 0.5 * arms * arms) * Math.pow(1 - t, 1.1) + 0.4 * Math.pow(1 - t, 8);
			return FxDraw.argb(grad(Math.pow(t, 0.75)), (float) Math.min(1.0, light * 0.8) * a);
		});

		// little cube rocks (about 20 tiny asteroids) tumbling around the hole, each on its own tilted orbit
		for (int i = 0; i < 20; i++) {
			double base = frac(i * 0.6180339);
			double rad = core * (1.6 + 2.4 * base);
			double ang = i * 2.399963 + time * 0.02 / (0.3 + base);
			double incl = (frac(i * 0.381966) - 0.5) * 1.2; // each orbit leans a little
			Vec3 ou = u;
			Vec3 ov = v.scale(Math.cos(incl)).add(n.scale(Math.sin(incl)));
			Vec3 rock = c.add(ou.scale(Math.cos(ang) * rad)).add(ov.scale(Math.sin(ang) * rad));
			double size = core * (0.035 + 0.04 * frac(i * 0.7548776));
			int shade = 0x2A + (int) (0x28 * frac(i * 0.5698403));
			FxDraw.cube(dark, m, rock.x, rock.y, rock.z, size, time * 0.05 * (1 + base) + i, time * 0.037 + i * 0.7,
					0xFF000000 | shade << 16 | (shade - 4) << 8 | (shade + 6));
		}
		for (int side = -1; side <= 1; side += 2) {
			Vec3 lift = n.scale(side * core * 0.07);
			annulus(glow, m, c.add(lift), u, v, inner * 1.05, outer * 0.8, 14, 90, axis, ball * 1.02, (t, ang) -> {
				double spin = time * 0.05 / (0.15 + t);
				double w = 0.5 + 0.5 * Math.sin((ang + spin) * 3 + t * 20 - time * 0.12);
				return FxDraw.argb(grad(0.1 + Math.pow(t, 0.8) * 0.8), (float) (0.32 * w * Math.pow(1 - t, 0.9)) * a);
			});
		}

		// 3. the gravitational lens (it always faces you): the white-gold photon ring right at the edge of the horizon with a blue glow around
		// it, the far side of the disk bent OVER the top of the hole (large and bright) and UNDER the bottom (smaller and fainter). The
		// "top" is where the far half of the world disk really is on the screen.
		Vec3 far = axis.subtract(n.scale(axis.dot(n)));
		Vec3 minor = far.subtract(axis.scale(far.dot(axis)));
		minor = minor.lengthSqr() < 1.0E-6 ? up : minor.normalize();
		Vec3 major = axis.cross(minor).normalize();
		double edge = 0.35 + 0.65 * Math.sqrt(Math.max(0.0, 1.0 - axis.dot(n) * axis.dot(n))); // seen from above or below, the lens is weaker
		annulus(glow, m, c, right, up, ball * 1.0, ball * 1.045, 2, 128, null, 0,
				(t, ang) -> FxDraw.argb(0xFFF8E0, (float) (0.9 + 0.1 * Math.cos(ang - 0.7)) * a));
		annulus(glow, m, c, right, up, ball * 1.045, ball * 1.3, 3, 96, null, 0,
				(t, ang) -> FxDraw.argb(0x8FC0FF, (float) (0.32 * Math.pow(1 - t, 1.5)) * a));
		Shade bent = (t, ang) -> {
			double doppler = 0.35 + 0.65 * (0.5 + 0.5 * Math.cos(ang - 0.7));
			double filaments = 0.6 + 0.4 * Math.sin(t * 14 + ang * 4 - time * 0.2);
			return FxDraw.argb(grad(0.03 + 0.6 * t), (float) (Math.pow(1 - t, 1.25) * doppler * filaments * edge) * a);
		};
		arc(glow, m, c, major, minor, 0.0, Math.PI, 14, 120, ang -> ball * 1.05, ang -> core * (1.8 + 1.2 * Math.sin(ang)), bent);
		arc(glow, m, c, major, minor, Math.PI, Math.PI * 2, 10, 100, ang -> ball * 1.05, ang -> core * (1.6 + 0.7 * Math.sin(ang - Math.PI)),
				(t, ang) -> {
					double doppler = 0.3 + 0.7 * (0.5 + 0.5 * Math.cos(ang - 0.7));
					return FxDraw.argb(grad(0.06 + 0.6 * t), (float) (Math.pow(1 - t, 1.3) * 0.8 * doppler * edge) * a);
				});

		// 4. the jets along the spin axis: long, white-cyan fading to violet, with bright knots running outwards
		Vec3 side1 = n.cross(axis);
		if (side1.lengthSqr() < 1.0E-6) {
			side1 = right;
		}
		side1 = side1.normalize();
		Vec3 side2 = n.cross(side1).normalize();
		int steps = 18;
		for (int sign = -1; sign <= 1; sign += 2) {
			for (int k = 0; k < steps; k++) {
				double t0 = k / (double) steps;
				double t1 = (k + 1) / (double) steps;
				Vec3 p0 = c.add(n.scale(sign * (ball + core * 6.0 * t0)));
				Vec3 p1 = c.add(n.scale(sign * (ball + core * 6.0 * t1)));
				double w0 = core * (0.06 + 0.26 * t0);
				double w1 = core * (0.06 + 0.26 * t1);
				double knot0 = 0.65 + 0.35 * Math.sin(t0 * 16 - time * 0.3 * sign);
				double knot1 = 0.65 + 0.35 * Math.sin(t1 * 16 - time * 0.3 * sign);
				float a0 = (float) (Math.pow(1 - t0, 1.3) * 0.7 * knot0) * a;
				float a1 = (float) (Math.pow(1 - t1, 1.3) * 0.7 * knot1) * a;
				int col0 = grad(0.18 + 0.6 * t0);
				int col1 = grad(0.18 + 0.6 * t1);
				ribbon(glow, m, p0, p1, side1, w0, w1, FxDraw.argb(col0, a0), FxDraw.argb(col1, a1));
				ribbon(glow, m, p0, p1, side2, w0, w1, FxDraw.argb(col0, a0), FxDraw.argb(col1, a1));
			}
		}

		// 5. the fright: crackling violet-white lightning leaping out of the horizon (it jumps to new places a few times a second)
		java.util.Random rnd = new java.util.Random(((long) (time * 0.3)) * 7919L + 13L);
		for (int k = 0; k < 7; k++) {
			Vec3 dir = new Vec3(rnd.nextGaussian(), rnd.nextGaussian() * 0.6, rnd.nextGaussian()).normalize();
			Vec3 perp = dir.cross(axis);
			perp = perp.lengthSqr() < 1.0E-6 ? right : perp.normalize();
			double length = 0.6 + rnd.nextDouble() * 1.1; // the lightning is half as long as before (1.82.0)
			int pieces = 7;
			Vec3 last = c.add(dir.scale(ball * 1.02));
			for (int i = 1; i <= pieces; i++) {
				double t = i / (double) pieces;
				Vec3 jitter = perp.scale((rnd.nextDouble() - 0.5) * core * 0.45 * t).add(dir.cross(perp).scale((rnd.nextDouble() - 0.5) * core * 0.45 * t));
				Vec3 next = c.add(dir.scale(ball * 1.02 + core * length * t)).add(jitter);
				double w = core * 0.03 * (1.0 - 0.6 * t);
				Vec3 sideV = next.subtract(last).cross(axis);
				sideV = sideV.lengthSqr() < 1.0E-9 ? right : sideV.normalize();
				float al = (float) (0.85 * (1.0 - t)) * a;
				ribbon(glow, m, last, next, sideV, w, w * 0.8, FxDraw.argb(0xF0E4FF, al), FxDraw.argb(0xA070FF, al * 0.7F));
				last = next;
			}
		}

		// 6. sparkling motes falling into the hole along the disk: the dust of a dying star
		for (int i = 0; i < 70; i++) {
			double base = frac(i * 0.6180339);
			double rad = core * (1.5 + 7.0 * base);
			double ang = i * 2.399963 + time * 0.03 / (0.25 + base);
			double off = Math.sin(i * 12.9 + time * 0.07) * core * 0.18;
			Vec3 p = c.add(u.scale(Math.cos(ang) * rad)).add(v.scale(Math.sin(ang) * rad)).add(n.scale(off));
			double twinkle = 0.55 + 0.45 * Math.sin(time * 0.35 + i * 3.1);
			spark(glow, m, p, right, up, core * (0.02 + 0.045 * frac(i * 0.37)), FxDraw.argb(grad(0.05 + 0.5 * base), (float) (0.9 * twinkle) * a));
		}
	}
}
