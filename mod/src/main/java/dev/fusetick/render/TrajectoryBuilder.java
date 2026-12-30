package dev.fusetick.render;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import dev.fusetick.render.TrajectoryData.Aabb3d;
import dev.fusetick.render.TrajectoryData.Category;
import dev.fusetick.render.TrajectoryData.CollisionStep;
import dev.fusetick.render.TrajectoryData.ColorPolicy;
import dev.fusetick.render.TrajectoryData.EntityRole;
import dev.fusetick.render.TrajectoryData.EntityTrack;
import dev.fusetick.render.TrajectoryData.ExplosionLabel;
import dev.fusetick.render.TrajectoryData.ExplosionPoint;
import dev.fusetick.render.TrajectoryData.LineSegment;
import dev.fusetick.render.TrajectoryData.MultiRenderScene;
import dev.fusetick.render.TrajectoryData.ParsedTrace;
import dev.fusetick.render.TrajectoryData.PickableElement;
import dev.fusetick.render.TrajectoryData.PointMarker;
import dev.fusetick.render.TrajectoryData.RenderScene;
import dev.fusetick.render.TrajectoryData.TickSample;
import dev.fusetick.render.TrajectoryData.TraceLayerInput;
import dev.fusetick.render.TrajectoryData.TraceLayerSummary;
import dev.fusetick.render.TrajectoryData.TracePickGroup;
import dev.fusetick.render.TrajectoryData.Vec3d;
import dev.fusetick.trace.TraceEvent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure-Java streaming parser for FuseTick JSONL traces and 3D geometry generator supporting:
 * <ul>
 *   <li>Relative GT baseline ({@code baseTick}) anchored at the earliest TNT {@code spawn} tick ({@code GT 0}).</li>
 *   <li>Single-trace cluster-GT coloring with earlier-spawned co-orbital trajectory priority
 *       (directed 2cm co-orbital deduplication + reverse Z-order submission so earlier-spawned paths render on top).</li>
 *   <li>Clustered EM-split child track inheritance (inheriting parent spawnTick, initialFuse, originPos, and pre-split state).</li>
 *   <li>Multi-trace monochrome coloring (2+ traces loaded simultaneously =&gt; 1 distinct color per trace).</li>
 * </ul>
 */
public final class TrajectoryBuilder {
	private static final Gson GSON = new Gson();
	private static final double EPS = 1e-6;
	// Must exceed DEFAULT_MAX_DISTANCE (256) * ANGULAR_TAN_THRESHOLD (0.028) = 7.168
	private static final double BOUNDS_PADDING = 8.0;

	// Warhead per-GT palette in single-trace mode (0xAARRGGBB)
	public static final int[] WARHEAD_COLORS = {
			0xFF00E5FF, // Bright Cyan
			0xFF33FF99, // Mint Green
			0xFF66B2FF, // Sky Blue
			0xFFE066FF, // Bright Orchid
			0xFF55FFFF, // Ice Aqua
			0xFF99FF33, // Spring Lime
			0xFFFF80DF, // Pink Glow
			0xFF80B3FF  // Periwinkle
	};

	// Propellant per-GT stage palette in single-trace mode (stage 1, stage 2, stage 3...)
	public static final int COLOR_PROPELLANT = 0xFFFFAA00;
	public static final int[] PROPELLANT_STAGE_COLORS = {
			COLOR_PROPELLANT, // Stage 1: Amber Orange
			0xFFFF5C99,       // Stage 2: Coral Rose
			0xFFB366FF,       // Stage 3: Violet
			0xFFFFD54F,       // Stage 4: Warm Gold
			0xFF26C6DA,       // Stage 5: Teal Cyan
			0xFFFF7043,       // Stage 6: Tangerine
			0xFF9CCC65,       // Stage 7: Pistachio
			0xFFEC407A        // Stage 8: Magenta Pink
	};

	// Multi-trace monochrome palette when >= 2 traces are rendered together
	public static final int[] MULTI_TRACE_PALETTE = {
			0xFF00E5FF, // Cyan
			0xFFFF9100, // Vivid Orange
			0xFF69F0AE, // Emerald
			0xFFFF5299, // Rose Pink
			0xFFB388FF, // Lavender
			0xFFFFEA00, // Bright Yellow
			0xFF40C4FF, // Sky Blue
			0xFFFF6E40, // Coral
			0xFFB2FF59, // Neon Lime
			0xFFEA80FC, // Orchid
			0xFF64FFDA, // Aqua Mint
			0xFFFFD180  // Soft Gold
	};

	public static final int COLOR_WARHEAD_NODE = 0xFFFFFFFF;
	public static final int COLOR_COLLISION = 0xFFFFFF00;
	public static final int COLOR_EXPLOSION = 0xFFFF2222;
	public static final int COLOR_EM_LABEL = 0xFFFFE066;
	public static final int COLOR_AXIS_Y_LEG = 0xFF22FF66;
	public static final int COLOR_AXIS_XZ_LEG = 0xFFFFDD22;
	public static final int COLOR_AXIS_REQUESTED = 0xDDFF33FF;
	public static final int COLOR_AXIS_CLIPPED = 0xEEFF5522;

	private TrajectoryBuilder() {}

	/**
	 * Streams JSONL lines directly from disk without buffering the entire file in a {@code List<String>}.
	 */
	public static ParsedTrace parseFile(Path jsonlFile) throws IOException {
		String fileName = jsonlFile.getFileName().toString();
		String runId = fileName.endsWith(".jsonl")
				? fileName.substring(0, fileName.length() - 6)
				: fileName;
		try (BufferedReader reader = Files.newBufferedReader(jsonlFile, StandardCharsets.UTF_8)) {
			Iterable<String> lineStream = () -> new Iterator<>() {
				String nextLine = null;
				boolean done = false;

				@Override
				public boolean hasNext() {
					if (nextLine != null) return true;
					if (done) return false;
					try {
						nextLine = reader.readLine();
						if (nextLine == null) {
							done = true;
							return false;
						}
						return true;
					} catch (IOException e) {
						throw new UncheckedIOException(e);
					}
				}

				@Override
				public String next() {
					if (!hasNext()) throw new NoSuchElementException();
					String out = nextLine;
					nextLine = null;
					return out;
				}
			};
			try {
				return parseLines(lineStream, runId, jsonlFile);
			} catch (UncheckedIOException uio) {
				throw uio.getCause();
			}
		}
	}

	public static ParsedTrace parseLines(Iterable<String> lines, String runId) {
		return parseLines(lines, runId, null);
	}

