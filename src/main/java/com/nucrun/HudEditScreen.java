package com.nucrun;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Drag the tracker HUD around, scroll to resize. Saves when closed. */
public class HudEditScreen extends Screen {
	private final Screen parent;
	private boolean dragging;
	private double grabX, grabY;

	public HudEditScreen(Screen parent) {
		super(Component.literal("Move NucRun HUD"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		TrackerHud.forceShow = true;
		addRenderableWidget(Button.builder(Component.literal("Reset"), b -> {
			NucConfig cfg = NucConfig.get();
			cfg.hudX = 4;
			cfg.hudY = 4;
			cfg.hudScale = 1f;
		}).bounds(width / 2 - 104, height - 28, 100, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(width / 2 + 4, height - 28, 100, 20).build());
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		g.fill(0, 0, width, height, 0x60000000); // no blur: you need to see the game behind the HUD
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		Safe.render("HUD editor", g, gg -> drawScreen(gg, mouseX, mouseY, a));
	}

	private void drawScreen(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		TrackerHud.render(g);
		NucConfig cfg = NucConfig.get();
		boolean over = isOverHud(mouseX, mouseY);
		if (over || dragging) {
			int x0 = cfg.hudX, y0 = cfg.hudY, x1 = (int) TrackerHud.screenRight, y1 = (int) TrackerHud.screenBottom;
			int c = dragging ? 0xFFFFD700 : 0xFFFFFFFF;
			g.fill(x0 - 1, y0 - 1, x1 + 1, y0, c);
			g.fill(x0 - 1, y1, x1 + 1, y1 + 1, c);
			g.fill(x0 - 1, y0, x0, y1, c);
			g.fill(x1, y0, x1 + 1, y1, c);
		}
		g.centeredText(font, "§eDrag the panel to move it §7• §eScroll to resize §7(" + String.format("%.1fx", cfg.hudScale) + ")",
				width / 2, height - 42, 0xFFFFFFFF);
		super.extractRenderState(g, mouseX, mouseY, a);
	}

	private boolean isOverHud(double mx, double my) {
		NucConfig cfg = NucConfig.get();
		return mx >= cfg.hudX && mx <= TrackerHud.screenRight && my >= cfg.hudY && my <= TrackerHud.screenBottom;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) return true;
		if (event.button() == 0 && isOverHud(event.x(), event.y())) {
			dragging = true;
			grabX = event.x() - NucConfig.get().hudX;
			grabY = event.y() - NucConfig.get().hudY;
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (dragging) {
			NucConfig cfg = NucConfig.get();
			int w = (int) (TrackerHud.screenRight - cfg.hudX), h = (int) (TrackerHud.screenBottom - cfg.hudY);
			cfg.hudX = (int) Math.max(0, Math.min(width - w, event.x() - grabX));
			cfg.hudY = (int) Math.max(0, Math.min(height - h, event.y() - grabY));
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		dragging = false;
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
		NucConfig cfg = NucConfig.get();
		cfg.hudScale = Math.max(0.5f, Math.min(3f, Math.round((cfg.hudScale + (float) scrollY * 0.1f) * 10f) / 10f));
		return true;
	}

	@Override
	public void onClose() {
		TrackerHud.forceShow = false;
		NucConfig.get().save();
		minecraft.gui.setScreen(parent);
	}

	@Override
	public void removed() {
		TrackerHud.forceShow = false;
		NucConfig.get().save();
	}
}
