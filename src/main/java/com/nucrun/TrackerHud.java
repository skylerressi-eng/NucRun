package com.nucrun;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.EnumMap;
import java.util.Map;

/** The crystal checklist / timer / run counter panel. Everything that moves is eased per frame. */
public final class TrackerHud {
	private TrackerHud() {}

	private static final int PAD = 5;
	private static final int BAR_H = 3;

	// Smoothed values (eased toward their targets each frame so nothing jumps)
	private static float shownWidth = -1;
	private static float shownProgress = 0;
	private static float shownPace = 0;
	private static float visibility = 0;
	private static final Map<Crystal, Float> rowSlide = new EnumMap<>(Crystal.class);
	private static final Map<Crystal, Long> seenChange = new EnumMap<>(Crystal.class);
	private static long lastFrame = 0;
	/** Right/bottom edge of the HUD on screen last frame (0 when hidden), so the slot machine can dodge it. */
	static float screenRight = 0, screenBottom = 0;
	/** Set by the HUD editor so the panel shows even outside the Crystal Hollows. */
	static boolean forceShow = false;

	public static void render(GuiGraphicsExtractor g) {
		NucConfig cfg = NucConfig.get();
		RunTracker rt = RunTracker.INSTANCE;
		Minecraft mc = Minecraft.getInstance();

		long now = System.nanoTime();
		float dt = lastFrame == 0 ? 0f : Math.min(0.1f, (now - lastFrame) / 1e9f);
		lastFrame = now;

		boolean show = forceShow || cfg.hudEnabled && (!cfg.onlyInCrystalHollows || rt.inCrystalHollows());
		visibility = approach(visibility, show ? 1f : 0f, dt, 10f);
		if (visibility < 0.01f) {
			shownWidth = -1;
			screenRight = screenBottom = 0;
			return;
		}

		Font font = mc.font;
		long ms = System.currentTimeMillis();
		int lh = font.lineHeight + 1;

		// ---------- build text
		String time = rt.timerRunning() ? "§f" + RunTracker.formatTime(rt.elapsed())
				: rt.lastRunTime() > 0 ? "§7" + RunTracker.formatTime(rt.lastRunTime()) + " §8(last)" : "§70:00.0";
		String header = "§d§lNucleus Run  §r⏱ " + time;

		String[] crystalLines = new String[Crystal.values().length];
		for (Crystal c : Crystal.values()) {
			Crystal.State s = rt.state(c);
			Long split = rt.split(c);
			String sp = split != null ? " §8" + RunTracker.formatTime(split) : "";
			crystalLines[c.ordinal()] = colorCode(s) + s.label + sp;
		}

		int placed = rt.count(Crystal.State.PLACED);
		int have = rt.count(Crystal.State.FOUND) + placed;
		String summary = have == 5 ? "§a§lAll crystals! §7(" + placed + "/5 placed)"
				: "§7Have §f" + have + "/5 §7Placed §a" + placed + "/5";

		String avg = cfg.timedRuns > 0 ? RunTracker.formatTime(cfg.totalTimeMs / cfg.timedRuns) : "-";
		String best = cfg.bestTimeMs > 0 ? RunTracker.formatTime(cfg.bestTimeMs) : "-";
		double rph = rt.runsPerHour();
		String[] stats = {
				"§7Runs §f" + cfg.totalRuns + " §8(§7session §f" + rt.sessionRuns() + "§8)"
						+ (rph > 0 ? " §7" + String.format("%.1f", rph) + "/h" : ""),
				"§7Best §a" + best + " §7Avg §e" + avg,
				"§7Dry streak §c" + cfg.dryStreak + " §7Jackpots §6" + (cfg.alloys + cfg.dyes),
		};

		// ---------- measure (width eases so it doesn't twitch as numbers change)
		int nameCol = 0;
		for (Crystal c : Crystal.values()) nameCol = Math.max(nameCol, font.width(c.display));
		nameCol += 14;
		int target = font.width(header);
		for (String l : crystalLines) target = Math.max(target, font.width(l) + nameCol + 10);
		target = Math.max(target, font.width(summary));
		for (String l : stats) target = Math.max(target, font.width(l));
		target = Math.max(target, 100);
		if (shownWidth < 0) shownWidth = target;
		shownWidth = approach(shownWidth, target, dt, 12f);
		int w = Math.round(shownWidth) + PAD * 2;

		int rows = 1 + crystalLines.length + 1 + stats.length;
		String hist = cfg.history == null ? "" : cfg.history;
		int h = rows * lh + PAD * 2 + BAR_H + 3 + (rt.timerRunning() && cfg.bestTimeMs > 0 ? BAR_H + 3 : 0) + (hist.isEmpty() ? 0 : 7);

		// ---------- draw (slides in from the left, scaled by hudScale)
		float slide = (1f - easeOutCubic(visibility)) * -(w * cfg.hudScale + cfg.hudX + 10);
		screenRight = cfg.hudX + slide + w * cfg.hudScale;
		screenBottom = cfg.hudY + h * cfg.hudScale;
		g.pose().pushMatrix();
		g.pose().translate(cfg.hudX + slide, cfg.hudY);
		g.pose().scale(cfg.hudScale, cfg.hudScale);

		g.fill(0, 0, w, h, 0x90000000);
		g.fillGradient(0, 0, 2, h, 0xFFAA55FF, 0xFF5522AA);

		int y = PAD;
		g.text(font, header, PAD, y, 0xFFFFFFFF, true);
		y += lh;

		// Crystal rows: a coloured flash + nudge when a crystal changes state
		for (Crystal c : Crystal.values()) {
			long changed = rt.changedAt(c);
			float since = changed == 0 ? 99f : (ms - changed) / 1000f;
			float cur = rowSlide.getOrDefault(c, 0f);
			// Kick once per change (tracked by timestamp so low FPS can't skip it)
			if (changed != 0 && !Long.valueOf(changed).equals(seenChange.get(c))) {
				seenChange.put(c, changed);
				if (since < 1f) cur = 6f;
			}
			cur = approach(cur, 0f, dt, 9f);
			rowSlide.put(c, cur);

			if (since < 1.2f) {
				int a = (int) ((1f - since / 1.2f) * 0x80);
				g.fill(2, y - 1, w, y + lh - 1, (a << 24) | (rt.state(c).color & 0xFFFFFF));
			}
			// Crystal icon: the real SkyBlock crystal, dimmed and pulsing while you still need it
			int gx = PAD - 1;
			int gy = y;
			Crystal.State s = rt.state(c);
			g.pose().pushMatrix();
			g.pose().translate(gx, gy - 0.5f);
			g.pose().scale(0.5f, 0.5f);
			g.item(SkyItems.CRYSTALS[c.ordinal()].get(), 0, 0);
			g.pose().popMatrix();
			if (s == Crystal.State.MISSING) {
				float p = 0.55f + 0.45f * (float) Math.sin(ms / 300.0 + c.ordinal());
				g.fill(gx, gy - 1, gx + 8, gy + 8, ((int) (0x90 * p) << 24));
			}
			g.pose().pushMatrix();
			g.pose().translate(cur, 0f);
			g.text(font, c.display, PAD + 10, y, c.color, true);
			g.text(font, crystalLines[c.ordinal()], PAD + nameCol, y, 0xFFFFFFFF, true);
			g.pose().popMatrix();
			y += lh;
		}

		// Progress bar: found counts half, placed counts full
		float progress = (placed + 0.5f * (have - placed)) / 5f;
		shownProgress = approach(shownProgress, progress, dt, 8f);
		int barW = w - PAD * 2;
		g.fill(PAD, y, PAD + barW, y + BAR_H, 0xFF222222);
		int fillW = Math.round(barW * shownProgress);
		int barCol = have == 5 ? lerp(0xFF55FF55, 0xFFAAFFAA, 0.5f + 0.5f * (float) Math.sin(ms / 150.0)) : 0xFFAA55FF;
		g.fill(PAD, y, PAD + fillW, y + BAR_H, barCol);
		// shine sweeping across the filled part
		if (fillW > 4) {
			int sx = PAD + (int) ((ms / 6) % (fillW + 20)) - 10;
			g.fill(Math.max(PAD, sx), y, Math.min(PAD + fillW, sx + 6), y + BAR_H, 0x60FFFFFF);
		}
		y += BAR_H + 3;

		// PB pace bar: how far into your best time you are (green -> red as you fall behind)
		if (rt.timerRunning() && cfg.bestTimeMs > 0) {
			float pace = Math.min(1.25f, rt.elapsed() / (float) cfg.bestTimeMs);
			shownPace = approach(shownPace, pace, dt, 10f);
			g.fill(PAD, y, PAD + barW, y + BAR_H, 0xFF222222);
			int paceCol = shownPace < 0.8f ? 0xFF55FF55 : shownPace < 1f ? lerp(0xFF55FF55, 0xFFFFAA00, (shownPace - 0.8f) / 0.2f) : 0xFFFF5555;
			g.fill(PAD, y, PAD + Math.round(barW * Math.min(1f, shownPace)), y + BAR_H, paceCol);
			y += BAR_H + 3;
		}

		g.text(font, summary, PAD, y, 0xFFFFFFFF, true);
		y += lh;
		for (String l : stats) {
			g.text(font, l, PAD, y, 0xFFFFFFFF, true);
			y += lh;
		}

		// Last spins
		int px = PAD;
		for (int i = 0; i < hist.length(); i++) {
			char ch = hist.charAt(i);
			int col = ch == 'A' ? 0xFFFFAA00 : ch == 'D' ? 0xFFFF55FF : ch == 'P' ? 0xFF55FF55 : 0xFF663333;
			g.fill(px, y + 1, px + 5, y + 6, col);
			px += 7;
		}

		g.pose().popMatrix();
	}

	// ---------------------------------------------------------------- helpers

	/** Frame-rate independent exponential approach. */
	private static float approach(float cur, float target, float dt, float rate) {
		return target + (cur - target) * (float) Math.exp(-rate * dt);
	}

	private static float easeOutCubic(float u) {
		float i = 1 - Math.max(0, Math.min(1, u));
		return 1 - i * i * i;
	}

	private static int dim(int argb, float f) {
		int r = (int) (((argb >> 16) & 0xFF) * f), gg = (int) (((argb >> 8) & 0xFF) * f), b = (int) ((argb & 0xFF) * f);
		return 0xFF000000 | (r << 16) | (gg << 8) | b;
	}

	private static int lerp(int a, int b, float f) {
		f = Math.max(0, Math.min(1, f));
		int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
		int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
		return 0xFF000000 | ((int) (ar + (br - ar) * f) << 16) | ((int) (ag + (bg - ag) * f) << 8) | (int) (ab + (bb - ab) * f);
	}

	private static String colorCode(Crystal.State s) {
		return switch (s) {
			case MISSING -> "§c";
			case FOUND -> "§e";
			case PLACED -> "§a";
		};
	}
}
