package de.sebtro.trails.config;

/** The effect tabs in the menu besides the trail. */
public enum EffectCategory {
	KILL("Kill"),
	MACE("Mace");

	public final String displayName;

	EffectCategory(String displayName) {
		this.displayName = displayName;
	}

	public TrailsConfig.EffectSettings settings() {
		TrailsConfig config = TrailsConfig.get();
		return this == KILL ? config.kill : config.mace;
	}
}
