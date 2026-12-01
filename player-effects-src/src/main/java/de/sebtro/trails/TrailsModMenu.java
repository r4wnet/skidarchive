package de.sebtro.trails;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import de.sebtro.trails.gui.PlayerEffectsScreen;

public class TrailsModMenu implements ModMenuApi {
	@Override
	public ConfigScreenFactory<?> getModConfigScreenFactory() {
		return PlayerEffectsScreen::new;
	}
}
