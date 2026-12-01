package de.sebtro.trails.gui;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.texture.TextureManager;
import net.minecraft.util.Identifier;
import org.joml.Matrix3x2fStack;

/**
 * Anti-aliased rounded shapes for the GUI.
 *
 * <p>Every shape is rasterised once at physical pixel resolution (GUI size times
 * the window scale factor) from a signed distance field of a rounded rectangle,
 * uploaded as a {@link NativeImageBackedTexture} and cached by a key describing
 * its size and parameters. Drawing then just blits the cached texture with the
 * matrices scaled down by the GUI scale, so edges stay crisp.
 */
final class RoundedShapes {
	/** Shape key -> registered texture id. */
	private static final Map<String, Identifier> TEXTURE_CACHE = new HashMap<>();
	private static int nextTextureId;

	private RoundedShapes() {
	}

	/** Current GUI scale factor (at least 1). */
	static int guiScale() {
		return Math.max(1, MinecraftClient.getInstance().getWindow().getScaleFactor());
	}

	/** Filled rounded rectangle, tinted with {@code color} (ARGB). */
	static void fill(DrawContext context, float x, float y, float width, float height, float radius, int color) {
		draw(
			context, x, y, width, height, color,
			(pixelWidth, pixelHeight, scale) -> "box:" + pixelWidth + "x" + pixelHeight + ":" + Math.round(radius * (float)scale),
			(pixelWidth, pixelHeight, scale) -> roundedRect(pixelWidth, pixelHeight, radius * (float)scale, 0)
		);
	}

	/** One physical pixel wide rounded rectangle outline, tinted with {@code color} (ARGB). */
	static void outline(DrawContext context, float x, float y, float width, float height, float radius, int color) {
		draw(
			context, x, y, width, height, color,
			(pixelWidth, pixelHeight, scale) -> "line:" + pixelWidth + "x" + pixelHeight + ":" + Math.round(radius * (float)scale),
			(pixelWidth, pixelHeight, scale) -> roundedRect(pixelWidth, pixelHeight, radius * (float)scale, 1)
		);
	}

	/** Filled circle of diameter {@code size} centred on ({@code centerX}, {@code centerY}). */
	static void circle(DrawContext context, float centerX, float centerY, float size, int color) {
		fill(context, centerX - size / 2.0F, centerY - size / 2.0F, size, size, size / 2.0F, color);
	}

	/**
	 * Soft black drop shadow around the rounded rectangle (x, y, width, height); the texture
	 * extends {@code spread} beyond the rectangle on every side and fades out with distance.
	 */
	static void shadow(DrawContext context, float x, float y, float width, float height, float radius, float spread, float opacity) {
		draw(
			context, x - spread, y - spread, width + spread * 2.0F, height + spread * 2.0F, -1,
			(pixelWidth, pixelHeight, scale) -> "shadow:" + pixelWidth + "x" + pixelHeight + ":" + Math.round(radius * (float)scale) + ":" + Math.round(spread * (float)scale) + ":" + opacity,
			(pixelWidth, pixelHeight, scale) -> shadowImage(pixelWidth, pixelHeight, radius * (float)scale, spread * (float)scale, opacity)
		);
	}

	/** Dark "glass" panel with a tinted glow, a subtle highlight, a bright rim and dithering. */
	static void panel(DrawContext context, float x, float y, float width, float height, float radius, int tint) {
		draw(
			context, x, y, width, height, -1,
			(pixelWidth, pixelHeight, scale) -> "panel:" + pixelWidth + "x" + pixelHeight + ":" + Math.round(radius * (float)scale) + ":" + tint,
			(pixelWidth, pixelHeight, scale) -> glassPanel(pixelWidth, pixelHeight, radius * (float)scale, tint)
		);
	}

