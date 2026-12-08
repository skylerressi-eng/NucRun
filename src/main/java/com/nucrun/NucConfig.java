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
