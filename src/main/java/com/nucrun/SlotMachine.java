package com.nucrun;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.TooltipRenderUtil;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.DyeColor;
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
 * The Nucleus Slots machine. Spins after every nucleus run.
 * Divan's Alloy -> three alloys line up. A Dye -> three dyes. Anything else -> FAILED.
 *
 * Timeline: coin drops in, lever pull, 3D drum reels spin up, reels stop one by one
 * (with a heartbeat + zoom when two jackpots line up), then a jackpot show or a fail show.
 * All motion is driven by a nanosecond clock and drawn with float transforms.
 */
public final class SlotMachine {
	public static final SlotMachine INSTANCE = new SlotMachine();

	private static final Pattern ALLOY = Pattern.compile("Divan'?s Alloy", Pattern.CASE_INSENSITIVE);
	private static final Pattern DYE = Pattern.compile("\\bDye\\b");

	public enum Outcome { ALLOY, DYE, PROFIT, FAIL }

	enum Sym {
		ALLOY("Alloy", 0xFFFFAA00, 1, SkyItems.DIVAN_ALLOY),
		DYE("Dye", 0xFFFF55FF, 1, SkyItems.DYE),
		MIXTURE("Mixture", 0xFF5555FF, 6, SkyItems.GEMSTONE_MIXTURE),
		GEM("Flawless", 0xFF55FF55, 6, SkyItems.GEMS),
		MITHRIL("Mithril", 0xFF55FFFF, 6, SkyItems.MITHRIL),
		PART("Part", 0xFFFF5555, 5, SkyItems.PARTS),
		JUNK("Junk", 0xFFAAAAAA, 5, SkyItems.JUNK);

		final String label;
		final int color;
		final int weight;
		final SkyItems.Icon[] icons;

		Sym(String label, int color, int weight, SkyItems.Icon... icons) {
			this.label = label;
			this.color = color;
			this.weight = weight;
			this.icons = icons;
		}

		/** The real SkyBlock texture for this symbol; fillers vary their item by reel slot. */
		ItemStack icon(int variant) {
			return icons[Math.floorMod(variant, icons.length)].get();
		}

		boolean jackpot() {
			return this == ALLOY || this == DYE;
		}
	}

	private static final Sym[] FILLERS = {Sym.MIXTURE, Sym.GEM, Sym.MITHRIL, Sym.PART, Sym.JUNK};
	private static final String[] FAIL_LINES = {
			"So close...", "The house always wins.", "One more run. Just one.", "RNGesus is busy.",
			"Gemstone Mixture moment.", "Next one's the one.", "Skill issue (it's RNG).", "Again. AGAIN.",
			"It was RIGHT there.", "Divan is laughing at you.", "Mixture. Again.", "Statistically due. Probably.",
			"The machine felt sorry for you. Briefly.", "Have you tried being luckier?", "99% of gamblers quit before the alloy."
	};
	private static final String[] NEAR_MISS_LINES = {
			"IT WAS RIGHT THERE.", "ONE. SYMBOL.", "The reel blinked first.", "That one hurt.", "So. Close."
	};

	// ---------------------------------------------------------------- layout (GUI px, machine-local)
	private static final int REEL_W = 44, GAP = 8;
	private static final int PANEL_W = REEL_W * 3 + GAP * 4;       // 164
	private static final int SIGN_H = 20;                           // marquee sign above the body
	private static final int REEL_TOP = 8, REEL_H = 78;
	private static final int REEL_MID = REEL_TOP + REEL_H / 2;
	private static final int STATUS_Y = REEL_TOP + REEL_H + 14;    // 100
	private static final int PANEL_H = 166;
	private static final float DRUM_R = 40f;                        // drum radius
	private static final float DRUM_STEP = 0.48f;                   // radians between symbols

	// ---------------------------------------------------------------- timeline (seconds)
	private static final float COIN_TIME = 0.45f;
	private static final float LEVER_AT = 0.45f, LEVER_DOWN = 0.18f, LEVER_UP = 0.5f;
	private static final float REEL_START = 0.7f, REEL_STAGGER = 0.1f, SPIN_UP = 0.35f;
	private static final float RESOLVE_AT = 1.7f, LOOT_WAIT_MAX = 2.5f;
	private static final float[] STOP_AT = {3.5f, 4.7f, 5.9f};
	private static final float SUSPENSE_EXTRA = 3.0f;
	private static final float ANNOUNCE_DELAY = 0.12f;
	private static final float WIN_SHOW = 6.0f, FAIL_SHOW = 4.2f;
	private static final float SPEED = 30f; // symbols per second at full spin
	private static final float CREEP_DELAY = 0.35f, CREEP_UP = 0.6f, CREEP_HOLD = 0.25f, CREEP_DROP = 0.45f;
	private static final float CREEP_TOTAL = CREEP_DELAY + CREEP_UP + CREEP_HOLD + CREEP_DROP;

	private final Random rng = new Random();
	private final Reel[] reels = {new Reel(0), new Reel(1), new Reel(2)};
	private final List<Particle> particles = new ArrayList<>();
	private final List<Cue> cues = new ArrayList<>();

	private boolean active, resolved, announced, practice, nearMiss, hidden;
	private long startNanos, lastFrameNanos;
	private float finishAt;
	private Outcome pending = Outcome.FAIL, forced, queued, result;
	private String failLine = "";
	private Prices.Eval eval;            // what the run's loot was worth (null = unknown)
	private ItemStack profitIcon;        // the run's best drop, shown on all 3 reels for a PROFIT
	private int lastTickCount, dryBroken;
	private float shakeSeed, dodgeX = -1, tension, dim, lastT;
	private boolean creepFallSounded, heartbeatOn;
	private float nextHeartbeat, nextFirework, fountainUntil, smokeUntil;
	private float machineCx = -1, machineCy = 100, machineScale = 1;
	// size of the machine being drawn (casino cabinet or OG chest), for particles that spawn around it
	private float machineW = PANEL_W, machineH = PANEL_H, machinePayOff = 0, machineTrayOff = PANEL_H / 2f;

	private SlotMachine() {}

	public boolean active() { return active; }

	// ================================================================ control

	/** Start a spin after a nucleus run; outcome is decided by the loot that shows up in chat. */
	public void spin() {
		if (!NucConfig.get().slotMachineEnabled) return;
		begin(null, false);
	}

	/** Test spin from /nucrun spin: fixed outcome, never counted in stats, works even if the machine is off. */
	public void practiceSpin(Outcome outcome) {
		begin(outcome, true);
	}

	/** /nucrun skip: hide the show. A real spin still finishes in the background so stats stay right. */
	public void skip() {
		if (active) hidden = true;
	}

	/** RunTracker read the whole loot block. */
	public void lootComplete(Prices.Eval e) {
		if (!active || practice || e == null) return;
		eval = e;
		if (!e.priced() || e.profit() <= 0) return; // a losing (or unpriced) run stays a FAIL
		setProfitIcon(e.topId());
		if (!resolved) {
			if (pending == Outcome.FAIL) pending = Outcome.PROFIT; // jackpots still win over profit
		} else if (!announced) {
			if (result == Outcome.FAIL && !replan(now(), Outcome.PROFIT)) queued = Outcome.PROFIT;
		} else if (result == Outcome.FAIL) {
			Prices.Eval keep = eval;
			undoFail();
			begin(Outcome.PROFIT, false);
			eval = keep;
			setProfitIcon(keep.topId());
			NucRunClient.chat("§e§lWAIT... §a§lIT WAS PROFIT!");
		}
	}

	/** Test spin for /nucrun spin profit: made-up but realistic numbers. */
	public void practiceProfit() {
		begin(Outcome.PROFIT, true);
		eval = new Prices.Eval(true, 2_450_000, 480_000, List.of(), "GEMSTONE_MIXTURE", "Gemstone Mixture");
		setProfitIcon("GEMSTONE_MIXTURE");
	}

	private void setProfitIcon(String id) {
		SkyItems.Icon icon = SkyItems.byId(id);
		profitIcon = icon == null ? null : icon.get();
	}

	/** The reel symbol a profitable run's best drop lands as. */
	private Sym profitSym() {
		String id = eval == null || eval.topId() == null ? "" : eval.topId();
		if (id.equals("GEMSTONE_MIXTURE")) return Sym.MIXTURE;
		if (id.endsWith("_GEM")) return Sym.GEM;
		if (id.equals("MITHRIL_ORE")) return Sym.MITHRIL;
		for (String part : Prices.ROBOT_PARTS) if (part.equals(id)) return Sym.PART;
		return id.isEmpty() ? Sym.MIXTURE : Sym.JUNK;
	}

	private ItemStack reelIcon(Reel reel, int idx, Sym sym) {
		if (result == Outcome.PROFIT && profitIcon != null && idx == reel.target) return profitIcon;
		return sym.icon(reel.variant(idx));
	}

	private void begin(Outcome fixed, boolean isPractice) {
		startNanos = System.nanoTime();
		lastFrameNanos = 0;
		lastT = 0;
		active = true;
		hidden = false;
		resolved = announced = nearMiss = false;
		result = null;
		forced = fixed;
		queued = null;
		practice = isPractice;
		pending = Outcome.FAIL;
		eval = null;
		profitIcon = null;
		creepFallSounded = heartbeatOn = false;
		lastTickCount = 0;
		dryBroken = 0;
		dodgeX = -1;
		machineCx = -1;
		tension = 0;
		fountainUntil = smokeUntil = nextFirework = nextHeartbeat = 0;
		shakeSeed = rng.nextFloat() * 100f;
		particles.clear();
		cues.clear();
		for (Reel r : reels) r.reset(rng.nextInt(100000));

		// Intro sounds: coin clink, lever clunk, reels whirring up
		cue(COIN_TIME - 0.05f, SoundEvents.EXPERIENCE_ORB_PICKUP, 0.7f, 1.7f);
		cue(COIN_TIME, SoundEvents.NOTE_BLOCK_IRON_XYLOPHONE, 0.6f, 1.8f);
		cue(LEVER_AT + 0.05f, SoundEvents.LEVER_CLICK, 0.9f, 0.7f);
		cue(LEVER_AT + LEVER_DOWN, SoundEvents.PISTON_EXTEND, 0.35f, 1.4f);
		cue(REEL_START, SoundEvents.NOTE_BLOCK_PLING, 0.5f, 0.9f);
		cue(REEL_START + 0.1f, SoundEvents.NOTE_BLOCK_PLING, 0.5f, 1.2f);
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
				// Still free-spinning: remember it. Alloy beats dye if both drop.
				if (pending != Outcome.ALLOY) pending = hit;
			} else if (!announced) {
				// Reels already slowing down on a loss: steer them if we still can, else bonus spin after
				if (result == Outcome.FAIL || result == Outcome.PROFIT || (hit == Outcome.ALLOY && result == Outcome.DYE)) {
					if (!replan(now(), hit)) queued = hit;
				}
			} else if (result == Outcome.FAIL || result == Outcome.PROFIT) {
				// Already said FAILED (or just PROFIT): take the loss back and spin again for the real result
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
		if (cfg.history != null && cfg.history.endsWith("P")) cfg.profits = Math.max(0, cfg.profits - 1);
		if (cfg.history != null && (cfg.history.endsWith("X") || cfg.history.endsWith("P"))) {
			cfg.history = cfg.history.substring(0, cfg.history.length() - 1);
		}
		cfg.save();
	}

