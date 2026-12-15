package com.nucrun;

import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Consumer;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

public class NucRunClient implements ClientModInitializer {
	public static final String MOD_ID = "nucrun";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitializeClient() {
		NucConfig.load();

		// Everything Minecraft calls goes through Safe: a NucRun bug gets logged and skipped, never crashes the game
		ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
			if (!overlay) Safe.run("chat reader", () -> RunTracker.INSTANCE.onChat(message));
		});

		ClientTickEvents.END_CLIENT_TICK.register(mc -> Safe.run("run tracker", () -> RunTracker.INSTANCE.tick(mc)));
		ClientTickEvents.END_CLIENT_TICK.register(mc -> Safe.run("dashboard", () -> NucRunScreen.tick(mc)));

		HudElementRegistry.attachElementAfter(VanillaHudElements.CHAT, Identifier.fromNamespaceAndPath(MOD_ID, "tracker"),
				(g, delta) -> Safe.render("HUD", g, TrackerHud::render));
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "slots"),
				(g, delta) -> Safe.render("slot machine", g, SlotMachine.INSTANCE::render));

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, ctx) -> dispatcher.register(literal("nucrun")
				.executes(c -> {
					NucRunScreen.openNextTick();
					return 1;
				})
				.then(literal("help").executes(c -> help(c.getSource())))
				.then(literal("start").executes(c -> {
					RunTracker.INSTANCE.startTimer();
					return ok(c.getSource(), "Timer started.");
				}))
				.then(literal("stop").executes(c -> {
					RunTracker.INSTANCE.stopTimer();
					return ok(c.getSource(), "Timer stopped.");
				}))
				.then(literal("reset").executes(c -> {
					RunTracker.INSTANCE.stopTimer();
					RunTracker.INSTANCE.resetCrystals();
					return ok(c.getSource(), "Crystals and timer reset.");
				}))
				.then(literal("complete").executes(c -> {
					if (!RunTracker.INSTANCE.completeRun()) {
						c.getSource().sendError(Component.literal("[NucRun] A run was already counted in the last 10 seconds."));
						return 0;
					}
					return 1;
				}))
				.then(literal("spin")
						.executes(c -> spin(SlotMachine.Outcome.FAIL))
						.then(literal("alloy").executes(c -> spin(SlotMachine.Outcome.ALLOY)))
						.then(literal("dye").executes(c -> spin(SlotMachine.Outcome.DYE)))
						.then(literal("profit").executes(c -> {
							SlotMachine.INSTANCE.practiceProfit();
							return 1;
						}))
						.then(literal("fail").executes(c -> spin(SlotMachine.Outcome.FAIL))))
				.then(literal("cost")
						.executes(c -> showCost(c.getSource()))
						.then(literal("parts").executes(c -> setCost(c.getSource(), "parts")))
						.then(literal("apparatus").executes(c -> setCost(c.getSource(), "apparatus")))
						.then(literal("key").executes(c -> setCost(c.getSource(), "key")))
						.then(literal("none").executes(c -> setCost(c.getSource(), "none")))
						.then(argument("coins", com.mojang.brigadier.arguments.LongArgumentType.longArg(1)).executes(c -> {
							NucConfig cfg = NucConfig.get();
							cfg.fixedCost = com.mojang.brigadier.arguments.LongArgumentType.getLong(c, "coins");
							cfg.save();
							return showCost(c.getSource());
						})))
				.then(toggle("hud", "Tracker HUD", v -> NucConfig.get().hudEnabled = v, () -> NucConfig.get().hudEnabled))
				.then(toggle("anywhere", "Show HUD outside Crystal Hollows", v -> NucConfig.get().onlyInCrystalHollows = !v, () -> !NucConfig.get().onlyInCrystalHollows))
				.then(toggle("slots", "Slot machine", v -> NucConfig.get().slotMachineEnabled = v, () -> NucConfig.get().slotMachineEnabled))
				.then(toggle("sounds", "Sounds", v -> NucConfig.get().sounds = v, () -> NucConfig.get().sounds))
				.then(literal("pos")
						.then(argument("x", IntegerArgumentType.integer(0))
								.then(argument("y", IntegerArgumentType.integer(0)).executes(c -> {
									NucConfig cfg = NucConfig.get();
									cfg.hudX = IntegerArgumentType.getInteger(c, "x");
									cfg.hudY = IntegerArgumentType.getInteger(c, "y");
									cfg.save();
									return ok(c.getSource(), "HUD moved to " + cfg.hudX + ", " + cfg.hudY);
								}))))
				.then(literal("scale")
						.then(argument("scale", FloatArgumentType.floatArg(0.5f, 3f)).executes(c -> {
							NucConfig cfg = NucConfig.get();
							cfg.hudScale = FloatArgumentType.getFloat(c, "scale");
							cfg.save();
							return ok(c.getSource(), "HUD scale set to " + cfg.hudScale);
						})))
				.then(literal("skip").executes(c -> {
					SlotMachine.INSTANCE.skip();
					return 1;
				}))
				.then(literal("slotscale")
						.then(argument("scale", FloatArgumentType.floatArg(0.5f, 2.5f)).executes(c -> {
							NucConfig cfg = NucConfig.get();
							cfg.slotScale = FloatArgumentType.getFloat(c, "scale");
							cfg.save();
							return ok(c.getSource(), "Slot machine scale set to " + cfg.slotScale);
						})))
				.then(literal("style")
						.executes(c -> {
							NucConfig cfg = NucConfig.get();
							cfg.slotStyle = cfg.ogStyle() ? "casino" : "og";
							cfg.save();
							return ok(c.getSource(), "Slot style: " + (cfg.ogStyle() ? "OG SkyBlock menu" : "Casino cabinet"));
						})
						.then(literal("og").executes(c -> setStyle(c.getSource(), "og")))
						.then(literal("casino").executes(c -> setStyle(c.getSource(), "casino"))))
				.then(literal("stats").executes(c -> stats(c.getSource())))
				.then(literal("resetstats").executes(c -> {
					NucConfig old = NucConfig.get();
					old.totalRuns = 0;
					old.bestTimeMs = 0;
					old.totalTimeMs = 0;
					old.timedRuns = 0;
					old.spins = 0;
					old.alloys = 0;
					old.dyes = 0;
					old.dryStreak = 0;
					old.bestDryStreak = 0;
					old.history = "";
					old.profits = 0;
					old.totalProfit = 0;
					old.runs.clear();
					old.save();
					RunTracker.INSTANCE.resetSession();
					return ok(c.getSource(), "Lifetime stats wiped.");
				}))));

		LOGGER.info("NucRun loaded - good luck with the alloy.");
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> toggle(String name, String label,
			Consumer<Boolean> set, java.util.function.BooleanSupplier get) {
		return literal(name).executes(c -> {
			set.accept(!get.getAsBoolean());
			NucConfig.get().save();
			return ok(c.getSource(), label + ": " + (get.getAsBoolean() ? "§aON" : "§cOFF"));
		});
	}

	private static int setCost(FabricClientCommandSource src, String mode) {
		NucConfig cfg = NucConfig.get();
		cfg.costMode = mode;
		cfg.fixedCost = 0;
		cfg.save();
		return showCost(src);
	}

	private static int showCost(FabricClientCommandSource src) {
		NucConfig cfg = NucConfig.get();
		String what = cfg.fixedCost > 0 ? "fixed" : switch (cfg.costMode == null ? "parts" : cfg.costMode) {
			case "apparatus" -> "Jungle Key + Precursor Apparatus";
			case "key" -> "Jungle Key only";
			case "none" -> "free";
			default -> "Jungle Key + 6 robot parts";
		};
		String price = Prices.INSTANCE.ready() ? "§6" + Prices.coins(Prices.INSTANCE.runCost()) : "§8(prices still loading)";
		return ok(src, "Run cost: §f" + what + " §7= " + price + " §7(a run under this says FAILED)");
	}

	private static int spin(SlotMachine.Outcome outcome) {
		SlotMachine.INSTANCE.practiceSpin(outcome);
		return 1;
	}

	private static int ok(FabricClientCommandSource src, String msg) {
		src.sendFeedback(Component.literal("§d[NucRun] §7" + msg));
		return 1;
	}

	private static int help(FabricClientCommandSource src) {
		String[] lines = {
				"§d§lNucRun commands",
				"§f/nucrun §7- open the dashboard (stats, chart, settings, move HUD)",
				"§f/nucrun start|stop|reset §7- manual timer / crystal control",
				"§f/nucrun complete §7- count a run by hand (also spins)",
				"§f/nucrun spin [alloy|dye|profit|fail] §7- test the slot machine (doesn't count in stats)",
				"§f/nucrun hud|anywhere|slots|sounds §7- toggles",
				"§f/nucrun pos <x> <y> §7- move the HUD",
				"§f/nucrun scale <0.5-3> §7- resize the HUD",
				"§f/nucrun slotscale <0.5-2.5> §7- resize the slot machine",
				"§f/nucrun style [og|casino] §7- OG SkyBlock menu or casino cabinet",
				"§f/nucrun cost [parts|apparatus|key|none|<coins>] §7- what a run costs (FAILED = under this)",
				"§f/nucrun skip §7- hide the current spin (still counts)",
				"§f/nucrun stats|resetstats"
		};
		for (String l : lines) src.sendFeedback(Component.literal(l));
		return 1;
	}

	private static int stats(FabricClientCommandSource src) {
		NucConfig cfg = NucConfig.get();
		String avg = cfg.timedRuns > 0 ? RunTracker.formatTime(cfg.totalTimeMs / cfg.timedRuns) : "-";
		String best = cfg.bestTimeMs > 0 ? RunTracker.formatTime(cfg.bestTimeMs) : "-";
		src.sendFeedback(Component.literal("§d§lNucRun stats"));
		src.sendFeedback(Component.literal("§7Runs: §f" + cfg.totalRuns + " §7(session " + RunTracker.INSTANCE.sessionRuns() + ")"));
		src.sendFeedback(Component.literal("§7Best: §a" + best + " §7Average: §e" + avg));
		src.sendFeedback(Component.literal("§7Spins: §f" + cfg.spins + " §7Alloys: §6" + cfg.alloys + " §7Dyes: §d" + cfg.dyes));
		src.sendFeedback(Component.literal("§7Dry streak: §c" + cfg.dryStreak + " §7(worst " + cfg.bestDryStreak + ")"));
		src.sendFeedback(Component.literal("§7Profit runs: §a" + cfg.profits + " §7Total profit: "
				+ (cfg.totalProfit >= 0 ? "§6+" : "§c") + Prices.coins(cfg.totalProfit)));
		return 1;
	}

	/** Print a client-side message in chat. */
	private static int setStyle(FabricClientCommandSource src, String style) {
		NucConfig cfg = NucConfig.get();
		cfg.slotStyle = style;
		cfg.save();
		return ok(src, "Slot style: " + (cfg.ogStyle() ? "OG SkyBlock menu" : "Casino cabinet"));
	}

	public static void chat(String msg) {
		Minecraft.getInstance().gui.hud.getChat().addClientSystemMessage(Component.literal(msg));
	}
}
