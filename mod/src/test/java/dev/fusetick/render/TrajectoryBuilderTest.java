package dev.fusetick.render;

import dev.fusetick.render.TrajectoryData.Category;
import dev.fusetick.render.TrajectoryData.ColorPolicy;
import dev.fusetick.render.TrajectoryData.EntityRole;
import dev.fusetick.render.TrajectoryData.HoverHit;
import dev.fusetick.render.TrajectoryData.HudInfoMode;
import dev.fusetick.render.TrajectoryData.LineSegment;
import dev.fusetick.render.TrajectoryData.MultiRenderScene;
import dev.fusetick.render.TrajectoryData.ParsedTrace;
import dev.fusetick.render.TrajectoryData.RenderScene;
import dev.fusetick.render.TrajectoryData.TraceLayerInput;
import dev.fusetick.render.TrajectoryData.Vec3d;
import dev.fusetick.render.TrajectoryHudFormatter.HudCard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class TrajectoryBuilderTest {

	private static final List<String> SAMPLE_JSONL = List.of(
			// Propellant stack (stationary, resting on ground)
			"{\"seq\":1,\"tick\":100,\"type\":\"spawn\",\"count\":10,\"entityId\":2,\"entityIdMin\":2,\"entityIdMax\":11,\"pos\":[0.5,257.0,-13.5],\"vel\":[0.0,0.0,0.0],\"fuse\":80}",
			"{\"seq\":2,\"tick\":101,\"type\":\"move\",\"count\":10,\"entityId\":2,\"entityIdMin\":2,\"entityIdMax\":11,\"pos\":[0.5,257.0,-13.5],\"vel\":[0.0,0.0,0.0],\"requested\":[0.0,-0.04,0.0],\"actual\":[0.0,0.0,0.0],\"hitX\":false,\"hitY\":true,\"hitZ\":false,\"onGround\":true}",
			// Propellant explosion
			"{\"seq\":3,\"tick\":180,\"type\":\"explosion\",\"count\":10,\"explosionId\":1,\"explosionCount\":10,\"pos\":[0.5,257.06125,-13.5],\"radius\":4.0}",
			// Malformed & blank lines should be tolerated gracefully
			"",
			"{not-valid-json",
			// Warhead: Y-first ceiling hit on launch tick (|reqZ| > |reqX| => Y then Z then X)
			"{\"seq\":4,\"tick\":180,\"type\":\"tick_pre\",\"count\":2,\"entityId\":22,\"entityIdMin\":22,\"entityIdMax\":23,\"pos\":[0.5,259.0,-13.5],\"vel\":[0.0,6.50,-7.50],\"fuse\":41}",
			"{\"seq\":5,\"tick\":180,\"type\":\"move\",\"count\":2,\"entityId\":22,\"entityIdMin\":22,\"entityIdMax\":23,\"pos\":[0.5,260.02,-21.0],\"vel\":[0.0,0.0,-7.50],\"requested\":[0.0,6.46,-7.50],\"actual\":[0.0,1.02,-7.50],\"hitX\":false,\"hitY\":true,\"hitZ\":false,\"onGround\":false}",
			// Warhead: free flight next tick
			"{\"seq\":6,\"tick\":181,\"type\":\"move\",\"count\":2,\"entityId\":22,\"entityIdMin\":22,\"entityIdMax\":23,\"pos\":[0.5,259.98,-28.35],\"vel\":[0.0,-0.04,-7.35],\"requested\":[0.0,-0.04,-7.35],\"actual\":[0.0,-0.04,-7.35],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
			// Warhead explosion
			"{\"seq\":7,\"tick\":220,\"type\":\"explosion\",\"explosionId\":11,\"sourceEntityId\":22,\"pos\":[0.5,240.0,-180.0],\"radius\":4.0}"
	);

	@Test
	void parseAndBuildTickSceneDistinguishesRolesCollisionsAndExplosions() {
		ParsedTrace parsed = TrajectoryBuilder.parseLines(SAMPLE_JSONL, "test_cannon");
		assertEquals(7, parsed.eventCount());
		assertEquals(1, parsed.malformedLines());
		assertEquals(2, parsed.tracks().size());
		assertEquals(2, parsed.explosions().size());

		var propellant = parsed.tracks().stream().filter(t -> t.entityId() == 2).findFirst().orElseThrow();
		var warhead = parsed.tracks().stream().filter(t -> t.entityId() == 22).findFirst().orElseThrow();
		assertEquals(EntityRole.PROPELLANT, propellant.role());
		assertEquals(EntityRole.WARHEAD, warhead.role());
		// Stationary on-ground rest collision on propellant is filtered out; warhead ceiling hit is kept
		assertEquals(0, propellant.collisions().size());
		assertEquals(1, warhead.collisions().size());

		RenderScene tickScene = TrajectoryBuilder.buildScene(parsed, RenderMode.TICK);
		assertEquals(RenderMode.TICK, tickScene.mode());
		assertEquals(1, tickScene.warheadTrackCount());
		assertEquals(1, tickScene.propellantTrackCount());
		assertEquals(1, tickScene.collisionCount());
		assertEquals(2, tickScene.explosionCount());

		List<LineSegment> warheadLines = tickScene.lines().stream()
				.filter(l -> l.category() == Category.WARHEAD_LINE).toList();
		assertEquals(2, warheadLines.size());
		// First warhead GT segment: (0.5, 259.0, -13.5) -> (0.5, 260.02, -21.0)
		assertVecEquals(new Vec3d(0.5, 259.0, -13.5), warheadLines.get(0).start());
		assertVecEquals(new Vec3d(0.5, 260.02, -21.0), warheadLines.get(0).end());
		// Second warhead GT segment: (0.5, 260.02, -21.0) -> (0.5, 259.98, -28.35)
		assertVecEquals(new Vec3d(0.5, 260.02, -21.0), warheadLines.get(1).start());
		assertVecEquals(new Vec3d(0.5, 259.98, -28.35), warheadLines.get(1).end());

		// Distinct colors for spawn-GT stages, collision, explosion
		assertTrue(tickScene.lines().stream().anyMatch(l -> l.category() == Category.PROPELLANT_MARKER && l.argbColor() == TrajectoryBuilder.WARHEAD_COLORS[0]));
		assertTrue(tickScene.lines().stream().anyMatch(l -> l.category() == Category.COLLISION_MARKER && l.argbColor() == TrajectoryBuilder.COLOR_COLLISION));
		assertTrue(tickScene.lines().stream().anyMatch(l -> l.category() == Category.EXPLOSION_MARKER && l.argbColor() == TrajectoryBuilder.COLOR_EXPLOSION));
		// TICK mode must NOT emit axis L-shape lines
		assertTrue(tickScene.lines().stream().noneMatch(l -> l.category() == Category.AXIS_Y_LEG || l.category() == Category.AXIS_REQUESTED));
	}

	@Test
	void axisModeBuildsYFirstLShapeAndTruncatedRequestedVector() {
		ParsedTrace parsed = TrajectoryBuilder.parseLines(SAMPLE_JSONL, "test_cannon_axis");
		RenderScene axisScene = TrajectoryBuilder.buildScene(parsed, RenderMode.AXIS);

		List<LineSegment> yLegs = axisScene.lines().stream().filter(l -> l.category() == Category.AXIS_Y_LEG).toList();
		List<LineSegment> xzLegs = axisScene.lines().stream().filter(l -> l.category() == Category.AXIS_XZ_LEG).toList();
		List<LineSegment> reqLines = axisScene.lines().stream().filter(l -> l.category() == Category.AXIS_REQUESTED).toList();
		List<LineSegment> clippedLines = axisScene.lines().stream().filter(l -> l.category() == Category.AXIS_CLIPPED).toList();

		assertEquals(1, yLegs.size());
		assertVecEquals(new Vec3d(0.5, 259.0, -13.5), yLegs.get(0).start());
		assertVecEquals(new Vec3d(0.5, 260.02, -13.5), yLegs.get(0).end());

		assertEquals(1, xzLegs.size());
		assertVecEquals(new Vec3d(0.5, 260.02, -13.5), xzLegs.get(0).start());
		assertVecEquals(new Vec3d(0.5, 260.02, -21.0), xzLegs.get(0).end());

		assertEquals(1, reqLines.size());
		assertVecEquals(new Vec3d(0.5, 259.0, -13.5), reqLines.get(0).start());
		assertVecEquals(new Vec3d(0.5, 265.46, -21.0), reqLines.get(0).end());

		assertEquals(1, clippedLines.size());
		assertVecEquals(new Vec3d(0.5, 260.02, -21.0), clippedLines.get(0).start());
		assertVecEquals(new Vec3d(0.5, 265.46, -21.0), clippedLines.get(0).end());
	}

	@Test
	void axisModeRespectsXBeforeZWhenReqXExceedsReqZ() {
		List<String> lines = List.of(
				"{\"seq\":1,\"tick\":10,\"type\":\"move\",\"entityId\":7,\"pos\":[13.0,66.0,5.0],\"vel\":[3.0,2.0,1.0],\"requested\":[5.0,2.0,1.0],\"actual\":[3.0,2.0,1.0],\"hitX\":true,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		);
		ParsedTrace parsed = TrajectoryBuilder.parseLines(lines, "x_hit");
		RenderScene scene = TrajectoryBuilder.buildScene(parsed, RenderMode.AXIS);

		// before = (10, 64, 4), pY = (10, 66, 4), |reqX|=5 >= |reqZ|=1 => X before Z => pMid = (13, 66, 4), pEnd = (13, 66, 5)
		List<LineSegment> xzLegs = scene.lines().stream().filter(l -> l.category() == Category.AXIS_XZ_LEG).toList();
		assertEquals(2, xzLegs.size());
		assertVecEquals(new Vec3d(10.0, 66.0, 4.0), xzLegs.get(0).start());
		assertVecEquals(new Vec3d(13.0, 66.0, 4.0), xzLegs.get(0).end());
		assertVecEquals(new Vec3d(13.0, 66.0, 4.0), xzLegs.get(1).start());
		assertVecEquals(new Vec3d(13.0, 66.0, 5.0), xzLegs.get(1).end());
	}

	@Test
	void traceFileResolverSupportsLatestExactAndPresetPrefix(@TempDir Path tempDir) throws Exception {
		Path f1 = tempDir.resolve("20261205-100000-1-ladder_v1.jsonl");
		Path f2 = tempDir.resolve("20261205-110000-2-ladder_v2.jsonl");
		Path f3 = tempDir.resolve("20261205-120000-3-probe_east.jsonl");
		Path empty = tempDir.resolve("20261205-130000-4-empty_run.jsonl");

		Files.writeString(f1, "{\"seq\":1,\"tick\":1,\"type\":\"spawn\"}\n", StandardCharsets.UTF_8);
		Files.writeString(f2, "{\"seq\":1,\"tick\":1,\"type\":\"spawn\"}\n", StandardCharsets.UTF_8);
		Files.writeString(f3, "{\"seq\":1,\"tick\":1,\"type\":\"spawn\"}\n", StandardCharsets.UTF_8);
		Files.writeString(empty, "", StandardCharsets.UTF_8);

		Instant base = Instant.parse("2026-12-05T10:00:00Z");
		Files.setLastModifiedTime(f1, FileTime.from(base));
		Files.setLastModifiedTime(f2, FileTime.from(base.plusSeconds(60)));
		Files.setLastModifiedTime(f3, FileTime.from(base.plusSeconds(120)));
		Files.setLastModifiedTime(empty, FileTime.from(base.plusSeconds(180)));

		// "latest" ignores 0-byte empty file and picks f3
		Optional<TraceFileResolver.TraceFileEntry> latest = TraceFileResolver.resolve(tempDir, "latest");
		assertTrue(latest.isPresent());
		assertEquals("20261205-120000-3-probe_east", latest.get().runId());

		// Preset prefix "ladder" picks newest matching ladder file (f2)
		Optional<TraceFileResolver.TraceFileEntry> byPresetPrefix = TraceFileResolver.resolve(tempDir, "ladder");
		assertTrue(byPresetPrefix.isPresent());
		assertEquals("20261205-110000-2-ladder_v2", byPresetPrefix.get().runId());

		// Exact preset name "ladder_v1" picks f1 over newer ladder_v2
		Optional<TraceFileResolver.TraceFileEntry> byExactPreset = TraceFileResolver.resolve(tempDir, "ladder_v1");
		assertTrue(byExactPreset.isPresent());
		assertEquals("20261205-100000-1-ladder_v1", byExactPreset.get().runId());

		// Exact runId
		Optional<TraceFileResolver.TraceFileEntry> byExactRunId = TraceFileResolver.resolve(tempDir, "20261205-100000-1-ladder_v1");
		assertTrue(byExactRunId.isPresent());
		assertEquals(f1, byExactRunId.get().path());
	}

	@Test
	void renderModeParseStrictValidatesInput() {
		assertEquals(RenderMode.TICK, RenderMode.parseStrict("tick"));
		assertEquals(RenderMode.AXIS, RenderMode.parseStrict("AXIS"));
		assertThrows(IllegalArgumentException.class, () -> RenderMode.parseStrict("invalid"));
	}

	@Test
	void collectLoadSuggestionsMergesLatestPresetsAndNewest40RunsWithPrefixFilter(@TempDir Path tempDir) throws Exception {
		Path tracesDir = tempDir.resolve("traces");
		Path salvosDir = tempDir.resolve("salvos");
		Files.createDirectories(tracesDir);
		Files.createDirectories(salvosDir);

		Files.writeString(salvosDir.resolve("claude_high.json"), "{}", StandardCharsets.UTF_8);
		Files.writeString(salvosDir.resolve("ladder_v1.json"), "{}", StandardCharsets.UTF_8);

		Instant base = Instant.parse("2026-12-06T12:00:00Z");
		for (int i = 1; i <= 45; i++) {
			String name = String.format("20261206-12%02d00-%d-run_%02d.jsonl", i % 60, i, i);
			Path f = tracesDir.resolve(name);
			Files.writeString(f, "{\"seq\":1,\"tick\":1,\"type\":\"spawn\"}\n", StandardCharsets.UTF_8);
			Files.setLastModifiedTime(f, FileTime.from(base.plusSeconds(i * 10L)));
		}

		// Empty prefix returns latest + presets + up to 40 newest runIds (newest first)
		List<String> all = TraceFileResolver.collectLoadSuggestions(tracesDir, salvosDir, "", 40);
		assertEquals("latest", all.getFirst());
		assertTrue(all.contains("claude_high"));
		assertTrue(all.contains("ladder_v1"));
		// Newest run #45 included, oldest run #1 excluded by 40-run cap
		assertTrue(all.stream().anyMatch(s -> s.endsWith("-45-run_45")));
		assertTrue(all.stream().noneMatch(s -> s.endsWith("-1-run_01")));
		// Newest run appears before older run
		int idx45 = all.indexOf("20261206-124500-45-run_45");
		int idx06 = all.indexOf("20261206-120600-6-run_06");
		assertTrue(idx45 > 0 && idx06 > idx45);

		// Prefix filter works case-insensitively across presets and runIds
		List<String> claudeMatches = TraceFileResolver.collectLoadSuggestions(tracesDir, salvosDir, "CLAU", 40);
		assertEquals(List.of("claude_high"), claudeMatches);

		List<String> latestMatches = TraceFileResolver.collectLoadSuggestions(tracesDir, salvosDir, "la", 40);
		assertEquals(List.of("latest", "ladder_v1"), latestMatches);
	}

	@Test
	void singleTraceColorsPropellantStagesAndWarheadsBySpawnGt() {
		List<String> multiStageJsonl = List.of(
				// Stage-1 propellant left & right spawned at GT=10 (should share stage-1 color)
				"{\"seq\":1,\"tick\":10,\"type\":\"spawn\",\"count\":8,\"entityId\":101,\"pos\":[-2.5,160.0,60.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":2,\"tick\":10,\"type\":\"spawn\",\"count\":8,\"entityId\":102,\"pos\":[2.5,160.0,60.5],\"vel\":[0,0,0],\"fuse\":80}",
				// Stage-2 propellant spawned at GT=30 (must get stage-2 distinct color)
				"{\"seq\":3,\"tick\":30,\"type\":\"spawn\",\"count\":6,\"entityId\":201,\"pos\":[0.5,162.0,60.5],\"vel\":[0,0,0],\"fuse\":80}",
				// Warhead A spawned at GT=50
				"{\"seq\":4,\"tick\":50,\"type\":\"spawn\",\"count\":1,\"entityId\":301,\"pos\":[0.5,160.0,60.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":5,\"tick\":110,\"type\":\"move\",\"count\":1,\"entityId\":301,\"pos\":[0.5,160.0,90.5],\"vel\":[0,0,30.0],\"requested\":[0,0,30.0],\"actual\":[0,0,30.0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
				// Warhead B spawned at GT=65
				"{\"seq\":6,\"tick\":65,\"type\":\"spawn\",\"count\":1,\"entityId\":302,\"pos\":[0.5,160.0,60.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":7,\"tick\":110,\"type\":\"move\",\"count\":1,\"entityId\":302,\"pos\":[30.5,160.0,60.5],\"vel\":[30.0,0,0],\"requested\":[30.0,0,0],\"actual\":[30.0,0,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		);

		ParsedTrace parsed = TrajectoryBuilder.parseLines(multiStageJsonl, "20261206-233000-1-two_stage_cannon");
		MultiRenderScene singleScene = TrajectoryBuilder.buildMultiScene(
				List.of(new TraceLayerInput("two_stage_cannon", parsed, TrajectoryBuilder.MULTI_TRACE_PALETTE[0])),
				RenderMode.TICK
		);

		assertEquals(ColorPolicy.BY_CLUSTER_GT, singleScene.colorPolicy());
		// 2 propellant stages + 2 warhead GTs => 4 distinct cluster colors
		assertEquals(4, singleScene.layers().getFirst().distinctClusterColorCount());

		var propMarkers = singleScene.points().stream()
				.filter(p -> p.category() == Category.PROPELLANT_MARKER)
				.toList();
		assertEquals(3, propMarkers.size());
		int stage1Left = propMarkers.get(0).argbColor();
		int stage1Right = propMarkers.get(1).argbColor();
		int stage2Mid = propMarkers.get(2).argbColor();
		assertEquals(TrajectoryBuilder.WARHEAD_COLORS[0], stage1Left);
		assertEquals(stage1Left, stage1Right, "Same-GT clusters must share the exact same spawn-GT color");
		assertEquals(TrajectoryBuilder.WARHEAD_COLORS[1], stage2Mid);
		assertNotEquals(stage1Left, stage2Mid, "Different-GT stages must have distinct colors");

		var warheadLines = singleScene.lines().stream()
				.filter(l -> l.category() == Category.WARHEAD_LINE)
				.toList();
		assertEquals(2, warheadLines.size());
		assertNotEquals(warheadLines.get(0).argbColor(), warheadLines.get(1).argbColor());
	}

	@Test
	void multiTraceModeRendersEachTraceStrictlyInSingleColor() {
		ParsedTrace traceA = TrajectoryBuilder.parseLines(SAMPLE_JSONL, "20261206-230000-1-a2g_low");
		ParsedTrace traceB = TrajectoryBuilder.parseLines(List.of(
				"{\"seq\":1,\"tick\":10,\"type\":\"spawn\",\"count\":4,\"entityId\":5,\"pos\":[10.5,160.0,10.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":2,\"tick\":90,\"type\":\"move\",\"count\":1,\"entityId\":6,\"pos\":[40.5,150.0,10.5],\"vel\":[30,-10,0],\"requested\":[30,-10,0],\"actual\":[30,-10,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
				"{\"seq\":3,\"tick\":120,\"type\":\"explosion\",\"count\":1,\"pos\":[40.5,56.0,10.5],\"radius\":4.0}"
		), "20261206-230100-2-a2g_high");

		int colorA = 0xFF00E5FF;
		int colorB = 0xFFFF9100;
		MultiRenderScene multi = TrajectoryBuilder.buildMultiScene(
				List.of(
						new TraceLayerInput("a2g_low", traceA, colorA),
						new TraceLayerInput("a2g_high", traceB, colorB)
				),
				RenderMode.AXIS
		);

		assertEquals(ColorPolicy.MONOCHROME_PER_TRACE, multi.colorPolicy());
		assertEquals(2, multi.layers().size());

		// Every single line & point in the combined scene must be either colorA or colorB (no mixed rainbow)
		assertTrue(multi.lines().stream().allMatch(l -> l.argbColor() == colorA || l.argbColor() == colorB));
		assertTrue(multi.points().stream().allMatch(p -> p.argbColor() == colorA || p.argbColor() == colorB));
		assertTrue(multi.lines().stream().anyMatch(l -> l.argbColor() == colorA));
		assertTrue(multi.lines().stream().anyMatch(l -> l.argbColor() == colorB));
	}

	@Test
	void trajectoryPickerIdentifiesAimedTraceColorAndIgnoresBehindOrOffConeRays() {
		ParsedTrace traceNorth = TrajectoryBuilder.parseLines(List.of(
				"{\"seq\":1,\"tick\":50,\"type\":\"move\",\"count\":1,\"entityId\":11,\"pos\":[0.0,100.0,-30.0],\"vel\":[0,0,-20],\"requested\":[0,0,-20],\"actual\":[0,0,-20],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		), "20261206-231000-1-shot_north");
		ParsedTrace traceEast = TrajectoryBuilder.parseLines(List.of(
				"{\"seq\":1,\"tick\":60,\"type\":\"move\",\"count\":2,\"entityId\":12,\"pos\":[30.0,100.0,0.0],\"vel\":[20,0,0],\"requested\":[20,0,0],\"actual\":[20,0,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		), "20261206-231100-2-shot_east");

		int colorNorth = 0xFF00E5FF;
		int colorEast = 0xFFFF9100;
		MultiRenderScene scene = TrajectoryBuilder.buildMultiScene(
				List.of(
						new TraceLayerInput("shot_north", traceNorth, colorNorth),
						new TraceLayerInput("shot_east", traceEast, colorEast)
				),
				RenderMode.TICK
		);

		// Observer at (0, 100, 0) looking straight north (0, 0, -1) hits shot_north segment (0,100,-10)->(0,100,-30)
		HoverHit hitNorth = TrajectoryPicker.pick(scene, new Vec3d(0.0, 100.0, 0.0), new Vec3d(0.0, 0.0, -1.0));
		assertNotNull(hitNorth);
		assertEquals("shot_north", hitNorth.traceKey());
		assertEquals(colorNorth, hitNorth.argbColor());
		assertEquals(EntityRole.WARHEAD, hitNorth.role());

		// Observer at (20, 105, 0) looking straight down (0, -1, 0) hits midpoint of shot_east (10,100,0)->(30,100,0)
		HoverHit hitEast = TrajectoryPicker.pick(scene, new Vec3d(20.0, 105.0, 0.0), new Vec3d(0.0, -1.0, 0.0));
		assertNotNull(hitEast);
		assertEquals("shot_east", hitEast.traceKey());
		assertEquals(colorEast, hitEast.argbColor());
		assertEquals(2, hitEast.count());
		assertVecEquals(new Vec3d(20.0, 100.0, 0.0), hitEast.worldHitPos());

		// Looking away (straight up) must NOT false-trigger on segments behind the camera
		HoverHit missBehind = TrajectoryPicker.pick(scene, new Vec3d(20.0, 105.0, 0.0), new Vec3d(0.0, 1.0, 0.0));
		assertNull(missBehind);

		// Looking well outside angular cone must return null
		HoverHit missOffCone = TrajectoryPicker.pick(scene, new Vec3d(20.0, 105.0, 0.0), new Vec3d(0.0, -1.0, 0.5));
		assertNull(missOffCone);

		// Degenerate zero-length or NaN direction vectors must return null safely
		assertNull(TrajectoryPicker.pick(scene, new Vec3d(0, 100, 0), new Vec3d(0, 0, 0)));
		assertNull(TrajectoryPicker.pick(scene, new Vec3d(0, 100, 0), new Vec3d(Double.NaN, 0, -1)));

		// Segment straddling the camera near plane: segment goes from (0,100,-10) to (0,100,-30);
		// observer standing inside the segment at (0, 100.1, -20) looking north (0, 0, -1) must still hit!
		HoverHit straddleHit = TrajectoryPicker.pick(scene, new Vec3d(0.0, 100.1, -20.0), new Vec3d(0.0, 0.0, -1.0));
		assertNotNull(straddleHit, "Segment straddling camera near-plane should still be pickable ahead");
		assertEquals("shot_north", straddleHit.traceKey());
		assertTrue(straddleHit.worldHitPos().z() <= -20.05);
	}

	@Test
	void coOrbitalRefractionPrioritizesEarlierSpawnBlueThenGreenAndFormatsBriefVsDetailTelemetry() {
		// 6-digit world GameTime (first TNT P1 spawns at 795369 => GT 0)
		// Deliberately emit W (spawn GT+68 = 795437) BEFORE B2 (spawn GT+33 = 795402) in JSONL
		// to prove chronological spawnTick ordering overrides entity/line appearance order.
		List<String> refractionJsonl = List.of(
				// Stage-1 stationary propellant at GT 0 (world tick 795369)
				"{\"seq\":1,\"tick\":795369,\"type\":\"spawn\",\"count\":12,\"entityId\":10,\"pos\":[-159.5,160.0,-159.5],\"vel\":[0,0,0],\"fuse\":80}",
				// Warhead W spawned at GT 68 (world tick 795437) on enchanting table
				"{\"seq\":2,\"tick\":795437,\"type\":\"spawn\",\"count\":1,\"entityId\":50,\"pos\":[-159.5,160.75,-159.5],\"vel\":[0,0,0],\"fuse\":80}",
				// Mid-air booster B2 spawned earlier at GT 33 (world tick 795402) on same enchanting table
				"{\"seq\":3,\"tick\":795402,\"type\":\"spawn\",\"count\":6,\"entityId\":90,\"pos\":[-159.5,160.75,-159.5],\"vel\":[0,0,0],\"fuse\":80}",
				// GT 80 (795449): P1 explodes, launching BOTH B2 and W along the exact same vertical ascent to (-159.5, 187.24875, -159.5)
				"{\"seq\":4,\"tick\":795449,\"type\":\"explosion\",\"count\":12,\"pos\":[-159.5,160.06125,-159.5],\"radius\":4.0}",
				"{\"seq\":5,\"tick\":795482,\"type\":\"tick_pre\",\"count\":6,\"entityId\":90,\"pos\":[-159.5,160.75,-159.5],\"vel\":[0,0.8,0],\"fuse\":1}",
				"{\"seq\":6,\"tick\":795482,\"type\":\"move\",\"count\":6,\"entityId\":90,\"pos\":[-159.5,187.24875,-159.5],\"vel\":[0,-0.06125,0],\"requested\":[0,26.49875,0],\"actual\":[0,26.49875,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
				"{\"seq\":7,\"tick\":795482,\"type\":\"tick_pre\",\"count\":1,\"entityId\":50,\"pos\":[-159.5,160.75,-159.5],\"vel\":[0,0.8,0],\"fuse\":36}",
				"{\"seq\":8,\"tick\":795482,\"type\":\"move\",\"count\":1,\"entityId\":50,\"pos\":[-159.5,187.24875,-159.5],\"vel\":[0,-0.06125,0],\"requested\":[0,26.49875,0],\"actual\":[0,26.49875,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
				// GT 113 (795482): B2 explodes in mid-air and imparts refraction impulse dv onto W
				"{\"seq\":9,\"tick\":795482,\"type\":\"explosion\",\"count\":6,\"pos\":[-159.5,187.31,-159.5],\"radius\":4.0}",
				"{\"seq\":10,\"tick\":795482,\"type\":\"impulse\",\"count\":1,\"entityId\":50,\"dv\":[1.234567,0.061250,1.654321],\"vel\":[1.234567,0.0,1.654321]}",
				// GT 114 (795483): W diverges alone onto refracted trajectory (with X wall graze)
				"{\"seq\":11,\"tick\":795483,\"type\":\"tick_pre\",\"count\":1,\"entityId\":50,\"pos\":[-159.5,187.24875,-159.5],\"vel\":[1.234567,-0.04,1.654321],\"fuse\":35}",
				"{\"seq\":12,\"tick\":795483,\"type\":\"move\",\"count\":1,\"entityId\":50,\"pos\":[-120.251234,165.125,-110.5],\"vel\":[1.210000,-0.451234,1.621111],\"requested\":[40.0,-22.12375,49.0],\"actual\":[39.248766,-22.12375,49.0],\"hitX\":true,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
				"{\"seq\":13,\"tick\":795483,\"type\":\"impulse\",\"count\":1,\"entityId\":50,\"dv\":[0.5,0.25,0.0],\"vel\":[1.71,-0.201234,1.621111]}"
		);

		ParsedTrace parsed = TrajectoryBuilder.parseLines(refractionJsonl, "20261207-210000-1-neon2_far");
		assertEquals(795369L, parsed.baseTick(), "baseTick must anchor to earliest TNT spawn");

		MultiRenderScene scene = TrajectoryBuilder.buildMultiScene(
				List.of(new TraceLayerInput("neon2_far", parsed, TrajectoryBuilder.MULTI_TRACE_PALETTE[0])),
				RenderMode.TICK
		);

		List<LineSegment> warheadLines = scene.lines().stream()
				.filter(l -> l.category() == Category.WARHEAD_LINE)
				.toList();
		// Must have exactly 2 flight segments (1 deduplicated shared ascent + 1 refracted leg), NOT 3!
		// Reverse chronological submission puts later-spawned W's green segment first (bottom layer)
		// and earlier-spawned B2's blue segment LAST (top layer, guaranteed visible on top).
		// Spawn GTs: GT+0 (slot 0), GT+33 B2 (slot 1), GT+68 W (slot 2)
		assertEquals(2, warheadLines.size(), "Shared co-orbital ascent segment must be deduplicated");
		assertEquals(TrajectoryBuilder.WARHEAD_COLORS[2], warheadLines.get(0).argbColor(),
				"Later-spawned W's post-refraction segment is submitted first (bottom layer)");
		assertEquals(TrajectoryBuilder.WARHEAD_COLORS[1], warheadLines.get(1).argbColor(),
				"Earlier-spawned B2's shared ascent segment is submitted last (top layer)");

		// Aim at midpoint of shared ascent (-159.5, 174.0, -159.5) from (-159.5, 174.0, -150.0) looking -Z
		HoverHit ascentHit = TrajectoryPicker.pick(
				scene,
				new Vec3d(-159.5, 174.0, -150.0),
				new Vec3d(0.0, 0.0, -1.0)
		);
		assertNotNull(ascentHit);
		assertEquals(TrajectoryBuilder.WARHEAD_COLORS[1], ascentHit.argbColor());
		assertEquals(33L, ascentHit.relSpawnTick(), "Earlier cluster spawned at GT 33 relative to GT 0");
		assertEquals(113L, ascentHit.relHitTick(), "Relative hit GT must start from 0, not 795482");
		assertEquals("neon2_far · GT 113", TrajectoryHudFormatter.format3dLabel(ascentHit));

		// Aim near end of refracted segment (-120.251234, 165.125, -110.5)
		HoverHit refractHit = TrajectoryPicker.pick(
				scene,
				new Vec3d(-120.251234, 170.125, -110.5),
				new Vec3d(0.0, -1.0, 0.0)
		);
		assertNotNull(refractHit);
		assertEquals(TrajectoryBuilder.WARHEAD_COLORS[2], refractHit.argbColor());
		assertEquals(68L, refractHit.relSpawnTick());
		assertEquals(114L, refractHit.relHitTick());
		assertEquals(795483L, refractHit.hitTick());
		assertEquals(35, refractHit.fuse());
		assertEquals("X", refractHit.collisionAxes());
		assertNotNull(refractHit.impulseDv());
		assertVecEquals(new Vec3d(0.5, 0.25, 0.0), refractHit.impulseDv());
		// Authoritative velocity reflects the late same-tick impulse (seq 13 > move seq 12)
		assertVecEquals(new Vec3d(1.71, -0.201234, 1.621111), refractHit.velocity());
		assertVecEquals(new Vec3d(-120.251234, 165.125, -110.5), refractHit.samplePos());

		// BRIEF card: clean rounded numbers (<= 2 decimals, trailing zeros stripped), fixed 3 rows
		HudCard briefCard = TrajectoryHudFormatter.buildCard(refractHit, HudInfoMode.BRIEF);
		assertNotNull(briefCard);
		assertEquals("neon2_far", briefCard.title());
		assertEquals("TNT ×1", briefCard.roleBadge());
		assertEquals(3, briefCard.rows().size());
		assertTrue(briefCard.rows().get(0).value().startsWith("GT 114  (生于 GT 68) · 引信 35"));
		assertEquals("-120.25, 165.13, -110.5", briefCard.rows().get(1).value());
		assertTrue(briefCard.rows().get(2).value().contains("b/gt  (1.71, -0.2, 1.62)"));

		// DETAIL card: full 6-decimal discrete node telemetry + fuse + world tick + displacement + impulse dv + collision axes
		HudCard detailCard = TrajectoryHudFormatter.buildCard(refractHit, HudInfoMode.DETAIL);
		assertNotNull(detailCard);
		assertEquals(6, detailCard.rows().size());
		assertTrue(detailCard.rows().get(0).value().contains("GT 114  (生于 GT 68 · 引信 35 · 世界刻 795483)"));
		assertEquals("(-120.251234, 165.125000, -110.500000)", detailCard.rows().get(1).value());
		assertTrue(detailCard.rows().get(2).value().contains("距准星"));
		assertTrue(detailCard.rows().get(3).value().contains("(+1.710000, -0.201234, +1.621111)"));
		assertEquals("dv(+0.500000, +0.250000, +0.000000)", detailCard.rows().get(4).value());
		assertTrue(detailCard.rows().get(5).value().contains("阻挡轴 [X]"));
	}

	@Test
	void clusteredEmSplitInheritsSpawnMetadataRoutesImpulsesAndSnapsEndpointsAtomically() {
		List<String> emSplitJsonl = List.of(
				// Stray pre-existing ghost TNT tick_pre at tick 90 (no spawn) must NOT steal baseTick from real spawn at tick 100
				"{\"seq\":1,\"tick\":90,\"type\":\"tick_pre\",\"entityId\":1,\"pos\":[500.0,64.0,500.0],\"vel\":[0,0,0],\"fuse\":5}",
				// Folded 2-warhead cluster [101..102] spawns at tick 100 (true GT 0!)
				"{\"seq\":2,\"tick\":100,\"type\":\"spawn\",\"count\":2,\"entityId\":101,\"entityIdMin\":101,\"entityIdMax\":102,\"pos\":[0.0,100.0,0.0],\"vel\":[0,0,0],\"fuse\":80}",
				// Tick 101: both fly together to (10, 100, 0), then child 102 receives a unique EM impulse after move
				"{\"seq\":3,\"tick\":101,\"type\":\"tick_pre\",\"count\":2,\"entityId\":101,\"entityIdMin\":101,\"entityIdMax\":102,\"pos\":[0.0,100.0,0.0],\"vel\":[10.0,0,0],\"fuse\":79}",
				"{\"seq\":4,\"tick\":101,\"type\":\"move\",\"count\":2,\"entityId\":101,\"entityIdMin\":101,\"entityIdMax\":102,\"pos\":[10.0,100.0,0.0],\"vel\":[10.0,0,0],\"requested\":[10.0,0,0],\"actual\":[10.0,0,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
				// Folded propellant impulse affecting [101..102], followed by singleton EM impulse on 102 ONLY
				"{\"seq\":5,\"tick\":101,\"type\":\"impulse\",\"count\":2,\"entityId\":101,\"entityIdMin\":101,\"entityIdMax\":102,\"dv\":[2.0,0.0,0.0],\"vel\":[12.0,0.0,0.0]}",
				"{\"seq\":6,\"tick\":101,\"type\":\"impulse\",\"entityId\":102,\"dv\":[0.0,5.0,0.0],\"vel\":[12.0,5.0,0.0]}",
				// Tick 102: 101 continues straight to (22, 100, 0); 102 diverges up to (22, 105, 0)
				"{\"seq\":7,\"tick\":102,\"type\":\"move\",\"entityId\":101,\"pos\":[22.0,100.0,0.0],\"vel\":[12.0,0.0,0.0],\"requested\":[12.0,0,0],\"actual\":[12.0,0,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
				"{\"seq\":8,\"tick\":102,\"type\":\"move\",\"entityId\":102,\"pos\":[22.0,105.0,0.0],\"vel\":[12.0,5.0,0.0],\"requested\":[12.0,5.0,0],\"actual\":[12.0,5.0,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		);

		ParsedTrace parsed = TrajectoryBuilder.parseLines(emSplitJsonl, "em_split_test");
		assertEquals(100L, parsed.baseTick(), "Explicit spawn at 100 must win over stray tick_pre at 90");

		var t101 = parsed.tracks().stream().filter(t -> t.entityId() == 101).findFirst().orElseThrow();
		var t102 = parsed.tracks().stream().filter(t -> t.entityId() == 102).findFirst().orElseThrow();

		// Child 102 must inherit parent's true spawnTick=100, initialFuse=80, and originPos=(0,100,0)
		assertEquals(100L, t102.spawnTick());
		assertEquals(80, t102.initialFuse());
		assertVecEquals(new Vec3d(0.0, 100.0, 0.0), t102.originPos());
		// Parent 101 must NOT be polluted by child 102's singleton Y=+5 impulse on tick 101
		var s101At101 = t101.samples().stream().filter(s -> s.tick() == 101L).findFirst().orElseThrow();
		assertVecEquals(new Vec3d(2.0, 0.0, 0.0), s101At101.impulseDv());

		MultiRenderScene scene = TrajectoryBuilder.buildMultiScene(
				List.of(new TraceLayerInput("em_split", parsed, TrajectoryBuilder.MULTI_TRACE_PALETTE[0])),
				RenderMode.TICK
		);

		// Aim at u = 0.40 on segment (10,100,0)->(22,100,0) (tickStart=101, tickEnd=102):
		// x = 10 + 0.4*12 = 14.8 => u < 0.5 must atomically snap ALL fields to tick 101 (GT 1), NOT tear between 101 and 102!
		HoverHit hitAtU04 = TrajectoryPicker.pick(scene, new Vec3d(14.8, 100.0, 5.0), new Vec3d(0.0, 0.0, -1.0));
		assertNotNull(hitAtU04);
		assertEquals(1L, hitAtU04.relHitTick());
		assertVecEquals(new Vec3d(10.0, 100.0, 0.0), hitAtU04.samplePos());
		assertNotNull(hitAtU04.impulseDv(), "Tick 101 had impulse dv=(2,0,0), must be preserved at start endpoint");

		// Aim at u = 0.60 on same segment (x = 10 + 0.6*12 = 17.2) => u >= 0.5 snaps atomically to tick 102 (GT 2)
		HoverHit hitAtU06 = TrajectoryPicker.pick(scene, new Vec3d(17.2, 100.0, 5.0), new Vec3d(0.0, 0.0, -1.0));
		assertNotNull(hitAtU06);
		assertEquals(2L, hitAtU06.relHitTick());
		assertVecEquals(new Vec3d(22.0, 100.0, 0.0), hitAtU06.samplePos());
		assertNull(hitAtU06.impulseDv(), "Tick 102 had no impulse, must not leak from tick 101");
	}

	@Test
	void directedCoOrbitalDeduplicationPreservesOppositeBounceReturnLeg() {
		List<String> bounceJsonl = List.of(
				"{\"seq\":1,\"tick\":10,\"type\":\"spawn\",\"entityId\":1,\"pos\":[0.0,100.0,0.0],\"vel\":[10,0,0],\"fuse\":80}",
				"{\"seq\":2,\"tick\":11,\"type\":\"move\",\"entityId\":1,\"pos\":[10.0,100.0,0.0],\"vel\":[10,0,0],\"requested\":[10,0,0],\"actual\":[10,0,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
				"{\"seq\":3,\"tick\":12,\"type\":\"move\",\"entityId\":1,\"pos\":[0.0,100.0,0.0],\"vel\":[-10,0,0],\"requested\":[-10,0,0],\"actual\":[-10,0,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		);
		ParsedTrace parsed = TrajectoryBuilder.parseLines(bounceJsonl, "bounce");
		RenderScene scene = TrajectoryBuilder.buildScene(parsed, RenderMode.TICK);
		long lineCount = scene.lines().stream().filter(l -> l.category() == Category.WARHEAD_LINE).count();
		assertEquals(2L, lineCount, "Opposite return leg B->A must not be erased by directed A->B segment key");
	}

	@Test
	void preservesMultipleMovesWithinSameTickFromSlimePiston() {
		// Same tick 55: MoverType.PISTON pushes TNT (0,100,0)->(1,100,0), then MoverType.SELF moves (1,100,0)->(2,99.5,0)
		List<String> slimeJsonl = List.of(
				"{\"seq\":1,\"tick\":40,\"type\":\"spawn\",\"entityId\":1,\"pos\":[0.0,100.0,0.0],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":2,\"tick\":55,\"type\":\"move\",\"entityId\":1,\"pos\":[1.0,100.0,0.0],\"vel\":[1.0,0,0],\"requested\":[1.0,0,0],\"actual\":[1.0,0,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}",
				"{\"seq\":3,\"tick\":55,\"type\":\"move\",\"entityId\":1,\"pos\":[2.0,99.5,0.0],\"vel\":[1.0,-0.5,0],\"requested\":[1.0,-0.5,0],\"actual\":[1.0,-0.5,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		);
		ParsedTrace parsed = TrajectoryBuilder.parseLines(slimeJsonl, "slime_bounce");
		RenderScene scene = TrajectoryBuilder.buildScene(parsed, RenderMode.TICK);
		List<LineSegment> legs = scene.lines().stream().filter(l -> l.category() == Category.WARHEAD_LINE).toList();
		assertEquals(2, legs.size(), "Both same-tick PISTON leg and SELF leg must be preserved with no gap");
		assertVecEquals(new Vec3d(0.0, 100.0, 0.0), legs.get(0).start());
		assertVecEquals(new Vec3d(1.0, 100.0, 0.0), legs.get(0).end());
		assertVecEquals(new Vec3d(1.0, 100.0, 0.0), legs.get(1).start());
		assertVecEquals(new Vec3d(2.0, 99.5, 0.0), legs.get(1).end());
	}

	private static void assertVecEquals(Vec3d expected, Vec3d actual) {
		assertEquals(expected.x(), actual.x(), 1e-6, "x mismatch");
		assertEquals(expected.y(), actual.y(), 1e-6, "y mismatch");
		assertEquals(expected.z(), actual.z(), 1e-6, "z mismatch");
	}
}
