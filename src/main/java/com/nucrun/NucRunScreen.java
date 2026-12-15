package com.nucrun;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** /nucrun: stats dashboard, run-time chart, recent loot, settings and test buttons. */
public class NucRunScreen extends Screen {
	private static final int CHART_RUNS = 40;
	private static final SimpleDateFormat DATE = new SimpleDateFormat("MMM d HH:mm", Locale.ROOT);

	private long openedAt;

	public NucRunScreen() {
		super(Component.literal("NucRun"));
	}

	@Override
	protected void init() {
		openedAt = System.nanoTime();
		NucConfig cfg = NucConfig.get();
		int bw = 96, bh = 20, gap = 4;
		int rowW = bw * 4 + gap * 3;
		int x0 = (width - rowW) / 2;
		int y1 = height - 2 * (bh + gap) - 6;
		int y2 = height - (bh + gap) - 6;

		addToggle(x0, y1, bw, bh, "HUD", () -> cfg.hudEnabled, v -> cfg.hudEnabled = v);
		addToggle(x0 + (bw + gap), y1, bw, bh, "HUD anywhere", () -> !cfg.onlyInCrystalHollows, v -> cfg.onlyInCrystalHollows = !v);
		addToggle(x0 + 2 * (bw + gap), y1, bw, bh, "Slot machine", () -> cfg.slotMachineEnabled, v -> cfg.slotMachineEnabled = v);
		addToggle(x0 + 3 * (bw + gap), y1, bw, bh, "Sounds", () -> cfg.sounds, v -> cfg.sounds = v);

		addRenderableWidget(Button.builder(Component.literal("§6Test: Alloy"), b -> test(SlotMachine.Outcome.ALLOY)).bounds(x0, y2, bw, bh).build());
		addRenderableWidget(Button.builder(Component.literal("§dTest: Dye"), b -> test(SlotMachine.Outcome.DYE)).bounds(x0 + (bw + gap), y2, bw, bh).build());
		addRenderableWidget(Button.builder(Component.literal("§cTest: Fail"), b -> test(SlotMachine.Outcome.FAIL)).bounds(x0 + 2 * (bw + gap), y2, bw, bh).build());
		addRenderableWidget(Button.builder(Component.literal("Move HUD..."), b -> minecraft.gui.setScreen(new HudEditScreen(this)))
				.bounds(x0 + 3 * (bw + gap), y2, bw, bh).build());
	}

	private void addToggle(int x, int y, int w, int h, String label, BooleanSupplier get, Consumer<Boolean> set) {
		Button[] holder = new Button[1];
		holder[0] = Button.builder(toggleText(label, get.getAsBoolean()), b -> {
			set.accept(!get.getAsBoolean());
			NucConfig.get().save();
			b.setMessage(toggleText(label, get.getAsBoolean()));
		}).bounds(x, y, w, h).build();
		addRenderableWidget(holder[0]);
	}

	private static Component toggleText(String label, boolean on) {
		return Component.literal(label + ": " + (on ? "§aON" : "§cOFF"));
	}

	private void test(SlotMachine.Outcome outcome) {
		onClose();
		SlotMachine.INSTANCE.practiceSpin(outcome);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		Safe.render("dashboard", g, gg -> drawScreen(gg, mouseX, mouseY, a));
	}

