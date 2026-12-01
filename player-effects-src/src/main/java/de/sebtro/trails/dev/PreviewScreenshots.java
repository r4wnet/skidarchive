package de.sebtro.trails.dev;

import de.sebtro.trails.TrailsClient;
import de.sebtro.trails.gui.PlayerEffectsScreen;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.util.ScreenshotRecorder;

/**
 * Dev-only helper (enabled with {@code -Dsebtro.trails.preview=true}): opens the menu on the
 * title screen, screenshots each tab, then stops the game.
 */
public final class PreviewScreenshots {
	// NOTE: 1.0.0 shipped {30, 50, 70, 90, 110} (five tabs), but the menu only has three
	// (Trail, Kill, Mace) and showTab(3) crashed the preview. Trimmed to the real tabs.
	private static final int[] SHOT_TICKS = {30, 50, 70};
	/** Ticks between switching to a tab and taking its screenshot. */
	private static final int SETTLE_TICKS = 18;

	private PreviewScreenshots() {
	}

	public static void register() {
		// [0] = ticks since start, [1] = tick at which the menu was opened (-1 = not yet)
		int[] state = {0, -1};
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			state[0]++;
			if (state[1] >= 0) {
				int elapsed = state[0] - state[1];

				for (int tab = 0; tab < SHOT_TICKS.length; ++tab) {
					if (elapsed == SHOT_TICKS[tab] - SETTLE_TICKS) {
						PlayerEffectsScreen.showTab(tab);
					} else if (elapsed == SHOT_TICKS[tab]) {
						TrailsClient.LOGGER.info("[Preview] screenshot tab {}", tab);
						ScreenshotRecorder.saveScreenshot(client.runDirectory, client.getFramebuffer(), message -> {
						});
					}
				}

				if (elapsed > 115) {
					PlayerEffectsScreen.showTab(0);
					TrailsClient.LOGGER.info("[Preview] done");
					client.scheduleStop();
				}
			} else if (client.getOverlay() == null && client.currentScreen instanceof TitleScreen && state[0] > 40) {
				state[1] = state[0];
				client.setScreen(new PlayerEffectsScreen(client.currentScreen));
			} else if (state[0] > 2400) {
				client.scheduleStop();
			}
		});
	}
}
