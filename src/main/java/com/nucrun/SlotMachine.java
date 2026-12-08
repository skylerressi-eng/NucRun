package com.nucrun;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.Holder;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;

/**
 * The loot slot machine. Spins after every nucleus run.
 * Hit Divan's Alloy -> three alloys line up. Hit a Dye -> three dyes.
 * Anything else -> the reels miss and it says FAILED.
 */
public final class SlotMachine {
	public static final SlotMachine INSTANCE = new SlotMachine();

	private static final Pattern ALLOY = Pattern.compile("Divan'?s Alloy", Pattern.CASE_INSENSITIVE);
	private static final Pattern DYE = Pattern.compile("\\bDye\\b");

	public enum Outcome { ALLOY, DYE, FAIL }

	enum Sym {
		ALLOY("Alloy", new ItemStack(Items.HEART_OF_THE_SEA), 0xFFFFAA00, 1),
		DYE("Dye", new ItemStack(Items.DYE.magenta()), 0xFFFF55FF, 1),
		MIXTURE("Mixture", new ItemStack(Items.AMETHYST_SHARD), 0xFFAA55FF, 6),
		GEM("Gem", new ItemStack(Items.EMERALD), 0xFF55FF55, 6),
		MITHRIL("Mithril", new ItemStack(Items.PRISMARINE_CRYSTALS), 0xFF55FFFF, 6),
		PART("Part", new ItemStack(Items.REPEATER), 0xFFFF5555, 5),
		JUNK("Junk", new ItemStack(Items.COAL), 0xFFAAAAAA, 5);

		final String label;
		final ItemStack icon;
		final int color;
		final int weight;

		Sym(String label, ItemStack icon, int color, int weight) {
			this.label = label;
			this.icon = icon;
			this.color = color;
			this.weight = weight;
		}
	}

	private static final Sym[] FILLERS = {Sym.MIXTURE, Sym.GEM, Sym.MITHRIL, Sym.PART, Sym.JUNK};
	private static final String[] FAIL_LINES = {
			"So close...", "The house always wins.", "One more run. Just one.", "RNGesus is busy.",
			"Gemstone Mixture moment.", "Next one's the one.", "Skill issue (it's RNG).", "Again. AGAIN."
	};

	// Timing (ms after the spin starts)
	private static final long RESOLVE_AT = 900;
	private static final long[] STOP_AT = {1700, 2500, 3400};
	private static final long SUSPENSE_EXTRA = 1500;
	private static final long RESULT_SHOW = 4500;
	private static final float SPEED = 22f; // symbols per second while free-spinning

	private final Random rng = new Random();
	private final Reel[] reels = {new Reel(), new Reel(), new Reel()};
	private final List<Particle> particles = new ArrayList<>();

	private boolean active = false;
	private boolean resolved = false;
	private boolean announced = false;
	private long start;
	private long finishAt;
	private Outcome pending = Outcome.FAIL;
	private Outcome forced = null;
	private Outcome result = null;
	private String failLine = "";
	private int lastTickSound = 0;

	private SlotMachine() {}

	public boolean active() { return active; }

	// ------------------------------------------------------------------ control

	/** Start a spin; outcome is decided by what loot shows up in chat. */
	public void spin() {
		if (!NucConfig.get().slotMachineEnabled) return;
		start = System.currentTimeMillis();
		active = true;
		resolved = false;
		announced = false;
		result = null;
		forced = null;
		pending = Outcome.FAIL;
		particles.clear();
		for (Reel r : reels) r.reset(rng.nextInt(1000));
		play(SoundEvents.NOTE_BLOCK_PLING, 0.7f, 1f);
	}

	/** Debug / testing: spin with a fixed outcome. */
	public void spinForced(Outcome outcome) {
		boolean enabled = NucConfig.get().slotMachineEnabled;
		NucConfig.get().slotMachineEnabled = true;
		spin();
		NucConfig.get().slotMachineEnabled = enabled;
		forced = outcome;
	}

	/** Every chat line passes through here. */
	public void onLootLine(String text) {
		boolean alloy = ALLOY.matcher(text).find();
		boolean dye = !alloy && DYE.matcher(text).find() && !text.contains(":"); // ignore player chat
		if (!alloy && !dye) return;
		Outcome hit = alloy ? Outcome.ALLOY : Outcome.DYE;

		if (active && !resolved) {
			// Alloy beats dye if both somehow drop
			if (pending != Outcome.ALLOY) pending = hit;
		} else if (!active && text.toUpperCase(Locale.ROOT).contains("DROP") && RunTracker.INSTANCE.inCrystalHollows()) {
			// A rare drop outside of a nucleus completion still deserves a jackpot spin
			spinForced(hit);
		}
	}

