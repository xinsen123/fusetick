package dev.fusetick.trace;

import dev.fusetick.sim.RegionSnapshotManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TraceSessionTest {

	@Test
	void recordsEventsWithMonotonicSeqNestedExplosionsAndFilters(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		TraceSession session = manager.startSession("cannon_test", TraceMode.FULL, 100L, false);

		session.recordSpawn(100L, 1, "u-1", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 80);
		session.recordSpawn(100L, 2, "u-2", 1.5, 64.0, 0.5, 0.0, 0.0, 0.0, 40);

		int outerExp = session.pushExplosion(105L, 1, 0.5, 64.0, 0.5, 4.0);
		assertEquals(outerExp, session.currentExplosionId());
		int nestedExp = session.pushExplosion(105L, 2, 1.5, 64.0, 0.5, 4.0);
		assertEquals(nestedExp, session.currentExplosionId());
		session.recordImpulse(105L, nestedExp, 2, "u-2", 1.25, 0.5, -0.125, 1.25, 0.5, -0.125, 1.0, 1.0);
		session.popExplosion(nestedExp);
		assertEquals(outerExp, session.currentExplosionId());
		session.popExplosion(outerExp);
		assertNull(session.currentExplosionId());

		session.recordMove(106L, 2, "u-2", 1.25, 0.5, -0.125, 0.5, 0.5, -0.125,
				2.0, 64.5, 0.375, 0.0, 0.5, -0.125, true, false, false, false);
		session.recordRemove(140L, 2, "u-2", "DISCARDED", 20.123456789, 64.0, 0.0, 0.0, 0.0, 0.0, 0);

		TraceSummary summary = manager.stopSession();
		assertNotNull(summary);
		assertNull(summary.ioError);
		assertFalse(summary.truncated);
		assertEquals(2, summary.explosionCount);
		assertEquals(2, summary.entities.size());
		TraceSummary.EntitySummary tnt2 = summary.entities.get(2);
		assertNotNull(tnt2);
		assertEquals(1, tnt2.impulses.size());
		assertEquals(1.25, tnt2.impulses.getFirst().dv[0], 1e-12);
		assertEquals(1, tnt2.collisionCount);
		assertTrue(tnt2.keyCollisions.getFirst().hitX);
		assertEquals(20.123456789, tnt2.endPos[0], 1e-12);

		TraceManager.FilteredTraceResult filtered = manager.queryEvents(
				summary.runId, 2, 105L, 106L, Set.of("impulse", "move"), 50);
		assertNotNull(filtered);
		assertEquals(2, filtered.events().size());
		assertTrue(filtered.events().get(0).seq < filtered.events().get(1).seq);
		assertEquals("impulse", filtered.events().get(0).type);
		assertEquals("move", filtered.events().get(1).type);
	}

	@Test
	void enforcesSingleFlightBusyLock(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		manager.acquireSimulationLock();
		assertThrows(TraceManager.BusyException.class, () -> manager.startSession("manual", 1L, false));
		TraceSession simSession = manager.startSession("sim", 1L, true);
		assertNotNull(simSession);
		assertThrows(TraceManager.BusyException.class, manager::acquireSimulationLock);
		manager.stopSession();
		manager.releaseSimulationLock();
		assertFalse(manager.isBusy());
	}

	@Test
	void enforcesEventAndTickTruncationLimits(@TempDir Path tempDir) throws Exception {
		TraceLimits tight = new TraceLimits(5, 3, 10, 64);
		TraceManager manager = new TraceManager(tempDir, tight);
		TraceSession session = manager.startSession("tight", TraceMode.FULL, 10L, false);

		for (int i = 0; i < 10; i++) {
			session.recordTickPre(10L + i, 1, "u-1", i, 64, 0, 1, 0, 0, 80 - i);
		}
		TraceSummary summary = manager.stopSession();
		assertNotNull(summary);
		assertTrue(summary.truncated);
		assertEquals(3, summary.totalEvents);
	}

	@Test
	void clusteredModeFoldsIdenticalTntsAndSplitsOnEmDivergence(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		TraceSession session = manager.startSession("high_charge", TraceMode.CLUSTERED, 100L, false);

		// 100 identical propellants + 2 identical projectiles
		for (int id = 1; id <= 100; id++) {
			session.recordSpawn(100L, id, "p-" + id, 1.5, 258.0, -2.5, 0, 0, 0, 80);
		}
		session.recordSpawn(100L, 101, "w-1", -0.5, 258.0, -2.5, 0, 0, 0, 120);
		session.recordSpawn(100L, 102, "w-2", -0.5, 258.0, -2.5, 0, 0, 0, 120);

		// Tick 101: all 100 propellants tick identically & explode at same point, pushing both warheads
		for (int id = 1; id <= 100; id++) {
			session.recordTickPre(101L, id, "p-" + id, 1.5, 258.0, -2.5, 0, 0, 0, 1);
			int expId = session.pushExplosion(101L, id, 1.5, 258.06125, -2.5, 4.0);
			session.recordImpulse(101L, expId, 101, "w-1", -0.75, 0.0, 0.0, -0.75 * id, 0.0, 0.0, null, null);
			session.recordImpulse(101L, expId, 102, "w-2", -0.75, 0.0, 0.0, -0.75 * id, 0.0, 0.0, null, null);
			session.popExplosion(expId);
			session.recordRemove(101L, id, "p-" + id, "DISCARDED", 1.5, 258.0, -2.5, 0, 0, 0, 0);
		}

		// Tick 141: EM divergence between warhead 101 and warhead 102
		session.recordMove(141L, 101, "w-1", -0.5, -1.0, 0, -0.5, -1.0, 0, -30.5, 232.3, -2.5, -0.5, -1.0, 0, false, false, false, false);
		session.recordRemove(141L, 101, "w-1", "DISCARDED", -30.5, 232.3, -2.5, -0.5, -1.0, 0, 0);
		int emExp = session.pushExplosion(141L, 101, -30.5, 232.36, -2.5, 4.0);
		session.recordImpulse(141L, emExp, 102, "w-2", 0.35, 0.78, 0.0, -0.15, -0.22, 0.0, null, null);
		session.popExplosion(emExp);
		session.recordMove(141L, 102, "w-2", -0.15, -0.22, 0, -0.15, -0.22, 0, -30.15, 233.1, -2.5, -0.15, -0.22, 0, false, false, false, false);
		session.recordRemove(141L, 102, "w-2", "DISCARDED", -30.15, 233.1, -2.5, -0.15, -0.22, 0, 0);

		TraceSummary summary = manager.stopSession();
		assertNotNull(summary);
		assertEquals("clustered", summary.mode);
		assertTrue(summary.rawEvents > 600, "Raw events should exceed 600, got " + summary.rawEvents);
		assertTrue(summary.totalEvents < 25, "Folded JSONL events should be <25, got " + summary.totalEvents);
		assertEquals(2, summary.explosionGroups.size());
		assertEquals(100, summary.explosionGroups.getFirst().count);
		// Must produce 3 distinct trajectory clusters: 100 propellants + warhead 101 + EM-diverged warhead 102
		assertEquals(3, summary.clusters.size());
		assertEquals(100, summary.clusters.getFirst().count);
		assertEquals(1, summary.clusters.get(1).count);
		assertEquals(1, summary.clusters.get(2).count);
	}

	@Test
	void benchmarks200Tnt80TickCompressionRatio(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		long t0 = System.nanoTime();
		TraceSession session = manager.startSession("salvo_200", TraceMode.CLUSTERED, 1000L, false);

		// 100 propellants + 100 warheads over 80 ticks
		for (int id = 1; id <= 100; id++) {
			session.recordSpawn(1000L, id, "p-" + id, 1.5, 258.0, -2.5, 0, 0, 0, 80);
		}
		for (int id = 101; id <= 200; id++) {
			session.recordSpawn(1000L, id, "w-" + id, -0.5, 258.0, -2.5, 0, 0, 0, 120);
		}
		for (int dt = 1; dt <= 80; dt++) {
			long tick = 1000L + dt;
			for (int id = 1; id <= 100; id++) {
				session.recordTickPre(tick, id, "p-" + id, 1.5, 258.0, -2.5, 0, 0, 0, 80 - dt);
				session.recordMove(tick, id, "p-" + id, 0, -0.04, 0, 0, 0, 0, 1.5, 258.0, -2.5, 0, 0, 0, false, true, false, true);
			}
			for (int id = 101; id <= 200; id++) {
				session.recordTickPre(tick, id, "w-" + id, -0.5, 258.0, -2.5, 0, 0, 0, 120 - dt);
				session.recordMove(tick, id, "w-" + id, 0, -0.04, 0, 0, 0, 0, -0.5, 258.0, -2.5, 0, 0, 0, false, true, false, true);
			}
		}
		// 100 propellants explode at tick 1080, each pushing all 100 warheads (10,000 raw impulse events)
		for (int id = 1; id <= 100; id++) {
			int expId = session.pushExplosion(1080L, id, 1.5, 258.06125, -2.5, 4.0);
			for (int w = 101; w <= 200; w++) {
				session.recordImpulse(1080L, expId, w, "w-" + w, -0.75, 0, 0, -0.75 * id, 0, 0, null, null);
			}
			session.popExplosion(expId);
			session.recordRemove(1080L, id, "p-" + id, "DISCARDED", 1.5, 258.0, -2.5, 0, 0, 0, 0);
		}

		TraceSummary summary = manager.stopSession();
		long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
		long fileBytes = java.nio.file.Files.size(java.nio.file.Path.of(summary.traceFile));
		double ratio = (double) summary.rawEvents / Math.max(1, summary.totalEvents);
		System.out.printf("[BENCH 200-TNT] rawEvents=%d foldedEvents=%d ratio=%.1fx fileBytes=%d elapsedMs=%d clusters=%d%n",
				summary.rawEvents, summary.totalEvents, ratio, fileBytes, elapsedMs, summary.clusters.size());

		assertFalse(summary.truncated);
		assertEquals(42_400L, summary.rawEvents);
		assertTrue(summary.totalEvents < 400, "Expected <400 folded events, got " + summary.totalEvents);
		assertTrue(ratio > 100.0, "Expected >100x compression ratio, got " + ratio);
		assertEquals(2, summary.clusters.size());
	}

	@Test
	void groupsStationarySelfImpulsedPropellantsAndMergesInterleavedOrigins(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		TraceSession session = manager.startSession("interleaved_dual_stack", TraceMode.CLUSTERED, 100L, false);

		// Two propellant stacks (5 each) spawned interleaved + 2 warheads
		for (int i = 0; i < 5; i++) {
			int botId = 1 + i * 2;
			int backId = 2 + i * 2;
			session.recordSpawn(100L, botId, "b-" + botId, 0.5, 257.0, -13.5, 0, 0, 0, 80);
			session.recordSpawn(100L, backId, "k-" + backId, 0.5, 259.0, -11.5, 0, 0, 0, 80);
		}
		session.recordSpawn(140L, 20, "w-1", 0.5, 259.0, -13.5, 0, 0, 0, 80);
		session.recordSpawn(140L, 21, "w-2", 0.5, 259.0, -13.5, 0, 0, 0, 80);

		// Tick 180: interleaved explosions with progressive downward self-impulses on remaining stationary propellants
		for (int i = 0; i < 5; i++) {
			int botId = 1 + i * 2;
			int backId = 2 + i * 2;
			int expBot = session.pushExplosion(180L, botId, 0.5, 257.06125, -13.5, 4.0);
			for (int j = i + 1; j < 5; j++) {
				int nextBot = 1 + j * 2;
				session.recordImpulse(180L, expBot, nextBot, "b-" + nextBot, 0, -0.99234, 0, 0, -0.99234 * (i + 1), 0, null, null);
			}
			session.recordImpulse(180L, expBot, 20, "w-1", 0, 0.67347, 0, 0, 0.67347 * (i + 1), -0.74953 * i, null, null);
			session.recordImpulse(180L, expBot, 21, "w-2", 0, 0.67347, 0, 0, 0.67347 * (i + 1), -0.74953 * i, null, null);
			session.popExplosion(expBot);
			session.recordRemove(180L, botId, "b-" + botId, "DISCARDED", 0.5, 257.0, -13.5, 0, 0, 0, 0);

			int expBack = session.pushExplosion(180L, backId, 0.5, 259.06125, -11.5, 4.0);
			for (int j = i + 1; j < 5; j++) {
				int nextBack = 2 + j * 2;
				session.recordImpulse(180L, expBack, nextBack, "k-" + nextBack, 0, -0.99234, 0, 0, -0.99234 * (i + 1), 0, null, null);
			}
			session.recordImpulse(180L, expBack, 20, "w-1", 0, -0.02295, -0.74953, 0, 0.65 * (i + 1), -0.74953 * (i + 1), null, null);
			session.recordImpulse(180L, expBack, 21, "w-2", 0, -0.02295, -0.74953, 0, 0.65 * (i + 1), -0.74953 * (i + 1), null, null);
			session.popExplosion(expBack);
			session.recordRemove(180L, backId, "k-" + backId, "DISCARDED", 0.5, 259.0, -11.5, 0, 0, 0, 0);
		}
		session.recordMove(180L, 20, "w-1", 0, 3.25, -3.75, 0, 1.02, -3.75, 0.5, 260.02, -17.25, 0, 0, -3.75, false, true, false, false);
		session.recordMove(180L, 21, "w-2", 0, 3.25, -3.75, 0, 1.02, -3.75, 0.5, 260.02, -17.25, 0, 0, -3.75, false, true, false, false);

		TraceSummary summary = manager.stopSession();
		assertEquals(3, summary.clusters.size(), "Expected 2 stationary propellant clusters + 1 warhead cluster");
		assertEquals(5, summary.clusters.get(0).count);
		assertEquals(5, summary.clusters.get(1).count);
		assertEquals(2, summary.clusters.get(2).count);
		assertEquals(10, summary.clusters.get(2).impulses.size(), "Interleaved impulses must preserve per-wave explosionGroupId attribution");
		for (int idx = 0; idx < 10; idx++) {
			assertEquals(1, summary.clusters.get(2).impulses.get(idx).explosionCount);
			assertEquals(idx + 1, summary.clusters.get(2).impulses.get(idx).explosionGroupId);
		}
		assertEquals(10, summary.explosionGroups.size(), "Run-length EM order preserves all 10 interleaved explosion waves");
		assertEquals(1, summary.explosionGroups.get(0).emWave);
		assertEquals(2, summary.explosionGroups.get(1).emWave);
		assertEquals(10, summary.explosionGroups.get(9).emWave);
		assertEquals(1, summary.explosionTicks.size());
		assertEquals(10, summary.explosionTicks.get(0).groupCount);
		assertEquals(10, summary.explosionTicks.get(0).totalCount);
		assertEquals(Math.hypot(2.0, 2.0), summary.explosionTicks.get(0).maxChainSpread, 1e-6);
		// Unexploded warheads should report chunk coordinates [floorDiv(0,16), floorDiv(-18,16)] = [0, -2]
		assertEquals(2, summary.unexplodedEntities.size());
		assertArrayEquals(new int[]{0, -2}, summary.unexplodedEntities.get(0).chunkPos);
		assertTrue(summary.warnings.get(0).contains("[0,-2]"));
	}

	@Test
	void deduplicatesStaticOnGroundCollisionsWhileKeepingTransitions(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		TraceSession session = manager.startSession("static_ground", TraceMode.CLUSTERED, 200L, false);

		session.recordSpawn(200L, 10, "t-10", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 80);
		for (int dt = 1; dt <= 80; dt++) {
			session.recordTickPre(200L + dt, 10, "t-10", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 80 - dt);
			session.recordMove(200L + dt, 10, "t-10",
					0.0, -0.04, 0.0,
					0.0, 0.0, 0.0,
					0.5, 64.0, 0.5,
					0.0, 0.0, 0.0,
					false, true, false, true);
		}
		session.recordRemove(280L, 10, "t-10", "DISCARDED", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 0);

		TraceSummary summary = manager.stopSession();
		assertNotNull(summary);
		TraceSummary.EntitySummary es = summary.entities.get(10);
		assertNotNull(es);
		assertEquals(80, es.collisionCount);
		assertEquals(1, es.keyCollisions.size(), "80 static onGround ticks must deduplicate to 1 keyCollision");
		assertTrue(summary.unexplodedEntities.isEmpty());
		assertTrue(summary.warnings.isEmpty());

		// Also verify non-static transitions (hitX or moved position) are preserved
		TraceSession session2 = manager.startSession("transition_ground", TraceMode.CLUSTERED, 300L, false);
		session2.recordSpawn(300L, 11, "t-11", 0.5, 65.0, 0.5, 0.0, -0.04, 0.0, 80);
		// Tick 1: lands from air onto ground (actY != 0)
		session2.recordMove(301L, 11, "t-11", 0, -0.04, 0, 0, -0.02, 0, 0.5, 64.0, 0.5, 0, 0, 0, false, true, false, true);
		// Tick 2..5: static at 64.0 -> tick 2 kept (first static frame), ticks 3..5 deduped
		for (int dt = 2; dt <= 5; dt++) {
			session2.recordMove(300L + dt, 11, "t-11", 0, -0.04, 0, 0, 0, 0, 0.5, 64.0, 0.5, 0, 0, 0, false, true, false, true);
		}
		// Tick 6: hits wall along X -> kept
		session2.recordMove(306L, 11, "t-11", 0.5, -0.04, 0, 0.2, 0, 0, 0.7, 64.0, 0.5, 0, 0, 0, true, true, false, true);
		session2.recordRemove(307L, 11, "t-11", "DISCARDED", 0.7, 64.0, 0.5, 0, 0, 0, 0);
		TraceSummary s2 = manager.stopSession();
		assertEquals(6, s2.entities.get(11).collisionCount);
		assertEquals(3, s2.entities.get(11).keyCollisions.size());
	}

	@Test
	void flagsUnexplodedEntitiesWithWarningsAndBuildsCompactMap(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		TraceSession session = manager.startSession("unexploded_test", TraceMode.CLUSTERED, 500L, false);

		// Entity 1 explodes normally
		session.recordSpawn(500L, 1, "p-1", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 10);
		session.recordTickPre(510L, 1, "p-1", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 0);
		session.recordRemove(510L, 1, "p-1", "DISCARDED", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 0);

		// Entity 2 flies into unloaded chunks / runs out of steps with finalFuse = 45
		session.recordSpawn(500L, 2, "w-2", 0.5, 64.0, 0.5, 4.0, 0.5, 0.0, 80);
		session.recordTickPre(535L, 2, "w-2", 140.5, 81.5, 0.5, 3.8, 0.2, 0.0, 45);
		session.recordMove(535L, 2, "w-2", 3.8, 0.2, 0.0, 3.8, 0.2, 0.0, 144.3, 81.7, 0.5, 3.8, 0.2, 0.0, false, false, false, false);

		TraceSummary summary = manager.stopSession();
		assertNotNull(summary);
		assertEquals(1, summary.unexplodedEntities.size());
		TraceSummary.UnexplodedEntity ue = summary.unexplodedEntities.getFirst();
		assertEquals(2, ue.entityId);
		assertEquals(535L, ue.lastTick);
		assertEquals(45, ue.finalFuse);
		assertArrayEquals(new double[]{144.3, 81.7, 0.5}, ue.pos, 1e-12);
		assertArrayEquals(new double[]{3.8, 0.2, 0.0}, ue.vel, 1e-12);
		assertFalse(summary.warnings.isEmpty());
		assertTrue(summary.warnings.getFirst().contains("1"));

		summary.snapshotDiff = new RegionSnapshotManager.DiffResult(
				"target", "minecraft:overworld", 100, 1, false,
				List.of(new RegionSnapshotManager.BlockDiff(10, 64, 10, "Block{minecraft:stone}", "Block{minecraft:air}"))
		);

		Map<String, Object> compact = summary.toCompactMap();
		assertFalse(compact.containsKey("entities"), "toCompactMap must omit entities");
		assertFalse(compact.containsKey("explosions"), "toCompactMap must omit explosions");
		assertEquals(summary.runId, compact.get("runId"));
		assertSame(summary.clusters, compact.get("clusters"));
		assertSame(summary.explosionGroups, compact.get("explosionGroups"));
		assertSame(summary.unexplodedEntities, compact.get("unexplodedEntities"));
		assertSame(summary.warnings, compact.get("warnings"));
		assertSame(summary.snapshotDiff, compact.get("snapshotDiff"));
		assertEquals(compact, summary.toCompact());
	}

	@Test
	void whitelistFiltersOutGhostTntsAndTheirExplosions(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		TraceSession session = manager.startSession("whitelist_test", TraceMode.CLUSTERED, 100L, true, true);
		assertTrue(session.isWhitelistEnabled());
		session.allowEntityId(1);
		session.allowEntityId(2);

		// Whitelisted salvo TNTs (1 & 2)
		session.recordSpawn(100L, 1, "s-1", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 10);
		session.recordSpawn(100L, 2, "s-2", 1.5, 64.0, 0.5, 0.0, 0.0, 0.0, 20);

		// Stray ghost TNTs (999 & 1000) far away in loaded chunks
		session.recordSpawn(100L, 999, "ghost-999", 300.5, 70.0, 300.5, 1.0, 0.0, 0.0, 60);
		session.recordTickPre(105L, 999, "ghost-999", 301.5, 70.0, 300.5, 1.0, 0.0, 0.0, 55);
		session.recordMove(105L, 999, "ghost-999", 1.0, 0.0, 0.0, 1.0, 0.0, 0.0,
				302.5, 70.0, 300.5, 1.0, 0.0, 0.0, false, false, false, false);

		// Ghost TNT 999 explodes -> must return -1 and record nothing (even if near a whitelisted entity)
		int ghostExp = session.pushExplosion(106L, 999, 302.5, 70.0, 300.5, 4.0);
		assertEquals(-1, ghostExp);
		assertNull(session.currentExplosionId());
		session.popExplosion(ghostExp);
		session.recordRemove(106L, 999, "ghost-999", "DISCARDED", 302.5, 70.0, 300.5, 0, 0, 0, 0);

		// Ghost TNT 1000 never explodes (would otherwise pollute unexplodedEntities & warnings!)
		session.recordSpawn(100L, 1000, "ghost-1000", 400.5, 64.0, 400.5, 0.0, 0.0, 0.0, 50);
		session.recordTickPre(110L, 1000, "ghost-1000", 400.5, 64.0, 400.5, 0.0, 0.0, 0.0, 40);

		// Whitelisted TNT 1 explodes on tick 110 and pushes both TNT 2 and ghost TNT 1000
		session.recordTickPre(110L, 1, "s-1", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 0);
		int salvoExp = session.pushExplosion(110L, 1, 0.5, 64.0625, 0.5, 4.0);
		assertTrue(salvoExp > 0);
		assertEquals(salvoExp, session.currentExplosionId());
		session.recordImpulse(110L, salvoExp, 2, "s-2", 0.75, 0.25, 0.0, 0.75, 0.25, 0.0, 1.0, 1.0);
		session.recordImpulse(110L, salvoExp, 1000, "ghost-1000", 0.5, 0.0, 0.0, 0.5, 0.0, 0.0, 1.0, 1.0);
		session.popExplosion(salvoExp);
		session.recordRemove(110L, 1, "s-1", "DISCARDED", 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 0);

		// TNT 2 also completes and explodes
		session.recordTickPre(120L, 2, "s-2", 5.0, 64.0, 0.5, 0.75, 0.25, 0.0, 0);
		session.recordRemove(120L, 2, "s-2", "DISCARDED", 5.0, 64.0, 0.5, 0.75, 0.25, 0.0, 0);

		TraceSummary summary = manager.stopSession();
		assertNotNull(summary);
		assertNull(summary.ioError);
		assertEquals(2, summary.entities.size());
		assertTrue(summary.entities.containsKey(1));
		assertTrue(summary.entities.containsKey(2));
		assertFalse(summary.entities.containsKey(999));
		assertFalse(summary.entities.containsKey(1000));
		assertTrue(summary.unexplodedEntities.isEmpty(), "Ghost TNT 1000 must not pollute unexplodedEntities");
		assertTrue(summary.warnings.isEmpty(), "Ghost TNT 1000 must not trigger unexploded warnings");
		assertEquals(1, summary.explosionCount);
		assertEquals(1, summary.explosionGroups.size());
		assertEquals(2, summary.clusters.size());
	}

	@Test
	void populatesRelativeTicksAnchoredAtFirstTntSpawnForSixDigitWorldClock(@TempDir Path tempDir) throws Exception {
		TraceManager manager = new TraceManager(tempDir);
		// Session starts at 795360, but first TNT spawns 9 ticks later at 795369 => baseTick must be 795369 (GT 0)
		TraceSession session = manager.startSession("six_digit_gt", TraceMode.CLUSTERED, 795360L, false);

		session.recordSpawn(795369L, 1, "p-1", 0.5, 160.0, 0.5, 0, 0, 0, 80);
		session.recordSpawn(795402L, 2, "w-2", 0.5, 160.75, 0.5, 0, 0, 0, 80);

		int exp = session.pushExplosion(795449L, 1, 0.5, 160.06125, 0.5, 4.0);
		session.recordImpulse(795449L, exp, 2, "w-2", 0.0, 0.85, 1.2, 0.0, 0.85, 1.2, 0.7, 0.6667);
		session.popExplosion(exp);
		session.recordRemove(795449L, 1, "p-1", "DISCARDED", 0.5, 160.0, 0.5, 0, 0, 0, 0);

		session.recordMove(795450L, 2, "w-2", 0.0, 0.81, 1.2, 0.0, 0.5, 1.2, 0.5, 161.25, 1.7, 0.0, 0.0, 1.2, false, true, false, false);

		TraceSummary summary = manager.stopSession();
		assertEquals(795369L, summary.baseTick);
		assertEquals(795369L, summary.toCompactMap().get("baseTick"));
		assertEquals(80L, summary.explosionGroups.getFirst().relTick);

		TraceSummary.EntityCluster pCluster = summary.clusters.get(0);
		TraceSummary.EntityCluster wCluster = summary.clusters.get(1);
		assertEquals(0L, pCluster.relFirstTick);
		assertEquals(80L, pCluster.relLastTick);
		assertEquals(33L, wCluster.relFirstTick);
		assertEquals(81L, wCluster.relLastTick);
		assertEquals(80L, wCluster.impulses.getFirst().relTick);
		assertEquals(81L, wCluster.keyCollisions.getFirst().relTick);
		assertEquals(81L, summary.unexplodedEntities.getFirst().relLastTick);

		// Verify live snapshotSummary returns a detached defensive copy safe against concurrent mutation
		TraceSession live = manager.startSession("live_copy", TraceMode.CLUSTERED, 1000L, false);
		live.recordTickPre(1001L, 99, "stray-99", 50.0, 64.0, 50.0, 0, 0, 0, 10);
		live.recordSpawn(1005L, 100, "real-100", 0.5, 64.0, 0.5, 0, 0, 0, 80);
		TraceSummary snap = live.snapshotSummary();
		assertEquals(1005L, snap.baseTick, "Explicit spawn tick 1005 must win over stray tick_pre 1001");
		live.recordSpawn(1006L, 101, "real-101", 1.5, 64.0, 0.5, 0, 0, 0, 80);
		assertEquals(2, snap.entities.size(), "Mutating active session must not mutate previously returned snapshotSummary");
		TraceSummary stoppedEmptyEnd = manager.stopSession(1090L);
		assertEquals(1090L, stoppedEmptyEnd.endTick);
	}
}
