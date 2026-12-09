package dev.enderskills.client;

import java.util.List;
import java.util.Locale;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import dev.enderskills.network.EsNetwork;
import dev.enderskills.network.EsNetwork.PortalAction;

/**
 * Portal menu (sneak + Portal key): every open pair with its two portals (and their dimensions), close a pair, move a
 * portal to typed coordinates in any dimension, and make a new pair: entrance in front of you, exit at the coordinates
 * and dimension you choose.
 */
public class PortalScreen extends Screen {
	private static final int ROW = 24;

	private List<double[]> pairs = List.of();
	private List<String[]> pairDims = List.of();
	private List<String> dims = List.of();
	private double[] waiting = new double[0];
	private EditBox x;
	private EditBox y;
	private EditBox z;
	/** 0 = the dimension you are in; i = dims[i - 1]. */
	private int dimIndex;
	/** Pair being edited (-1 = the boxes make a new pair), and which of its portals (0 = A, 1 = B). */
	private int editId = -1;
	private int editWhich;
	private int scroll;

	private int left;
	private int panelW;
	private int top;
	private int rowsTop;
	private int shown;
	private int waitY;
	/** Row of the "nearest portal" line (0 = none). */
	private int nearY;
	private int bottomTop;

	public PortalScreen() {
		super(Component.translatable("enderskills.portals.title"));
	}

	/** What the server sent last: the menu opens at once with it and updates when the news arrives. */
	private static EsNetwork.PortalList cache;

	/** Opens the menu at once (no waiting for the server) and asks for a fresh list in the background. */
	static void open() {
		PortalScreen s = new PortalScreen();
		if (cache != null) {
			s.pairs = cache.pairs();
			s.pairDims = cache.pairDims();
			s.dims = cache.dims();
			s.waiting = cache.waiting();
		}
		Minecraft.getInstance().setScreen(s);
		send(PortalAction.LIST, 0, 0, 0, 0, 0, "");
	}

	/** The server's list arrived (after opening and after every change, even with the menu closed). */
	public static void receive(EsNetwork.PortalList list) {
		cache = list;
		if (Minecraft.getInstance().screen instanceof PortalScreen s) {
			s.pairs = list.pairs();
			s.pairDims = list.pairDims();
			s.dims = list.dims();
			s.waiting = list.waiting();
			s.rebuild();
		}
	}

	private static void send(int action, int id, int which, double x, double y, double z, String dim) {
		if (ClientPlayNetworking.canSend(PortalAction.TYPE)) {
			ClientPlayNetworking.send(new PortalAction(action, id, which, x, y, z, dim));
		}
	}

	private String dimId() {
		return dimIndex <= 0 || dimIndex > dims.size() ? "" : dims.get(dimIndex - 1);
	}

	private static String shortDim(String id) {
		int i = id.indexOf(':');
		return (i >= 0 ? id.substring(i + 1) : id).replace('_', ' ');
	}

	@Override
	protected void init() {
		rebuild();
	}

