package de.sebtro.trails;

import de.sebtro.trails.config.TrailsConfig;
import de.sebtro.trails.dev.PreviewScreenshots;
import de.sebtro.trails.effect.KillEffects;
import de.sebtro.trails.effect.MaceEffects;
import de.sebtro.trails.gui.PlayerEffectsScreen;
import de.sebtro.trails.trail.PhantomTrail;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class TrailsClient implements ClientModInitializer {
	public static final String MOD_ID = "sebtro_trails";
	public static final Logger LOGGER = LoggerFactory.getLogger("Sebtro Trails");
	private static KeyBinding openKey;
	/** When &gt; 0, the menu is reopened once {@link System#currentTimeMillis()} passes this time. */
	public static long reopenAt;

	@Override
	public void onInitializeClient() {
		TrailsConfig.load();
		PhantomTrail.init();
		KillEffects.init();
		MaceEffects.init();

		KeyBinding.Category category = KeyBinding.Category.create(Identifier.of(MOD_ID, "main"));
		openKey = KeyBindingHelper.registerKeyBinding(
				new KeyBinding("key.sebtro_trails.open", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_CONTROL, category));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			if (reopenAt > 0L && System.currentTimeMillis() >= reopenAt) {
				reopenAt = 0L;
				if (client.currentScreen == null && client.player != null) {
					client.setScreen(new PlayerEffectsScreen(null));
				}
			}

			while (openKey.wasPressed()) {
				if (client.currentScreen == null) {
					client.setScreen(new PlayerEffectsScreen(null));
				}
			}
		});

		// Dev tool: -Dsebtro.trails.preview=true takes menu screenshots, then quits.
		if (Boolean.getBoolean("sebtro.trails.preview")) {
			PreviewScreenshots.register();
		}
	}

	public static String keyName() {
		return openKey == null ? "Right Ctrl" : openKey.getBoundKeyLocalizedText().getString();
	}
}