	public static ParsedTrace parseLines(Iterable<String> lines, String runId, Path sourceFile) {
		Map<Integer, TrackAccumulator> accByEntity = new LinkedHashMap<>();
		List<ExplosionAccumulator> explosionRuns = new ArrayList<>();
		Map<Long, Integer> tickOrderCursor = new HashMap<>();
		Map<Long, Integer> tickWaveCursor = new HashMap<>();
		ExplosionAccumulator lastExplosionRun = null;
		String lastExplosionKey = null;
		int eventCount = 0;
		int malformed = 0;
		long syntheticSeq = 0L;

		for (String rawLine : lines) {
			if (rawLine == null || rawLine.isBlank()) {
				continue;
			}
			TraceEvent ev;
			try {
				ev = GSON.fromJson(rawLine, TraceEvent.class);
			} catch (JsonSyntaxException ex) {
				malformed++;
				continue;
			}
			if (ev == null || ev.type == null) {
				malformed++;
				continue;
			}
			eventCount++;
			syntheticSeq++;
			long orderSeq = ev.seq > 0 ? ev.seq : syntheticSeq;

			if ("explosion".equals(ev.type)) {
				if (isValidVec3(ev.pos)) {
					Vec3d pos = vec(ev.pos);
					double radius = ev.radius != null ? ev.radius : 4.0;
					int rawCount = ev.explosionCount != null ? ev.explosionCount : (ev.count != null ? ev.count : 1);
					int count = Math.max(1, rawCount);
					String posKey = ev.tick + "|" + Math.round(pos.x() * 1000.0) + "|"
							+ Math.round(pos.y() * 1000.0) + "|" + Math.round(pos.z() * 1000.0);

					int prevOrder = tickOrderCursor.getOrDefault(ev.tick, 0);
					int orderStart = ev.emOrder != null ? ev.emOrder : (prevOrder + 1);
					int orderEnd = ev.emOrderEnd != null ? ev.emOrderEnd : (orderStart + count - 1);
					tickOrderCursor.put(ev.tick, Math.max(prevOrder, orderEnd));

					Integer srcMin = ev.sourceEntityIdMin != null
							? ev.sourceEntityIdMin
							: (ev.entityIdMin != null && ev.entityIdMin >= 0 ? ev.entityIdMin : ev.sourceEntityId);
					Integer srcMax = ev.sourceEntityIdMax != null
							? ev.sourceEntityIdMax
							: (ev.entityIdMax != null && ev.entityIdMax >= 0 ? ev.entityIdMax : ev.sourceEntityId);

					boolean sameWave = lastExplosionRun != null
							&& lastExplosionRun.tick == ev.tick
							&& posKey.equals(lastExplosionKey)
							&& (ev.emWave == null || ev.emWave.intValue() == lastExplosionRun.emWave);

					if (sameWave) {
						lastExplosionRun.count += count;
						lastExplosionRun.emOrderEnd = Math.max(lastExplosionRun.emOrderEnd, orderEnd);
						lastExplosionRun.mergeSourceIds(srcMin, srcMax);
					} else {
						int nextWave = ev.emWave != null
								? ev.emWave
								: (tickWaveCursor.getOrDefault(ev.tick, 0) + 1);
						tickWaveCursor.put(ev.tick, Math.max(tickWaveCursor.getOrDefault(ev.tick, 0), nextWave));
						ExplosionAccumulator ea = new ExplosionAccumulator(ev.tick, pos, radius, nextWave, orderStart, orderEnd);
						ea.count = count;
						ea.mergeSourceIds(srcMin, srcMax);
						explosionRuns.add(ea);
						lastExplosionRun = ea;
						lastExplosionKey = posKey;
					}
				}
				continue;
			}

			if ("impulse".equals(ev.type)) {
				if (ev.entityId != null && isValidVec3(ev.dv)) {
					Vec3d dv = vec(ev.dv);
					Vec3d velAfter = isValidVec3(ev.vel) ? vec(ev.vel) : null;
					dispatchImpulseEvent(accByEntity, ev, orderSeq, dv, velAfter);
				}
				continue;
			}

			if (ev.entityId == null || !isValidVec3(ev.pos)) {
				continue;
			}

			TrackAccumulator acc = resolveOrForkEntityTrack(accByEntity, ev.entityId, ev.tick);
			acc.updateClusterMeta(ev);
			Vec3d pos = vec(ev.pos);
			Vec3d vel = isValidVec3(ev.vel) ? vec(ev.vel) : null;

			switch (ev.type) {
				case "spawn", "tick_pre", "remove" ->
						acc.recordPointSample(ev.tick, orderSeq, pos, vel, ev.fuse, "spawn".equals(ev.type));
				case "move" -> {
					Vec3d actual = isValidVec3(ev.actual) ? vec(ev.actual) : Vec3d.ZERO;
					Vec3d requested = isValidVec3(ev.requested) ? vec(ev.requested) : actual;
					Vec3d before = pos.sub(actual);
					boolean hitX = Boolean.TRUE.equals(ev.hitX);
					boolean hitY = Boolean.TRUE.equals(ev.hitY);
					boolean hitZ = Boolean.TRUE.equals(ev.hitZ);
					boolean onGround = Boolean.TRUE.equals(ev.onGround);
					boolean anyHit = hitX || hitY || hitZ;
					CollisionStep step = anyHit
							? new CollisionStep(ev.tick, ev.entityId, before, pos, requested, actual, hitX, hitY, hitZ, onGround)
							: null;
					boolean significantCollision = step != null && !step.isRedundantStaticGround();
					acc.recordMove(
							ev.tick,
							orderSeq,
							before,
							pos,
							actual,
							vel != null ? vel : actual,
							ev.fuse,
							significantCollision ? step : null
					);
				}
				default -> {
					// Future event types without geometry
				}
			}
		}

		List<EntityTrack> tracks = new ArrayList<>(accByEntity.size());
		long minExplicitSpawnTick = Long.MAX_VALUE;
		long minAnyTrackTick = Long.MAX_VALUE;
		for (TrackAccumulator acc : accByEntity.values()) {
			if (!acc.hasGeometry()) {
				continue;
			}
			EntityTrack built = acc.build();
			tracks.add(built);
			if (built.hasExplicitSpawn() && built.spawnTick() < minExplicitSpawnTick) {
				minExplicitSpawnTick = built.spawnTick();
			}
			if (built.spawnTick() < minAnyTrackTick) {
				minAnyTrackTick = built.spawnTick();
			}
		}

		Map<Long, Integer> waveCountByTick = new HashMap<>();
		for (ExplosionAccumulator ea : explosionRuns) {
			waveCountByTick.merge(ea.tick, 1, Integer::sum);
		}
		List<ExplosionPoint> explosions = new ArrayList<>(explosionRuns.size());
		long minExplosionTick = Long.MAX_VALUE;
		for (ExplosionAccumulator ea : explosionRuns) {
			int waveTotal = Math.max(ea.emWave, waveCountByTick.getOrDefault(ea.tick, 1));
			ExplosionPoint ep = new ExplosionPoint(
					ea.tick, ea.pos, ea.radius, ea.count,
					ea.emWave, waveTotal, ea.emOrderStart, ea.emOrderEnd,
					ea.sourceEntityIdMin, ea.sourceEntityIdMax
			);
			explosions.add(ep);
			if (ep.tick() < minExplosionTick) {
				minExplosionTick = ep.tick();
			}
		}

		long baseTick;
		if (minExplicitSpawnTick != Long.MAX_VALUE) {
			baseTick = minExplicitSpawnTick;
		} else if (minAnyTrackTick != Long.MAX_VALUE) {
			baseTick = minAnyTrackTick;
		} else if (minExplosionTick != Long.MAX_VALUE) {
			baseTick = minExplosionTick;
		} else {
			baseTick = 0L;
		}

		return new ParsedTrace(
				runId,
				sourceFile,
				baseTick,
				eventCount,
				malformed,
				List.copyOf(tracks),
				List.copyOf(explosions)
		);
	}

	/**
	 * Finds an existing {@link TrackAccumulator} for {@code entityId}, or forks a child track inheriting
	 * spawn metadata &amp; pre-split position if {@code entityId} belongs to a previously folded cluster range.
	 */
	private static TrackAccumulator resolveOrForkEntityTrack(
			Map<Integer, TrackAccumulator> accByEntity,
			int entityId,
			long splitTick
	) {
		TrackAccumulator existing = accByEntity.get(entityId);
		if (existing != null) {
			return existing;
		}
		TrackAccumulator parent = findContainingParentCluster(accByEntity, entityId);
		if (parent != null) {
			TrackAccumulator child = parent.forkChild(entityId, splitTick);
			accByEntity.put(entityId, child);
			return child;
		}
		TrackAccumulator fresh = new TrackAccumulator(entityId);
		accByEntity.put(entityId, fresh);
		return fresh;
	}

