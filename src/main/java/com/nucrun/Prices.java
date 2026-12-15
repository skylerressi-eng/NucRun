package com.nucrun;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prices a nucleus run with Hypixel's public bazaar (no API key needed), so the slot machine can tell a
 * profitable run from a losing one. Cost follows SkyHanni's convention: a Jungle Key plus the six robot parts
 * (or a Precursor Apparatus) per run. Loot is valued at instant-sell, costs at instant-buy.
 */
final class Prices {
	static final Prices INSTANCE = new Prices();

	private static final String ITEMS_URL = "https://api.hypixel.net/v2/resources/skyblock/items";
	private static final String BAZAAR_URL = "https://api.hypixel.net/v2/skyblock/bazaar";
	private static final long BAZAAR_TTL_MS = 20 * 60_000L, RETRY_MS = 60_000L;
	static final String[] ROBOT_PARTS = {"CONTROL_SWITCH", "ELECTRON_TRANSMITTER", "FTX_3070", "ROBOTRON_REFLECTOR",
			"SUPERLITE_MOTOR", "SYNTHETIC_HEART"};
	// "Gemstone Mixture x2", "2x Gemstone Mixture", "Gemstone Mixture"
	private static final Pattern AMOUNT = Pattern.compile("^(?:([\\d,]+)x )?(.+?)(?: x([\\d,]+))?$");

	private volatile Map<String, String> nameToId = Map.of();
	private volatile Map<String, double[]> bazaar = Map.of(); // id -> {instant sell, instant buy}
	private volatile long bazaarAt, itemsAt, lastAttempt;
	private volatile boolean fetching;

	private Prices() {}

	/** Called every client tick; starts a background refresh when prices are missing or stale. */
	void tick() {
		long now = System.currentTimeMillis();
		if (fetching || now - lastAttempt < RETRY_MS) return;
		boolean needItems = itemsAt == 0, needBazaar = now - bazaarAt > BAZAAR_TTL_MS;
		if (!needItems && !needBazaar) return;
		fetching = true;
		lastAttempt = now;
		Thread t = new Thread(() -> {
			try {
				if (needItems) loadItems();
				loadBazaar();
			} catch (Throwable e) {
				NucRunClient.LOGGER.warn("NucRun: couldn't load bazaar prices: {}", e.toString());
			} finally {
				fetching = false;
			}
		}, "NucRun-prices");
		t.setDaemon(true);
		t.start();
	}

	boolean ready() {
		return bazaarAt > 0 && itemsAt > 0;
	}

	// Plain HttpURLConnection (java.base): some launchers bundle a trimmed Java without the java.net.http module
	private JsonObject get(String url) throws Exception {
		HttpURLConnection con = (HttpURLConnection) URI.create(url).toURL().openConnection();
		try {
			con.setConnectTimeout(10_000);
			con.setReadTimeout(20_000);
			con.setRequestProperty("User-Agent", "NucRun-mod");
			int code = con.getResponseCode();
			if (code != 200) throw new IllegalStateException("HTTP " + code + " from " + url);
			try (InputStream in = con.getInputStream()) {
				return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
			}
		} finally {
			con.disconnect();
		}
	}

	private void loadItems() throws Exception {
		Map<String, String> map = new HashMap<>();
		for (JsonElement e : get(ITEMS_URL).getAsJsonArray("items")) {
			JsonObject o = e.getAsJsonObject();
			if (!o.has("id") || !o.has("name")) continue;
			map.putIfAbsent(key(o.get("name").getAsString()), o.get("id").getAsString());
		}
		nameToId = map;
		itemsAt = System.currentTimeMillis();
	}

	private void loadBazaar() throws Exception {
		Map<String, double[]> map = new HashMap<>();
		JsonObject products = get(BAZAAR_URL).getAsJsonObject("products");
		for (Map.Entry<String, JsonElement> e : products.entrySet()) {
			JsonObject q = e.getValue().getAsJsonObject().getAsJsonObject("quick_status");
			if (q == null) continue;
			map.put(e.getKey(), new double[]{q.get("sellPrice").getAsDouble(), q.get("buyPrice").getAsDouble()});
		}
		bazaar = map;
		bazaarAt = System.currentTimeMillis();
	}

	private static String key(String name) {
		return name.replaceAll("§.", "").trim().toLowerCase(Locale.ROOT);
	}

	double sell(String id) {
		double[] p = bazaar.get(id);
		return p == null ? 0 : p[0];
	}

	double buy(String id) {
		double[] p = bazaar.get(id);
		return p == null ? 0 : p[1];
	}

	/** Item id for a loot line's item name (null if unknown). */
	String idFor(String name) {
		String k = key(name);
		if (k.contains("lapidary")) return "ENCHANTMENT_LAPIDARY_1";
		if (k.contains("fortune iv")) return "ENCHANTMENT_FORTUNE_4";
		return nameToId.get(k);
	}

	/** One priced loot line. */
	record Line(String name, String id, int amount, double value) {}

	/** What a run was worth. */
	record Eval(boolean priced, double value, double cost, List<Line> lines, String topId, String topName) {
		double profit() {
			return value - cost;
		}
	}

	/** Cost of one run according to the player's /nucrun cost setting. */
	double runCost() {
		NucConfig cfg = NucConfig.get();
		if (cfg.fixedCost > 0) return cfg.fixedCost;
		String mode = cfg.costMode == null ? "parts" : cfg.costMode;
		double key = buy("JUNGLE_KEY");
		return switch (mode) {
			case "none" -> 0;
			case "key" -> key;
			case "apparatus" -> key + buy("PRECURSOR_APPARATUS");
			default -> {
				double parts = 0;
				for (String p : ROBOT_PARTS) parts += buy(p);
				yield key + parts;
			}
		};
	}

	Eval evaluate(List<String> loot) {
		List<Line> lines = new ArrayList<>();
		double value = 0, best = -1;
		String topId = null, topName = null;
		for (String raw : loot) {
			String text = raw.replaceAll("§.", "").trim();
			if (text.isEmpty() || text.contains(" Powder")) continue; // powder has no coin value
			Matcher m = AMOUNT.matcher(text);
			if (!m.matches()) continue;
			String a = m.group(1) != null ? m.group(1) : m.group(3);
			int amount = 1;
			try {
				if (a != null) amount = Integer.parseInt(a.replace(",", ""));
			} catch (NumberFormatException ignored) {
			}
			String name = m.group(2);
			String id = idFor(name);
			double v = id == null ? 0 : sell(id) * amount;
			lines.add(new Line(name, id, amount, v));
			value += v;
			if (id != null && v > best) {
				best = v;
				topId = id;
				topName = name;
			}
		}
		return new Eval(ready(), value, ready() ? runCost() : 0, lines, topId, topName);
	}

	/** 1234567 -> "1.23M", 45600 -> "45.6k". */
	static String coins(double v) {
		double a = Math.abs(v);
		String s;
		if (a >= 1e9) s = String.format(Locale.ROOT, "%.2fB", a / 1e9);
		else if (a >= 1e6) s = String.format(Locale.ROOT, "%.2fM", a / 1e6);
		else if (a >= 1e3) s = String.format(Locale.ROOT, "%.1fk", a / 1e3);
		else s = String.valueOf(Math.round(a));
		return (v < 0 ? "-" : "") + s;
	}
}
