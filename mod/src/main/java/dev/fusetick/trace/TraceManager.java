package dev.fusetick.trace;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import dev.fusetick.render.TraceFileResolver;

/**
 * Manages the single active TNT recording session (single-flight lock) and
 * provides bounded history + filtered JSONL trace reading.
 */
public final class TraceManager {
	private static final Gson GSON = new Gson();
	private static final DateTimeFormatter RUN_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
	private static final int MAX_HISTORY = 32;
	public static final int MAX_DISK_TRACES = 200;
	private static final int PRUNE_CHECK_INTERVAL = 20;
	private static final ExecutorService PRUNE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "fusetick-trace-pruner");
		t.setDaemon(true);
		return t;
	});

	private final Path tracesDir;
	private final TraceLimits defaultLimits;
	private final AtomicInteger runCounter = new AtomicInteger(0);

	// Fast-path volatile reference read by Mixins on every tick; null when idle.
	private volatile TraceSession activeSession;
	private boolean simulationLocked;

	private final Map<String, TraceSummary> history = new LinkedHashMap<>();

	public TraceManager(Path tracesDir) {
		this(tracesDir, TraceLimits.DEFAULT);
	}

	public TraceManager(Path tracesDir, TraceLimits defaultLimits) {
		this.tracesDir = tracesDir;
		this.defaultLimits = defaultLimits;
	}

	/** Hot-path accessor for Mixins: zero allocation when idle. */
	public TraceSession getActive() {
		return activeSession;
	}

	public Path getTracesDir() {
		return tracesDir;
	}

	public synchronized boolean isBusy() {
		return activeSession != null || simulationLocked;
	}

	public synchronized boolean isSimulationLocked() {
		return simulationLocked;
	}

	public synchronized void acquireSimulationLock() {
		if (activeSession != null || simulationLocked) {
			throw new BusyException("Another trace or salvo simulation is already in progress");
		}
		simulationLocked = true;
	}

	public synchronized void releaseSimulationLock() {
		simulationLocked = false;
	}

	public synchronized TraceSession startSession(String name, long currentTick, boolean fromSimulation) throws IOException {
		return startSession(name, TraceMode.CLUSTERED, currentTick, fromSimulation);
	}

	public synchronized TraceSession startSession(String name, TraceMode mode, long currentTick, boolean fromSimulation) throws IOException {
		return startSession(name, mode, currentTick, fromSimulation, false);
	}

	public synchronized TraceSession startSession(
			String name,
			TraceMode mode,
			long currentTick,
			boolean fromSimulation,
			boolean whitelistOnly
	) throws IOException {
		if (activeSession != null) {
			throw new BusyException("A trace session is already active: " + activeSession.getRunId());
		}
		if (!fromSimulation && simulationLocked) {
			throw new BusyException("A salvo simulation is currently running");
		}
		String safeName = sanitize(name == null || name.isBlank() ? "trace" : name);
		String runId = AutoCaptureController.AUTO_SHOT_PREFIX.equals(safeName)
				? "auto_" + RUN_TS.format(LocalDateTime.now()) + "-" + runCounter.incrementAndGet()
				: RUN_TS.format(LocalDateTime.now()) + "-" + runCounter.incrementAndGet() + "-" + safeName;
		Path file = tracesDir.resolve(runId + ".jsonl");
		TraceSession session = new TraceSession(runId, safeName, mode, file, currentTick, defaultLimits);
		if (whitelistOnly) {
			session.enableWhitelist();
		}
		activeSession = session;
		return session;
	}

	public synchronized TraceSummary stopSession() {
		return stopSession(null);
	}

	public synchronized TraceSummary stopSession(Long currentEndTick) {
		TraceSession session = activeSession;
		if (session == null) {
			return null;
		}
		activeSession = null;
		if (currentEndTick != null) {
			session.updateEndTickIfLater(currentEndTick);
		}
		TraceSummary summary = session.finishAndFlush(5000);
		recordHistory(summary);
		if (runCounter.get() % PRUNE_CHECK_INTERVAL == 0) {
			Path dir = this.tracesDir;
			CompletableFuture.runAsync(() -> pruneOldTraces(dir, MAX_DISK_TRACES), PRUNE_EXECUTOR);
		}
		return summary;
	}

	public static int pruneOldTraces(Path tracesDir, int maxKeep) {
		if (tracesDir == null || maxKeep < 1 || !Files.isDirectory(tracesDir)) {
			return 0;
		}
		try {
			List<TraceFileResolver.TraceFileEntry> all = TraceFileResolver.listTracesNewestFirst(tracesDir);
			if (all.size() <= maxKeep) {
				return 0;
			}
			Path salvosDir = tracesDir.getParent() != null ? tracesDir.getParent().resolve("salvos") : null;
			Set<String> protectedPresets = new java.util.HashSet<>(TraceFileResolver.listPresetNames(salvosDir));
			Set<String> keptPresetOnce = new java.util.HashSet<>();

			int deleted = 0;
			for (int i = 0; i < all.size(); i++) {
				TraceFileResolver.TraceFileEntry entry = all.get(i);
				if (i < maxKeep) {
					if (entry.presetName() != null) {
						keptPresetOnce.add(entry.presetName());
					}
					continue;
				}
				if (entry.presetName() != null
						&& protectedPresets.contains(entry.presetName())
						&& keptPresetOnce.add(entry.presetName())) {
					continue;
				}
				if (Files.deleteIfExists(entry.path())) {
					deleted++;
				}
			}
			return deleted;
		} catch (Exception ignored) {
			return 0;
		}
	}

	/**
	 * Ring-buffer pruner dedicated to auto-captured cannon shots (matched strictly by {@code presetName}).
	 * Never deletes manual traces or named salvo preset traces.
	 */
	public static int pruneAutoTraces(Path tracesDir, String autoPresetName, int maxKeep) {
		if (tracesDir == null || autoPresetName == null || autoPresetName.isBlank()
				|| maxKeep < 1 || !Files.isDirectory(tracesDir)) {
			return 0;
		}
		try {
			TraceFileResolver.invalidateCache();
			List<TraceFileResolver.TraceFileEntry> all = TraceFileResolver.listTracesNewestFirst(tracesDir);
			int seen = 0;
			int deleted = 0;
			for (TraceFileResolver.TraceFileEntry entry : all) {
				if (!autoPresetName.equals(entry.presetName())) {
					continue;
				}
				seen++;
				if (seen > maxKeep && Files.deleteIfExists(entry.path())) {
					deleted++;
				}
			}
			if (deleted > 0) {
				TraceFileResolver.invalidateCache();
			}
			return deleted;
		} catch (Exception ignored) {
			return 0;
		}
	}

	public synchronized void shutdown() {
		TraceSession session = activeSession;
		activeSession = null;
		simulationLocked = false;
		if (session != null) {
			TraceSummary summary = session.finishAndFlush(3000);
			recordHistory(summary);
		}
	}

	private void recordHistory(TraceSummary summary) {
		history.put(summary.runId, summary);
		while (history.size() > MAX_HISTORY) {
			String oldest = history.keySet().iterator().next();
			history.remove(oldest);
		}
	}

	public synchronized TraceSummary getSummary(String runId) {
		TraceSession active = activeSession;
		if (active != null && active.getRunId().equals(runId)) {
			return active.snapshotSummary();
		}
		return history.get(runId);
	}

	public synchronized List<String> listRecentRunIds() {
		return new ArrayList<>(history.keySet());
	}

	/**
	 * Stream-reads JSONL trace events with optional filters and hard result cap.
	 */
	public FilteredTraceResult queryEvents(String runId, Integer entityId, Long tickFrom, Long tickTo,
			Set<String> types, int limit) throws IOException {
		if (runId == null || runId.isBlank()) {
			throw new IllegalArgumentException("runId must not be blank");
		}
		TraceSummary summary = getSummary(runId);
		Path baseDir = tracesDir.toAbsolutePath().normalize();
		Path file = summary != null
				? Path.of(summary.traceFile).toAbsolutePath().normalize()
				: baseDir.resolve(sanitizeRunId(runId) + ".jsonl").normalize();
		if (!file.startsWith(baseDir) || !Files.isRegularFile(file)) {
			return null;
		}
		int cap = Math.max(1, Math.min(limit <= 0 ? 500 : limit, 5000));
		List<TraceEvent> matched = new ArrayList<>();
		boolean moreAvailable = false;

		try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			String line;
			while ((line = reader.readLine()) != null) {
				if (line.isBlank()) continue;
				TraceEvent ev;
				try {
					ev = GSON.fromJson(line, TraceEvent.class);
				} catch (JsonSyntaxException malformed) {
					continue;
				}
				if (ev == null) continue;
				if (entityId != null) {
					boolean exact = ev.entityId != null && entityId.equals(ev.entityId);
					boolean inRange = ev.entityIdMin != null && ev.entityIdMax != null
							&& entityId >= ev.entityIdMin && entityId <= ev.entityIdMax;
					if (!exact && !inRange) continue;
				}
				if (tickFrom != null && ev.tick < tickFrom) continue;
				if (tickTo != null && ev.tick > tickTo) continue;
				if (types != null && !types.isEmpty() && !types.contains(ev.type)) continue;
				if (matched.size() >= cap) {
					moreAvailable = true;
					break;
				}
				matched.add(ev);
			}
		}
		return new FilteredTraceResult(runId, summary, matched, moreAvailable);
	}

	private static String sanitize(String raw) {
		String cleaned = raw.replaceAll("[^a-zA-Z0-9_-]", "_");
		return cleaned.length() > 32 ? cleaned.substring(0, 32) : cleaned;
	}

	private static String sanitizeRunId(String raw) {
		return raw.replaceAll("[^a-zA-Z0-9_-]", "_");
	}

	public record FilteredTraceResult(
			String runId,
			TraceSummary summary,
			List<TraceEvent> events,
			boolean truncated
	) {}

	public static final class BusyException extends IllegalStateException {
		public BusyException(String message) { super(message); }
	}
}