	private static TrackAccumulator findContainingParentCluster(
			Map<Integer, TrackAccumulator> accByEntity,
			int entityId
	) {
		TrackAccumulator best = null;
		int bestSpan = Integer.MAX_VALUE;
		for (TrackAccumulator candidate : accByEntity.values()) {
			if (!candidate.foldedClusterSource) {
				continue;
			}
			if (entityId >= candidate.entityIdMin && entityId <= candidate.entityIdMax) {
				int span = candidate.entityIdMax - candidate.entityIdMin;
				if (span < bestSpan) {
					bestSpan = span;
					best = candidate;
				}
			}
		}
		return best;
	}

	private static void dispatchImpulseEvent(
			Map<Integer, TrackAccumulator> accByEntity,
			TraceEvent ev,
			long orderSeq,
			Vec3d dv,
			Vec3d velAfter
	) {
		boolean isFoldedRange = ev.count != null && ev.count > 1
				&& ev.entityIdMin != null && ev.entityIdMax != null;
		if (isFoldedRange) {
			int minId = ev.entityIdMin;
			int maxId = ev.entityIdMax;
			boolean matchedAny = false;
			for (TrackAccumulator acc : accByEntity.values()) {
				if (acc.entityId >= minId && acc.entityId <= maxId) {
					acc.recordImpulse(ev.tick, orderSeq, dv, velAfter);
					matchedAny = true;
				}
			}
			if (!matchedAny) {
				TrackAccumulator created = resolveOrForkEntityTrack(accByEntity, ev.entityId, ev.tick);
				created.updateClusterMeta(ev);
				created.recordImpulse(ev.tick, orderSeq, dv, velAfter);
			}
			return;
		}

		// Singleton impulse: route strictly to its exact entity track (forking from folded parent if needed
		// so we never pollute the parent cluster's representative track with a diverged child's impulse).
		TrackAccumulator target = resolveOrForkEntityTrack(accByEntity, ev.entityId, ev.tick);
		target.recordImpulse(ev.tick, orderSeq, dv, velAfter);
	}

	/**
	 * Builds a single-trace scene (retains full backward compatibility while applying
	 * per-GT cluster stage coloring and earlier-spawn co-orbital priority).
	 */
	public static RenderScene buildScene(ParsedTrace trace, RenderMode mode) {
		RenderMode effectiveMode = mode != null ? mode : RenderMode.TICK;
		String key = defaultTraceKey(trace.runId());
		MultiRenderScene multi = buildMultiScene(
				List.of(new TraceLayerInput(key, trace, MULTI_TRACE_PALETTE[0])),
				effectiveMode
		);
		TraceLayerSummary summary = multi.layers().getFirst();
		return new RenderScene(
				trace.runId(),
				trace.sourceFile(),
				effectiveMode,
				trace.eventCount(),
				trace.tracks().size(),
				summary.warheadTrackCount(),
				summary.propellantTrackCount(),
				summary.collisionCount(),
				summary.explosionCount(),
				multi.lines(),
				multi.points()
		);
	}

