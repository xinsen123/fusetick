package dev.fusetick.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fusetick.FuseTickMod;
import dev.fusetick.sim.BlockApplier;
import dev.fusetick.sim.BlockScanner;
import dev.fusetick.sim.DimensionHelper;
import dev.fusetick.sim.RegionSnapshotManager;
import dev.fusetick.sim.SalvoPresetStore;
import dev.fusetick.sim.SalvoSimulator;
import dev.fusetick.trace.TraceManager;
import dev.fusetick.trace.TraceMode;
import dev.fusetick.trace.TraceSession;
import dev.fusetick.trace.TraceSummary;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Loopback-only (127.0.0.1) HTTP JSON bridge secured by a per-session random Bearer token.
 * Zero external HTTP library dependencies: uses JDK HttpServer + Minecraft's Gson.
 */
public final class LocalHttpBridge {
	public static final int DEFAULT_PORT = 26380;
	private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
	private static final int MAX_BATCH_RUNS = 50;
	private static final int MAX_BATCH_COMMANDS = 200;
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

	private final MinecraftServer server;
	private final TraceManager traceManager;
	private final RegionSnapshotManager snapshotManager;
	private final SalvoSimulator salvoSimulator;
	private final SalvoPresetStore presetStore;
	private final List<Path> bridgeFileTargets;
	private final long pid;

	private HttpServer httpServer;
	private ExecutorService executor;
	private volatile String token;
	private int boundPort = -1;
	private volatile boolean running;

	public LocalHttpBridge(
			MinecraftServer server,
			TraceManager traceManager,
			RegionSnapshotManager snapshotManager,
			SalvoSimulator salvoSimulator,
			List<Path> bridgeFileTargets
	) {
		this(server, traceManager, snapshotManager, salvoSimulator, null, bridgeFileTargets);
	}

	public LocalHttpBridge(
			MinecraftServer server,
			TraceManager traceManager,
			RegionSnapshotManager snapshotManager,
			SalvoSimulator salvoSimulator,
			SalvoPresetStore presetStore,
			List<Path> bridgeFileTargets
	) {
		this.server = server;
		this.traceManager = traceManager;
		this.snapshotManager = snapshotManager;
		this.salvoSimulator = salvoSimulator;
		this.presetStore = presetStore;
		this.bridgeFileTargets = List.copyOf(bridgeFileTargets);
		this.pid = ProcessHandle.current().pid();
	}

	public synchronized void start(int preferredPort) throws IOException {
		if (running) return;
		this.token = generateToken();
		InetAddress loopback = InetAddress.getLoopbackAddress();
		try {
			this.httpServer = HttpServer.create(new InetSocketAddress(loopback, preferredPort), 32);
		} catch (IOException bindFailed) {
			this.httpServer = HttpServer.create(new InetSocketAddress(loopback, 0), 32);
		}
		this.boundPort = this.httpServer.getAddress().getPort();
		this.executor = Executors.newFixedThreadPool(4, r -> {
			Thread t = new Thread(r, "fusetick-http");
			t.setDaemon(true);
			return t;
		});
		this.httpServer.setExecutor(this.executor);

		httpServer.createContext("/health", ex -> handle(ex, "GET", this::handleHealth));
		httpServer.createContext("/command", ex -> handle(ex, "POST", this::handleCommand));
		httpServer.createContext("/commands/batch", ex -> handle(ex, "POST", this::handleCommandsBatch));
		httpServer.createContext("/blocks/scan", ex -> handle(ex, "POST", this::handleBlocksScan));
		httpServer.createContext("/blocks/query", ex -> handle(ex, "POST", this::handleBlocksScan));
		httpServer.createContext("/blocks/apply", ex -> handle(ex, "POST", this::handleBlocksApply));
		httpServer.createContext("/snapshot/save", ex -> handle(ex, "POST", this::handleSnapshotSave));
		httpServer.createContext("/snapshot/restore", ex -> handle(ex, "POST", this::handleSnapshotRestore));
		httpServer.createContext("/snapshot/diff", ex -> handle(ex, "POST", this::handleSnapshotDiff));
		httpServer.createContext("/snapshot/delete", ex -> handle(ex, "POST", this::handleSnapshotDelete));
		httpServer.createContext("/trace/start", ex -> handle(ex, "POST", this::handleTraceStart));
		httpServer.createContext("/trace/stop", ex -> handle(ex, "POST", this::handleTraceStop));
		httpServer.createContext("/trace/", ex -> handle(ex, "GET", this::handleTraceGet));
		httpServer.createContext("/simulate/salvo", ex -> handle(ex, "POST", this::handleSimulateSalvo));
		httpServer.createContext("/simulate/batch", ex -> handle(ex, "POST", this::handleSimulateBatch));
		httpServer.createContext("/salvos/save", ex -> handle(ex, "POST", this::handleSalvoSave));
		httpServer.createContext("/salvos/run", ex -> handle(ex, "POST", this::handleSalvoRun));
		httpServer.createContext("/salvos", ex -> handle(ex, "GET", this::handleSalvoList));

		this.httpServer.start();
		this.running = true;
		writeBridgeFiles();
		FuseTickMod.LOGGER.info("FuseTick HTTP bridge listening on http://127.0.0.1:{}", this.boundPort);
	}

