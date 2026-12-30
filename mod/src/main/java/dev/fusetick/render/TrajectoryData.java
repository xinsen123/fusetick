package dev.fusetick.render;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java immutable trajectory data, multi-trace scene descriptors,
 * bounding boxes, HUD display modes, and ray-pickable elements.
 * Intentionally free of Minecraft client classes so parsing, coloring, formatting,
 * and crosshair ray-picking are 100% unit-testable with JUnit 5 and safe on dedicated servers.
 */
public final class TrajectoryData {
	private TrajectoryData() {}

	public record Vec3d(double x, double y, double z) {
		public static final Vec3d ZERO = new Vec3d(0.0, 0.0, 0.0);

		public Vec3d add(double dx, double dy, double dz) {
			return new Vec3d(x + dx, y + dy, z + dz);
		}

		public Vec3d add(Vec3d other) {
			return new Vec3d(x + other.x, y + other.y, z + other.z);
		}

		public Vec3d sub(Vec3d other) {
			return new Vec3d(x - other.x, y - other.y, z - other.z);
		}

		public Vec3d scale(double factor) {
			return new Vec3d(x * factor, y * factor, z * factor);
		}

		public Vec3d lerp(Vec3d other, double t) {
			return new Vec3d(
					x + (other.x - x) * t,
					y + (other.y - y) * t,
					z + (other.z - z) * t
			);
		}

		public double dot(Vec3d other) {
			return x * other.x + y * other.y + z * other.z;
		}

		public double lengthSquared() {
			return x * x + y * y + z * z;
		}

		public double length() {
			return Math.sqrt(lengthSquared());
		}

		public Vec3d normalize() {
			double len = length();
			return len > 1e-12 ? new Vec3d(x / len, y / len, z / len) : new Vec3d(0, 0, 1);
		}

		public double distanceTo(Vec3d other) {
			double dx = x - other.x;
			double dy = y - other.y;
			double dz = z - other.z;
			return Math.sqrt(dx * dx + dy * dy + dz * dz);
		}

		public double horizontalDistanceTo(Vec3d other) {
			double dx = x - other.x;
			double dz = z - other.z;
			return Math.sqrt(dx * dx + dz * dz);
		}
	}

	/**
	 * Crosshair hover HUD verbosity mode toggled via {@code /ftrender info [brief|detail]}.
	 */
	public enum HudInfoMode {
		BRIEF("brief"),
		DETAIL("detail");

		private final String cliName;

		HudInfoMode(String cliName) {
			this.cliName = cliName;
		}

		public String cliName() {
			return cliName;
		}

		public HudInfoMode next() {
			return this == BRIEF ? DETAIL : BRIEF;
		}

		public static HudInfoMode parseStrict(String raw) {
			if (raw == null || raw.isBlank()) {
				throw new IllegalArgumentException("HUD info mode cannot be empty (expected 'brief' or 'detail')");
			}
			return switch (raw.trim().toLowerCase(Locale.ROOT)) {
				case "brief", "compact", "short", "simple" -> BRIEF;
				case "detail", "detailed", "full", "verbose" -> DETAIL;
				default -> throw new IllegalArgumentException(
						"Invalid HUD info mode '" + raw + "' (expected 'brief' or 'detail')"
				);
			};
		}
	}

	/**
	 * Axis-aligned 3D bounding box with allocation-free ray slab intersection test
	 * for fast per-trace culling during crosshair picking.
	 */
	public record Aabb3d(
			double minX, double minY, double minZ,
			double maxX, double maxY, double maxZ
	) {
		public Aabb3d expand(double pad) {
			return new Aabb3d(
					minX - pad, minY - pad, minZ - pad,
					maxX + pad, maxY + pad, maxZ + pad
			);
		}

		public boolean intersectsRay(
				double ox, double oy, double oz,
				double dx, double dy, double dz,
				double maxDistance
		) {
			double tMin = 0.0;
			double tMax = maxDistance;

			// X slab
			if (Math.abs(dx) < 1e-12) {
				if (ox < minX || ox > maxX) return false;
			} else {
				double inv = 1.0 / dx;
				double t1 = (minX - ox) * inv;
				double t2 = (maxX - ox) * inv;
				if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
				if (t1 > tMin) tMin = t1;
				if (t2 < tMax) tMax = t2;
				if (tMin > tMax) return false;
			}

			// Y slab
			if (Math.abs(dy) < 1e-12) {
				if (oy < minY || oy > maxY) return false;
			} else {
				double inv = 1.0 / dy;
				double t1 = (minY - oy) * inv;
				double t2 = (maxY - oy) * inv;
				if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
				if (t1 > tMin) tMin = t1;
				if (t2 < tMax) tMax = t2;
				if (tMin > tMax) return false;
			}

			// Z slab
			if (Math.abs(dz) < 1e-12) {
				if (oz < minZ || oz > maxZ) return false;
			} else {
				double inv = 1.0 / dz;
				double t1 = (minZ - oz) * inv;
				double t2 = (maxZ - oz) * inv;
				if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
				if (t1 > tMin) tMin = t1;
				if (t2 < tMax) tMax = t2;
				if (tMin > tMax) return false;
			}

			return tMax >= 0.0;
		}
	}