	/**
	 * Builds a unified scene across 1..N traces:
	 * <ul>
	 *   <li>1 trace =&gt; {@link ColorPolicy#BY_CLUSTER_GT}: distinct colors per spawn GT &amp; role,
	 *       rendering earlier-spawned trajectories on shared co-orbital segments before refraction.</li>
	 *   <li>2+ traces =&gt; {@link ColorPolicy#MONOCHROME_PER_TRACE}: every trace renders strictly in its single color.</li>
	 * </ul>
	 */
	public static MultiRenderScene buildMultiScene(List<TraceLayerInput> inputs, RenderMode mode) {
		RenderMode effectiveMode = mode != null ? mode : RenderMode.TICK;
		if (inputs == null || inputs.isEmpty()) {
			return new MultiRenderScene(
					effectiveMode,
					ColorPolicy.BY_CLUSTER_GT,
					List.of(),
					List.of(),
					List.of(),
					List.of()
			);
		}

		ColorPolicy policy = inputs.size() >= 2
				? ColorPolicy.MONOCHROME_PER_TRACE
				: ColorPolicy.BY_CLUSTER_GT;

		List<LineSegment> allLines = new ArrayList<>();
		List<PointMarker> allPoints = new ArrayList<>();
		List<TraceLayerSummary> summaries = new ArrayList<>(inputs.size());
		List<TracePickGroup> pickGroups = new ArrayList<>(inputs.size());
		List<ExplosionLabel> explosionLabels = new ArrayList<>();
		// Track vertical label stacking across all layers & ticks for identical quantized spots
		Map<String, Integer> verticalStackByPos = new HashMap<>();

		for (TraceLayerInput input : inputs) {
			ParsedTrace trace = input.trace();
			String traceKey = (input.traceKey() == null || input.traceKey().isBlank())
					? defaultTraceKey(trace.runId())
					: input.traceKey();
			int monoColor = input.monochromeColor();
			long baseTick = trace.baseTick();

			int linesBefore = allLines.size();
			List<PickableElement> pickables = new ArrayList<>();
			BoundsAccumulator boundsAcc = new BoundsAccumulator();

			// 1. Sort tracks chronologically by spawnTick (then entityId) so earlier-spawned clusters
			// receive earlier palette slots and claim shared co-orbital trajectory segments first.
			List<EntityTrack> orderedTracks = new ArrayList<>(trace.tracks());
			orderedTracks.sort(Comparator.comparingLong(EntityTrack::spawnTick)
					.thenComparingInt(EntityTrack::entityId));

			Map<Integer, Integer> trackColors = policy == ColorPolicy.BY_CLUSTER_GT
					? assignClusterGtColors(orderedTracks)
					: Map.of();
			Set<Integer> distinctColors = new HashSet<>();

			// Directed 2cm co-orbital deduplication sets (preserves opposite-direction bounce/freefall return legs
			// while deduplicating co-orbital booster+warhead ascents even under minor sub-centimeter drift).
			Set<String> claimedFlightSegments = new HashSet<>();
			Set<String> claimedFlightNodes = new HashSet<>();
			Set<String> claimedCollisionMarkers = new HashSet<>();

			int warheadCount = 0;
			int propellantCount = 0;
			int totalCollisions = 0;

			Map<String, PropellantMarkerSpec> propellantMarkers = new LinkedHashMap<>();
			List<List<LineSegment>> perTrackLines = new ArrayList<>(orderedTracks.size());
			List<List<PointMarker>> perTrackPoints = new ArrayList<>(orderedTracks.size());
			List<LineSegment> overlayMarkersLines = new ArrayList<>();
			List<PointMarker> overlayMarkersPoints = new ArrayList<>();

			for (EntityTrack track : orderedTracks) {
				int trackColor = policy == ColorPolicy.MONOCHROME_PER_TRACE
						? monoColor
						: trackColors.getOrDefault(track.entityId(), COLOR_PROPELLANT);
				distinctColors.add(trackColor);

				List<LineSegment> trackLines = new ArrayList<>();
				List<PointMarker> trackPoints = new ArrayList<>();

				if (track.role() == EntityRole.WARHEAD) {
					warheadCount++;
					appendWarheadTrack(
							traceKey, trace.runId(), baseTick, track, trackColor,
							policy, effectiveMode, claimedFlightSegments, claimedFlightNodes,
							trackLines, trackPoints, pickables, boundsAcc
					);
				} else {
					propellantCount++;
					appendPropellantTrack(
							traceKey, trace.runId(), baseTick, track, trackColor,
							propellantMarkers, claimedFlightSegments, claimedFlightNodes,
							trackLines, trackPoints, pickables, boundsAcc
					);
				}

				int colMarkerColor = policy == ColorPolicy.MONOCHROME_PER_TRACE ? monoColor : COLOR_COLLISION;
				for (CollisionStep col : track.collisions()) {
					totalCollisions++;
					if (claimedCollisionMarkers.add(quantizeCoOrbital(col.after()))) {
						appendCollisionMarker(col.after(), colMarkerColor, overlayMarkersLines, overlayMarkersPoints, boundsAcc);
					}
					if (effectiveMode == RenderMode.AXIS) {
						appendAxisCollisionGeometry(
								traceKey, trace.runId(), baseTick, track, col,
								policy, monoColor, claimedFlightSegments,
								trackLines, trackPoints, pickables, boundsAcc
						);
					}
				}

				perTrackLines.add(trackLines);
				perTrackPoints.add(trackPoints);
			}

			// 2. Submit track geometry in reverse chronological order (later-spawned tracks first,
			// earliest-spawned track LAST) so even near-co-orbital segments >2cm apart visually
			// render the earlier-spawned trajectory color on top!
			for (int idx = perTrackLines.size() - 1; idx >= 0; idx--) {
				allLines.addAll(perTrackLines.get(idx));
				allPoints.addAll(perTrackPoints.get(idx));
			}
			allLines.addAll(overlayMarkersLines);
			allPoints.addAll(overlayMarkersPoints);

			for (PropellantMarkerSpec spec : propellantMarkers.values()) {
				addWireframeCube(allLines, spec.pos, 0.16, spec.color, 2.0f, Category.PROPELLANT_MARKER);
				allPoints.add(new PointMarker(spec.pos, spec.color, 5.0f, Category.PROPELLANT_MARKER));
				boundsAcc.include(spec.pos);
				pickables.add(new PickableElement(
						traceKey,
						trace.runId(),
						spec.pos,
						spec.pos,
						spec.color,
						EntityRole.PROPELLANT,
						Category.PROPELLANT_MARKER,
						baseTick,
						spec.spawnTick,
						spec.spawnTick,
						spec.spawnTick,
						spec.totalCount,
						spec.pos,
						spec.vel,
						spec.vel,
						spec.initialFuse,
						spec.initialFuse,
						null,
						null,
						"",
						"",
						0.0
				));
			}

			int expColor = policy == ColorPolicy.MONOCHROME_PER_TRACE ? monoColor : COLOR_EXPLOSION;
			int emLabelColor = policy == ColorPolicy.MONOCHROME_PER_TRACE
					? TrajectoryHudFormatter.ensureReadableOnDark(monoColor | 0xFF000000)
					: COLOR_EM_LABEL;
			Map<String, List<ExplosionPoint>> labelClustersBySpot = new LinkedHashMap<>();
			Set<String> drawnExplosionSpots = new HashSet<>();
			for (ExplosionPoint exp : trace.explosions()) {
				String quantizedSpot = quantizeCoOrbital(exp.pos());
				if (drawnExplosionSpots.add(quantizedSpot)) {
					appendExplosionMarker(exp.pos(), expColor, allLines, allPoints, boundsAcc);
				}
				pickables.add(new PickableElement(
						traceKey,
						trace.runId(),
						exp.pos(),
						exp.pos(),
						expColor,
						null,
						Category.EXPLOSION_MARKER,
						baseTick,
						exp.tick(),
						exp.tick(),
						exp.tick(),
						exp.count(),
						exp.pos(),
						Vec3d.ZERO,
						Vec3d.ZERO,
						0,
						0,
						null,
						null,
						"",
						"",
						exp.radius(),
						exp.emWave(),
						exp.emWaveTotal(),
						exp.emOrderStart(),
						exp.emOrderEnd(),
						exp.sourceEntityIdMin(),
						exp.sourceEntityIdMax()
				));
				if (exp.emWaveTotal() >= 2 && exp.emWave() > 0) {
					String spotKey = exp.tick() + "|" + quantizedSpot;
					labelClustersBySpot.computeIfAbsent(spotKey, k -> new ArrayList<>()).add(exp);
				}
			}
			// Detect spots that receive explosions across multiple ticks within this trace
			Map<String, Set<Long>> ticksPerLabelSpot = new HashMap<>();
			for (List<ExplosionPoint> spotWaves : labelClustersBySpot.values()) {
				ExplosionPoint first = spotWaves.getFirst();
				ticksPerLabelSpot.computeIfAbsent(quantizeCoOrbital(first.pos()), k -> new HashSet<>()).add(first.tick());
			}
			// Stack labels slightly when different ticks or overlaid traces explode at the exact same quantized spot
			for (List<ExplosionPoint> spotWaves : labelClustersBySpot.values()) {
				ExplosionPoint first = spotWaves.getFirst();
				String posOnlyKey = quantizeCoOrbital(first.pos());
				int stackIdx = verticalStackByPos.merge(posOnlyKey, 1, Integer::sum) - 1;
				StringBuilder lblText = new StringBuilder(24);
				int waveCount = spotWaves.size();
				int shown = waveCount > 4 ? 3 : waveCount;
				for (int i = 0; i < shown; i++) {
					if (i > 0) lblText.append(',');
					lblText.append('#').append(spotWaves.get(i).emWave());
				}
				if (waveCount > 4) {
					lblText.append(",+").append(waveCount - shown);
				}
				long relTick = first.tick() - baseTick;
				if (ticksPerLabelSpot.getOrDefault(posOnlyKey, Set.of()).size() > 1) {
					lblText.append(" GT").append(relTick);
				}
				Vec3d labelPos = first.pos().add(0.0, 0.42 + stackIdx * 0.28, 0.0);
				explosionLabels.add(new ExplosionLabel(
						labelPos,
						lblText.toString(),
						emLabelColor,
						relTick
				));
			}

			int layerLines = allLines.size() - linesBefore;
			int displayColor = policy == ColorPolicy.MONOCHROME_PER_TRACE
					? monoColor
					: pickPrimarySingleDisplayColor(orderedTracks, trackColors, monoColor);

			summaries.add(new TraceLayerSummary(
					traceKey,
					trace.runId(),
					trace.sourceFile(),
					displayColor,
					Math.max(1, distinctColors.size()),
					warheadCount,
					propellantCount,
					totalCollisions,
					trace.explosions().size(),
					layerLines
			));

			if (!pickables.isEmpty() && boundsAcc.hasPoints) {
				pickGroups.add(new TracePickGroup(
						traceKey,
						trace.runId(),
						boundsAcc.build(BOUNDS_PADDING),
						List.copyOf(pickables)
				));
			}
		}

		return new MultiRenderScene(
				effectiveMode,
				policy,
				List.copyOf(summaries),
				List.copyOf(allLines),
				List.copyOf(allPoints),
				List.copyOf(pickGroups),
				List.copyOf(explosionLabels)
		);
	}

	/**
	 * Assigns colors in single-trace mode strictly by spawn GT (birth tick) in ascending order,
	 * so all TNTs spawned on the same GT share one timing color regardless of position or role.
	 */
	static Map<Integer, Integer> assignClusterGtColors(List<EntityTrack> orderedTracks) {
		Map<Integer, Integer> result = new HashMap<>();

		TreeSet<Long> spawnTicks = new TreeSet<>();
		for (EntityTrack t : orderedTracks) {
			spawnTicks.add(t.spawnTick());
		}

		Map<Long, Integer> colorBySpawnTick = new HashMap<>();
		int slot = 0;
		for (Long gt : spawnTicks) {
			colorBySpawnTick.put(gt, WARHEAD_COLORS[slot % WARHEAD_COLORS.length]);
			slot++;
		}

		for (EntityTrack t : orderedTracks) {
			result.put(t.entityId(), colorBySpawnTick.getOrDefault(t.spawnTick(), WARHEAD_COLORS[0]));
		}
		return result;
	}