	public synchronized void stop() {
		if (!running) return;
		running = false;
		if (httpServer != null) {
			httpServer.stop(0);
			httpServer = null;
		}
		if (executor != null) {
			executor.shutdownNow();
			try {
				executor.awaitTermination(2, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			executor = null;
		}
		cleanupBridgeFilesIfOwned();
		FuseTickMod.LOGGER.info("FuseTick HTTP bridge stopped (port {}).", this.boundPort);
	}

	public boolean isRunning() { return running; }
	public int getPort() { return boundPort; }
	public String getToken() { return token; }

	@FunctionalInterface
	private interface RouteHandler {
		Object handle(HttpExchange exchange) throws Exception;
	}

	private void handle(HttpExchange ex, String expectedMethod, RouteHandler handler) {
		try {
			if (!expectedMethod.equalsIgnoreCase(ex.getRequestMethod())) {
				sendJson(ex, 405, Map.of("error", "Method not allowed; expected " + expectedMethod));
				return;
			}
			if (!isAuthorized(ex)) {
				sendJson(ex, 401, Map.of("error", "Unauthorized"));
				return;
			}
			Object result = handler.handle(ex);
			sendJson(ex, 200, result);
		} catch (TraceManager.BusyException busy) {
			sendJson(ex, 409, Map.of("error", busy.getMessage()));
		} catch (IllegalStateException conflict) {
			sendJson(ex, 409, Map.of("error", conflict.getMessage()));
		} catch (IllegalArgumentException | JsonParseException badReq) {
			sendJson(ex, 400, Map.of("error", badReq.getMessage()));
		} catch (TimeoutException timeout) {
			sendJson(ex, 504, Map.of("error", timeout.getMessage()));
		} catch (Exception e) {
			FuseTickMod.LOGGER.error("FuseTick HTTP error on {}: {}", ex.getRequestURI(), e.toString());
			sendJson(ex, 500, Map.of("error", e.getClass().getSimpleName() + ": " + e.getMessage()));
		} finally {
			ex.close();
		}
	}

	private Object handleHealth(HttpExchange ex) throws Exception {
		if (server == null) {
			return Map.of("status", "ok", "pid", pid, "port", boundPort, "mcVersion", "26.3", "mode", "standalone");
		}
		return runOnServerThread(() -> {
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("status", "ok");
			out.put("pid", pid);
			out.put("port", boundPort);
			out.put("mcVersion", server.getServerVersion());
			out.put("gameTime", server.overworld().getGameTime());
			out.put("tickFrozen", server.tickRateManager().isFrozen());
			out.put("tickRate", server.tickRateManager().tickrate());
			TraceSession active = traceManager.getActive();
			out.put("activeTrace", active != null ? active.getRunId() : null);
			out.put("recentRuns", traceManager.listRecentRunIds());
			out.put("snapshots", snapshotManager.list());
			return out;
		}, 10);
	}

	private Object handleCommand(HttpExchange ex) throws Exception {
		CommandReq req = readJson(ex, CommandReq.class);
		if (req == null || req.command == null || req.command.isBlank()) {
			throw new IllegalArgumentException("Missing 'command'");
		}
		return runOnServerThread(() -> executeCapturedCommand(server, req.command), 15);
	}

	private Object handleCommandsBatch(HttpExchange ex) throws Exception {
		CommandBatchReq req = readJson(ex, CommandBatchReq.class);
		if (req == null || req.commands == null || req.commands.isEmpty()) {
			throw new IllegalArgumentException("'commands' must be a non-empty array");
		}
		if (req.commands.size() > MAX_BATCH_COMMANDS) {
			throw new IllegalArgumentException("Command batch size " + req.commands.size() + " exceeds limit " + MAX_BATCH_COMMANDS);
		}
		for (int i = 0; i < req.commands.size(); i++) {
			String c = req.commands.get(i);
			if (c == null || c.isBlank()) {
				throw new IllegalArgumentException("Command at index " + i + " must not be blank");
			}
		}
		return runOnServerThread(() -> {
			List<Map<String, Object>> results = new ArrayList<>(req.commands.size());
			for (String rawCmd : req.commands) {
				results.add(executeCapturedCommand(server, rawCmd));
			}
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("count", results.size());
			out.put("results", results);
			return out;
		}, 30);
	}

	private static Map<String, Object> executeCapturedCommand(MinecraftServer server, String rawCmd) {
		String cmd = rawCmd.startsWith("/") ? rawCmd.substring(1) : rawCmd;
		List<String> feedback = new ArrayList<>();
		CommandSource capture = new CommandSource() {
			@Override public void sendSystemMessage(Component component) { feedback.add(component.getString()); }
			@Override public boolean acceptsSuccess() { return true; }
			@Override public boolean acceptsFailure() { return true; }
			@Override public boolean shouldInformAdmins() { return false; }
		};
		CommandSourceStack source = server.createCommandSourceStack().withSource(capture);
		server.getCommands().performPrefixedCommand(source, cmd);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("command", cmd);
		out.put("output", feedback);
		return out;
	}

	private Object handleBlocksScan(HttpExchange ex) throws Exception {
		ScanReq req = readJson(ex, ScanReq.class);
		if (req == null || req.min == null || req.max == null || req.min.length != 3 || req.max.length != 3) {
			throw new IllegalArgumentException("min and max must be [x, y, z] integer arrays");
		}
		return runOnServerThread(() -> {
			ServerLevel level = DimensionHelper.resolveLevel(server, req.dimension);
			return BlockScanner.scan(level, req.min, req.max, Boolean.TRUE.equals(req.includeAir));
		}, 15);
	}

	private Object handleBlocksApply(HttpExchange ex) throws Exception {
		BlockApplier.ApplyRequest req = readJson(ex, BlockApplier.ApplyRequest.class);
		BlockApplier.validate(req);
		return runOnServerThread(() -> {
			ServerLevel level = DimensionHelper.resolveLevel(server, req.dimension);
			return BlockApplier.apply(level, req);
		}, 30);
	}

	private Object handleSnapshotSave(HttpExchange ex) throws Exception {
		SnapshotSaveReq req = readJson(ex, SnapshotSaveReq.class);
		if (req == null || req.name == null || req.min == null || req.max == null || req.min.length != 3 || req.max.length != 3) {
			throw new IllegalArgumentException("name, min[3], and max[3] are required");
		}
		return runOnServerThread(() -> {
			ServerLevel level = DimensionHelper.resolveLevel(server, req.dimension);
			return snapshotManager.save(level, req.name, req.min, req.max);
		}, 15);
	}

	private Object handleSnapshotRestore(HttpExchange ex) throws Exception {
		SnapshotRestoreReq req = readJson(ex, SnapshotRestoreReq.class);
		if (req == null || req.name == null || req.name.isBlank()) {
			throw new IllegalArgumentException("Snapshot name is required");
		}
		boolean clearTnt = req.clearTnt == null || req.clearTnt;
		return runOnServerThread(() -> snapshotManager.restore(server, req.name, clearTnt), 15);
	}

	private Object handleSnapshotDiff(HttpExchange ex) throws Exception {
		SnapshotDiffReq req = readJson(ex, SnapshotDiffReq.class);
		if (req == null || req.name == null || req.name.isBlank()) {
			throw new IllegalArgumentException("Snapshot name is required");
		}
		int maxDiffs = req.maxDiffs != null ? req.maxDiffs : 64;
		return runOnServerThread(() -> snapshotManager.diff(server, req.name, maxDiffs), 15);
	}

	private Object handleSnapshotDelete(HttpExchange ex) throws Exception {
		SnapshotDeleteReq req = readJson(ex, SnapshotDeleteReq.class);
		if (req == null || (!Boolean.TRUE.equals(req.all) && (req.name == null || req.name.isBlank()))) {
			throw new IllegalArgumentException("Provide snapshot 'name' or 'all': true");
		}
		if (Boolean.TRUE.equals(req.all) || "all".equalsIgnoreCase(req.name != null ? req.name.trim() : "")) {
			int cleared = snapshotManager.clear();
			return Map.of("deletedAll", true, "deletedCount", cleared, "remaining", 0);
		}
		boolean removed = snapshotManager.delete(req.name);
		if (!removed) {
			throw new IllegalArgumentException("Snapshot not found: " + req.name);
		}
		return Map.of("deleted", req.name.trim(), "remaining", snapshotManager.list().size());
	}

	private Object handleTraceStart(HttpExchange ex) throws Exception {
		TraceStartReq req = readJson(ex, TraceStartReq.class);
		String name = req != null && req.name != null ? req.name : "manual";
		TraceMode mode = TraceMode.parseOrDefault(req != null ? req.mode : null);
		return runOnServerThread(() -> {
			try {
				long tick = server.overworld().getGameTime();
				TraceSession session = traceManager.startSession(name, mode, tick, false);
				return Map.of(
						"runId", session.getRunId(),
						"mode", session.getMode().name().toLowerCase(),
						"traceFile", session.getTraceFile().toAbsolutePath().toString(),
						"startTick", tick
				);
			} catch (IOException e) {
				throw new RuntimeException(e);
			}
		}, 10);
	}

	private Object handleTraceStop(HttpExchange ex) throws Exception {
		TraceStopReq req = readJson(ex, TraceStopReq.class);
		String detail = resolveDetailMode(req != null ? req.detail : null);
		TraceSummary summary = runOnServerThread(() -> traceManager.stopSession(server.overworld().getGameTime()), 10);
		if (summary == null) {
			throw new IllegalArgumentException("No active trace session");
		}
		return formatTraceResponse(summary, detail);
	}

	private Object handleTraceGet(HttpExchange ex) throws Exception {
		String path = ex.getRequestURI().getPath();
		String runId = path.length() > "/trace/".length() ? path.substring("/trace/".length()) : "";
		runId = URLDecoder.decode(runId, StandardCharsets.UTF_8);
		if (runId.isBlank()) {
			throw new IllegalArgumentException("runId is required");
		}
		Map<String, String> query = parseQuery(ex.getRequestURI().getRawQuery());
		Integer entityId = query.containsKey("entityId") ? Integer.parseInt(query.get("entityId")) : null;
		Long tickFrom = query.containsKey("tickFrom") ? Long.parseLong(query.get("tickFrom")) : null;
		Long tickTo = query.containsKey("tickTo") ? Long.parseLong(query.get("tickTo")) : null;
		int limit = query.containsKey("limit") ? Integer.parseInt(query.get("limit")) : 300;
		Set<String> types = null;
		if (query.containsKey("types") && !query.get("types").isBlank()) {
			types = new HashSet<>(Arrays.asList(query.get("types").split(",")));
		}
		TraceManager.FilteredTraceResult result = traceManager.queryEvents(runId, entityId, tickFrom, tickTo, types, limit);
		if (result == null) {
			throw new IllegalArgumentException("Trace not found: " + runId);
		}
		return result;
	}

	private Object handleSimulateSalvo(HttpExchange ex) throws Exception {
		SalvoSimulator.SalvoRequest req = readJson(ex, SalvoSimulator.SalvoRequest.class);
		String detail = resolveDetailMode(req != null ? req.detail : null);
		TraceSummary summary = salvoSimulator.runSalvo(server, req);
		return formatTraceResponse(summary, detail);
	}

	private Object handleSimulateBatch(HttpExchange ex) throws Exception {
		BatchSimulateReq req = readJson(ex, BatchSimulateReq.class);
		if (req == null || req.runs == null || req.runs.isEmpty()) {
			throw new IllegalArgumentException("'runs' must be a non-empty array");
		}
		if (req.runs.size() > MAX_BATCH_RUNS) {
			throw new IllegalArgumentException("Batch size " + req.runs.size() + " exceeds limit " + MAX_BATCH_RUNS);
		}
		boolean stopOnError = Boolean.TRUE.equals(req.stopOnError);
		String detail = resolveDetailMode(req.detail);
		List<Map<String, Object>> results = new ArrayList<>(req.runs.size());
		int succeeded = 0;
		int failed = 0;
		for (int i = 0; i < req.runs.size(); i++) {
			SalvoSimulator.SalvoRequest runReq = req.runs.get(i);
			String runName = runReq != null && runReq.name != null ? runReq.name : "run_" + i;
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("index", i);
			item.put("name", runName);
			try {
				TraceSummary summary = salvoSimulator.runSalvo(server, runReq);
				item.put("status", "ok");
				item.put("summary", formatTraceResponse(summary, detail));
				succeeded++;
				results.add(item);
			} catch (Exception e) {
				item.put("status", "error");
				item.put("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
				failed++;
				results.add(item);
				if (stopOnError) {
					break;
				}
			}
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("totalRuns", req.runs.size());
		out.put("succeeded", succeeded);
		out.put("failed", failed);
		out.put("results", results);
		return out;
	}

	private Object handleSalvoList(HttpExchange ex) throws Exception {
		if (presetStore == null) {
			return Map.of("presets", List.of());
		}
		return Map.of(
				"presetsDir", presetStore.getPresetsDir().toAbsolutePath().toString(),
				"presets", presetStore.list()
		);
	}

	private Object handleSalvoSave(HttpExchange ex) throws Exception {
		if (presetStore == null) {
			throw new IllegalStateException("SalvoPresetStore not initialized");
		}
		SalvoSaveReq req = readJson(ex, SalvoSaveReq.class);
		if (req == null || req.name == null || req.request == null) {
			throw new IllegalArgumentException("name and request are required");
		}
		Path file = presetStore.save(req.name, req.request);
		return Map.of(
				"name", req.name,
				"file", file.toAbsolutePath().toString(),
				"command", "/fusetick salvo run " + req.name
		);
	}

	private Object handleSalvoRun(HttpExchange ex) throws Exception {
		if (presetStore == null) {
			throw new IllegalStateException("SalvoPresetStore not initialized");
		}
		SalvoRunReq req = readJson(ex, SalvoRunReq.class);
		if (req == null || req.name == null || req.name.isBlank()) {
			throw new IllegalArgumentException("Preset name is required");
		}
		SalvoSimulator.SalvoRequest preset = presetStore.load(req.name);
		if (req.stepMode != null && !req.stepMode.isBlank()) {
			preset.stepMode = req.stepMode;
		}
		String rawDetail = req.detail != null && !req.detail.isBlank() ? req.detail : preset.detail;
		String detail = resolveDetailMode(rawDetail);
		TraceSummary summary = salvoSimulator.runSalvo(server, preset);
		return formatTraceResponse(summary, detail);
	}

	private static String resolveDetailMode(String raw) {
		if (raw == null || raw.isBlank()) {
			return "compact";
		}
		String normalized = raw.trim().toLowerCase();
		if ("compact".equals(normalized) || "full".equals(normalized)) {
			return normalized;
		}
		throw new IllegalArgumentException("detail must be 'compact' or 'full'");
	}

	private static Object formatTraceResponse(TraceSummary summary, String detail) {
		return "full".equals(detail) ? summary : summary.toCompactMap();
	}

	private <T> T runOnServerThread(Supplier<T> task, long timeoutSeconds) throws Exception {
		try {
			return server.submit(task).get(timeoutSeconds, TimeUnit.SECONDS);
		} catch (java.util.concurrent.ExecutionException ee) {
			Throwable cause = ee.getCause();
			if (cause instanceof Exception e) throw e;
			throw new RuntimeException(cause);
		}
	}

	private boolean isAuthorized(HttpExchange ex) {
		String header = ex.getRequestHeaders().getFirst("Authorization");
		if (header == null || !header.startsWith("Bearer ")) return false;
		byte[] supplied = header.substring("Bearer ".length()).trim().getBytes(StandardCharsets.UTF_8);
		byte[] expected = this.token.getBytes(StandardCharsets.UTF_8);
		return MessageDigest.isEqual(supplied, expected);
	}

	private static <T> T readJson(HttpExchange ex, Class<T> clazz) throws IOException {
		byte[] bytes = readLimitedBody(ex.getRequestBody());
		if (bytes.length == 0) return null;
		return GSON.fromJson(new String(bytes, StandardCharsets.UTF_8), clazz);
	}

	private static byte[] readLimitedBody(InputStream in) throws IOException {
		byte[] buf = in.readNBytes(MAX_BODY_BYTES + 1);
		if (buf.length > MAX_BODY_BYTES) {
			throw new IllegalArgumentException("Request body exceeds 2 MiB limit");
		}
		return buf;
	}

	private static void sendJson(HttpExchange ex, int status, Object payload) {
		try {
			byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
			ex.sendResponseHeaders(status, bytes.length);
			try (OutputStream out = ex.getResponseBody()) {
				out.write(bytes);
			}
		} catch (IOException ignored) {
		}
	}

	private static Map<String, String> parseQuery(String raw) {
		Map<String, String> map = new HashMap<>();
		if (raw == null || raw.isBlank()) return map;
		for (String pair : raw.split("&")) {
			int idx = pair.indexOf('=');
			if (idx > 0) {
				String k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
				String v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
				map.put(k, v);
			}
		}
		return map;
	}

	private static String generateToken() {
		byte[] bytes = new byte[32];
		new SecureRandom().nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private void writeBridgeFiles() throws IOException {
		Map<String, Object> info = new LinkedHashMap<>();
		info.put("host", "127.0.0.1");
		info.put("port", boundPort);
		info.put("token", token);
		info.put("pid", pid);
		info.put("mcVersion", server != null ? server.getServerVersion() : "26.3");
		info.put("startedAt", Instant.now().toString());
		String json = GSON.toJson(info);

		for (Path target : bridgeFileTargets) {
			Path parent = target.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			Path tmp = target.resolveSibling(target.getFileName() + ".tmp." + pid);
			try {
				Files.writeString(tmp, json, StandardCharsets.UTF_8);
				try {
					Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
				} catch (AtomicMoveNotSupportedException fallback) {
					Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
				}
			} catch (IOException ioe) {
				Files.deleteIfExists(tmp);
				throw ioe;
			}
		}
	}

	private void cleanupBridgeFilesIfOwned() {
		for (Path target : bridgeFileTargets) {
			try {
				if (!Files.isRegularFile(target)) continue;
				String content = Files.readString(target, StandardCharsets.UTF_8);
				BridgeFileRecord rec = GSON.fromJson(content, BridgeFileRecord.class);
				if (rec != null && rec.pid != null && rec.pid == this.pid
						&& (rec.port == null || rec.port == this.boundPort)) {
					Files.deleteIfExists(target);
				}
			} catch (Exception ignored) {
			}
		}
	}

	private static final class BridgeFileRecord { Long pid; Integer port; }
	private static final class CommandReq { String command; }
	private static final class CommandBatchReq { List<String> commands; }
	private static final class ScanReq { String dimension; int[] min; int[] max; Boolean includeAir; }
	private static final class SnapshotSaveReq { String name; String dimension; int[] min; int[] max; }
	private static final class SnapshotRestoreReq { String name; Boolean clearTnt; }
	private static final class SnapshotDiffReq { String name; Integer maxDiffs; }
	private static final class SnapshotDeleteReq { String name; Boolean all; }
	private static final class TraceStartReq { String name; String mode; }
	private static final class TraceStopReq { String detail; }
	private static final class BatchSimulateReq { List<SalvoSimulator.SalvoRequest> runs; Boolean stopOnError; String detail; }
	private static final class SalvoSaveReq { String name; SalvoSimulator.SalvoRequest request; }
	private static final class SalvoRunReq { String name; String stepMode; String detail; }
}
