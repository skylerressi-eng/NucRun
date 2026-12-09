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

	// Tab "Crystals:" widget, e.g. " Jade: ✔ Placed" / " Amber: ✖ Not Found" / " Topaz: ✔ Found".
	// Parsed loosely (name + status word or tick/cross, any order) so small format changes don't break it.
	private static final Pattern TAB_LINE = Pattern.compile("^\\s*[✔✖]?\\s*" + NAMES + "\\b(?: Crystal)?:?\\s*(.{0,20})$", Pattern.CASE_INSENSITIVE);
	private static final Pattern TAB_AREA = Pattern.compile("^\\s*Area:\\s*(.+?)\\s*$");
	// Chat
	private static final Pattern CRYSTAL_NAME = Pattern.compile(NAMES + " Crystal", Pattern.CASE_INSENSITIVE);
	private static final Pattern PLACED = Pattern.compile("(?:placed|deposited) (?:the |an? |your )?" + NAMES + " Crystal", Pattern.CASE_INSENSITIVE);
	private static final Pattern FOUND_INLINE = Pattern.compile("(?:found|obtained) (?:the |an? |your )?" + NAMES + " Crystal", Pattern.CASE_INSENSITIVE);
	// Player / channel chat on Hypixel arrives as server messages too: "[MVP+] Name: msg", "Party > ...: msg", "From ...: msg"
	private static final Pattern PLAYER_CHAT = Pattern.compile("^(?:Party|Guild|Officer|Co-op) >|^(?:From|To) |: ");
	// Real format (matches SkyHanni): header, one 4-space-indented line per reward, then a ▬▬▬ divider
	// Must start the line: Hypixel sends "  CRYSTAL NUCLEUS LOOT BUNDLE"; an echoed command or error message containing the words won't count
	private static final Pattern LOOT_BUNDLE = Pattern.compile("^\\s*CRYSTAL NUCLEUS LOOT BUNDLE\\b", Pattern.CASE_INSENSITIVE);
	private static final Pattern LOOT_END = Pattern.compile("^▬{20,}$");
	private static final long LOOT_TIMEOUT_MS = 3000;

	private static final long TAB_GRACE_MS = 15_000;

	public static final RunTracker INSTANCE = new RunTracker();

	private final Map<Crystal, Crystal.State> states = new EnumMap<>(Crystal.class);
	private final Map<Crystal, Long> splits = new EnumMap<>(Crystal.class);
	private final Map<Crystal, Long> changedAt = new EnumMap<>(Crystal.class);
	private final long sessionStart = System.currentTimeMillis();
	private long firstRunAt = 0;

	private long runStart = 0;          // 0 = timer not running
	private long lastRunTime = 0;
	private long lastCompletion = 0;
	private long awaitingFoundUntil = 0;
	private int sessionRuns = 0;
	private String area = "";
	private int tabCooldown = 0;

	// Loot block currently being read
	private boolean inLoot = false;
	private long lootStarted = 0;
	private final java.util.List<String> loot = new java.util.ArrayList<>();
	private long pendingRunTime = -1;
	private final Map<String, Long> pendingSplits = new java.util.HashMap<>();

	private RunTracker() {
		resetCrystals();
	}

	// ------------------------------------------------------------------ getters

	public Crystal.State state(Crystal c) { return states.get(c); }
	public Long split(Crystal c) { return splits.get(c); }
	/** System time the crystal last changed state, 0 if never. */
	public long changedAt(Crystal c) { return changedAt.getOrDefault(c, 0L); }
	public long sessionStart() { return sessionStart; }

	/** Runs per hour this session, measured from the start of your first run. */
	public double runsPerHour() {
		if (sessionRuns == 0) return 0;
		long from = firstRunAt != 0 ? firstRunAt : sessionStart;
		double hours = (System.currentTimeMillis() - from) / 3_600_000.0;
		return hours < 2.0 / 60 ? 0 : sessionRuns / hours;
	}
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
		changedAt.clear();
	}

	/** Clears session-only numbers (used by /nucrun resetstats). */
	public void resetSession() {
		sessionRuns = 0;
		firstRunAt = 0;
		lastRunTime = 0;
	}

	public void startTimer() {
		runStart = System.currentTimeMillis();
		if (firstRunAt == 0) firstRunAt = runStart;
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
		changedAt.put(c, System.currentTimeMillis());
		if (s != Crystal.State.MISSING) {
			// First crystal of a run starts the clock automatically
			if (runStart == 0 && System.currentTimeMillis() - lastCompletion > 10_000) startTimer();
			if (runStart != 0) splits.putIfAbsent(c, elapsed());
		}
	}

	/** Called when the nucleus is completed. */
	public boolean completeRun() {
		long now = System.currentTimeMillis();
		if (now - lastCompletion < 10_000) return false; // de-dupe multi-line loot messages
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
		pendingRunTime = runStart != 0 ? lastRunTime : -1;
		pendingSplits.clear();
		for (Map.Entry<Crystal, Long> e : splits.entrySet()) pendingSplits.put(e.getKey().display, e.getValue());
		runStart = 0;
		resetCrystals();
		inLoot = true;
		lootStarted = now;
		loot.clear();
		SlotMachine.INSTANCE.spin();
		return true;
	}

	/** Loot block finished (divider seen, or timed out): log the run and let the machine stop. */
	private void finishLoot() {
		if (!inLoot) return;
		inLoot = false;
		NucConfig cfg = NucConfig.get();
		cfg.logRun(new NucConfig.RunRecord(lootStarted, pendingRunTime, new java.util.ArrayList<>(loot), new java.util.HashMap<>(pendingSplits)));
		cfg.save();
		SlotMachine.INSTANCE.lootComplete(Prices.INSTANCE.evaluate(loot));
	}

	public boolean readingLoot() { return inLoot; }

	// ------------------------------------------------------------------ chat

	public void onChat(Component message) {
		String text = ChatFormatting.stripFormatting(message.getString());
		if (text == null || text.isBlank()) return;

		String[] lines = text.split("\n");
		for (String line : lines) {
			String l = line.trim();
			if (!isPlayerChat(l)) handleLine(l);
		}
		// Then let the slot machine read the loot lines (a completion in this same message has already started the spin)
		for (String line : lines) {
			String l = line.trim();
			if (!l.isEmpty() && !isPlayerChat(l)) SlotMachine.INSTANCE.onLootLine(l);
		}
	}

	/** True for messages typed by players (public, party, guild, DMs) so nobody can fake a run or a jackpot. */
	static boolean isPlayerChat(String line) {
		return PLAYER_CHAT.matcher(line).find();
	}

	private void handleLine(String line) {
		if (line.isEmpty()) return;
		long now = System.currentTimeMillis();

		if (LOOT_BUNDLE.matcher(line).find()) {
			completeRun();
			return;
		}
		if (inLoot) {
			if (LOOT_END.matcher(line).matches()) {
				finishLoot();
			} else if (!line.equalsIgnoreCase("REWARDS") && !line.startsWith("▬")) {
				loot.add(line);
			}
			return; // reward lines are never crystal messages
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
		Prices.INSTANCE.tick();
		if (inLoot && System.currentTimeMillis() - lootStarted > LOOT_TIMEOUT_MS) finishLoot();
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
				Crystal.State s = parseTabState(line);
				if (s == null) continue;
				long now = System.currentTimeMillis();
				// The tab widget lags behind chat by a few seconds:
				//  - right after a run it still says Placed: don't resurrect the crystals (or restart the timer)
				//  - right after chat says Found it may still say Not Found: don't undo it
				if (now - lastCompletion < TAB_GRACE_MS) continue;
				boolean downgrade = s.ordinal() < states.get(c).ordinal();
				if (downgrade && now - changedAt(c) < TAB_GRACE_MS) continue;
				if (s == Crystal.State.MISSING) {
					if (states.get(c) != Crystal.State.MISSING) {
						states.put(c, s);
						splits.remove(c);
						changedAt.put(c, now);
					}
				} else {
					setState(c, s);
				}
			}
		}
		area = newArea;
	}

	/** Status from a tab line: words win over symbols ("Not Found" contains "Found"). */
	static Crystal.State parseTabState(String line) {
		String l = line.toLowerCase(Locale.ROOT);
		if (l.contains("placed")) return Crystal.State.PLACED;
		if (l.contains("not found") || l.contains("missing")) return Crystal.State.MISSING;
		if (l.contains("found")) return Crystal.State.FOUND;
		if (l.contains("✖")) return Crystal.State.MISSING;
		if (l.contains("✔")) return Crystal.State.FOUND;
		return null;
	}

	// ------------------------------------------------------------------ util

	public static String formatTime(long ms) {
		long totalSec = ms / 1000;
		long h = totalSec / 3600, m = (totalSec / 60) % 60, s = totalSec % 60, tenths = (ms / 100) % 10;
		if (h > 0) return String.format("%d:%02d:%02d", h, m, s);
		return String.format("%d:%02d.%d", m, s, tenths);
	}
}
