package dev.fusetick.trace;

import dev.fusetick.config.FuseTickConfig;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Automatic &amp; bounded-duration trajectory capture controller for finished redstone cannons.
 *
 * <ul>
 *   <li>When {@code auto} is enabled (armed), waits for a quiet pre-window ({@code quietPreGt}) with no
 *       spawning TNT, then starts an {@code auto_shot} trace session on the very first {@code PrimedTnt} spawn.</li>
 *   <li>Subsequent TNT spawns within {@code waveGapGt} (default 80 GT) extend the same shot.</li>
 *   <li>Finalizes and flushes once {@code waveGapGt} ticks have elapsed since the last spawn and all
 *       tracked TNTs have removed/exploded (with a bounded grace window for unloaded-chunk stragglers),
 *       or immediately when {@code maxDurationGt} (default 600 GT) is reached.</li>
 *   <li>Ring-buffer prunes only {@code auto_shot} files to keep the newest {@code maxKeep} (default 10)
 *       shots without ever deleting manual or preset traces.</li>
 *   <li>Also enforces {@code maxDurationGt} on manual {@code /fusetick trace start} sessions so forgotten
 *       recordings auto-truncate cleanly.</li>
 * </ul>
 */
public final class AutoCaptureController {
	public static final String AUTO_SHOT_PREFIX = "auto_shot";
	public static final int DEFAULT_MAX_KEEP = 10;
	public static final int DEFAULT_WAVE_GAP_GT = 80;
	public static final int DEFAULT_MAX_DURATION_GT = 600;
	public static final int DEFAULT_QUIET_PRE_GT = 20;
	private static final int STRAGGLER_GRACE_GT = 100;