	public enum EntityRole {
		WARHEAD,
		PROPELLANT
	}

	public enum ColorPolicy {
		/** Single trace loaded: distinct colors per cluster spawn GT &amp; role. */
		BY_CLUSTER_GT,
		/** Two or more traces loaded simultaneously: each trace uses a single dedicated color. */
		MONOCHROME_PER_TRACE
	}

	public enum Category {
		WARHEAD_LINE,
		WARHEAD_NODE,
		PROPELLANT_LINE,
		PROPELLANT_MARKER,
		COLLISION_MARKER,
		EXPLOSION_MARKER,
		AXIS_Y_LEG,
		AXIS_XZ_LEG,
		AXIS_REQUESTED,
		AXIS_CLIPPED
	}

	public record LineSegment(
			Vec3d start,
			Vec3d end,
			int argbColor,
			float width,
			Category category
	) {}

	public record PointMarker(
			Vec3d pos,
			int argbColor,
			float size,
			Category category
	) {}

	public record TickSample(
			long tick,
			Vec3d pos,
			Vec3d vel,
			Integer fuse,
			Vec3d impulseDv,
			String collisionAxes,
			boolean fromMove,
			Vec3d moveStart,
			boolean collision,
			List<Vec3d> subWaypoints
	) {
		public TickSample(
				long tick,
				Vec3d pos,
				Vec3d vel,
				Integer fuse,
				Vec3d impulseDv,
				String collisionAxes,
				boolean fromMove,
				Vec3d moveStart,
				boolean collision
		) {
			this(tick, pos, vel, fuse, impulseDv, collisionAxes, fromMove, moveStart, collision, List.of());
		}
	}

	public record CollisionStep(
			long tick,
			int entityId,
			Vec3d before,
			Vec3d after,
			Vec3d requested,
			Vec3d actual,
			boolean hitX,
			boolean hitY,
			boolean hitZ,
			boolean onGround
	) {
		public static final double STATIC_GROUND_EPS = 1e-6;

		public boolean isRedundantStaticGround() {
			return onGround && hitY && !hitX && !hitZ
					&& Math.abs(actual.x) < STATIC_GROUND_EPS
					&& Math.abs(actual.y) < STATIC_GROUND_EPS
					&& Math.abs(actual.z) < STATIC_GROUND_EPS;
		}

		public String axesLabel() {
			StringBuilder sb = new StringBuilder(3);
			if (hitX) sb.append('X');
			if (hitY) sb.append('Y');
			if (hitZ) sb.append('Z');
			return sb.toString();
		}
	}

	public record ExplosionLabel(
			Vec3d pos,
			String text,
			int argbColor,
			long relTick
	) {}

	public record ExplosionPoint(
			long tick,
			Vec3d pos,
			double radius,
			int count,
			int emWave,
			int emWaveTotal,
			int emOrderStart,
			int emOrderEnd,
			Integer sourceEntityIdMin,
			Integer sourceEntityIdMax
	) {
		public ExplosionPoint(long tick, Vec3d pos, double radius, int count) {
			this(tick, pos, radius, count, 1, 1, 1, Math.max(1, count), null, null);
		}
	}

	public record EntityTrack(
			int entityId,
			int entityIdMin,
			int entityIdMax,
			int maxCount,
			long spawnTick,
			boolean hasExplicitSpawn,
			Integer initialFuse,
			Vec3d originPos,
			EntityRole role,
			List<TickSample> samples,
			List<CollisionStep> collisions,
			double totalActualDistance,
			double horizontalSpan,
			double maxActualStep
	) {}

	public record ParsedTrace(
			String runId,
			Path sourceFile,
			long baseTick,
			int eventCount,
			int malformedLines,
			List<EntityTrack> tracks,
			List<ExplosionPoint> explosions
	) {}

	public record RenderScene(
			String runId,
			Path sourceFile,
			RenderMode mode,
			int eventCount,
			int trackCount,
			int warheadTrackCount,
			int propellantTrackCount,
			int collisionCount,
			int explosionCount,
			List<LineSegment> lines,
			List<PointMarker> points
	) {}

