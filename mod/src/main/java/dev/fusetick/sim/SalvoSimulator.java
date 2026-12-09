package dev.fusetick.sim;

import dev.fusetick.trace.TraceManager;
import dev.fusetick.trace.TraceMode;
import dev.fusetick.trace.TraceSession;
import dev.fusetick.trace.TraceSummary;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Deterministic multi-wave TNT salvo simulator guarded by single-flight locking.
 * Supports fast stepped simulation ("step", default for HTTP/AI), uncapped CPU tick
 * sprinting ("sprint", fastest for batch sweeps), and live playback ("realtime",
 * default for in-game command blocks so players can watch).
 * Never blocks the server main thread: wave spawning and completion are driven
 * asynchronously via ServerTickEvents.END_SERVER_TICK.
 */
public final class SalvoSimulator {
	public static final int MAX_TOTAL_TNTS = 2000;
	public static final int MAX_STEPS = 1200;

	private final TraceManager traceManager;
	private final RegionSnapshotManager snapshotManager;
	private final AtomicReference<ActiveRun> activeRun = new AtomicReference<>(null);

	public SalvoSimulator(TraceManager traceManager, RegionSnapshotManager snapshotManager) {
		this.traceManager = traceManager;
		this.snapshotManager = snapshotManager;
	}

	/** Invoked on END_SERVER_TICK on the server main thread. */
	public void onEndServerTick(MinecraftServer server) {
		ActiveRun run = activeRun.get();
		if (run == null) return;
		long now = run.level.getGameTime();

		// Spawn any waves scheduled for this exact gameTime (or earlier if ticks were skipped)
		NavigableMap<Long, List<WaveSpec>> dueMap = run.dueWaves.headMap(now, true);
		if (!dueMap.isEmpty()) {
			List<List<WaveSpec>> dueBatches = new ArrayList<>(dueMap.values());
			dueMap.clear();
			for (List<WaveSpec> batch : dueBatches) {
				for (WaveSpec w : batch) {
					spawnWave(run.level, run.session, run.trackOnlySalvoEntities, w);
				}
			}
		}

		if (now >= run.targetGameTime) {
			if (activeRun.compareAndSet(run, null)) {
				if (run.autoFinalizeOnMainThread) {
					finalizeRunOnMainThread(server, run);
				} else {
					run.stepDone.complete(now);
				}
			}
		}
	}

	public void onServerStopping() {
		ActiveRun run = activeRun.getAndSet(null);
		if (run != null) {
			if (run.autoFinalizeOnMainThread) {
				if (traceManager.getActive() != null) {
					traceManager.stopSession();
				}
				traceManager.releaseSimulationLock();
			}
			run.stepDone.completeExceptionally(new IllegalStateException("Server is stopping"));
		}
	}

	/**
	 * Fire-and-forget entry point for in-game /fusetick salvo run (runs on server main thread).
	 */
	public void startFromMainThread(
			MinecraftServer server,
			SalvoRequest req,
			String stepModeOverride,
			Consumer<TraceSummary> onComplete,
			Consumer<String> onError
	) {
		validateRequest(req);
		StepMode stepMode = StepMode.parseOrDefault(
				stepModeOverride != null && !stepModeOverride.isBlank() ? stepModeOverride : req.stepMode);
		int steps = resolveSteps(req);

		traceManager.acquireSimulationLock();
		try {
			ActiveRun run = prepareRunOnMainThread(server, req, steps, stepMode, true, onComplete, onError);
			activeRun.set(run);
			startTickDriver(server.tickRateManager(), stepMode, steps, run.wasFrozen, req.freezeAfter);
		} catch (Exception e) {
			if (traceManager.getActive() != null) {
				traceManager.stopSession();
			}
			traceManager.releaseSimulationLock();
			throw new RuntimeException(e.getMessage(), e);
		}
	}

