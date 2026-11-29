package dev.enderskills.client;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import dev.enderskills.data.EsSettings;
import dev.enderskills.logic.DefenseAbilities;
import dev.enderskills.network.EsNetwork;

/** Top level, Shift + the skill key of the Animated Stone Golem or the Voltaic Sentinel: how many of them to summon (like the shadows). */
public class SummonCountScreen extends Screen {
	private static final Map<String, Integer> LAST = new HashMap<>();
	private final String skill;
	private int count;

	public SummonCountScreen(String skill) {
		super(Component.translatable("enderskills.summon.title." + skill));
		this.skill = skill;
	}

	@Override
	protected void init() {
		int max = DefenseAbilities.choiceMax(skill);
		EsSettings cfg = EsSettings.get();
		int standard = skill.equals("animated_stone_golem") ? cfg.golemMaxCount : cfg.sentinelMaxCount;
		count = Math.max(1, Math.min(max, LAST.getOrDefault(skill, standard)));
		int cx = width / 2;
		int cy = height / 2;
		addRenderableWidget(new AbstractSliderButton(cx - 100, cy - 10, 200, 20, Component.empty(), max <= 1 ? 1.0 : (count - 1) / (double) (max - 1)) {
			{
				updateMessage();
			}

			@Override
			protected void updateMessage() {
				setMessage(Component.translatable("enderskills.summon.slider." + skill, 1 + (int) Math.round(value * (max - 1))));
			}

			@Override
			protected void applyValue() {
				count = 1 + (int) Math.round(value * (max - 1));
			}
		});
		addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> done()).bounds(cx - 50, cy + 18, 100, 20).build());
	}

	private void done() {
		LAST.put(skill, count);
		if (ClientPlayNetworking.canSend(EsNetwork.SummonCount.TYPE)) {
			ClientPlayNetworking.send(new EsNetwork.SummonCount(skill, count));
		}
		onClose();
	}

	@Override
	public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		switch (EsSettings.get().altarBackground) {
			case BLUR -> super.renderBackground(g, mouseX, mouseY, partialTick);
			case TRANSPARENT -> g.fill(0, 0, width, height, 0x30000000);
			default -> Cosmos.background(g, width, height);
		}
		Cosmos.panel(g, width / 2 - 112, height / 2 - 44, 224, 90, 0x9A4DFF);
	}

	@Override
	public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		super.render(g, mouseX, mouseY, partialTick);
		g.drawCenteredString(font, title, width / 2, height / 2 - 34, 0xFFE0C8FF);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