	public static int pickUnusedPaletteColor(Set<Integer> currentlyUsedColors) {
		for (int candidate : MULTI_TRACE_PALETTE) {
			if (currentlyUsedColors == null || !currentlyUsedColors.contains(candidate)) {
				return candidate;
			}
		}
		int idx = currentlyUsedColors.size() % MULTI_TRACE_PALETTE.length;
		return MULTI_TRACE_PALETTE[idx];
	}

	public static String defaultTraceKey(String runId) {
		String preset = TraceFileResolver.extractPresetName(runId);
		return (preset != null && !preset.isBlank()) ? preset : runId;
	}

	private static int pickPrimarySingleDisplayColor(
			List<EntityTrack> orderedTracks,
			Map<Integer, Integer> trackColors,
			int fallback
	) {
		for (EntityTrack t : orderedTracks) {
			if (t.role() == EntityRole.WARHEAD) {
				return trackColors.getOrDefault(t.entityId(), WARHEAD_COLORS[0]);
			}
		}
		for (EntityTrack t : orderedTracks) {
			return trackColors.getOrDefault(t.entityId(), COLOR_PROPELLANT);
		}
		return fallback;
	}

	private static void appendWarheadTrack(
			String traceKey,
			String runId,
			long baseTick,
			EntityTrack track,
			int color,
			ColorPolicy policy,
			RenderMode mode,
			Set<String> claimedFlightSegments,
			Set<String> claimedFlightNodes,
			List<LineSegment> lines,
			List<PointMarker> points,
			List<PickableElement> pickables,
			BoundsAccumulator bounds
	) {
		List<TickSample> samples = track.samples();
		if (samples.isEmpty()) {
			return;
		}

		int nodeCrossColor = policy == ColorPolicy.MONOCHROME_PER_TRACE ? color : COLOR_WARHEAD_NODE;
		Vec3d originPos = track.originPos() != null ? track.originPos() : samples.getFirst().pos();

		TickSample prevSample = null;
		for (int i = 0; i < samples.size(); i++) {
			TickSample s = samples.get(i);
			Vec3d segStart = s.fromMove() && s.moveStart() != null
					? s.moveStart()
					: (prevSample != null ? prevSample.pos() : null);
			long startTick = s.fromMove() && s.moveStart() != null
					? Math.max(track.spawnTick(), s.tick() - 1)
					: (prevSample != null ? prevSample.tick() : s.tick());

			boolean hasPrevAtStart = prevSample != null && prevSample.tick() == startTick;
			Vec3d startVel = prevSample != null ? prevSample.vel() : s.vel();
			Integer startFuse;
			if (prevSample != null) {
				startFuse = prevSample.fuse();
			} else if (s.fuse() != null && s.tick() > startTick) {
				startFuse = Integer.valueOf(s.fuse() + (int) (s.tick() - startTick));
			} else {
				startFuse = s.fuse();
			}
			Vec3d startImpulseDv = hasPrevAtStart ? prevSample.impulseDv() : null;
			String startCollisionAxes = hasPrevAtStart ? prevSample.collisionAxes() : "";

			if (segStart != null) {
				boolean skipDirect = (mode == RenderMode.AXIS && s.collision());
				if (!skipDirect) {
					List<Vec3d> chain = new ArrayList<>(2 + (s.subWaypoints() != null ? s.subWaypoints().size() : 0));
					chain.add(segStart);
					if (s.subWaypoints() != null && !s.subWaypoints().isEmpty()) {
						chain.addAll(s.subWaypoints());
					}
					chain.add(s.pos());
					for (int leg = 0; leg < chain.size() - 1; leg++) {
						Vec3d legA = chain.get(leg);
						Vec3d legB = chain.get(leg + 1);
						if (legA.distanceTo(legB) > EPS && claimedFlightSegments.add(directedSegmentKey(legA, legB))) {
							lines.add(new LineSegment(legA, legB, color, 3.0f, Category.WARHEAD_LINE));
							bounds.include(legA);
							bounds.include(legB);
							pickables.add(new PickableElement(
									traceKey,
									runId,
									legA,
									legB,
									color,
									EntityRole.WARHEAD,
									Category.WARHEAD_LINE,
									baseTick,
									track.spawnTick(),
									startTick,
									s.tick(),
									track.maxCount(),
									originPos,
									startVel,
									s.vel(),
									startFuse,
									s.fuse(),
									startImpulseDv,
									s.impulseDv(),
									startCollisionAxes,
									s.collisionAxes(),
									0.0
							));
						}
					}
				}
			}

			if (claimedFlightNodes.add(quantizeCoOrbital(s.pos()))) {
				addCross3D(lines, s.pos(), 0.08, nodeCrossColor, 2.0f, Category.WARHEAD_NODE);
				points.add(new PointMarker(s.pos(), color, 5.0f, Category.WARHEAD_NODE));
				bounds.include(s.pos());

				if (samples.size() == 1) {
					pickables.add(new PickableElement(
							traceKey,
							runId,
							s.pos(),
							s.pos(),
							color,
							EntityRole.WARHEAD,
							Category.WARHEAD_NODE,
							baseTick,
							track.spawnTick(),
							s.tick(),
							s.tick(),
							track.maxCount(),
							originPos,
							s.vel(),
							s.vel(),
							s.fuse(),
							s.fuse(),
							s.impulseDv(),
							s.impulseDv(),
							s.collisionAxes(),
							s.collisionAxes(),
							0.0
					));
				}
			}

			prevSample = s;
		}
	}

	private static void appendPropellantTrack(
			String traceKey,
			String runId,
			long baseTick,
			EntityTrack track,
			int color,
			Map<String, PropellantMarkerSpec> propellantMarkers,
			Set<String> claimedFlightSegments,
			Set<String> claimedFlightNodes,
			List<LineSegment> lines,
			List<PointMarker> points,
			List<PickableElement> pickables,
			BoundsAccumulator bounds
	) {
		List<TickSample> samples = track.samples();
		if (samples.isEmpty()) {
			return;
		}

		TickSample firstSample = samples.getFirst();
		Vec3d first = firstSample.fromMove() && firstSample.moveStart() != null
				? firstSample.moveStart()
				: firstSample.pos();
		Vec3d originPos = track.originPos() != null ? track.originPos() : first;
		recordPropellantMarker(
				propellantMarkers, first, color, track.spawnTick(),
				track.maxCount(), firstSample.vel(), track.initialFuse()
		);

		TickSample prev = null;
		Vec3d lastPos = first;
		for (int i = 0; i < samples.size(); i++) {
			TickSample s = samples.get(i);
			Vec3d segStart = s.fromMove() && s.moveStart() != null
					? s.moveStart()
					: (prev != null ? prev.pos() : null);
			long startTick = s.fromMove() && s.moveStart() != null
					? Math.max(track.spawnTick(), s.tick() - 1)
					: (prev != null ? prev.tick() : s.tick());
			Vec3d cur = s.pos();
			if (segStart != null && segStart.distanceTo(cur) > EPS) {
				claimedFlightNodes.add(quantizeCoOrbital(segStart));
				claimedFlightNodes.add(quantizeCoOrbital(cur));
				if (claimedFlightSegments.add(directedSegmentKey(segStart, cur))) {
					lines.add(new LineSegment(segStart, cur, color, 2.0f, Category.PROPELLANT_LINE));
					points.add(new PointMarker(cur, color, 4.0f, Category.PROPELLANT_MARKER));
					bounds.include(segStart);
					bounds.include(cur);
					boolean hasPrevAtStart = prev != null && prev.tick() == startTick;
					pickables.add(new PickableElement(
							traceKey,
							runId,
							segStart,
							cur,
							color,
							EntityRole.PROPELLANT,
							Category.PROPELLANT_LINE,
							baseTick,
							track.spawnTick(),
							startTick,
							s.tick(),
							track.maxCount(),
							originPos,
							prev != null ? prev.vel() : s.vel(),
							s.vel(),
							prev != null ? prev.fuse() : s.fuse(),
							s.fuse(),
							hasPrevAtStart ? prev.impulseDv() : null,
							s.impulseDv(),
							hasPrevAtStart ? prev.collisionAxes() : "",
							s.collisionAxes(),
							0.0
					));
				}
			}
			prev = s;
			lastPos = cur;
		}
		if (lastPos.distanceTo(first) > EPS) {
			recordPropellantMarker(
					propellantMarkers, lastPos, color, track.spawnTick(),
					track.maxCount(), prev != null ? prev.vel() : Vec3d.ZERO, prev != null ? prev.fuse() : null
			);
		}
	}

