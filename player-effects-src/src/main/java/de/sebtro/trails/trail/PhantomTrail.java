package de.sebtro.trails.trail;

import de.sebtro.trails.config.TrailsConfig;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

/**
 * Ribbon trail rendered behind players.
 *
 * <p>Every client tick the position of each visible player (at ~38% of their height) is
 * appended to a per-player history; points older than the configured trail length are
 * dropped. When rendering, the history is smoothed with a Catmull-Rom spline and three
 * strands are built that twist around the path (parallel-transported frame). Each strand
 * is drawn as a camera-facing ribbon with a soft alpha profile across its width.
 */
public final class PhantomTrail {
	private static final int STRAND_COUNT = 3;
	/** Offsets across a ribbon (multiplied by the local width); consecutive pairs form one quad band. */
	private static final double[] RIBBON_OFFSETS = new double[]{-0.075, -0.03, -0.013, 0.013, 0.03, 0.075};
	/** Alpha multiplier at each entry of {@link #RIBBON_OFFSETS} (opaque core, transparent edges). */
	private static final float[] RIBBON_ALPHAS = new float[]{0.0F, 0.18F, 0.86F, 0.86F, 0.18F, 0.0F};
	private static final Map<UUID, PlayerTrail> TRAILS = new HashMap<>();
	/** World the current trails belong to; trails are discarded when it changes. */
	private static Object trackedWorld;

	private static long lifetimeMs() {
		return TrailsConfig.get().trailLengthMs();
	}

	private static long nowMs() {
		return System.nanoTime() / 1000000L;
	}

	private PhantomTrail() {
	}

