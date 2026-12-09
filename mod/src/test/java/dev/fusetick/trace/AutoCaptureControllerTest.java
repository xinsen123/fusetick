package dev.fusetick.trace;

import dev.fusetick.render.TraceFileResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AutoCaptureControllerTest {

	@Test
	void capturesMultiWaveShotRespectsGapAndRingPrunesOnlyAutoShots(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		AutoCaptureController auto = new AutoCaptureController(manager);
		// Configure small ring buffer (maxKeep=2), waveGap=80, maxDuration=600, quietPre=20
		auto.configure(2, 80, 600, 20);

		// Create a manual trace first — must NEVER be pruned by auto ring buffer
		TraceSession manual = manager.startSession("my_cannon_manual", TraceMode.CLUSTERED, 100L, false);
		manual.recordSpawn(100L, 1, "m-1", 0.5, 64.0, 0.5, 0, 0, 0, 80);
		manual.recordRemove(180L, 1, "m-1", "DISCARDED", 0.5, 64.0, 0.5, 0, 0, 0, 0);
		manager.stopSession(180L);

		auto.setEnabled(true, 200L);
		assertEquals(AutoCaptureController.State.ARMED, auto.getState());

		// Run 3 separate auto shots; only the newest 2 auto_shot files should remain
		long baseTick = 1000L;
		for (int shot = 0; shot < 3; shot++) {
			long t0 = baseTick + shot * 300L;
			int id1 = 100 + shot * 10;
			int id2 = id1 + 1;

			// Wave 1 triggers auto capture
			AutoCaptureController.CaptureEvent startEv = auto.onTntSpawn(t0, id1);
			assertNotNull(startEv);
			assertEquals("started", startEv.kind());
			assertEquals(AutoCaptureController.State.RECORDING, auto.getState());
			TraceSession s = manager.getActive();
			assertNotNull(s);
			s.recordSpawn(t0, id1, "a-" + id1, 0.5, 100.0, 0.5, 0, 0, 0, 80);

			// Wave 2 arrives 40 GT later (< 80 GT) -> stays in the same shot
			assertNull(auto.onTntSpawn(t0 + 40, id2));
			s.recordSpawn(t0 + 40, id2, "a-" + id2, 1.5, 100.0, 0.5, 0, 0, 0, 80);

			// Wave 1 explodes at t0+80, Wave 2 explodes at t0+120
			s.recordRemove(t0 + 80, id1, "a-" + id1, "DISCARDED", 0.5, 100.0, 0.5, 0, 0, 0, 0);
			assertNull(auto.onEndServerTick(t0 + 119, false), "Must not stop before waveGapGt after wave 2");

			s.recordRemove(t0 + 120, id2, "a-" + id2, "DISCARDED", 1.5, 100.0, 0.5, 0, 0, 0, 0);
			AutoCaptureController.CaptureEvent finEv = auto.onEndServerTick(t0 + 120, false);
			assertNotNull(finEv, "Should finalize once waveGapGt elapsed and all TNTs removed");
			assertEquals("finished", finEv.kind());
			assertFalse(finEv.summary().truncated);
			assertEquals(AutoCaptureController.State.ARMED, auto.getState());

			// Trailing fragment within quietPreGt (20 GT) must NOT start a new shot
			assertNull(auto.onTntSpawn(t0 + 125, 900 + shot));
			assertEquals(AutoCaptureController.State.ARMED, auto.getState());
		}

		TraceFileResolver.invalidateCache();
		List<TraceFileResolver.TraceFileEntry> files = TraceFileResolver.listTracesNewestFirst(tempDir);
		long autoCount = files.stream().filter(e -> AutoCaptureController.AUTO_SHOT_PREFIX.equals(e.presetName())).count();
		long manualCount = files.stream().filter(e -> "my_cannon_manual".equals(e.presetName())).count();
		assertEquals(2L, autoCount, "Ring buffer must keep exactly maxKeep=2 auto_shot files");
		assertEquals(1L, manualCount, "Manual trace must never be deleted by auto ring pruner");
		assertTrue(
				files.stream()
						.filter(e -> AutoCaptureController.AUTO_SHOT_PREFIX.equals(e.presetName()))
						.allMatch(e -> e.runId().startsWith("auto_")),
				"Auto-captured files must use the leading 'auto_' filename prefix"
		);
	}

	@Test
	void truncatesAutoAndManualSessionsAtMaxDurationGt(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		AutoCaptureController auto = new AutoCaptureController(manager);
		auto.configure(5, 80, 100, 10);
		auto.setEnabled(true, 500L);

		// Auto shot continuously spawns every 30 GT -> hits maxDurationGt=100 at tick 600
		assertNotNull(auto.onTntSpawn(500L, 1));
		TraceSession autoSession = manager.getActive();
		assertNotNull(autoSession);
		autoSession.recordSpawn(500L, 1, "a-1", 0, 64, 0, 0, 0, 0, 80);

		auto.onTntSpawn(530L, 2);
		autoSession.recordSpawn(530L, 2, "a-2", 0, 64, 0, 0, 0, 0, 80);
		assertNull(auto.onEndServerTick(599L, false));

		AutoCaptureController.CaptureEvent truncEv = auto.onEndServerTick(600L, false);
		assertNotNull(truncEv);
		assertEquals("finished", truncEv.kind());
		assertTrue(truncEv.summary().truncated);
		assertTrue(truncEv.summary().truncatedReason.contains("maxDurationGt"));

		// Manual session also auto-truncates at maxDurationGt=100
		TraceSession manual = manager.startSession("forgotten_manual", TraceMode.CLUSTERED, 1000L, false);
		manual.recordSpawn(1000L, 50, "m-50", 0, 64, 0, 0, 0, 0, 80);
		assertNull(auto.onEndServerTick(1099L, false));
		AutoCaptureController.CaptureEvent manualTrunc = auto.onEndServerTick(1100L, false);
		assertNotNull(manualTrunc);
		assertEquals("manual_truncated", manualTrunc.kind());
		assertTrue(manualTrunc.summary().truncated);
		assertNull(manager.getActive());
	}
}
