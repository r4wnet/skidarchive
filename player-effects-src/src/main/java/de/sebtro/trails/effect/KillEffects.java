package de.sebtro.trails.effect;

import de.sebtro.trails.TrailsClient;
import de.sebtro.trails.mixin.ParticleManagerInvoker;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.font.TextRenderer.TextLayerType;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.DefaultSkinHelper;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LightningEntity;
import net.minecraft.entity.SpawnReason;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerSkinType;
import net.minecraft.entity.player.SkinTextures;
import net.minecraft.item.Items;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.random.Random;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Client-side kill effects: when another player dies (and the kill can be attributed to the
 * local player), a cosmetic effect is played at the death position.
 *
 * <p>Kill attribution works from several signals: recent melee attacks by the local player,
 * recent explosives (end crystals / respawn anchors) placed nearby, and the death chat message.
 * Lightning is a real (cosmetic, client-only) lightning entity; every other effect is rendered
 * manually in {@link WorldRenderEvents#AFTER_ENTITIES}.
 */
public final class KillEffects {
	/** Effect id / display name pairs, in the order shown in the settings screen. */
	public static final String[][] EFFECTS = new String[][]{{"lightning", "Lightning"}, {"shockwave", "Shockwave"}, {"pillar", "Light Pillar"}, {"popup", "Kill Popup"}, {"soul", "Soul Rise"}, {"ufo", "UFO"}, {"blackhole", "Black Hole"}, {"meteor", "Meteor"}, {"grave", "Gravestone"}, {"snap", "Snap"}, {"rocket", "Rocket"}, {"anvil", "Anvil"}, {"tornado", "Tornado"}, {"freeze", "Freeze"}};
	/** How long a hit by the local player still counts as "their" kill. */
	private static final long ATTACK_MEMORY_MS = 5000L;
	/** Entity id -> time the local player last attacked it. */
	private static final Map<Integer, Long> LAST_ATTACK_BY_ID = new HashMap<>();
	/** Player name -> time the local player last attacked them. */
	private static final Map<String, Long> LAST_ATTACK_BY_NAME = new HashMap<>();
	/** Time the local player last used a respawn anchor. */
	private static long lastAnchorUseMs;
	/** Minimum time between two effects for the same victim. */
	private static final long EFFECT_COOLDOWN_MS = 3000L;
	/** Cosmetic lightning entities whose thunder sound is muted by a mixin. */
	public static final Set<Entity> SILENT_LIGHTNING = Collections.newSetFromMap(new WeakHashMap<>());
	/** Ids for the client-only lightning entities (counts down, far away from real ids). */
	private static int nextFakeEntityId = -1000000;
	private static volatile long lastExplosiveMs;
	private static volatile Vec3d lastExplosivePos;
	/** How long an explosive placed by the local player can be credited with a kill. */
	private static final long EXPLOSIVE_WINDOW_MS = 5000L;
	/** Squared radius (14 blocks) around the explosive in which deaths count. */
	private static final double EXPLOSIVE_RADIUS_SQ = 196.0;
	/** Current kill streak of the local player (reset on own death). */
	private static int currentStreak;
	/** Victim id (or negative name hash) -> time of the last effect played for them. */
	private static final Map<Integer, Long> LAST_EFFECT_BY_VICTIM = new HashMap<>();
	/** Recent positions of nearby players, newest last; used to undo respawn teleports. */
	private static final Map<String, ArrayDeque<Vec3d>> RECENT_POSITIONS = new HashMap<>();
	private static final int POSITION_HISTORY = 6;
	/** Last known skin of nearby players, by name. */
	private static final Map<String, Skin> SKINS = new HashMap<>();
	/** Pending lightning spark bursts: {x, y, z, ticksLeft}. */
	private static final List<double[]> LIGHTNING_SPARKS = new ArrayList<>();
	private static final int LIGHTNING_SPARK_TICKS = 10;
	/** Fallback for untranslated death messages: "victim was ... by killer". */
	private static final Pattern DEATH_MESSAGE_PATTERN = Pattern.compile("^(\\w{1,16}) (?:was|got|has been) .* by (\\w{1,16})");
	/** Effects currently being rendered. */
	private static final List<ActiveEffect> ACTIVE = new ArrayList<>();

	private static final int FULL_BRIGHT = 0xF000F0;

	private static void markExplosive(Vec3d pos) {
		lastExplosivePos = pos;
		lastExplosiveMs = System.currentTimeMillis();
	}

	private static boolean isNearRecentExplosive(Vec3d pos) {
		Vec3d explosive = lastExplosivePos;
		return explosive != null && pos != null && System.currentTimeMillis() - lastExplosiveMs <= EXPLOSIVE_WINDOW_MS && explosive.squaredDistanceTo(pos) <= EXPLOSIVE_RADIUS_SQ;
	}

	private KillEffects() {
	}

	public static boolean isEffect(String id) {
		for (String[] effect : EFFECTS) {
			if (effect[0].equals(id)) {
				return true;
			}
		}

		return false;
	}

	/** Called when the local player attacks an entity. */
	public static void onAttack(Entity target) {
		if (target instanceof EndCrystalEntity) {
			markExplosive(target.getEntityPos());
		}

		if (LAST_ATTACK_BY_ID.size() > 128) {
			LAST_ATTACK_BY_ID.clear();
		}

		LAST_ATTACK_BY_ID.put(target.getId(), System.currentTimeMillis());
		if (target instanceof PlayerEntity player) {
			if (LAST_ATTACK_BY_NAME.size() > 128) {
				LAST_ATTACK_BY_NAME.clear();
			}

			LAST_ATTACK_BY_NAME.put(player.getName().getString(), System.currentTimeMillis());
		}
	}

	/** Called when an entity dies on the client; plays the kill effect for other players. */
	public static void onDeath(Entity entity) {
		EffectSelection.refresh();
		MinecraftClient client = MinecraftClient.getInstance();
		if (entity instanceof PlayerEntity player && entity != client.player) {
			Long lastAttack = LAST_ATTACK_BY_ID.get(entity.getId());
			if (isEffect(EffectSelection.killEffectId())) {
				boolean ownKill = lastAttack != null && System.currentTimeMillis() - lastAttack <= ATTACK_MEMORY_MS;
				if (!ownKill && isNearRecentExplosive(entity.getEntityPos())) {
					ownKill = true;
				}

				if (!EffectSelection.onlyOwnKills() || ownKill) {
					long now = System.currentTimeMillis();
					Long lastEffect = LAST_EFFECT_BY_VICTIM.get(entity.getId());
					if (lastEffect == null || now - lastEffect >= EFFECT_COOLDOWN_MS) {
						if (LAST_EFFECT_BY_VICTIM.size() > 64) {
							LAST_EFFECT_BY_VICTIM.clear();
						}

						LAST_EFFECT_BY_VICTIM.put(entity.getId(), now);
						Vec3d pos = new Vec3d(entity.getX(), entity.getY(), entity.getZ());
						String name = entity.getName().getString();
						Skin skin = skinOf(player);
						if (skin != null) {
							SKINS.put(name, skin);
						}

						Vec3d deathPos = deathPosition(name, pos);
						if (ownKill) {
							++currentStreak;
						}

						if (isEffect(EffectSelection.killEffectId())) {
							spawn(EffectSelection.killEffectId(), deathPos, name, ownKill ? currentStreak : 0);
						}
					}
				}
			}
		}
	}

	/**
	 * Where the player most likely died: if their recorded positions jumped by more than
	 * 3 blocks during the last few ticks (respawn teleport), the position before the jump.
	 */
	private static Vec3d deathPosition(String name, Vec3d fallback) {
		ArrayDeque<Vec3d> history = RECENT_POSITIONS.get(name);
		if (history != null && !history.isEmpty()) {
			Vec3d[] positions = history.toArray(new Vec3d[0]);
			Vec3d settled = positions[positions.length - 1];

			for (int i = positions.length - 1; i > 0 && i >= positions.length - 4; --i) {
				if (positions[i].squaredDistanceTo(positions[i - 1]) > 9.0) {
					return positions[i - 1];
				}

				settled = positions[i - 1];
			}

			return fallback != null && !(fallback.squaredDistanceTo(settled) > 9.0) ? fallback : settled;
		} else {
			return fallback;
		}
	}

	/** Records positions and skins of players within 64 blocks, once per tick. */
	private static void trackPlayers(MinecraftClient client) {
		Set<String> seen = new HashSet<>();

		for (PlayerEntity player : client.world.getPlayers()) {
			if (player != client.player && !(player.squaredDistanceTo(client.player) > 4096.0)) {
				String name = player.getName().getString();
				seen.add(name);
				Skin skin = skinOf(player);
				if (skin != null) {
					SKINS.put(name, skin);
				}

				ArrayDeque<Vec3d> history = RECENT_POSITIONS.computeIfAbsent(name, key -> new ArrayDeque<>());
				history.addLast(new Vec3d(player.getX(), player.getY(), player.getZ()));

				while (history.size() > POSITION_HISTORY) {
					history.removeFirst();
				}
			}
		}

		if (RECENT_POSITIONS.size() > 64) {
			RECENT_POSITIONS.keySet().retainAll(seen);
		}

		if (SKINS.size() > 64) {
			SKINS.keySet().retainAll(seen);
		}
	}

	private static Skin skinOf(PlayerEntity player) {
		if (player instanceof AbstractClientPlayerEntity clientPlayer) {
			return skinOf(clientPlayer.getSkin());
		} else {
			return null;
		}
	}

	private static Skin skinOf(SkinTextures textures) {
		return textures != null && textures.body() != null ? new Skin(textures.body().texturePath(), textures.model() == PlayerSkinType.SLIM) : null;
	}

	/** Plays the selected kill effect 3.5 blocks in front of the local player (settings preview). */
	public static void spawnTestDummy() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player != null) {
			Vec3d look = client.player.getRotationVec(1.0F);
			Vec3d pos = client.player.getEntityPos().add(look.x * 3.5, 0.0, look.z * 3.5);
			String effectId = isEffect(EffectSelection.killEffectId()) ? EffectSelection.killEffectId() : "shockwave";
			spawn(effectId, pos, "Test Dummy", Math.max(1, currentStreak + 1));
		}
	}

	/** How long the settings preview of the selected kill effect should run. */
	public static long previewDurationMs() {
		return isEffect(EffectSelection.killEffectId()) && !"lightning".equals(EffectSelection.killEffectId()) ? Math.max(2500L, new ActiveEffect(EffectSelection.killEffectId(), Vec3d.ZERO, "", 0, 0).durationMs() + 300L) : 2500L;
	}

	/** Parses death messages to attribute kills that were not seen directly (e.g. out of range). */
	private static void onGameMessage(Text message) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player != null && client.world != null) {
			String selfName = client.player.getName().getString();
			boolean killedBySelf = false;
			boolean killedByOther = false;
			String victim;
			if (message.getContent() instanceof TranslatableTextContent translatable && translatable.getKey().startsWith("death.")) {
				Object[] args = translatable.getArgs();
				if (args.length == 0) {
					return;
				}

				victim = argToString(args[0]);

				for (int i = 1; i < args.length; ++i) {
					String arg = argToString(args[i]);
					if (arg.equals(selfName)) {
						killedBySelf = true;
					} else if (i == 1 && !arg.isEmpty() && !arg.startsWith("[")) {
						killedByOther = true;
					}
				}
			} else {
				String plain = message.getString();
				Matcher matcher = DEATH_MESSAGE_PATTERN.matcher(plain);
				if (!matcher.find()) {
					return;
				}

				victim = matcher.group(1);
				killedBySelf = matcher.group(2).equals(selfName);
				killedByOther = !killedBySelf;
			}

			if (victim != null) {
				if (victim.equals(selfName)) {
					currentStreak = 0;
				} else {
					if (!killedBySelf && !killedByOther) {
						// Environmental death: credit it if we hit them, blew something up next to them
						// or just used a respawn anchor near them.
						long now = System.currentTimeMillis();
						Long lastAttack = LAST_ATTACK_BY_NAME.get(victim);
						if (lastAttack != null && now - lastAttack <= ATTACK_MEMORY_MS) {
							killedBySelf = true;
						} else if (isNearRecentExplosive(deathPosition(victim, null))) {
							killedBySelf = true;
						} else if (now - lastAnchorUseMs <= 3000L) {
							Vec3d pos = deathPosition(victim, null);
							killedBySelf = pos != null && pos.squaredDistanceTo(client.player.getEntityPos()) < 144.0;
						}
					}

					for (PlayerEntity player : client.world.getPlayers()) {
						if (player.getName().getString().equals(victim)) {
							Long lastAttack = LAST_ATTACK_BY_ID.get(player.getId());
							if (killedBySelf && (lastAttack == null || System.currentTimeMillis() - lastAttack > ATTACK_MEMORY_MS)) {
								LAST_ATTACK_BY_ID.put(player.getId(), System.currentTimeMillis());
							}

							if (killedByOther) {
								LAST_ATTACK_BY_ID.remove(player.getId());
							}

							onDeath(player);
							return;
						}
					}

					// Victim is not loaded any more: use the last recorded position.
					if (RECENT_POSITIONS.containsKey(victim) && (killedBySelf || !EffectSelection.onlyOwnKills())) {
						Vec3d pos = deathPosition(victim, null);
						spawnForUnloadedVictim(-victim.hashCode(), pos, victim, killedBySelf);
					}
				}
			}
		}
	}

	private static String argToString(Object arg) {
		return arg instanceof Text text ? text.getString() : String.valueOf(arg);
	}

	private static void spawnForUnloadedVictim(int victimKey, Vec3d pos, String name, boolean ownKill) {
		EffectSelection.refresh();
		if (isEffect(EffectSelection.killEffectId())) {
			long now = System.currentTimeMillis();
			Long lastEffect = LAST_EFFECT_BY_VICTIM.get(victimKey);
			if (lastEffect == null || now - lastEffect >= EFFECT_COOLDOWN_MS) {
				LAST_EFFECT_BY_VICTIM.put(victimKey, now);
				if (ownKill) {
					++currentStreak;
				}

				if (isEffect(EffectSelection.killEffectId())) {
					spawn(EffectSelection.killEffectId(), pos, name, ownKill ? currentStreak : 0);
				}
			}
		}
	}

	public static void init() {
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (player == MinecraftClient.getInstance().player && hitResult != null && world.getBlockState(hitResult.getBlockPos()).isOf(Blocks.RESPAWN_ANCHOR)) {
				lastAnchorUseMs = System.currentTimeMillis();
				markExplosive(Vec3d.ofCenter(hitResult.getBlockPos()));
			} else if (player == MinecraftClient.getInstance().player && hitResult != null && player.getStackInHand(hand).isOf(Items.END_CRYSTAL)) {
				markExplosive(Vec3d.ofCenter(hitResult.getBlockPos()).add(0.0, 1.0, 0.0));
			}

			return ActionResult.PASS;
		});
		ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
			if (!overlay) {
				try {
					onGameMessage(message);
				} catch (RuntimeException e) {
					TrailsClient.LOGGER.warn("Kill effect: could not read a message: {}", e.toString());
				}
			}
		});
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			if (client.world != null && client.player != null) {
				trackPlayers(client);
				if (client.player.isDead()) {
					currentStreak = 0;
				}
			}

			if (!LIGHTNING_SPARKS.isEmpty()) {
				if (client.world == null) {
					LIGHTNING_SPARKS.clear();
				} else {
					Iterator<double[]> iterator = LIGHTNING_SPARKS.iterator();

					while (iterator.hasNext()) {
						double[] burst = iterator.next();
						int ticksLeft = (int) burst[3];
						spawnLightningSparks(burst[0], burst[1], burst[2], LIGHTNING_SPARK_TICKS - ticksLeft);
						if (ticksLeft <= 1) {
							iterator.remove();
						} else {
							burst[3] = ticksLeft - 1;
						}
					}
				}
			}
		});
		WorldRenderEvents.AFTER_ENTITIES.register(context -> {
			if (!ACTIVE.isEmpty()) {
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
					ACTIVE.clear();
				}
			}
		});
	}

	/**
	 * Starts a kill effect.
	 *
	 * @param killStreak the local player's kill streak including this kill, or 0 if the kill was
	 *                   not attributed to the local player
	 */
	public static void spawn(String effectId, Vec3d pos, String victimName, int killStreak) {
		MinecraftClient client = MinecraftClient.getInstance();
		ClientWorld world = client.world;
		if (world != null) {
			if ("lightning".equals(effectId)) {
				LightningEntity lightning = EntityType.LIGHTNING_BOLT.create(world, SpawnReason.TRIGGERED);
				if (lightning != null) {
					lightning.setId(nextFakeEntityId--);
					lightning.refreshPositionAfterTeleport(pos.x, pos.y, pos.z);
					lightning.setCosmetic(true);
					SILENT_LIGHTNING.add(lightning);
					world.addEntity(lightning);
				}

				spawnLightningSparks(pos.x, pos.y, pos.z, 0);
				LIGHTNING_SPARKS.add(new double[]{pos.x, pos.y, pos.z, 9.0});
			} else {
				if (ACTIVE.size() > 24) {
					ACTIVE.remove(0);
				}

				// NOTE: "shatter" has a renderer but is never spawned (and has no piece data).
				if (!"shatter".equals(effectId)) {
					ActiveEffect effect = new ActiveEffect(effectId, pos, victimName, killStreak, EffectSelection.killColor() & 0xFFFFFF);
					Skin skin = client.player != null && victimName.equals("Test Dummy") ? skinOf(client.player) : SKINS.get(victimName);
					if (skin == null && client.getNetworkHandler() != null) {
						PlayerListEntry entry = client.getNetworkHandler().getPlayerListEntry(victimName);
						if (entry != null) {
							skin = skinOf(entry.getSkinTextures());
						}
					}

					effect.skin = skin != null ? skin : skinOf(DefaultSkinHelper.getSteve());
					if (client.player != null) {
						effect.yaw = (float) Math.toDegrees(Math.atan2(-(client.player.getX() - pos.x), -(client.player.getZ() - pos.z)));
					}

					effect.initPieces(world.getRandom());
					ACTIVE.add(effect);
				}
			}
		}
	}

	/** Adds a particle that is always shown, regardless of the particle setting and distance. */
	private static void addParticle(ClientWorld world, ParticleEffect particle, double x, double y, double z, double velocityX, double velocityY, double velocityZ) {
		MinecraftClient client = MinecraftClient.getInstance();

		try {
			Particle created = ((ParticleManagerInvoker) client.particleManager).sebtroTrails$create(particle, x, y, z, velocityX, velocityY, velocityZ);
			if (created != null) {
				client.particleManager.addParticle(created);
				return;
			}
		} catch (RuntimeException ignored) {
			// fall back to the regular path below
		}

		world.addParticleClient(particle, true, true, x, y, z, velocityX, velocityY, velocityZ);
	}

	/** Electric sparks around a lightning strike; tick 0 is the big initial burst. */
	private static void spawnLightningSparks(double x, double y, double z, int tick) {
		ClientWorld world = MinecraftClient.getInstance().world;
		if (world != null) {
			Random random = world.getRandom();
			boolean firstTick = tick == 0;

			for (int i = 0; i < (firstTick ? 50 : 12); ++i) {
				addParticle(world, ParticleTypes.ELECTRIC_SPARK, x + random.nextGaussian() * 0.5, y + random.nextDouble() * 2.2, z + random.nextGaussian() * 0.5, random.nextGaussian() * 0.3, random.nextDouble() * 0.3, random.nextGaussian() * 0.3);
			}

			for (int i = 0; i < (firstTick ? 24 : 4); ++i) {
				addParticle(world, ParticleTypes.END_ROD, x + random.nextGaussian() * 0.4, y + random.nextDouble() * 2.0, z + random.nextGaussian() * 0.4, random.nextGaussian() * 0.05, random.nextDouble() * 0.08, random.nextGaussian() * 0.05);
			}
		}
	}

	private static void renderAll(MatrixStack matrices, VertexConsumerProvider consumers, Vec3d cameraPos, Quaternionf cameraRotation) {
		long now = System.currentTimeMillis();
		ACTIVE.removeIf(effect -> now - effect.startMs > effect.durationMs());

		for (ActiveEffect effect : ACTIVE) {
			float progress = (float) (now - effect.startMs) / (float) effect.durationMs();
			float elapsedMs = (float) (now - effect.startMs);
			matrices.push();
			matrices.translate(effect.x - cameraPos.x, effect.y - cameraPos.y, effect.z - cameraPos.z);
			switch (effect.id) {
				case "shockwave" -> renderShockwave(matrices, consumers, effect, elapsedMs);
				case "pillar" -> renderPillar(matrices, consumers, effect, progress);
				case "popup" -> renderPopup(matrices, consumers, effect, elapsedMs, cameraRotation);
				case "shatter" -> renderShatter(matrices, consumers, effect, elapsedMs / 1000.0F);
				case "ufo" -> renderUfo(matrices, consumers, effect, elapsedMs / 1000.0F, cameraRotation);
				case "blackhole" -> renderBlackHole(matrices, consumers, effect, elapsedMs / 1000.0F, cameraRotation);
				case "meteor" -> renderMeteor(matrices, consumers, effect, elapsedMs / 1000.0F);
				case "grave" -> renderGrave(matrices, consumers, effect, elapsedMs / 1000.0F, cameraRotation);
				case "snap" -> renderSnap(matrices, consumers, effect, elapsedMs / 1000.0F);
				case "rocket" -> renderRocket(matrices, consumers, effect, elapsedMs / 1000.0F, cameraRotation);
				case "anvil" -> renderAnvil(matrices, consumers, effect, elapsedMs / 1000.0F, cameraRotation);
				case "tornado" -> renderTornado(matrices, consumers, effect, elapsedMs / 1000.0F);
				case "freeze" -> renderFreeze(matrices, consumers, effect, elapsedMs / 1000.0F, cameraRotation);
				// "soul" (and anything unknown) ends up here
				default -> renderSoul(matrices, consumers, effect, progress, cameraRotation);
			}

			matrices.pop();
		}
	}

	/** Shockwave: two expanding glowing rings on the ground plus a short white flash. */
	private static void renderShockwave(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float elapsedMs) {
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.lightning());
		Matrix4f matrix = matrices.peek().getPositionMatrix();

		for (int ring = 0; ring < 2; ++ring) {
			float t = (elapsedMs - (float) (ring * 180)) / 900.0F;
			if (!(t <= 0.0F) && !(t >= 1.0F)) {
				float radius = 0.4F + (ring == 0 ? 5.0F : 3.6F) * easeOutCubic(t);
				float alpha = (float) Math.pow(1.0F - t, 1.4);
				float width = 0.18F + 0.5F * (1.0F - t);
				int edgeColor = withAlpha(alpha, ring == 0 ? effect.color : lighten(effect.color, 0.5F));
				int clearColor = withAlpha(0.0F, effect.color);
				flatRing(buffer, matrix, 0.03F, radius - width, radius, clearColor, edgeColor);
				flatRing(buffer, matrix, 0.03F, radius, radius + width * 0.6F, edgeColor, clearColor);
				ringWall(buffer, matrix, radius, 0.03F, 0.03F + 0.9F * (1.0F - t), edgeColor, clearColor);
			}
		}

		float flash = 1.0F - elapsedMs / 250.0F;
		if (flash > 0.0F) {
			flatRing(buffer, matrix, 0.04F, 0.0F, 1.6F, withAlpha(flash, 0xFFFFFF), withAlpha(0.0F, effect.color));
		}
	}

	/** Light pillar: a tall spinning beam of light shooting into the sky. */
	private static void renderPillar(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float progress) {
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.lightning());
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		float rise = easeOutCubic(Math.min(1.0F, progress / 0.12F));
		float height = 2.0F + 40.0F * rise;
		float alpha = progress < 0.25F ? 1.0F : 1.0F - (progress - 0.25F) / 0.75F;
		alpha *= alpha;
		float shrink = 1.0F - 0.6F * progress;
		matrices.push();
		matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(progress * 240.0F));
		matrix = matrices.peek().getPositionMatrix();
		cylinder(buffer, matrix, 0.9F * shrink, height, withAlpha(alpha * 0.25F, effect.color), withAlpha(0.0F, effect.color));
		cylinder(buffer, matrix, 0.45F * shrink, height, withAlpha(alpha * 0.7F, effect.color), withAlpha(0.0F, effect.color));
		cylinder(buffer, matrix, 0.16F * shrink, height, withAlpha(alpha, 0xFFFFFF), withAlpha(alpha * 0.2F, 0xFFFFFF));
		matrices.pop();
		matrix = matrices.peek().getPositionMatrix();
		flatRing(buffer, matrix, 0.03F, 0.0F, 1.8F * shrink, withAlpha(alpha * 0.8F, effect.color), withAlpha(0.0F, effect.color));
		if (progress < 0.35F) {
			float t = progress / 0.35F;
			float ringRadius = 0.5F + 2.5F * easeOutCubic(t);
			flatRing(buffer, matrix, 0.05F + t * 0.3F, ringRadius - 0.15F, ringRadius + 0.15F, withAlpha(1.0F - t, 0xFFFFFF), withAlpha(0.0F, effect.color));
		}
	}

	/** Kill popup: floating "KILL" / "+1 KILL" text with the victim name and the kill streak. */
	private static void renderPopup(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float elapsedMs, Quaternionf cameraRotation) {
		TextRenderer textRenderer = MinecraftClient.getInstance().textRenderer;
		float progress = elapsedMs / (float) effect.durationMs();
		float pop = elapsedMs < 180.0F ? 1.6F - 0.6F * easeOutCubic(elapsedMs / 180.0F) : 1.0F;
		float alpha = progress > 0.75F ? 1.0F - (progress - 0.75F) / 0.25F : Math.min(1.0F, elapsedMs / 120.0F);
		float height = 2.3F + 0.9F * easeOutCubic(progress);
		matrices.push();
		matrices.translate(0.0F, height, 0.0F);
		matrices.multiply(cameraRotation);
		float scale = 0.045F * pop;
		matrices.scale(scale, -scale, scale);
		MutableText title = Text.literal(effect.killStreak > 0 ? "+1 KILL" : "KILL").formatted(Formatting.BOLD);
		drawShadowedText(textRenderer, matrices, consumers, title, 0.0F, effect.color, alpha);
		matrices.scale(0.55F, 0.55F, 0.55F);
		drawShadowedText(textRenderer, matrices, consumers, Text.literal(effect.victimName), 20.0F, 0xFFFFFF, alpha);
		if (effect.killStreak >= 2) {
			MutableText streak = Text.literal(effect.killStreak + "x STREAK").formatted(Formatting.BOLD);
			drawShadowedText(textRenderer, matrices, consumers, streak, 32.0F, lighten(effect.color, 0.45F), alpha);
		}

		matrices.pop();
	}

	/** Draws centered, always-visible text with a darker drop shadow. */
	private static void drawShadowedText(TextRenderer textRenderer, MatrixStack matrices, VertexConsumerProvider consumers, Text text, float y, int color, float alpha) {
		int alphaByte = Math.max(5, Math.round(alpha * 255.0F));
		float x = (float) (-textRenderer.getWidth(text)) / 2.0F;
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		textRenderer.draw(text, x + 1.0F, y + 1.0F, Math.max(5, alphaByte / 2) << 24 | darken(color), false, matrix, consumers, TextLayerType.SEE_THROUGH, 0, FULL_BRIGHT);
		matrices.push();
		matrices.translate(0.0F, 0.0F, -0.02F);
		textRenderer.draw(text, x, y, alphaByte << 24 | color, false, matrices.peek().getPositionMatrix(), consumers, TextLayerType.SEE_THROUGH, 0, FULL_BRIGHT);
		matrices.pop();
	}

	/**
	 * Shatter: shards bouncing out of the body.
	 *
	 * <p>NOTE: unused leftover - "shatter" is not in {@link #EFFECTS}, {@link #spawn} refuses it and
	 * {@link ActiveEffect#initPieces} creates no shard data for it.
	 */
	private static void renderShatter(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds) {
		VertexConsumer solidBuffer = consumers.getBuffer(RenderLayers.debugQuads());
		VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
		float gravity = 16.0F;
		float fade = seconds > 1.9F ? 1.0F - (seconds - 1.9F) / 0.7F : 1.0F;

		for (float[] shard : effect.pieces) {
			float landTime = landingTime(shard[1], shard[4], gravity);
			float t = Math.min(seconds, landTime);
			float x = shard[0] + shard[3] * t * 0.6F;
			float z = shard[2] + shard[5] * t * 0.6F;
			float y = Math.max(0.0F, shard[1] + shard[4] * t - 0.5F * gravity * t * t);
			float size = shard[6] * (seconds > 1.9F ? fade : 1.0F);
			if (!(size <= 0.005F)) {
				int shardColor = shard[7] < 0.25F ? 0xFFFFFF : (shard[7] < 0.6F ? effect.color : darken(effect.color));
				matrices.push();
				matrices.translate(x, y + size / 2.0F, z);
				matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(shard[8] * t));
				matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(shard[8] * 0.7F * t));
				Matrix4f matrix = matrices.peek().getPositionMatrix();
				cube(solidBuffer, matrix, size / 2.0F, withAlpha(fade, shardColor));
				if (seconds < landTime) {
					cube(glowBuffer, matrix, size * 0.9F, withAlpha(0.25F * fade, effect.color));
				}

				matrices.pop();
			}
		}

		if (seconds < 0.3F) {
			Matrix4f matrix = matrices.peek().getPositionMatrix();
			float t = seconds / 0.3F;
			flatRing(glowBuffer, matrix, 0.03F, 0.0F, 1.2F + t * 1.5F, withAlpha(1.0F - t, 0xFFFFFF), withAlpha(0.0F, effect.color));
		}
	}

	/** Soul rise: a translucent glowing ghost of the player floats upwards, waving its arms. */
	private static void renderSoul(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float progress, Quaternionf cameraRotation) {
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.lightning());
		float rise = 3.2F * easeInQuad(progress);
		float alpha = progress < 0.1F ? progress / 0.1F : 1.0F - (progress - 0.1F) / 0.9F;
		float sway = (float) Math.sin((double) progress * Math.PI * 3.0) * 6.0F;
		Vector3f forward = new Vector3f(0.0F, 0.0F, -1.0F).rotate(cameraRotation);
		float cameraYaw = (float) Math.toDegrees(Math.atan2(forward.x, forward.z));
		matrices.push();
		matrices.translate(0.0F, rise, 0.0F);
		matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(cameraYaw + 180.0F + sway));
		float pixel = 0.05875F;
		int bodyColor = withAlpha(0.55F * alpha, effect.color);
		int glowColor = withAlpha(0.18F * alpha, lighten(effect.color, 0.4F));
		float armAngle = 20.0F + 110.0F * easeOutCubic(Math.min(1.0F, progress * 2.0F));
		drawGlowBox(matrices, buffer, 0.0F, 28.0F, 0.0F, 4.0F, 4.0F, 4.0F, pixel, bodyColor, glowColor);
		drawGlowBox(matrices, buffer, 0.0F, 18.0F, 0.0F, 4.0F, 6.0F, 2.0F, pixel, bodyColor, glowColor);
		drawGlowBox(matrices, buffer, -2.0F, 6.0F, 0.0F, 2.0F, 6.0F, 2.0F, pixel, bodyColor, glowColor);
		drawGlowBox(matrices, buffer, 2.0F, 6.0F, 0.0F, 2.0F, 6.0F, 2.0F, pixel, bodyColor, glowColor);

		for (int side = -1; side <= 1; side += 2) {
			matrices.push();
			matrices.translate((float) (side * 6) * pixel, 23.0F * pixel, 0.0F);
			matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) side * armAngle));
			drawGlowBox(matrices, buffer, 0.0F, -5.0F, 0.0F, 2.0F, 6.0F, 2.0F, pixel, bodyColor, glowColor);
			matrices.pop();
		}

		matrices.pop();
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		flatRing(buffer, matrix, 0.03F, 0.0F, 1.3F, withAlpha(0.6F * (1.0F - progress), effect.color), withAlpha(0.0F, effect.color));
	}

	/** A box (given in model pixels, centered at x/y/z with half extents) plus a slightly larger glow shell. */
	private static void drawGlowBox(MatrixStack matrices, VertexConsumer buffer, float x, float y, float z, float halfX, float halfY, float halfZ, float scale, int color, int glowColor) {
		matrices.push();
		matrices.translate(x * scale, y * scale, z * scale);
		Matrix4f matrix = matrices.peek().getPositionMatrix();
		cuboid(buffer, matrix, halfX * scale, halfY * scale, halfZ * scale, color);
		cuboid(buffer, matrix, (halfX + 0.6F) * scale, (halfY + 0.6F) * scale, (halfZ + 0.6F) * scale, glowColor);
		matrices.pop();
	}

	/** UFO: a flying saucer beams the spinning victim up and then flies off. */
	private static void renderUfo(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds, Quaternionf cameraRotation) {
		float hoverHeight = 5.5F;
		float ufoX;
		float ufoY;
		float tilt;
		if (seconds < 0.12F) {
			float arrive = easeOutCubic(seconds / 0.12F);
			ufoX = 0.0F;
			ufoY = hoverHeight + 2.5F * (1.0F - arrive);
			tilt = 0.0F;
		} else if (seconds < 2.3F) {
			ufoX = 0.0F;
			ufoY = hoverHeight + (float) Math.sin(seconds * 4.0F) * 0.12F;
			tilt = (float) Math.sin(seconds * 3.0F) * 4.0F;
		} else {
			float leave = easeInQuad((seconds - 2.3F) / 0.6F);
			ufoX = 16.0F * leave;
			ufoY = hoverHeight + 24.0F * leave;
			tilt = 30.0F * leave;
		}

		float beam = Math.min(clamp01((seconds - 0.04F) / 0.08F), clamp01((2.3F - seconds) / 0.2F));
		float abduction = clamp01((seconds - 0.05F) / 1.8F);
		if (abduction < 1.0F) {
			float eased = abduction * abduction * (3.0F - 2.0F * abduction);
			float scale = 1.0F - 0.65F * eased;
			matrices.push();
			matrices.translate(0.0F, (ufoY - 0.4F - 1.9F * scale) * eased, 0.0F);
			matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(cameraYaw(cameraRotation) + seconds * 200.0F));
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees((float) Math.sin(seconds * 5.0F) * 8.0F));
			matrices.scale(scale, scale, scale);
			drawPlayer(matrices, consumers, effect.skin, 25.0F + 130.0F * easeOutCubic(clamp01(seconds / 0.4F)));
			matrices.pop();
		}

		matrices.push();
		matrices.translate(ufoX, ufoY, 0.0F);
		matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(tilt));
		matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(seconds * 140.0F));
		// saucer hull, dome and alien
		VertexConsumer buffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));
		MatrixStack.Entry entry = matrices.peek();
		frustum(entry, buffer, -0.34F, 1.1F, -0.12F, 1.75F, 24, 0xFF4A525C, 0, 0xFF3A4048);
		frustum(entry, buffer, -0.12F, 1.75F, 0.06F, 2.4F, 24, 0xFF8D97A4, 0, 0);
		frustum(entry, buffer, 0.06F, 2.4F, 0.2F, 2.2F, 24, 0xFFA9B2BE, 0, 0);
		frustum(entry, buffer, 0.2F, 2.2F, 0.4F, 1.15F, 24, 0xFFC3CBD5, 0xFFB4BCC6, 0);
		box(entry, buffer, -0.17F, 0.4F, -0.15F, 0.17F, 0.72F, 0.15F, 0xFF7BD86B);
		box(entry, buffer, -0.13F, 0.53F, -0.165F, -0.03F, 0.61F, -0.14F, 0xFF101010);
		box(entry, buffer, 0.03F, 0.53F, -0.165F, 0.13F, 0.61F, -0.14F, 0xFF101010);
		// running rim lights, beam emitter and glass dome
		buffer = consumers.getBuffer(RenderLayers.entityTranslucentEmissive(EffectSelection.WHITE_TEXTURE));
		entry = matrices.peek();
		int lightPhase = (int) (seconds * 12.0F);

		for (int i = 0; i < 16; ++i) {
			double angle = (Math.PI * 2.0) * (double) i / 16.0;
			float lightX = (float) Math.cos(angle) * 2.42F;
			float lightZ = (float) Math.sin(angle) * 2.42F;
			int lightColor = (i + lightPhase) % 4 == 0 ? 0xFF000000 | lighten(effect.color, 0.25F) : 0xD0FFF0B0;
			box(entry, buffer, lightX - 0.08F, 0.02F, lightZ - 0.08F, lightX + 0.08F, 0.14F, lightZ + 0.08F, lightColor);
		}

		frustum(entry, buffer, -0.36F, 0.85F, -0.35F, 0.85F, 24, 0, 0, withAlpha(0.4F + 0.6F * beam, lighten(effect.color, 0.4F)));
		int domeColor = 0x8C9FE8FF;
		frustum(entry, buffer, 0.4F, 1.0F, 0.62F, 0.95F, 24, domeColor, 0, 0);
		frustum(entry, buffer, 0.62F, 0.95F, 0.82F, 0.75F, 24, domeColor, 0, 0);
		frustum(entry, buffer, 0.82F, 0.75F, 0.95F, 0.45F, 24, domeColor, domeColor, 0);
		matrices.pop();
		if (beam > 0.0F) {
			float flicker = beam * (0.85F + 0.15F * (float) Math.sin(seconds * 37.0F));
			float beamTop = ufoY - 0.35F;
			matrices.push();
			matrices.translate(ufoX, 0.0F, 0.0F);
			Matrix4f matrix = matrices.peek().getPositionMatrix();
			VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
			cone(glowBuffer, matrix, 1.7F, 0.75F, beamTop, withAlpha(0.35F * flicker, effect.color), withAlpha(0.12F * flicker, effect.color));
			cone(glowBuffer, matrix, 0.9F, 0.4F, beamTop, withAlpha(0.5F * flicker, lighten(effect.color, 0.5F)), withAlpha(0.2F * flicker, 0xFFFFFF));

			for (int i = 0; i < 4; ++i) {
				float t = (seconds * 0.9F + (float) i / 4.0F) % 1.0F;
				float ringRadius = 1.7F - 0.95F * t;
				flatRing(glowBuffer, matrix, t * beamTop, ringRadius - 0.1F, ringRadius + 0.06F, withAlpha(0.9F * flicker * (1.0F - t), 0xFFFFFF), withAlpha(0.0F, effect.color));
			}

			flatRing(glowBuffer, matrix, 0.03F, 0.0F, 2.2F, withAlpha(0.7F * flicker, effect.color), withAlpha(0.0F, effect.color));
			matrices.pop();
		}
	}

	/** Black hole: the victim is stretched and sucked into a black sphere with an accretion disk. */
	private static void renderBlackHole(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds, Quaternionf cameraRotation) {
		float centerY = 2.4F;
		float radius = seconds < 0.08F ? 0.8F * easeOutCubic(seconds / 0.08F) : (seconds < 2.1F ? 0.8F : 0.8F * (1.0F - easeInQuad((seconds - 2.1F) / 0.3F)));
		float suction = clamp01(seconds / 1.9F);
		if (suction < 1.0F) {
			float eased = easeInQuad(suction);
			float shrink = 1.0F - eased;
			matrices.push();
			matrices.translate(0.0F, 0.94F + (centerY - 0.94F) * eased, 0.0F);
			matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(cameraYaw(cameraRotation) + seconds * seconds * 260.0F));
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(eased * 70.0F));
			matrices.scale(shrink * (1.0F - 0.5F * eased), shrink * (1.0F + 2.2F * eased), shrink * (1.0F - 0.5F * eased));
			matrices.translate(0.0F, -0.94F, 0.0F);
			drawPlayer(matrices, consumers, effect.skin, 20.0F + 140.0F * eased);
			matrices.pop();
		}

		matrices.push();
		matrices.translate(0.0F, centerY, 0.0F);
		if (radius > 0.01F) {
			VertexConsumer solidBuffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));
			sphere(matrices.peek(), solidBuffer, radius, 0xFF000000);
			matrices.push();
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(18.0F));
			matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-seconds * 260.0F));
			VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
			accretionDisk(glowBuffer, matrices.peek().getPositionMatrix(), radius * 1.25F, radius * 3.4F, effect.color);
			matrices.pop();
			// camera-facing photon ring
			matrices.push();
			matrices.multiply(cameraRotation);
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(90.0F));
			Matrix4f matrix = matrices.peek().getPositionMatrix();
			flatRing(glowBuffer, matrix, 0.0F, radius * 0.98F, radius * 1.12F, withAlpha(0.9F, lighten(effect.color, 0.6F)), withAlpha(0.6F, effect.color));
			flatRing(glowBuffer, matrix, 0.0F, radius * 1.12F, radius * 1.9F, withAlpha(0.6F, effect.color), withAlpha(0.0F, effect.color));
			matrices.pop();
			if (seconds < 2.2F) {
				for (float[] mote : effect.pieces) {
					float t = (seconds * mote[3] + mote[4]) % 1.0F;
					float distance = mote[0] * (1.0F - t) * (1.0F - t) + radius;
					float angle = mote[1] + t * 7.0F;
					float alpha = Math.min(1.0F, t * 5.0F) * Math.min(1.0F, seconds * 5.0F) * Math.min(1.0F, (2.2F - seconds) * 3.0F);
					matrices.push();
					matrices.translate(Math.cos(angle) * (double) distance, (double) (mote[2] * (1.0F - t)), Math.sin(angle) * (double) distance);
					cube(glowBuffer, matrices.peek().getPositionMatrix(), mote[5] * (1.0F - 0.5F * t), withAlpha(alpha * 0.8F, lighten(effect.color, 0.2F + 0.6F * t)));
					matrices.pop();
				}
			}
		}

		if (seconds > 2.35F) {
			float t = clamp01((seconds - 2.35F) / 0.4F);
			VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
			float ringRadius = 0.3F + 3.2F * easeOutCubic(t);
			matrices.push();
			matrices.multiply(cameraRotation);
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(90.0F));
			Matrix4f matrix = matrices.peek().getPositionMatrix();
			flatRing(glowBuffer, matrix, 0.0F, ringRadius - 0.35F, ringRadius, withAlpha(0.0F, effect.color), withAlpha(1.0F - t, lighten(effect.color, 0.6F)));
			flatRing(glowBuffer, matrix, 0.0F, 0.0F, 0.2F + 1.5F * (1.0F - t), withAlpha(1.0F - t, 0xFFFFFF), withAlpha(0.0F, effect.color));
			matrices.pop();
		}

		matrices.pop();
	}

	/** Meteor: a burning rock slams into the victim, followed by a shockwave and flying debris. */
	private static void renderMeteor(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds) {
		float fallTime = 0.13F;
		float startX = 5.0F;
		float startHeight = 13.0F;
		float startZ = -4.0F;
		if (!(seconds < fallTime)) {
			float sinceImpact = seconds - fallTime;
			renderShockwave(matrices, consumers, effect, sinceImpact * 1000.0F);
			VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
			float fade = 1.0F - clamp01(sinceImpact / 1.9F);
			flatRing(glowBuffer, matrices.peek().getPositionMatrix(), 0.04F, 0.0F, 1.7F, withAlpha(0.8F * fade, 0xFF8A2A), withAlpha(0.0F, 0xFF3010));
			if (sinceImpact < 0.2F) {
				float t = sinceImpact / 0.2F;
				matrices.push();
				matrices.translate(0.0F, 0.6F, 0.0F);
				cube(glowBuffer, matrices.peek().getPositionMatrix(), 0.4F + 0.5F * easeOutCubic(t), withAlpha(0.6F * (1.0F - t) * (1.0F - t), 0xFFC050));
				matrices.pop();
			}

			VertexConsumer solidBuffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));

			for (float[] rock : effect.pieces) {
				float size = rock[6] * (sinceImpact > 1.4F ? Math.max(0.0F, 1.0F - (sinceImpact - 1.4F) / 0.6F) : 1.0F);
				if (size > 0.01F) {
					int rockColor = rock[7] < 0.3F ? 0xFFE8661E : (rock[7] < 0.65F ? 0xFF3A2A22 : 0xFF5A5048);
					drawDebrisCube(matrices, solidBuffer, rock, sinceImpact, 18.0F, size, rockColor);
				}
			}
		} else {
			// falling: fiery trail first, then the rock itself
			VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());

			for (int i = 12; i >= 1; --i) {
				float t = Math.max(0.0F, seconds - (float) i * 0.006F) / fallTime;
				float trail = (float) i / 12.0F;
				matrices.push();
				matrices.translate(startX * (1.0F - t), 0.5F + startHeight * (1.0F - t), startZ * (1.0F - t));
				cube(glowBuffer, matrices.peek().getPositionMatrix(), 0.55F * (1.0F - trail * 0.7F), withAlpha(0.75F * (1.0F - trail), lerpColor(0xFFE070, 0xFF3010, trail)));
				matrices.pop();
			}

			float t = seconds / fallTime;
			matrices.push();
			matrices.translate(startX * (1.0F - t), 0.5F + startHeight * (1.0F - t), startZ * (1.0F - t));
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(seconds * 500.0F));
			matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(seconds * 340.0F));
			VertexConsumer solidBuffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));
			MatrixStack.Entry entry = matrices.peek();
			box(entry, solidBuffer, -0.45F, -0.45F, -0.45F, 0.45F, 0.45F, 0.45F, 0xFF2E1E18);
			box(entry, solidBuffer, -0.3F, 0.4F, -0.35F, 0.25F, 0.55F, 0.2F, 0xFF3C2A20);
			box(entry, solidBuffer, -0.55F, -0.2F, -0.1F, -0.4F, 0.25F, 0.3F, 0xFF241812);
			box(entry, solidBuffer, 0.1F, -0.55F, -0.3F, 0.4F, -0.4F, 0.1F, 0xFFE8661E);
			glowBuffer = consumers.getBuffer(RenderLayers.lightning());
			cube(glowBuffer, matrices.peek().getPositionMatrix(), 0.62F, withAlpha(0.55F, 0xFF7A20));
			matrices.pop();
		}
	}

	/** Gravestone: a "R.I.P" stone with the victim's name rises from the ground while the soul leaves. */
	private static void renderGrave(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds, Quaternionf cameraRotation) {
		float rise = seconds < 0.15F ? easeOutCubic(seconds / 0.15F) : (seconds > 3.3F ? 1.0F - easeInQuad((seconds - 3.3F) / 0.6F) : 1.0F);
		float shake = seconds < 0.25F ? (float) Math.sin(seconds * 90.0F) * 0.04F * (1.0F - seconds / 0.25F) : 0.0F;
		if (seconds > 0.1F && seconds < 2.5F) {
			renderSoul(matrices, consumers, effect, (seconds - 0.1F) / 2.4F, cameraRotation);
		}

		if (seconds < 1.6F) {
			VertexConsumer solidBuffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));

			for (float[] clod : effect.pieces) {
				float size = clod[6] * (seconds > 1.0F ? Math.max(0.0F, 1.0F - (seconds - 1.0F) / 0.6F) : 1.0F);
				if (size > 0.01F) {
					int clodColor = clod[7] < 0.2F ? 0xFF5E8A3A : (clod[7] < 0.6F ? 0xFF6B4A2E : 0xFF4E3520);
					drawDebrisCube(matrices, solidBuffer, clod, seconds, 16.0F, size, clodColor);
				}
			}
		}

		matrices.push();
		matrices.translate(shake, -1.35F * (1.0F - rise), 0.0F);
		matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(effect.yaw));
		VertexConsumer stoneBuffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));
		MatrixStack.Entry entry = matrices.peek();
		int stoneColor = 0xFF9C9CA0;
		box(entry, stoneBuffer, -0.55F, 0.0F, -0.32F, 0.55F, 0.16F, 0.32F, 0xFF6E6E70);
		box(entry, stoneBuffer, -0.4F, 0.16F, -0.11F, 0.4F, 1.12F, 0.11F, stoneColor);
		box(entry, stoneBuffer, -0.33F, 1.12F, -0.11F, 0.33F, 1.22F, 0.11F, stoneColor);
		box(entry, stoneBuffer, -0.2F, 1.22F, -0.11F, 0.2F, 1.28F, 0.11F, stoneColor);
		box(entry, stoneBuffer, -0.41F, 0.16F, -0.125F, -0.16F, 0.3F, 0.0F, 0xFF5C7A36);
		box(entry, stoneBuffer, 0.18F, 0.16F, -0.125F, 0.41F, 0.22F, 0.0F, 0xFF4F6B2E);
		box(entry, stoneBuffer, -0.21F, 1.24F, -0.08F, 0.02F, 1.3F, 0.08F, 0xFF5C7A36);
		TextRenderer textRenderer = MinecraftClient.getInstance().textRenderer;
		matrices.push();
		matrices.translate(0.0F, 0.9F, -0.113F);
		float textScale = 0.014F;
		matrices.scale(-textScale, -textScale, -textScale);
		drawEngravedText(textRenderer, matrices, consumers, Text.literal("R.I.P").formatted(Formatting.BOLD), 0x303034);
		matrices.translate(0.0F, 14.0F, 0.0F);
		MutableText name = Text.literal(effect.victimName);
		float nameScale = Math.min(0.62F, 48.0F / (float) Math.max(1, textRenderer.getWidth(name)));
		matrices.scale(nameScale, nameScale, nameScale);
		drawEngravedText(textRenderer, matrices, consumers, name, 0x2A2A2E);
		matrices.pop();
		matrices.pop();
	}

	/**
	 * Draws one ballistic debris cube. Piece layout: {x, y, z, vx, vy, vz, size, colorPick, spin};
	 * the cube flies until it lands (horizontal speed damped by 0.6) and then rests.
	 */
	private static void drawDebrisCube(MatrixStack matrices, VertexConsumer buffer, float[] piece, float seconds, float gravity, float size, int color) {
		float landTime = landingTime(piece[1], piece[4], gravity);
		float t = Math.min(seconds, landTime);
		float x = piece[0] + piece[3] * t * 0.6F;
		float z = piece[2] + piece[5] * t * 0.6F;
		float y = Math.max(0.0F, piece[1] + piece[4] * t - 0.5F * gravity * t * t);
		matrices.push();
		matrices.translate(x, y + size / 2.0F, z);
		matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(piece[8] * t));
		matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(piece[8] * 0.7F * t));
		float half = size / 2.0F;
		box(matrices.peek(), buffer, -half, -half, -half, half, half, half, color);
		matrices.pop();
	}

	/** Centered opaque text drawn with polygon offset (sits on the gravestone surface). */
	private static void drawEngravedText(TextRenderer textRenderer, MatrixStack matrices, VertexConsumerProvider consumers, Text text, int color) {
		textRenderer.draw(text, (float) (-textRenderer.getWidth(text)) / 2.0F, 0.0F, 0xFF000000 | color, false, matrices.peek().getPositionMatrix(), consumers, TextLayerType.POLYGON_OFFSET, 0, FULL_BRIGHT);
	}

	/** Horizontal yaw (degrees) the camera is looking towards. */
	private static float cameraYaw(Quaternionf cameraRotation) {
		Vector3f forward = new Vector3f(0.0F, 0.0F, -1.0F).rotate(cameraRotation);
		return (float) Math.toDegrees(Math.atan2(forward.x, forward.z));
	}

	/** Snap: the victim's skin crumbles pixel by pixel into dust that drifts away. */
	private static void renderSnap(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds) {
		if (effect.skin != null && effect.pieces != null) {
			float pixel = 0.05875F;
			matrices.push();
			matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(effect.yaw));
			VertexConsumer buffer = consumers.getBuffer(RenderLayers.entityTranslucent(effect.skin.texture()));
			float bodyAlpha = 1.0F - clamp01((seconds - 0.05F) / 0.5F);
			if (bodyAlpha > 0.01F) {
				drawPlayerModel(matrices, buffer, effect.skin, 6.0F, withAlpha(bodyAlpha, 0xFFFFFF));
			}

			MatrixStack.Entry entry = matrices.peek();

			for (float[] dust : effect.pieces) {
				float t = seconds - dust[5];
				float x = dust[0] * pixel;
				float y = dust[1] * pixel;
				float z = dust[2] * pixel;
				float half = pixel * 0.5F;
				float alpha = 1.0F - bodyAlpha;
				if (t > 0.0F) {
					float wobble = (float) Math.sin(t * 6.0F + dust[9]) * 0.15F;
					x += dust[6] * t + wobble;
					y += dust[7] * t + 0.4F * t * t;
					z += dust[8] * t + wobble * 0.5F;
					alpha *= 1.0F - clamp01(t / 1.3F);
					half *= 1.0F - 0.6F * clamp01(t / 1.3F);
				}

				if (alpha > 0.02F) {
					pixelCube(entry, buffer, x, y, z, half, dust[3], dust[4], withAlpha(alpha, 0xFFFFFF));
				}
			}

			matrices.pop();
		}
	}

	/** Rocket: the victim rides a firework rocket into the sky, which bursts into sparks. */
	private static void renderRocket(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds, Quaternionf cameraRotation) {
		float flightTime = 1.1F;
		float apex = 10.0F;
		if (seconds < flightTime) {
			float height = apex * easeInQuad(seconds / flightTime);
			matrices.push();
			matrices.translate(0.0F, height, 0.0F);
			matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) Math.sin(seconds * 30.0F) * 3.0F * (seconds / flightTime)));
			matrices.push();
			matrices.translate(0.0F, 0.95F, 0.0F);
			matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(effect.yaw + seconds * 120.0F));
			drawPlayer(matrices, consumers, effect.skin, 150.0F);
			matrices.pop();
			// rocket body, tip band and fins
			VertexConsumer solidBuffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));
			frustum(matrices.peek(), solidBuffer, 0.0F, 0.24F, 0.95F, 0.24F, 12, 0xFFC8302C, 0xFFE8E0D0, 0xFF3A3A3A);
			frustum(matrices.peek(), solidBuffer, 0.4F, 0.25F, 0.55F, 0.25F, 12, 0xFFF2EEE6, 0, 0);

			for (int fin = 0; fin < 4; ++fin) {
				matrices.push();
				matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees((float) (fin * 90 + 45)));
				box(matrices.peek(), solidBuffer, 0.2F, 0.0F, -0.03F, 0.45F, 0.35F, 0.03F, 0xFF8A1E1A);
				matrices.pop();
			}

			// exhaust flame
			VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());

			for (int i = 0; i < 6; ++i) {
				float flicker = 0.8F + 0.4F * (float) Math.abs(Math.sin((double) (seconds * 47.0F) + (double) i * 1.7));
				matrices.push();
				matrices.translate(0.0F, -0.12F - (float) i * 0.2F, 0.0F);
				cube(glowBuffer, matrices.peek().getPositionMatrix(), (0.2F - (float) i * 0.025F) * flicker, withAlpha(0.9F * (1.0F - (float) i / 6.0F), lerpColor(0xFFF0A0, 0xFF4010, (float) i / 5.0F)));
				matrices.pop();
			}

			matrices.pop();
			// smoke trail
			VertexConsumer smokeBuffer = consumers.getBuffer(RenderLayers.entityTranslucentEmissive(EffectSelection.WHITE_TEXTURE));

			for (int i = 1; i <= 14; ++i) {
				float t = seconds - (float) i * 0.06F;
				if (t < 0.0F) {
					break;
				}

				float y = apex * easeInQuad(t / flightTime) - 0.4F;
				float half = 0.18F + (float) i * 0.05F;
				box(matrices.peek(), smokeBuffer, -half, y - half, -half, half, y + half, half, withAlpha(0.45F * (1.0F - (float) i / 15.0F), 0xC8C8C8));
			}

			if (seconds < 0.5F) {
				float t = seconds / 0.5F;
				float ringRadius = 0.4F + 2.2F * easeOutCubic(t);
				glowBuffer = consumers.getBuffer(RenderLayers.lightning());
				flatRing(glowBuffer, matrices.peek().getPositionMatrix(), 0.04F, ringRadius - 0.4F, ringRadius, withAlpha(0.0F, 0xFFFFFF), withAlpha(0.6F * (1.0F - t), 0xFFD8A0));
			}
		} else {
			// firework burst
			float sinceBurst = seconds - flightTime;
			VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
			matrices.push();
			matrices.translate(0.0F, apex + 1.4F, 0.0F);
			if (sinceBurst < 0.2F) {
				matrices.push();
				matrices.multiply(cameraRotation);
				matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(90.0F));
				float t = sinceBurst / 0.2F;
				flatRing(glowBuffer, matrices.peek().getPositionMatrix(), 0.0F, 0.0F, 0.5F + 2.0F * t, withAlpha(1.0F - t, 0xFFFFFF), withAlpha(0.0F, effect.color));
				matrices.pop();
			}

			float fade = 1.0F - clamp01(sinceBurst / 1.3F);

			for (float[] spark : effect.pieces) {
				int sparkColor = spark[4] < 0.45F ? effect.color : (spark[4] < 0.75F ? lighten(effect.color, 0.6F) : 0xFFE6A0);

				for (int trail = 0; trail < 3; ++trail) {
					float t = Math.max(0.0F, sinceBurst - (float) trail * 0.05F);
					float distance = spark[3] * (1.0F - (float) Math.exp(-t * 3.0F));
					matrices.push();
					matrices.translate(spark[0] * distance, spark[1] * distance - 1.2F * t * t, spark[2] * distance);
					cube(glowBuffer, matrices.peek().getPositionMatrix(), 0.07F * (1.0F - (float) trail * 0.3F), withAlpha(fade * (1.0F - (float) trail * 0.3F), sparkColor));
					matrices.pop();
				}
			}

			matrices.pop();
		}
	}

	/** Anvil: an anvil drops on the victim, flattening them, with stars circling above. */
	private static void renderAnvil(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds, Quaternionf cameraRotation) {
		float dropTime = 0.14F;
		float sink = seconds > 2.0F ? 1.4F * easeInQuad((seconds - 2.0F) / 0.5F) : 0.0F;
		matrices.push();
		matrices.translate(0.0F, -sink, 0.0F);
		matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(effect.yaw));
		if (seconds < dropTime) {
			drawPlayer(matrices, consumers, effect.skin, 160.0F);
		} else {
			matrices.push();
			matrices.scale(1.45F, 0.11F, 1.45F);
			drawPlayer(matrices, consumers, effect.skin, 85.0F);
			matrices.pop();
		}

		float anvilY;
		if (seconds < dropTime) {
			float t = seconds / dropTime;
			anvilY = 0.2F + 9.0F * (1.0F - t * t);
		} else {
			float t = (seconds - dropTime) / 0.28F;
			anvilY = 0.2F + (t < 1.0F ? 0.35F * (float) Math.sin(Math.PI * (double) t) : 0.0F);
		}

		matrices.push();
		matrices.translate(0.0F, anvilY, 0.0F);
		VertexConsumer solidBuffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));
		MatrixStack.Entry entry = matrices.peek();
		box(entry, solidBuffer, -0.4F, 0.0F, -0.3F, 0.4F, 0.22F, 0.3F, 0xFF3E3E42);
		box(entry, solidBuffer, -0.2F, 0.22F, -0.18F, 0.2F, 0.5F, 0.18F, 0xFF36363A);
		box(entry, solidBuffer, -0.5F, 0.5F, -0.32F, 0.5F, 0.85F, 0.32F, 0xFF505056);
		matrices.pop();
		matrices.pop();
		matrices.push();
		matrices.translate(0.0F, -sink, 0.0F);
		VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
		if (seconds > dropTime && seconds < dropTime + 0.5F) {
			float t = (seconds - dropTime) / 0.5F;
			float ringRadius = 0.5F + 2.0F * easeOutCubic(t);
			flatRing(glowBuffer, matrices.peek().getPositionMatrix(), 0.04F, ringRadius - 0.35F, ringRadius, withAlpha(0.0F, 0xFFFFFF), withAlpha(0.7F * (1.0F - t), 0xFFFFFF));
		}

		if (seconds > dropTime) {
			float starAlpha = clamp01((seconds - dropTime) / 0.15F) * (seconds > 1.9F ? 1.0F - clamp01((seconds - 1.9F) / 0.3F) : 1.0F);

			for (int i = 0; i < 4; ++i) {
				double angle = (double) (seconds * 5.0F) + (double) i * Math.PI / 2.0;
				matrices.push();
				matrices.translate(Math.cos(angle) * 0.6, (double) (anvilY + 1.15F) + (double) 0.06F * Math.sin(seconds * 9.0F + (float) i), Math.sin(angle) * 0.6);
				matrices.multiply(cameraRotation);
				star(glowBuffer, matrices.peek().getPositionMatrix(), 0.2F, withAlpha(starAlpha, i % 2 == 0 ? 0xFFE040 : lighten(effect.color, 0.3F)));
				matrices.pop();
			}
		}

		matrices.pop();
	}

	/** Tornado: a swirling funnel with debris that flings the victim up and away. */
	private static void renderTornado(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds) {
		float strength = easeOutCubic(clamp01(seconds / 0.15F)) * (seconds > 2.4F ? 1.0F - easeInQuad(clamp01((seconds - 2.4F) / 0.45F)) : 1.0F);
		float height = 7.0F * strength;
		if (seconds < 2.6F) {
			float climb = clamp01(seconds / 2.0F);
			float playerY = 6.0F * (float) Math.pow(climb, 1.4);
			float orbit = Math.min(1.0F, seconds / 0.3F) * (tornadoRadius(playerY) + 0.25F);
			double angle = (double) (seconds * 8.0F);
			float scale = 1.0F;
			if (seconds > 2.0F) {
				float t = (seconds - 2.0F) / 0.6F;
				orbit += 10.0F * t;
				playerY += 4.0F * t;
				scale = 1.0F - t;
			}

			Vector3f center = tornadoOffset(seconds, playerY, height);
			matrices.push();
			matrices.translate((double) center.x + Math.cos(angle) * (double) orbit, (double) playerY, (double) center.z + Math.sin(angle) * (double) orbit);
			matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(seconds * 300.0F));
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(seconds * 260.0F));
			matrices.scale(scale, scale, scale);
			matrices.translate(0.0F, -0.94F, 0.0F);
			drawPlayer(matrices, consumers, effect.skin, 120.0F);
			matrices.pop();
		}

		VertexConsumer solidBuffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));

		for (float[] debris : effect.pieces) {
			float y = (debris[1] + seconds * 0.3F) % 1.0F * height;
			double angle = (double) (debris[0] + seconds * debris[2] * 5.0F);
			float radius = tornadoRadius(y) + 0.2F;
			Vector3f center = tornadoOffset(seconds, y, height);
			float half = debris[3] * strength / 2.0F;
			int debrisColor = debris[4] < 0.3F ? 0xFF5E8A3A : (debris[4] < 0.7F ? 0xFF6B4A2E : 0xFF7A7A7A);
			matrices.push();
			matrices.translate((double) center.x + Math.cos(angle) * (double) radius, (double) y, (double) center.z + Math.sin(angle) * (double) radius);
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(seconds * 400.0F + debris[0] * 50.0F));
			box(matrices.peek(), solidBuffer, -half, -half, -half, half, half, half, debrisColor);
			matrices.pop();
		}

		if (height > 0.05F) {
			VertexConsumer windBuffer = consumers.getBuffer(RenderLayers.entityTranslucentEmissive(EffectSelection.WHITE_TEXTURE));
			int segments = 14;
			int windColor = lerpColor(0xC8CED6, effect.color, 0.25F);

			for (int i = 0; i < segments; ++i) {
				float bottomY = (float) i * height / (float) segments;
				float topY = bottomY + height / (float) segments * 0.8F;
				Vector3f center = tornadoOffset(seconds, (bottomY + topY) / 2.0F, height);
				matrices.push();
				matrices.translate(center.x, 0.0F, center.z);
				matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(seconds * 600.0F + (float) (i * 25)));
				frustum(matrices.peek(), windBuffer, bottomY, tornadoRadius(bottomY), topY, tornadoRadius(topY), 16, withAlpha(0.16F + 0.08F * (float) (i % 2), windColor), 0, 0);
				frustum(matrices.peek(), windBuffer, bottomY, tornadoRadius(bottomY) * 0.7F, topY, tornadoRadius(topY) * 0.7F, 16, withAlpha(0.12F, lighten(windColor, 0.5F)), 0, 0);
				matrices.pop();
			}

			VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
			flatRing(glowBuffer, matrices.peek().getPositionMatrix(), 0.04F, 0.0F, 2.0F, withAlpha(0.45F * strength, effect.color), withAlpha(0.0F, effect.color));
		}
	}

	/** Funnel radius of the tornado at the given height. */
	private static float tornadoRadius(float y) {
		return 0.35F + 0.28F * y;
	}

	/** Horizontal wobble of the tornado funnel at the given height. */
	private static Vector3f tornadoOffset(float seconds, float y, float height) {
		float amount = 0.25F * y / Math.max(1.0F, height);
		return new Vector3f((float) Math.sin((double) seconds * 2.5 + (double) y * 0.6) * amount, 0.0F, (float) Math.cos((double) seconds * 2.1 + (double) y * 0.5) * amount);
	}

	/** Freeze: the victim is frozen in an ice block which then shatters. */
	private static void renderFreeze(MatrixStack matrices, VertexConsumerProvider consumers, ActiveEffect effect, float seconds, Quaternionf cameraRotation) {
		float shatterTime = 1.15F;
		matrices.push();
		matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(effect.yaw));
		if (seconds < shatterTime) {
			float grow = easeOutCubic(clamp01(seconds / 0.12F));
			float shiver = seconds > 0.85F ? (float) Math.sin(seconds * 80.0F) * 0.025F : 0.0F;
			matrices.translate(shiver, 0.0F, 0.0F);
			drawPlayer(matrices, consumers, effect.skin, 35.0F, 0xFF9CC8F0);
			VertexConsumer iceBuffer = consumers.getBuffer(RenderLayers.entityTranslucentEmissive(EffectSelection.WHITE_TEXTURE));
			MatrixStack.Entry entry = matrices.peek();
			float iceHeight = 2.05F * grow;
			box(entry, iceBuffer, -0.5F, 0.0F, -0.38F, 0.5F, iceHeight, 0.38F, withAlpha(0.42F, 0xA8D8FF));
			int edgeColor = withAlpha(0.75F, 0xE6F6FF);

			for (int sideX = -1; sideX <= 1; sideX += 2) {
				for (int sideZ = -1; sideZ <= 1; sideZ += 2) {
					float edgeX = (float) sideX * 0.49F;
					float edgeZ = (float) sideZ * 0.37F;
					box(entry, iceBuffer, edgeX - 0.03F, 0.0F, edgeZ - 0.03F, edgeX + 0.03F, iceHeight, edgeZ + 0.03F, edgeColor);
				}
			}

			box(entry, iceBuffer, -0.52F, iceHeight - 0.04F, -0.4F, 0.52F, iceHeight + 0.02F, 0.4F, edgeColor);
			// glint sweeping up the front face
			float glint = seconds * 1.6F % 1.0F;
			float glintY = glint * iceHeight;
			box(entry, iceBuffer, -0.5F, glintY, -0.4F, 0.5F, Math.min(iceHeight, glintY + 0.12F), -0.385F, withAlpha(0.5F * (1.0F - glint), 0xFFFFFF));
		} else {
			float sinceShatter = seconds - shatterTime;
			VertexConsumer solidBuffer = consumers.getBuffer(RenderLayers.entityCutoutNoCull(EffectSelection.WHITE_TEXTURE));

			for (float[] shard : effect.pieces) {
				float size = shard[6] * (sinceShatter > 0.8F ? Math.max(0.0F, 1.0F - (sinceShatter - 0.8F) / 0.45F) : 1.0F);
				if (size > 0.01F) {
					int shardColor = shard[7] < 0.3F ? 0xFFFFFFFF : (shard[7] < 0.7F ? 0xFFCDEBFF : 0xFF8EC8F0);
					drawDebrisCube(matrices, solidBuffer, shard, sinceShatter, 18.0F, size, shardColor);
				}
			}

			if (sinceShatter < 0.3F) {
				float t = sinceShatter / 0.3F;
				VertexConsumer glowBuffer = consumers.getBuffer(RenderLayers.lightning());
				flatRing(glowBuffer, matrices.peek().getPositionMatrix(), 0.04F, 0.0F, 0.6F + 2.2F * easeOutCubic(t), withAlpha(0.8F * (1.0F - t), 0xE6F6FF), withAlpha(0.0F, effect.color));
				matrices.push();
				matrices.translate(0.0F, 1.0F, 0.0F);
				matrices.multiply(cameraRotation);
				matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(90.0F));
				flatRing(glowBuffer, matrices.peek().getPositionMatrix(), 0.0F, 0.0F, 0.5F + 1.2F * t, withAlpha(1.0F - t, 0xFFFFFF), withAlpha(0.0F, 0xA8D8FF));
				matrices.pop();
			}
		}

		matrices.pop();
	}

	/** Flat five-pointed star in the XY plane. */
	private static void star(VertexConsumer buffer, Matrix4f matrix, float radius, int color) {
		float innerRadius = radius * 0.45F;

		for (int i = 0; i < 5; ++i) {
			double tip = -Math.PI / 2.0 + (double) i * Math.PI * 2.0 / 5.0;
			double before = tip - Math.PI / 5.0;
			double after = tip + Math.PI / 5.0;
			doubleSidedQuad(buffer, matrix, 0.0F, 0.0F, 0.0F, color, (float) Math.cos(before) * innerRadius, (float) (-Math.sin(before)) * innerRadius, 0.0F, color, (float) Math.cos(tip) * radius, (float) (-Math.sin(tip)) * radius, 0.0F, color, (float) Math.cos(after) * innerRadius, (float) (-Math.sin(after)) * innerRadius, 0.0F, color);
		}
	}

	// ---- player model -------------------------------------------------------------------------

	private static void drawPlayer(MatrixStack matrices, VertexConsumerProvider consumers, Skin skin, float armAngle) {
		drawPlayer(matrices, consumers, skin, armAngle, -1);
	}

	private static void drawPlayer(MatrixStack matrices, VertexConsumerProvider consumers, Skin skin, float armAngle, int tint) {
		if (skin != null) {
			drawPlayerModel(matrices, consumers.getBuffer(RenderLayers.entityCutoutNoCull(skin.texture())), skin, armAngle, tint);
		}
	}

	/** Simplified skinned player model (feet at the origin) with both arms raised by {@code armAngle} degrees. */
	private static void drawPlayerModel(MatrixStack matrices, VertexConsumer buffer, Skin skin, float armAngle, int tint) {
		float pixel = 0.05875F;
		int armWidth = skin.slim() ? 3 : 4;
		MatrixStack.Entry entry = matrices.peek();
		skinPart(entry, buffer, pixel, 0.0F, 0.0F, -2.0F, 4.0F, 12.0F, 4.0F, 0.0F, 16.0F, 0.0F, 32.0F, 0.25F, tint);
		skinPart(entry, buffer, pixel, -4.0F, 0.0F, -2.0F, 4.0F, 12.0F, 4.0F, 16.0F, 48.0F, 0.0F, 48.0F, 0.25F, tint);
		skinPart(entry, buffer, pixel, -4.0F, 12.0F, -2.0F, 8.0F, 12.0F, 4.0F, 16.0F, 16.0F, 16.0F, 32.0F, 0.25F, tint);
		skinPart(entry, buffer, pixel, -4.0F, 24.0F, -4.0F, 8.0F, 8.0F, 8.0F, 0.0F, 0.0F, 32.0F, 0.0F, 0.5F, tint);

		for (int side = -1; side <= 1; side += 2) {
			boolean rightArm = side > 0;
			matrices.push();
			matrices.translate((float) side * (4.0F + (float) armWidth / 2.0F) * pixel, 22.0F * pixel, 0.0F);
			matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) side * armAngle));
			skinPart(matrices.peek(), buffer, pixel, (float) (-armWidth) / 2.0F, -10.0F, -2.0F, (float) armWidth, 12.0F, 4.0F, rightArm ? 40.0F : 32.0F, rightArm ? 16.0F : 48.0F, rightArm ? 40.0F : 48.0F, rightArm ? 32.0F : 48.0F, 0.25F, tint);
			matrices.pop();
		}
	}

	/**
	 * One body part (sizes in model pixels): the base layer at skin uv {@code u/v} and the
	 * overlay layer at {@code overlayU/overlayV}, inflated by {@code inflate} pixels.
	 */
	private static void skinPart(MatrixStack.Entry entry, VertexConsumer buffer, float scale, float x, float y, float z, float width, float height, float depth, float u, float v, float overlayU, float overlayV, float inflate, int color) {
		skinCuboid(entry, buffer, x * scale, y * scale, z * scale, (x + width) * scale, (y + height) * scale, (z + depth) * scale, u, v, width, height, depth, color);
		skinCuboid(entry, buffer, (x - inflate) * scale, (y - inflate) * scale, (z - inflate) * scale, (x + width + inflate) * scale, (y + height + inflate) * scale, (z + depth + inflate) * scale, overlayU, overlayV, width, height, depth, color);
	}

	/** Cuboid textured with the standard Minecraft box UV layout (64x64 skin). */
	private static void skinCuboid(MatrixStack.Entry entry, VertexConsumer buffer, float x1, float y1, float z1, float x2, float y2, float z2, float u, float v, float width, float height, float depth, int color) {
		texturedQuad(entry, buffer, x2, y2, z1, x1, y2, z1, x1, y1, z1, x2, y1, z1, u + depth, v + depth, u + depth + width, v + depth + height, color, 0.0F, 0.0F, -1.0F);
		texturedQuad(entry, buffer, x1, y2, z2, x2, y2, z2, x2, y1, z2, x1, y1, z2, u + 2.0F * depth + width, v + depth, u + 2.0F * depth + 2.0F * width, v + depth + height, color, 0.0F, 0.0F, 1.0F);
		texturedQuad(entry, buffer, x2, y2, z2, x2, y2, z1, x2, y1, z1, x2, y1, z2, u, v + depth, u + depth, v + depth + height, color, 1.0F, 0.0F, 0.0F);
		texturedQuad(entry, buffer, x1, y2, z1, x1, y2, z2, x1, y1, z2, x1, y1, z1, u + depth + width, v + depth, u + 2.0F * depth + width, v + depth + height, color, -1.0F, 0.0F, 0.0F);
		texturedQuad(entry, buffer, x2, y2, z2, x1, y2, z2, x1, y2, z1, x2, y2, z1, u + depth, v, u + depth + width, v + depth, color, 0.0F, 1.0F, 0.0F);
		texturedQuad(entry, buffer, x2, y1, z1, x1, y1, z1, x1, y1, z2, x2, y1, z2, u + depth + width, v, u + depth + 2.0F * width, v + depth, color, 0.0F, -1.0F, 0.0F);
	}

	/** Small cube textured with the center of a single skin pixel (u/v in skin pixels). */
	private static void pixelCube(MatrixStack.Entry entry, VertexConsumer buffer, float x, float y, float z, float half, float u, float v, int color) {
		float u1 = u + 0.25F;
		float v1 = v + 0.25F;
		float u2 = u + 0.75F;
		float v2 = v + 0.75F;
		float x1 = x - half;
		float x2 = x + half;
		float y1 = y - half;
		float y2 = y + half;
		float z1 = z - half;
		float z2 = z + half;
		texturedQuad(entry, buffer, x2, y2, z1, x1, y2, z1, x1, y1, z1, x2, y1, z1, u1, v1, u2, v2, color, 0.0F, 0.0F, -1.0F);
		texturedQuad(entry, buffer, x1, y2, z2, x2, y2, z2, x2, y1, z2, x1, y1, z2, u1, v1, u2, v2, color, 0.0F, 0.0F, 1.0F);
		texturedQuad(entry, buffer, x2, y2, z2, x2, y2, z1, x2, y1, z1, x2, y1, z2, u1, v1, u2, v2, color, 1.0F, 0.0F, 0.0F);
		texturedQuad(entry, buffer, x1, y2, z1, x1, y2, z2, x1, y1, z2, x1, y1, z1, u1, v1, u2, v2, color, -1.0F, 0.0F, 0.0F);
		texturedQuad(entry, buffer, x2, y2, z2, x1, y2, z2, x1, y2, z1, x2, y2, z1, u1, v1, u2, v2, color, 0.0F, 1.0F, 0.0F);
		texturedQuad(entry, buffer, x2, y1, z1, x1, y1, z1, x1, y1, z2, x2, y1, z2, u1, v1, u2, v2, color, 0.0F, -1.0F, 0.0F);
	}

	/** Quad with uv given in skin pixels (converted to 0..1 for a 64x64 texture). */
	private static void texturedQuad(MatrixStack.Entry entry, VertexConsumer buffer, float x1, float y1, float z1, float x2, float y2, float z2, float x3, float y3, float z3, float x4, float y4, float z4, float u1, float v1, float u2, float v2, int color, float normalX, float normalY, float normalZ) {
		float texel = 0.015625F;
		vertex(entry, buffer, x1, y1, z1, u1 * texel, v1 * texel, color, normalX, normalY, normalZ);
		vertex(entry, buffer, x2, y2, z2, u2 * texel, v1 * texel, color, normalX, normalY, normalZ);
		vertex(entry, buffer, x3, y3, z3, u2 * texel, v2 * texel, color, normalX, normalY, normalZ);
		vertex(entry, buffer, x4, y4, z4, u1 * texel, v2 * texel, color, normalX, normalY, normalZ);
	}

	private static void vertex(MatrixStack.Entry entry, VertexConsumer buffer, float x, float y, float z, float u, float v, int color, float normalX, float normalY, float normalZ) {
		buffer.vertex(entry, x, y, z).color(color).texture(u, v).overlay(OverlayTexture.DEFAULT_UV).light(FULL_BRIGHT).normal(entry, normalX, normalY, normalZ);
	}

	// ---- solid (entity layer) shapes ------------------------------------------------------------

	/** Quad covering the whole texture (used with the plain white texture). */
	private static void quad(MatrixStack.Entry entry, VertexConsumer buffer, float x1, float y1, float z1, float x2, float y2, float z2, float x3, float y3, float z3, float x4, float y4, float z4, int color, float normalX, float normalY, float normalZ) {
		vertex(entry, buffer, x1, y1, z1, 0.0F, 0.0F, color, normalX, normalY, normalZ);
		vertex(entry, buffer, x2, y2, z2, 1.0F, 0.0F, color, normalX, normalY, normalZ);
		vertex(entry, buffer, x3, y3, z3, 1.0F, 1.0F, color, normalX, normalY, normalZ);
		vertex(entry, buffer, x4, y4, z4, 0.0F, 1.0F, color, normalX, normalY, normalZ);
	}

	/** Axis-aligned box between two corners. */
	private static void box(MatrixStack.Entry entry, VertexConsumer buffer, float x1, float y1, float z1, float x2, float y2, float z2, int color) {
		quad(entry, buffer, x1, y1, z1, x2, y1, z1, x2, y2, z1, x1, y2, z1, color, 0.0F, 0.0F, -1.0F);
		quad(entry, buffer, x2, y1, z2, x1, y1, z2, x1, y2, z2, x2, y2, z2, color, 0.0F, 0.0F, 1.0F);
		quad(entry, buffer, x1, y1, z2, x1, y1, z1, x1, y2, z1, x1, y2, z2, color, -1.0F, 0.0F, 0.0F);
		quad(entry, buffer, x2, y1, z1, x2, y1, z2, x2, y2, z2, x2, y2, z1, color, 1.0F, 0.0F, 0.0F);
		quad(entry, buffer, x1, y2, z1, x2, y2, z1, x2, y2, z2, x1, y2, z2, color, 0.0F, 1.0F, 0.0F);
		quad(entry, buffer, x1, y1, z2, x2, y1, z2, x2, y1, z1, x1, y1, z1, color, 0.0F, -1.0F, 0.0F);
	}

	/**
	 * Vertical truncated cone around the Y axis from {@code bottomY}/{@code bottomRadius} to
	 * {@code topY}/{@code topRadius}. A color of 0 skips that part (side, top cap, bottom cap).
	 */
	private static void frustum(MatrixStack.Entry entry, VertexConsumer buffer, float bottomY, float bottomRadius, float topY, float topRadius, int segments, int sideColor, int topColor, int bottomColor) {
		for (int i = 0; i < segments; ++i) {
			double angle0 = (Math.PI * 2.0) * (double) i / (double) segments;
			double angle1 = (Math.PI * 2.0) * (double) (i + 1) / (double) segments;
			float cos0 = (float) Math.cos(angle0);
			float sin0 = (float) Math.sin(angle0);
			float cos1 = (float) Math.cos(angle1);
			float sin1 = (float) Math.sin(angle1);
			float cosMid = (float) Math.cos((angle0 + angle1) / 2.0);
			float sinMid = (float) Math.sin((angle0 + angle1) / 2.0);
			if (sideColor != 0) {
				quad(entry, buffer, cos0 * bottomRadius, bottomY, sin0 * bottomRadius, cos1 * bottomRadius, bottomY, sin1 * bottomRadius, cos1 * topRadius, topY, sin1 * topRadius, cos0 * topRadius, topY, sin0 * topRadius, sideColor, cosMid, 0.0F, sinMid);
			}

			if (topColor != 0) {
				quad(entry, buffer, 0.0F, topY, 0.0F, 0.0F, topY, 0.0F, cos1 * topRadius, topY, sin1 * topRadius, cos0 * topRadius, topY, sin0 * topRadius, topColor, 0.0F, 1.0F, 0.0F);
			}

			if (bottomColor != 0) {
				quad(entry, buffer, 0.0F, bottomY, 0.0F, 0.0F, bottomY, 0.0F, cos1 * bottomRadius, bottomY, sin1 * bottomRadius, cos0 * bottomRadius, bottomY, sin0 * bottomRadius, bottomColor, 0.0F, -1.0F, 0.0F);
			}
		}
	}

	/** UV sphere centered at the origin. */
	private static void sphere(MatrixStack.Entry entry, VertexConsumer buffer, float radius, int color) {
		int stacks = 10;
		int slices = 18;

		for (int stack = 0; stack < stacks; ++stack) {
			double latitude0 = Math.PI * (double) stack / (double) stacks - Math.PI / 2.0;
			double latitude1 = Math.PI * (double) (stack + 1) / (double) stacks - Math.PI / 2.0;
			float y0 = (float) Math.sin(latitude0) * radius;
			float y1 = (float) Math.sin(latitude1) * radius;
			float ringRadius0 = (float) Math.cos(latitude0) * radius;
			float ringRadius1 = (float) Math.cos(latitude1) * radius;
			float normalY = (float) Math.sin((latitude0 + latitude1) / 2.0);

			for (int slice = 0; slice < slices; ++slice) {
				double angle0 = (Math.PI * 2.0) * (double) slice / (double) slices;
				double angle1 = (Math.PI * 2.0) * (double) (slice + 1) / (double) slices;
				float cos0 = (float) Math.cos(angle0);
				float sin0 = (float) Math.sin(angle0);
				float cos1 = (float) Math.cos(angle1);
				float sin1 = (float) Math.sin(angle1);
				quad(entry, buffer, cos0 * ringRadius0, y0, sin0 * ringRadius0, cos1 * ringRadius0, y0, sin1 * ringRadius0, cos1 * ringRadius1, y1, sin1 * ringRadius1, cos0 * ringRadius1, y1, sin0 * ringRadius1, color, cos0, normalY, sin0);
			}
		}
	}

	// ---- glow (lightning layer) shapes: position + color only, double sided ----------------------

	/** Open cone wall from {@code bottomRadius} at y=0 to {@code topRadius} at y={@code height}. */
	private static void cone(VertexConsumer buffer, Matrix4f matrix, float bottomRadius, float topRadius, float height, int bottomColor, int topColor) {
		int segments = 24;

		for (int i = 0; i < segments; ++i) {
			double angle0 = (Math.PI * 2.0) * (double) i / (double) segments;
			double angle1 = (Math.PI * 2.0) * (double) (i + 1) / (double) segments;
			float cos0 = (float) Math.cos(angle0);
			float sin0 = (float) Math.sin(angle0);
			float cos1 = (float) Math.cos(angle1);
			float sin1 = (float) Math.sin(angle1);
			doubleSidedQuad(buffer, matrix, cos0 * bottomRadius, 0.0F, sin0 * bottomRadius, bottomColor, cos1 * bottomRadius, 0.0F, sin1 * bottomRadius, bottomColor, cos1 * topRadius, height, sin1 * topRadius, topColor, cos0 * topRadius, height, sin0 * topRadius, topColor);
		}
	}

	/** Flat swirling disk in the XZ plane, brightest near the inner edge. */
	private static void accretionDisk(VertexConsumer buffer, Matrix4f matrix, float innerRadius, float outerRadius, int color) {
		int segments = 48;
		int rings = 6;

		for (int ring = 0; ring < rings; ++ring) {
			float t0 = (float) ring / (float) rings;
			float t1 = (float) (ring + 1) / (float) rings;
			float radius0 = innerRadius + (outerRadius - innerRadius) * t0;
			float radius1 = innerRadius + (outerRadius - innerRadius) * t1;

			for (int i = 0; i < segments; ++i) {
				double angle0 = (Math.PI * 2.0) * (double) i / (double) segments;
				double angle1 = (Math.PI * 2.0) * (double) (i + 1) / (double) segments;
				float cos0 = (float) Math.cos(angle0);
				float sin0 = (float) Math.sin(angle0);
				float cos1 = (float) Math.cos(angle1);
				float sin1 = (float) Math.sin(angle1);
				doubleSidedQuad(buffer, matrix, cos0 * radius0, 0.0F, sin0 * radius0, accretionColor(angle0, t0, color), cos1 * radius0, 0.0F, sin1 * radius0, accretionColor(angle1, t0, color), cos1 * radius1, 0.0F, sin1 * radius1, accretionColor(angle1, t1, color), cos0 * radius1, 0.0F, sin0 * radius1, accretionColor(angle0, t1, color));
			}
		}
	}

	/** Color of the accretion disk at the given angle and radial position (0 = inner, 1 = outer). */
	private static int accretionColor(double angle, float radial, int color) {
		float swirl = (float) (0.5 + 0.5 * Math.cos(2.0 * angle + (double) (radial * 5.0F)));
		float alpha = (0.25F + 0.75F * swirl) * (1.0F - radial) * (1.0F - radial);
		return withAlpha(alpha, lighten(color, 0.7F * (1.0F - radial)));
	}

	/** Horizontal annulus at height {@code y}, colors blended from inner to outer edge. */
	private static void flatRing(VertexConsumer buffer, Matrix4f matrix, float y, float innerRadius, float outerRadius, int innerColor, int outerColor) {
		int segments = 48;

		for (int i = 0; i < segments; ++i) {
			double angle0 = (Math.PI * 2.0) * (double) i / (double) segments;
			double angle1 = (Math.PI * 2.0) * (double) (i + 1) / (double) segments;
			float cos0 = (float) Math.cos(angle0);
			float sin0 = (float) Math.sin(angle0);
			float cos1 = (float) Math.cos(angle1);
			float sin1 = (float) Math.sin(angle1);
			doubleSidedQuad(buffer, matrix, cos0 * innerRadius, y, sin0 * innerRadius, innerColor, cos1 * innerRadius, y, sin1 * innerRadius, innerColor, cos1 * outerRadius, y, sin1 * outerRadius, outerColor, cos0 * outerRadius, y, sin0 * outerRadius, outerColor);
		}
	}

	/** Vertical cylinder wall of the given radius between {@code bottomY} and {@code topY}. */
	private static void ringWall(VertexConsumer buffer, Matrix4f matrix, float radius, float bottomY, float topY, int bottomColor, int topColor) {
		int segments = 48;

		for (int i = 0; i < segments; ++i) {
			double angle0 = (Math.PI * 2.0) * (double) i / (double) segments;
			double angle1 = (Math.PI * 2.0) * (double) (i + 1) / (double) segments;
			float x0 = (float) Math.cos(angle0) * radius;
			float z0 = (float) Math.sin(angle0) * radius;
			float x1 = (float) Math.cos(angle1) * radius;
			float z1 = (float) Math.sin(angle1) * radius;
			doubleSidedQuad(buffer, matrix, x0, bottomY, z0, bottomColor, x1, bottomY, z1, bottomColor, x1, topY, z1, topColor, x0, topY, z0, topColor);
		}
	}

	/** Cylinder wall from y=0 to {@code height} (12 segments). */
	private static void cylinder(VertexConsumer buffer, Matrix4f matrix, float radius, float height, int bottomColor, int topColor) {
		int segments = 12;

		for (int i = 0; i < segments; ++i) {
			double angle0 = (Math.PI * 2.0) * (double) i / (double) segments;
			double angle1 = (Math.PI * 2.0) * (double) (i + 1) / (double) segments;
			float x0 = (float) Math.cos(angle0) * radius;
			float z0 = (float) Math.sin(angle0) * radius;
			float x1 = (float) Math.cos(angle1) * radius;
			float z1 = (float) Math.sin(angle1) * radius;
			doubleSidedQuad(buffer, matrix, x0, 0.0F, z0, bottomColor, x1, 0.0F, z1, bottomColor, x1, height, z1, topColor, x0, height, z0, topColor);
		}
	}

	/** Box centered at the origin with the given half extents. */
	private static void cuboid(VertexConsumer buffer, Matrix4f matrix, float halfX, float halfY, float halfZ, int color) {
		doubleSidedQuad(buffer, matrix, -halfX, -halfY, -halfZ, color, halfX, -halfY, -halfZ, color, halfX, halfY, -halfZ, color, -halfX, halfY, -halfZ, color);
		doubleSidedQuad(buffer, matrix, -halfX, -halfY, halfZ, color, halfX, -halfY, halfZ, color, halfX, halfY, halfZ, color, -halfX, halfY, halfZ, color);
		doubleSidedQuad(buffer, matrix, -halfX, -halfY, -halfZ, color, -halfX, -halfY, halfZ, color, -halfX, halfY, halfZ, color, -halfX, halfY, -halfZ, color);
		doubleSidedQuad(buffer, matrix, halfX, -halfY, -halfZ, color, halfX, -halfY, halfZ, color, halfX, halfY, halfZ, color, halfX, halfY, -halfZ, color);
		doubleSidedQuad(buffer, matrix, -halfX, halfY, -halfZ, color, halfX, halfY, -halfZ, color, halfX, halfY, halfZ, color, -halfX, halfY, halfZ, color);
		doubleSidedQuad(buffer, matrix, -halfX, -halfY, -halfZ, color, halfX, -halfY, -halfZ, color, halfX, -halfY, halfZ, color, -halfX, -halfY, halfZ, color);
	}

	private static void cube(VertexConsumer buffer, Matrix4f matrix, float half, int color) {
		cuboid(buffer, matrix, half, half, half, color);
	}

	/** Emits the quad once in each winding order so it is visible from both sides. */
	private static void doubleSidedQuad(VertexConsumer buffer, Matrix4f matrix, float x1, float y1, float z1, int color1, float x2, float y2, float z2, int color2, float x3, float y3, float z3, int color3, float x4, float y4, float z4, int color4) {
		buffer.vertex(matrix, x1, y1, z1).color(color1);
		buffer.vertex(matrix, x2, y2, z2).color(color2);
		buffer.vertex(matrix, x3, y3, z3).color(color3);
		buffer.vertex(matrix, x4, y4, z4).color(color4);
		buffer.vertex(matrix, x4, y4, z4).color(color4);
		buffer.vertex(matrix, x3, y3, z3).color(color3);
		buffer.vertex(matrix, x2, y2, z2).color(color2);
		buffer.vertex(matrix, x1, y1, z1).color(color1);
	}

	// ---- math / color helpers ---------------------------------------------------------------------

	/** Time until a piece thrown from height {@code startY} with upward speed {@code velocityY} hits y=0. */
	private static float landingTime(float startY, float velocityY, float gravity) {
		return (float) (((double) velocityY + Math.sqrt((double) (velocityY * velocityY + 2.0F * gravity * startY))) / (double) gravity);
	}

	/** Combines an RGB color with an alpha in 0..1 (clamped). */
	private static int withAlpha(float alpha, int rgb) {
		int alphaByte = Math.round(Math.max(0.0F, Math.min(1.0F, alpha)) * 255.0F);
		return alphaByte << 24 | rgb & 0xFFFFFF;
	}

	/** Blends an RGB color towards white by {@code amount}. */
	private static int lighten(int rgb, float amount) {
		int red = rgb >> 16 & 255;
		int green = rgb >> 8 & 255;
		int blue = rgb & 255;
		red += Math.round((float) (255 - red) * amount);
		green += Math.round((float) (255 - green) * amount);
		blue += Math.round((float) (255 - blue) * amount);
		return red << 16 | green << 8 | blue;
	}

	/** Halves each RGB channel. */
	private static int darken(int rgb) {
		return rgb >> 1 & 0x7F7F7F;
	}

	private static float easeOutCubic(float t) {
		float inverse = 1.0F - Math.max(0.0F, Math.min(1.0F, t));
		return 1.0F - inverse * inverse * inverse;
	}

	private static float clamp01(float value) {
		return Math.max(0.0F, Math.min(1.0F, value));
	}

	/** Linear blend between two RGB colors. */
	private static int lerpColor(int from, int to, float t) {
		int red = Math.round((float) (from >> 16 & 255) + (float) ((to >> 16 & 255) - (from >> 16 & 255)) * t);
		int green = Math.round((float) (from >> 8 & 255) + (float) ((to >> 8 & 255) - (from >> 8 & 255)) * t);
		int blue = Math.round((float) (from & 255) + (float) ((to & 255) - (from & 255)) * t);
		return red << 16 | green << 8 | blue;
	}

	private static float easeInQuad(float t) {
		float clamped = Math.max(0.0F, Math.min(1.0F, t));
		return clamped * clamped;
	}

	/** One running kill effect. */
	static final class ActiveEffect {
		final String id;
		final double x;
		final double y;
		final double z;
		final long startMs = System.currentTimeMillis();
		final String victimName;
		/** Kill streak shown by the popup; 0 if the kill was not the local player's. */
		final int killStreak;
		/** Effect color, RGB without alpha. */
		final int color;
		/**
		 * Per-effect random piece data (debris, sparks, dust pixels ...); layout depends on the
		 * effect, see {@link #initPieces}. {@code null} for effects without pieces.
		 */
		float[][] pieces;
		Skin skin;
		/** Yaw (degrees) that turns the effect towards the local player at spawn time. */
		float yaw;

		ActiveEffect(String id, Vec3d pos, String victimName, int killStreak, int color) {
			this.id = id;
			this.x = pos.x;
			this.y = pos.y;
			this.z = pos.z;
			this.victimName = victimName;
			this.killStreak = killStreak;
			this.color = color;
		}

		long durationMs() {
			return switch (this.id) {
				case "shockwave" -> 1100L;
				case "pillar" -> 1600L;
				case "popup" -> 2400L;
				case "shatter" -> 2600L;
				case "ufo" -> 3000L;
				case "blackhole" -> 2800L;
				case "meteor" -> 2400L;
				case "grave" -> 3900L;
				case "snap" -> 2500L;
				case "rocket" -> 2500L;
				case "anvil" -> 2500L;
				case "tornado" -> 2900L;
				case "freeze" -> 2400L;
				default -> 2200L;
			};
		}

		/** Rolls the random piece data. Must run after {@link #skin} is set (snap uses the arm width). */
		void initPieces(Random random) {
			switch (this.id) {
				case "meteor" -> {
					// debris: {x, y, z, vx, vy, vz, size, colorPick, spin}
					this.pieces = new float[30][];

					for (int i = 0; i < this.pieces.length; ++i) {
						double angle = random.nextDouble() * Math.PI * 2.0;
						double speed = 2.0 + random.nextDouble() * 4.5;
						this.pieces[i] = new float[]{(float) (random.nextGaussian() * 0.3), (float) (0.1 + random.nextDouble() * 0.4), (float) (random.nextGaussian() * 0.3), (float) (Math.cos(angle) * speed), (float) (4.0 + random.nextDouble() * 5.0), (float) (Math.sin(angle) * speed), (float) (0.12 + random.nextDouble() * 0.16), (float) random.nextDouble(), (float) (random.nextGaussian() * 600.0)};
					}
				}
				case "grave" -> {
					// dirt clods: {x, y, z, vx, vy, vz, size, colorPick, spin}
					this.pieces = new float[22][];

					for (int i = 0; i < this.pieces.length; ++i) {
						double angle = random.nextDouble() * Math.PI * 2.0;
						double speed = 0.8 + random.nextDouble() * 1.6;
						this.pieces[i] = new float[]{(float) (Math.cos(angle) * 0.45), 0.05F, (float) (Math.sin(angle) * 0.3), (float) (Math.cos(angle) * speed), (float) (2.5 + random.nextDouble() * 2.5), (float) (Math.sin(angle) * speed), (float) (0.07 + random.nextDouble() * 0.08), (float) random.nextDouble(), (float) (random.nextGaussian() * 500.0)};
					}
				}
				case "blackhole" -> {
					// infalling motes: {startDistance, startAngle, height, speed, phase, size}
					this.pieces = new float[48][];

					for (int i = 0; i < this.pieces.length; ++i) {
						this.pieces[i] = new float[]{(float) (3.0 + random.nextDouble() * 3.5), (float) (random.nextDouble() * Math.PI * 2.0), (float) (random.nextGaussian() * 0.9), (float) (0.55 + random.nextDouble() * 0.6), (float) random.nextDouble(), (float) (0.02 + random.nextDouble() * 0.03)};
					}
				}
				case "snap" -> {
					// one dust piece per front-facing skin pixel:
					// {x, y, z (model pixels), u, v (skin pixels), delay, vx, vy, vz, wobblePhase}
					List<float[]> dust = new ArrayList<>();
					int armWidth = this.skin != null && this.skin.slim() ? 3 : 4;
					// body parts: {x, y, width, height, z, u, v, depth}
					float[][] parts = new float[][]{{-4.0F, 24.0F, 8.0F, 8.0F, -4.0F, 0.0F, 0.0F, 8.0F}, {-4.0F, 12.0F, 8.0F, 12.0F, -2.0F, 16.0F, 16.0F, 4.0F}, {0.0F, 0.0F, 4.0F, 12.0F, -2.0F, 0.0F, 16.0F, 4.0F}, {-4.0F, 0.0F, 4.0F, 12.0F, -2.0F, 16.0F, 48.0F, 4.0F}, {4.0F, 12.0F, (float) armWidth, 12.0F, -2.0F, 40.0F, 16.0F, 4.0F}, {(float) (-4 - armWidth), 12.0F, (float) armWidth, 12.0F, -2.0F, 32.0F, 48.0F, 4.0F}};

					for (float[] part : parts) {
						for (int column = 0; (float) column < part[2]; ++column) {
							for (int row = 0; (float) row < part[3]; ++row) {
								float pixelX = part[0] + part[2] - (float) column - 0.5F;
								float pixelY = part[1] + part[3] - (float) row - 0.5F;
								dust.add(new float[]{pixelX, pixelY, part[4] + 0.5F, part[5] + part[7] + (float) column, part[6] + part[7] + (float) row, 0.15F + 0.55F * (pixelX + 8.0F) / 16.0F + 0.35F * random.nextFloat(), -(0.6F + random.nextFloat() * 1.2F), 0.1F + random.nextFloat() * 0.5F, (float) random.nextGaussian() * 0.3F, random.nextFloat() * 6.0F});
							}
						}
					}

					this.pieces = dust.toArray(new float[0][]);
				}
				case "rocket" -> {
					// firework sparks: {dirX, dirY, dirZ, distance, colorPick}
					this.pieces = new float[80][];

					for (int i = 0; i < this.pieces.length; ++i) {
						Vector3f direction = new Vector3f((float) random.nextGaussian(), (float) random.nextGaussian(), (float) random.nextGaussian()).normalize();
						this.pieces[i] = new float[]{direction.x, direction.y, direction.z, 3.0F + random.nextFloat() * 2.5F, random.nextFloat()};
					}
				}
				case "tornado" -> {
					// orbiting debris: {angle, heightPhase, angularSpeed, size, colorPick}
					this.pieces = new float[30][];

					for (int i = 0; i < this.pieces.length; ++i) {
						this.pieces[i] = new float[]{(float) (random.nextDouble() * Math.PI * 2.0), random.nextFloat(), 0.6F + random.nextFloat() * 0.8F, 0.08F + random.nextFloat() * 0.12F, random.nextFloat()};
					}
				}
				case "freeze" -> {
					// ice shards: {x, y, z, vx, vy, vz, size, colorPick, spin}
					this.pieces = new float[36][];

					for (int i = 0; i < this.pieces.length; ++i) {
						double angle = random.nextDouble() * Math.PI * 2.0;
						double speed = 1.5 + random.nextDouble() * 2.5;
						this.pieces[i] = new float[]{(float) (random.nextGaussian() * 0.2), (float) (0.2 + random.nextDouble() * 1.8), (float) (random.nextGaussian() * 0.2), (float) (Math.cos(angle) * speed), (float) (2.0 + random.nextDouble() * 3.0), (float) (Math.sin(angle) * speed), (float) (0.08 + random.nextDouble() * 0.14), (float) random.nextDouble(), (float) (random.nextGaussian() * 700.0)};
					}
				}
				default -> this.pieces = null;
			}
		}
	}

	/** Skin texture of a player and whether it uses the slim (3 px) arm model. */
	record Skin(Identifier texture, boolean slim) {
	}
}