	/**
	 * Looks up (or rasterises and registers) the texture for a shape and blits it at physical
	 * pixel resolution.
	 */
	private static void draw(DrawContext context, float x, float y, float width, float height, int color, CacheKey cacheKey, ImageFactory imageFactory) {
		int scale = guiScale();
		int pixelX = Math.round(x * (float)scale);
		int pixelY = Math.round(y * (float)scale);
		int pixelWidth = Math.max(1, Math.round((x + width) * (float)scale) - pixelX);
		int pixelHeight = Math.max(1, Math.round((y + height) * (float)scale) - pixelY);
		String key = cacheKey.of(pixelWidth, pixelHeight, scale);
		Identifier texture = TEXTURE_CACHE.get(key);
		if (texture == null) {
			if (TEXTURE_CACHE.size() > 400) {
				clearCache();
			}

			Identifier newTexture = Identifier.of("sebtro_trails", "shape/" + nextTextureId++);
			NativeImage image = imageFactory.make(pixelWidth, pixelHeight, scale);
			TextureManager textureManager = MinecraftClient.getInstance().getTextureManager();
			textureManager.registerTexture(newTexture, new NativeImageBackedTexture(newTexture::toString, image));
			TEXTURE_CACHE.put(key, newTexture);
			texture = newTexture;
		}

		Matrix3x2fStack matrices = context.getMatrices();
		matrices.pushMatrix();
		matrices.scale(1.0F / (float)scale, 1.0F / (float)scale);
		context.drawTexture(RenderPipelines.GUI_TEXTURED, texture, pixelX, pixelY, 0.0F, 0.0F, pixelWidth, pixelHeight, pixelWidth, pixelHeight, color);
		matrices.popMatrix();
	}

	/** Destroys all cached shape textures (e.g. after a resize / scale change). */
	static void clearCache() {
		TextureManager textureManager = MinecraftClient.getInstance().getTextureManager();

		for (Identifier texture : TEXTURE_CACHE.values()) {
			textureManager.destroyTexture(texture);
		}

		TEXTURE_CACHE.clear();
	}

	/**
	 * Signed distance from ({@code px}, {@code py}) to a rounded rectangle filling a
	 * {@code width} x {@code height} box (negative inside).
	 */
	private static double roundedBoxDistance(double px, double py, int width, int height, double radius) {
		double qx = Math.abs(px - (double)width / 2.0) - ((double)width / 2.0 - radius);
		double qy = Math.abs(py - (double)height / 2.0) - ((double)height / 2.0 - radius);
		double outsideX = Math.max(qx, 0.0);
		double outsideY = Math.max(qy, 0.0);
		return Math.sqrt(outsideX * outsideX + outsideY * outsideY) + Math.min(Math.max(qx, qy), 0.0) - radius;
	}

	/** Pixel coverage (0..1) for a signed distance, giving a one pixel wide anti-aliased edge. */
	private static double coverage(double distance) {
		return Math.max(0.0, Math.min(1.0, 0.5 - distance));
	}

	/**
	 * White rounded rectangle mask. {@code borderWidth <= 0} fills it, otherwise only a ring
	 * of {@code borderWidth} pixels along the edge is drawn.
	 */
	private static NativeImage roundedRect(int width, int height, double radius, int borderWidth) {
		radius = Math.min(radius, (double)Math.min(width, height) / 2.0);
		NativeImage image = new NativeImage(width, height, true);

		for (int y = 0; y < height; ++y) {
			for (int x = 0; x < width; ++x) {
				double distance = roundedBoxDistance((double)x + 0.5, (double)y + 0.5, width, height, radius);
				double alpha = borderWidth <= 0 ? coverage(distance) : coverage(distance) - coverage(distance + (double)borderWidth);
				int alphaByte = (int)Math.round(Math.max(0.0, alpha) * 255.0);
				image.setColorArgb(x, y, alphaByte << 24 | 0xFFFFFF);
			}
		}

		return image;
	}