	/**
	 * Blocking HTTP worker entry point (never called on the server main thread).
	 */
	public TraceSummary runSalvo(MinecraftServer server, SalvoRequest req) throws Exception {
		validateRequest(req);
		StepMode stepMode = StepMode.parseOrDefault(req.stepMode);
		int steps = resolveSteps(req);

		traceManager.acquireSimulationLock();
		AtomicBoolean cancelled = new AtomicBoolean(false);
		AtomicReference<Boolean> savedWasFrozen = new AtomicReference<>(null);
		boolean completedNormally = false;
		try {
			CompletableFuture<ActiveRun> setupFuture = server.submit(() -> {
				if (cancelled.get()) return null;
				ActiveRun run = prepareRunOnMainThread(server, req, steps, stepMode, false, null, null);
				savedWasFrozen.set(run.wasFrozen);
				activeRun.set(run);
				startTickDriver(server.tickRateManager(), stepMode, steps, run.wasFrozen, req.freezeAfter);
				return run;
			});

			ActiveRun run;
			try {
				run = setupFuture.get(15, TimeUnit.SECONDS);
			} catch (TimeoutException te) {
				cancelled.set(true);
				throw te;
			}
			if (run == null) {
				throw new IllegalStateException("Salvo setup was cancelled");
			}

			long waitMs = stepMode == StepMode.REALTIME
					? Math.max(30_000L, steps * 100L + 15_000L)
					: Math.max(25_000L, steps * 120L + 10_000L);
			try {
				run.stepDone.get(waitMs, TimeUnit.MILLISECONDS);
			} catch (TimeoutException te) {
				activeRun.compareAndSet(run, null);
				throw new TimeoutException(
						"Salvo simulation timed out waiting for " + steps + " ticks (is singleplayer paused on ESC menu?)");
			}

			CompletableFuture<TraceSummary> finishFuture = server.submit(() -> finishStateOnMainThread(server, run));
			TraceSummary result = finishFuture.get(15, TimeUnit.SECONDS);
			completedNormally = true;
			return result;
		} finally {
			cancelled.set(true);
			activeRun.set(null);
			if (!completedNormally) {
				Boolean wasFrozen = savedWasFrozen.get();
				if (wasFrozen != null && server.isRunning()) {
					try {
						server.submit(() -> {
							ServerTickRateManager trm = server.tickRateManager();
							trm.stopSprinting();
							trm.stopStepping();
							trm.setFrozen(wasFrozen);
						}).get(5, TimeUnit.SECONDS);
					} catch (Exception ignored) {
					}
				}
			}
			if (traceManager.getActive() != null) {
				traceManager.stopSession();
			}
			traceManager.releaseSimulationLock();
		}
	}

	private static void startTickDriver(
			ServerTickRateManager trm,
			StepMode stepMode,
			int steps,
			boolean wasFrozen,
			Boolean freezeAfter
	) {
		switch (stepMode) {
			case STEP -> trm.stepGameIfPaused(steps);
			case SPRINT -> {
				// requestGameToSprint snapshots isFrozen() into previousIsFrozen and immediately calls setFrozen(false).
				// Pre-seed with the desired post-run frozen state so auto-finishTickSprint on the next loop agrees.
				boolean targetFrozen = freezeAfter != null ? freezeAfter : wasFrozen;
				trm.setFrozen(targetFrozen);
				trm.requestGameToSprint(steps);
			}
			case REALTIME -> {
				// Plays live at 20 TPS; already unfrozen in prepareRunOnMainThread.
			}
		}
	}

