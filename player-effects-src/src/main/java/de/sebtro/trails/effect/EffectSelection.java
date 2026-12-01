package de.sebtro.trails.effect;

import de.sebtro.trails.config.TrailsConfig;
import net.minecraft.util.Identifier;

/** Resolves the currently selected kill / mace effect from the config. */
public final class EffectSelection {
	/** Plain white texture used for untextured effect geometry. */
	public static final Identifier WHITE_TEXTURE = Identifier.of("sebtro_trails", "textures/fx/white.png");

	private EffectSelection() {
	}

	/** No-op hook, called before an effect is resolved (kept from the original build). */
	public static void refresh() {
	}

	/** Id of the selected kill effect, or {@code "none"} when kill effects are off. */
	public static String killEffectId() {
		TrailsConfig.EffectSettings settings = TrailsConfig.get().kill;
		return settings.enabled ? KillEffects.EFFECTS[Math.floorMod(settings.effect, KillEffects.EFFECTS.length)][0] : "none";
	}

	public static int killColor() {
		return TrailsConfig.get().kill.colorRgb();
	}

	/** Kill effects only play for kills attributed to the local player. Always on in 1.0.0. */
	public static boolean onlyOwnKills() {
		return true;
	}

	/** Id of the selected mace effect, or {@code "none"} when mace effects are off. */
	public static String maceEffectId() {
		TrailsConfig.EffectSettings settings = TrailsConfig.get().mace;
		return settings.enabled ? MaceEffects.EFFECTS[Math.floorMod(settings.effect, MaceEffects.EFFECTS.length)][0] : "none";
	}

	public static int maceColor() {
		return TrailsConfig.get().mace.colorRgb();
	}
}
