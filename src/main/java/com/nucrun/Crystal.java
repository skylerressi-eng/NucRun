package com.nucrun;

/** The five crystals that go into the Crystal Nucleus. */
public enum Crystal {
	AMBER("Amber", 0xFFFFAA00),
	AMETHYST("Amethyst", 0xFFAA55FF),
	JADE("Jade", 0xFF55FF55),
	SAPPHIRE("Sapphire", 0xFF5599FF),
	TOPAZ("Topaz", 0xFFFFFF55);

	public final String display;
	public final int color;

	Crystal(String display, int color) {
		this.display = display;
		this.color = color;
	}

	public static Crystal byName(String name) {
		for (Crystal c : values()) {
			if (c.display.equalsIgnoreCase(name.trim())) return c;
		}
		return null;
	}

	public enum State {
		MISSING("✖ Missing", 0xFFFF5555),
		FOUND("✔ Found", 0xFFFFFF55),
		PLACED("✔ Placed", 0xFF55FF55);

		public final String label;
		public final int color;

		State(String label, int color) {
			this.label = label;
			this.color = color;
		}
	}
}
