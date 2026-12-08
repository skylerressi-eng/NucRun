package com.nucrun;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tracks which crystals you have, the run timer and the run counter.
 * State comes from two sources: chat messages (instant) and the
 * "Crystals" tab list widget (authoritative, re-synced every second).
 */
public final class RunTracker {
	private static final String NAMES = "(Amber|Amethyst|Jade|Sapphire|Topaz)";

	// Tab widget, e.g. " Jade: ✔ Placed" / " Amber: ✖ Not Found" / " Topaz: ✔ Found"
	private static final Pattern TAB_LINE = Pattern.compile("^\\s*" + NAMES + ":\\s*[✔✖]?\\s*(Placed|Found|Not Found)\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern TAB_AREA = Pattern.compile("^\\s*Area:\\s*(.+?)\\s*$");
	// Chat
	private static final Pattern CRYSTAL_NAME = Pattern.compile(NAMES + " Crystal", Pattern.CASE_INSENSITIVE);
	private static final Pattern PLACED = Pattern.compile("(?:placed|deposited) (?:the |an? |your )?" + NAMES + " Crystal", Pattern.CASE_INSENSITIVE);
	private static final Pattern FOUND_INLINE = Pattern.compile("(?:found|obtained) (?:the |an? |your )?" + NAMES + " Crystal", Pattern.CASE_INSENSITIVE);
	private static final Pattern LOOT_BUNDLE = Pattern.compile("(CRYSTAL NUCLEUS LOOT BUNDLE|Crystal Loot Bundle|Nucleus Loot)", Pattern.CASE_INSENSITIVE);

	public static final RunTracker INSTANCE = new RunTracker();

	private final Map<Crystal, Crystal.State> states = new EnumMap<>(Crystal.class);
	private final Map<Crystal, Long> splits = new EnumMap<>(Crystal.class);

	private long runStart = 0;          // 0 = timer not running
	private long lastRunTime = 0;
	private long lastCompletion = 0;
	private long awaitingFoundUntil = 0;
	private int sessionRuns = 0;
	private String area = "";
	private int tabCooldown = 0;

	private RunTracker() {
		resetCrystals();
	}

	// ------------------------------------------------------------------ getters

	public Crystal.State state(Crystal c) { return states.get(c); }
	public Long split(Crystal c) { return splits.get(c); }
	public int sessionRuns() { return sessionRuns; }
	public long lastRunTime() { return lastRunTime; }
	public boolean timerRunning() { return runStart != 0; }
	public long elapsed() { return runStart == 0 ? 0 : System.currentTimeMillis() - runStart; }
	public String area() { return area; }

	public boolean inCrystalHollows() {
		return area.toLowerCase(Locale.ROOT).contains("crystal hollows");
	}

	public int count(Crystal.State s) {
		int n = 0;
		for (Crystal.State v : states.values()) if (v == s) n++;
		return n;
	}

	// ------------------------------------------------------------------ actions

	public void resetCrystals() {
		for (Crystal c : Crystal.values()) states.put(c, Crystal.State.MISSING);
		splits.clear();
	}

	public void startTimer() {
		runStart = System.currentTimeMillis();
		splits.clear();
	}

	public void stopTimer() {
		runStart = 0;
	}

	private void setState(Crystal c, Crystal.State s) {
		Crystal.State old = states.get(c);
		if (old == s) return;
		// Never downgrade PLACED -> FOUND from a late message
		if (old == Crystal.State.PLACED && s == Crystal.State.FOUND) return;
		states.put(c, s);
		if (s != Crystal.State.MISSING) {
			// First crystal of a run starts the clock automatically
			if (runStart == 0 && System.currentTimeMillis() - lastCompletion > 10_000) startTimer();
			if (runStart != 0) splits.putIfAbsent(c, elapsed());
		}
	}

	/** Called when the nucleus is completed. */
	public void completeRun() {
		long now = System.currentTimeMillis();
		if (now - lastCompletion < 10_000) return; // de-dupe multi-line loot messages
		lastCompletion = now;

		NucConfig cfg = NucConfig.get();
		cfg.totalRuns++;
		sessionRuns++;
		if (runStart != 0) {
			lastRunTime = now - runStart;
			cfg.timedRuns++;
			cfg.totalTimeMs += lastRunTime;
			boolean pb = cfg.bestTimeMs == 0 || lastRunTime < cfg.bestTimeMs;
			if (pb) cfg.bestTimeMs = lastRunTime;
			NucRunClient.chat("§d§lNucleus run #" + cfg.totalRuns + " §7done in §f" + formatTime(lastRunTime)
					+ (pb ? " §6§l(NEW PB!)" : " §7(PB " + formatTime(cfg.bestTimeMs) + ")"));
		} else {
			NucRunClient.chat("§d§lNucleus run #" + cfg.totalRuns + " §7done!");
		}
		cfg.save();
		runStart = 0;
		resetCrystals();
		SlotMachine.INSTANCE.spin();
	}

	// ------------------------------------------------------------------ chat

	public void onChat(Component message) {
		String text = ChatFormatting.stripFormatting(message.getString());
		if (text == null || text.isBlank()) return;

		for (String line : text.split("\n")) {
			handleLine(line.trim());
		}
		// Let the slot machine look at the loot lines (after a completion in this message started a spin)
		SlotMachine.INSTANCE.onLootLine(text);
	}

	private void handleLine(String line) {
		if (line.isEmpty()) return;
		long now = System.currentTimeMillis();

		if (LOOT_BUNDLE.matcher(line).find()) {
			completeRun();
			return;
		}

		Matcher m = PLACED.matcher(line);
		if (m.find()) {
			setState(Crystal.byName(m.group(1)), Crystal.State.PLACED);
			return;
		}

		m = FOUND_INLINE.matcher(line);
		if (m.find()) {
			setState(Crystal.byName(m.group(1)), Crystal.State.FOUND);
			return;
		}

		// "✦ CRYSTAL FOUND (2/5)" followed by a line with "Jade Crystal"
		String upper = line.toUpperCase(Locale.ROOT);
		if (upper.contains("CRYSTAL FOUND")) {
			awaitingFoundUntil = now + 3000;
			m = CRYSTAL_NAME.matcher(line);
			if (m.find()) {
				setState(Crystal.byName(m.group(1)), Crystal.State.FOUND);
				awaitingFoundUntil = 0;
			}
			return;
		}
		if (awaitingFoundUntil > now) {
			m = CRYSTAL_NAME.matcher(line);
			if (m.find()) {
				setState(Crystal.byName(m.group(1)), Crystal.State.FOUND);
				awaitingFoundUntil = 0;
			}
		}
	}

	// ------------------------------------------------------------------ tab list

	public void tick(Minecraft mc) {
		if (--tabCooldown > 0) return;
		tabCooldown = 20;

		ClientPacketListener conn = mc.getConnection();
		if (conn == null) {
			area = "";
			return;
		}
		String newArea = "";
		for (PlayerInfo info : conn.getListedOnlinePlayers()) {
			Component name = info.getTabListDisplayName();
			if (name == null) continue;
			String line = ChatFormatting.stripFormatting(name.getString());
			if (line == null) continue;

			Matcher m = TAB_AREA.matcher(line);
			if (m.find()) {
				newArea = m.group(1);
				continue;
			}
			m = TAB_LINE.matcher(line);
			if (m.find()) {
				Crystal c = Crystal.byName(m.group(1));
				String st = m.group(2).toLowerCase(Locale.ROOT);
				Crystal.State s = st.equals("placed") ? Crystal.State.PLACED
						: st.equals("found") ? Crystal.State.FOUND : Crystal.State.MISSING;
				// Hypixel resets the widget after a run; don't let a stale tab undo chat-detected progress
				if (s == Crystal.State.MISSING && states.get(c) != Crystal.State.MISSING
						&& System.currentTimeMillis() - lastCompletion > 15_000) {
					states.put(c, s);
				} else if (s != Crystal.State.MISSING) {
					setState(c, s);
				}
			}
		}
		area = newArea;
	}

	// ------------------------------------------------------------------ util

	public static String formatTime(long ms) {
		long totalSec = ms / 1000;
		long h = totalSec / 3600, m = (totalSec / 60) % 60, s = totalSec % 60, tenths = (ms / 100) % 10;
		if (h > 0) return String.format("%d:%02d:%02d", h, m, s);
		return String.format("%d:%02d.%d", m, s, tenths);
	}
}