	public static void init() {
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			try {
				tick(client);
			} catch (Throwable t) {
				TRAILS.clear();
			}

		});
		WorldRenderEvents.AFTER_ENTITIES.register(context -> {
			if (!TRAILS.isEmpty()) {
				try {
					MatrixStack matrices = context.matrices();
					VertexConsumerProvider consumers = context.consumers();
					Vec3d cameraPos = context.worldState().cameraRenderState.pos;
					if (matrices != null && consumers != null && cameraPos != null) {
						render(matrices, consumers, cameraPos);
					}
				} catch (Throwable t) {
					TRAILS.clear();
				}

			}
		});
	}

	/** Whether {@code player} should currently leave a trail (config, alive, not spectator, visible). */
	private static boolean shouldShowTrail(MinecraftClient client, AbstractClientPlayerEntity player) {
		boolean isSelf = player == client.player;
		TrailsConfig config = TrailsConfig.get();
		if (isSelf) {
			if (!config.trailSelf) {
				return false;
			}
		} else if (!config.trailOthers) {
			return false;
		}

		return player.isAlive() && !player.isSpectator() && (client.player == null || !player.isInvisibleTo(client.player));
	}

	/** Point the trail follows: the interpolated player position, raised to 38% of the player's height. */
	private static Vec3d trailAnchor(AbstractClientPlayerEntity player, float tickProgress) {
		Vec3d pos = player.getLerpedPos(tickProgress);
		return new Vec3d(pos.x, pos.y + (double)player.getHeight() * 0.38, pos.z);
	}

	/** Records new trail points, expires old ones and forgets players that are gone. */
	private static void tick(MinecraftClient client) {
		if (trackedWorld != client.world) {
			TRAILS.clear();
			trackedWorld = client.world;
		}

		if (client.world != null && TrailsConfig.get().trailEnabled()) {
			long now = nowMs();
			Set<UUID> activePlayers = new HashSet<>();

			for (AbstractClientPlayerEntity player : client.world.getPlayers()) {
				if (shouldShowTrail(client, player)) {
					UUID uuid = player.getUuid();
					activePlayers.add(uuid);
					PlayerTrail trail = TRAILS.computeIfAbsent(uuid, PlayerTrail::new);

					while (!trail.points.isEmpty() && now - trail.points.peekFirst().timeMs() >= lifetimeMs()) {
						trail.points.pollFirst();
					}

					Vec3d pos = trailAnchor(player, 1.0F);
					TrailPoint last = trail.points.peekLast();
					double step = last == null ? 0.0 : Math.sqrt(sq(pos.x - last.x()) + sq(pos.y - last.y()) + sq(pos.z - last.z()));
					if (step > 8.0) {
						// teleport / respawn: start a fresh trail
						trail.points.clear();
						last = null;
						step = 0.0;
					}

					if (last == null || step > 0.03) {
						trail.points.addLast(new TrailPoint(pos.x, pos.y, pos.z, now, trail.headDistance() + step));
					}
				}
			}

			Iterator<Map.Entry<UUID, PlayerTrail>> iterator = TRAILS.entrySet().iterator();

			while (iterator.hasNext()) {
				Map.Entry<UUID, PlayerTrail> entry = iterator.next();
				ArrayDeque<TrailPoint> points = entry.getValue().points;

				// NOTE: uses '>' here while the per-player loop above uses '>='; kept as in the release.
				while (!points.isEmpty() && now - points.peekFirst().timeMs() > lifetimeMs()) {
					points.pollFirst();
				}

				if (!activePlayers.contains(entry.getKey())) {
					iterator.remove();
				}
			}

		} else {
			TRAILS.clear();
		}
	}

	private static double sq(double value) {
		return value * value;
	}

	private static void render(MatrixStack matrices, VertexConsumerProvider consumers, Vec3d cameraPos) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.world != null && client.world == trackedWorld) {
			float tickProgress = client.getRenderTickCounter().getTickProgress(true);
			long now = nowMs();
			Map<UUID, AbstractClientPlayerEntity> playersById = new HashMap<>();

			for (AbstractClientPlayerEntity player : client.world.getPlayers()) {
				playersById.put(player.getUuid(), player);
			}

			Matrix4f positionMatrix = matrices.peek().getPositionMatrix();
			List<double[][]> strandsPerTrail = new ArrayList<>();
			List<float[]> alphasPerTrail = new ArrayList<>();

			for (Map.Entry<UUID, PlayerTrail> entry : TRAILS.entrySet()) {
				PlayerTrail trail = entry.getValue();
				List<TrailPoint> points = new ArrayList<>(trail.points);
				AbstractClientPlayerEntity player = playersById.get(entry.getKey());
				if (player != null && shouldShowTrail(client, player)) {
					if (points.size() >= 2) {
						// glue the newest point to the interpolated player position so the trail does not lag
						Vec3d pos = trailAnchor(player, tickProgress);
						TrailPoint last = points.get(points.size() - 1);
						if (pos.squaredDistanceTo(new Vec3d(last.x(), last.y(), last.z())) > 64.0) {
							continue;
						}

						TrailPoint beforeLast = points.get(points.size() - 2);
						double step = Math.sqrt(sq(pos.x - beforeLast.x()) + sq(pos.y - beforeLast.y()) + sq(pos.z - beforeLast.z()));
						if (now - last.timeMs() < 100L && step < 8.0) {
							points.set(points.size() - 1, new TrailPoint(pos.x, pos.y, pos.z, last.timeMs(), beforeLast.distance() + step));
						}
					}

					if (points.size() >= 2) {
						List<TrailPoint> smoothed = smooth(points);
						float[] alphas = new float[smoothed.size()];
						strandsPerTrail.add(buildStrands(smoothed, trail.phase, now, points.get(points.size() - 1).distance(), alphas));
						alphasPerTrail.add(alphas);
					}
				}
			}

			if (!strandsPerTrail.isEmpty()) {
				VertexConsumer buffer = consumers.getBuffer(RenderLayers.debugQuads());
				float opacity = TrailsConfig.get().opacity();
				int color = TrailsConfig.get().trailColorRgb();

				for (int trailIndex = 0; trailIndex < strandsPerTrail.size(); ++trailIndex) {
					for (int strand = 0; strand < STRAND_COUNT; ++strand) {
						drawStrand(buffer, positionMatrix, cameraPos, strandsPerTrail.get(trailIndex), alphasPerTrail.get(trailIndex), strand, color, opacity, 1.0);
					}
				}

			}
		}
	}

	/** Catmull-Rom subdivision of the point history (4..16 samples per segment, ~0.08 blocks apart). */
	private static List<TrailPoint> smooth(List<TrailPoint> points) {
		List<TrailPoint> result = new ArrayList<>();

		for (int i = 0; i < points.size() - 1; ++i) {
			TrailPoint p0 = points.get(Math.max(0, i - 1));
			TrailPoint p1 = points.get(i);
			TrailPoint p2 = points.get(i + 1);
			TrailPoint p3 = points.get(Math.min(points.size() - 1, i + 2));
			double segmentLength = Math.sqrt(sq(p2.x() - p1.x()) + sq(p2.y() - p1.y()) + sq(p2.z() - p1.z()));
			int samples = Math.max(4, Math.min(16, (int)Math.ceil(segmentLength / 0.08)));

			for (int s = 0; s < samples; ++s) {
				double t = (double)s / (double)samples;
				result.add(new TrailPoint(
					catmullRom(p0.x(), p1.x(), p2.x(), p3.x(), t),
					catmullRom(p0.y(), p1.y(), p2.y(), p3.y(), t),
					catmullRom(p0.z(), p1.z(), p2.z(), p3.z(), t),
					Math.round((double)p1.timeMs() + (double)(p2.timeMs() - p1.timeMs()) * t),
					p1.distance() + (p2.distance() - p1.distance()) * t
				));
			}
		}

		result.add(points.get(points.size() - 1));
		return result;
	}

	private static double catmullRom(double p0, double p1, double p2, double p3, double t) {
		double t2 = t * t;
		double t3 = t2 * t;
		return 0.5 * (2.0 * p1 + (-p0 + p2) * t + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2 + (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3);
	}

	/**
	 * Builds the three twisted strands along the smoothed path.
	 *
	 * @param points       smoothed trail points
	 * @param phase        per-player twist phase
	 * @param now          current time in ms
	 * @param headDistance travelled distance at the trail head
	 * @param alphasOut    receives the alpha (age fade-out times head fade-in) of every point
	 * @return one row per point: strand {@code s} position at indices {@code 3s..3s+2}, travelled distance at index 9
	 */
	private static double[][] buildStrands(List<TrailPoint> points, float phase, long now, double headDistance, float[] alphasOut) {
		int count = points.size();
		double[][] rows = new double[count][10];
		double[] offset = new double[2];
		double prevNormalX = 0.0;
		double prevNormalY = 0.0;
		double prevNormalZ = 0.0;

		for (int i = 0; i < count; ++i) {
			TrailPoint point = points.get(i);
			rows[i][9] = point.distance();
			TrailPoint prev = points.get(Math.max(0, i - 1));
			TrailPoint next = points.get(Math.min(count - 1, i + 1));
			double tangentX = next.x() - prev.x();
			double tangentY = next.y() - prev.y();
			double tangentZ = next.z() - prev.z();
			double tangentLength = Math.sqrt(tangentX * tangentX + tangentY * tangentY + tangentZ * tangentZ);
			if (tangentLength < 1.0E-6) {
				tangentX = 0.0;
				tangentY = 0.0;
				tangentZ = 1.0;
				tangentLength = 1.0;
			}

			tangentX /= tangentLength;
			tangentY /= tangentLength;
			tangentZ /= tangentLength;
			// normal = tangent x up(0, 1, 0)
			double normalX = tangentY * 0.0 - tangentZ * 1.0;
			double normalY = tangentZ * 0.0 - tangentX * 0.0;
			double normalZ = tangentX * 1.0 - tangentY * 0.0;
			double normalLength = Math.sqrt(normalX * normalX + normalY * normalY + normalZ * normalZ);
			if (normalLength < 0.2) {
				// path (nearly) vertical: use tangent x (1, 0, 0) instead
				normalX = 0.0;
				normalY = tangentZ;
				normalZ = -tangentY;
				normalLength = Math.sqrt(tangentZ * tangentZ + normalZ * normalZ);
			}

			normalX /= normalLength;
			normalY /= normalLength;
			normalZ /= normalLength;
			if (i > 0) {
				// parallel transport: project the previous normal onto the plane perpendicular to the tangent
				double dot = prevNormalX * tangentX + prevNormalY * tangentY + prevNormalZ * tangentZ;
				double projectedX = prevNormalX - dot * tangentX;
				double projectedY = prevNormalY - dot * tangentY;
				double projectedZ = prevNormalZ - dot * tangentZ;
				double projectedLength = Math.sqrt(projectedX * projectedX + projectedY * projectedY + projectedZ * projectedZ);
				if (projectedLength > 1.0E-6) {
					normalX = projectedX / projectedLength;
					normalY = projectedY / projectedLength;
					normalZ = projectedZ / projectedLength;
				} else if (normalX * prevNormalX + normalY * prevNormalY + normalZ * prevNormalZ < 0.0) {
					normalX = -normalX;
					normalY = -normalY;
					normalZ = -normalZ;
				}
			}

			prevNormalX = normalX;
			prevNormalY = normalY;
			prevNormalZ = normalZ;
			// binormal = tangent x normal
			double binormalX = tangentY * normalZ - tangentZ * normalY;
			double binormalY = tangentZ * normalX - tangentX * normalZ;
			double binormalZ = tangentX * normalY - tangentY * normalX;
			float age = Math.min(1.0F, Math.max(0.0F, (float)(now - point.timeMs()) / (float)lifetimeMs()));
			double distanceFromHead = headDistance - point.distance();
			float headFade = (float)Math.min(1.0, Math.max(0.0, distanceFromHead / 0.18));
			float fade = Math.max(0.0F, Math.min(1.0F, (1.0F - age) / 0.55F));
			alphasOut[i] = fade * fade * (3.0F - 2.0F * fade) * headFade;

			for (int strand = 0; strand < STRAND_COUNT; ++strand) {
				strandOffset(point.distance(), (double)phase, age, strand, offset);
				double offsetX = offset[0] * normalX + offset[1] * binormalX;
				double offsetY = offset[0] * normalY + offset[1] * binormalY;
				double offsetZ = offset[0] * normalZ + offset[1] * binormalZ;
				rows[i][strand * 3] = point.x() + offsetX;
				rows[i][strand * 3 + 1] = point.y() + offsetY;
				rows[i][strand * 3 + 2] = point.z() + offsetZ;
			}
		}

		return rows;
	}

	/** Draws one strand as a camera-facing ribbon made of {@code RIBBON_OFFSETS.length - 1} quad bands per segment. */
	private static void drawStrand(VertexConsumer buffer, Matrix4f matrix, Vec3d cameraPos, double[][] rows, float[] alphas, int strand, int rgb, float opacity, double widthScale) {
		int count = rows.length;
		double[][] sides = new double[count][3];
		int base = strand * 3;

		for (int i = 0; i < count; ++i) {
			double[] prev = rows[Math.max(0, i - 1)];
			double[] next = rows[Math.min(count - 1, i + 1)];
			double dirX = next[base] - prev[base];
			double dirY = next[base + 1] - prev[base + 1];
			double dirZ = next[base + 2] - prev[base + 2];
			double viewX = rows[i][base] - cameraPos.x;
			double viewY = rows[i][base + 1] - cameraPos.y;
			double viewZ = rows[i][base + 2] - cameraPos.z;
			// side = direction x view vector (perpendicular to both, so the ribbon faces the camera)
			double sideX = dirY * viewZ - dirZ * viewY;
			double sideY = dirZ * viewX - dirX * viewZ;
			double sideZ = dirX * viewY - dirY * viewX;
			double sideLength = Math.sqrt(sideX * sideX + sideY * sideY + sideZ * sideZ);
			if (sideLength < 1.0E-9) {
				if (i > 0) {
					sides[i] = sides[i - 1].clone();
					continue;
				}

				sideX = viewZ;
				sideY = 0.0;
				sideZ = -viewX;
				sideLength = Math.sqrt(viewZ * viewZ + sideZ * sideZ);
				if (sideLength < 1.0E-9) {
					sideX = 1.0;
					sideY = 0.0;
					sideZ = 0.0;
					sideLength = 1.0;
				}
			}

			sideX /= sideLength;
			sideY /= sideLength;
			sideZ /= sideLength;
			if (i > 0 && sideX * sides[i - 1][0] + sideY * sides[i - 1][1] + sideZ * sides[i - 1][2] < 0.0) {
				sideX = -sideX;
				sideY = -sideY;
				sideZ = -sideZ;
			}

			sides[i][0] = sideX;
			sides[i][1] = sideY;
			sides[i][2] = sideZ;
		}

		for (int i = 0; i < count - 1; ++i) {
			if (alphas[i] * opacity <= 0.001F && alphas[i + 1] * opacity <= 0.001F) {
				continue;
			}

			double ax = rows[i][base] - cameraPos.x;
			double ay = rows[i][base + 1] - cameraPos.y;
			double az = rows[i][base + 2] - cameraPos.z;
			double bx = rows[i + 1][base] - cameraPos.x;
			double by = rows[i + 1][base + 1] - cameraPos.y;
			double bz = rows[i + 1][base + 2] - cameraPos.z;
			double widthA = (0.35 + 0.65 * Math.sqrt((double)alphas[i])) * widthScale;
			double widthB = (0.35 + 0.65 * Math.sqrt((double)alphas[i + 1])) * widthScale;

			for (int band = 0; band < RIBBON_OFFSETS.length - 1; ++band) {
				double innerA = RIBBON_OFFSETS[band] * widthA;
				double outerA = RIBBON_OFFSETS[band + 1] * widthA;
				double innerB = RIBBON_OFFSETS[band] * widthB;
				double outerB = RIBBON_OFFSETS[band + 1] * widthB;
				quad(
					buffer, matrix,
					(float)(ax + sides[i][0] * innerA), (float)(ay + sides[i][1] * innerA), (float)(az + sides[i][2] * innerA),
					argb(alphas[i] * opacity * RIBBON_ALPHAS[band], rgb),
					(float)(bx + sides[i + 1][0] * innerB), (float)(by + sides[i + 1][1] * innerB), (float)(bz + sides[i + 1][2] * innerB),
					argb(alphas[i + 1] * opacity * RIBBON_ALPHAS[band], rgb),
					(float)(bx + sides[i + 1][0] * outerB), (float)(by + sides[i + 1][1] * outerB), (float)(bz + sides[i + 1][2] * outerB),
					argb(alphas[i + 1] * opacity * RIBBON_ALPHAS[band + 1], rgb),
					(float)(ax + sides[i][0] * outerA), (float)(ay + sides[i][1] * outerA), (float)(az + sides[i][2] * outerA),
					argb(alphas[i] * opacity * RIBBON_ALPHAS[band + 1], rgb)
				);
			}
		}

	}

	/**
	 * Offset of a strand in the (normal, binormal) plane: strands are 120 degrees apart, rotate
	 * with travelled distance and spread out as the point ages.
	 */
	private static void strandOffset(double distance, double phase, float age, int strand, double[] out) {
		double angle = phase + (double)strand * 2.0943951023931953 + distance * 0.85;
		double radius = (0.2 + 0.38 * Math.sin((double)age * Math.PI * 0.5)) * (0.85 + 0.2 * Math.sin(distance * 0.65 + (double)strand * 2.1));
		out[0] = Math.cos(angle) * radius;
		out[1] = Math.sin(angle) * radius;
	}

	private static int argb(float alpha, int rgb) {
		int alphaByte = Math.max(0, Math.min(255, Math.round(alpha * 255.0F)));
		return alphaByte << 24 | rgb & 0xFFFFFF;
	}

	private static void quad(
		VertexConsumer buffer, Matrix4f matrix,
		float x1, float y1, float z1, int color1,
		float x2, float y2, float z2, int color2,
		float x3, float y3, float z3, int color3,
		float x4, float y4, float z4, int color4
	) {
		buffer.vertex(matrix, x1, y1, z1).color(color1);
		buffer.vertex(matrix, x2, y2, z2).color(color2);
		buffer.vertex(matrix, x3, y3, z3).color(color3);
		buffer.vertex(matrix, x4, y4, z4).color(color4);
	}

	/** Point history of one player plus its random-looking twist phase. */
	static final class PlayerTrail {
		final ArrayDeque<TrailPoint> points = new ArrayDeque<>();
		/** Twist phase in [0, 2*PI), derived from the player's UUID. */
		final float phase;

		PlayerTrail(UUID uuid) {
			this.phase = (float)(uuid.hashCode() & 0xFFFF) / 65535.0F * (float)Math.PI * 2.0F;
		}

		/** Travelled distance at the newest point (0 if empty). */
		double headDistance() {
			return this.points.isEmpty() ? 0.0 : this.points.peekLast().distance();
		}
	}

	/** One sampled trail position with its timestamp and cumulative travelled distance. */
	record TrailPoint(double x, double y, double z, long timeMs, double distance) {
	}
}