	private static void recordPropellantMarker(
			Map<String, PropellantMarkerSpec> markers,
			Vec3d pos,
			int color,
			long spawnTick,
			int count,
			Vec3d vel,
			Integer initialFuse
	) {
		String key = posKey(pos) + "|" + color + "|" + spawnTick;
		PropellantMarkerSpec spec = markers.get(key);
		if (spec == null) {
			markers.put(key, new PropellantMarkerSpec(pos, color, spawnTick, count, vel, initialFuse));
		} else {
			spec.totalCount += count;
		}
	}

	private static void appendCollisionMarker(
			Vec3d pos,
			int color,
			List<LineSegment> lines,
			List<PointMarker> points,
			BoundsAccumulator bounds
	) {
		addCross3D(lines, pos, 0.18, color, 2.5f, Category.COLLISION_MARKER);
		points.add(new PointMarker(pos, color, 7.0f, Category.COLLISION_MARKER));
		bounds.include(pos);
	}

	private static void appendAxisCollisionGeometry(
			String traceKey,
			String runId,
			long baseTick,
			EntityTrack track,
			CollisionStep col,
			ColorPolicy policy,
			int monoColor,
			Set<String> claimedFlightSegments,
			List<LineSegment> lines,
			List<PointMarker> points,
			List<PickableElement> pickables,
			BoundsAccumulator bounds
	) {
		Vec3d p0 = col.before();
		Vec3d act = col.actual();
		Vec3d req = col.requested();
		Vec3d originPos = track.originPos() != null
				? track.originPos()
				: (track.samples().isEmpty() ? p0 : track.samples().getFirst().pos());
		TickSample colSample = findSampleAtTick(track.samples(), col.tick());
		Vec3d sampleVel = colSample != null ? colSample.vel() : act;
		Integer sampleFuse = colSample != null ? colSample.fuse() : null;
		Vec3d sampleDv = colSample != null ? colSample.impulseDv() : null;
		String axes = col.axesLabel();

		int yColor = policy == ColorPolicy.MONOCHROME_PER_TRACE ? monoColor : COLOR_AXIS_Y_LEG;
		int xzColor = policy == ColorPolicy.MONOCHROME_PER_TRACE ? monoColor : COLOR_AXIS_XZ_LEG;
		int reqColor = policy == ColorPolicy.MONOCHROME_PER_TRACE ? monoColor : COLOR_AXIS_REQUESTED;
		int clipColor = policy == ColorPolicy.MONOCHROME_PER_TRACE ? monoColor : COLOR_AXIS_CLIPPED;

		// 1. Y-first leg
		Vec3d pY = new Vec3d(p0.x(), p0.y() + act.y(), p0.z());
		if (Math.abs(act.y()) > EPS && claimedFlightSegments.add("axisY|" + directedSegmentKey(p0, pY))) {
			lines.add(new LineSegment(p0, pY, yColor, 3.5f, Category.AXIS_Y_LEG));
			points.add(new PointMarker(pY, yColor, 5.0f, Category.AXIS_Y_LEG));
			bounds.include(p0);
			bounds.include(pY);
			pickables.add(new PickableElement(
					traceKey, runId, p0, pY, yColor, track.role(),
					Category.AXIS_Y_LEG, baseTick, track.spawnTick(), col.tick(), col.tick(), track.maxCount(),
					originPos, sampleVel, sampleVel, sampleFuse, sampleFuse, sampleDv, sampleDv, axes, axes, 0.0
			));
		}

		// 2. X/Z legs following MC Entity.collideWithShapes order (Z first if |reqZ| > |reqX|)
		boolean zBeforeX = Math.abs(req.z()) > Math.abs(req.x());
		Vec3d pMid = zBeforeX
				? new Vec3d(pY.x(), pY.y(), pY.z() + act.z())
				: new Vec3d(pY.x() + act.x(), pY.y(), pY.z());
		Vec3d pEnd = col.after();

		if (pY.distanceTo(pMid) > EPS && claimedFlightSegments.add("axisXZ|" + directedSegmentKey(pY, pMid))) {
			lines.add(new LineSegment(pY, pMid, xzColor, 3.5f, Category.AXIS_XZ_LEG));
			bounds.include(pY);
			bounds.include(pMid);
			pickables.add(new PickableElement(
					traceKey, runId, pY, pMid, xzColor, track.role(),
					Category.AXIS_XZ_LEG, baseTick, track.spawnTick(), col.tick(), col.tick(), track.maxCount(),
					originPos, sampleVel, sampleVel, sampleFuse, sampleFuse, sampleDv, sampleDv, axes, axes, 0.0
			));
		}
		if (pMid.distanceTo(pEnd) > EPS && claimedFlightSegments.add("axisXZ|" + directedSegmentKey(pMid, pEnd))) {
			lines.add(new LineSegment(pMid, pEnd, xzColor, 3.5f, Category.AXIS_XZ_LEG));
			bounds.include(pMid);
			bounds.include(pEnd);
			pickables.add(new PickableElement(
					traceKey, runId, pMid, pEnd, xzColor, track.role(),
					Category.AXIS_XZ_LEG, baseTick, track.spawnTick(), col.tick(), col.tick(), track.maxCount(),
					originPos, sampleVel, sampleVel, sampleFuse, sampleFuse, sampleDv, sampleDv, axes, axes, 0.0
			));
		}

		// 3. Requested vector & clipped overshoot
		Vec3d pReq = p0.add(req);
		if (p0.distanceTo(pReq) > EPS && claimedFlightSegments.add("axisReq|" + directedSegmentKey(p0, pReq))) {
			lines.add(new LineSegment(p0, pReq, reqColor, 2.0f, Category.AXIS_REQUESTED));
			points.add(new PointMarker(pReq, reqColor, 5.0f, Category.AXIS_REQUESTED));
			bounds.include(p0);
			bounds.include(pReq);
		}
		if (pEnd.distanceTo(pReq) > EPS && claimedFlightSegments.add("axisClip|" + directedSegmentKey(pEnd, pReq))) {
			lines.add(new LineSegment(pEnd, pReq, clipColor, 2.5f, Category.AXIS_CLIPPED));
			bounds.include(pEnd);
			bounds.include(pReq);
		}
	}

	private static TickSample findSampleAtTick(List<TickSample> samples, long tick) {
		for (TickSample s : samples) {
			if (s.tick() == tick) {
				return s;
			}
		}
		return null;
	}

	private static void appendExplosionMarker(
			Vec3d pos,
			int color,
			List<LineSegment> lines,
			List<PointMarker> points,
			BoundsAccumulator bounds
	) {
		addCross3D(lines, pos, 0.45, color, 3.0f, Category.EXPLOSION_MARKER);
		addWireframeCube(lines, pos, 0.22, color, 2.5f, Category.EXPLOSION_MARKER);
		points.add(new PointMarker(pos, color, 8.0f, Category.EXPLOSION_MARKER));
		bounds.include(pos);
	}