	// ------------------------------------------------------------------ resolve

	private void resolve() {
		resolved = true;
		Outcome out = forced != null ? forced : pending;
		forced = null;
		result = out;

		Sym[] land = new Sym[3];
		boolean nearMiss = false;
		Sym teaser = rng.nextBoolean() ? Sym.ALLOY : Sym.DYE;
		switch (out) {
			case ALLOY -> land[0] = land[1] = land[2] = Sym.ALLOY;
			case DYE -> land[0] = land[1] = land[2] = Sym.DYE;
			default -> {
				if (rng.nextFloat() < 0.4f) {
					// Near miss: two jackpots, third one just slides past
					nearMiss = true;
					land[0] = land[1] = teaser;
					land[2] = randomFiller();
				} else {
					do {
						for (int i = 0; i < 3; i++) land[i] = rng.nextFloat() < 0.15f ? teaser : randomFiller();
					} while (land[0] == land[1] && land[1] == land[2]);
				}
			}
		}

		boolean suspense = land[0] == land[1] && (land[0] == Sym.ALLOY || land[0] == Sym.DYE);
		long now = System.currentTimeMillis() - start;
		for (int i = 0; i < 3; i++) {
			long stop = STOP_AT[i] + (i == 2 && suspense ? SUSPENSE_EXTRA : 0);
			reels[i].planStop(now, stop, land[i]);
		}
		if (nearMiss) {
			// The jackpot symbol sits right under the payline. Painful.
			reels[2].strip.put(reels[2].target + 1, teaser);
		}
		finishAt = (suspense ? STOP_AT[2] + SUSPENSE_EXTRA : STOP_AT[2]);
	}

	private Sym randomFiller() {
		int total = 0;
		for (Sym s : FILLERS) total += s.weight;
		int r = rng.nextInt(total);
		for (Sym s : FILLERS) {
			r -= s.weight;
			if (r < 0) return s;
		}
		return Sym.JUNK;
	}

