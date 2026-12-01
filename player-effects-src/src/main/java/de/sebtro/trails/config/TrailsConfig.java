package de.sebtro.trails.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;
import de.sebtro.trails.TrailsClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Persistent client settings, stored in {@code config/sebtro-trails.json}.
 *
 * <p>The released 1.0.0 jar was obfuscated, so the config files it wrote use
 * single-letter keys ("e", "f", ... and "a", "b", "c" for the nested effect
 * settings). The {@code alternate} names below keep those files loading; the
 * next save rewrites them with the readable keys.
 */
public final class TrailsConfig {
	public static final int[] COLORS = {0x9966EE, 0xFF5CC8, 0x4FD8FF, 0x5CFF9D, 0xFF4D5E, 0xF2F0FF};
	public static final String[] COLOR_NAMES = {"Violet", "Pink", "Cyan", "Mint", "Red", "White"};
	public static final long[] TRAIL_LENGTHS_MS = {1100L, 1800L, 2800L};
	public static final String[] TRAIL_LENGTH_NAMES = {"Short", "Normal", "Long"};

	/** Bumped to 2 when kill/mace effects became opt-in; older configs get them switched off. */
	private static final int CURRENT_VERSION = 2;

	@SerializedName(value = "version", alternate = "e")
	public int version = CURRENT_VERSION;
	@SerializedName(value = "trailSelf", alternate = "f")
	public boolean trailSelf = false;
	@SerializedName(value = "trailOthers", alternate = "g")
	public boolean trailOthers = true;
	@SerializedName(value = "trailColor", alternate = "h")
	public int trailColor = 0;
	@SerializedName(value = "trailLength", alternate = "i")
	public int trailLength = 1;
	@SerializedName(value = "trailOpacity", alternate = "j")
	public float trailOpacity = 1.0F;
	@SerializedName(value = "kill", alternate = "k")
	public EffectSettings kill = new EffectSettings();
	@SerializedName(value = "mace", alternate = "l")
	public EffectSettings mace = new EffectSettings();

	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("sebtro-trails.json");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static TrailsConfig instance = new TrailsConfig();

	public static TrailsConfig get() {
		return instance;
	}

	public int trailColorRgb() {
		return COLORS[Math.floorMod(this.trailColor, COLORS.length)];
	}

	public long trailLengthMs() {
		return TRAIL_LENGTHS_MS[Math.floorMod(this.trailLength, TRAIL_LENGTHS_MS.length)];
	}

	public float opacity() {
		return Math.max(0.1F, Math.min(1.0F, this.trailOpacity));
	}

	public boolean trailEnabled() {
		return this.trailSelf || this.trailOthers;
	}

	public static void load() {
		try {
			if (Files.exists(FILE)) {
				TrailsConfig loaded = GSON.fromJson(Files.readString(FILE), TrailsConfig.class);
				if (loaded != null) {
					if (loaded.kill == null) {
						loaded.kill = new EffectSettings();
					}

					if (loaded.mace == null) {
						loaded.mace = new EffectSettings();
					}

					if (loaded.trailOpacity <= 0.0F) {
						loaded.trailOpacity = 1.0F;
					}

					if (loaded.version < CURRENT_VERSION) {
						loaded.kill.enabled = false;
						loaded.mace.enabled = false;
						loaded.version = CURRENT_VERSION;
					}

					instance = loaded;
				}
			}
		} catch (RuntimeException | IOException e) {
			TrailsClient.LOGGER.warn("Could not read {}: {}", FILE.getFileName(), e.toString());
		}
	}

	public static void save() {
		try {
			Files.createDirectories(FILE.getParent());
			Files.writeString(FILE, GSON.toJson(instance));
		} catch (IOException e) {
			TrailsClient.LOGGER.warn("Could not save {}: {}", FILE.getFileName(), e.toString());
		}
	}

	public static void reset() {
		instance = new TrailsConfig();
		save();
	}

	/** Settings for one effect category (kill or mace). */
	public static final class EffectSettings {
		@SerializedName(value = "enabled", alternate = "a")
		public boolean enabled = false;
		/** Index into the category's effect list. */
		@SerializedName(value = "effect", alternate = "b")
		public int effect = 0;
		/** Index into {@link TrailsConfig#COLORS}. */
		@SerializedName(value = "color", alternate = "c")
		public int color = 0;

		public int colorRgb() {
			return COLORS[Math.floorMod(this.color, COLORS.length)];
		}
	}
}