	private static void addCross3D(
			List<LineSegment> lines,
			Vec3d center,
			double half,
			int color,
			float width,
			Category category
	) {
		lines.add(new LineSegment(center.add(-half, 0, 0), center.add(half, 0, 0), color, width, category));
		lines.add(new LineSegment(center.add(0, -half, 0), center.add(0, half, 0), color, width, category));
		lines.add(new LineSegment(center.add(0, 0, -half), center.add(0, 0, half), color, width, category));
	}

	private static void addWireframeCube(
			List<LineSegment> lines,
			Vec3d c,
			double h,
			int color,
			float width,
			Category category
	) {
		Vec3d p000 = c.add(-h, -h, -h);
		Vec3d p100 = c.add(h, -h, -h);
		Vec3d p101 = c.add(h, -h, h);
		Vec3d p001 = c.add(-h, -h, h);
		Vec3d p010 = c.add(-h, h, -h);
		Vec3d p110 = c.add(h, h, -h);
		Vec3d p111 = c.add(h, h, h);
		Vec3d p011 = c.add(-h, h, h);

		// Bottom square
		lines.add(new LineSegment(p000, p100, color, width, category));
		lines.add(new LineSegment(p100, p101, color, width, category));
		lines.add(new LineSegment(p101, p001, color, width, category));
		lines.add(new LineSegment(p001, p000, color, width, category));
		// Top square
		lines.add(new LineSegment(p010, p110, color, width, category));
		lines.add(new LineSegment(p110, p111, color, width, category));
		lines.add(new LineSegment(p111, p011, color, width, category));
		lines.add(new LineSegment(p011, p010, color, width, category));
		// Vertical edges
		lines.add(new LineSegment(p000, p010, color, width, category));
		lines.add(new LineSegment(p100, p110, color, width, category));
		lines.add(new LineSegment(p101, p111, color, width, category));
		lines.add(new LineSegment(p001, p011, color, width, category));
	}

	private static boolean isValidVec3(double[] arr) {
		return arr != null && arr.length >= 3
				&& Double.isFinite(arr[0]) && Double.isFinite(arr[1]) && Double.isFinite(arr[2]);
	}

	private static Vec3d vec(double[] arr) {
		return new Vec3d(arr[0], arr[1], arr[2]);
	}

	private static String posKey(Vec3d p) {
		return Math.round(p.x() * 100.0) + "|" + Math.round(p.y() * 100.0) + "|" + Math.round(p.z() * 100.0);
	}

	/** 2cm (0.02 block) spatial quantization for co-orbital trajectory deduplication. */
	private static String quantizeCoOrbital(Vec3d p) {
		return Math.round(p.x() * 50.0) + "," + Math.round(p.y() * 50.0) + "," + Math.round(p.z() * 50.0);
	}

	/** Directed segment key so co-orbital ascents deduplicate while opposite return legs remain visible. */
	private static String directedSegmentKey(Vec3d a, Vec3d b) {
		return quantizeCoOrbital(a) + "->" + quantizeCoOrbital(b);
	}

	private static final class PropellantMarkerSpec {
		final Vec3d pos;
		final int color;
		final long spawnTick;
		int totalCount;
		final Vec3d vel;
		final Integer initialFuse;

		PropellantMarkerSpec(Vec3d pos, int color, long spawnTick, int totalCount, Vec3d vel, Integer initialFuse) {
			this.pos = pos;
			this.color = color;
			this.spawnTick = spawnTick;
			this.totalCount = totalCount;
			this.vel = vel != null ? vel : Vec3d.ZERO;
			this.initialFuse = initialFuse;
		}
	}

	private static final class BoundsAccumulator {
		double minX = Double.POSITIVE_INFINITY;
		double minY = Double.POSITIVE_INFINITY;
		double minZ = Double.POSITIVE_INFINITY;
		double maxX = Double.NEGATIVE_INFINITY;
		double maxY = Double.NEGATIVE_INFINITY;
		double maxZ = Double.NEGATIVE_INFINITY;
		boolean hasPoints = false;

		void include(Vec3d p) {
			hasPoints = true;
			if (p.x() < minX) minX = p.x();
			if (p.y() < minY) minY = p.y();
			if (p.z() < minZ) minZ = p.z();
			if (p.x() > maxX) maxX = p.x();
			if (p.y() > maxY) maxY = p.y();
			if (p.z() > maxZ) maxZ = p.z();
		}

		Aabb3d build(double pad) {
			if (!hasPoints) {
				return new Aabb3d(0, 0, 0, 0, 0, 0);
			}
			return new Aabb3d(
					minX - pad, minY - pad, minZ - pad,
					maxX + pad, maxY + pad, maxZ + pad
			);
		}
	}

	private static final class ExplosionAccumulator {
		final long tick;
		final Vec3d pos;
		final double radius;
		final int emWave;
		final int emOrderStart;
		int emOrderEnd;
		int count;
		Integer sourceEntityIdMin;
		Integer sourceEntityIdMax;

		ExplosionAccumulator(long tick, Vec3d pos, double radius, int emWave, int emOrderStart, int emOrderEnd) {
			this.tick = tick;
			this.pos = pos;
			this.radius = radius;
			this.emWave = emWave;
			this.emOrderStart = emOrderStart;
			this.emOrderEnd = emOrderEnd;
		}

		void mergeSourceIds(Integer minId, Integer maxId) {
			if (minId != null) {
				if (this.sourceEntityIdMin == null || minId < this.sourceEntityIdMin) {
					this.sourceEntityIdMin = minId;
				}
			}
			if (maxId != null) {
				if (this.sourceEntityIdMax == null || maxId > this.sourceEntityIdMax) {
					this.sourceEntityIdMax = maxId;
				}
			}
		}
	}

	private static final class RawTickState {
		final long tick;
		Vec3d pos;
		Vec3d vel = Vec3d.ZERO;
		boolean hasExplicitVel = false;
		long lastVelSeq = -1L;
		Integer fuse;
		boolean fromMove = false;
		Vec3d moveStart;
		final List<Vec3d> subWaypoints = new ArrayList<>();
		boolean collision = false;
		String collisionAxes = "";

		RawTickState(long tick, Vec3d pos) {
			this.tick = tick;
			this.pos = pos;
		}

		RawTickState copy() {
			RawTickState c = new RawTickState(this.tick, this.pos);
			c.vel = this.vel;
			c.hasExplicitVel = this.hasExplicitVel;
			c.lastVelSeq = this.lastVelSeq;
			c.fuse = this.fuse;
			c.fromMove = this.fromMove;
			c.moveStart = this.moveStart;
			c.subWaypoints.addAll(this.subWaypoints);
			c.collision = this.collision;
			c.collisionAxes = this.collisionAxes;
			return c;
		}
	}

	private static final class ImpulseTickState {
		Vec3d totalDv = Vec3d.ZERO;
		Vec3d latestVelAfter;
		long latestSeq = -1L;
	}

	private static final class TrackAccumulator {
		final int entityId;
		int entityIdMin;
		int entityIdMax;
		int maxCount = 1;
		boolean foldedClusterSource = false;
		Long firstSeenTick;
		Long explicitSpawnTick;
		Integer initialFuse;

		final Map<Long, RawTickState> stateByTick = new LinkedHashMap<>();
		final Map<Long, ImpulseTickState> impulseByTick = new HashMap<>();
		final List<CollisionStep> collisions = new ArrayList<>();
		Vec3d firstPos;
		double totalActualDistance;
		double maxHorizontalSpan;
		double maxActualStep;

		TrackAccumulator(int entityId) {
			this.entityId = entityId;
			this.entityIdMin = entityId;
			this.entityIdMax = entityId;
		}

