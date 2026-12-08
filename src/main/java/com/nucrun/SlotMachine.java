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
 *
 * All motion is driven by a high-resolution clock in seconds and drawn with
 * float transforms, so nothing snaps to the GUI pixel grid.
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

		boolean jackpot() {
			return this == ALLOY || this == DYE;
		}
	}

	private static final Sym[] FILLERS = {Sym.MIXTURE, Sym.GEM, Sym.MITHRIL, Sym.PART, Sym.JUNK};
	private static final String[] FAIL_LINES = {
			"So close...", "The house always wins.", "One more run. Just one.", "RNGesus is busy.",
			"Gemstone Mixture moment.", "Next one's the one.", "Skill issue (it's RNG).", "Again. AGAIN.",
			"It was RIGHT there.", "Divan is laughing at you.", "Mixture. Again.", "Statistically due. Probably."
	};

	// Layout (GUI pixels)
	private static final int REEL_W = 40, ROW_H = 22, ROWS = 3, GAP = 6;
	private static final int PANEL_W = REEL_W * 3 + GAP * 4;
	private static final int REEL_TOP = 16;
	private static final int REEL_H = ROW_H * ROWS;
	private static final int PANEL_H = REEL_TOP + REEL_H + 48;

	// Timing (seconds after the spin starts)
	private static final float LEVER_TIME = 0.45f;
	private static final float SPIN_UP = 0.35f;          // each reel ramps up to speed
	private static final float REEL_STAGGER = 0.09f;     // reels start slightly apart
	private static final float RESOLVE_AT = 1.0f;
	private static final float[] STOP_AT = {1.85f, 2.6f, 3.4f};
	private static final float SUSPENSE_EXTRA = 1.6f;
	private static final float ANNOUNCE_DELAY = 0.15f;
	private static final float RESULT_SHOW = 4.8f;
	private static final float SPEED = 15f;              // symbols per second at full spin
	private static final float CREEP_DELAY = 0.35f, CREEP_UP = 0.55f, CREEP_HOLD = 0.2f, CREEP_DROP = 0.4f;
	private static final float CREEP_TOTAL = CREEP_DELAY + CREEP_UP + CREEP_HOLD + CREEP_DROP;

	private final Random rng = new Random();
	private final Reel[] reels = {new Reel(0), new Reel(1), new Reel(2)};
	private final List<Particle> particles = new ArrayList<>();

	private boolean active = false;
	private boolean resolved = false;
	private boolean announced = false;
	private long startNanos;
	private float finishAt;
	private Outcome pending = Outcome.FAIL;
	private Outcome forced = null;
	private Outcome queued = null;        // jackpot that showed up too late to steer the reels
	private boolean practice = false;     // /nucrun spin tests don't touch your stats
	private boolean creepFallSounded = false;
	private Outcome result = null;
	private boolean nearMiss = false;
	private String failLine = "";
	private int lastTickCount = 0;
	private long lastFrameNanos = 0;
	private float shakeSeed;
	private float dodgeX = -1;

	private SlotMachine() {}

	public boolean active() { return active; }

	// ------------------------------------------------------------------ control

	/** Start a spin after a nucleus run; outcome is decided by what loot shows up in chat. */
	public void spin() {
		if (!NucConfig.get().slotMachineEnabled) return;
		begin(null, false);
	}

	/** Test spin from /nucrun spin: fixed outcome, never counted in stats, works even if the machine is off. */
	public void practiceSpin(Outcome outcome) {
		begin(outcome, true);
	}

	private void begin(Outcome fixed, boolean isPractice) {
		startNanos = System.nanoTime();
		lastFrameNanos = 0;
		active = true;
		resolved = false;
		announced = false;
		nearMiss = false;
		result = null;
		forced = fixed;
		queued = null;
		practice = isPractice;
		creepFallSounded = false;
		pending = Outcome.FAIL;
		lastTickCount = 0;
		dodgeX = -1;
		shakeSeed = rng.nextFloat() * 100f;
		particles.clear();
		for (Reel r : reels) r.reset(rng.nextInt(100000));
		play(SoundEvents.UI_BUTTON_CLICK, 0.6f, 0.8f);
		play(SoundEvents.NOTE_BLOCK_PLING, 0.6f, 1.2f);
	}

	/** Every (non player-chat) chat line passes through here. */
	public void onLootLine(String text) {
		boolean alloy = ALLOY.matcher(text).find();
		boolean dye = !alloy && DYE.matcher(text).find();
		if (!alloy && !dye) return;
		if (isSomeoneElsesDrop(text)) return;
		Outcome hit = alloy ? Outcome.ALLOY : Outcome.DYE;

		if (active && !practice) {
			if (!resolved) {
				// Still free-spinning: just remember it. Alloy beats dye if both drop.
				if (pending != Outcome.ALLOY) pending = hit;
			} else if (!announced) {
				// Reels are already slowing down on a loss: steer them if we still can, else bonus spin after
				if (result == Outcome.FAIL || (hit == Outcome.ALLOY && result == Outcome.DYE)) {
					float t = (System.nanoTime() - startNanos) / 1e9f;
					if (!replan(t, hit)) queued = hit;
				}
			} else if (result == Outcome.FAIL) {
				// Already said FAILED: take the loss back and spin again for the real result
				undoFail();
				begin(hit, false);
				NucRunClient.chat("§e§lWAIT... §6§lBONUS SPIN!");
			}
		} else if ((!active || practice) && NucConfig.get().slotMachineEnabled
				&& text.toUpperCase(Locale.ROOT).contains("DROP") && RunTracker.INSTANCE.inCrystalHollows()) {
			// A rare drop outside of a nucleus completion still deserves a jackpot spin
			begin(hit, false);
		}
	}

	/** "WOW! [MVP+] SomeoneElse found Aquamarine Dye #12!" is broadcast to the whole lobby: not your loot. */
	private static boolean isSomeoneElsesDrop(String line) {
		if (!line.startsWith("WOW!") && !line.contains(" found ")) return false;
		if (line.contains("You found") || line.contains("you found")) return false;
		Minecraft mc = Minecraft.getInstance();
		return mc.player == null || !line.contains(mc.player.getName().getString());
	}

	private void undoFail() {
		NucConfig cfg = NucConfig.get();
		cfg.spins = Math.max(0, cfg.spins - 1);
		cfg.dryStreak = Math.max(0, cfg.dryStreak - 1);
		if (cfg.history != null && cfg.history.endsWith("X")) cfg.history = cfg.history.substring(0, cfg.history.length() - 1);
		cfg.save();
	}

	// ------------------------------------------------------------------ resolve

	private void resolve(float now) {
		resolved = true;
		Outcome out = forced != null ? forced : pending;
		forced = null;
		plan(now, out, false);
	}

	/**
	 * Re-steer reels that are already slowing down. Only possible while every reel's
	 * landing spot is still off-screen, otherwise the swap would be visible.
	 */
	private boolean replan(float now, Outcome out) {
		for (Reel r : reels) {
			if (r.stopped(now) || r.target - (int) Math.floor(r.position(now)) <= 3) return false;
		}
		plan(now, out, true);
		return true;
	}

	private void plan(float now, Outcome out, boolean fromCurrentMotion) {
		result = out;
		nearMiss = false;

		Sym[] land = new Sym[3];
		Sym teaser = rng.nextBoolean() ? Sym.ALLOY : Sym.DYE;
		switch (out) {
			case ALLOY -> land[0] = land[1] = land[2] = Sym.ALLOY;
			case DYE -> land[0] = land[1] = land[2] = Sym.DYE;
			default -> {
				if (rng.nextFloat() < 0.4f) {
					// Near miss: two jackpots, third one stops just short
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

		boolean suspense = land[0] == land[1] && land[0].jackpot();
		for (int i = 0; i < 3; i++) {
			float stop = STOP_AT[i] + (i == 2 && suspense ? SUSPENSE_EXTRA : 0f);
			if (fromCurrentMotion) stop = Math.max(stop, now + 0.5f + 0.35f * i);
			reels[i].planStop(now, stop, land[i], fromCurrentMotion);
		}
		reels[2].creep = nearMiss;
		if (nearMiss) {
			// The jackpot symbol sits right below the pay line. Painful.
			reels[2].strip.put(reels[2].target + 1, teaser);
		}
		finishAt = 0;
		for (Reel r : reels) finishAt = Math.max(finishAt, r.stopAt);
		// Let the near-miss creep play out before saying FAILED
		if (nearMiss) finishAt = reels[2].stopAt + CREEP_TOTAL;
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
		if (queued != null && !practice && (result == Outcome.FAIL || (queued == Outcome.ALLOY && result == Outcome.DYE))) {
			// A jackpot arrived too late to steer the reels: go again for real
			Outcome q = queued;
			begin(q, false);
			NucRunClient.chat("§e§lWAIT... §6§lBONUS SPIN!");
			return;
		}
		if (practice) {
			announcePractice();
			return;
		}
		NucConfig cfg = NucConfig.get();
		cfg.spins++;
		switch (result) {
			case ALLOY -> {
				cfg.alloys++;
				int dry = cfg.dryStreak;
				cfg.dryStreak = 0;
				cfg.pushHistory('A');
				NucRunClient.chat("§6§l§k!!§r §6§lJACKPOT! DIVAN'S ALLOY! §6§l§k!!§r §7(after " + dry + " dry runs)");
				play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
				play(SoundEvents.PLAYER_LEVELUP, 1f, 0.8f);
				play(SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, 1f, 1f);
				burst(160, new ItemStack(Items.GOLD_NUGGET), 18);
			}
			case DYE -> {
				cfg.dyes++;
				int dry = cfg.dryStreak;
				cfg.dryStreak = 0;
				cfg.pushHistory('D');
				NucRunClient.chat(rainbow("JACKPOT! DYE DROP!", 0) + " §7(after " + dry + " dry runs)");
				play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1.2f);
				play(SoundEvents.FIREWORK_ROCKET_TWINKLE, 1f, 1f);
				play(SoundEvents.AMETHYST_BLOCK_CHIME, 1f, 1f);
				burst(130, new ItemStack(Items.DYE.magenta()), 14);
			}
			default -> {
				cfg.dryStreak++;
				cfg.bestDryStreak = Math.max(cfg.bestDryStreak, cfg.dryStreak);
				cfg.pushHistory('X');
				failLine = FAIL_LINES[rng.nextInt(FAIL_LINES.length)];
				play(SoundEvents.VILLAGER_NO, 1f, 0.9f);
				play(SoundEvents.NOTE_BLOCK_BASS, 1f, 0.5f);
			}
		}
		cfg.save();
	}

	/** Same show, no stats. */
	private void announcePractice() {
		switch (result) {
			case ALLOY -> {
				play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
				play(SoundEvents.PLAYER_LEVELUP, 1f, 0.8f);
				burst(160, new ItemStack(Items.GOLD_NUGGET), 18);
			}
			case DYE -> {
				play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1.2f);
				play(SoundEvents.AMETHYST_BLOCK_CHIME, 1f, 1f);
				burst(130, new ItemStack(Items.DYE.magenta()), 14);
			}
			default -> {
				failLine = FAIL_LINES[rng.nextInt(FAIL_LINES.length)];
				play(SoundEvents.VILLAGER_NO, 1f, 0.9f);
				play(SoundEvents.NOTE_BLOCK_BASS, 1f, 0.5f);
			}
		}
	}

	// ------------------------------------------------------------------ render

	public void render(GuiGraphicsExtractor g) {
		if (!active) return;
		long nowNanos = System.nanoTime();
		float t = (nowNanos - startNanos) / 1e9f;
		float dt = lastFrameNanos == 0 ? 0f : Math.min(0.05f, (nowNanos - lastFrameNanos) / 1e9f);
		lastFrameNanos = nowNanos;

		if (!resolved && t >= RESOLVE_AT) resolve(t);
		if (resolved && !announced && t >= finishAt + ANNOUNCE_DELAY) {
			announce();
			if (!announced) return; // a bonus spin just started; draw it from next frame
		}
		float endT = finishAt + ANNOUNCE_DELAY + RESULT_SHOW;
		if (announced && t >= endT && particles.isEmpty()) {
			active = false;
			return;
		}

		Minecraft mc = Minecraft.getInstance();
		Font font = mc.font;

		// ---- whole-machine motion: springy drop-in, smooth slide-out, smooth shake
		float in = easeOutBack(clamp01(t / 0.45f), 1.4f);
		float out = announced ? easeInCubic(clamp01((t - (endT - 0.45f)) / 0.45f)) : 0f;
		float slideY = (1f - in) * -150f + out * -170f;

		float shakeX = 0, shakeY = 0;
		if (announced) {
			float since = t - finishAt - ANNOUNCE_DELAY;
			if (since < 0.6f) {
				float amp = (result == Outcome.FAIL ? 2.5f : 3.5f) * (1f - since / 0.6f);
				amp *= amp / 3f;
				shakeX = (float) (Math.sin(since * 63f + shakeSeed) * amp);
				shakeY = (float) (Math.cos(since * 51f + shakeSeed * 1.7f) * amp);
			}
		}
		// Reel impacts nudge the cabinet a little too
		for (Reel r : reels) shakeY += r.impact(t) * 1.2f;

		// Centre it, but slide right if it would cover the tracker HUD (eased so it never jumps)
		float wantX = (g.guiWidth() - PANEL_W) / 2f;
		if (TrackerHud.screenRight > 0 && 30f < TrackerHud.screenBottom && wantX < TrackerHud.screenRight + 8f) {
			wantX = Math.min(TrackerHud.screenRight + 8f, g.guiWidth() - PANEL_W - 40f); // 40 leaves room for the lever
		}
		if (dodgeX < 0) dodgeX = wantX;
		dodgeX = wantX + (dodgeX - wantX) * (float) Math.exp(-10f * dt);
		float px = dodgeX + shakeX;
		float py = 30f + slideY + shakeY;

		boolean won = announced && result != Outcome.FAIL;

		if (out < 1f) {
			g.pose().pushMatrix();
			g.pose().translate(px, py);
			drawCabinet(g, font, t, won);
			drawReels(g, font, t, won);
			drawLever(g, t);
			drawStatus(g, font, t);
			g.pose().popMatrix();
		}

		sounds(t);
		renderParticles(g, dt);
	}

	private void drawCabinet(GuiGraphicsExtractor g, Font font, float t, boolean won) {
		int w = PANEL_W, h = PANEL_H;

		// Soft glow behind the cabinet when you win
		if (won) {
			float pulse = 0.5f + 0.5f * (float) Math.sin(t * 9f);
			int glowA = (int) (60 + 80 * pulse);
			int glowRgb = result == Outcome.ALLOY ? 0xFFAA00 : hueRgb(t * 0.6f);
			for (int i = 4; i >= 1; i--) {
				int a = glowA / (i + 1);
				g.fill(-3 - i * 2, -3 - i * 2, w + 3 + i * 2, h + 3 + i * 2, (a << 24) | glowRgb);
			}
		}

		int frame = won ? (result == Outcome.ALLOY ? lerpColor(0xFFFFD700, 0xFFFFF4B0, pulse(t, 6f)) : 0xFF000000 | hueRgb(t * 0.8f))
				: lerpColor(0xFF6A1FB8, 0xFF9B45F0, pulse(t, 2f));
		g.fill(-3, -3, w + 3, h + 3, frame);
		g.fill(-1, -1, w + 1, h + 1, 0xFF2A0F3D);
		g.fillGradient(0, 0, w, h, 0xF0261338, 0xF00E0716);

		// Marquee bulbs: a smooth chasing wave instead of on/off blinking
		int bulbs = 14;
		float chaseSpeed = won ? 14f : (resolved ? 6f : 9f);
		for (int i = 0; i < bulbs; i++) {
			float phase = (float) Math.sin(i * 0.9f - t * chaseSpeed) * 0.5f + 0.5f;
			int on = won && result == Outcome.DYE ? 0xFF000000 | hueRgb(i / (float) bulbs + t * 0.5f) : 0xFFFFEE88;
			int c = lerpColor(0xFF4A2A10, on, phase);
			int bx = 4 + i * (w - 10) / (bulbs - 1);
			g.fill(bx, -3, bx + 2, -1, c);
			g.fill(bx, h + 1, bx + 2, h + 3, c);
		}

		g.centeredText(font, practice ? "§d§lNUCLEUS §6§lSLOTS §8(test)" : "§d§lNUCLEUS §6§lSLOTS", w / 2, 4, 0xFFFFFFFF);
	}

	private void drawReels(GuiGraphicsExtractor g, Font font, float t, boolean won) {
		int center = REEL_TOP + REEL_H / 2;

		for (int i = 0; i < 3; i++) {
			int rx = GAP + i * (REEL_W + GAP);
			Reel reel = reels[i];
			float pos = reel.position(t);
			float vel = Math.abs(reel.velocity(t));

			g.fill(rx - 1, REEL_TOP - 1, rx + REEL_W + 1, REEL_TOP + REEL_H + 1, 0xFF000000);
			g.fillGradient(rx, REEL_TOP, rx + REEL_W, REEL_TOP + REEL_H, 0xFFEDEDF5, 0xFFB4B4C6);

			// Winning cell glow
			if (won) {
				float p = pulse(t, 8f);
				int glow = result == Outcome.ALLOY ? lerpColor(0x40FFAA00, 0xB0FFD700, p) : (((int) (0x40 + 0x70 * p)) << 24) | hueRgb(t * 0.7f + i * 0.2f);
				g.fill(rx, center - ROW_H / 2, rx + REEL_W, center + ROW_H / 2, glow);
			}

			g.enableScissor(rx, REEL_TOP, rx + REEL_W, REEL_TOP + REEL_H);
			int base = (int) Math.floor(pos);
			float frac = pos - base;
			// Motion blur: stretch icons along the direction of travel and leave a faint trail
			float stretch = 1f + Math.min(0.55f, vel / 28f);
			int trailA = (int) (Math.min(1f, vel / SPEED) * 70);
			for (int k = -2; k <= 2; k++) {
				Sym s = reel.symbol(base + k);
				float cy = center + (k - frac) * ROW_H;
				float scale = 1f;
				if (won && base + k == reel.target) scale = 1f + 0.12f * pulse(t, 8f);
				g.pose().pushMatrix();
				g.pose().translate(rx + REEL_W / 2f, cy);
				if (trailA > 4) {
					// drawn in the same float space as the icon so it moves with it (no 1px jitter)
					g.fill(-7, -4, 7, 10, (trailA << 24) | (s.color & 0xFFFFFF));
				}
				g.pose().scale(scale, scale * stretch);
				g.pose().translate(-8f, -8f);
				g.item(s.icon, 0, 0);
				g.pose().popMatrix();
			}
			g.disableScissor();

			// Glass shading on top of the reel window
			g.fillGradient(rx, REEL_TOP, rx + REEL_W, REEL_TOP + 14, 0xA0000000, 0x00000000);
			g.fillGradient(rx, REEL_TOP + REEL_H - 14, rx + REEL_W, REEL_TOP + REEL_H, 0x00000000, 0xA0000000);
			g.fill(rx + 2, REEL_TOP + 1, rx + 4, REEL_TOP + REEL_H - 1, 0x30FFFFFF);

			// Label fades in once the reel settles
			if (reel.stopped(t) && reel.landed != null) {
				float a = clamp01((t - reel.stopAt) / 0.2f);
				int alpha = Math.max(5, (int) (a * 255));
				g.centeredText(font, reel.landed.label, rx + REEL_W / 2, REEL_TOP + REEL_H + 3, (alpha << 24) | (reel.landed.color & 0xFFFFFF));
			}
		}

		// Pay line
		int lineColor;
		if (!announced) lineColor = lerpColor(0x90FF3333, 0xE0FF5555, pulse(t, 3f));
		else if (result == Outcome.FAIL) lineColor = 0xFFFF3333;
		else lineColor = result == Outcome.ALLOY ? lerpColor(0xFFFFD700, 0xFFFFFFFF, pulse(t, 10f)) : 0xFF000000 | hueRgb(t);
		g.fill(2, center - 12, 4, center + 12, lineColor);
		g.fill(PANEL_W - 4, center - 12, PANEL_W - 2, center + 12, lineColor);
		g.horizontalLine(4, PANEL_W - 5, center - 12, lineColor);
		g.horizontalLine(4, PANEL_W - 5, center + 11, lineColor);
	}

	private void drawLever(GuiGraphicsExtractor g, float t) {
		// Lever on the right side: yanked down at the start, springs back up
		float pull;
		if (t < LEVER_TIME * 0.4f) pull = easeOutCubic(t / (LEVER_TIME * 0.4f));
		else pull = 1f - easeOutBack(clamp01((t - LEVER_TIME * 0.4f) / (LEVER_TIME * 1.2f)), 2.2f);
		int baseX = PANEL_W + 4;
		int pivotY = REEL_TOP + REEL_H / 2;
		g.fill(baseX, pivotY - 6, baseX + 4, pivotY + 6, 0xFF555566);
		float len = 26f;
		// -80deg = pointing up (rest), +80deg = pointing down (pulled); y grows downward
		float angle = (float) Math.toRadians(-80 + 160 * pull);
		g.pose().pushMatrix();
		g.pose().translate(baseX + 2f, pivotY);
		g.pose().rotate(angle);
		g.fill(0, -1, (int) len, 1, 0xFFB0B0C0);
		g.pose().translate(len, 0f);
		g.fill(-3, -3, 3, 3, 0xFFFF3344);
		g.fill(-2, -2, 0, 0, 0xFFFF9999);
		g.pose().popMatrix();
	}

	private void drawStatus(GuiGraphicsExtractor g, Font font, float t) {
		int cx = PANEL_W / 2;
		int textY = REEL_TOP + REEL_H + 14;
		if (!announced) {
			boolean tense = resolved && reels[0].stopped(t) && reels[1].stopped(t)
					&& reels[0].landed == reels[1].landed && reels[0].landed != null && reels[0].landed.jackpot();
			if (tense) {
				float s = 1f + 0.12f * (float) Math.sin(t * 16f);
				g.pose().pushMatrix();
				g.pose().translate(cx, textY + 4);
				g.pose().scale(s, s);
				g.centeredText(font, "§l!! ONE MORE !!", 0, -4, lerpColor(0xFFFFFF55, 0xFFFFAA00, pulse(t, 8f)));
				g.pose().popMatrix();
			} else {
				g.centeredText(font, "§7Rolling" + ".".repeat((int) (t * 4) % 4), cx, textY, 0xFFFFFFFF);
			}
		} else {
			renderResult(g, font, cx, textY, t);
		}
		drawHistory(g, PANEL_H - 9);
	}

	private void renderResult(GuiGraphicsExtractor g, Font font, int cx, int y, float t) {
		float since = t - finishAt - ANNOUNCE_DELAY;
		// Damped spring: pops in from nothing, overshoots, settles at 1
		float pop = 1f - (float) (Math.exp(-7f * since) * Math.cos(16f * since));
		String big;
		String small;
		int bigColor = 0xFFFFFFFF;
		switch (result) {
			case ALLOY -> {
				big = "§lDIVAN'S ALLOY!";
				bigColor = lerpColor(0xFFFFAA00, 0xFFFFFF77, pulse(t, 7f));
				small = "§eJACKPOT §7- 3x Alloy";
			}
			case DYE -> {
				big = rainbow("DYE DROP!", t);
				small = "§dJACKPOT §7- 3x Dye";
			}
			default -> {
				big = "§lFAILED";
				bigColor = 0xFFFF4444;
				small = "§7" + failLine;
			}
		}
		g.pose().pushMatrix();
		g.pose().translate(cx, y + 4);
		if (result == Outcome.FAIL) g.pose().rotate((float) (Math.sin(since * 30f) * Math.exp(-5f * since) * 0.15f));
		g.pose().scale(pop * 1.5f, pop * 1.5f);
		g.centeredText(font, big, 0, -4, bigColor);
		g.pose().popMatrix();

		int a = (int) (clamp01((since - 0.15f) / 0.3f) * 255);
		if (a > 4) g.centeredText(font, small, cx, y + 14, (a << 24) | 0xFFFFFF);
	}

	/** Last spins as little coloured pips along the bottom of the cabinet. */
	private void drawHistory(GuiGraphicsExtractor g, int y) {
		String h = NucConfig.get().history;
		int n = h.length();
		if (n == 0) return;
		int pip = 6, spacing = 2;
		int total = n * pip + (n - 1) * spacing;
		int x = (PANEL_W - total) / 2;
		for (int i = 0; i < n; i++) {
			char c = h.charAt(i);
			int col = c == 'A' ? 0xFFFFAA00 : c == 'D' ? 0xFFFF55FF : 0xFF552222;
			g.fill(x, y, x + pip, y + pip, 0xFF000000);
			g.fill(x + 1, y + 1, x + pip - 1, y + pip - 1, col);
			x += pip + spacing;
		}
	}

	private void sounds(float t) {
		// Tick as symbols pass the pay line; pitch rises as the reels slow down
		int ticks = 0;
		float slowest = SPEED;
		boolean anyMoving = false;
		for (Reel r : reels) {
			ticks += (int) Math.floor(r.position(t));
			if (!r.stopped(t)) {
				anyMoving = true;
				slowest = Math.min(slowest, Math.abs(r.velocity(t)));
			}
		}
		if (ticks != lastTickCount && anyMoving) {
			float pitch = 0.8f + 0.9f * (1f - slowest / SPEED);
			play(SoundEvents.NOTE_BLOCK_HAT, 0.3f, pitch);
		}
		lastTickCount = ticks;

		for (Reel r : reels) {
			if (r.stopped(t) && !r.clunked) {
				r.clunked = true;
				play(SoundEvents.NOTE_BLOCK_BASEDRUM, 0.9f, 1f);
				if (r == reels[1] && reels[0].landed == reels[1].landed && reels[0].landed.jackpot()) {
					play(SoundEvents.NOTE_BLOCK_BELL, 0.9f, 1.4f);
				}
			}
		}
		// The near-miss creep slips back: thud
		if (reels[2].creep && reels[2].stopped(t) && !creepFallSounded
				&& t - reels[2].stopAt >= CREEP_DELAY + CREEP_UP + CREEP_HOLD) {
			creepFallSounded = true;
			play(SoundEvents.NOTE_BLOCK_BASS, 0.9f, 0.6f);
		}
		// Rising drum roll while the last reel is in suspense
		if (resolved && reels[0].stopped(t) && reels[1].stopped(t) && !reels[2].stopped(t)
				&& reels[0].landed == reels[1].landed && reels[0].landed.jackpot()) {
			int beat = (int) (t * 10f);
			if (beat != reels[2].lastBeat) {
				reels[2].lastBeat = beat;
				float progress = clamp01((t - reels[1].stopAt) / (reels[2].stopAt - reels[1].stopAt));
				play(SoundEvents.NOTE_BLOCK_SNARE, 0.4f, 0.8f + progress * 0.8f);
			}
		}
	}

	// ------------------------------------------------------------------ particles

	private void burst(int confetti, ItemStack coin, int coins) {
		Minecraft mc = Minecraft.getInstance();
		float w = mc.getWindow().getGuiScaledWidth();
		int[] colors = {0xFFFFD700, 0xFFFF55FF, 0xFF55FFFF, 0xFF55FF55, 0xFFFF5555, 0xFFFFFFFF, 0xFFAA55FF};
		for (int i = 0; i < confetti; i++) {
			Particle p = new Particle();
			p.x = w / 2f + (rng.nextFloat() - 0.5f) * 80f;
			p.y = 70f;
			double ang = rng.nextFloat() * Math.PI * 2;
			float sp = 60f + rng.nextFloat() * 260f;
			p.vx = (float) Math.cos(ang) * sp;
			p.vy = (float) Math.sin(ang) * sp - 160f;
			p.color = colors[rng.nextInt(colors.length)];
			p.size = 1.5f + rng.nextFloat() * 2f;
			p.rot = rng.nextFloat() * 6.28f;
			p.spin = (rng.nextFloat() - 0.5f) * 14f;
			p.flutter = rng.nextFloat() * 6.28f;
			particles.add(p);
		}
		for (int i = 0; i < coins; i++) {
			Particle p = new Particle();
			p.item = coin;
			p.x = w / 2f + (rng.nextFloat() - 0.5f) * 40f;
			p.y = 80f;
			p.vx = (rng.nextFloat() - 0.5f) * 260f;
			p.vy = -180f - rng.nextFloat() * 160f;
			p.rot = rng.nextFloat() * 6.28f;
			p.spin = (rng.nextFloat() - 0.5f) * 10f;
			particles.add(p);
		}
	}

	private void renderParticles(GuiGraphicsExtractor g, float dt) {
		if (particles.isEmpty()) return;
		float h = g.guiHeight();
		particles.removeIf(p -> p.y > h + 20);
		for (Particle p : particles) {
			p.age += dt;
			if (p.item == null) {
				// Confetti: air drag + sideways flutter so it drifts down like paper
				p.vy += 320f * dt;
				float drag = (float) Math.exp(-2.2f * dt);
				p.vx *= drag;
				p.vy *= drag;
				p.x += (p.vx + (float) Math.sin(p.age * 6f + p.flutter) * 18f) * dt;
			} else {
				p.vy += 520f * dt;
				p.x += p.vx * dt;
			}
			p.y += p.vy * dt;
			p.rot += p.spin * dt;

			g.pose().pushMatrix();
			g.pose().translate(p.x, p.y);
			g.pose().rotate(p.rot);
			if (p.item != null) {
				g.pose().translate(-8f, -8f);
				g.item(p.item, 0, 0);
			} else {
				// Fake 3D flip: squash width over time
				float flip = Math.abs((float) Math.cos(p.age * 7f + p.flutter));
				g.pose().scale(Math.max(0.15f, flip), 1f);
				int s = Math.max(1, Math.round(p.size));
				g.fill(-s, -s / 2 - 1, s, s / 2 + 1, p.color);
			}
			g.pose().popMatrix();
		}
	}

	private static final class Particle {
		float x, y, vx, vy, size, rot, spin, flutter, age;
		int color;
		ItemStack item;
	}

	// ------------------------------------------------------------------ reel

	private final class Reel {
		final int index;
		final Map<Integer, Sym> strip = new HashMap<>();
		int seed;
		boolean planned;
		float startAt;
		float planAt, stopAt, planPos, planVel;
		int target;
		Sym landed;
		boolean clunked;
		boolean creep;
		int lastBeat = -1;

		Reel(int index) {
			this.index = index;
		}

		void reset(int seed) {
			this.seed = seed;
			strip.clear();
			planned = false;
			landed = null;
			clunked = false;
			creep = false;
			lastBeat = -1;
			startAt = LEVER_TIME * 0.5f + index * REEL_STAGGER;
		}

		/** The symbol at strip index i (procedural, unless overridden). */
		Sym symbol(int i) {
			Sym s = strip.get(i);
			if (s != null) return s;
			int h = (i * 0x9E3779B1) ^ (seed * 0x85EBCA6B);
			h ^= h >>> 15;
			h *= 0x2C1B3C6D;
			h ^= h >>> 12;
			int r = Math.floorMod(h, 32);
			if (r == 0) return Sym.ALLOY;   // tease: jackpots fly past while spinning
			if (r == 1) return Sym.DYE;
			return FILLERS[Math.floorMod(h >>> 8, FILLERS.length)];
		}

		/** Free spin: a little wind-back, then smooth (quadratic) acceleration to full speed. */
		float freePos(float t) {
			float s = t - startAt;
			if (s <= 0) {
				// wind-back while the lever is pulled
				float w = clamp01(t / startAt);
				return -0.25f * (float) Math.sin(w * Math.PI);
			}
			if (s < SPIN_UP) return SPEED * s * s / (2f * SPIN_UP);
			return SPEED * (SPIN_UP / 2f) + SPEED * (s - SPIN_UP);
		}

		float freeVel(float t) {
			float s = t - startAt;
			if (s <= 0) return 0f;
			if (s < SPIN_UP) return SPEED * s / SPIN_UP;
			return SPEED;
		}

		void planStop(float now, float wantStop, Sym sym, boolean fromCurrentMotion) {
			float pos = fromCurrentMotion ? position(now) : freePos(now);
			float vel = fromCurrentMotion ? velocity(now) : freeVel(now);
			if (fromCurrentMotion) {
				strip.remove(target);
				strip.remove(target + 1);
			}
			this.planAt = now;
			this.planPos = pos;
			this.planVel = Math.max(1f, vel);
			// A cubic ease-out starting at velocity v covers v*d/3 symbols in d seconds.
			// Pick the next whole symbol past that, then solve d back so velocity is continuous.
			// Always land at least 3 symbols ahead so the forced symbol is placed off-screen.
			float wantDist = planVel * (wantStop - now) / 3f;
			this.target = Math.max((int) Math.ceil(planPos + wantDist), (int) Math.floor(planPos) + 3);
			float dist = target - planPos;
			this.stopAt = now + 3f * dist / planVel;
			strip.put(target, sym);
			this.landed = sym;
			this.planned = true;
		}

		float position(float t) {
			if (!planned || t <= planAt) return freePos(t);
			if (t >= stopAt) return target + settle(t - stopAt);
			float u = (t - planAt) / (stopAt - planAt);
			return planPos + (target - planPos) * easeOutCubic(u);
		}

		float velocity(float t) {
			if (!planned || t <= planAt) return freeVel(t);
			if (t >= stopAt) return 0f;
			float u = (t - planAt) / (stopAt - planAt);
			float d = stopAt - planAt;
			return (target - planPos) * 3f * (1 - u) * (1 - u) / d;
		}

		/** After stopping: a quick damped kick, and on a near miss a cruel creep toward the jackpot. */
		private float settle(float s) {
			float kick = (float) (Math.sin(s * 38f) * Math.exp(-11f * s) * 0.09f);
			if (!creep) return kick;
			// creep: shortly after landing, inch 40% toward the jackpot below... then fall back
			float c = s - CREEP_DELAY;
			if (c <= 0) return kick;
			float creepAmt;
			if (c < CREEP_UP) creepAmt = 0.4f * easeInOutSine(c / CREEP_UP);
			else if (c < CREEP_UP + CREEP_HOLD) creepAmt = 0.4f;
			else creepAmt = 0.4f * (1f - easeOutBounce(clamp01((c - CREEP_UP - CREEP_HOLD) / CREEP_DROP)));
			return kick + creepAmt;
		}

		/** 0..1 bump used to jolt the cabinet when this reel lands. */
		float impact(float t) {
			if (!planned || t < stopAt) return 0f;
			float s = t - stopAt;
			return (float) (Math.sin(s * 30f) * Math.exp(-14f * s));
		}

		boolean stopped(float t) {
			return planned && t >= stopAt;
		}
	}

	// ------------------------------------------------------------------ easing & colour

	private static float clamp01(float v) {
		return v < 0 ? 0 : (v > 1 ? 1 : v);
	}

	private static float easeOutCubic(float u) {
		u = clamp01(u);
		float i = 1 - u;
		return 1 - i * i * i;
	}

	private static float easeInCubic(float u) {
		u = clamp01(u);
		return u * u * u;
	}

	private static float easeOutBack(float u, float c1) {
		u = clamp01(u);
		float c3 = c1 + 1;
		float x = u - 1;
		return 1 + c3 * x * x * x + c1 * x * x;
	}

	private static float easeInOutSine(float u) {
		return (float) (-(Math.cos(Math.PI * clamp01(u)) - 1) / 2);
	}

	private static float easeOutBounce(float x) {
		final float n1 = 7.5625f, d1 = 2.75f;
		if (x < 1 / d1) return n1 * x * x;
		if (x < 2 / d1) { x -= 1.5f / d1; return n1 * x * x + 0.75f; }
		if (x < 2.5 / d1) { x -= 2.25f / d1; return n1 * x * x + 0.9375f; }
		x -= 2.625f / d1;
		return n1 * x * x + 0.984375f;
	}

	/** Smooth 0..1 sine pulse. */
	private static float pulse(float t, float speed) {
		return 0.5f + 0.5f * (float) Math.sin(t * speed);
	}

	private static int lerpColor(int a, int b, float f) {
		f = clamp01(f);
		int aa = a >>> 24, ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
		int ba = b >>> 24, br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
		return ((int) (aa + (ba - aa) * f) << 24) | ((int) (ar + (br - ar) * f) << 16)
				| ((int) (ag + (bg - ag) * f) << 8) | (int) (ab + (bb - ab) * f);
	}

	/** Fully saturated hue (0..1 wraps) as 0xRRGGBB. */
	private static int hueRgb(float h) {
		float hh = (h - (float) Math.floor(h)) * 6f, sat = 0.75f;
		int sector = (int) hh;
		float f = hh - sector;
		float p = 1 - sat, q = 1 - sat * f, r = 1 - sat * (1 - f);
		float[] rgb = switch (sector) {
			case 0 -> new float[]{1, r, p};
			case 1 -> new float[]{q, 1, p};
			case 2 -> new float[]{p, 1, r};
			case 3 -> new float[]{p, q, 1};
			case 4 -> new float[]{r, p, 1};
			default -> new float[]{1, p, q};
		};
		return ((int) (rgb[0] * 255) << 16) | ((int) (rgb[1] * 255) << 8) | (int) (rgb[2] * 255);
	}

	private static final String RAINBOW = "c6eab9d";

	static String rainbow(String s, float t) {
		StringBuilder sb = new StringBuilder();
		int off = (int) (t * 12f);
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