	private ActiveRun prepareRunOnMainThread(
			MinecraftServer server,
			SalvoRequest req,
			int steps,
			StepMode stepMode,
			boolean autoFinalize,
			Consumer<TraceSummary> onComplete,
			Consumer<String> onError
	) {
		ServerLevel level = DimensionHelper.resolveLevel(server, req.dimension);
		if (req.restoreBefore && req.snapshotName != null && !req.snapshotName.isBlank()) {
			snapshotManager.restore(server, req.snapshotName, true);
		}
		if (req.clearAllTnt) {
			List<PrimedTnt> toClear = new ArrayList<>();
			for (Entity entity : level.getAllEntities()) {
				if (entity instanceof PrimedTnt tnt) {
					toClear.add(tnt);
				}
			}
			for (PrimedTnt tnt : toClear) {
				tnt.discard();
			}
		} else if (req.clearTntBox != null) {
			AABB box = new AABB(
					Math.min(req.clearTntBox.min[0], req.clearTntBox.max[0]),
					Math.min(req.clearTntBox.min[1], req.clearTntBox.max[1]),
					Math.min(req.clearTntBox.min[2], req.clearTntBox.max[2]),
					Math.max(req.clearTntBox.min[0], req.clearTntBox.max[0]),
					Math.max(req.clearTntBox.min[1], req.clearTntBox.max[1]),
					Math.max(req.clearTntBox.min[2], req.clearTntBox.max[2])
			);
			for (PrimedTnt old : level.getEntitiesOfClass(PrimedTnt.class, box)) {
				old.discard();
			}
		}

		long startTime = level.getGameTime();
		ServerTickRateManager trm = server.tickRateManager();
		boolean wasFrozen = trm.isFrozen();
		switch (stepMode) {
			case REALTIME, SPRINT -> {
				if (wasFrozen) trm.setFrozen(false);
			}
			case STEP -> trm.setFrozen(true);
		}

		TraceSession session;
		try {
			session = traceManager.startSession(
					req.name != null ? req.name : "salvo",
					TraceMode.parseOrDefault(req.mode),
					startTime,
					true,
					req.trackOnlySalvoEntities
			);
		} catch (Exception e) {
			trm.setFrozen(wasFrozen);
			throw new RuntimeException(e);
		}

		List<WaveSpec> allWaves = collectWaves(req);
		NavigableMap<Long, List<WaveSpec>> dueWaves = new TreeMap<>();
		for (WaveSpec w : allWaves) {
			if (w.delay <= 0) {
				spawnWave(level, session, req.trackOnlySalvoEntities, w);
			} else {
				dueWaves.computeIfAbsent(startTime + w.delay, k -> new ArrayList<>()).add(w);
			}
		}

		return new ActiveRun(
				level,
				session,
				startTime + steps,
				dueWaves,
				wasFrozen,
				stepMode,
				req.trackOnlySalvoEntities,
				req.restoreAfter,
				req.snapshotName,
				req.diffSnapshot,
				req.freezeAfter,
				autoFinalize,
				onComplete,
				onError,
				new CompletableFuture<>()
		);
	}

	private void finalizeRunOnMainThread(MinecraftServer server, ActiveRun run) {
		try {
			TraceSummary summary = finishStateOnMainThread(server, run);
			traceManager.releaseSimulationLock();
			if (run.onComplete != null) {
				run.onComplete.accept(summary);
			}
		} catch (Exception e) {
			if (traceManager.getActive() != null) {
				traceManager.stopSession();
			}
			traceManager.releaseSimulationLock();
			if (run.onError != null) {
				run.onError.accept(e.getMessage());
			}
		}
	}

	private TraceSummary finishStateOnMainThread(MinecraftServer server, ActiveRun run) {
		RegionSnapshotManager.DiffResult diffResult = null;
		if (run.diffSnapshot != null && !run.diffSnapshot.isBlank()) {
			diffResult = snapshotManager.diff(server, run.diffSnapshot, 32);
		}
		TraceSummary summary = traceManager.stopSession(run.level.getGameTime());
		if (summary != null && diffResult != null) {
			summary.snapshotDiff = diffResult;
		}
		if (run.restoreAfter && run.snapshotName != null && !run.snapshotName.isBlank()) {
			snapshotManager.restore(server, run.snapshotName, true);
		}
		ServerTickRateManager trm = server.tickRateManager();
		if (run.stepMode == StepMode.SPRINT) {
			trm.stopSprinting();
		}
		if (run.freezeAfter != null) {
			trm.setFrozen(run.freezeAfter);
		} else {
			trm.setFrozen(run.wasFrozen);
		}
		return summary;
	}

