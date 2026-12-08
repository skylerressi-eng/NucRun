package com.nucrun;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.List;

/** The crystal checklist / timer / run counter panel. */
public final class TrackerHud {
	private TrackerHud() {}

	public static void render(GuiGraphicsExtractor g) {
		NucConfig cfg = NucConfig.get();
		RunTracker rt = RunTracker.INSTANCE;
		Minecraft mc = Minecraft.getInstance();
		if (!cfg.hudEnabled) return;
		if (cfg.onlyInCrystalHollows && !rt.inCrystalHollows()) return;

		Font font = mc.font;
		List<String> lines = new ArrayList<>();
		List<Integer> colors = new ArrayList<>();

		// Header + timer
		String time = rt.timerRunning() ? "§f" + RunTracker.formatTime(rt.elapsed())
				: rt.lastRunTime() > 0 ? "§7" + RunTracker.formatTime(rt.lastRunTime()) + " §8(last)" : "§70:00.0";
		lines.add("§d§lNucleus Run  §r⏱ " + time);
		colors.add(0xFFFFFFFF);

		// Crystals
		for (Crystal c : Crystal.values()) {
			Crystal.State s = rt.state(c);
			Long split = rt.split(c);
			String sp = split != null ? " §8" + RunTracker.formatTime(split) : "";
			lines.add("§l■ §r" + pad(c.display) + "§r" + colorCode(s) + s.label + sp);
			colors.add(c.color);
		}

		// Summary
		boolean missing = rt.count(Crystal.State.MISSING) == 0 ? false : true;
		int placed = rt.count(Crystal.State.PLACED);
		int have = rt.count(Crystal.State.FOUND) + placed;
		lines.add(!missing ? "§a§lAll crystals! §7(" + placed + "/5 placed)"
				: "§7Have §f" + have + "/5 §7Placed §a" + placed + "/5");
		colors.add(0xFFFFFFFF);

		// Stats
		String avg = cfg.timedRuns > 0 ? RunTracker.formatTime(cfg.totalTimeMs / cfg.timedRuns) : "-";
		String best = cfg.bestTimeMs > 0 ? RunTracker.formatTime(cfg.bestTimeMs) : "-";
		lines.add("§7Runs §f" + cfg.totalRuns + " §8(§7session §f" + rt.sessionRuns() + "§8)");
		colors.add(0xFFFFFFFF);
		lines.add("§7Best §a" + best + " §7Avg §e" + avg);
		colors.add(0xFFFFFFFF);
		lines.add("§7Dry streak §c" + cfg.dryStreak + " §7Jackpots §6" + (cfg.alloys + cfg.dyes));
		colors.add(0xFFFFFFFF);

		int w = 0;
		for (String l : lines) w = Math.max(w, font.width(l));
		int x = cfg.hudX, y = cfg.hudY;
		int h = lines.size() * (font.lineHeight + 1) + 6;
		g.fill(x, y, x + w + 8, y + h, 0x90000000);
		g.fill(x, y, x + 2, y + h, 0xFFAA55FF);
		for (int i = 0; i < lines.size(); i++) {
			g.text(font, lines.get(i), x + 5, y + 4 + i * (font.lineHeight + 1), colors.get(i), true);
		}
	}

	private static String pad(String s) {
		return s + " ".repeat(Math.max(1, 10 - s.length()));
	}

	private static String colorCode(Crystal.State s) {
		return switch (s) {
			case MISSING -> "§c";
			case FOUND -> "§e";
			case PLACED -> "§a";
		};
	}
}
