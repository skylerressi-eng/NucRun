package com.nucrun;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.joml.Matrix3x2fStack;
import java.lang.reflect.Field;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Crash guard. Every way Minecraft calls into NucRun (chat, ticks, HUD drawing, screens) goes through here,
 * so a bug in the mod is logged and skipped instead of taking the whole game down.
 */
final class Safe {
	private Safe() {
	}

	private static final long REPORT_EVERY_MS = 60_000;
	private static final int MAX_ERRORS = 20;          // a part that keeps failing gets switched off for the session
	private static final Map<String, Long> lastReport = new HashMap<>();
	private static final Map<String, Integer> errors = new HashMap<>();

	static void run(String where, Runnable r) {
		if (disabled(where)) return;
		try {
			r.run();
		} catch (VirtualMachineError e) {
			throw e; // out of memory etc. is not ours to swallow
		} catch (Throwable t) {
			report(where, t);
		}
	}

	/** Draw something; if it throws halfway, undo its unfinished pose pushes and scissors so the frame stays valid. */
	static void render(String where, GuiGraphicsExtractor g, Consumer<GuiGraphicsExtractor> body) {
		if (disabled(where)) return;
		int pose = poseDepth(g.pose());
		int scissor = scissorDepth(g);
		try {
			body.accept(g);
		} catch (VirtualMachineError e) {
			throw e;
		} catch (Throwable t) {
			try {
				while (pose >= 0 && poseDepth(g.pose()) > pose) g.pose().popMatrix();
				while (scissor >= 0 && scissorDepth(g) > scissor) g.disableScissor();
			} catch (Throwable ignored) {
			}
			report(where, t);
		}
	}

	private static boolean disabled(String where) {
		return errors.getOrDefault(where, 0) >= MAX_ERRORS;
	}

	static void report(String where, Throwable t) {
		int n = errors.merge(where, 1, Integer::sum);
		long now = System.currentTimeMillis();
		Long last = lastReport.get(where);
		if (last != null && now - last < REPORT_EVERY_MS && n < MAX_ERRORS) return;
		lastReport.put(where, now);
		NucRunClient.LOGGER.error("NucRun hit an error in {} (#{}) - the game kept running", where, n, t);
		try {
			String msg = n >= MAX_ERRORS
					? "§c[NucRun] " + where + " kept failing, so it's switched off until you restart. Please send logs/latest.log."
					: "§c[NucRun] Something went wrong in " + where + " (" + t.getClass().getSimpleName()
					+ "). Your game is fine. If it keeps happening, send logs/latest.log.";
			NucRunClient.chat(msg);
		} catch (Throwable ignored) {
		}
	}

	// ---- reading the private stack depths (field names are stable: Minecraft 26 is unobfuscated)

	private static Field poseField, scissorField, scissorDeque;
	private static boolean reflectionFailed;

	private static int poseDepth(Matrix3x2fStack stack) {
		try {
			if (poseField == null) {
				poseField = Matrix3x2fStack.class.getDeclaredField("curr");
				poseField.setAccessible(true);
			}
			return poseField.getInt(stack);
		} catch (Throwable e) {
			return -1;
		}
	}

	private static int scissorDepth(GuiGraphicsExtractor g) {
		if (reflectionFailed) return -1;
		try {
			if (scissorField == null) {
				scissorField = GuiGraphicsExtractor.class.getDeclaredField("scissorStack");
				scissorField.setAccessible(true);
				scissorDeque = scissorField.getType().getDeclaredField("stack");
				scissorDeque.setAccessible(true);
			}
			return ((Deque<?>) scissorDeque.get(scissorField.get(g))).size();
		} catch (Throwable e) {
			reflectionFailed = true;
			return -1;
		}
	}
}