	private float now() {
		return (System.nanoTime() - startNanos) / 1e9f;
	}

	// ================================================================ resolve

	private void resolve(float now) {
		resolved = true;
		Outcome out = forced != null ? forced : pending;
		forced = null;
		plan(now, out, false);
	}

	/** Re-steer reels that are already slowing down, only while every landing spot is still off-screen. */
	private boolean replan(float now, Outcome out) {
		for (Reel r : reels) {
			if (r.stopped(now) || r.target - (int) Math.floor(r.position(now)) <= 4) return false;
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
			case PROFIT -> land[0] = land[1] = land[2] = profitSym();
			default -> {
				if (rng.nextFloat() < 0.4f) {
					// Near miss: two jackpots, the third stops one short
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
			if (fromCurrentMotion) stop = Math.max(stop, now + 0.6f + 0.35f * i);
			reels[i].planStop(now, stop, land[i], fromCurrentMotion);
		}
		reels[2].creep = nearMiss;
		if (nearMiss) reels[2].strip.put(reels[2].target + 1, teaser); // jackpot sits just past the pay line
		finishAt = 0;
		for (Reel r : reels) finishAt = Math.max(finishAt, r.stopAt);
		if (nearMiss) finishAt = reels[2].stopAt + CREEP_TOTAL; // let the cruel creep play out first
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

	// ================================================================ announce

	private void announce(float t) {
		announced = true;
		if (queued != null && !practice && (result == Outcome.FAIL || (queued != Outcome.PROFIT && result == Outcome.PROFIT)
				|| (queued == Outcome.ALLOY && result == Outcome.DYE))) {
			Outcome q = queued;
			begin(q, false);
			NucRunClient.chat("§e§lWAIT... §6§lBONUS SPIN!");
			return;
		}
		NucConfig cfg = NucConfig.get();
		failLine = nearMiss ? NEAR_MISS_LINES[rng.nextInt(NEAR_MISS_LINES.length)] : FAIL_LINES[rng.nextInt(FAIL_LINES.length)];
		int dryNext = cfg.dryStreak + (practice ? 0 : 1);
		if (result == Outcome.FAIL && !nearMiss && dryNext > 0 && dryNext % 25 == 0) failLine = "§d§l" + dryNext + " DRY. RNGesus has left the chat.";

		if (!practice) {
			cfg.spins++;
			switch (result) {
				case ALLOY -> {
					cfg.alloys++;
					dryBroken = cfg.dryStreak;
					cfg.dryStreak = 0;
					cfg.pushHistory('A');
					NucRunClient.chat("§d§lCRAZY RARE DROP! §6Divan's Alloy §7(after " + dryBroken + " dry runs)");
				}
				case DYE -> {
					cfg.dyes++;
					dryBroken = cfg.dryStreak;
					cfg.dryStreak = 0;
					cfg.pushHistory('D');
					NucRunClient.chat("§d§lPRAY RNGESUS DROP! " + rainbow("Dye", 0) + " §7(after " + dryBroken + " dry runs)");
				}
				case PROFIT -> {
					cfg.profits++;
					cfg.dryStreak++;
					cfg.bestDryStreak = Math.max(cfg.bestDryStreak, cfg.dryStreak);
					cfg.pushHistory('P');
					if (eval != null) NucRunClient.chat("§a§lPROFIT! §6+" + Prices.coins(eval.profit()) + " coins §7(loot §6"
							+ Prices.coins(eval.value()) + "§7, cost §c" + Prices.coins(eval.cost()) + "§7)");
				}
				default -> {
					cfg.dryStreak++;
					cfg.bestDryStreak = Math.max(cfg.bestDryStreak, cfg.dryStreak);
					cfg.pushHistory('X');
					if (eval != null && eval.priced()) NucRunClient.chat("§c§lLOSS §c" + Prices.coins(eval.profit()) + " coins §7(loot §6"
							+ Prices.coins(eval.value()) + "§7, cost §c" + Prices.coins(eval.cost()) + "§7)");
				}
			}
			if (eval != null && eval.priced()) cfg.totalProfit += Math.round(eval.profit());
			cfg.save();
		}
		if (hidden) return;

		if (result == Outcome.FAIL) startFailShow(t);
		else startWinShow(t);
	}

	private void startWinShow(float t) {
		if (result == Outcome.PROFIT) {
			startProfitShow(t);
			return;
		}
		boolean alloy = result == Outcome.ALLOY;
		// Fanfare on trumpet + bell: C E G C' ... C'(held)  (note-block pitch = 2^((n-12)/12))
		int[] notes = {6, 10, 13, 18};
		for (int i = 0; i < notes.length; i++) {
			cue(t + i * 0.11f, SoundEvents.NOTE_BLOCK_TRUMPET, 0.8f, notePitch(notes[i]));
			cue(t + i * 0.11f, SoundEvents.NOTE_BLOCK_BELL, 0.6f, notePitch(notes[i]));
		}
		cue(t + 0.55f, SoundEvents.NOTE_BLOCK_TRUMPET, 1f, notePitch(18));
		cue(t + 0.55f, SoundEvents.NOTE_BLOCK_TRUMPET, 0.8f, notePitch(22));
		cue(t + 0.55f, SoundEvents.NOTE_BLOCK_TRUMPET, 0.8f, notePitch(13));
		cue(t, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, alloy ? 1f : 1.2f);
		cue(t + 0.05f, SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, 1f, 1f);
		cue(t + 0.2f, alloy ? SoundEvents.TOTEM_USE : SoundEvents.AMETHYST_BLOCK_CHIME, 0.6f, 1.2f);
		cue(t + 0.9f, SoundEvents.PLAYER_LEVELUP, 0.8f, 0.9f);
		// "J-A-C-K-P-O-T" letter slams, rising pitch
		for (int i = 0; i < 8; i++) cue(t + 0.15f + i * 0.07f, SoundEvents.NOTE_BLOCK_PLING, 0.5f, notePitch(6 + i * 2));

		if (NucConfig.get().ogStyle()) { // the prize flooding the menu, ring by ring
			for (int i = 0; i < 6; i++) cue(t + 0.4f + i * 0.08f, SoundEvents.EXPERIENCE_ORB_PICKUP, 0.35f, 0.8f + i * 0.12f);
		}
		fountainUntil = t + 2.2f;
		nextFirework = t + 0.3f;
		confettiRain(alloy ? 120 : 150);
	}

	/** A smaller win: cash register, a happy arpeggio and a short coin fountain. */
	private void startProfitShow(float t) {
		int[] notes = {6, 10, 13, 18, 22};
		for (int i = 0; i < notes.length; i++) cue(t + i * 0.08f, SoundEvents.NOTE_BLOCK_PLING, 0.6f, notePitch(notes[i]));
		cue(t, SoundEvents.EXPERIENCE_ORB_PICKUP, 0.8f, 1.2f);
		cue(t + 0.45f, SoundEvents.PLAYER_LEVELUP, 0.6f, 1.3f);
		if (NucConfig.get().ogStyle()) {
			for (int i = 0; i < 5; i++) cue(t + 0.4f + i * 0.08f, SoundEvents.EXPERIENCE_ORB_PICKUP, 0.3f, 0.9f + i * 0.12f);
		}
		fountainUntil = t + 1.2f;
		confettiRain(50);
	}

	private void startFailShow(float t) {
		// Sad trombone: wah... wah... wah... wahhhhh (with a wobble on the last note)
		float[] pitches = {notePitch(10), notePitch(9), notePitch(8)};
		for (int i = 0; i < 3; i++) cue(t + 0.15f + i * 0.38f, SoundEvents.NOTE_BLOCK_TRUMPET, 0.9f, pitches[i]);
		for (int i = 0; i < 5; i++) cue(t + 1.29f + i * 0.09f, SoundEvents.NOTE_BLOCK_TRUMPET, 0.8f - i * 0.1f, notePitch(7) * (i % 2 == 0 ? 1f : 0.97f));
		cue(t, SoundEvents.ANVIL_LAND, 0.45f, 0.6f);          // the stamp
		cue(t + 0.02f, SoundEvents.NOTE_BLOCK_BASS, 1f, 0.5f);
		cue(t + 0.5f, SoundEvents.FIRE_EXTINGUISH, 0.35f, 0.8f); // machine fizzles out
		if (nearMiss) cue(t + 0.3f, SoundEvents.VILLAGER_NO, 0.9f, 0.9f);
		smokeUntil = t + 2.2f;
		stampDust();
	}

	// ================================================================ render

	public void render(GuiGraphicsExtractor g) {
		if (!active) return;
		long nowNanos = System.nanoTime();
		float t = (nowNanos - startNanos) / 1e9f;
		float dt = lastFrameNanos == 0 ? 0f : Math.min(0.05f, (nowNanos - lastFrameNanos) / 1e9f);
		lastFrameNanos = nowNanos;

		boolean lootWait = !practice && RunTracker.INSTANCE.readingLoot() && t < RESOLVE_AT + LOOT_WAIT_MAX;
		if (!resolved && t >= RESOLVE_AT && !lootWait) resolve(t);
		if (resolved && !announced && t >= finishAt + ANNOUNCE_DELAY) {
			announce(t);
			if (!announced) return; // a bonus spin just started; draw it from next frame
		}
		float showEnd = finishAt + ANNOUNCE_DELAY + (result == Outcome.FAIL ? FAIL_SHOW : WIN_SHOW);
		if (announced && t >= showEnd && particles.isEmpty()) {
			active = false;
			return;
		}
		if (hidden) {
			particles.clear();
			cues.clear();
			lastT = t;
			return;
		}

		runCues(t);
		reelSounds(t);
		suspenseSounds(t);

		Minecraft mc = Minecraft.getInstance();
		Font font = mc.font;
		NucConfig cfg = NucConfig.get();
		int sw = g.guiWidth(), sh = g.guiHeight();

		// ---- tension (two jackpots lined up, last reel still going / creeping)
		boolean tense = resolved && !announced && reels[0].stopped(t) && reels[1].stopped(t)
				&& reels[0].landed == reels[1].landed && reels[0].landed != null && reels[0].landed.jackpot();
		tension = approach(tension, tense ? 1f : 0f, dt, tense ? 3f : 8f);

		// ---- screen dim + vignette behind everything
		float in = clamp01(t / 0.35f);
		float out = announced ? clamp01((t - (showEnd - 0.5f)) / 0.5f) : 0f;
		float dimTarget = (0.28f + 0.42f * tension) * (1f - out) * in;
		if (announced && result == Outcome.FAIL) dimTarget += 0.1f * (1f - out);
		dim = approach(dim, dimTarget, dt, 10f);
		if (dim > 0.01f) {
			int a = (int) (dim * 255);
			g.fill(0, 0, sw, sh, (a << 24));
			// vignette: darker edges
			int edge = Math.min(255, (int) (a * 1.3f));
			g.fillGradient(0, 0, sw, sh / 4, edge << 24, 0);
			g.fillGradient(0, sh * 3 / 4, sw, sh, 0, edge << 24);
		}

		// ---- placement: auto-fit to the screen, dodge the HUD, zoom on tension, punch on win
		// leave room for the 12% tension zoom + win punch so the cabinet never leaves the screen
		boolean og = cfg.ogStyle();
		float contentH = og ? OG_TOP + OG_H + OG_BELOW : PANEL_H + SIGN_H + 12f;
		machineW = og ? OG_W : PANEL_W;
		machineH = og ? OG_H : PANEL_H;
		machinePayOff = og ? OG_PAY_Y + 8 - OG_H / 2f : REEL_MID - PANEL_H / 2f + SIGN_H / 2f;
		machineTrayOff = og ? OG_H / 2f - 6 : PANEL_H / 2f - SIGN_H / 2f - 6;
		float fit = Math.min(cfg.slotScale, (sh - 36f) / (contentH * 1.24f));
		fit = Math.max(0.4f, fit);
		float winSince = announced ? t - finishAt - ANNOUNCE_DELAY : -1f;
		float punch = winSince >= 0 && result != Outcome.FAIL ? (float) (0.1 * Math.exp(-5 * winSince) * Math.cos(winSince * 18)) : 0f;
		float zoom = fit * (1f + 0.12f * easeInOutSine(tension) + punch);
		float drop = easeOutBack(clamp01(t / 0.5f), 1.3f);
		float scaleIn = 0.55f + 0.45f * drop;
		float scaleOut = 1f - 0.35f * easeInCubic(out);
		float s = zoom * scaleIn * scaleOut;

		float wantCx = sw / 2f;
		float halfW = (machineW / 2f + (og ? 6 : 30)) * s;
		if (TrackerHud.screenRight > 0 && wantCx - halfW < TrackerHud.screenRight + 6f && 26f < TrackerHud.screenBottom) {
			wantCx = Math.min(TrackerHud.screenRight + 6f + halfW, sw - halfW);
		}
		if (dodgeX < 0) dodgeX = wantCx;
		dodgeX = approach(dodgeX, wantCx, dt, 10f);

		float shakeX = 0, shakeY = 0;
		if (winSince >= 0 && winSince < 0.7f) {
			float amp = (result == Outcome.FAIL ? 3.2f : 4f) * (1f - winSince / 0.7f);
			amp *= amp / 3f;
			shakeX = (float) (Math.sin(winSince * 63f + shakeSeed) * amp);
			shakeY = (float) (Math.cos(winSince * 51f + shakeSeed * 1.7f) * amp);
		}
		for (Reel r : reels) shakeY += r.impact(t) * 1.4f;
		if (tension > 0.01f) { // nervous tremble while waiting on the last reel
			shakeX += (float) Math.sin(t * 47f) * 0.4f * tension;
		}

		float cy = og ? 18f + (OG_TOP + OG_H / 2f) * fit * 1.12f : 22f + (SIGN_H + 6f + PANEL_H / 2f) * fit * 1.12f;
		float cx = dodgeX;
		machineCx = cx;
		machineCy = cy;
		machineScale = s;
		float alphaOut = 1f - out;

		// ---- light rays behind the machine (anticipation faintly, full on a win)
		float rayStrength = Math.max(tension * 0.35f, winSince >= 0 && result != Outcome.FAIL ? Math.min(1f, winSince * 4f) * alphaOut : 0f);
		if (rayStrength > 0.01f) drawRays(g, cx, cy, t, rayStrength, Math.max(sw, sh));

		// ---- the machine itself
		if (out < 1f) {
			g.pose().pushMatrix();
			g.pose().translate(cx + shakeX, cy + shakeY);
			g.pose().scale(s, s);
			if (og) {
				g.pose().translate(-OG_W / 2f, -OG_H / 2f);
				drawOg(g, font, t, winSince);
			} else {
				g.pose().translate(-PANEL_W / 2f, -PANEL_H / 2f + SIGN_H / 2f);
				drawCabinet(g, font, t, winSince);
				drawReels(g, font, t, winSince);
				drawLever(g, t);
				drawCoin(g, t);
				drawStatus(g, font, t, winSince);
				if (winSince >= 0 && result == Outcome.FAIL) drawStamp(g, font, winSince, PANEL_W / 2f, REEL_MID);
			}
			g.pose().popMatrix();
		}

		// ---- particles + white flash
		spawnOngoing(t, cx, cy, s, sw, sh);
		renderParticles(g, dt);
		if (winSince >= 0 && winSince < 0.35f && result != Outcome.FAIL) {
			int a = (int) ((1f - winSince / 0.35f) * (result == Outcome.ALLOY ? 200 : 170));
			int rgb = result == Outcome.ALLOY ? 0xFFF4C0 : 0xFFFFFF;
			g.fill(0, 0, sw, sh, (a << 24) | rgb);
		}
		lastT = t;
	}

	// ---------------------------------------------------------------- pieces

	private void drawRays(GuiGraphicsExtractor g, float cx, float cy, float t, float strength, float len) {
		int n = 18;
		g.pose().pushMatrix();
		g.pose().translate(cx, cy);
		g.pose().rotate(t * 0.35f);
		for (int i = 0; i < n; i++) {
			g.pose().pushMatrix();
			g.pose().rotate((float) (i * Math.PI * 2 / n));
			int rgb;
			if (!announced) rgb = 0xFFE9A0;                                  // anticipation: soft gold
			else if (result == Outcome.DYE) rgb = hueRgb(i / (float) n + t * 0.2f); // dye: rainbow
			else if (result == Outcome.PROFIT) rgb = i % 2 == 0 ? 0x55FF55 : 0xC8FFC8;  // profit: green
			else rgb = i % 2 == 0 ? 0xFFD700 : 0xFFF6C8;                       // alloy: gold
			int a1 = (int) (strength * (i % 2 == 0 ? 60 : 38));
			int a2 = (int) (strength * (i % 2 == 0 ? 35 : 20));
			g.fill(0, -6, (int) len, 6, (a2 << 24) | rgb);
			g.fill(0, -2, (int) (len * 0.8f), 2, (a1 << 24) | rgb);
			g.pose().popMatrix();
		}
		g.pose().popMatrix();
	}

	private boolean won(float winSince) {
		return winSince >= 0 && result != Outcome.FAIL;
	}

	private void drawCabinet(GuiGraphicsExtractor g, Font font, float t, float winSince) {
		int w = PANEL_W, h = PANEL_H;
		boolean won = won(winSince);
		boolean failed = winSince >= 0 && result == Outcome.FAIL;

		// Glow halo
		if (won || tension > 0.05f) {
			float p = pulse(t, won ? 9f : 5f);
			float k = won ? 1f : tension * 0.6f;
			int rgb = result == Outcome.DYE && won ? hueRgb(t * 0.6f) : 0xFFAA00;
			for (int i = 5; i >= 1; i--) {
				int a = (int) ((50 + 90 * p) * k / (i + 1));
				g.fill(-3 - i * 3, -SIGN_H - 3 - i * 3, w + 3 + i * 3, h + 3 + i * 3, (a << 24) | rgb);
			}
		}

		// Body: chrome frame, deep purple shell
		int frame = won ? (result == Outcome.ALLOY ? lerpColor(0xFFFFD700, 0xFFFFF4B0, pulse(t, 6f))
				: result == Outcome.PROFIT ? lerpColor(0xFF33CC33, 0xFFAAFFAA, pulse(t, 6f)) : 0xFF000000 | hueRgb(t * 0.8f))
				: lerpColor(0xFF6A1FB8, 0xFF9B45F0, pulse(t, 2f));
		if (failed) frame = lerpColor(frame, 0xFF3A2A44, clamp01(winSince / 0.6f));
		g.fill(-4, -4, w + 4, h + 4, 0xFF15081F);
		g.fill(-3, -3, w + 3, h + 3, frame);
		g.fillGradient(-1, -1, w + 1, h + 1, 0xFF4A4A58, 0xFF1C1C24);
		g.fillGradient(0, 0, w, h, 0xF52A1440, 0xF50C0614);
		// side chrome strips
		g.fillGradient(0, 0, 3, h, 0x50FFFFFF, 0x10FFFFFF);
		g.fillGradient(w - 3, 0, w, h, 0x10FFFFFF, 0x40FFFFFF);

		// Marquee sign
		int sy = -SIGN_H;
		g.fill(8, sy - 2, w - 8, -1, frame);
		g.fillGradient(9, sy - 1, w - 9, -2, 0xFF3B0F5C, 0xFF1A0629);
		String title = practice ? "§d§lNUCLEUS §6§lSLOTS §8(test)" : "§d§lNUCLEUS §6§lSLOTS";
		g.pose().pushMatrix();
		float titleBob = won ? (float) Math.sin(t * 10) * 1.2f : 0f;
		g.pose().translate(w / 2f, sy + 5 + titleBob);
		g.centeredText(font, title, 0, 0, 0xFFFFFFFF);
		g.pose().popMatrix();

		// Bulbs around sign + body. Chase while spinning, strobe on win, die one by one on fail.
		int bulbs = 16;
		float chase = won ? 16f : (resolved ? 7f : 10f);
		for (int i = 0; i < bulbs; i++) {
			float phase = (float) Math.sin(i * 0.9f - t * chase) * 0.5f + 0.5f;
			int on = won && result == Outcome.DYE ? 0xFF000000 | hueRgb(i / (float) bulbs + t * 0.5f)
					: won ? (((int) (t * 12) + i) % 2 == 0 ? 0xFFFFFFFF : 0xFFFFD700) : 0xFFFFEE88;
			float lit = won ? 1f : phase;
			if (failed) {
				float offAt = 0.1f + i * 0.04f; // power down in sequence
				lit = winSince < offAt ? phase : (winSince < offAt + 0.08f ? 1f : 0.05f);
			}
			int c = lerpColor(0xFF3A2010, on, lit);
			int bx = 4 + i * (w - 10) / (bulbs - 1);
			g.fill(bx, h + 1, bx + 2, h + 3, c);
			int sx = 10 + i * (w - 22) / (bulbs - 1);
			g.fill(sx, sy - 3, sx + 2, sy - 1, c);
		}

		// Coin slot (top right) and payout tray (bottom)
		g.fill(w - 26, 2, w - 12, 5, 0xFF000000);
		g.fill(w - 27, 1, w - 11, 2, 0xFF777788);
		g.fill(30, h - 10, w - 30, h - 3, 0xFF0A0A0E);
		g.fill(30, h - 11, w - 30, h - 10, 0xFF777788);

	}

	private void drawReels(GuiGraphicsExtractor g, Font font, float t, float winSince) {
		boolean won = won(winSince);
		// Pay line arrows + frame around the reel bank
		g.fill(GAP - 3, REEL_TOP - 3, PANEL_W - GAP + 3, REEL_TOP + REEL_H + 3, 0xFF0A0A0E);
		g.fillGradient(GAP - 2, REEL_TOP - 2, PANEL_W - GAP + 2, REEL_TOP + REEL_H + 2, 0xFF9A9AAA, 0xFF4A4A58);

		for (int i = 0; i < 3; i++) {
			int rx = GAP + i * (REEL_W + GAP);
			Reel reel = reels[i];
			float pos = reel.position(t);
			float vel = Math.abs(reel.velocity(t));
			boolean spotlight = i == 2 && tension > 0.05f;

			g.fill(rx - 1, REEL_TOP - 1, rx + REEL_W + 1, REEL_TOP + REEL_H + 1, 0xFF000000);
			if (spotlight) {
				int c = lerpColor(0xFF000000, 0xFFFFD700, tension * pulse(t, 10f + tension * 8f));
				g.fill(rx - 2, REEL_TOP - 2, rx + REEL_W + 2, REEL_TOP + REEL_H + 2, c);
			}
			g.fillGradient(rx, REEL_TOP, rx + REEL_W, REEL_MID, 0xFFC8C8D4, 0xFFF6F6FC);
			g.fillGradient(rx, REEL_MID, rx + REEL_W, REEL_TOP + REEL_H, 0xFFF6F6FC, 0xFFB0B0C0);

			if (won) {
				float p = pulse(t, 8f);
				int glow = result == Outcome.ALLOY ? lerpColor(0x50FFAA00, 0xC0FFD700, p) : result == Outcome.PROFIT ? lerpColor(0x5033CC33, 0xC077FF77, p)
						: (((int) (0x50 + 0x70 * p)) << 24) | hueRgb(t * 0.7f + i * 0.2f);
				g.fill(rx, REEL_MID - 11, rx + REEL_W, REEL_MID + 11, glow);
			}

			// 3D drum: symbols sit on a cylinder; height squashes and spacing tightens toward the edges
			g.enableScissor(rx, REEL_TOP, rx + REEL_W, REEL_TOP + REEL_H);
			int base = (int) Math.floor(pos);
			float frac = pos - base;
			float stretch = 1f + Math.min(0.9f, vel / 34f);
			int trailA = (int) (Math.min(1f, vel / SPEED) * 60);
			for (int k = -3; k <= 3; k++) {
				float theta = (k - frac) * DRUM_STEP;
				if (Math.abs(theta) >= Math.PI / 2 - 0.05) continue;
				float y = REEL_MID + DRUM_R * (float) Math.sin(theta);
				float squash = (float) Math.cos(theta);
				Sym sym = reel.symbol(base + k);
				float sc = 1.25f;
				if (won && base + k == reel.target) sc *= 1f + 0.15f * pulse(t, 8f);
				if (reel.creep && i == 2 && base + k == reel.target + 1 && reel.stopped(t)) {
					sc *= 1f + 0.08f * pulse(t, 14f); // the teaser jackpot throbs just out of reach
				}
				g.pose().pushMatrix();
				g.pose().translate(rx + REEL_W / 2f, y);
				if (trailA > 4) g.fill(-8, -5, 8, 11, (trailA << 24) | (sym.color & 0xFFFFFF));
				g.pose().scale(sc, sc * squash * stretch);
				g.pose().translate(-8f, -8f);
				g.item(reelIcon(reel, base + k, sym), 0, 0);
				g.pose().popMatrix();
			}
			g.disableScissor();

			// Cylinder shading: dark at the top/bottom curve, glossy highlight across the middle
			g.fillGradient(rx, REEL_TOP, rx + REEL_W, REEL_TOP + 22, 0xE0000000, 0x00000000);
			g.fillGradient(rx, REEL_TOP + REEL_H - 22, rx + REEL_W, REEL_TOP + REEL_H, 0x00000000, 0xE0000000);
			g.fillGradient(rx, REEL_MID - 14, rx + REEL_W, REEL_MID - 9, 0x00FFFFFF, 0x26FFFFFF);
			g.fill(rx + 2, REEL_TOP + 1, rx + 4, REEL_TOP + REEL_H - 1, 0x30FFFFFF);
			if (vel > 2f) { // speed streaks
				int a = (int) (Math.min(1f, vel / SPEED) * 40);
				g.fill(rx + 6, REEL_TOP, rx + 7, REEL_TOP + REEL_H, (a << 24) | 0xFFFFFF);
				g.fill(rx + REEL_W - 8, REEL_TOP, rx + REEL_W - 7, REEL_TOP + REEL_H, (a << 24) | 0xFFFFFF);
			}

			if (reel.stopped(t) && reel.landed != null) {
				float a = clamp01((t - reel.stopAt) / 0.2f);
				int alpha = Math.max(5, (int) (a * 255));
				g.centeredText(font, reel.landed.label, rx + REEL_W / 2, REEL_TOP + REEL_H + 4, (alpha << 24) | (reel.landed.color & 0xFFFFFF));
			}
		}

		// Pay line: arrows pointing in from both sides
		int col;
		if (!announced) col = lerpColor(0xB0FF3333, 0xFFFF6666, pulse(t, 3f + tension * 10f));
		else if (result == Outcome.FAIL) col = 0xFF992222;
		else col = result == Outcome.ALLOY ? lerpColor(0xFFFFD700, 0xFFFFFFFF, pulse(t, 10f))
				: result == Outcome.PROFIT ? lerpColor(0xFF33CC33, 0xFFFFFFFF, pulse(t, 10f)) : 0xFF000000 | hueRgb(t);
		for (int r = 0; r < 4; r++) {
			g.fill(GAP - 6 + r, REEL_MID - 3 + r, GAP - 5 + r, REEL_MID + 4 - r, col);
			g.fill(PANEL_W - GAP + 5 - r, REEL_MID - 3 + r, PANEL_W - GAP + 6 - r, REEL_MID + 4 - r, col);
		}
		g.horizontalLine(GAP, PANEL_W - GAP - 1, REEL_MID, (col & 0x00FFFFFF) | 0x60000000);
	}

	private void drawLever(GuiGraphicsExtractor g, float t) {
		float lt = t - LEVER_AT;
		float pull;
		if (lt < 0) pull = 0f;
		else if (lt < LEVER_DOWN) pull = easeInCubic(lt / LEVER_DOWN);
		else pull = 1f - easeOutBack(clamp01((lt - LEVER_DOWN) / LEVER_UP), 2.4f);
		int baseX = PANEL_W + 3;
		int pivotY = REEL_MID;
		g.fill(baseX, pivotY - 9, baseX + 6, pivotY + 9, 0xFF2A2A33);
		g.fill(baseX + 1, pivotY - 8, baseX + 5, pivotY + 8, 0xFF6A6A7A);
		float len = 34f;
		float angle = (float) Math.toRadians(-80 + 160 * pull); // -80 = up, +80 = down
		g.pose().pushMatrix();
		g.pose().translate(baseX + 3f, pivotY);
		g.pose().rotate(angle);
		g.fill(0, -1, (int) len, 2, 0xFFC8C8D8);
		g.fill(0, -1, (int) len, 0, 0xFFFFFFFF);
		g.pose().translate(len, 0.5f);
		g.fill(-4, -4, 4, 4, 0xFF8A0010);
		g.fill(-3, -3, 3, 3, 0xFFFF2233);
		g.fill(-2, -2, 0, 0, 0xFFFFAAAA);
		g.pose().popMatrix();
	}

	private void drawCoin(GuiGraphicsExtractor g, float t) {
		if (t >= COIN_TIME) return;
		float u = t / COIN_TIME;
		float x0 = PANEL_W + 50, y0 = PANEL_H + 10, x1 = PANEL_W - 19, y1 = 3;
		float x = x0 + (x1 - x0) * u;
		float y = y0 + (y1 - y0) * u - (float) Math.sin(u * Math.PI) * 60f; // arc
		float sc = 1.4f - 0.8f * easeInCubic(u);
		g.pose().pushMatrix();
		g.pose().translate(x, y);
		g.pose().rotate(u * 9f);
		g.pose().scale(sc, sc);
		g.pose().translate(-8f, -8f);
		g.item(COIN, 0, 0);
		g.pose().popMatrix();
	}

	private void drawStatus(GuiGraphicsExtractor g, Font font, float t, float winSince) {
		int cx = PANEL_W / 2;
		if (winSince < 0) {
			if (tension > 0.05f) {
				float s = 1.1f + 0.15f * (float) Math.sin(t * (14f + tension * 10f));
				g.pose().pushMatrix();
				g.pose().translate(cx, STATUS_Y + 5);
				g.pose().scale(s, s);
				g.centeredText(font, "§l!! ONE MORE !!", 0, -4, lerpColor(0xFFFFFF55, 0xFFFF7700, pulse(t, 9f)));
				g.pose().popMatrix();
			} else if (t < REEL_START) {
				g.centeredText(font, "§7Inserting run...", cx, STATUS_Y + 1, 0xFFFFFFFF);
			} else {
				g.centeredText(font, "§7Rolling" + ".".repeat((int) (t * 4) % 4), cx, STATUS_Y + 1, 0xFFFFFFFF);
			}
		} else if (result != Outcome.FAIL) {
			drawJackpotLetters(g, font, cx, STATUS_Y + 5, winSince, t);
			float a = clamp01((winSince - 0.75f) / 0.3f);
			if (a > 0.02f) {
				int al = Math.max(5, (int) (a * 255)) << 24;
				String sub = result == Outcome.ALLOY ? "§lDIVAN'S ALLOY" : result == Outcome.PROFIT
						? "§l+" + (eval == null ? "?" : Prices.coins(eval.profit())) + " COINS" : rainbow("DYE DROP", t);
				int col = result == Outcome.ALLOY ? lerpColor(0xFFFFAA00, 0xFFFFFF77, pulse(t, 7f))
						: result == Outcome.PROFIT ? lerpColor(0xFF55FF55, 0xFFFFFF77, pulse(t, 7f)) : 0xFFFFFFFF;
				g.centeredText(font, sub, cx, STATUS_Y + 17, (col & 0xFFFFFF) | al);
				// the real prize item, bobbing either side of its name
				ItemStack prize = prizeIcon();
				int half = font.width(sub) / 2 + 12;
				for (int side = -1; side <= 1; side += 2) {
					float bob = (float) Math.sin(t * 5f + side) * 2f;
					float ps = 0.6f + 0.4f * easeOutCubic(a);
					g.pose().pushMatrix();
					g.pose().translate(cx + side * half, STATUS_Y + 20 + bob);
					g.pose().scale(ps, ps);
					g.pose().translate(-8f, -8f);
					g.item(prize, 0, 0);
					g.pose().popMatrix();
				}
				if (!practice && dryBroken > 0) {
					g.centeredText(font, "§7Dry streak broken: §c" + dryBroken + " §7runs", cx, STATUS_Y + 28, 0xFFFFFF | al);
				}
			}
		} else {
			float a = clamp01((winSince - 0.35f) / 0.3f);
			if (a > 0.02f) {
				int al = Math.max(5, (int) (a * 255)) << 24;
				g.centeredText(font, (nearMiss ? "§c" : "§7") + failLine, cx, STATUS_Y + 14, 0xFFFFFF | al);
			}
		}
		drawLuckMeter(g, font, t);
		drawHistory(g, PANEL_H - 19);
		if (winSince >= 0 && result == Outcome.FAIL) { // the whole cabinet goes dark (drawn over the reels)
			int a = (int) (clamp01((winSince - 0.4f) / 0.6f) * 0x70);
			g.fill(0, 0, PANEL_W, PANEL_H, a << 24);
		}
	}

	/** J-A-C-K-P-O-T-! slam in one letter at a time. */
	private void drawJackpotLetters(GuiGraphicsExtractor g, Font font, int cx, int y, float since, float t) {
		String word = result == Outcome.PROFIT ? "PROFIT!" : "JACKPOT!";
		float scale = 2f;
		int total = 0;
		for (char c : word.toCharArray()) total += font.width("§l" + c);
		float x = cx - total * scale / 2f;
		for (int i = 0; i < word.length(); i++) {
			String ch = "§l" + word.charAt(i);
			float cw = font.width(ch) * scale;
			float ls = since - 0.15f - i * 0.07f;
			if (ls > 0) {
				float slam = 1f + 2.2f * (1f - easeOutCubic(clamp01(ls / 0.16f)));
				float wave = (float) Math.sin(t * 8f - i * 0.7f) * 1.5f * clamp01((ls - 0.3f) * 3f);
				int col = result == Outcome.ALLOY ? lerpColor(0xFFFFAA00, 0xFFFFFF88, pulse(t * 1.3f - i * 0.15f, 6f))
						: result == Outcome.PROFIT ? lerpColor(0xFF33DD33, 0xFFCCFFAA, pulse(t * 1.3f - i * 0.15f, 6f))
						: 0xFF000000 | hueRgb(i / 8f + t * 0.6f);
				g.pose().pushMatrix();
				g.pose().translate(x + cw / 2f, y + wave);
				g.pose().scale(scale * slam, scale * slam);
				g.text(font, ch, -font.width(ch) / 2, -4, 0xFF331100, false); // drop shadow
				g.pose().translate(-0.6f, -0.6f);
				g.text(font, ch, -font.width(ch) / 2, -4, col, false);
				g.pose().popMatrix();
			}
			x += cw;
		}
	}

	/** Rubber stamp slammed across the glass. */
	private void drawStamp(GuiGraphicsExtractor g, Font font, float since, float sx, float sy) {
		float slam = clamp01(since / 0.14f);
		float scale = 2.6f + 3f * (1f - easeInCubic(slam));
		int a = (int) (Math.min(1f, since / 0.08f) * 235);
		String word = "§lFAILED";
		int w = font.width(word);
		g.pose().pushMatrix();
		g.pose().translate(sx, sy);
		g.pose().rotate(-0.22f);
		g.pose().scale(scale, scale);
		// stamp border
		int bc = (a << 24) | 0xCC1111;
		g.fill(-w / 2 - 4, -8, w / 2 + 4, -7, bc);
		g.fill(-w / 2 - 4, 6, w / 2 + 4, 7, bc);
		g.fill(-w / 2 - 4, -8, -w / 2 - 3, 7, bc);
		g.fill(w / 2 + 3, -8, w / 2 + 4, 7, bc);
		g.fill(-w / 2 - 3, -7, w / 2 + 3, 6, (Math.min(a, 90) << 24) | 0x220000);
		g.text(font, word, -w / 2, -4, (a << 24) | 0xFF2222, false);
		g.pose().popMatrix();
	}

	/** Pity meter: fills up the longer you go without a jackpot. Purely for the drama. */
	private void drawLuckMeter(GuiGraphicsExtractor g, Font font, float t) {
		int dry = NucConfig.get().dryStreak;
		float fill = 1f - (float) Math.exp(-dry / 15.0);
		int x0 = 30, x1 = PANEL_W - 30, y = PANEL_H - 26;
		g.fill(x0 - 1, y - 1, x1 + 1, y + 4, 0xFF000000);
		g.fill(x0, y, x1, y + 3, 0xFF221122);
		int fx = x0 + (int) ((x1 - x0) * fill);
		int col = lerpColor(0xFFFFAA00, 0xFFFF2200, fill);
		if (fill > 0.6f) col = lerpColor(col, 0xFFFFFF55, pulse(t, 12f) * 0.5f);
		g.fill(x0, y, fx, y + 3, col);
		g.pose().pushMatrix();
		g.pose().translate(x0 - 2f, y - 1f);
		g.pose().scale(0.5f, 0.5f);
		g.text(font, "§7HEAT", -font.width("HEAT") - 2, 0, 0xFFFFFFFF, false);
		g.pose().popMatrix();
	}

	private void drawHistory(GuiGraphicsExtractor g, int y) {
		String h = NucConfig.get().history;
		if (h == null || h.isEmpty()) return;
		int n = h.length(), pip = 5, spacing = 2;
		int x = (PANEL_W - (n * pip + (n - 1) * spacing)) / 2;
		for (int i = 0; i < n; i++) {
			char c = h.charAt(i);
			int col = c == 'A' ? 0xFFFFAA00 : c == 'D' ? 0xFFFF55FF : c == 'P' ? 0xFF55FF55 : 0xFF552222;
			g.fill(x, y, x + pip, y + pip, 0xFF000000);
			g.fill(x + 1, y + 1, x + pip - 1, y + pip - 1, col);
			x += pip + spacing;
		}
	}


	// ================================================================ OG style: a SkyBlock chest menu

	private static final Identifier CHEST_BG = Identifier.withDefaultNamespace("textures/gui/container/generic_54.png");
	private static final Identifier SLOT_HL_BACK = Identifier.withDefaultNamespace("container/slot_highlight_back");
	private static final Identifier SLOT_HL_FRONT = Identifier.withDefaultNamespace("container/slot_highlight_front");
	private static final int OG_ROWS = 6, OG_REEL_ROWS = 5, OG_PAY_ROW = 2;
	private static final int OG_W = 176, OG_H = 17 + OG_ROWS * 18 + 7;  // 132: a 6-row chest
	private static final int OG_TOP = 26, OG_BELOW = 72;                // room for JACKPOT above, tooltip below
	private static final int[] OG_REEL_COLS = {2, 4, 6};
	private static final int OG_PAY_Y = 18 + OG_PAY_ROW * 18;
	private static final DyeColor[] MARQUEE = {DyeColor.YELLOW, DyeColor.ORANGE, DyeColor.RED, DyeColor.MAGENTA,
			DyeColor.PURPLE, DyeColor.BLUE, DyeColor.LIGHT_BLUE, DyeColor.CYAN, DyeColor.LIME};
	private static final Map<DyeColor, ItemStack> PANES = new HashMap<>();
	private static final ItemStack BARRIER = new ItemStack(Items.BARRIER);
	private static final ItemStack PROFIT_ICON = new ItemStack(Items.GOLD_INGOT);

	private static ItemStack pane(DyeColor c) {
		return PANES.computeIfAbsent(c, k -> new ItemStack(Items.STAINED_GLASS_PANE.pick(k)));
	}

	private static int slotX(int col) {
		return 8 + col * 18;
	}

	private static int slotY(int row) {
		return 18 + row * 18;
	}

	private static boolean isReelCol(int col) {
		return col == 2 || col == 4 || col == 6;
	}

	private void drawOg(GuiGraphicsExtractor g, Font font, float t, float winSince) {
		boolean win = winSince >= 0 && result != Outcome.FAIL;
		boolean fail = winSince >= 0 && result == Outcome.FAIL;

		// glow halo around the chest on a win
		if (win) {
			for (int i = 3; i >= 0; i--) {
				int a = (int) ((0x50 - i * 0x10) * clamp01(winSince * 3f));
				int rgb = result == Outcome.ALLOY ? 0xFFC800 : result == Outcome.PROFIT ? 0x44DD44 : hueRgb(t * 0.5f + i * 0.1f);
				g.fill(-3 - i * 3, -3 - i * 3, OG_W + 3 + i * 3, OG_H + 3 + i * 3, (a << 24) | rgb);
			}
		} else if (tension > 0.05f) {
			int a = (int) (tension * 0x70 * pulse(t, 9f + tension * 6f));
			g.fill(-4, -4, OG_W + 4, OG_H + 4, (a << 24) | 0xFFAA00);
		}

		// the real chest GUI art: top 6 rows + the bottom edge
		g.blit(RenderPipelines.GUI_TEXTURED, CHEST_BG, 0, 0, 0f, 0f, OG_W, OG_ROWS * 18 + 17, 256, 256);
		g.blit(RenderPipelines.GUI_TEXTURED, CHEST_BG, 0, OG_ROWS * 18 + 17, 0f, 215f, OG_W, 7, 256, 256);

		g.text(font, "Nucleus Slots", 8, 6, 0xFF404040, false);
		String right = win ? (result == Outcome.ALLOY ? "§6§lJACKPOT!" : result == Outcome.PROFIT ? "§2§lPROFIT!" : rainbow("JACKPOT!", t))
				: fail ? "§4§lFAILED" : tension > 0.05f ? ((int) (t * 6) % 2 == 0 ? "§c§lONE MORE!" : "§6§lONE MORE!")
				: practice ? "§8Practice" : "";
		if (!right.isEmpty()) g.text(font, right, OG_W - 8 - font.width(right), 6, 0xFFFFFFFF, false);

		// ---- glass panes: marquee lights while rolling, rainbow on a win, red wipe on a fail
		float rollSpeed = 9f + tension * 14f;
		for (int r = 0; r < OG_REEL_ROWS; r++) {
			for (int c = 0; c < 9; c++) {
				if (isReelCol(c)) continue;
				ItemStack st;
				boolean border = c == 0 || c == 8;
				if (win) {
					st = pane(result == Outcome.ALLOY
							? ((int) (t * 8 + r + c) % 2 == 0 ? DyeColor.YELLOW : DyeColor.ORANGE)
							: result == Outcome.PROFIT ? ((int) (t * 8 + r + c) % 2 == 0 ? DyeColor.LIME : DyeColor.GREEN)
							: MARQUEE[Math.floorMod((int) (t * 12) + r + c, MARQUEE.length)]);
				} else if (fail) {
					boolean wiped = winSince > r * 0.08f;
					st = pane(!wiped ? DyeColor.BLACK : winSince < 1.6f ? DyeColor.RED : DyeColor.GRAY);
				} else if (r == OG_PAY_ROW) {
					st = pane(tension > 0.05f ? ((int) (t * 10) % 2 == 0 ? DyeColor.ORANGE : DyeColor.YELLOW) : DyeColor.LIME);
				} else if (border) {
					int phase = (int) Math.floor(t * rollSpeed) + (c == 0 ? r : OG_REEL_ROWS - 1 - r);
					st = t < REEL_START ? pane(DyeColor.PURPLE) : pane(MARQUEE[Math.floorMod(phase, MARQUEE.length)]);
				} else {
					st = pane(DyeColor.BLACK);
				}
				g.item(st, slotX(c), slotY(r));
			}
		}

		// ---- the reels: SkyBlock items scrolling through the chest slots
		int areaTop = slotY(0) - 1, areaBot = slotY(OG_REEL_ROWS - 1) + 17;
		for (int i = 0; i < 3; i++) {
			Reel reel = reels[i];
			int x = slotX(OG_REEL_COLS[i]);
			float pos = reel.position(t);
			float vel = Math.abs(reel.velocity(t));
			boolean stopped = reel.stopped(t) && reel.landed != null;
			if (stopped) g.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT_HL_BACK, x - 4, OG_PAY_Y - 4, 24, 24);

			g.enableScissor(x - 1, areaTop, x + 17, areaBot);
			int base = (int) Math.floor(pos);
			float frac = pos - base;
			float stretch = 1f + Math.min(0.9f, vel / 30f);
			int trailA = (int) (Math.min(1f, vel / SPEED) * 70);
			for (int k = -3; k <= 3; k++) {
				float y = OG_PAY_Y + (k - frac) * 18f;
				Sym sym = reel.symbol(base + k);
				float sc = 1f;
				if (win && base + k == reel.target) sc = 1f + 0.18f * pulse(t, 8f);
				if (reel.creep && i == 2 && base + k == reel.target + 1 && reel.stopped(t)) sc = 1f + 0.12f * pulse(t, 14f);
				if (trailA > 4) g.fill(x + 2, (int) y - 4, x + 14, (int) y + 20, (trailA << 24) | (sym.color & 0xFFFFFF));
				g.pose().pushMatrix();
				g.pose().translate(x + 8f, y + 8f);
				g.pose().scale(sc, sc * stretch);
				g.pose().translate(-8f, -8f);
				g.item(reelIcon(reel, base + k, sym), 0, 0);
				g.pose().popMatrix();
			}
			g.disableScissor();
			// drum depth: the top and bottom slots of each reel fall into shadow
			g.fillGradient(x - 1, areaTop, x + 17, areaTop + 20, 0xB0000000, 0x00000000);
			g.fillGradient(x - 1, areaBot - 20, x + 17, areaBot, 0x00000000, 0xB0000000);
			if (stopped) {
				g.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT_HL_FRONT, x - 4, OG_PAY_Y - 4, 24, 24);
				float land = clamp01((t - reel.stopAt) / 0.25f);
				if (land < 1f) { // landing flash
					int a = (int) ((1f - land) * 0xC0);
					g.fill(x, OG_PAY_Y, x + 16, OG_PAY_Y + 16, (a << 24) | 0xFFFFFF);
				}
			}
		}

		// ---- win: the prize floods the menu, slot by slot from the centre out
		if (win) {
			ItemStack prize = prizeIcon();
			for (int r = 0; r < OG_REEL_ROWS; r++) {
				for (int c = 0; c < 9; c++) {
					if (isReelCol(c) && r == OG_PAY_ROW) continue;
					if (result == Outcome.PROFIT && r != OG_PAY_ROW) continue; // a profit fills the pay line, a jackpot the whole menu
					float d = (float) Math.hypot(c - 4, (r - OG_PAY_ROW) * 1.2f);
					float since = winSince - 0.35f - d * 0.07f;
					if (since <= 0) continue;
					float pop = easeOutBack(clamp01(since / 0.22f), 2.2f);
					float bob = (float) Math.sin(t * 6f - d) * 0.8f;
					int x = slotX(c), y = slotY(r);
					g.fill(x, y, x + 16, y + 16, 0xFF8B8B8B);
					g.pose().pushMatrix();
					g.pose().translate(x + 8f, y + 8f + bob);
					g.pose().scale(pop, pop);
					g.pose().translate(-8f, -8f);
					g.item(prize, 0, 0);
					g.pose().popMatrix();
				}
			}
		}

		// ---- bottom row: your last 9 spins, newest on the right
		String h = NucConfig.get().history == null ? "" : NucConfig.get().history;
		int n = Math.min(9, h.length());
		for (int c = 0; c < 9; c++) {
			int idx = h.length() - 9 + c;
			ItemStack st;
			if (idx < 0 || idx >= h.length()) st = pane(DyeColor.GRAY);
			else {
				char ch = h.charAt(idx);
				st = ch == 'A' ? Sym.ALLOY.icon(0) : ch == 'D' ? Sym.DYE.icon(0) : ch == 'P' ? PROFIT_ICON : BARRIER;
			}
			float sc = 1f;
			if (c == 8 && n > 0 && announced && !practice && winSince >= 0) sc = easeOutBack(clamp01(winSince / 0.3f), 2.5f);
			g.pose().pushMatrix();
			g.pose().translate(slotX(c) + 8f, slotY(5) + 8f);
			g.pose().scale(sc, sc);
			g.pose().translate(-8f, -8f);
			g.item(st, 0, 0);
			g.pose().popMatrix();
		}

		if (fail) {
			int a = (int) (clamp01((winSince - 0.3f) / 0.6f) * 0x60);
			g.fill(7, 17, OG_W - 7, slotY(OG_REEL_ROWS) - 1, a << 24);
			drawStamp(g, font, winSince, OG_W / 2f, OG_PAY_Y + 8);
		}
		if (win) drawJackpotLetters(g, font, OG_W / 2, -14, winSince, t);
		drawOgTooltip(g, font, t, winSince);
	}

	/** The status, written as a SkyBlock item tooltip under the menu. */
	private void drawOgTooltip(GuiGraphicsExtractor g, Font font, float t, float winSince) {
		List<String> lines = new ArrayList<>();
		NucConfig cfg = NucConfig.get();
		if (winSince < 0) {
			if (tension > 0.05f) lines.add((int) (t * 6) % 2 == 0 ? "§c§l!! ONE MORE !!" : "§6§l!! ONE MORE !!");
			else if (t < REEL_START) lines.add("§aInserting run...");
			else lines.add("§eRolling" + ".".repeat((int) (t * 4) % 4));
			StringBuilder sb = new StringBuilder("§7Reels: ");
			for (int i = 0; i < 3; i++) {
				Reel r = reels[i];
				if (r.stopped(t) && r.landed != null) sb.append(colorCode(r.landed)).append(r.landed.label);
				else sb.append("§8???");
				if (i < 2) sb.append(" §8| ");
			}
			lines.add(sb.toString());
			lines.add("");
			lines.add(rngMeter(cfg.dryStreak));
		} else if (result == Outcome.ALLOY) {
			lines.add("§6Divan's Alloy");
			lines.add("§7Dropped from the §5Crystal Nucleus§7.");
			if (!practice && dryBroken > 0) lines.add("§7Dry streak broken: §c" + dryBroken + " §7runs");
			lines.add("");
			lines.add("§6§lLEGENDARY");
		} else if (result == Outcome.DYE) {
			lines.add(rainbow("Dye Drop", t));
			lines.add("§7One in a million. Well, nearly.");
			if (!practice && dryBroken > 0) lines.add("§7Dry streak broken: §c" + dryBroken + " §7runs");
			lines.add("");
			lines.add("§d§lPRAY RNGESUS DROP");
		} else if (result == Outcome.PROFIT) {
			lines.add("§a§lPROFIT! §6+" + (eval == null ? "?" : Prices.coins(eval.profit())) + " coins");
			if (eval != null) {
				lines.add("§7Loot value: §6" + Prices.coins(eval.value()));
				lines.add("§7Run cost: §c-" + Prices.coins(eval.cost()));
				if (eval.topName() != null) lines.add("§7Best drop: §9" + eval.topName());
			}
			lines.add("");
			lines.add(rngMeter(cfg.dryStreak));
		} else {
			lines.add("§c§lGAMBA FAILED");
			if (eval != null && eval.priced()) {
				lines.add("§7Loot §6" + Prices.coins(eval.value()) + " §7- cost §c" + Prices.coins(eval.cost())
						+ " §7= §c" + Prices.coins(eval.profit()));
			} else if (!practice) {
				lines.add("§8(no bazaar prices yet)");
			}
			lines.add((nearMiss ? "§c" : "§7") + failLine);
			lines.add("");
			lines.add(rngMeter(cfg.dryStreak));
		}
		int w = 0;
		for (String l : lines) w = Math.max(w, font.width(l));
		int lh = lines.size() * 10 + 2 - 2;
		int x = (OG_W - w) / 2, y = OG_H + 14;
		float pop = winSince >= 0 ? easeOutBack(clamp01(winSince / 0.25f), 2f) : 1f;
		g.pose().pushMatrix();
		g.pose().translate(OG_W / 2f, y + lh / 2f);
		g.pose().scale(pop, pop);
		g.pose().translate(-OG_W / 2f, -(y + lh / 2f));
		TooltipRenderUtil.extractTooltipBackground(g, x, y, w, lh, null);
		int ly = y;
		for (int i = 0; i < lines.size(); i++) {
			g.text(font, lines.get(i), x, ly, 0xFFFFFFFF, true);
			ly += i == 0 ? 12 : 10;
		}
		g.pose().popMatrix();
	}

	private ItemStack prizeIcon() {
		if (result == Outcome.PROFIT) return profitIcon != null ? profitIcon : PROFIT_ICON;
		return (result == Outcome.ALLOY ? Sym.ALLOY : Sym.DYE).icon(0);
	}

	private static String colorCode(Sym s) {
		return switch (s) {
			case ALLOY -> "§6";
			case DYE -> "§d";
			case MIXTURE, PART -> "§9";
			case GEM -> "§5";
			case MITHRIL -> "§b";
			case JUNK -> "§7";
		};
	}

	/** SkyBlock-style RNG meter: fills the longer you go without a jackpot. */
	static String rngMeter(int dry) {
		float fill = 1f - (float) Math.exp(-dry / 15.0);
		int bars = 20, on = Math.round(fill * bars);
		return "§dRNG Meter §5§m" + " ".repeat(on) + "§f§m" + " ".repeat(bars - on) + "§r §d" + Math.round(fill * 100) + "%";
	}

	// ================================================================ sounds

	private record Cue(float at, SoundEvent sound, float volume, float pitch) {}

	private void cue(float at, Holder<SoundEvent> sound, float volume, float pitch) {
		cues.add(new Cue(at, sound.value(), volume, pitch));
	}

	private void cue(float at, SoundEvent sound, float volume, float pitch) {
		cues.add(new Cue(at, sound, volume, pitch));
	}

	private void runCues(float t) {
		for (int i = cues.size() - 1; i >= 0; i--) {
			Cue c = cues.get(i);
			if (t >= c.at) {
				cues.remove(i);
				if (t - c.at < 0.5f) play(c.sound, c.volume, c.pitch); // drop stale cues after a hitch
			}
		}
	}

	private void reelSounds(float t) {
		int ticks = 0;
		float slowest = SPEED;
		boolean anyMoving = false;
		for (Reel r : reels) {
			ticks += (int) Math.floor(r.position(t));
			if (r.position(t) > 0 && !r.stopped(t)) {
				anyMoving = true;
				slowest = Math.min(slowest, Math.abs(r.velocity(t)));
			}
		}
		if (ticks != lastTickCount && anyMoving) {
			float pitch = 0.8f + 1.0f * (1f - slowest / SPEED);
			play(SoundEvents.NOTE_BLOCK_HAT.value(), 0.28f, pitch);
		}
		lastTickCount = ticks;

		for (Reel r : reels) {
			if (r.stopped(t) && !r.clunked) {
				r.clunked = true;
				play(SoundEvents.NOTE_BLOCK_BASEDRUM.value(), 1f, 0.9f);
				play(SoundEvents.IRON_DOOR_CLOSE, 0.25f, 1.8f);
				if (r == reels[1] && reels[0].landed == reels[1].landed && reels[0].landed.jackpot()) {
					play(SoundEvents.NOTE_BLOCK_BELL.value(), 1f, 1.4f);
					play(SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 1.78f);
				}
			}
		}
		if (reels[2].creep && reels[2].stopped(t) && !creepFallSounded
				&& t - reels[2].stopAt >= CREEP_DELAY + CREEP_UP + CREEP_HOLD) {
			creepFallSounded = true;
			play(SoundEvents.NOTE_BLOCK_BASS.value(), 1f, 0.55f);
		}
	}

	/** Heartbeat that speeds up while the last reel decides your fate. */
	private void suspenseSounds(float t) {
		boolean tense = resolved && !announced && reels[0].stopped(t) && reels[1].stopped(t) && !reels[2].stopped(t)
				&& reels[0].landed == reels[1].landed && reels[0].landed.jackpot();
		if (!tense) {
			heartbeatOn = false;
			return;
		}
		if (!heartbeatOn) {
			heartbeatOn = true;
			nextHeartbeat = t;
		}
		if (t >= nextHeartbeat) {
			float progress = clamp01((t - reels[1].stopAt) / Math.max(0.1f, reels[2].stopAt - reels[1].stopAt));
			play(SoundEvents.WARDEN_HEARTBEAT, 0.9f, 1f + progress * 0.3f);
			nextHeartbeat = t + 0.75f - 0.4f * progress;
		}
	}

	private static float notePitch(int note) {
		return (float) Math.pow(2, (note - 12) / 12.0);
	}

	// ================================================================ particles

	private enum Kind { CONFETTI, COIN, SPARK, SMOKE, DUST }

	private static final class Particle {
		Kind kind;
		float x, y, vx, vy, size, rot, spin, flutter, age, life = 99f;
		int color;
		ItemStack item;
	}

	private static final ItemStack COIN = new ItemStack(Items.GOLD_NUGGET);
	private static final int[] CONFETTI_COLORS = {0xFFFFD700, 0xFFFF55FF, 0xFF55FFFF, 0xFF55FF55, 0xFFFF5555, 0xFFFFFFFF, 0xFFAA55FF};

	private ItemStack coinFor() {
		if (result == Outcome.DYE) {
			ItemStack[] dyes = {new ItemStack(Items.DYE.magenta()), new ItemStack(Items.DYE.lightBlue()),
					new ItemStack(Items.DYE.lime()), new ItemStack(Items.DYE.yellow()), new ItemStack(Items.DYE.pink())};
			return dyes[rng.nextInt(dyes.length)];
		}
		if (result == Outcome.ALLOY && rng.nextInt(3) == 0) return SkyItems.DIVAN_ALLOY.get();
		if (result == Outcome.PROFIT && profitIcon != null && rng.nextInt(4) == 0) return profitIcon;
		return rng.nextInt(4) == 0 ? new ItemStack(Items.GOLD_INGOT) : COIN;
	}

	/** Effects that keep spawning for a while: coin fountain, fireworks, smoke. */
	private void spawnOngoing(float t, float cx, float cy, float s, int sw, int sh) {
		float dt = Math.max(0f, t - lastT);
		float trayY = cy + machineTrayOff * s;
		if (t < fountainUntil) {
			// Two coin cannons on the sides of the cabinet, shooting outward so the result stays readable
			int n = Math.round(dt * 34f + rng.nextFloat() * 0.6f);
			for (int i = 0; i < n; i++) {
				Particle p = new Particle();
				p.kind = Kind.COIN;
				p.item = coinFor();
				int side = rng.nextBoolean() ? 1 : -1;
				p.x = cx + side * (machineW / 2f + 6f) * s;
				p.y = trayY - rng.nextFloat() * 40f * s;
				p.vx = side * (60f + rng.nextFloat() * 170f);
				p.vy = -200f - rng.nextFloat() * 200f;
				p.rot = rng.nextFloat() * 6.28f;
				p.spin = (rng.nextFloat() - 0.5f) * 12f;
				particles.add(p);
			}
		}
		if (fountainUntil > 0 && result != Outcome.PROFIT && t < fountainUntil + 0.6f && t >= nextFirework) {
			nextFirework = t + 0.35f + rng.nextFloat() * 0.35f;
			firework(rng.nextFloat() * sw, 20 + rng.nextFloat() * sh * 0.45f);
		}
		if (t < smokeUntil && rng.nextFloat() < dt * 18f) {
			Particle p = new Particle();
			p.kind = Kind.SMOKE;
			p.x = cx + (rng.nextFloat() - 0.5f) * machineW * s * 0.8f;
			p.y = cy - (machineH / 2f + 4f) * s;
			p.vx = (rng.nextFloat() - 0.5f) * 14f;
			p.vy = -18f - rng.nextFloat() * 18f;
			p.size = 3f + rng.nextFloat() * 3f;
			p.life = 1.6f + rng.nextFloat() * 0.8f;
			int gr = 0x40 + rng.nextInt(0x30);
			p.color = (gr << 16) | (gr << 8) | gr;
			particles.add(p);
		}
	}

	private void firework(float x, float y) {
		int[] palette = result == Outcome.ALLOY ? new int[]{0xFFFFD700, 0xFFFFAA00, 0xFFFFF4B0, 0xFFFFFFFF}
				: new int[]{0xFF000000 | hueRgb(rng.nextFloat()), 0xFF000000 | hueRgb(rng.nextFloat()), 0xFFFFFFFF};
		int base = palette[rng.nextInt(palette.length)];
		int n = 36 + rng.nextInt(16);
		for (int i = 0; i < n; i++) {
			Particle p = new Particle();
			p.kind = Kind.SPARK;
			p.x = x;
			p.y = y;
			double ang = i * Math.PI * 2 / n + rng.nextFloat() * 0.2f;
			float sp = 70f + rng.nextFloat() * 60f;
			p.vx = (float) Math.cos(ang) * sp;
			p.vy = (float) Math.sin(ang) * sp;
			p.color = rng.nextInt(4) == 0 ? 0xFFFFFFFF : base;
			p.size = 2f;
			p.life = 0.9f + rng.nextFloat() * 0.5f;
			particles.add(p);
		}
		play(rng.nextBoolean() ? SoundEvents.FIREWORK_ROCKET_BLAST : SoundEvents.FIREWORK_ROCKET_TWINKLE, 0.6f, 0.9f + rng.nextFloat() * 0.3f);
	}

	private void confettiRain(int count) {
		Minecraft mc = Minecraft.getInstance();
		float w = mc.getWindow().getGuiScaledWidth();
		for (int i = 0; i < count; i++) {
			Particle p = new Particle();
			p.kind = Kind.CONFETTI;
			boolean burst = i < count / 2;
			if (burst) { // cannon blast from behind the sign, mostly upward and outward
				float side = rng.nextBoolean() ? 1f : -1f;
				p.x = (machineCx > 0 ? machineCx : w / 2f) + side * (machineW / 2f) * machineScale;
				p.y = machineCy - (machineH / 2f) * machineScale;
				float sp = 80f + rng.nextFloat() * 240f;
				p.vx = side * sp * (0.4f + rng.nextFloat() * 0.6f);
				p.vy = -sp;
			} else { // rain from the top of the screen
				p.x = rng.nextFloat() * w;
				p.y = -10f - rng.nextFloat() * 120f;
				p.vx = (rng.nextFloat() - 0.5f) * 30f;
				p.vy = 20f + rng.nextFloat() * 40f;
			}
			p.color = result == Outcome.DYE ? 0xFF000000 | hueRgb(rng.nextFloat()) : CONFETTI_COLORS[rng.nextInt(CONFETTI_COLORS.length)];
			p.size = 1.5f + rng.nextFloat() * 2f;
			p.rot = rng.nextFloat() * 6.28f;
			p.spin = (rng.nextFloat() - 0.5f) * 14f;
			p.flutter = rng.nextFloat() * 6.28f;
			particles.add(p);
		}
	}

	private void stampDust() {
		Minecraft mc = Minecraft.getInstance();
		float w = mc.getWindow().getGuiScaledWidth();
		float x = machineCx > 0 ? machineCx : w / 2f;
		float y = machineCy + machinePayOff * machineScale;
		for (int i = 0; i < 26; i++) {
			Particle p = new Particle();
			p.kind = Kind.DUST;
			p.x = x + (rng.nextFloat() - 0.5f) * 90f * machineScale;
			p.y = y + (rng.nextFloat() - 0.5f) * 20f;
			p.vx = (rng.nextBoolean() ? 1 : -1) * (40f + rng.nextFloat() * 90f);
			p.vy = -10f - rng.nextFloat() * 40f;
			p.size = 1.5f + rng.nextFloat() * 2f;
			p.life = 0.6f + rng.nextFloat() * 0.5f;
			p.color = 0x8A6A5A;
			particles.add(p);
		}
	}

	private void renderParticles(GuiGraphicsExtractor g, float dt) {
		if (particles.isEmpty()) return;
		float h = g.guiHeight();
		particles.removeIf(p -> p.y > h + 24 || p.age > p.life);
		if (particles.size() > 900) particles.subList(0, particles.size() - 900).clear();
		for (Particle p : particles) {
			p.age += dt;
			float lifeLeft = 1f - p.age / p.life;
			switch (p.kind) {
				case CONFETTI -> {
					p.vy += 320f * dt;
					float drag = (float) Math.exp(-2.2f * dt);
					p.vx *= drag;
					p.vy *= drag;
					p.x += (p.vx + (float) Math.sin(p.age * 6f + p.flutter) * 18f) * dt;
					p.y += p.vy * dt;
				}
				case COIN -> {
					p.vy += 560f * dt;
					p.x += p.vx * dt;
					p.y += p.vy * dt;
				}
				case SPARK -> {
					p.vy += 60f * dt;
					float drag = (float) Math.exp(-2.5f * dt);
					p.vx *= drag;
					p.vy *= drag;
					p.x += p.vx * dt;
					p.y += p.vy * dt;
				}
				case SMOKE -> {
					p.x += p.vx * dt;
					p.y += p.vy * dt;
					p.size += 6f * dt;
				}
				case DUST -> {
					float drag = (float) Math.exp(-4f * dt);
					p.vx *= drag;
					p.vy = p.vy * drag + 40f * dt;
					p.x += p.vx * dt;
					p.y += p.vy * dt;
				}
			}
			p.rot += p.spin * dt;

			g.pose().pushMatrix();
			g.pose().translate(p.x, p.y);
			switch (p.kind) {
				case COIN -> {
					g.pose().rotate(p.rot);
					g.pose().translate(-8f, -8f);
					g.item(p.item, 0, 0);
				}
				case CONFETTI -> {
					g.pose().rotate(p.rot);
					float flip = Math.abs((float) Math.cos(p.age * 7f + p.flutter));
					g.pose().scale(Math.max(0.15f, flip), 1f);
					int sz = Math.max(1, Math.round(p.size));
					g.fill(-sz, -sz / 2 - 1, sz, sz / 2 + 1, p.color);
				}
				case SPARK -> {
					float sz = p.size * Math.max(0.2f, lifeLeft);
					g.pose().scale(sz, sz);
					int a = (int) (clamp01(lifeLeft * 1.5f) * 255);
					g.fill(-1, -1, 1, 1, (a << 24) | (p.color & 0xFFFFFF));
				}
				case SMOKE, DUST -> {
					g.pose().scale(p.size, p.size);
					int a = (int) (clamp01(lifeLeft) * (p.kind == Kind.SMOKE ? 150 : 200));
					g.fill(-1, -1, 1, 1, (a << 24) | (p.color & 0xFFFFFF));
				}
			}
			g.pose().popMatrix();
		}
	}

	// ================================================================ reel

	private final class Reel {
		final int index;
		final Map<Integer, Sym> strip = new HashMap<>();
		int seed;
		boolean planned, clunked, creep;
		float startAt, planAt, stopAt, planPos, planVel;
		int target;
		Sym landed;

		Reel(int index) {
			this.index = index;
		}

		void reset(int seed) {
			this.seed = seed;
			strip.clear();
			planned = clunked = creep = false;
			landed = null;
			startAt = REEL_START + index * REEL_STAGGER;
		}

		int variant(int i) {
			int h = (i * 0x27D4EB2F) ^ (seed * 0x165667B1);
			return (h ^ (h >>> 13)) & 0xFFFF;
		}

		Sym symbol(int i) {
			Sym s = strip.get(i);
			if (s != null) return s;
			int h = (i * 0x9E3779B1) ^ (seed * 0x85EBCA6B);
			h ^= h >>> 15;
			h *= 0x2C1B3C6D;
			h ^= h >>> 12;
			int r = Math.floorMod(h, 28);
			if (r == 0) return Sym.ALLOY;   // jackpots flash past while spinning
			if (r == 1) return Sym.DYE;
			return FILLERS[Math.floorMod(h >>> 8, FILLERS.length)];
		}

		/** Wind back while the lever is pulled, then smooth acceleration to full speed. */
		float freePos(float t) {
			float s = t - startAt;
			if (s <= 0) {
				float w = clamp01((t - LEVER_AT) / (startAt - LEVER_AT));
				return t < LEVER_AT ? 0f : -0.3f * (float) Math.sin(w * Math.PI);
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
			planAt = now;
			planPos = pos;
			planVel = Math.max(1f, vel);
			// Cubic ease-out from velocity v covers v*d/3 symbols in d seconds; round to a whole symbol
			// (at least 4 ahead so it is placed off-screen) and solve d back so velocity stays continuous.
			float wantDist = planVel * (wantStop - now) / 3f;
			target = Math.max((int) Math.ceil(planPos + wantDist), (int) Math.floor(planPos) + 4);
			stopAt = now + 3f * (target - planPos) / planVel;
			strip.put(target, sym);
			landed = sym;
			planned = true;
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
			return (target - planPos) * 3f * (1 - u) * (1 - u) / (stopAt - planAt);
		}

		private float settle(float s) {
			float kick = (float) (Math.sin(s * 38f) * Math.exp(-11f * s) * 0.1f);
			if (!creep) return kick;
			float c = s - CREEP_DELAY;
			if (c <= 0) return kick;
			float amt;
			if (c < CREEP_UP) amt = 0.42f * easeInOutSine(c / CREEP_UP);
			else if (c < CREEP_UP + CREEP_HOLD) amt = 0.42f + 0.02f * (float) Math.sin((c - CREEP_UP) * 60f); // trembling...
			else amt = 0.42f * (1f - easeOutBounce(clamp01((c - CREEP_UP - CREEP_HOLD) / CREEP_DROP)));
			return kick + amt;
		}

		float impact(float t) {
			if (!planned || t < stopAt) return 0f;
			float s = t - stopAt;
			return (float) (Math.sin(s * 30f) * Math.exp(-14f * s));
		}

		boolean stopped(float t) {
			return planned && t >= stopAt;
		}
	}

	// ================================================================ easing & colour

	private static float approach(float cur, float target, float dt, float rate) {
		return target + (cur - target) * (float) Math.exp(-rate * dt);
	}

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
		float c3 = c1 + 1, x = u - 1;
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

	/** Hue (0..1, wraps) at 75% saturation as 0xRRGGBB. */
	static int hueRgb(float h) {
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

	private static void play(SoundEvent sound, float volume, float pitch) {
		if (!NucConfig.get().sounds) return;
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, volume));
	}
}
