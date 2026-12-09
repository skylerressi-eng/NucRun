package com.nucrun;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Persistent settings + lifetime stats, saved to config/nucrun.json. */
public class NucConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("nucrun.json");

	// --- settings ---
	public boolean hudEnabled = true;
	public boolean onlyInCrystalHollows = true;
	public boolean slotMachineEnabled = true;
	public boolean sounds = true;
	public int hudX = 4;
	public int hudY = 4;

	// --- lifetime stats ---
	public int totalRuns = 0;
	public long bestTimeMs = 0;
	public long totalTimeMs = 0;
	public int timedRuns = 0;
	public int spins = 0;
	public int alloys = 0;
	public int dyes = 0;
	public int dryStreak = 0;
	public int bestDryStreak = 0;
	/** Last spins, oldest first: A = alloy, D = dye, X = fail. */
	public String history = "";
	public float hudScale = 1f;
	public float slotScale = 1f;
	/** "og" = SkyBlock chest menu, "casino" = the slot-machine cabinet. */
	public String slotStyle = "og";
	/** Run cost: "parts" (Jungle Key + 6 robot parts), "apparatus" (Key + Precursor Apparatus), "key" or "none". */
	public String costMode = "parts";
	/** If above 0, a fixed run cost in coins that overrides costMode. */
	public long fixedCost = 0;
	public int profits;
	public long totalProfit;

	public boolean ogStyle() {
		return !"casino".equals(slotStyle);
	}
	/** Most recent runs, oldest first (capped). */
	public java.util.List<RunRecord> runs = new java.util.ArrayList<>();

	public static final int MAX_RUNS = 100;

	public static final class RunRecord {
		public long at;          // epoch ms the run finished
		public long timeMs;      // run duration, -1 if untimed
		public java.util.List<String> loot;
		/** Crystal name -> ms into the run when it was found/placed. */
		public java.util.Map<String, Long> splits;

		public RunRecord() {}

		public RunRecord(long at, long timeMs, java.util.List<String> loot, java.util.Map<String, Long> splits) {
			this.at = at;
			this.timeMs = timeMs;
			this.loot = loot;
			this.splits = splits;
		}

		public boolean has(String needle) {
			if (loot == null) return false;
			for (String l : loot) if (l.toLowerCase(java.util.Locale.ROOT).contains(needle)) return true;
			return false;
		}
	}

	public void logRun(RunRecord r) {
		if (runs == null) runs = new java.util.ArrayList<>();
		runs.add(r);
		while (runs.size() > MAX_RUNS) runs.remove(0);
	}

	public void pushHistory(char c) {
		history = (history == null ? "" : history) + c;
		if (history.length() > 12) history = history.substring(history.length() - 12);
	}

	private static NucConfig instance;

	public static NucConfig get() {
		if (instance == null) load();
		return instance;
	}

	public static void load() {
		try {
			if (Files.exists(FILE)) {
				instance = GSON.fromJson(Files.readString(FILE), NucConfig.class);
			}
		} catch (Exception e) {
			NucRunClient.LOGGER.warn("Could not read nucrun.json, using defaults", e);
		}
		if (instance == null) instance = new NucConfig();
		if (instance.history == null) instance.history = "";
		if (!(instance.hudScale >= 0.5f && instance.hudScale <= 3f)) instance.hudScale = 1f; // also catches NaN
		if (!(instance.slotScale >= 0.5f && instance.slotScale <= 2.5f)) instance.slotScale = 1f;
		if (instance.runs == null) instance.runs = new java.util.ArrayList<>();
		instance.runs.removeIf(r -> r == null);
		if (instance.history.length() > 12) instance.history = instance.history.substring(instance.history.length() - 12);
	}

	public void save() {
		try {
			Files.createDirectories(FILE.getParent());
			Files.writeString(FILE, GSON.toJson(this));
		} catch (IOException e) {
			NucRunClient.LOGGER.warn("Could not save nucrun.json", e);
		}
	}
}
