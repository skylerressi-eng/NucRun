package com.nucrun;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.Multimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * Real SkyBlock item art, best source first:
 * 1. Hypixel's resource pack model (e.g. hypixel_skyblock:item/uncategorized/divans_alloy) when the pack is loaded;
 * 2. otherwise the item's real SkyBlock player-head texture, loaded from Mojang's skin server
 *    (the same textures.minecraft.net skins SkyBlock used for these items);
 * 3. a vanilla item only if neither exists.
 */
final class SkyItems {
	private SkyItems() {
	}

	private static final Identifier PROBE_MISSING = Identifier.fromNamespaceAndPath("nucrun", "definitely_missing_model");
	private static final long RECHECK_MS = 2000;

	/** One SkyBlock item. */
	static final class Icon {
		private final Identifier model;
		private final ItemStack base;  // real head texture, or the vanilla item SkyBlock itself uses
		private final ItemStack real;  // Hypixel pack model
		private boolean available;
		private long checkedAt = Long.MIN_VALUE;

		Icon(String path, String skin, Item vanilla, boolean glint) {
			this.model = path == null ? null : Identifier.fromNamespaceAndPath("hypixel_skyblock", "item/" + path);
			this.base = skin != null ? head(skin) : new ItemStack(vanilla);
			this.real = new ItemStack(Items.PAPER);
			if (model != null) real.set(DataComponents.ITEM_MODEL, model);
			if (glint) {
				real.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
				base.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
			}
		}

		ItemStack get() {
			if (model == null) return base;
			long now = System.currentTimeMillis();
			if (now - checkedAt > RECHECK_MS) { // packs load after joining, so keep re-checking cheaply
				checkedAt = now;
				available = exists(model);
			}
			return available ? real : base;
		}

		boolean real() {
			get();
			return available;
		}
	}

	/** A player head wearing a textures.minecraft.net skin, exactly how SkyBlock builds its custom items. */
	static ItemStack head(String textureHash) {
		String json = "{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/" + textureHash + "\"}}}";
		String value = Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
		Multimap<String, Property> props = LinkedHashMultimap.create();
		props.put("textures", new Property("textures", value));
		UUID id = UUID.nameUUIDFromBytes(textureHash.getBytes(StandardCharsets.UTF_8));
		ItemStack st = new ItemStack(Items.PLAYER_HEAD);
		st.set(DataComponents.PROFILE, ResolvableProfile.createResolved(new GameProfile(id, "NucRun", new PropertyMap(props))));
		return st;
	}

	static boolean exists(Identifier id) {
		try {
			ModelManager mm = Minecraft.getInstance().getModelManager();
			return mm.getItemModel(id) != mm.getItemModel(PROBE_MISSING);
		} catch (RuntimeException e) {
			return false;
		}
	}

	// texture hashes are the items' original SkyBlock head skins (from the NotEnoughUpdates item repo)
	static final Icon DIVAN_ALLOY = new Icon("uncategorized/divans_alloy",
			"a865f344bf7c0fe170e84bc0a222bcb8ee741862531f4a3adf6bc93002387722", Items.HEART_OF_THE_SEA, true);
	static final Icon GEMSTONE_MIXTURE = new Icon("uncategorized/gemstone_mixture",
			"34d42f9c461cee1997b67bf3610c6411bf852b9e5db607bbf626527cfb42912c", Items.AMETHYST_SHARD, true);
	// Mithril and the Jungle Key really are vanilla items in SkyBlock
	static final Icon MITHRIL = new Icon("uncategorized/mithril", null, Items.PRISMARINE_CRYSTALS, false);
	static final Icon JUNGLE_KEY = new Icon("uncategorized/jungle_key", null, Items.TRIPWIRE_HOOK, true);
	static final Icon SLUDGE_JUICE = new Icon("uncategorized/sludge_juice",
			"e01ce68842074dde053185b218e34ee3259cb36ac471d80998f9cb01f32e51c7", Items.HONEY_BOTTLE, false);
	static final Icon TREASURITE = new Icon("uncategorized/treasurite",
			"be261c6b852dd38e0d51349b1b8132887cd1b69da04d8daf0121af79ad8dd92", Items.RAW_GOLD, false);
	// SkyBlock dyes aren't in Hypixel's item list, so the dye stays vanilla
	static final Icon DYE = new Icon(null, null, Items.DYE.magenta(), true);