	private static void spawnWave(ServerLevel level, TraceSession session, boolean trackOnlySalvoEntities, WaveSpec w) {
		int count = Math.max(1, w.count);
		for (int i = 0; i < count; i++) {
			PrimedTnt tnt = new PrimedTnt(EntityTypes.TNT, level);
			tnt.setPos(w.x, w.y, w.z);
			tnt.setDeltaMovement(w.vx, w.vy, w.vz);
			tnt.setFuse(w.fuse);
			if (trackOnlySalvoEntities && session != null) {
				session.allowEntityId(tnt.getId());
			}
			// Spawn event is recorded single-source via ServerEntityEvents.ENTITY_LOAD
			level.addFreshEntity(tnt);
		}
	}

	public static void validateRequest(SalvoRequest req) {
		if (req == null) {
			throw new IllegalArgumentException("Salvo request must not be null");
		}
		StepMode.parseOrDefault(req.stepMode);
		List<WaveSpec> allWaves = collectWaves(req);
		if (allWaves.isEmpty()) {
			throw new IllegalArgumentException("At least one entry in 'waves' or 'tnts' is required");
		}
		int totalCount = 0;
		for (WaveSpec w : allWaves) {
			if (w.delay < 0 || w.delay > MAX_STEPS) {
				throw new IllegalArgumentException("Wave delay must be in 0.." + MAX_STEPS);
			}
			if (w.count < 1) {
				throw new IllegalArgumentException("Wave count must be >= 1");
			}
			if (w.fuse < 0 || w.fuse > MAX_STEPS) {
				throw new IllegalArgumentException("Wave fuse must be in 0.." + MAX_STEPS);
			}
			totalCount += w.count;
			if (totalCount > MAX_TOTAL_TNTS) {
				throw new IllegalArgumentException("Total TNT count exceeds max " + MAX_TOTAL_TNTS);
			}
		}
		if (req.clearTntBox != null) {
			if (req.clearTntBox.min == null || req.clearTntBox.max == null
					|| req.clearTntBox.min.length != 3 || req.clearTntBox.max.length != 3) {
				throw new IllegalArgumentException("clearTntBox.min and max must be [x, y, z] arrays");
			}
		}
	}

	public static List<WaveSpec> collectWaves(SalvoRequest req) {
		List<WaveSpec> out = new ArrayList<>();
		if (req.waves != null) {
			for (int idx = 0; idx < req.waves.size(); idx++) {
				WaveSpec w = req.waves.get(idx);
				if (w != null) {
					double[] coords = w.resolveCoordinates(idx);
					WaveSpec normalized = new WaveSpec();
					normalized.delay = w.delay;
					normalized.x = coords[0];
					normalized.y = coords[1];
					normalized.z = coords[2];
					normalized.pos = coords;
					if (w.vel != null && w.vel.length == 3) {
						normalized.vx = w.vel[0];
						normalized.vy = w.vel[1];
						normalized.vz = w.vel[2];
					} else {
						normalized.vx = w.vx;
						normalized.vy = w.vy;
						normalized.vz = w.vz;
					}
					normalized.fuse = w.fuse;
					normalized.count = w.count <= 0 ? 1 : w.count;
					out.add(normalized);
				}
			}
		}
		if (req.tnts != null) {
			for (int idx = 0; idx < req.tnts.size(); idx++) {
				TntSpec t = req.tnts.get(idx);
				if (t != null) {
					if (t.x == null || t.y == null || t.z == null
							|| !Double.isFinite(t.x) || !Double.isFinite(t.y) || !Double.isFinite(t.z)) {
						throw new IllegalArgumentException("tnts[" + idx + "] requires finite x, y, and z coordinates");
					}
					WaveSpec w = new WaveSpec();
					w.delay = t.delay;
					w.x = t.x;
					w.y = t.y;
					w.z = t.z;
					w.pos = new double[]{t.x, t.y, t.z};
					w.vx = t.vx;
					w.vy = t.vy;
					w.vz = t.vz;
					w.fuse = t.fuse;
					w.count = t.count <= 0 ? 1 : t.count;
					out.add(w);
				}
			}
		}
		return out;
	}