	/**
	 * Glass panel: dark vertical gradient, a soft glow of {@code tint} from the lower right,
	 * a faint bluish highlight in the upper right, a lighter 1px rim and +-0.5 dithering
	 * (fixed seed so the result is deterministic).
	 */
	private static NativeImage glassPanel(int width, int height, double radius, int tint) {
		radius = Math.min(radius, (double)Math.min(width, height) / 2.0);
		NativeImage image = new NativeImage(width, height, true);
		Random dither = new Random(7L);
		double tintRed = (double)(tint >> 16 & 255);
		double tintGreen = (double)(tint >> 8 & 255);
		double tintBlue = (double)(tint & 255);
		double size = (double)Math.max(width, height);

		for (int y = 0; y < height; ++y) {
			for (int x = 0; x < width; ++x) {
				double distance = roundedBoxDistance((double)x + 0.5, (double)y + 0.5, width, height, radius);
				double alpha = coverage(distance);
				if (alpha <= 0.0) {
					image.setColorArgb(x, y, 0);
				} else {
					double verticalFraction = (double)y / (double)height;
					double baseShade = 1.5 * (1.0 - verticalFraction);
					// tinted glow centred below the lower right corner
					double glowDx = ((double)x - (double)width * 0.86) / (size * 0.95);
					double glowDy = ((double)y - (double)height * 1.12) / (size * 0.62);
					double glow = Math.max(0.0, 1.0 - Math.sqrt(glowDx * glowDx + glowDy * glowDy));
					glow = glow * glow * 0.16;
					// faint bluish highlight centred above the upper right corner
					double highlightDx = ((double)x - (double)width * 1.02) / (size * 0.55);
					double highlightDy = ((double)y + (double)height * 0.1) / (size * 0.45);
					double highlight = Math.max(0.0, 1.0 - Math.sqrt(highlightDx * highlightDx + highlightDy * highlightDy));
					highlight = highlight * highlight * 0.03;
					double red = baseShade + tintRed * glow + 70.0 * highlight;
					double green = baseShade + tintGreen * glow + 90.0 * highlight;
					double blue = baseShade + tintBlue * glow + 200.0 * highlight;
					// lighten the outermost pixel ring towards white (stronger at the top)
					double rim = coverage(distance) - coverage(distance + 1.0);
					double rimStrength = rim * (0.06 + 0.05 * (1.0 - verticalFraction));
					red += (255.0 - red) * rimStrength;
					green += (255.0 - green) * rimStrength;
					blue += (255.0 - blue) * rimStrength;
					double noise = dither.nextDouble() - 0.5;
					int redByte = clampByte(red + noise);
					int greenByte = clampByte(green + noise);
					int blueByte = clampByte(blue + noise);
					int alphaByte = (int)Math.round(alpha * 255.0);
					image.setColorArgb(x, y, alphaByte << 24 | redByte << 16 | greenByte << 8 | blueByte);
				}
			}
		}

		return image;
	}

	/**
	 * Black shadow whose alpha falls off as {@code opacity * (1 - d / spread)^2.2} with the
	 * distance {@code d} outside a rounded rectangle inset by {@code spread} pixels.
	 */
	private static NativeImage shadowImage(int width, int height, double radius, double spread, double opacity) {
		NativeImage image = new NativeImage(width, height, true);
		int inset = (int)Math.round(spread);
		int innerWidth = Math.max(1, width - inset * 2);
		int innerHeight = Math.max(1, height - inset * 2);
		radius = Math.min(radius, (double)Math.min(innerWidth, innerHeight) / 2.0);

		for (int y = 0; y < height; ++y) {
			for (int x = 0; x < width; ++x) {
				double distance = Math.max(0.0, roundedBoxDistance((double)(x - inset) + 0.5, (double)(y - inset) + 0.5, innerWidth, innerHeight, radius));
				double falloff = Math.min(1.0, distance / spread);
				double alpha = opacity * Math.pow(1.0 - falloff, 2.2);
				image.setColorArgb(x, y, (int)Math.round(alpha * 255.0) << 24);
			}
		}

		return image;
	}

	private static int clampByte(double value) {
		return (int)Math.max(0L, Math.min(255L, Math.round(value)));
	}

	/** Builds the cache key of a shape from its physical pixel size and the GUI scale. */
	@FunctionalInterface
	interface CacheKey {
		String of(int pixelWidth, int pixelHeight, int scale);
	}

	/** Rasterises a shape at the given physical pixel size and GUI scale. */
	@FunctionalInterface
	interface ImageFactory {
		NativeImage make(int pixelWidth, int pixelHeight, int scale);
	}
}
