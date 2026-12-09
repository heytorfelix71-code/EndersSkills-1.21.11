package dev.enderskills.client.fx;

import net.minecraft.util.RandomSource;

/**
 * The outline of a dimensional rift (the portal shape of the High graphics level): an irregular, jagged shard whose corners breathe
 * in and out, each at its own pace, with a slow wave running around it, and with a long point on top and one at the bottom that grow
 * and shrink. Each portal has its own shape (the seed), and it keeps changing between two shapes. The outline is given as
 * {@link #N} radii, evenly spaced in angle from the right going counter-clockwise; 1 is the portal's oval.
 */
final class Rift {
	/** Corners of the outline (the points at 90 and 270 degrees are the long tips). */
	static final int N = 16;

	private Rift() {
	}

	/** The radius of every corner at this time (in ticks). */
	static double[] radii(long seed, double time) {
		RandomSource r = RandomSource.create(seed);
		double[] out = new double[N];
		double pulse = 1.0 + 0.04 * Math.sin(time * 0.07);
		for (int i = 0; i < N; i++) {
			boolean tip = i % 8 == 4;
			double a = tip ? 0.95 + 0.2 * r.nextDouble() : 0.58 + 0.5 * r.nextDouble();
			double b = tip ? 0.95 + 0.2 * r.nextDouble() : 0.58 + 0.5 * r.nextDouble();
			double phase = r.nextDouble() * Math.PI * 2;
			double speed = 0.035 + 0.05 * r.nextDouble();
			double s = 0.5 + 0.5 * Math.sin(time * speed + phase); // this corner moves between its two shapes
			double rad = a + (b - a) * s;
			rad *= 1.0 + 0.07 * Math.sin(time * 0.11 - i * 0.9); // the wave running around the edge
			if (tip) {
				rad *= 1.0 + 0.2 * Math.sin(time * 0.045 + phase); // the long tips grow and shrink
			}
			out[i] = Math.min(1.4, rad * pulse);
		}
		return out;
	}

	/** The radius at any angle (radians): between two corners it changes in a straight line. */
	static double radiusAt(double[] rad, double angle) {
		double u = angle / (Math.PI * 2);
		u = (u - Math.floor(u)) * N;
		int i = (int) u;
		double f = u - i;
		return rad[i % N] * (1 - f) + rad[(i + 1) % N] * f;
	}

	/** The lowest and highest point of the outline at this x (as {low, high}), or null when the outline is not there. */
	static double[] span(double[] rad, double x) {
		double lo = Double.MAX_VALUE;
		double hi = -Double.MAX_VALUE;
		for (int i = 0; i < N; i++) {
			int j = (i + 1) % N;
			double xi = Math.cos(Math.PI * 2 * i / N) * rad[i];
			double yi = Math.sin(Math.PI * 2 * i / N) * rad[i];
			double xj = Math.cos(Math.PI * 2 * j / N) * rad[j];
			double yj = Math.sin(Math.PI * 2 * j / N) * rad[j];
			if ((xi <= x && x <= xj) || (xj <= x && x <= xi)) {
				double y = Math.abs(xj - xi) < 1.0E-9 ? yi : yi + (yj - yi) * (x - xi) / (xj - xi);
				lo = Math.min(lo, y);
				hi = Math.max(hi, y);
				if (Math.abs(xj - xi) < 1.0E-9) {
					lo = Math.min(lo, yj);
					hi = Math.max(hi, yj);
				}
			}
		}
		return lo > hi ? null : new double[] {lo, hi};
	}
}
