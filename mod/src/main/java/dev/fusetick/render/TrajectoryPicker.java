package dev.fusetick.render;

import dev.fusetick.render.TrajectoryData.Category;
import dev.fusetick.render.TrajectoryData.EntityRole;
import dev.fusetick.render.TrajectoryData.HoverHit;
import dev.fusetick.render.TrajectoryData.MultiRenderScene;
import dev.fusetick.render.TrajectoryData.PickableElement;
import dev.fusetick.render.TrajectoryData.TracePickGroup;
import dev.fusetick.render.TrajectoryData.Vec3d;

import java.util.List;

/**
 * Pure-Java 3D ray-to-trajectory picker for crosshair hover inspection.
 * Uses per-trace AABB slab culling followed by exact feasible-interval
 * ray-segment closest-point evaluation without per-segment heap allocations,
 * and atomically snaps discrete GT telemetry (tick, node position, momentum, fuse,
 * impulse dv, collision axes) to the nearest tick endpoint.
 */
public final class TrajectoryPicker {
	public static final double DEFAULT_MAX_DISTANCE = 256.0;
	private static final double MIN_RAY_T = 0.05;
	private static final double MIN_WORLD_RADIUS = 0.24;
	private static final double ANGULAR_TAN_THRESHOLD = 0.028; // ~1.6 degrees half-cone

	private TrajectoryPicker() {}

	public static HoverHit pick(MultiRenderScene scene, Vec3d rayOrigin, Vec3d rayDir) {
		return pick(scene, rayOrigin, rayDir, DEFAULT_MAX_DISTANCE);
	}