	public record PickableElement(
			String traceKey,
			String runId,
			Vec3d start,
			Vec3d end,
			int argbColor,
			EntityRole role,
			Category category,
			long baseTick,
			long spawnTick,
			long tickStart,
			long tickEnd,
			int count,
			Vec3d originPos,
			Vec3d velStart,
			Vec3d velEnd,
			Integer fuseStart,
			Integer fuseEnd,
			Vec3d impulseDvStart,
			Vec3d impulseDvEnd,
			String collisionAxesStart,
			String collisionAxesEnd,
			double explosionRadius,
			int emWave,
			int emWaveTotal,
			int emOrderStart,
			int emOrderEnd,
			Integer sourceEntityIdMin,
			Integer sourceEntityIdMax
	) {
		public PickableElement(
				String traceKey,
				String runId,
				Vec3d start,
				Vec3d end,
				int argbColor,
				EntityRole role,
				Category category,
				long baseTick,
				long spawnTick,
				long tickStart,
				long tickEnd,
				int count,
				Vec3d originPos,
				Vec3d velStart,
				Vec3d velEnd,
				Integer fuseStart,
				Integer fuseEnd,
				Vec3d impulseDvStart,
				Vec3d impulseDvEnd,
				String collisionAxesStart,
				String collisionAxesEnd,
				double explosionRadius
		) {
			this(traceKey, runId, start, end, argbColor, role, category, baseTick, spawnTick, tickStart, tickEnd,
					count, originPos, velStart, velEnd, fuseStart, fuseEnd, impulseDvStart, impulseDvEnd,
					collisionAxesStart, collisionAxesEnd, explosionRadius, 0, 0, 0, 0, null, null);
		}
	}

	public record TracePickGroup(
			String traceKey,
			String runId,
			Aabb3d bounds,
			List<PickableElement> elements
	) {}

	public record TraceLayerInput(
			String traceKey,
			ParsedTrace trace,
			int monochromeColor
	) {}

	public record TraceLayerSummary(
			String traceKey,
			String runId,
			Path sourceFile,
			int displayColor,
			int distinctClusterColorCount,
			int warheadTrackCount,
			int propellantTrackCount,
			int collisionCount,
			int explosionCount,
			int lineCount
	) {}

	public record MultiRenderScene(
			RenderMode mode,
			ColorPolicy colorPolicy,
			List<TraceLayerSummary> layers,
			List<LineSegment> lines,
			List<PointMarker> points,
			List<TracePickGroup> pickGroups,
			List<ExplosionLabel> explosionLabels
	) {
		public MultiRenderScene(
				RenderMode mode,
				ColorPolicy colorPolicy,
				List<TraceLayerSummary> layers,
				List<LineSegment> lines,
				List<PointMarker> points,
				List<TracePickGroup> pickGroups
		) {
			this(mode, colorPolicy, layers, lines, points, pickGroups, List.of());
		}
	}

	public record HoverHit(
			String traceKey,
			String runId,
			int argbColor,
			EntityRole role,
			Category category,
			long baseTick,
			long spawnTick,
			long hitTick,
			long relSpawnTick,
			long relHitTick,
			int count,
			Vec3d worldHitPos,
			Vec3d samplePos,
			Vec3d originPos,
			Vec3d velocity,
			Integer fuse,
			Vec3d impulseDv,
			String collisionAxes,
			double explosionRadius,
			double rayDistance,
			double perpendicularError,
			int emWave,
			int emWaveTotal,
			int emOrderStart,
			int emOrderEnd,
			Integer sourceEntityIdMin,
			Integer sourceEntityIdMax
	) {
		public HoverHit(
				String traceKey,
				String runId,
				int argbColor,
				EntityRole role,
				Category category,
				long baseTick,
				long spawnTick,
				long hitTick,
				long relSpawnTick,
				long relHitTick,
				int count,
				Vec3d worldHitPos,
				Vec3d samplePos,
				Vec3d originPos,
				Vec3d velocity,
				Integer fuse,
				Vec3d impulseDv,
				String collisionAxes,
				double explosionRadius,
				double rayDistance,
				double perpendicularError
		) {
			this(traceKey, runId, argbColor, role, category, baseTick, spawnTick, hitTick, relSpawnTick, relHitTick,
					count, worldHitPos, samplePos, originPos, velocity, fuse, impulseDv, collisionAxes,
					explosionRadius, rayDistance, perpendicularError, 0, 0, 0, 0, null, null);
		}
	}
}
