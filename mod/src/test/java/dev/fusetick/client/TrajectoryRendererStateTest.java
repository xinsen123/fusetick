package dev.fusetick.client;

import dev.fusetick.render.RenderMode;
import dev.fusetick.render.TrajectoryData.ColorPolicy;
import dev.fusetick.render.TrajectoryData.HudInfoMode;
import dev.fusetick.render.TrajectoryData.MultiRenderScene;
import dev.fusetick.render.TrajectoryData.TraceLayerSummary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TrajectoryRendererStateTest {

	@Test
	void switchAddAndDeleteTransitionCleanlyBetweenClusterGtAndMonochrome(@TempDir Path tempDir) throws Exception {
		Path tracesDir = tempDir.resolve("traces");
		Path salvosDir = tempDir.resolve("salvos");
		Files.createDirectories(tracesDir);
		Files.createDirectories(salvosDir);

		Path runA1 = tracesDir.resolve("20261206-230000-1-cannon_low.jsonl");
		Path runB1 = tracesDir.resolve("20261206-230100-2-cannon_high.jsonl");
		Path runA2 = tracesDir.resolve("20261206-230200-3-cannon_low.jsonl");

		Files.writeString(runA1, String.join("\n",
				"{\"seq\":1,\"tick\":10,\"type\":\"spawn\",\"count\":6,\"entityId\":1,\"pos\":[0.5,160.0,60.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":2,\"tick\":30,\"type\":\"spawn\",\"count\":6,\"entityId\":2,\"pos\":[1.5,160.0,60.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":3,\"tick\":50,\"type\":\"move\",\"count\":1,\"entityId\":3,\"pos\":[0.5,150.0,90.5],\"vel\":[0,-10,30],\"requested\":[0,-10,30],\"actual\":[0,-10,30],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		) + "\n", StandardCharsets.UTF_8);

		Files.writeString(runB1, String.join("\n",
				"{\"seq\":1,\"tick\":10,\"type\":\"spawn\",\"count\":8,\"entityId\":11,\"pos\":[0.5,160.0,60.5],\"vel\":[0,0,0],\"fuse\":80}",
				"{\"seq\":2,\"tick\":55,\"type\":\"move\",\"count\":1,\"entityId\":12,\"pos\":[0.5,220.0,110.5],\"vel\":[0,60,50],\"requested\":[0,60,50],\"actual\":[0,60,50],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		) + "\n", StandardCharsets.UTF_8);

		Files.writeString(runA2, String.join("\n",
				"{\"seq\":1,\"tick\":15,\"type\":\"move\",\"count\":1,\"entityId\":21,\"pos\":[-20.5,150.0,60.5],\"vel\":[-21,-10,0],\"requested\":[-21,-10,0],\"actual\":[-21,-10,0],\"hitX\":false,\"hitY\":false,\"hitZ\":false,\"onGround\":false}"
		) + "\n", StandardCharsets.UTF_8);

		TrajectoryRenderer renderer = new TrajectoryRenderer(tracesDir, salvosDir);

		// 1. switch -> single trace loaded, BY_CLUSTER_GT policy with 3 distinct cluster colors
		TraceLayerSummary s1 = renderer.switchTrace("20261206-230000-1-cannon_low", RenderMode.TICK);
		assertEquals("cannon_low", s1.traceKey());
		assertEquals(1, renderer.getLoadedCount());
		assertEquals(ColorPolicy.BY_CLUSTER_GT, renderer.getCurrentMultiScene().colorPolicy());
		assertEquals(3, s1.distinctClusterColorCount());

		// 2. add second trace -> automatically switches to MONOCHROME_PER_TRACE and pauses auto-refresh
		renderer.setAutoEnabled(true);
		assertTrue(renderer.isAutoEnabled());
		TraceLayerSummary s2 = renderer.addTrace("cannon_high");
		assertFalse(renderer.isAutoEnabled(), "Adding a second overlay trace must pause auto-refresh so layers are not wiped");
		assertEquals("cannon_high", s2.traceKey());
		assertEquals(2, renderer.getLoadedCount());
		MultiRenderScene twoScene = renderer.getCurrentMultiScene();
		assertEquals(ColorPolicy.MONOCHROME_PER_TRACE, twoScene.colorPolicy());
		assertNotEquals(twoScene.layers().get(0).displayColor(), twoScene.layers().get(1).displayColor());

		// 3. add another run with colliding preset name "cannon_low" -> gets Brigadier-safe unique key "cannon_low__2"
		TraceLayerSummary s3 = renderer.addTrace("20261206-230200-3-cannon_low");
		assertEquals("cannon_low__2", s3.traceKey());
		assertTrue(s3.traceKey().chars().allMatch(c -> com.mojang.brigadier.StringReader.isAllowedInUnquotedString((char) c)));
		assertEquals(List.of("cannon_low", "cannon_high", "cannon_low__2"), renderer.getLoadedTraceKeys());

		// 4. delete two traces -> remaining single trace automatically reverts to BY_CLUSTER_GT multi-color
		assertEquals("cannon_low__2", renderer.deleteTrace("cannon_low__2"));
		assertEquals("cannon_high", renderer.deleteTrace("cannon_high"));
		assertEquals(1, renderer.getLoadedCount());
		assertEquals(ColorPolicy.BY_CLUSTER_GT, renderer.getCurrentMultiScene().colorPolicy());

		// 5. switch replaces whatever was loaded and pauses auto-refresh
		renderer.setAutoEnabled(true);
		assertTrue(renderer.isAutoEnabled());
		TraceLayerSummary switched = renderer.switchTrace("cannon_high", RenderMode.AXIS);
		assertFalse(renderer.isAutoEnabled(), "Manual switchTrace must pause auto-refresh so the chosen trace is not overwritten");
		assertEquals(1, renderer.getLoadedCount());
		assertEquals("cannon_high", switched.traceKey());
		assertEquals(RenderMode.AXIS, renderer.getMode());

		// 6. delete all clears everything
		assertEquals("all", renderer.deleteTrace("all"));
		assertEquals(0, renderer.getLoadedCount());
		assertNull(renderer.getCurrentMultiScene());

		// 7. HUD info mode defaults to BRIEF and toggles / parses aliases cleanly
		assertEquals(HudInfoMode.BRIEF, renderer.getInfoMode());
		assertEquals(HudInfoMode.DETAIL, renderer.toggleInfoMode());
		assertEquals(HudInfoMode.BRIEF, renderer.toggleInfoMode());
		assertEquals(HudInfoMode.DETAIL, HudInfoMode.parseStrict("full"));
		assertEquals(HudInfoMode.BRIEF, HudInfoMode.parseStrict("compact"));
		assertThrows(IllegalArgumentException.class, () -> HudInfoMode.parseStrict("unknown"));
	}
}