	private void drawScreen(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		super.extractRenderState(g, mouseX, mouseY, a);
		Font font = this.font;
		NucConfig cfg = NucConfig.get();
		RunTracker rt = RunTracker.INSTANCE;
		float t = (System.nanoTime() - openedAt) / 1e9f;
		float in = easeOutCubic(Math.min(1f, t / 0.35f));

		g.pose().pushMatrix();
		g.pose().translate(0f, (1f - in) * 12f);

		// Title
		g.pose().pushMatrix();
		g.pose().translate(width / 2f, 10f);
		g.pose().scale(1.6f, 1.6f);
		g.centeredText(font, "§d§lNuc§6§lRun", 0, 0, 0xFFFFFFFF);
		g.pose().popMatrix();
		g.centeredText(font, "§7Crystal Nucleus tracker & slots", width / 2, 26, 0xFFFFFFFF);

		int top = 40;
		int bottom = height - 2 * 24 - 14;
		int colW = Math.min(170, (width - 30) / 3);
		int leftX = 10;
		int chartX = leftX + colW + 10;
		int chartW = width - chartX - colW - 20;
		int rightX = chartX + chartW + 10;

		// ---------------- left: stats card
		panel(g, leftX, top, colW, bottom - top);
		int y = top + 6;
		g.text(font, "§d§lLifetime", leftX + 6, y, 0xFFFFFFFF, true);
		y += 13;
		List<NucConfig.RunRecord> runs = cfg.runs;
		long last10 = avgTime(runs, 10);
		int jackpots = cfg.alloys + cfg.dyes;
		String rate = cfg.spins > 0 ? String.format(Locale.ROOT, "%.1f%%", 100.0 * jackpots / cfg.spins) : "-";
		String[][] rows = {
				{"Runs", "§f" + cfg.totalRuns},
				{"Session", "§f" + rt.sessionRuns() + (rt.runsPerHour() > 0 ? String.format(Locale.ROOT, " §7(%.1f/h)", rt.runsPerHour()) : "")},
				{"Best", "§a" + (cfg.bestTimeMs > 0 ? RunTracker.formatTime(cfg.bestTimeMs) : "-")},
				{"Average", "§e" + (cfg.timedRuns > 0 ? RunTracker.formatTime(cfg.totalTimeMs / cfg.timedRuns) : "-")},
				{"Last 10 avg", "§e" + (last10 > 0 ? RunTracker.formatTime(last10) : "-")},
				{"Spins", "§f" + cfg.spins},
				{"Alloys", "§6" + cfg.alloys},
				{"Dyes", "§d" + cfg.dyes},
				{"Jackpot rate", "§f" + rate},
				{"Dry streak", "§c" + cfg.dryStreak},
				{"Worst dry", "§c" + cfg.bestDryStreak},
		};
		int rowH = Math.max(9, Math.min(11, (bottom - top - 34) / rows.length));
		for (String[] r : rows) {
			g.text(font, "§7" + r[0], leftX + 6, y, 0xFFFFFFFF, true);
			g.text(font, r[1], leftX + colW - 6 - font.width(r[1]), y, 0xFFFFFFFF, true);
			y += rowH;
		}
		// spin history pips
		y = Math.min(y + 2, bottom - 10);
		String hist = cfg.history == null ? "" : cfg.history;
		int px = leftX + 6;
		for (int i = 0; i < hist.length(); i++) {
			char c = hist.charAt(i);
			int col = c == 'A' ? 0xFFFFAA00 : c == 'D' ? 0xFFFF55FF : c == 'P' ? 0xFF55FF55 : 0xFF663333;
			g.fill(px, y, px + 7, y + 7, 0xFF000000);
			g.fill(px + 1, y + 1, px + 6, y + 6, col);
			px += 9;
		}

		// ---------------- middle: run time chart
		panel(g, chartX, top, chartW, bottom - top);
		g.text(font, "§d§lRun times §7(last " + CHART_RUNS + ")", chartX + 6, top + 6, 0xFFFFFFFF, true);
		int splitRows = (Crystal.values().length + splitCols(chartW - 12) - 1) / splitCols(chartW - 12);
		int splitH = 14 + splitRows * 10 + 10;
		drawChart(g, font, runs, chartX + 6, top + 22, chartW - 12, bottom - top - 30 - splitH, mouseX, mouseY, t);
		drawSplits(g, font, runs, chartX + 6, bottom - splitH + 10, chartW - 12);

		// ---------------- right: recent loot
		panel(g, rightX, top, colW, bottom - top);
		g.text(font, "§d§lRecent runs", rightX + 6, top + 6, 0xFFFFFFFF, true);
		y = top + 20;
		for (int i = runs.size() - 1; i >= 0 && y < bottom - 20; i--) {
			NucConfig.RunRecord r = runs.get(i);
			String head = "§7" + DATE.format(new Date(r.at)) + " §f" + (r.timeMs > 0 ? RunTracker.formatTime(r.timeMs) : "--");
			if (r.has("divan's alloy")) head += " §6§l★";
			else if (r.has(" dye")) head += " §d§l★";
			g.text(font, head, rightX + 6, y, 0xFFFFFFFF, true);
			y += 10;
			String notable = notableLoot(r);
			if (!notable.isEmpty()) {
				for (FormattedCharSequence line : font.split(Component.literal(notable), colW - 16)) {
					if (y >= bottom - 12) break;
					g.text(font, line, rightX + 10, y, 0xFFAAAAAA, false);
					y += 9;
				}
			}
			y += 3;
		}
		if (runs.isEmpty()) {
			g.text(font, "§7No runs logged yet.", rightX + 6, y, 0xFFFFFFFF, true);
			g.text(font, "§7Go place some crystals!", rightX + 6, y + 10, 0xFFFFFFFF, true);
		}

		g.pose().popMatrix();
	}