	private void rebuild() {
		String sx = x == null ? "" : x.getValue();
		String sy = y == null ? "" : y.getValue();
		String sz = z == null ? "" : z.getValue();
		clearWidgets();
		panelW = Math.min(width - 16, 440);
		left = width / 2 - panelW / 2;
		top = 8;
		rowsTop = top + 22;
		int maxRows = Math.max(1, (height - top - 22 - 24 - 84 - 8 - 22) / ROW);
		scroll = Math.max(0, Math.min(scroll, pairs.size() - maxRows));
		shown = Math.min(pairs.size() - scroll, maxRows);
		int rowY = rowsTop;
		int bx = left + panelW - 8 - 170;
		for (int i = scroll; i < scroll + shown; i++) {
			double[] p = pairs.get(i);
			int index = i;
			int id = (int) p[0];
			if (id > -2) { // an unstable portal can only be closed
				addRenderableWidget(Button.builder(Component.translatable("enderskills.portals.edit_a"), b -> startEdit(index, id, 0, p[1], p[2], p[3]))
						.bounds(bx, rowY, 56, 20).build());
				addRenderableWidget(Button.builder(Component.translatable("enderskills.portals.edit_b"), b -> startEdit(index, id, 1, p[4], p[5], p[6]))
						.bounds(bx + 58, rowY, 56, 20).build());
			}
			addRenderableWidget(Button.builder(Component.translatable("enderskills.portals.close"), b -> send(PortalAction.CLOSE, id, 0, 0, 0, 0, ""))
					.bounds(bx + 116, rowY, 54, 20).build());
			rowY += ROW;
		}
		waitY = rowsTop + Math.max(1, shown) * ROW + 2;
		nearY = 0;
		if (nearest() != null) {
			// the portal closest to you (in the dimension you are in): one click edits it, to bring it where you are
			nearY = waitY;
			waitY += 22;
			addRenderableWidget(Button.builder(Component.translatable("enderskills.portals.edit_nearest"), b -> {
				double[] n = nearest();
				if (n != null) {
					double[] p = pairs.get((int) n[0]);
					int w = (int) n[1];
					startEdit((int) n[0], (int) p[0], w, p[1 + 3 * w], p[2 + 3 * w], p[3 + 3 * w]);
				}
			}).bounds(left + panelW - 8 - 130, nearY - 4, 130, 20).build());
		}
		if (waiting.length >= 3) {
			addRenderableWidget(Button.builder(Component.translatable("enderskills.portals.cancel_wait"), b -> send(PortalAction.CANCEL_WAIT, 0, 0, 0, 0, 0, ""))
					.bounds(left + panelW - 8 - 80, waitY - 4, 80, 20).build());
		}
		bottomTop = waitY + 24;
		int cx = width / 2;
		x = addRenderableWidget(new EditBox(font, cx - 100, bottomTop + 12, 62, 20, Component.literal("X")));
		y = addRenderableWidget(new EditBox(font, cx - 31, bottomTop + 12, 62, 20, Component.literal("Y")));
		z = addRenderableWidget(new EditBox(font, cx + 38, bottomTop + 12, 62, 20, Component.literal("Z")));
		x.setHint(Component.literal("X"));
		y.setHint(Component.literal("Y"));
		z.setHint(Component.literal("Z"));
		x.setValue(sx);
		y.setValue(sy);
		z.setValue(sz);
		String dimName = dimIndex <= 0 || dimIndex > dims.size() ? Component.translatable("enderskills.portals.dim_current").getString()
				: shortDim(dims.get(dimIndex - 1));
		addRenderableWidget(Button.builder(Component.translatable("enderskills.portals.dim", dimName), b -> {
			dimIndex = (dimIndex + 1) % (dims.size() + 1);
			rebuild();
		}).bounds(Math.max(left + 2, cx - 218), bottomTop + 12, 114, 20).build());
		boolean editing = editId >= 0;
		addRenderableWidget(Button.builder(Component.translatable(editing ? "enderskills.portals.move" : "enderskills.portals.create"), b -> act())
				.bounds(cx - 152, bottomTop + 38, 100, 20).build());
		if (editing) {
			addRenderableWidget(Button.builder(Component.translatable("enderskills.portals.stop_edit"), b -> {
				editId = -1;
				rebuild();
			}).bounds(cx - 50, bottomTop + 38, 100, 20).build());
		}
		addRenderableWidget(Button.builder(Component.translatable("enderskills.portals.close_all"), b -> send(PortalAction.CLOSE, -1, 0, 0, 0, 0, ""))
				.bounds(cx + 52, bottomTop + 38, 100, 20).build());
	}

	/**
	 * The editable portal closest to you in the dimension you are in: {index of its pair, 0 = A or 1 = B, distance in blocks}, or null when
	 * none is in this dimension.
	 */
	private double[] nearest() {
		Player pl = minecraft == null ? null : minecraft.player;
		if (pl == null || minecraft.level == null) {
			return null;
		}
		String here = minecraft.level.dimension().identifier().toString();
		double[] best = null;
		for (int i = 0; i < pairs.size(); i++) {
			double[] p = pairs.get(i);
			if ((int) p[0] <= -2 || i >= pairDims.size()) { // an unstable portal cannot be edited
				continue;
			}
			for (int w = 0; w < 2; w++) {
				if (!here.equals(pairDims.get(i)[w])) {
					continue;
				}
				double d = Math.sqrt(pl.distanceToSqr(p[1 + 3 * w], p[2 + 3 * w], p[3 + 3 * w]));
				if (best == null || d < best[2]) {
					best = new double[] {i, w, d};
				}
			}
		}
		return best;
	}

	/** " (N blocks)" after the nearest portal's line; shortened to " (Nm)" when the full text would run into the buttons. */
	private String nearTag(double distance, String line) {
		String n = Long.toString(Math.round(distance));
		String full = " " + Component.translatable("enderskills.portals.near_dist", n).getString();
		int room = (left + panelW - 8 - 170) - (left + 10) - 6;
		return font.width(line + full) <= room ? full : " (" + n + "m)";
	}

	private void startEdit(int index, int id, int which, double px, double py, double pz) {
		editId = id;
		editWhich = which;
		if (index >= 0 && index < pairDims.size()) {
			int at = dims.indexOf(pairDims.get(index)[which]);
			dimIndex = at < 0 ? 0 : at + 1; // the portal's own dimension
		}
		x.setValue(Long.toString((long) Math.floor(px)));
		y.setValue(Long.toString((long) Math.floor(py)));
		z.setValue(Long.toString((long) Math.floor(pz)));
		rebuild();
	}