	private static int resolveSteps(SalvoRequest req) {
		if (req.steps > 0) {
			return Math.min(req.steps, MAX_STEPS);
		}
		int maxEnd = 85;
		for (WaveSpec w : collectWaves(req)) {
			maxEnd = Math.max(maxEnd, w.delay + w.fuse + 5);
		}
		return Math.min(maxEnd, MAX_STEPS);
	}

	public enum StepMode {
		STEP,
		SPRINT,
		REALTIME;

		public static StepMode parseOrDefault(String raw) {
			if (raw == null || raw.isBlank()) {
				return STEP;
			}
			return switch (raw.trim().toLowerCase(Locale.ROOT)) {
				case "step" -> STEP;
				case "sprint" -> SPRINT;
				case "realtime" -> REALTIME;
				default -> throw new IllegalArgumentException(
						"Invalid stepMode '" + raw + "'; expected 'step', 'sprint', or 'realtime'");
			};
		}
	}

	private record ActiveRun(
			ServerLevel level,
			TraceSession session,
			long targetGameTime,
			NavigableMap<Long, List<WaveSpec>> dueWaves,
			boolean wasFrozen,
			StepMode stepMode,
			boolean trackOnlySalvoEntities,
			boolean restoreAfter,
			String snapshotName,
			String diffSnapshot,
			Boolean freezeAfter,
			boolean autoFinalizeOnMainThread,
			Consumer<TraceSummary> onComplete,
			Consumer<String> onError,
			CompletableFuture<Long> stepDone
	) {}

	public static final class TntSpec {
		public int delay;
		public Double x;
		public Double y;
		public Double z;
		public double vx;
		public double vy;
		public double vz;
		public int fuse = 80;
		public int count = 1;
	}

	public static final class WaveSpec {
		public int delay;
		public double[] pos;
		public double[] vel;
		public Double x;
		public Double y;
		public Double z;
		public double vx;
		public double vy;
		public double vz;
		public int fuse = 80;
		public int count = 1;

		public double[] resolveCoordinates(int index) {
			boolean hasPos = pos != null;
			boolean hasAnyXyz = x != null || y != null || z != null;
			if (!hasPos && !hasAnyXyz) {
				throw new IllegalArgumentException(
						"waves[" + index + "] is missing coordinates (provide pos:[x,y,z] or explicit x, y, z)");
			}
			if (hasPos) {
				if (pos.length != 3 || !Double.isFinite(pos[0]) || !Double.isFinite(pos[1]) || !Double.isFinite(pos[2])) {
					throw new IllegalArgumentException("waves[" + index + "].pos must be a finite [x, y, z] array");
				}
				if (hasAnyXyz) {
					if (x == null || y == null || z == null
							|| Math.abs(pos[0] - x) > 1e-9
							|| Math.abs(pos[1] - y) > 1e-9
							|| Math.abs(pos[2] - z) > 1e-9) {
						throw new IllegalArgumentException(
								"waves[" + index + "] specifies conflicting pos and x/y/z coordinates");
					}
				}
				return new double[]{pos[0], pos[1], pos[2]};
			}
			if (x == null || y == null || z == null
					|| !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
				throw new IllegalArgumentException("waves[" + index + "] requires finite x, y, and z coordinates");
			}
			return new double[]{x, y, z};
		}
	}

	public static final class BoxSpec {
		public double[] min;
		public double[] max;
	}

	public static final class SalvoRequest {
		public String name = "salvo";
		public String mode = "clustered";
		public String stepMode = "step";
		public String detail;
		public String dimension;
		public String snapshotName;
		public String diffSnapshot;
		public boolean restoreBefore;
		public boolean restoreAfter;
		public boolean trackOnlySalvoEntities = true;
		public boolean clearAllTnt = false;
		public BoxSpec clearTntBox;
		public List<WaveSpec> waves;
		public List<TntSpec> tnts;
		public int steps;
		public Boolean freezeAfter = Boolean.TRUE;
	}
}