	private void drawChart(GuiGraphicsExtractor g, Font font, List<NucConfig.RunRecord> runs, int x, int y, int w, int h,
			int mouseX, int mouseY, float t) {
		List<NucConfig.RunRecord> timed = new ArrayList<>();
		for (NucConfig.RunRecord r : runs) if (r.timeMs > 0) timed.add(r);
		if (timed.size() > CHART_RUNS) timed = timed.subList(timed.size() - CHART_RUNS, timed.size());
		g.fill(x, y + h, x + w, y + h + 1, 0xFF555566);
		if (timed.isEmpty()) {
			g.centeredText(font, "§7Finish a timed run to see your chart", x + w / 2, y + h / 2 - 4, 0xFFFFFFFF);
			return;
		}
		long max = 1, sum = 0, best = Long.MAX_VALUE;
		for (NucConfig.RunRecord r : timed) {
			max = Math.max(max, r.timeMs);
			sum += r.timeMs;
			best = Math.min(best, r.timeMs);
		}
		long avg = sum / timed.size();
		float slot = (float) w / CHART_RUNS;
		int barW = Math.max(2, (int) (slot - 2));
		NucConfig.RunRecord hovered = null;
		for (int i = 0; i < timed.size(); i++) {
			NucConfig.RunRecord r = timed.get(i);
			float grow = easeOutCubic(Math.max(0f, Math.min(1f, (t - i * 0.015f) / 0.5f)));
			int bh = (int) (h * (r.timeMs / (float) max) * grow);
			int bx = x + (int) (i * slot);
			boolean isBest = r.timeMs == best;
			boolean hover = mouseX >= bx && mouseX < bx + barW + 1 && mouseY >= y && mouseY <= y + h;
			int col = isBest ? 0xFFFFD700 : r.timeMs <= avg ? 0xFF55DD77 : 0xFFDD6655;
			if (r.has("divan's alloy")) col = 0xFFFFAA00;
			else if (r.has(" dye")) col = 0xFFFF55FF;
			if (hover) {
				col = 0xFFFFFFFF;
				hovered = r;
			}
			g.fillGradient(bx, y + h - bh, bx + barW, y + h, col, (col & 0x00FFFFFF) | 0x80000000);
		}
		// average line
		int ay = y + h - (int) (h * (avg / (float) max));
		for (int dx = 0; dx < w; dx += 4) g.fill(x + dx, ay, x + dx + 2, ay + 1, 0xC0FFFFFF);
		g.text(font, "§7avg " + RunTracker.formatTime(avg), x + w - font.width("avg " + RunTracker.formatTime(avg)) - 2, ay - 10, 0xFFFFFFFF, true);

		if (hovered != null) {
			List<Component> tip = new ArrayList<>();
			tip.add(Component.literal("§f" + RunTracker.formatTime(hovered.timeMs) + (hovered.timeMs == best ? " §6(PB)" : "")));
			tip.add(Component.literal("§7" + DATE.format(new Date(hovered.at))));
			String notable = notableLoot(hovered);
			if (!notable.isEmpty()) tip.add(Component.literal("§7" + notable));
			g.setComponentTooltipForNextFrame(font, tip, mouseX, mouseY);
		}
	}