	public static HoverHit pick(
			MultiRenderScene scene,
			Vec3d rayOrigin,
			Vec3d rayDir,
			double maxDistance
	) {
		if (scene == null || rayOrigin == null || rayDir == null || !(maxDistance > MIN_RAY_T)) {
			return null;
		}
		if (!isFiniteVec(rayOrigin) || !isFiniteVec(rayDir)) {
			return null;
		}
		double dirLenSq = rayDir.lengthSquared();
		if (dirLenSq < 1e-12) {
			return null;
		}

		List<TracePickGroup> groups = scene.pickGroups();
		if (groups.isEmpty()) {
			return null;
		}

		double invDirLen = 1.0 / Math.sqrt(dirLenSq);
		double ox = rayOrigin.x();
		double oy = rayOrigin.y();
		double oz = rayOrigin.z();
		double dx = rayDir.x() * invDirLen;
		double dy = rayDir.y() * invDirLen;
		double dz = rayDir.z() * invDirLen;

		PickableElement bestElem = null;
		double bestScore = Double.POSITIVE_INFINITY;
		double bestRayT = Double.POSITIVE_INFINITY;
		double bestPerpErr = Double.POSITIVE_INFINITY;
		double bestU = 0.0;

		for (int g = 0; g < groups.size(); g++) {
			TracePickGroup group = groups.get(g);
			if (!group.bounds().intersectsRay(ox, oy, oz, dx, dy, dz, maxDistance)) {
				continue;
			}

			List<PickableElement> elements = group.elements();
			for (int i = 0; i < elements.size(); i++) {
				PickableElement el = elements.get(i);
				double ax = el.start().x();
				double ay = el.start().y();
				double az = el.start().z();
				double bx = el.end().x();
				double by = el.end().y();
				double bz = el.end().z();

				double vx = bx - ax;
				double vy = by - ay;
				double vz = bz - az;
				double c = vx * vx + vy * vy + vz * vz;

				double u;
				double t;
				if (c < 1e-10) {
					// Point marker (stationary propellant chamber or explosion center)
					u = 0.0;
					t = (ax - ox) * dx + (ay - oy) * dy + (az - oz) * dz;
					if (t < MIN_RAY_T || t > maxDistance) {
						continue;
					}
				} else {
					// w0 = O - A; depth along ray for P(u) = A + u*v is t(u) = -d + b*u
					double w0x = ox - ax;
					double w0y = oy - ay;
					double w0z = oz - az;
					double b = dx * vx + dy * vy + dz * vz;
					double d = dx * w0x + dy * w0y + dz * w0z;
					double e = vx * w0x + vy * w0y + vz * w0z;

					// Restrict u in [0, 1] to the sub-segment strictly within [MIN_RAY_T, maxDistance]
					double uMin = 0.0;
					double uMax = 1.0;
					if (Math.abs(b) < 1e-12) {
						double constT = -d;
						if (constT < MIN_RAY_T || constT > maxDistance) {
							continue;
						}
					} else if (b > 0.0) {
						uMin = Math.max(uMin, (MIN_RAY_T + d) / b);
						uMax = Math.min(uMax, (maxDistance + d) / b);
					} else {
						uMin = Math.max(uMin, (maxDistance + d) / b);
						uMax = Math.min(uMax, (MIN_RAY_T + d) / b);
					}
					if (uMin > uMax) {
						continue;
					}

					double denom = c - b * b;
					if (denom < 1e-10) {
						u = b >= 0.0 ? uMin : uMax;
					} else {
						u = clamp((e - b * d) / denom, uMin, uMax);
					}
					t = b * u - d;
					if (t < MIN_RAY_T) {
						t = MIN_RAY_T;
					} else if (t > maxDistance) {
						continue;
					}
				}

				double px = ax + u * vx;
				double py = ay + u * vy;
				double pz = az + u * vz;
				double rx = ox + t * dx;
				double ry = oy + t * dy;
				double rz = oz + t * dz;

				double ex = rx - px;
				double ey = ry - py;
				double ez = rz - pz;
				double perpDist = Math.sqrt(ex * ex + ey * ey + ez * ez);

				double minRadius = (el.category() == Category.EXPLOSION_MARKER)
						? 0.48
						: (el.category() == Category.PROPELLANT_MARKER ? 0.32 : MIN_WORLD_RADIUS);
				double threshold = Math.max(minRadius, t * ANGULAR_TAN_THRESHOLD);
				if (perpDist > threshold) {
					continue;
				}

				double normalizedScore = (perpDist / threshold) + (t * 1e-4);
				if (normalizedScore < bestScore) {
					bestScore = normalizedScore;
					bestElem = el;
					bestRayT = t;
					bestPerpErr = perpDist;
					bestU = u;
				}
			}
		}

		if (bestElem == null) {
			return null;
		}

		// Continuous closest point on segment for smooth 3D ray hit queries
		Vec3d hitWorldPos = bestElem.start().lerp(bestElem.end(), bestU);

		// Atomic discrete GT endpoint selection: prevents [0, 0.5) tick/velocity/impulse tearing
		// and exposes the true discrete simulation coordinates of that GT node.
		boolean snapToStart = bestU < 0.5 && bestElem.tickStart() < bestElem.tickEnd();
		long hitTick = snapToStart ? bestElem.tickStart() : bestElem.tickEnd();
		Vec3d samplePos = snapToStart ? bestElem.start() : bestElem.end();
		long relSpawnTick = bestElem.spawnTick() - bestElem.baseTick();
		long relHitTick = hitTick - bestElem.baseTick();

		Vec3d velocity = snapToStart
				? (bestElem.velStart() != null ? bestElem.velStart() : Vec3d.ZERO)
				: (bestElem.velEnd() != null ? bestElem.velEnd() : Vec3d.ZERO);
		Integer fuse = snapToStart ? bestElem.fuseStart() : bestElem.fuseEnd();
		Vec3d impulseDv = snapToStart ? bestElem.impulseDvStart() : bestElem.impulseDvEnd();
		String rawAxes = snapToStart ? bestElem.collisionAxesStart() : bestElem.collisionAxesEnd();
		String collisionAxes = rawAxes != null ? rawAxes : "";
		Vec3d originPos = bestElem.originPos() != null ? bestElem.originPos() : bestElem.start();

		return new HoverHit(
				bestElem.traceKey(),
				bestElem.runId(),
				bestElem.argbColor(),
				bestElem.role(),
				bestElem.category(),
				bestElem.baseTick(),
				bestElem.spawnTick(),
				hitTick,
				relSpawnTick,
				relHitTick,
				bestElem.count(),
				hitWorldPos,
				samplePos,
				originPos,
				velocity,
				fuse,
				impulseDv,
				collisionAxes,
				bestElem.explosionRadius(),
				bestRayT,
				bestPerpErr,
				bestElem.emWave(),
				bestElem.emWaveTotal(),
				bestElem.emOrderStart(),
				bestElem.emOrderEnd(),
				bestElem.sourceEntityIdMin(),
				bestElem.sourceEntityIdMax()
		);
	}

	/**
	 * Concise 1-line summary retained for backward compatibility and logging.
	 */
	public static String formatDetailLine(HoverHit hit) {
		if (hit == null) {
			return "";
		}
		if (hit.category() == Category.EXPLOSION_MARKER) {
			if (hit.emWave() > 0 && hit.emWaveTotal() > 1) {
				return "爆炸 ×" + hit.count() + " · GT " + hit.relHitTick() + " · EM #" + hit.emWave() + "/" + hit.emWaveTotal();
			}
			return "爆炸 ×" + hit.count() + " · GT " + hit.relHitTick();
		}
		String roleLabel = "TNT";
		if (hit.category() == Category.PROPELLANT_MARKER || hit.relSpawnTick() == hit.relHitTick()) {
			return roleLabel + " ×" + hit.count() + " · 生成 GT " + hit.relSpawnTick();
		}
		return roleLabel + " ×" + hit.count() + " · 生成 GT " + hit.relSpawnTick() + " · 轨迹 GT " + hit.relHitTick();
	}

	private static boolean isFiniteVec(Vec3d v) {
		return Double.isFinite(v.x()) && Double.isFinite(v.y()) && Double.isFinite(v.z());
	}

	private static double clamp(double v, double min, double max) {
		return v < min ? min : (v > max ? max : v);
	}
}
