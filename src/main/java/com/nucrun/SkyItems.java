package com.nucrun;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Real SkyBlock item textures. Hypixel's resource pack ships every SkyBlock item as its own item model
 * (e.g. hypixel_skyblock:item/uncategorized/divans_alloy). When that pack is loaded we render the real
 * texture; when it isn't, we fall back to a vanilla look-alike so the machine never shows a purple cube.
 */
final class SkyItems {
	private SkyItems() {
	}

	private static final Identifier PROBE_MISSING = Identifier.fromNamespaceAndPath("nucrun", "definitely_missing_model");
	private static final long RECHECK_MS = 2000;

	/** One SkyBlock item: real model when available, vanilla fallback otherwise. */
	static final class Icon {
		private final Identifier model;
		private final ItemStack fallback;
		private final ItemStack real;
		private boolean available;
		private long checkedAt = Long.MIN_VALUE;

		Icon(String path, Item fallback, boolean glint) {
			this.model = path == null ? null : Identifier.fromNamespaceAndPath("hypixel_skyblock", "item/" + path);
			this.fallback = new ItemStack(fallback);
			this.real = new ItemStack(Items.PAPER);
			if (model != null) real.set(DataComponents.ITEM_MODEL, model);
			if (glint) {
				real.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
				this.fallback.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
			}
		}

		ItemStack get() {
			if (model == null) return fallback;
			long now = System.currentTimeMillis();
			if (now - checkedAt > RECHECK_MS) { // packs load after joining, so keep re-checking cheaply
				checkedAt = now;
				available = exists(model);
			}
			return available ? real : fallback;
		}

		boolean real() {
			get();
			return available;
		}
	}

	static boolean exists(Identifier id) {
		try {
			ModelManager mm = Minecraft.getInstance().getModelManager();
			return mm.getItemModel(id) != mm.getItemModel(PROBE_MISSING);
		} catch (RuntimeException e) {
			return false;
		}
	}

	static final Icon DIVAN_ALLOY = new Icon("uncategorized/divans_alloy", Items.HEART_OF_THE_SEA, true);
	static final Icon GEMSTONE_MIXTURE = new Icon("uncategorized/gemstone_mixture", Items.AMETHYST_SHARD, true);
	static final Icon MITHRIL = new Icon("uncategorized/mithril", Items.PRISMARINE_CRYSTALS, false);
	static final Icon JUNGLE_KEY = new Icon("uncategorized/jungle_key", Items.TRIPWIRE_HOOK, true);
	static final Icon SLUDGE_JUICE = new Icon("uncategorized/sludge_juice", Items.HONEY_BOTTLE, false);
	static final Icon TREASURITE = new Icon("uncategorized/treasurite", Items.RAW_GOLD, false);
	static final Icon PRECURSOR_APPARATUS = new Icon("uncategorized/precursor_apparatus", Items.DROPPER, false);
	// SkyBlock dyes aren't in Hypixel's item list, so the dye stays vanilla
	static final Icon DYE = new Icon(null, Items.DYE.magenta(), true);

	static final Icon[] GEMS = {
			gem("jade", Items.EMERALD), gem("amber", Items.RAW_GOLD), gem("amethyst", Items.AMETHYST_SHARD),
			gem("sapphire", Items.LAPIS_LAZULI), gem("topaz", Items.GOLD_NUGGET), gem("ruby", Items.REDSTONE)
	};
	static final Icon[] PARTS = {
			part("control_switch", Items.LEVER), part("electron_transmitter", Items.REPEATER),
			part("ftx_3070", Items.COMPARATOR), part("robotron_reflector", Items.DAYLIGHT_DETECTOR),
			part("superlite_motor", Items.PISTON), part("synthetic_heart", Items.REDSTONE_BLOCK)
	};
	static final Icon[] JUNK = {SLUDGE_JUICE, TREASURITE, JUNGLE_KEY};

	static final Icon[] CRYSTALS = {
			new Icon("uncategorized/amber_crystal", Items.STAINED_GLASS.orange(), false),
			new Icon("uncategorized/amethyst_crystal", Items.STAINED_GLASS.purple(), false),
			new Icon("uncategorized/jade_crystal", Items.STAINED_GLASS.lime(), false),
			new Icon("uncategorized/sapphire_crystal", Items.STAINED_GLASS.lightBlue(), false),
			new Icon("uncategorized/topaz_crystal", Items.STAINED_GLASS.yellow(), false)
	};

	private static Icon gem(String name, Item fallback) {
		return new Icon("collections/gemstone/" + name + "/flawless_" + name + "_gem", fallback, false);
	}

	private static Icon part(String id, Item fallback) {
		return new Icon("uncategorized/" + id, fallback, false);
	}

	/** True once Hypixel's pack is providing the real textures. */
	static boolean packLoaded() {
		return DIVAN_ALLOY.real();
	}
}