	private static final ExecutorService AUTO_PRUNE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "fusetick-auto-pruner");
		t.setDaemon(true);
		return t;
	});

	public enum State {
		OFF,
		ARMED,
		RECORDING
	}

	public record CaptureEvent(String kind, String runId, TraceSummary summary, String message) {}

	public record Config(boolean enabled, int maxKeep, int waveGapGt, int maxDurationGt, int quietPreGt) {}

	private final TraceManager traceManager;
	private final FuseTickConfig configStore;

	private volatile boolean enabled = false;
	private volatile int maxKeep = DEFAULT_MAX_KEEP;
	private volatile int waveGapGt = DEFAULT_WAVE_GAP_GT;
	private volatile int maxDurationGt = DEFAULT_MAX_DURATION_GT;
	private volatile int quietPreGt = DEFAULT_QUIET_PRE_GT;

	// Guarded by synchronized(this)
	private TraceSession capturingSession;
	private long captureStartTick = Long.MIN_VALUE;
	private long lastSpawnTick = Long.MIN_VALUE;
	private long lastQuietAnchorTick = Long.MIN_VALUE;

	public AutoCaptureController(TraceManager traceManager) {
		this(traceManager, null);
	}

	public AutoCaptureController(TraceManager traceManager, FuseTickConfig configStore) {
		this.traceManager = traceManager;
		this.configStore = configStore;
		if (configStore != null) {
			FuseTickConfig.AutoCaptureSettings saved = configStore.getAutoCaptureSettings();
			this.enabled = saved.enabled();
			this.maxKeep = saved.maxKeep();
			this.waveGapGt = saved.waveGapGt();
			this.maxDurationGt = saved.maxDurationGt();
			this.quietPreGt = saved.quietPreGt();
		}
	}

	public boolean isEnabled() {
		return enabled;
	}

	public synchronized Config getConfig() {
		return new Config(enabled, maxKeep, waveGapGt, maxDurationGt, quietPreGt);
	}

	public synchronized State getState() {
		if (capturingSession != null && traceManager.getActive() == capturingSession) {
			return State.RECORDING;
		}
		return enabled ? State.ARMED : State.OFF;
	}

	public synchronized Config setEnabled(boolean enable, long currentTick) {
		this.enabled = enable;
		if (enable) {
			// Reset quiet anchor so the very first shot after enabling starts cleanly
			this.lastQuietAnchorTick = Long.MIN_VALUE;
		} else if (capturingSession != null) {
			// If currently auto-capturing, stop & flush immediately
			if (traceManager.getActive() == capturingSession) {
				traceManager.stopSession(currentTick);
			}
			clearCaptureState(currentTick);
		}
		persistConfig();
		return getConfig();
	}

	public synchronized Config configure(int maxKeep, int waveGapGt, int maxDurationGt, Integer quietPreGt) {
		if (maxKeep < 1 || maxKeep > 100) {
			throw new IllegalArgumentException("maxKeep must be in [1, 100]");
		}
		if (waveGapGt < 1 || waveGapGt > 1200) {
			throw new IllegalArgumentException("waveGapGt must be in [1, 1200]");
		}
		if (maxDurationGt < 20 || maxDurationGt > 12000) {
			throw new IllegalArgumentException("maxDurationGt must be in [20, 12000]");
		}
		int qp = quietPreGt != null ? quietPreGt : this.quietPreGt;
		if (qp < 0 || qp > 1200) {
			throw new IllegalArgumentException("quietPreGt must be in [0, 1200]");
		}
		this.maxKeep = maxKeep;
		this.waveGapGt = waveGapGt;
		this.maxDurationGt = maxDurationGt;
		this.quietPreGt = qp;
		persistConfig();
		return getConfig();
	}

	private void persistConfig() {
		if (configStore != null) {
			configStore.updateAutoCaptureSettings(enabled, maxKeep, waveGapGt, maxDurationGt, quietPreGt);
		}
	}

	public synchronized void resetRuntimeState() {
		this.capturingSession = null;
		this.captureStartTick = Long.MIN_VALUE;
		this.lastSpawnTick = Long.MIN_VALUE;
		this.lastQuietAnchorTick = Long.MIN_VALUE;
	}

	/**
	 * Called from {@code ServerEntityEvents.ENTITY_LOAD} BEFORE {@code session.recordSpawn}
	 * so the triggering first TNT is included in the newly started auto session.
	 */
	public CaptureEvent onTntSpawn(long tick, int entityId) {
		if (!enabled) {
			return null;
		}
		synchronized (this) {
			if (!enabled) {
				return null;
			}
			TraceSession active = traceManager.getActive();
			if (capturingSession != null && active == capturingSession) {
				// Extend current auto-captured shot if within waveGapGt
				if (tick - lastSpawnTick < waveGapGt) {
					lastSpawnTick = tick;
				}
				return null;
			}
			if (capturingSession != null && active != capturingSession) {
				// Session was stopped externally (e.g. /fusetick trace stop)
				clearCaptureState(tick);
			}
			// Do not preempt manual traces or salvo simulations
			if (traceManager.isBusy()) {
				lastQuietAnchorTick = tick;
				return null;
			}
			// Enforce pre-shot quiet window to avoid triggering on trailing fragments
			if (lastQuietAnchorTick != Long.MIN_VALUE && (tick - lastQuietAnchorTick) < quietPreGt) {
				lastQuietAnchorTick = tick;
				return null;
			}
			try {
				TraceSession session = traceManager.startSession(
						AUTO_SHOT_PREFIX, TraceMode.CLUSTERED, tick, false, false
				);
				this.capturingSession = session;
				this.captureStartTick = tick;
				this.lastSpawnTick = tick;
				return new CaptureEvent(
						"started",
						session.getRunId(),
						null,
						"[FuseTick Auto] Capturing " + session.getRunId()
								+ " (gap=" + waveGapGt + "gt, max=" + maxDurationGt + "gt, keep=" + maxKeep + ")"
				);
			} catch (TraceManager.BusyException | IOException e) {
				return null;
			}
		}
	}

	/**
	 * Called once per server tick at {@code END_SERVER_TICK}.
	 * Handles auto-capture completion/truncation and manual-trace maxDurationGt protection.
	 */
	public CaptureEvent onEndServerTick(long tick) {
		return onEndServerTick(tick, true);
	}

	/**
	 * Package-visible overload allowing unit tests to run ring-buffer pruning synchronously.
	 */
	CaptureEvent onEndServerTick(long tick, boolean asyncPrune) {
		TraceSession active = traceManager.getActive();
		if (active == null && capturingSession == null) {
			return null;
		}
		synchronized (this) {
			active = traceManager.getActive();
			if (capturingSession != null) {
				if (active != capturingSession) {
					// Stopped externally
					clearCaptureState(tick);
					return null;
				}
				long elapsed = tick - captureStartTick;
				long sinceLastSpawn = tick - lastSpawnTick;
				boolean hitMaxDuration = elapsed >= maxDurationGt;
				boolean gapReached = sinceLastSpawn >= waveGapGt;
				boolean allSettled = capturingSession.getLiveEntityCount() == 0;
				boolean stragglerTimedOut = sinceLastSpawn >= (long) waveGapGt + STRAGGLER_GRACE_GT;

				if (hitMaxDuration || (gapReached && (allSettled || stragglerTimedOut))) {
					if (hitMaxDuration) {
						capturingSession.markExternalTruncated("maxDurationGt (" + maxDurationGt + " GT) exceeded");
					} else if (!allSettled && stragglerTimedOut) {
						capturingSession.markExternalTruncated("straggler grace timeout after waveGapGt");
					}
					TraceSummary summary = traceManager.stopSession(tick);
					clearCaptureState(tick);
					scheduleAutoPrune(asyncPrune);
					if (summary != null) {
						long span = Math.max(0L, summary.endTick - summary.baseTick);
						String truncTag = summary.truncated ? ", TRUNCATED" : "";
						return new CaptureEvent(
								"finished",
								summary.runId,
								summary,
								"[FuseTick Auto] Saved " + summary.runId
										+ " (span=" + span + "gt, explosions=" + summary.explosionCount
										+ ", clusters=" + summary.clusters.size() + truncTag + ")"
						);
					}
				}
				return null;
			}

			// Manual trace session maxDurationGt safety guard (never interferes with salvo simulator)
			if (active != null && !traceManager.isSimulationLocked()) {
				long elapsed = tick - active.getStartTick();
				if (elapsed >= maxDurationGt) {
					active.markExternalTruncated("maxDurationGt (" + maxDurationGt + " GT) exceeded");
					TraceSummary summary = traceManager.stopSession(tick);
					if (summary != null) {
						return new CaptureEvent(
								"manual_truncated",
								summary.runId,
								summary,
								"[FuseTick] Manual trace " + summary.runId
										+ " reached maxDurationGt (" + maxDurationGt + " GT) and was auto-stopped."
						);
					}
				}
			}
			return null;
		}
	}

	private void clearCaptureState(long anchorTick) {
		this.capturingSession = null;
		this.captureStartTick = Long.MIN_VALUE;
		this.lastSpawnTick = Long.MIN_VALUE;
		this.lastQuietAnchorTick = anchorTick;
	}

	private void scheduleAutoPrune(boolean async) {
		Path dir = traceManager.getTracesDir();
		int keep = this.maxKeep;
		if (async) {
			CompletableFuture.runAsync(() -> TraceManager.pruneAutoTraces(dir, AUTO_SHOT_PREFIX, keep), AUTO_PRUNE_EXECUTOR);
		} else {
			TraceManager.pruneAutoTraces(dir, AUTO_SHOT_PREFIX, keep);
		}
	}
}
