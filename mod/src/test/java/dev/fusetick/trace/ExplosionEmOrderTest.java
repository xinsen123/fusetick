package dev.fusetick.trace;

import dev.fusetick.render.RenderMode;
import dev.fusetick.render.TrajectoryBuilder;
import dev.fusetick.render.TrajectoryData.ExplosionLabel;
import dev.fusetick.render.TrajectoryData.ExplosionPoint;
import dev.fusetick.render.TrajectoryData.HoverHit;
import dev.fusetick.render.TrajectoryData.HudInfoMode;
import dev.fusetick.render.TrajectoryData.MultiRenderScene;
import dev.fusetick.render.TrajectoryData.ParsedTrace;
import dev.fusetick.render.TrajectoryData.TraceLayerInput;
import dev.fusetick.render.TrajectoryData.Vec3d;
import dev.fusetick.render.TrajectoryHudFormatter;
import dev.fusetick.render.TrajectoryHudFormatter.HudCard;
import dev.fusetick.render.TrajectoryPicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExplosionEmOrderTest {

	@Test
	void preservesInterleavedEmOrderInClusteredModeAndRendersLabelsAndHud(@TempDir Path tempDir) throws Exception {
		Path traceFile = tempDir.resolve("20261229-160000-1-em_test.jsonl");
		TraceSession session = new TraceSession("20261229-160000-1-em_test", "em_test", TraceMode.CLUSTERED, traceFile, 100L, TraceLimits.DEFAULT);

		// Spawn 6 TNTs at tick 100
		for (int id = 10; id <= 15; id++) {
			session.recordSpawn(100L, id, "u-" + id, 0.5, 64.0, 0.5, 0, 0, 0, 80);
		}

		// Tick 180: Interleaved A(x2) -> B(x1) -> A(x3)
		int e1 = session.pushExplosion(180L, 10, 1.5, 64.0625, 0.5, 4.0);
		session.popExplosion(e1);
		int e2 = session.pushExplosion(180L, 11, 1.5, 64.0625, 0.5, 4.0);
		session.popExplosion(e2);
		int e3 = session.pushExplosion(180L, 12, 5.5, 64.0625, 0.5, 4.0);
		session.popExplosion(e3);
		int e4 = session.pushExplosion(180L, 13, 1.5, 64.0625, 0.5, 4.0);
		session.popExplosion(e4);
		int e5 = session.pushExplosion(180L, 14, 1.5, 64.0625, 0.5, 4.0);
		session.popExplosion(e5);
		int e6 = session.pushExplosion(180L, 15, 1.5, 64.0625, 0.5, 4.0);
		session.popExplosion(e6);

		TraceSummary summary = session.finishAndFlush(3000L);
		assertEquals(6, summary.explosionCount);
		assertEquals(3, summary.explosionGroups.size(), "Interleaved A -> B -> A must produce 3 ordered EM waves, not 2");

		TraceSummary.ExplosionGroup g1 = summary.explosionGroups.get(0);
		TraceSummary.ExplosionGroup g2 = summary.explosionGroups.get(1);
		TraceSummary.ExplosionGroup g3 = summary.explosionGroups.get(2);

		assertEquals(1, g1.emWave);
		assertEquals(1, g1.emOrderStart);
		assertEquals(2, g1.emOrderEnd);
		assertEquals(10, g1.sourceEntityIdMin);
		assertEquals(11, g1.sourceEntityIdMax);

		assertEquals(2, g2.emWave);
		assertEquals(3, g2.emOrderStart);
		assertEquals(3, g2.emOrderEnd);
		assertEquals(12, g2.sourceEntityIdMin);
		assertEquals(12, g2.sourceEntityIdMax);

		assertEquals(3, g3.emWave);
		assertEquals(4, g3.emOrderStart);
		assertEquals(6, g3.emOrderEnd);
		assertEquals(13, g3.sourceEntityIdMin);
		assertEquals(15, g3.sourceEntityIdMax);

		// Parse JSONL back through TrajectoryBuilder and verify 3D labels + HUD
		ParsedTrace parsed = TrajectoryBuilder.parseFile(traceFile);
		assertEquals(3, parsed.explosions().size());
		ExplosionPoint p2 = parsed.explosions().get(1);
		assertEquals(2, p2.emWave());
		assertEquals(3, p2.emWaveTotal());
		assertEquals(3, p2.emOrderStart());
		assertEquals(3, p2.emOrderEnd());

		MultiRenderScene scene = TrajectoryBuilder.buildMultiScene(
				List.of(new TraceLayerInput("em_test", parsed, TrajectoryBuilder.MULTI_TRACE_PALETTE[0])),
				RenderMode.TICK
		);
		// Position A has merged waves "#1,#3", Position B has "#2"
		assertEquals(2, scene.explosionLabels().size());
		List<String> labelTexts = scene.explosionLabels().stream().map(ExplosionLabel::text).toList();
		assertEquals(List.of("#1,#3", "#2"), labelTexts);

		// Ray-pick explosion B at (5.5, 64.0625, 0.5)
		HoverHit hit = TrajectoryPicker.pick(scene, new Vec3d(5.5, 64.0625, -4.5), new Vec3d(0, 0, 1));
		assertNotNull(hit);
		assertEquals(2, hit.emWave());
		assertEquals(3, hit.emWaveTotal());
		assertEquals("em_test · GT 80 · EM #2/3", TrajectoryHudFormatter.format3dLabel(hit));

		HudCard brief = TrajectoryHudFormatter.buildCard(hit, HudInfoMode.BRIEF);
		assertTrue(brief.roleBadge().contains("#2/3"));
		assertTrue(brief.rows().stream().anyMatch(r -> r.label().equals("EM序") && r.value().contains("#2/3") && r.value().contains("3")));

		HudCard detail = TrajectoryHudFormatter.buildCard(hit, HudInfoMode.DETAIL);
		assertTrue(detail.rows().stream().anyMatch(r -> r.label().equals("EM序") && r.value().contains("源ID 12")));
	}

	@Test
	void infersEmOrderGracefullyForLegacyTracesWithoutEmFields() {
		List<String> legacyLines = List.of(
				"{\"seq\":1,\"tick\":10,\"type\":\"spawn\",\"entityId\":1,\"pos\":[0.5,64.0,0.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":2,\"tick\":90,\"type\":\"explosion\",\"explosionId\":1,\"sourceEntityId\":1,\"pos\":[0.5,64.0625,0.5],\"radius\":4.0,\"count\":4}",
				"{\"seq\":3,\"tick\":90,\"type\":\"explosion\",\"explosionId\":5,\"sourceEntityId\":5,\"pos\":[2.5,64.0625,0.5],\"radius\":4.0,\"count\":2}"
		);
		ParsedTrace parsed = TrajectoryBuilder.parseLines(legacyLines, "legacy_em");
		assertEquals(2, parsed.explosions().size());
		assertEquals(1, parsed.explosions().get(0).emWave());
		assertEquals(2, parsed.explosions().get(0).emWaveTotal());
		assertEquals(1, parsed.explosions().get(0).emOrderStart());
		assertEquals(4, parsed.explosions().get(0).emOrderEnd());
		assertEquals(2, parsed.explosions().get(1).emWave());
		assertEquals(5, parsed.explosions().get(1).emOrderStart());
		assertEquals(6, parsed.explosions().get(1).emOrderEnd());

		// Legacy clustered explosion with entityIdMin/Max & malformed negative count
		List<String> legacyRangeLines = List.of(
				"{\"seq\":1,\"tick\":10,\"type\":\"spawn\",\"entityId\":10,\"pos\":[0.5,64.0,0.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":2,\"tick\":90,\"type\":\"explosion\",\"explosionId\":1,\"entityId\":10,\"entityIdMin\":10,\"entityIdMax\":14,\"pos\":[0.5,64.0625,0.5],\"radius\":4.0,\"count\":-3}"
		);
		ParsedTrace parsedRange = TrajectoryBuilder.parseLines(legacyRangeLines, "legacy_range");
		assertEquals(1, parsedRange.explosions().size());
		assertEquals(1, parsedRange.explosions().getFirst().count());
		assertEquals(10, parsedRange.explosions().getFirst().sourceEntityIdMin());
		assertEquals(14, parsedRange.explosions().getFirst().sourceEntityIdMax());
	}

	@Test
	void truncatesLongWaveLabelsAndAppendsGtForCrossTickSpotStacking() {
		// 5 interleaved waves at spot A on tick 90 (waves #1,#3,#5,#7,#9 -> "#1,#3,#5,+2")
		// plus a second tick 95 at the same spot A (2 waves -> "#1 GT85")
		List<String> lines = List.of(
				"{\"seq\":1,\"tick\":10,\"type\":\"spawn\",\"entityId\":1,\"pos\":[0.5,64.0,0.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":2,\"tick\":90,\"type\":\"explosion\",\"emWave\":1,\"emOrder\":1,\"pos\":[1.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":3,\"tick\":90,\"type\":\"explosion\",\"emWave\":2,\"emOrder\":2,\"pos\":[5.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":4,\"tick\":90,\"type\":\"explosion\",\"emWave\":3,\"emOrder\":3,\"pos\":[1.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":5,\"tick\":90,\"type\":\"explosion\",\"emWave\":4,\"emOrder\":4,\"pos\":[5.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":6,\"tick\":90,\"type\":\"explosion\",\"emWave\":5,\"emOrder\":5,\"pos\":[1.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":7,\"tick\":90,\"type\":\"explosion\",\"emWave\":6,\"emOrder\":6,\"pos\":[5.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":8,\"tick\":90,\"type\":\"explosion\",\"emWave\":7,\"emOrder\":7,\"pos\":[1.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":9,\"tick\":90,\"type\":\"explosion\",\"emWave\":8,\"emOrder\":8,\"pos\":[5.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":10,\"tick\":90,\"type\":\"explosion\",\"emWave\":9,\"emOrder\":9,\"pos\":[1.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":11,\"tick\":95,\"type\":\"explosion\",\"emWave\":1,\"emOrder\":1,\"pos\":[1.5,64.0625,0.5],\"radius\":4.0,\"count\":1}",
				"{\"seq\":12,\"tick\":95,\"type\":\"explosion\",\"emWave\":2,\"emOrder\":2,\"pos\":[9.5,64.0625,0.5],\"radius\":4.0,\"count\":1}"
		);
		ParsedTrace parsed = TrajectoryBuilder.parseLines(lines, "truncate_test");
		MultiRenderScene scene = TrajectoryBuilder.buildMultiScene(
				List.of(new TraceLayerInput("truncate_test", parsed, TrajectoryBuilder.MULTI_TRACE_PALETTE[0])),
				RenderMode.TICK
		);
		List<String> texts = scene.explosionLabels().stream().map(ExplosionLabel::text).toList();
		assertTrue(texts.contains("#1,#3,#5,+2 GT80"), "Expected truncated cross-tick label, got " + texts);
		assertTrue(texts.contains("#1 GT85"), "Expected second-tick stacked GT label, got " + texts);
		assertTrue(texts.contains("#2,#4,#6,#8"), "4 waves should not be truncated, got " + texts);
	}
}