	private void announce() {
		announced = true;
		NucConfig cfg = NucConfig.get();
		cfg.spins++;
		switch (result) {
			case ALLOY -> {
				cfg.alloys++;
				int dry = cfg.dryStreak;
				cfg.dryStreak = 0;
				NucRunClient.chat("§6§l§k!!§r §6§lJACKPOT! DIVAN'S ALLOY! §6§l§k!!§r §7(after " + dry + " dry runs)");
				play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
				play(SoundEvents.PLAYER_LEVELUP, 1f, 0.8f);
				play(SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, 1f, 1f);
				confetti(140);
			}
			case DYE -> {
				cfg.dyes++;
				int dry = cfg.dryStreak;
				cfg.dryStreak = 0;
				NucRunClient.chat(rainbow("JACKPOT! DYE DROP!") + " §7(after " + dry + " dry runs)");
				play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1.2f);
				play(SoundEvents.FIREWORK_ROCKET_TWINKLE, 1f, 1f);
				play(SoundEvents.AMETHYST_BLOCK_CHIME, 1f, 1f);
				confetti(110);
			}
			default -> {
				cfg.dryStreak++;
				cfg.bestDryStreak = Math.max(cfg.bestDryStreak, cfg.dryStreak);
				failLine = FAIL_LINES[rng.nextInt(FAIL_LINES.length)];
				play(SoundEvents.VILLAGER_NO, 1f, 0.9f);
				play(SoundEvents.NOTE_BLOCK_BASS, 1f, 0.5f);
			}
		}
		cfg.save();
	}

	// ------------------------------------------------------------------ render

	public void render(GuiGraphicsExtractor g) {
		if (!active) return;
		long t = System.currentTimeMillis() - start;

		if (!resolved && t >= RESOLVE_AT) resolve();
		if (resolved && !announced && t >= finishAt + 150) announce();
		if (announced && t >= finishAt + RESULT_SHOW) {
			active = false;
			particles.clear();
			return;
		}

		Minecraft mc = Minecraft.getInstance();
		Font font = mc.font;

		final int reelW = 40, rowH = 22, rows = 3, gap = 6;
		int panelW = reelW * 3 + gap * 4;
		int panelH = rowH * rows + 62;
		int x0 = (g.guiWidth() - panelW) / 2;
		int y0 = 30;

		// Slide in from above / fade out
		float in = Math.min(1f, t / 250f);
		long endT = finishAt + RESULT_SHOW;
		float out = announced ? Math.min(1f, Math.max(0f, (endT - t) / 400f)) : 1f;
		y0 = (int) (y0 - (1 - easeOut(in)) * 120 - (1 - out) * 120);

		// Screen shake on fail / jackpot
		int shakeX = 0, shakeY = 0;
		if (announced) {
			long since = t - finishAt - 150;
			if (since < 500) {
				float amp = (result == Outcome.FAIL ? 3f : 4f) * (1f - since / 500f);
				shakeX = Math.round((rng.nextFloat() * 2 - 1) * amp);
				shakeY = Math.round((rng.nextFloat() * 2 - 1) * amp);
			}
		}
		x0 += shakeX;
		y0 += shakeY;

		// Cabinet
		int border = 0xFF2A0F3D;
		int frame = announced && result != Outcome.FAIL ? flash(t, 0xFFFFD700, 0xFFFF55FF) : 0xFF8A2BE2;
		g.fill(x0 - 3, y0 - 3, x0 + panelW + 3, y0 + panelH + 3, frame);
		g.fill(x0 - 1, y0 - 1, x0 + panelW + 1, y0 + panelH + 1, border);
		g.fillGradient(x0, y0, x0 + panelW, y0 + panelH, 0xF0201030, 0xF0100818);

		// Marquee bulbs
		int bulbs = 12;
		for (int i = 0; i < bulbs; i++) {
			boolean on = ((t / (announced ? 80 : 160)) + i) % 2 == 0;
			int c = on ? 0xFFFFEE88 : 0xFF553311;
			int bx = x0 + 4 + i * (panelW - 8) / (bulbs - 1) - 1;
			g.fill(bx, y0 - 3, bx + 2, y0 - 1, c);
			g.fill(bx, y0 + panelH + 1, bx + 2, y0 + panelH + 3, c);
		}

		// Title
		String title = "§d§lNUCLEUS §6§lSLOTS";
		g.centeredText(font, title, x0 + panelW / 2, y0 + 4, 0xFFFFFFFF);

		// Reels
		int reelTop = y0 + 16;
		int reelH = rowH * rows;
		int lastStopped = -1;
		for (int i = 0; i < 3; i++) {
			int rx = x0 + gap + i * (reelW + gap);
			g.fill(rx - 1, reelTop - 1, rx + reelW + 1, reelTop + reelH + 1, 0xFF000000);
			g.fillGradient(rx, reelTop, rx + reelW, reelTop + reelH, 0xFFE8E8F0, 0xFFB8B8C8);

			Reel reel = reels[i];
			float pos = reel.position(t);
			if (reel.stopped(t)) lastStopped = i;

			g.enableScissor(rx, reelTop, rx + reelW, reelTop + reelH);
			int base = (int) Math.floor(pos);
			float frac = pos - base;
			int center = reelTop + reelH / 2;
			for (int k = -2; k <= 2; k++) {
				Sym s = reel.symbol(base + k);
				float cy = center + (k - frac) * rowH;
				g.pose().pushMatrix();
				g.pose().translate(rx + reelW / 2f - 8, cy - 8);
				g.item(s.icon, 0, 0);
				g.pose().popMatrix();
			}
			g.disableScissor();
			// Shading at the top/bottom of the window for depth
			g.fillGradient(rx, reelTop, rx + reelW, reelTop + 10, 0x90000000, 0x00000000);
			g.fillGradient(rx, reelTop + reelH - 10, rx + reelW, reelTop + reelH, 0x00000000, 0x90000000);

			// Stopped reel label
			if (reel.stopped(t) && reel.landed != null) {
				Sym s = reel.landed;
				g.centeredText(font, s.label, rx + reelW / 2, reelTop + reelH + 3, s.color);
			}
		}

		// Pay line
		int payY = reelTop + reelH / 2;
		int lineColor = announced ? (result == Outcome.FAIL ? 0xFFFF3333 : flash(t, 0xFFFFD700, 0xFFFFFFFF)) : 0xC0FF3333;
		g.fill(x0 + 2, payY - 12, x0 + 4, payY + 12, lineColor);
		g.fill(x0 + panelW - 4, payY - 12, x0 + panelW - 2, payY + 12, lineColor);
		g.horizontalLine(x0 + 4, x0 + panelW - 5, payY - 12, lineColor);
		g.horizontalLine(x0 + 4, x0 + panelW - 5, payY + 11, lineColor);

		// Tick sounds as symbols pass the pay line
		int ticks = 0;
		for (Reel r : reels) ticks += (int) Math.floor(r.position(t));
		if (ticks != lastTickSound) {
			if (lastStopped < 2 && !announced) play(SoundEvents.NOTE_BLOCK_HAT, 0.35f, 0.9f + 0.4f * rng.nextFloat());
			lastTickSound = ticks;
		}
		for (Reel r : reels) {
			if (r.stopped(t) && !r.clunked) {
				r.clunked = true;
				play(SoundEvents.NOTE_BLOCK_BASEDRUM, 0.8f, 1f);
				// Two jackpots in a row -> drum roll tension
				if (r == reels[1] && reels[0].landed == reels[1].landed
						&& (reels[0].landed == Sym.ALLOY || reels[0].landed == Sym.DYE)) {
					play(SoundEvents.NOTE_BLOCK_BELL, 0.9f, 1.4f);
				}
			}
		}

		// Status / result text
		int textY = reelTop + reelH + 14;
		if (!announced) {
			boolean tense = reels[0].stopped(t) && reels[1].stopped(t) && !reels[2].stopped(t)
					&& reels[0].landed == reels[1].landed
					&& (reels[0].landed == Sym.ALLOY || reels[0].landed == Sym.DYE);
			String msg = tense ? (t / 150 % 2 == 0 ? "§e§l!! ONE MORE !!" : "§6§l!! ONE MORE !!") : "§7Rolling" + ".".repeat((int) (t / 250 % 4));
			g.centeredText(font, msg, x0 + panelW / 2, textY, 0xFFFFFFFF);
		} else {
			renderResult(g, font, x0 + panelW / 2, textY, t);
		}

		renderParticles(g);
	}

	private void renderResult(GuiGraphicsExtractor g, Font font, int cx, int y, long t) {
		long since = t - finishAt - 150;
		float pop = since < 200 ? 0.6f + 0.8f * (since / 200f) : 1.4f - 0.4f * Math.min(1f, (since - 200) / 150f);
		String big;
		String small;
		switch (result) {
			case ALLOY -> {
				big = (t / 120 % 2 == 0 ? "§6§l" : "§e§l") + "DIVAN'S ALLOY!";
				small = "§eJACKPOT §7- 3x Alloy";
			}
			case DYE -> {
				big = rainbow("DYE DROP!", t);
				small = "§dJACKPOT §7- 3x Dye";
			}
			default -> {
				big = "§c§lFAILED";
				small = "§7" + failLine;
			}
		}
		g.pose().pushMatrix();
		g.pose().translate(cx, y + 4);
		g.pose().scale(pop * 1.5f, pop * 1.5f);
		g.centeredText(font, big, 0, -4, 0xFFFFFFFF);
		g.pose().popMatrix();
		g.centeredText(font, small, cx, y + 14, 0xFFFFFFFF);

		NucConfig cfg = NucConfig.get();
		String stats = "§8Spins §7" + cfg.spins + " §8| Jackpots §7" + (cfg.alloys + cfg.dyes) + " §8| Dry §7" + cfg.dryStreak;
		g.centeredText(font, stats, cx, y + 25, 0xFFFFFFFF);
	}

	// ------------------------------------------------------------------ confetti

	private void confetti(int count) {
		Minecraft mc = Minecraft.getInstance();
		int w = mc.getWindow().getGuiScaledWidth();
		int[] colors = {0xFFFFD700, 0xFFFF55FF, 0xFF55FFFF, 0xFF55FF55, 0xFFFF5555, 0xFFFFFFFF, 0xFFAA55FF};
		for (int i = 0; i < count; i++) {
			Particle p = new Particle();
			p.x = w / 2f + (rng.nextFloat() - 0.5f) * 60;
			p.y = 60;
			double ang = rng.nextFloat() * Math.PI * 2;
			float sp = 1.5f + rng.nextFloat() * 5f;
			p.vx = (float) Math.cos(ang) * sp;
			p.vy = (float) Math.sin(ang) * sp - 3f;
			p.color = colors[rng.nextInt(colors.length)];
			p.size = 1 + rng.nextInt(3);
			particles.add(p);
		}
	}

	private long lastParticleUpdate = 0;

	private void renderParticles(GuiGraphicsExtractor g) {
		if (particles.isEmpty()) return;
		long now = System.currentTimeMillis();
		float dt = lastParticleUpdate == 0 ? 1f : Math.min(3f, (now - lastParticleUpdate) / 16.6f);
		lastParticleUpdate = now;
		int h = g.guiHeight();
		particles.removeIf(p -> p.y > h + 10);
		for (Particle p : particles) {
			p.vy += 0.15f * dt;
			p.vx *= (float) Math.pow(0.99, dt);
			p.x += p.vx * dt;
			p.y += p.vy * dt;
			int px = Math.round(p.x), py = Math.round(p.y);
			g.fill(px, py, px + p.size, py + p.size, p.color);
		}
	}

	private static final class Particle {
		float x, y, vx, vy;
		int color, size;
	}

	// ------------------------------------------------------------------ reel

	private final class Reel {
		final Map<Integer, Sym> strip = new HashMap<>();
		int seed;
		boolean planned;
		long planAt, stopAt;
		float planPos;
		int target;
		Sym landed;
		boolean clunked;

		void reset(int seed) {
			this.seed = seed;
			strip.clear();
			planned = false;
			landed = null;
			clunked = false;
		}

		/** The symbol at strip index i (procedural, unless overridden). */
		Sym symbol(int i) {
			Sym s = strip.get(i);
			if (s != null) return s;
			int h = (i * 0x9E3779B1) ^ (seed * 0x85EBCA6B);
			h ^= h >>> 15;
			int r = Math.floorMod(h, 32);
			if (r == 0) return Sym.ALLOY;   // tease: jackpots fly past while spinning
			if (r == 1) return Sym.DYE;
			return FILLERS[Math.floorMod(h >>> 8, FILLERS.length)];
		}

		void planStop(long now, long stopAt, Sym sym) {
			this.planAt = now;
			this.stopAt = stopAt;
			this.planPos = SPEED * now / 1000f;
			float duration = (stopAt - now) / 1000f;
			// Cubic ease-out starting at SPEED covers SPEED*duration/3 symbols
			this.target = (int) Math.ceil(planPos + SPEED * duration / 3f);
			strip.put(target, sym);
			this.landed = sym;
			this.planned = true;
		}

		float position(long t) {
			if (!planned || t <= planAt) return SPEED * t / 1000f;
			if (t >= stopAt) {
				// little settle bounce after landing
				float since = (t - stopAt) / 1000f;
				if (since < 0.3f) return target - (float) (Math.sin(since * Math.PI / 0.3f) * 0.12f * (1 - since / 0.3f));
				return target;
			}
			float u = (float) (t - planAt) / (stopAt - planAt);
			float e = 1 - (1 - u) * (1 - u) * (1 - u);
			return planPos + (target - planPos) * e;
		}

		boolean stopped(long t) {
			return planned && t >= stopAt;
		}
	}

	// ------------------------------------------------------------------ util

	private static float easeOut(float u) {
		return 1 - (1 - u) * (1 - u) * (1 - u);
	}

	private static int flash(long t, int a, int b) {
		return (t / 100) % 2 == 0 ? a : b;
	}

	private static final String RAINBOW = "c6eab9d";

	static String rainbow(String s) {
		return rainbow(s, 0);
	}

	static String rainbow(String s, long t) {
		StringBuilder sb = new StringBuilder();
		int off = (int) (t / 80);
		int n = 0;
		for (char ch : s.toCharArray()) {
			if (ch == ' ') {
				sb.append(ch);
				continue;
			}
			sb.append('§').append(RAINBOW.charAt(Math.floorMod(n + off, RAINBOW.length()))).append("§l").append(ch);
			n++;
		}
		return sb.toString();
	}

	private static void play(Holder<SoundEvent> sound, float volume, float pitch) {
		play(sound.value(), volume, pitch);
	}

	private static void play(SoundEvent sound, float volume, float pitch) {
		if (!NucConfig.get().sounds) return;
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, volume));
	}
}