	/** Average time to collect each crystal across logged runs: shows which one slows you down. */
	private void drawSplits(GuiGraphicsExtractor g, Font font, List<NucConfig.RunRecord> runs, int x, int y, int w) {
		g.text(font, "§7Avg time to each crystal:", x, y - 11, 0xFFFFFFFF, true);
		Crystal slowest = null;
		long slowestAvg = -1;
		int cols = splitCols(w);
		int cellW = w / cols;
		for (Crystal c : Crystal.values()) {
			long sum = 0;
			int n = 0;
			for (NucConfig.RunRecord r : runs) {
				if (r.splits == null) continue;
				Long v = r.splits.get(c.display);
				if (v != null) {
					sum += v;
					n++;
				}
			}
			long avg = n > 0 ? sum / n : -1;
			if (avg > slowestAvg) {
				slowestAvg = avg;
				slowest = c;
			}
			int cx = x + (c.ordinal() % cols) * cellW;
			int cy = y + (c.ordinal() / cols) * 10;
			g.fill(cx, cy, cx + 6, cy + 6, c.color);
			g.text(font, avg >= 0 ? RunTracker.formatTime(avg) : "-", cx + 9, cy - 1, 0xFFDDDDDD, true);
		}
		int rowsUsed = (Crystal.values().length + cols - 1) / cols;
		if (slowest != null && slowestAvg > 0) {
			g.text(font, "§7Slowest: §c" + slowest.display, x, y + rowsUsed * 10, 0xFFFFFFFF, true);
		}
	}

	/** How many crystal split cells fit on one row ("■ 12:34.5" is ~52px). */
	private static int splitCols(int w) {
		return Math.max(1, Math.min(Crystal.values().length, w / 54));
	}

	private static String notableLoot(NucConfig.RunRecord r) {
		if (r.loot == null) return "";
		StringBuilder sb = new StringBuilder();
		for (String l : r.loot) {
			String low = l.toLowerCase(Locale.ROOT);
			if (low.contains("powder") || low.isBlank()) continue; // every run gives powder
			if (!sb.isEmpty()) sb.append(", ");
			sb.append(l);
		}
		return sb.toString();
	}

	private static long avgTime(List<NucConfig.RunRecord> runs, int lastN) {
		long sum = 0;
		int n = 0;
		for (int i = runs.size() - 1; i >= 0 && n < lastN; i--) {
			if (runs.get(i).timeMs > 0) {
				sum += runs.get(i).timeMs;
				n++;
			}
		}
		return n == 0 ? 0 : sum / n;
	}

	private static void panel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
		g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xFF6A1FB8);
		g.fillGradient(x, y, x + w, y + h, 0xE0201030, 0xE00C0614);
	}

	private static float easeOutCubic(float u) {
		float i = 1 - Math.max(0, Math.min(1, u));
		return 1 - i * i * i;
	}

	/** Open from a chat command: the chat screen closes after the command runs, so open on the next tick. */
	public static void openNextTick() {
		pendingOpen = true;
	}

	private static boolean pendingOpen = false;

	static void tick(Minecraft mc) {
		if (pendingOpen) {
			pendingOpen = false;
			mc.gui.setScreen(new NucRunScreen());
		}
	}
}