		/**
		 * Creates a diverged child track from a folded parent cluster so EM-split or collision-diverged
		 * sub-entities retain their true cannon spawnTick, initialFuse, originPos, and pre-split anchor sample.
		 */
		TrackAccumulator forkChild(int childEntityId, long splitTick) {
			TrackAccumulator child = new TrackAccumulator(childEntityId);
			child.firstSeenTick = this.firstSeenTick;
			child.explicitSpawnTick = this.explicitSpawnTick;
			child.initialFuse = this.initialFuse;
			child.firstPos = this.firstPos;
			child.totalActualDistance = this.totalActualDistance;
			child.maxHorizontalSpan = this.maxHorizontalSpan;
			child.maxActualStep = this.maxActualStep;

			RawTickState anchor = null;
			for (RawTickState st : this.stateByTick.values()) {
				if (st.tick < splitTick) {
					anchor = st;
				}
			}
			if (anchor != null) {
				child.stateByTick.put(anchor.tick, anchor.copy());
				ImpulseTickState anchorImp = this.impulseByTick.get(anchor.tick);
				if (anchorImp != null) {
					ImpulseTickState impCopy = new ImpulseTickState();
					impCopy.totalDv = anchorImp.totalDv;
					impCopy.latestVelAfter = anchorImp.latestVelAfter;
					impCopy.latestSeq = anchorImp.latestSeq;
					child.impulseByTick.put(anchor.tick, impCopy);
				}
			}
			return child;
		}

		boolean hasGeometry() {
			return !stateByTick.isEmpty();
		}

		void updateClusterMeta(TraceEvent ev) {
			if (firstSeenTick == null || ev.tick < firstSeenTick) {
				firstSeenTick = ev.tick;
			}
			if ("spawn".equals(ev.type)) {
				if (explicitSpawnTick == null || ev.tick < explicitSpawnTick) {
					explicitSpawnTick = ev.tick;
				}
			}
			if (initialFuse == null && ev.fuse != null) {
				initialFuse = ev.fuse;
			}
			if (ev.count != null && ev.count > maxCount) {
				maxCount = ev.count;
			}
			if (ev.entityIdMin != null && ev.entityIdMax != null && ev.entityIdMax > ev.entityIdMin) {
				foldedClusterSource = true;
				if (ev.entityIdMin < entityIdMin) entityIdMin = ev.entityIdMin;
				if (ev.entityIdMax > entityIdMax) entityIdMax = ev.entityIdMax;
			}
		}

		void recordPointSample(long tick, long seq, Vec3d pos, Vec3d vel, Integer fuse, boolean isSpawn) {
			if (isSpawn && (explicitSpawnTick == null || tick < explicitSpawnTick)) {
				explicitSpawnTick = tick;
			}
			trackSpan(pos);
			RawTickState st = stateByTick.get(tick);
			if (st == null) {
				st = new RawTickState(tick, pos);
				if (vel != null) {
					st.vel = vel;
					st.hasExplicitVel = true;
					st.lastVelSeq = seq;
				}
				st.fuse = fuse;
				stateByTick.put(tick, st);
			} else {
				if (st.fuse == null && fuse != null) {
					st.fuse = fuse;
				}
				if (!st.hasExplicitVel && vel != null) {
					st.vel = vel;
					st.hasExplicitVel = true;
					st.lastVelSeq = seq;
				}
			}
		}

		void recordMove(
				long tick,
				long seq,
				Vec3d before,
				Vec3d after,
				Vec3d actual,
				Vec3d vel,
				Integer fuse,
				CollisionStep collision
		) {
			trackSpan(before);
			trackSpan(after);
			double stepLen = actual.length();
			totalActualDistance += stepLen;
			if (stepLen > maxActualStep) {
				maxActualStep = stepLen;
			}
			if (collision != null) {
				collisions.add(collision);
			}
			RawTickState st = stateByTick.computeIfAbsent(tick, t -> new RawTickState(t, after));
			if (st.fromMove) {
				// Multiple moves in the same tick (e.g. MoverType.PISTON from slime block + MoverType.SELF):
				// preserve the earliest moveStart and record intermediate waypoint(s) so no segment is dropped.
				if (st.pos != null && (st.subWaypoints.isEmpty() || st.subWaypoints.getLast().distanceTo(st.pos) > EPS)) {
					st.subWaypoints.add(st.pos);
				}
				if (before != null && (st.subWaypoints.isEmpty() || st.subWaypoints.getLast().distanceTo(before) > EPS)) {
					st.subWaypoints.add(before);
				}
				st.pos = after;
			} else {
				st.pos = after;
				st.fromMove = true;
				st.moveStart = before;
			}
			if (vel != null) {
				st.vel = vel;
				st.hasExplicitVel = true;
				st.lastVelSeq = seq;
			}
			if (fuse != null) {
				st.fuse = fuse;
			}
			if (collision != null) {
				st.collision = true;
				st.collisionAxes = collision.axesLabel();
			}
		}

		void recordImpulse(long tick, long seq, Vec3d dv, Vec3d velAfter) {
			ImpulseTickState imp = impulseByTick.computeIfAbsent(tick, k -> new ImpulseTickState());
			imp.totalDv = imp.totalDv.add(dv);
			if (velAfter != null && seq >= imp.latestSeq) {
				imp.latestVelAfter = velAfter;
				imp.latestSeq = seq;
			}
		}

		private void trackSpan(Vec3d pos) {
			if (firstPos == null) {
				firstPos = pos;
				return;
			}
			double h = firstPos.horizontalDistanceTo(pos);
			if (h > maxHorizontalSpan) {
				maxHorizontalSpan = h;
			}
		}

		EntityTrack build() {
			EntityRole role = (maxHorizontalSpan >= 1.0 || maxActualStep >= 1.0 || totalActualDistance >= 4.0)
					? EntityRole.WARHEAD
					: EntityRole.PROPELLANT;
			long spawnGt = explicitSpawnTick != null
					? explicitSpawnTick
					: (firstSeenTick != null
							? firstSeenTick
							: (stateByTick.isEmpty() ? 0L : stateByTick.keySet().iterator().next()));
			boolean hasExplicitSpawn = explicitSpawnTick != null;

			List<TickSample> samples = new ArrayList<>(stateByTick.size());
			for (RawTickState st : stateByTick.values()) {
				ImpulseTickState imp = impulseByTick.get(st.tick);
				Vec3d dv = imp != null ? imp.totalDv : null;
				Vec3d resolvedVel = st.vel;
				// If an explosion impulse occurred AFTER this entity's move on the same tick (higher seq),
				// or if no explicit move/spawn velocity was recorded, expose the authoritative post-impulse velocity.
				if (imp != null && imp.latestVelAfter != null
						&& (!st.hasExplicitVel || imp.latestSeq > st.lastVelSeq)) {
					resolvedVel = imp.latestVelAfter;
				}
				Integer resolvedFuse = st.fuse;
				if (resolvedFuse == null && initialFuse != null && st.tick >= spawnGt) {
					resolvedFuse = Integer.valueOf(Math.max(0, initialFuse - (int) (st.tick - spawnGt)));
				}
				samples.add(new TickSample(
						st.tick,
						st.pos,
						resolvedVel,
						resolvedFuse,
						dv,
						st.collisionAxes,
						st.fromMove,
						st.moveStart,
						st.collision,
						st.subWaypoints.isEmpty() ? List.of() : List.copyOf(st.subWaypoints)
				));
			}

			Vec3d origin = firstPos != null
					? firstPos
					: (samples.isEmpty() ? Vec3d.ZERO : samples.getFirst().pos());

			return new EntityTrack(
					entityId,
					entityIdMin,
					entityIdMax,
					maxCount,
					spawnGt,
					hasExplicitSpawn,
					initialFuse,
					origin,
					role,
					List.copyOf(samples),
					List.copyOf(collisions),
					totalActualDistance,
					maxHorizontalSpan,
					maxActualStep
			);
		}
	}
}
