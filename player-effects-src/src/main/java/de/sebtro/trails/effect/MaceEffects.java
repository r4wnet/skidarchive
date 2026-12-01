package de.sebtro.trails.effect;

import de.sebtro.trails.TrailsClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.util.Formatting;
import net.minecraft.entity.Entity;
import net.minecraft.item.Items;
import net.minecraft.util.math.Vec3d;
import net.minecraft.text.Text;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.font.TextRenderer.TextLayerType;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Client-side visual effects played when the local player lands a mace smash attack.
 *
 * <p>Effects are spawned at the hit entity and drawn in world space after entities are
 * rendered. Each effect lives for a fixed duration (see {@link ActiveEffect#durationMs()})
 * and scales with the fall distance of the smash.
 */
public final class MaceEffects {
	/** Selectable effects: {id, display name}. */
	public static final String[][] EFFECTS = new String[][]{{"ring", "Shockwave Ring"}, {"crater", "Crater"}, {"lightning", "Lightning Slam"}, {"anime", "Anime Impact"}, {"meteor", "Meteor Impact"}, {"shatter", "Glass Shatter"}, {"gravity", "Gravity Pulse"}, {"damage", "Damage Number"}};
	private static final List<ActiveEffect> ACTIVE_EFFECTS = new ArrayList<>();
	static final Random RANDOM = new Random();

	private MaceEffects() {
	}

	public static boolean isEffect(String id) {
		for (String[] effect : EFFECTS) {
			if (effect[0].equals(id)) {
				return true;
			}
		}

		return false;
	}

	/** Called when the local player attacks {@code target}; spawns the selected effect for mace smash hits. */
	public static void onAttack(Entity target) {
		MinecraftClient client = MinecraftClient.getInstance();
		ClientPlayerEntity player = client.player;
		if (player != null && isEffect(EffectSelection.maceEffectId()) && player.getMainHandStack().isOf(Items.MACE)) {
			double fallDistance = player.fallDistance;
			if (!(fallDistance <= 1.5) && !player.isGliding()) {
				spawn(EffectSelection.maceEffectId(), new Vec3d(target.getX(), target.getY(), target.getZ()), fallDistance, target.getHeight());
			}
		}
	}

	/**
	 * Approximates the mace smash bonus damage for a fall distance: 4 per block for the
	 * first 3 blocks, 2 per block for the next 5, 1 per block after that.
	 */
	static float smashBonusDamage(double fallDistance) {
		if (fallDistance <= 3.0) {
			return (float)(4.0 * fallDistance);
		} else {
			return fallDistance <= 8.0 ? (float)(12.0 + 2.0 * (fallDistance - 3.0)) : (float)(22.0 + (fallDistance - 8.0));
		}
	}

	/** Spawns a preview of the selected effect 4 blocks in front of the player (as if smashing from 10 blocks). */
	public static void spawnTestDummy() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player != null && isEffect(EffectSelection.maceEffectId())) {
			Vec3d offset = client.player.getRotationVector().multiply(1.0, 0.0, 1.0).normalize().multiply(4.0);
			spawn(EffectSelection.maceEffectId(), new Vec3d(client.player.getX() + offset.x, client.player.getY(), client.player.getZ() + offset.z), 10.0, 1.8F);
		}
	}

	/**
	 * Spawns a mace effect.
	 *
	 * @param effectId     effect id from {@link #EFFECTS}
	 * @param pos          feet position of the hit entity
	 * @param fallDistance fall distance of the smash (controls size / damage number)
	 * @param targetHeight height of the hit entity
	 */
	public static void spawn(String effectId, Vec3d pos, double fallDistance, float targetHeight) {
		if ("lightning".equals(effectId)) {
			KillEffects.spawn("lightning", pos, "", 0);
		}

		// NOTE: checked before adding, so up to 17 effects can be active at once.
		if (ACTIVE_EFFECTS.size() > 16) {
			ACTIVE_EFFECTS.remove(0);
		}

		ACTIVE_EFFECTS.add(new ActiveEffect(effectId, pos, fallDistance, targetHeight, EffectSelection.maceColor() & 0xFFFFFF));
	}

	public static void init() {
		WorldRenderEvents.AFTER_ENTITIES.register(context -> {
			if (!ACTIVE_EFFECTS.isEmpty()) {
				try {
					MatrixStack matrices = context.matrices();
					VertexConsumerProvider consumers = context.consumers();
					Vec3d cameraPos = context.worldState().cameraRenderState.pos;
					Quaternionf cameraRotation = context.worldState().cameraRenderState.orientation;
					if (matrices != null && consumers != null && cameraPos != null && cameraRotation != null) {
						renderAll(matrices, consumers, cameraPos, cameraRotation);
					}
				} catch (Throwable t) {
					TrailsClient.LOGGER.warn("effect could not be drawn: {}", t.toString());
					ACTIVE_EFFECTS.clear();
				}

			}
		});
	}

	private static void renderAll(MatrixStack matrices, VertexConsumerProvider consumers, Vec3d cameraPos, Quaternionf cameraRotation) {
		long now = System.currentTimeMillis();
		ACTIVE_EFFECTS.removeIf(effect -> now - effect.startTimeMs > effect.durationMs());
		Vector3f cameraRight = new Vector3f(1.0F, 0.0F, 0.0F).rotate(cameraRotation);
		Vector3f cameraUp = new Vector3f(0.0F, 1.0F, 0.0F).rotate(cameraRotation);

		for (ActiveEffect effect : ACTIVE_EFFECTS) {
			float seconds = (float)(now - effect.startTimeMs) / 1000.0F;
			float progress = (float)(now - effect.startTimeMs) / (float)effect.durationMs();
			matrices.push();
			matrices.translate(effect.x - cameraPos.x, effect.y - cameraPos.y, effect.z - cameraPos.z);
			switch (effect.id) {
				case "ring" -> renderRing(matrices, consumers, effect, progress);
				case "crater" -> renderCrater(matrices, consumers, effect, seconds, progress);
				case "lightning" -> renderLightning(matrices, consumers, effect, progress);
				case "anime" -> renderAnime(matrices, consumers, effect, progress, cameraRight, cameraUp);
				case "meteor" -> renderMeteor(matrices, consumers, effect, seconds, cameraRight, cameraUp);
				case "shatter" -> renderShatter(matrices, consumers, effect, seconds, progress, cameraRight, cameraUp);
				case "gravity" -> renderGravity(matrices, consumers, effect, progress);
				default -> renderDamageNumber(matrices, consumers, effect, progress, cameraRotation);
			}

			matrices.pop();
		}

	}

	/** Two expanding shockwave rings plus jagged ground cracks radiating outwards. */
	private static void renderRing(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float progress) {
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.lightning());
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		float scale = effect.scale;

		for (int wave = 0; wave < 2; ++wave) {
			float waveProgress = clamp01((progress - (float)wave * 0.15F) / 0.75F);
			if (!(waveProgress <= 0.0F) && !(waveProgress >= 1.0F)) {
				float radius = 0.3F + (wave == 0 ? 5.5F : 3.8F) * scale * easeOutCubic(waveProgress);
				float width = (0.2F + 0.6F * (1.0F - waveProgress)) * scale;
				int edgeColor = withAlpha((float)Math.pow((double)(1.0F - waveProgress), 1.3), wave == 0 ? effect.color : lighten(effect.color, 0.55F));
				int clearColor = withAlpha(0.0F, effect.color);
				flatRing(buffer, matrix, 0.03F, Math.max(0.0F, radius - width), radius, clearColor, edgeColor);
				flatRing(buffer, matrix, 0.03F, radius, radius + width * 0.6F, edgeColor, clearColor);
				cylinderWall(buffer, matrix, radius, 0.02F, 0.6F * scale * (1.0F - waveProgress), edgeColor, clearColor);
			}
		}

		float crackGrowth = easeOutCubic(clamp01(progress / 0.18F));
		float crackAlpha = 1.0F - clamp01((progress - 0.35F) / 0.65F);

		for (float[] crack : effect.particles) {
			float crackLength = crack[1] * scale * crackGrowth;
			float crackAngle = crack[0];
			float prevX = 0.0F;
			float prevZ = 0.0F;
			int segments = 6;

			for (int segment = 1; segment <= segments; ++segment) {
				float along = (float)segment / (float)segments;
				float jitter = (float)Math.sin((double)crack[2] + (double)segment * 2.3) * 0.35F;
				float x = (float)Math.cos((double)(crackAngle + jitter * 0.4F)) * crackLength * along;
				float z = (float)Math.sin((double)(crackAngle + jitter * 0.4F)) * crackLength * along;
				float halfWidth = 0.06F * scale * (1.0F - along * 0.7F);
				int color = withAlpha(crackAlpha * (1.0F - along * 0.5F), lighten(effect.color, 0.3F));
				groundLine(buffer, matrix, prevX, prevZ, x, z, halfWidth, 0.035F, color);
				prevX = x;
				prevZ = z;
			}
		}

	}

	/** Rock debris thrown up ballistically, plus a dust ring. */
	private static void renderCrater(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds, float progress) {
		float gravity = 18.0F;
		float fade = seconds > 1.3F ? 1.0F - (seconds - 1.3F) / 0.6F : 1.0F;
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.debugQuads());
		// NOTE: this value is never used; the rock loop reads the matrix per rock and it is re-read below.
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		int[] rockColors = new int[]{0x6B4A2E, 0x7A7A7A, 0x5A3C22, 0x8C8C8C, 0x4A3220};

		for (float[] rock : effect.particles) {
			float landTime = landingTime(rock[1], rock[4] * effect.scale, gravity);
			float t = Math.min(seconds, landTime);
			float x = rock[0] + rock[3] * t * 0.55F * effect.scale;
			float z = rock[2] + rock[5] * t * 0.55F * effect.scale;
			float y = Math.max(0.0F, rock[1] + rock[4] * effect.scale * t - 0.5F * gravity * t * t);
			float size = rock[6] * (0.7F + 0.5F * effect.scale) * fade;
			if (!(size <= 0.01F)) {
				matrices.push();
				matrices.translate(x, y + size / 2.0F, z);
				matrices.multiply(new Quaternionf().rotationXYZ(rock[8] * t * 0.017F, rock[8] * t * 0.012F, 0.0F));
				int color = 0xFF000000 | rockColors[(int)(rock[7] * (float)rockColors.length) % rockColors.length];
				cube(buffer, matrices.peek().getPositionMatrix(), size / 2.0F, size / 2.0F, size / 2.0F, color);
				matrices.pop();
			}
		}

		VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
		matrix = matrices.peek().getPositionMatrix();
		float dustGrowth = easeOutCubic(clamp01(progress / 0.7F));
		float dustRadius = (0.5F + 3.2F * dustGrowth) * effect.scale;
		float dustAlpha = 0.35F * (1.0F - clamp01(progress));
		flatRing(glowBuffer, matrix, 0.05F, dustRadius * 0.4F, dustRadius, withAlpha(0.0F, 0xD8C8A8), withAlpha(dustAlpha, 0xD8C8A8));
		flatRing(glowBuffer, matrix, 0.05F, dustRadius, dustRadius * 1.25F, withAlpha(dustAlpha, 0xD8C8A8), withAlpha(0.0F, 0xD8C8A8));
		cylinderWall(glowBuffer, matrix, dustRadius, 0.05F, 0.9F * effect.scale * (1.0F - dustGrowth * 0.5F), withAlpha(dustAlpha * 0.7F, 0xD8C8A8), withAlpha(0.0F, 0xD8C8A8));
	}

	/** Ground flash and an electric-blue shockwave; the bolt itself is spawned via {@link KillEffects}. */
	private static void renderLightning(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float progress) {
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.lightning());
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		float flash = (float)Math.pow((double)(1.0F - clamp01(progress / 0.4F)), 2.0);
		flatRing(buffer, matrix, 0.04F, 0.0F, 1.8F * effect.scale, withAlpha(flash * 0.9F, 0xDDEEFF), withAlpha(0.0F, 0x6AA8FF));
		float growth = easeOutCubic(progress);
		float radius = (0.5F + 4.0F * growth) * effect.scale;
		int ringColor = withAlpha(1.0F - progress, 0x8AC8FF);
		flatRing(buffer, matrix, 0.04F, radius - 0.15F, radius, withAlpha(0.0F, 0x8AC8FF), ringColor);
		flatRing(buffer, matrix, 0.04F, radius, radius + 0.1F, ringColor, withAlpha(0.0F, 0x8AC8FF));
	}

	/** Manga-style impact star (camera-facing) with speed lines bursting outwards. */
	private static void renderAnime(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float progress, Vector3f cameraRight, Vector3f cameraUp) {
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.lightning());
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		float centerY = effect.height * 0.55F;
		float flash = (float)Math.pow((double)(1.0F - clamp01(progress / 0.35F)), 1.5);
		if (flash > 0.0F) {
			float rayLength = (1.2F + 1.6F * effect.scale) * (0.6F + 0.4F * (1.0F - flash));

			for (int ray = 0; ray < 4; ++ray) {
				double angle = (double)ray * Math.PI / 4.0;
				Vector3f direction = new Vector3f(cameraRight).mul((float)Math.cos(angle)).add(new Vector3f(cameraUp).mul((float)Math.sin(angle)));
				Vector3f side = new Vector3f(cameraRight).mul((float)(-Math.sin(angle))).add(new Vector3f(cameraUp).mul((float)Math.cos(angle)));
				float halfWidth = ray % 2 == 0 ? 0.12F : 0.06F;
				spike(buffer, matrix, 0.0F, centerY, 0.0F, direction, side, rayLength * (ray % 2 == 0 ? 1.0F : 0.6F), halfWidth, withAlpha(flash, 0xFFFFFF));
			}

			billboardDisc(buffer, matrix, 0.0F, centerY, 0.0F, cameraRight, cameraUp, 0.9F * effect.scale * flash + 0.2F, withAlpha(flash * 0.8F, lighten(effect.color, 0.6F)), withAlpha(0.0F, effect.color));
		}

		for (float[] line : effect.particles) {
			float lineProgress = clamp01((progress - line[3]) / 0.5F);
			if (!(lineProgress <= 0.0F) && !(lineProgress >= 1.0F)) {
				Vector3f direction = new Vector3f(cameraRight).mul((float)Math.cos((double)line[0])).add(new Vector3f(cameraUp).mul((float)Math.sin((double)line[0])));
				Vector3f side = new Vector3f(cameraRight).mul((float)(-Math.sin((double)line[0]))).add(new Vector3f(cameraUp).mul((float)Math.cos((double)line[0])));
				float innerDistance = (0.6F + 2.2F * easeOutCubic(lineProgress)) * effect.scale;
				float length = line[1] * effect.scale * (1.0F - lineProgress * 0.5F);
				Vector3f start = new Vector3f(direction).mul(innerDistance);
				Vector3f end = new Vector3f(direction).mul(innerDistance + length);
				int tipColor = withAlpha(0.0F, 0xFFFFFF);
				int baseColor = withAlpha((1.0F - lineProgress) * 0.95F, 0xFFFFFF);
				float width = line[2];
				quad(buffer, matrix,
					start.x + side.x * width * 0.2F, centerY + start.y + side.y * width * 0.2F, start.z + side.z * width * 0.2F, baseColor,
					start.x - side.x * width * 0.2F, centerY + start.y - side.y * width * 0.2F, start.z - side.z * width * 0.2F, baseColor,
					end.x - side.x * width, centerY + end.y - side.y * width, end.z - side.z * width, tipColor,
					end.x + side.x * width, centerY + end.y + side.y * width, end.z + side.z * width, tipColor);
			}
		}

	}

	/** A fireball falls from the sky, then explodes into a flash, a fire ring and ballistic embers. */
	private static void renderMeteor(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds, Vector3f cameraRight, Vector3f cameraUp) {
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.lightning());
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		float fallDuration = 0.12F;
		if (seconds < fallDuration) {
			float fallProgress = seconds / fallDuration;
			float altitude = 9.0F * (1.0F - fallProgress);
			billboardDisc(buffer, matrix, 0.0F, altitude + 0.3F, 0.0F, cameraRight, cameraUp, 0.7F, withAlpha(1.0F, 0xFFE0A0), withAlpha(0.0F, 0xFF6A1A));
			column(buffer, matrix, 0.25F, altitude + 0.3F, altitude + 5.0F, withAlpha(0.8F, 0xFF8A2A), withAlpha(0.0F, 0xFF3A0A));
		} else {
			float impactProgress = (seconds - fallDuration) / 1.3F;
			float flashGrowth = easeOutCubic(clamp01(impactProgress / 0.35F));
			float flashAlpha = 1.0F - clamp01(impactProgress / 0.6F);
			if (flashAlpha > 0.0F) {
				billboardDisc(buffer, matrix, 0.0F, 0.8F, 0.0F, cameraRight, cameraUp, (0.6F + 2.4F * flashGrowth) * effect.scale, withAlpha(flashAlpha, lerpRgb(0xFFFFFF, 0xFF8A2A, 1.0F - flashAlpha)), withAlpha(0.0F, 0xFF3A0A));
			}

			float ringRadius = (0.4F + 4.5F * easeOutCubic(clamp01(impactProgress / 0.8F))) * effect.scale;
			float ringAlpha = 1.0F - clamp01(impactProgress / 0.8F);
			flatRing(buffer, matrix, 0.04F, ringRadius * 0.8F, ringRadius, withAlpha(0.0F, 0xFF6A1A), withAlpha(ringAlpha, 0xFF8A2A));
			flatRing(buffer, matrix, 0.04F, ringRadius, ringRadius * 1.08F, withAlpha(ringAlpha, 0xFF8A2A), withAlpha(0.0F, 0xFF6A1A));
			float sinceImpact = seconds - fallDuration;

			for (float[] ember : effect.particles) {
				float x = ember[0] * ember[3] * sinceImpact * effect.scale;
				float z = ember[2] * ember[3] * sinceImpact * effect.scale;
				float y = 0.5F + ember[1] * ember[3] * sinceImpact * effect.scale - 6.0F * sinceImpact * sinceImpact;
				if (!(y < 0.0F)) {
					float emberAlpha = 1.0F - clamp01(sinceImpact / 1.2F);
					billboardDisc(buffer, matrix, x, y, z, cameraRight, cameraUp, ember[4], withAlpha(emberAlpha, 0xFFB050), withAlpha(0.0F, 0xFF5A10));
				}
			}

		}
	}

	/** Bright crack rays followed by spinning glass shards that fall to the ground. */
	private static void renderShatter(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds, float progress, Vector3f cameraRight, Vector3f cameraUp) {
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.lightning());
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		float centerY = effect.height * 0.55F;
		float flash = 1.0F - clamp01(progress / 0.3F);
		if (flash > 0.0F) {
			for (int ray = 0; ray < 9; ++ray) {
				double angle = (double)ray * Math.PI * 2.0 / 9.0 + 0.3;
				Vector3f direction = new Vector3f(cameraRight).mul((float)Math.cos(angle)).add(new Vector3f(cameraUp).mul((float)Math.sin(angle)));
				Vector3f side = new Vector3f(cameraRight).mul((float)(-Math.sin(angle))).add(new Vector3f(cameraUp).mul((float)Math.cos(angle)));
				spike(buffer, matrix, 0.0F, centerY, 0.0F, direction, side, (1.0F + 0.8F * (float)(ray % 3) / 2.0F) * effect.scale, 0.025F, withAlpha(flash, 0xE8F8FF));
			}
		}

		for (float[] shard : effect.particles) {
			float speed = shard[3] * 0.6F * effect.scale;
			float x = shard[0] * speed * seconds;
			float z = shard[2] * speed * seconds;
			float y = centerY + shard[1] * speed * seconds - 7.0F * seconds * seconds;
			if (y < 0.02F) {
				y = 0.02F;
			}

			float shardAlpha = 1.0F - clamp01((seconds - 0.6F) / 0.9F);
			if (!(shardAlpha <= 0.0F)) {
				float size = shard[4] * 1.6F;
				double rotation = Math.toRadians((double)(shard[5] * seconds)) + (double)shard[6];
				Vector3f cornerA = new Vector3f(cameraRight).mul((float)Math.cos(rotation) * size).add(new Vector3f(cameraUp).mul((float)Math.sin(rotation) * size));
				Vector3f cornerB = new Vector3f(cameraRight).mul((float)Math.cos(rotation + 2.2) * size * 0.7F).add(new Vector3f(cameraUp).mul((float)Math.sin(rotation + 2.2) * size * 0.7F));
				int centerColor = withAlpha(shardAlpha * 0.9F, 0xF0FAFF);
				int edgeColor = withAlpha(shardAlpha * 0.35F, 0x9ADCFF);
				// Triangle drawn as a quad whose last two corners coincide.
				quad(buffer, matrix,
					x, y, z, centerColor,
					x + cornerA.x, y + cornerA.y, z + cornerA.z, edgeColor,
					x + cornerB.x, y + cornerB.y, z + cornerB.z, edgeColor,
					x + cornerB.x, y + cornerB.y, z + cornerB.z, edgeColor);
			}
		}

	}

	/** Rings contract inwards for the first 30% of the effect, then a pulse ring and column burst outwards. */
	private static void renderGravity(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float progress) {
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.lightning());
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		int color = effect.color;
		float implodeEnd = 0.3F;
		if (!(progress < implodeEnd)) {
			float pulseProgress = (progress - implodeEnd) / (1.0F - implodeEnd);
			float radius = (0.3F + 6.0F * easeOutCubic(pulseProgress)) * effect.scale;
			int edgeColor = withAlpha((float)Math.pow((double)(1.0F - pulseProgress), 1.2), lighten(color, 0.35F));
			flatRing(buffer, matrix, 0.05F, Math.max(0.0F, radius - 0.5F * effect.scale), radius, withAlpha(0.0F, color), edgeColor);
			flatRing(buffer, matrix, 0.05F, radius, radius + 0.25F, edgeColor, withAlpha(0.0F, color));
			cylinderWall(buffer, matrix, radius, 0.05F, 1.6F * effect.scale * (1.0F - pulseProgress), edgeColor, withAlpha(0.0F, color));
			float columnAlpha = 1.0F - clamp01(pulseProgress / 0.25F);
			column(buffer, matrix, 0.4F * effect.scale, 0.0F, 3.5F * effect.scale, withAlpha(columnAlpha, lighten(color, 0.6F)), withAlpha(0.0F, color));
		} else {
			float implodeProgress = progress / implodeEnd;

			for (int ring = 0; ring < 3; ++ring) {
				float ringProgress = clamp01(implodeProgress * 1.3F - (float)ring * 0.15F);
				float radius = (4.2F - 3.9F * easeInQuad(ringProgress)) * effect.scale;
				float alpha = (float)Math.sin(Math.PI * (double)ringProgress) * 0.8F;
				flatRing(buffer, matrix, 0.05F + (float)ring * 0.02F, Math.max(0.0F, radius - 0.12F), radius, withAlpha(0.0F, color), withAlpha(alpha, lighten(color, 0.4F)));
				flatRing(buffer, matrix, 0.05F + (float)ring * 0.02F, radius, radius + 0.12F, withAlpha(alpha, lighten(color, 0.4F)), withAlpha(0.0F, color));
			}

			column(buffer, matrix, 0.15F + 0.2F * implodeProgress, 0.0F, effect.height * implodeProgress, withAlpha(0.6F * implodeProgress, color), withAlpha(0.0F, color));
		}
	}

	/** Floating "+damage" number with a "SMASH" caption above the target. */
	private static void renderDamageNumber(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float progress, Quaternionf cameraRotation) {
		TextRenderer textRenderer = MinecraftClient.getInstance().textRenderer;
		float elapsedMs = progress * (float)effect.durationMs();
		float pop = elapsedMs < 160.0F ? 1.8F - 0.8F * easeOutCubic(elapsedMs / 160.0F) : 1.0F;
		float alpha = progress > 0.7F ? 1.0F - (progress - 0.7F) / 0.3F : 1.0F;
		matrices.push();
		matrices.translate(0.0F, effect.height + 0.6F + 0.8F * easeOutCubic(progress), 0.0F);
		matrices.multiply(cameraRotation);
		float textScale = 0.05F * pop * (0.85F + 0.25F * effect.scale);
		matrices.scale(textScale, -textScale, textScale);
		int color = effect.damage < 12.0F ? 0xFFE45A : (effect.damage < 22.0F ? 0xFF9A2A : 0xFF3A3A);
		String damageText = (double)effect.damage == Math.floor((double)effect.damage) ? String.valueOf((int)effect.damage) : String.format(Locale.ROOT, "%.1f", effect.damage);
		drawCenteredText(textRenderer, matrices, consumers, Text.literal("+" + damageText).formatted(Formatting.BOLD), 0.0F, color, alpha);
		matrices.scale(0.5F, 0.5F, 0.5F);
		drawCenteredText(textRenderer, matrices, consumers, Text.literal("SMASH").formatted(Formatting.BOLD), 20.0F, 0xFFFFFF, alpha);
		matrices.pop();
	}

	/** Draws {@code text} horizontally centred at {@code y} with a darkened drop shadow, visible through walls. */
	private static void drawCenteredText(TextRenderer textRenderer, MatrixStack matrices, VertexConsumerProvider consumers, Text text, float y, int rgb, float alpha) {
		int alphaByte = Math.max(5, Math.round(alpha * 255.0F));
		float x = (float)(-textRenderer.getWidth(text)) / 2.0F;
		textRenderer.draw(text, x + 1.0F, y + 1.0F, Math.max(5, alphaByte / 2) << 24 | rgb >> 2 & 0x3F3F3F, false, matrices.peek().getPositionMatrix(), consumers, TextLayerType.SEE_THROUGH, 0, 0xF000F0);
		matrices.push();
		matrices.translate(0.0F, 0.0F, -0.02F);
		textRenderer.draw(text, x, y, alphaByte << 24 | rgb, false, matrices.peek().getPositionMatrix(), consumers, TextLayerType.SEE_THROUGH, 0, 0xF000F0);
		matrices.pop();
	}

	/** Flat line segment on the XZ plane at height {@code y}, from (x1, z1) to (x2, z2). */
	private static void groundLine(VertexConsumer buffer, Matrix4f matrix, float x1, float z1, float x2, float z2, float halfWidth, float y, int color) {
		float dx = x2 - x1;
		float dz = z2 - z1;
		float length = (float)Math.sqrt((double)(dx * dx + dz * dz));
		if (!(length < 1.0E-4F)) {
			float offsetX = -dz / length * halfWidth;
			float offsetZ = dx / length * halfWidth;
			quad(buffer, matrix, x1 + offsetX, y, z1 + offsetZ, color, x1 - offsetX, y, z1 - offsetZ, color, x2 - offsetX, y, z2 - offsetZ, color, x2 + offsetX, y, z2 + offsetZ, color);
		}
	}

	/**
	 * Tapered ray from (x, y, z) along {@code direction} (fading to transparent at the tip),
	 * plus a short stub (15% length) pointing backwards.
	 */
	private static void spike(VertexConsumer buffer, Matrix4f matrix, float x, float y, float z, Vector3f direction, Vector3f side, float length, float halfWidth, int color) {
		int tipColor = color & 0xFFFFFF;
		quad(buffer, matrix, x + side.x * halfWidth, y + side.y * halfWidth, z + side.z * halfWidth, color, x - side.x * halfWidth, y - side.y * halfWidth, z - side.z * halfWidth, color, x + direction.x * length, y + direction.y * length, z + direction.z * length, tipColor, x + direction.x * length, y + direction.y * length, z + direction.z * length, tipColor);
		quad(buffer, matrix, x + side.x * halfWidth, y + side.y * halfWidth, z + side.z * halfWidth, color, x - side.x * halfWidth, y - side.y * halfWidth, z - side.z * halfWidth, color, x - direction.x * length * 0.15F, y - direction.y * length * 0.15F, z - direction.z * length * 0.15F, tipColor, x - direction.x * length * 0.15F, y - direction.y * length * 0.15F, z - direction.z * length * 0.15F, tipColor);
	}

	/** Disc in the plane spanned by {@code right}/{@code up} (camera-facing when given camera axes), 20 segments. */
	private static void billboardDisc(VertexConsumer buffer, Matrix4f matrix, float x, float y, float z, Vector3f right, Vector3f up, float radius, int centerColor, int edgeColor) {
		int segments = 20;

		for (int i = 0; i < segments; ++i) {
			double angle0 = (Math.PI * 2.0) * (double)i / (double)segments;
			double angle1 = (Math.PI * 2.0) * (double)(i + 1) / (double)segments;
			float cos0 = (float)Math.cos(angle0) * radius;
			float sin0 = (float)Math.sin(angle0) * radius;
			float cos1 = (float)Math.cos(angle1) * radius;
			float sin1 = (float)Math.sin(angle1) * radius;
			quad(buffer, matrix, x, y, z, centerColor, x, y, z, centerColor, x + right.x * cos1 + up.x * sin1, y + right.y * cos1 + up.y * sin1, z + right.z * cos1 + up.z * sin1, edgeColor, x + right.x * cos0 + up.x * sin0, y + right.y * cos0 + up.y * sin0, z + right.z * cos0 + up.z * sin0, edgeColor);
		}

	}

	/** Horizontal annulus at height {@code y}, 48 segments, colour blended from inner to outer edge. */
	private static void flatRing(VertexConsumer buffer, Matrix4f matrix, float y, float innerRadius, float outerRadius, int innerColor, int outerColor) {
		int segments = 48;

		for (int i = 0; i < segments; ++i) {
			double angle0 = (Math.PI * 2.0) * (double)i / (double)segments;
			double angle1 = (Math.PI * 2.0) * (double)(i + 1) / (double)segments;
			float cos0 = (float)Math.cos(angle0);
			float sin0 = (float)Math.sin(angle0);
			float cos1 = (float)Math.cos(angle1);
			float sin1 = (float)Math.sin(angle1);
			quad(buffer, matrix, cos0 * innerRadius, y, sin0 * innerRadius, innerColor, cos1 * innerRadius, y, sin1 * innerRadius, innerColor, cos1 * outerRadius, y, sin1 * outerRadius, outerColor, cos0 * outerRadius, y, sin0 * outerRadius, outerColor);
		}

	}

	/** Vertical cylinder wall (48 segments) from {@code bottomY} to {@code topY}. */
	private static void cylinderWall(VertexConsumer buffer, Matrix4f matrix, float radius, float bottomY, float topY, int bottomColor, int topColor) {
		int segments = 48;

		for (int i = 0; i < segments; ++i) {
			double angle0 = (Math.PI * 2.0) * (double)i / (double)segments;
			double angle1 = (Math.PI * 2.0) * (double)(i + 1) / (double)segments;
			float x0 = (float)Math.cos(angle0) * radius;
			float z0 = (float)Math.sin(angle0) * radius;
			float x1 = (float)Math.cos(angle1) * radius;
			float z1 = (float)Math.sin(angle1) * radius;
			quad(buffer, matrix, x0, bottomY, z0, bottomColor, x1, bottomY, z1, bottomColor, x1, topY, z1, topColor, x0, topY, z0, topColor);
		}

	}

	/** Low-poly (12 segment) vertical cylinder wall, used for beams / columns. */
	private static void column(VertexConsumer buffer, Matrix4f matrix, float radius, float bottomY, float topY, int bottomColor, int topColor) {
		int segments = 12;

		for (int i = 0; i < segments; ++i) {
			double angle0 = (Math.PI * 2.0) * (double)i / (double)segments;
			double angle1 = (Math.PI * 2.0) * (double)(i + 1) / (double)segments;
			float x0 = (float)Math.cos(angle0) * radius;
			float z0 = (float)Math.sin(angle0) * radius;
			float x1 = (float)Math.cos(angle1) * radius;
			float z1 = (float)Math.sin(angle1) * radius;
			quad(buffer, matrix, x0, bottomY, z0, bottomColor, x1, bottomY, z1, bottomColor, x1, topY, z1, topColor, x0, topY, z0, topColor);
		}

	}

	/** Axis-aligned box centred on the origin; sides shaded 80%, bottom 55%, top full colour. */
	private static void cube(VertexConsumer buffer, Matrix4f matrix, float halfX, float halfY, float halfZ, int color) {
		int sideColor = shade(color, 0.8F);
		int bottomColor = shade(color, 0.55F);
		quad(buffer, matrix, -halfX, -halfY, -halfZ, sideColor, halfX, -halfY, -halfZ, sideColor, halfX, halfY, -halfZ, sideColor, -halfX, halfY, -halfZ, sideColor);
		quad(buffer, matrix, -halfX, -halfY, halfZ, sideColor, halfX, -halfY, halfZ, sideColor, halfX, halfY, halfZ, sideColor, -halfX, halfY, halfZ, sideColor);
		quad(buffer, matrix, -halfX, -halfY, -halfZ, sideColor, -halfX, -halfY, halfZ, sideColor, -halfX, halfY, halfZ, sideColor, -halfX, halfY, -halfZ, sideColor);
		quad(buffer, matrix, halfX, -halfY, -halfZ, sideColor, halfX, -halfY, halfZ, sideColor, halfX, halfY, halfZ, sideColor, halfX, halfY, -halfZ, sideColor);
		quad(buffer, matrix, -halfX, halfY, -halfZ, color, halfX, halfY, -halfZ, color, halfX, halfY, halfZ, color, -halfX, halfY, halfZ, color);
		quad(buffer, matrix, -halfX, -halfY, -halfZ, bottomColor, halfX, -halfY, -halfZ, bottomColor, halfX, -halfY, halfZ, bottomColor, -halfX, -halfY, halfZ, bottomColor);
	}

	/** Multiplies the RGB channels by {@code factor}, keeping alpha. */
	private static int shade(int argb, float factor) {
		int red = Math.round((float)(argb >> 16 & 255) * factor);
		int green = Math.round((float)(argb >> 8 & 255) * factor);
		int blue = Math.round((float)(argb & 255) * factor);
		return argb & 0xFF000000 | red << 16 | green << 8 | blue;
	}

	/** Emits a double-sided quad (front face, then the same corners in reverse order). */
	private static void quad(VertexConsumer buffer, Matrix4f matrix, float x1, float y1, float z1, int color1, float x2, float y2, float z2, int color2, float x3, float y3, float z3, int color3, float x4, float y4, float z4, int color4) {
		buffer.vertex(matrix, x1, y1, z1).color(color1);
		buffer.vertex(matrix, x2, y2, z2).color(color2);
		buffer.vertex(matrix, x3, y3, z3).color(color3);
		buffer.vertex(matrix, x4, y4, z4).color(color4);
		buffer.vertex(matrix, x4, y4, z4).color(color4);
		buffer.vertex(matrix, x3, y3, z3).color(color3);
		buffer.vertex(matrix, x2, y2, z2).color(color2);
		buffer.vertex(matrix, x1, y1, z1).color(color1);
	}

	/** Time until a body launched upwards at {@code upwardVelocity} from {@code height} hits y = 0. */
	private static float landingTime(float height, float upwardVelocity, float gravity) {
		return (float)(((double)upwardVelocity + Math.sqrt((double)(upwardVelocity * upwardVelocity + 2.0F * gravity * height))) / (double)gravity);
	}

	/** Combines an alpha in [0, 1] (clamped) with the RGB part of {@code rgb}. */
	private static int withAlpha(float alpha, int rgb) {
		int alphaByte = Math.round(Math.max(0.0F, Math.min(1.0F, alpha)) * 255.0F);
		return alphaByte << 24 | rgb & 0xFFFFFF;
	}

	/** Blends each RGB channel towards white by {@code amount}; the result has no alpha. */
	private static int lighten(int rgb, float amount) {
		int red = rgb >> 16 & 255;
		int green = rgb >> 8 & 255;
		int blue = rgb & 255;
		red += Math.round((float)(255 - red) * amount);
		green += Math.round((float)(255 - green) * amount);
		blue += Math.round((float)(255 - blue) * amount);
		return red << 16 | green << 8 | blue;
	}

	/** Linear RGB interpolation from {@code from} to {@code to}; the result has no alpha. */
	private static int lerpRgb(int from, int to, float delta) {
		int red = Math.round((float)(from >> 16 & 255) + (float)((to >> 16 & 255) - (from >> 16 & 255)) * delta);
		int green = Math.round((float)(from >> 8 & 255) + (float)((to >> 8 & 255) - (from >> 8 & 255)) * delta);
		int blue = Math.round((float)(from & 255) + (float)((to & 255) - (from & 255)) * delta);
		return red << 16 | green << 8 | blue;
	}

	private static float easeOutCubic(float t) {
		float inverse = 1.0F - clamp01(t);
		return 1.0F - inverse * inverse * inverse;
	}

	private static float easeInQuad(float t) {
		float clamped = clamp01(t);
		return clamped * clamped;
	}

	private static float clamp01(float value) {
		return Math.max(0.0F, Math.min(1.0F, value));
	}

	/** One running mace effect instance. */
	static final class ActiveEffect {
		final String id;
		final double x;
		final double y;
		final double z;
		final long startTimeMs = System.currentTimeMillis();
		/** Size multiplier derived from fall distance, 0.4 .. 1.6. */
		final float scale;
		/** Estimated smash bonus damage (shown by the "damage" effect). */
		final float damage;
		/** Height of the hit entity. */
		final float height;
		/** Effect colour, RGB without alpha. */
		final int color;
		/** Per-effect random particle parameters (cracks, debris, speed lines, embers, shards). */
		final float[][] particles;

		ActiveEffect(String id, Vec3d pos, double fallDistance, float height, int color) {
			this.id = id;
			this.x = pos.x;
			this.y = pos.y;
			this.z = pos.z;
			this.scale = (float)Math.max(0.4, Math.min(1.6, fallDistance / 8.0));
			this.damage = MaceEffects.smashBonusDamage(fallDistance);
			this.height = height;
			this.color = color;
			this.particles = this.createParticles();
		}

		long durationMs() {
			return switch (this.id) {
				case "ring" -> 1200L;
				case "crater" -> 1900L;
				case "lightning" -> 700L;
				case "anime" -> 650L;
				case "meteor" -> 1500L;
				case "shatter" -> 1500L;
				case "gravity" -> 1300L;
				default -> 1700L;
			};
		}

		/**
		 * Rolls the random particle parameters for this effect type. Layouts:
		 * <ul>
		 * <li>ring: {angle, length, jitterSeed}</li>
		 * <li>crater: {x, y, z, velX, velY, velZ, size, colorPick, spin}</li>
		 * <li>anime: {angle, length, width, delay}</li>
		 * <li>meteor / shatter: {dirX, dirY, dirZ, speed, size, spinDegPerSec, spinOffset}</li>
		 * </ul>
		 */
		float[][] createParticles() {
			int count = switch (this.id) {
				case "ring" -> 14;
				case "crater" -> 34;
				case "anime" -> 26;
				case "meteor" -> 40;
				case "shatter" -> 30;
				default -> 0;
			};
			float[][] result = new float[count][];

			for (int i = 0; i < count; ++i) {
				double angle = MaceEffects.RANDOM.nextDouble() * Math.PI * 2.0;
				result[i] = switch (this.id) {
					case "ring" -> new float[]{(float)((double)i * Math.PI * 2.0 / (double)count + MaceEffects.RANDOM.nextGaussian() * 0.15), 2.0F + MaceEffects.RANDOM.nextFloat() * 2.2F, MaceEffects.RANDOM.nextFloat() * 100.0F};
					case "crater" -> {
						double outwardSpeed = 1.5 + MaceEffects.RANDOM.nextDouble() * 3.5;
						yield new float[]{(float)(Math.cos(angle) * 0.5), 0.05F, (float)(Math.sin(angle) * 0.5), (float)(Math.cos(angle) * outwardSpeed), (float)(3.5 + MaceEffects.RANDOM.nextDouble() * 4.5), (float)(Math.sin(angle) * outwardSpeed), 0.1F + MaceEffects.RANDOM.nextFloat() * 0.16F, MaceEffects.RANDOM.nextFloat(), (float)(MaceEffects.RANDOM.nextGaussian() * 600.0)};
					}
					case "anime" -> new float[]{(float)angle, 1.2F + MaceEffects.RANDOM.nextFloat() * 1.6F, 0.02F + MaceEffects.RANDOM.nextFloat() * 0.05F, MaceEffects.RANDOM.nextFloat() * 0.25F};
					case "meteor", "shatter" -> {
						Vector3f direction = new Vector3f((float)MaceEffects.RANDOM.nextGaussian(), Math.abs((float)MaceEffects.RANDOM.nextGaussian()) + 0.3F, (float)MaceEffects.RANDOM.nextGaussian()).normalize();
						yield new float[]{direction.x, direction.y, direction.z, 3.0F + MaceEffects.RANDOM.nextFloat() * 4.0F, 0.05F + MaceEffects.RANDOM.nextFloat() * 0.12F, (float)(MaceEffects.RANDOM.nextGaussian() * 720.0), MaceEffects.RANDOM.nextFloat() * 6.28F};
					}
					default -> new float[0];
				};
			}

			return result;
		}
	}
}