	static final Icon[] GEMS = {
			gem("jade", "f89f75e0b00378a583dbba728dcdc6e9346f31dd601d448f3d60615c7465cc3e"),
			gem("amber", "9dce62f70ac046b881113c6cf862987727774e265885501c9a245b180db08c0d"),
			gem("amethyst", "d3623521c8111ad29e9dcf7acc56085a9ab07da732d1518976aee61d0b3e3bd6"),
			gem("sapphire", "957cfa9c75ba584645ee2af6d9867d767ddea4667cdfc72dc1061dd1975ca7d0"),
			gem("topaz", "d10964f3c479ad7d9afaf68a42cab7c107d2d884f575cae2f070ec6f935b3be"),
			gem("ruby", "926a248fbbc06cf06e2c920eca1cac8a2c96164d3260494bed142d553026cc6")
	};
	static final Icon[] PARTS = {
			part("control_switch", "6ace5987fbcc9ffc5a36927986a57777c5a622223bb96214212b83c6375573a4"),
			part("electron_transmitter", "ef4e7b91e452c3ee391a3f4b915f73d356b3ba3e3465e5ec786b495a98c83962"),
			part("ftx_3070", "765984f037f1231b4067068f62507d77c93d017f872890cdd53e8c1e2f099a15"),
			part("robotron_reflector", "1cd87c7af039ef4b2c7a37e6b94d9eeda22d2a5d2df43804ffca9e486a4eca15"),
			part("superlite_motor", "5bb48bcc819277438a986f55813b05fe910f9de226b9cd257682674a8aadc43a"),
			part("synthetic_heart", "6bc0f647b4769df300001b0294d99b02900dfdc9a74505017ec29a8719170113")
	};
	static final Icon[] JUNK = {SLUDGE_JUICE, TREASURITE, JUNGLE_KEY};

	static final Icon[] CRYSTALS = {
			crystal("amber", "ef7835fc9e6daf632160e9b7ff378788a408064cc75ebf9f5158e615bdd59603"),
			crystal("amethyst", "c4fc62cf4777abf3565a709852778e248aaae936fd5157c31db2a3c2470a665c"),
			crystal("jade", "8b1eac429000eb2c418be46ea06acdefed4b7053a00e3e7f11272830068f21"),
			crystal("sapphire", "150649626c4101352c5995c53b48bff60a938212b7ce902415feb76ea273b35f"),
			crystal("topaz", "449a6d330465bc94d573716428dc662cc16acd3b80535b52028c665f4daf682e")
	};

	private static Icon gem(String name, String skin) {
		return new Icon("collections/gemstone/" + name + "/flawless_" + name + "_gem", skin, Items.EMERALD, false);
	}

	private static Icon part(String id, String skin) {
		return new Icon("uncategorized/" + id, skin, Items.REPEATER, false);
	}

	private static Icon crystal(String name, String skin) {
		return new Icon("uncategorized/" + name + "_crystal", skin, Items.AMETHYST_CLUSTER, false);
	}

	private static final java.util.Map<String, Icon> BY_ID = new java.util.HashMap<>();

	static {
		BY_ID.put("DIVAN_ALLOY", DIVAN_ALLOY);
		BY_ID.put("GEMSTONE_MIXTURE", GEMSTONE_MIXTURE);
		BY_ID.put("MITHRIL_ORE", MITHRIL);
		BY_ID.put("JUNGLE_KEY", JUNGLE_KEY);
		BY_ID.put("SLUDGE_JUICE", SLUDGE_JUICE);
		BY_ID.put("TREASURITE", TREASURITE);
		String[] gems = {"JADE", "AMBER", "AMETHYST", "SAPPHIRE", "TOPAZ", "RUBY"};
		for (int i = 0; i < gems.length; i++) BY_ID.put("FLAWLESS_" + gems[i] + "_GEM", GEMS[i]);
		for (int i = 0; i < Prices.ROBOT_PARTS.length; i++) BY_ID.put(Prices.ROBOT_PARTS[i], PARTS[i]);
	}

	/** The icon for a SkyBlock item id, or null if we don't have art for it. */
	static Icon byId(String id) {
		return id == null ? null : BY_ID.get(id);
	}

	/** True once Hypixel's pack is providing the real textures. */
	static boolean packLoaded() {
		return DIVAN_ALLOY.real();
	}
}