	private void act() {
		Player p = minecraft.player;
		if (p == null) {
			return;
		}
		try {
			double tx = CoordScreen.parse(x.getValue(), p.getX());
			double ty = CoordScreen.parse(y.getValue(), p.getY());
			double tz = CoordScreen.parse(z.getValue(), p.getZ());
			if (editId >= 0) {
				send(PortalAction.MOVE, editId, editWhich, Math.floor(tx) + 0.5, ty, Math.floor(tz) + 0.5, dimId());
				editId = -1;
			} else {
				send(PortalAction.WAIT_AT, 0, 0, Math.floor(tx) + 0.5, ty, Math.floor(tz) + 0.5, dimId());
			}
			rebuild();
		} catch (NumberFormatException e) {
			x.setTextColor(0xFFFF6060);
		}
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (scrollY != 0 && pairs.size() > shown) {
			scroll += scrollY > 0 ? -1 : 1;
			rebuild();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	private static String pos(double a, double b, double c) {
		return (long) Math.floor(a) + " " + (long) Math.floor(b) + " " + (long) Math.floor(c);
	}

	private static String time(double seconds) {
		if (seconds < 0) {
			return "∞";
		}
		int s = (int) seconds;
		return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
	}

	@Override
	public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		switch (dev.enderskills.data.EsSettings.get().altarBackground) {
			case BLUR -> super.renderBackground(g, mouseX, mouseY, partialTick);
			case TRANSPARENT -> g.fill(0, 0, width, height, 0x30000000);
			default -> Cosmos.background(g, width, height);
		}
		Cosmos.panel(g, left, top, panelW, bottomTop + 72 - top, 0x9A4DFF);
	}

	@Override
	public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		super.render(g, mouseX, mouseY, partialTick);
		g.drawCenteredString(font, title, width / 2, top + 7, 0xFFE0C8FF);
		int rowY = rowsTop;
		double[] near = nearest();
		if (pairs.isEmpty()) {
			g.drawString(font, Component.translatable("enderskills.portals.none"), left + 10, rowY + 6, 0xFF9A8AB0);
		}
		for (int i = scroll; i < scroll + shown; i++) {
			double[] p = pairs.get(i);
			String[] dd = i < pairDims.size() ? pairDims.get(i) : new String[] {"", ""};
			if ((int) p[0] <= -2) {
				g.drawString(font, Component.translatable("enderskills.portals.unstable", pos(p[1], p[2], p[3]), shortDim(dd[0]), time(p[7])),
						left + 10, rowY + 6, 0xFFFF9AE8);
				rowY += ROW;
				continue;
			}
			boolean edA = editId == (int) p[0] && editWhich == 0;
			boolean edB = editId == (int) p[0] && editWhich == 1;
			boolean nearA = near != null && near[0] == i && near[1] == 0;
			boolean nearB = near != null && near[0] == i && near[1] == 1;
			String lineA = "#" + (int) p[0] + "  A: " + pos(p[1], p[2], p[3]) + " [" + shortDim(dd[0]) + "]   (" + time(p[7]) + ")";
			String lineB = "      B: " + pos(p[4], p[5], p[6]) + " [" + shortDim(dd[1]) + "]";
			if (nearA) {
				lineA += nearTag(near[2], lineA);
			}
			if (nearB) {
				lineB += nearTag(near[2], lineB);
			}
			g.drawString(font, lineA, left + 10, rowY + 1, edA ? 0xFFFFE070 : nearA ? 0xFF8CFFA8 : 0xFFE0C8FF);
			g.drawString(font, lineB, left + 10, rowY + 11, edB ? 0xFFFFE070 : nearB ? 0xFF8CFFA8 : 0xFFE0C8FF);
			rowY += ROW;
		}
		if (pairs.size() > shown) {
			g.drawString(font, (scroll + 1) + "-" + (scroll + shown) + " / " + pairs.size(), left + panelW - 60, top + 7, 0xFF9A8AB0);
		}
		if (waiting.length >= 3) {
			g.drawString(font, Component.translatable("enderskills.portals.waiting", pos(waiting[0], waiting[1], waiting[2])), left + 10, waitY + 2,
					0xFFB98CFF);
		}
		Component label = editId >= 0
				? Component.translatable("enderskills.portals.move_label", editWhich == 0 ? "A" : "B", editId)
				: Component.translatable("enderskills.portals.new_label");
		g.drawCenteredString(font, label, width / 2, bottomTop, 0xFFE0C8FF);
		g.drawCenteredString(font, Component.translatable("enderskills.coords.hint"), width / 2, bottomTop + 61, 0xFF9A8AB0);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
