package dev.fusetick.client;

import dev.fusetick.FuseTickMod;
import dev.fusetick.config.FuseTickConfig;
import dev.fusetick.render.RenderMode;
import dev.fusetick.ui.FuseTickChat;
import net.minecraft.ChatFormatting;
import dev.fusetick.render.TraceFileResolver;
import dev.fusetick.render.TrajectoryBuilder;
import dev.fusetick.render.TrajectoryData.Category;
import dev.fusetick.render.TrajectoryData.ColorPolicy;
import dev.fusetick.render.TrajectoryData.ExplosionLabel;
import dev.fusetick.render.TrajectoryData.HoverHit;
import dev.fusetick.render.TrajectoryData.HudInfoMode;
import dev.fusetick.render.TrajectoryData.LineSegment;
import dev.fusetick.render.TrajectoryData.MultiRenderScene;
import dev.fusetick.render.TrajectoryData.ParsedTrace;
import dev.fusetick.render.TrajectoryData.PointMarker;
import dev.fusetick.render.TrajectoryData.RenderScene;
import dev.fusetick.render.TrajectoryData.TraceLayerInput;
import dev.fusetick.render.TrajectoryData.TraceLayerSummary;
import dev.fusetick.render.TrajectoryData.Vec3d;
import dev.fusetick.render.TrajectoryHudFormatter;
import dev.fusetick.render.TrajectoryHudFormatter.HudCard;
import dev.fusetick.render.TrajectoryHudFormatter.HudRow;
import dev.fusetick.render.TrajectoryPicker;
import dev.fusetick.trace.TraceSession;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client-side 3D multi-trajectory renderer + crosshair ray-hover tactical HUD inspector
 * built on MC 26.3's {@link DrawableGizmoPrimitives} and {@link GuiGraphicsExtractor}.
 */
public final class TrajectoryRenderer {
	public static final int MAX_LOADED_TRACES = 16;
	private static final int AUTO_POLL_INTERVAL_TICKS = 20; // ~1 second at 20 TPS
	private static final ExecutorService AUTO_IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "fusetick-render-auto-io");
		t.setDaemon(true);
		return t;
	});

	private final Path tracesDir;
	private final Path salvosDir;
	private final FuseTickConfig configStore;
	private final AtomicBoolean autoPollInFlight = new AtomicBoolean(false);

	private RenderMode mode = RenderMode.TICK;
	private HudInfoMode infoMode = HudInfoMode.BRIEF;
	private volatile boolean emLabelsEnabled = true;
	private final Map<String, LoadedTraceEntry> loadedEntries = new LinkedHashMap<>();
	private MultiRenderScene currentMultiScene;
	private RenderScene legacyCompatScene;
	private DrawableGizmoPrimitives cachedPrimitives;

	// Dynamic hover state (rebuilt only when discrete GT hover target or infoMode changes)
	private HoverHit currentHover;
	private HoverHit lastGizmoHover;
	private HudInfoMode lastCardMode;
	private DrawableGizmoPrimitives hoverPrimitives;
	private HudCard cachedHudCard;
	private MultiRenderScene lastPickedScene;
	private Vec3d lastPickedEye;
	private Vec3d lastPickedDir;

	// Thread-safe immutable file stamp shared between client main thread and AUTO_IO_EXECUTOR
	private record FileStamp(Path path, long mtime, long size) {
		boolean matches(TraceFileResolver.TraceFileEntry entry) {
			return entry != null
					&& Objects.equals(this.path, entry.path())
					&& this.mtime == entry.lastModifiedMillis()
					&& this.size == entry.sizeBytes();
		}

		static FileStamp of(TraceFileResolver.TraceFileEntry entry) {
			return new FileStamp(entry.path(), entry.lastModifiedMillis(), entry.sizeBytes());
		}
	}

	private volatile boolean autoEnabled = false;
	private int pollTickCounter = 0;
	private volatile FileStamp pendingCandidate = null;
	private volatile FileStamp lastAutoLoaded = null;

	private record LoadedTraceEntry(
			String traceKey,
			ParsedTrace parsed,
			Path normalizedPath,
			int assignedMonochromeColor
	) {}

	public TrajectoryRenderer(Path tracesDir) {
		this(tracesDir, tracesDir != null && tracesDir.getParent() != null
				? tracesDir.getParent().resolve("salvos")
				: null);
	}

	public TrajectoryRenderer(Path tracesDir, Path salvosDir) {
		this(tracesDir, salvosDir, null);
	}

	public TrajectoryRenderer(Path tracesDir, Path salvosDir, FuseTickConfig configStore) {
		this.tracesDir = tracesDir;
		this.salvosDir = salvosDir;
		this.configStore = configStore;
		if (configStore != null) {
			FuseTickConfig.RenderSettings saved = configStore.getRenderSettings();
			this.mode = saved.mode();
			this.infoMode = saved.infoMode();
			this.autoEnabled = saved.auto();
			this.emLabelsEnabled = saved.emLabels();
		}
	}

	public Path getTracesDir() {
		return tracesDir;
	}

	public Path getSalvosDir() {
		return salvosDir;
	}

	public RenderMode getMode() {
		return mode;
	}

	public HudInfoMode getInfoMode() {
		return infoMode;
	}

	public HudInfoMode setInfoMode(HudInfoMode newInfoMode) {
		if (newInfoMode == null) {
			throw new IllegalArgumentException("HUD info mode must not be null");
		}
		this.infoMode = newInfoMode;
		persistRenderConfig();
		if (this.currentHover != null) {
			this.cachedHudCard = TrajectoryHudFormatter.buildCard(this.currentHover, this.infoMode);
			this.lastCardMode = this.infoMode;
		}
		return this.infoMode;
	}

	public HudInfoMode toggleInfoMode() {
		return setInfoMode(this.infoMode.next());
	}

	public boolean isAutoEnabled() {
		return autoEnabled;
	}

	public boolean isEmLabelsEnabled() {
		return emLabelsEnabled;
	}

	public void setEmLabelsEnabled(boolean enabled) {
		this.emLabelsEnabled = enabled;
		persistRenderConfig();
		if (this.currentMultiScene != null) {
			this.cachedPrimitives = buildGizmoPrimitives(this.currentMultiScene, this.emLabelsEnabled);
		}
	}

	public MultiRenderScene getCurrentMultiScene() {
		return currentMultiScene;
	}

	public RenderScene getCurrentScene() {
		return legacyCompatScene;
	}

	public HoverHit getCurrentHover() {
		return currentHover;
	}

	public List<String> getLoadedTraceKeys() {
		return List.copyOf(loadedEntries.keySet());
	}

	public int getLoadedCount() {
		return loadedEntries.size();
	}

	public TraceLayerSummary switchTrace(String query, RenderMode optionalMode) throws IOException {
		TraceFileResolver.TraceFileEntry entry = resolveOrThrow(query);
		if (optionalMode != null) {
			this.mode = optionalMode;
			persistRenderConfig();
		}
		ParsedTrace parsed = TrajectoryBuilder.parseFile(entry.path());
		Path norm = entry.path().toAbsolutePath().normalize();
		String key = TrajectoryBuilder.defaultTraceKey(parsed.runId());

		this.loadedEntries.clear();
		this.loadedEntries.put(key, new LoadedTraceEntry(key, parsed, norm, TrajectoryBuilder.MULTI_TRACE_PALETTE[0]));
		if (this.autoEnabled) {
			setAutoEnabled(false);
		}
		rebuildPrimitives();

		this.lastAutoLoaded = FileStamp.of(entry);
		this.pendingCandidate = null;
		return findLayerSummary(key);
	}

	public RenderScene load(String query, RenderMode optionalMode) throws IOException {
		switchTrace(query, optionalMode);
		return this.legacyCompatScene;
	}

	/**
	 * Appends a trace layer on top of currently loaded traces (or refreshes in-place if the exact file is already loaded).
	 * Automatically pauses {@code auto} single-trace polling when entering multi-trace overlay mode so background
	 * polling never silently wipes the user's multi-trace comparison.
	 */
	public TraceLayerSummary addTrace(String query) throws IOException {
		TraceFileResolver.TraceFileEntry entry = resolveOrThrow(query);
		ParsedTrace parsed = TrajectoryBuilder.parseFile(entry.path());
		Path norm = entry.path().toAbsolutePath().normalize();

		for (LoadedTraceEntry existing : loadedEntries.values()) {
			if (existing.normalizedPath().equals(norm)) {
				loadedEntries.put(existing.traceKey(), new LoadedTraceEntry(
						existing.traceKey(), parsed, norm, existing.assignedMonochromeColor()
				));
				rebuildPrimitives();
				this.lastAutoLoaded = FileStamp.of(entry);
				return findLayerSummary(existing.traceKey());
			}
		}

		if (loadedEntries.size() >= MAX_LOADED_TRACES) {
			String oldestKey = loadedEntries.keySet().iterator().next();
			loadedEntries.remove(oldestKey);
		}

		String uniqueKey = allocateUniqueKey(TrajectoryBuilder.defaultTraceKey(parsed.runId()));
		Set<Integer> usedColors = new HashSet<>();
		for (LoadedTraceEntry e : loadedEntries.values()) {
			usedColors.add(e.assignedMonochromeColor());
		}
		int assignedColor = TrajectoryBuilder.pickUnusedPaletteColor(usedColors);

		loadedEntries.put(uniqueKey, new LoadedTraceEntry(uniqueKey, parsed, norm, assignedColor));
		if (this.autoEnabled) {
			setAutoEnabled(false);
		}
		rebuildPrimitives();
		this.lastAutoLoaded = FileStamp.of(entry);
		return findLayerSummary(uniqueKey);
	}

	public String deleteTrace(String target) {
		if (target == null || target.isBlank()) {
			return null;
		}
		String q = target.trim();
		if ("all".equalsIgnoreCase(q)) {
			if (loadedEntries.isEmpty()) {
				return null;
			}
			clear();
			return "all";
		}

		String matchedKey = findLoadedKey(q);
		if (matchedKey == null) {
			return null;
		}
		loadedEntries.remove(matchedKey);
		rebuildPrimitives();
		return matchedKey;
	}

	public MultiRenderScene setMode(RenderMode newMode) {
		if (newMode == null) {
			throw new IllegalArgumentException("Render mode must not be null");
		}
		this.mode = newMode;
		persistRenderConfig();
		if (!this.loadedEntries.isEmpty()) {
			rebuildPrimitives();
		}
		return this.currentMultiScene;
	}

	public void clear() {
		this.loadedEntries.clear();
		this.currentMultiScene = null;
		this.legacyCompatScene = null;
		this.cachedPrimitives = null;
		clearHoverCache();
		this.lastPickedScene = null;
		this.lastPickedEye = null;
		this.lastPickedDir = null;
	}

	public void setAutoEnabled(boolean enabled) {
		this.autoEnabled = enabled;
		this.pollTickCounter = 0;
		this.pendingCandidate = null;
		persistRenderConfig();
	}

	private void persistRenderConfig() {
		if (configStore != null) {
			configStore.updateRenderSettings(this.mode, this.infoMode, this.autoEnabled, this.emLabelsEnabled);
		}
	}

	private TraceFileResolver.TraceFileEntry resolveOrThrow(String query) throws IOException {
		Optional<TraceFileResolver.TraceFileEntry> resolved = TraceFileResolver.resolve(tracesDir, query);
		if (resolved.isEmpty()) {
			throw new IOException("No trace JSONL file matched '" + (query == null ? "latest" : query)
					+ "' in " + tracesDir);
		}
		return resolved.get();
	}

	private String allocateUniqueKey(String baseKey) {
		if (!loadedEntries.containsKey(baseKey)) {
			return baseKey;
		}
		int suffix = 2;
		while (loadedEntries.containsKey(baseKey + "__" + suffix)) {
			suffix++;
		}
		return baseKey + "__" + suffix;
	}

	private String findLoadedKey(String query) {
		String qLower = query.toLowerCase(Locale.ROOT);
		for (String k : loadedEntries.keySet()) {
			if (k.equalsIgnoreCase(query)) {
				return k;
			}
		}
		for (LoadedTraceEntry e : loadedEntries.values()) {
			if (e.parsed().runId().equalsIgnoreCase(query)) {
				return e.traceKey();
			}
		}
		for (LoadedTraceEntry e : loadedEntries.values()) {
			if (e.traceKey().toLowerCase(Locale.ROOT).startsWith(qLower)
					|| e.parsed().runId().toLowerCase(Locale.ROOT).startsWith(qLower)) {
				return e.traceKey();
			}
		}
		return null;
	}

	private TraceLayerSummary findLayerSummary(String key) {
		if (currentMultiScene == null) {
			return null;
		}
		for (TraceLayerSummary s : currentMultiScene.layers()) {
			if (s.traceKey().equals(key)) {
				return s;
			}
		}
		return currentMultiScene.layers().isEmpty() ? null : currentMultiScene.layers().getLast();
	}

	private static DrawableGizmoPrimitives buildGizmoPrimitives(MultiRenderScene scene, boolean showEmLabels) {
		DrawableGizmoPrimitives primitives = new DrawableGizmoPrimitives();
		for (LineSegment seg : scene.lines()) {
			primitives.addLine(
					new Vec3(seg.start().x(), seg.start().y(), seg.start().z()),
					new Vec3(seg.end().x(), seg.end().y(), seg.end().z()),
					seg.argbColor(),
					seg.width()
			);
		}
		for (PointMarker pt : scene.points()) {
			primitives.addPoint(
					new Vec3(pt.pos().x(), pt.pos().y(), pt.pos().z()),
					pt.argbColor(),
					pt.size()
			);
		}
		if (showEmLabels && scene.explosionLabels() != null) {
			for (ExplosionLabel lbl : scene.explosionLabels()) {
				primitives.addText(
						new Vec3(lbl.pos().x(), lbl.pos().y(), lbl.pos().z()),
						lbl.text(),
						TextGizmo.Style.forColorAndCentered(lbl.argbColor()).withScale(0.55f)
				);
			}
		}
		return primitives;
	}

	private void rebuildPrimitives() {
		if (loadedEntries.isEmpty()) {
			clear();
			return;
		}

		List<TraceLayerInput> inputs = new ArrayList<>(loadedEntries.size());
		for (LoadedTraceEntry e : loadedEntries.values()) {
			inputs.add(new TraceLayerInput(e.traceKey(), e.parsed(), e.assignedMonochromeColor()));
		}

		MultiRenderScene scene = TrajectoryBuilder.buildMultiScene(inputs, mode);
		DrawableGizmoPrimitives primitives = buildGizmoPrimitives(scene, this.emLabelsEnabled);
		applyBuiltScene(scene, primitives);
	}

	private void applyBuiltScene(MultiRenderScene scene, DrawableGizmoPrimitives primitives) {
		this.currentMultiScene = scene;
		this.cachedPrimitives = primitives;
		clearHoverCache();
		this.lastPickedScene = null;
		this.lastPickedEye = null;
		this.lastPickedDir = null;

		LoadedTraceEntry lastEntry = null;
		for (LoadedTraceEntry e : loadedEntries.values()) {
			lastEntry = e;
		}
		TraceLayerSummary lastSummary = scene.layers().getLast();
		this.legacyCompatScene = new RenderScene(
				lastSummary.runId(),
				lastSummary.sourceFile(),
				mode,
				lastEntry != null ? lastEntry.parsed().eventCount() : 0,
				lastEntry != null ? lastEntry.parsed().tracks().size() : 0,
				lastSummary.warheadTrackCount(),
				lastSummary.propellantTrackCount(),
				lastSummary.collisionCount(),
				lastSummary.explosionCount(),
				scene.lines(),
				scene.points()
		);
	}

	private void refreshCrosshairHover(Minecraft client, float partialTick) {
		MultiRenderScene scene = this.currentMultiScene;
		if (scene == null || scene.pickGroups().isEmpty() || client == null || client.level == null) {
			clearHoverCache();
			return;
		}
		Entity cam = client.getCameraEntity();
		if (cam == null) {
			cam = client.player;
		}
		if (cam == null) {
			clearHoverCache();
			return;
		}

		Vec3 eye = cam.getEyePosition(partialTick);
		Vec3 view = cam.getViewVector(partialTick);
		Vec3d eyeD = new Vec3d(eye.x, eye.y, eye.z);
		Vec3d viewD = new Vec3d(view.x, view.y, view.z);

		// Both onBeforeGizmos and onExtractHud supply the exact same frame partialTick,
		// so picking executes at most ONCE per rendered frame!
		if (scene == this.lastPickedScene
				&& this.lastPickedEye != null
				&& this.lastPickedDir != null
				&& this.lastPickedEye.distanceTo(eyeD) < 1e-6
				&& this.lastPickedDir.distanceTo(viewD) < 1e-6) {
			if (this.currentHover != null && this.lastCardMode != this.infoMode) {
				this.cachedHudCard = TrajectoryHudFormatter.buildCard(this.currentHover, this.infoMode);
				this.lastCardMode = this.infoMode;
			}
			return;
		}
		this.lastPickedScene = scene;
		this.lastPickedEye = eyeD;
		this.lastPickedDir = viewD;

		// Occlude trajectories hidden behind opaque blocks (ClipContext.Block.VISUAL ignores transparent glass/air/water)
		double effectiveMaxDistance = TrajectoryPicker.DEFAULT_MAX_DISTANCE;
		Vec3 rayEnd = eye.add(view.scale(effectiveMaxDistance));
		BlockHitResult blockHit = client.level.clip(new ClipContext(
				eye,
				rayEnd,
				ClipContext.Block.VISUAL,
				ClipContext.Fluid.NONE,
				cam
		));
		if (blockHit != null && blockHit.getType() == HitResult.Type.BLOCK) {
			effectiveMaxDistance = Math.min(effectiveMaxDistance, eye.distanceTo(blockHit.getLocation()) + 0.05);
		}

		HoverHit hit = TrajectoryPicker.pick(scene, eyeD, viewD, effectiveMaxDistance);
		this.currentHover = hit;

		if (hit == null) {
			clearHoverCache();
			return;
		}

		if (!sameDiscreteHoverTarget(hit, this.lastGizmoHover) || this.lastCardMode != this.infoMode) {
			this.lastGizmoHover = hit;
			this.lastCardMode = this.infoMode;
			this.cachedHudCard = TrajectoryHudFormatter.buildCard(hit, this.infoMode);

			Vec3d node = hit.samplePos() != null ? hit.samplePos() : hit.worldHitPos();
			DrawableGizmoPrimitives hp = new DrawableGizmoPrimitives();
			Vec3 hpPos = new Vec3(node.x(), node.y(), node.z());
			int opaqueColor = hit.argbColor() | 0xFF000000;
			hp.addPoint(hpPos, opaqueColor, 10.0f);
			hp.addPoint(hpPos, 0xFFFFFFFF, 5.0f);
			double labelYOffset = hit.category() == Category.EXPLOSION_MARKER ? 0.72 : 0.35;
			hp.addText(
					hpPos.add(0.0, labelYOffset, 0.0),
					TrajectoryHudFormatter.format3dLabel(hit),
					TextGizmo.Style.forColorAndCentered(TrajectoryHudFormatter.ensureReadableOnDark(opaqueColor))
							.withScale(0.55f)
			);
			this.hoverPrimitives = hp;
		}
	}

	private void clearHoverCache() {
		this.currentHover = null;
		this.hoverPrimitives = null;
		this.lastGizmoHover = null;
		this.lastCardMode = null;
		this.cachedHudCard = null;
	}

	private static boolean sameDiscreteHoverTarget(HoverHit a, HoverHit b) {
		if (a == b) return true;
		if (a == null || b == null) return false;
		Vec3d pa = a.samplePos() != null ? a.samplePos() : a.worldHitPos();
		Vec3d pb = b.samplePos() != null ? b.samplePos() : b.worldHitPos();
		return a.argbColor() == b.argbColor()
				&& a.relHitTick() == b.relHitTick()
				&& a.category() == b.category()
				&& a.role() == b.role()
				&& a.count() == b.count()
				&& a.emWave() == b.emWave()
				&& a.emWaveTotal() == b.emWaveTotal()
				&& a.emOrderStart() == b.emOrderStart()
				&& a.emOrderEnd() == b.emOrderEnd()
				&& Objects.equals(a.traceKey(), b.traceKey())
				&& pa.distanceTo(pb) < 1e-4;
	}

	public void onBeforeGizmos(LevelRenderContext context) {
		DrawableGizmoPrimitives primitives = this.cachedPrimitives;
		if (primitives == null || primitives.isEmpty()) {
			return;
		}
		if (context.levelState() == null || context.levelState().cameraRenderState == null) {
			return;
		}

		Minecraft client = Minecraft.getInstance();
		float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		refreshCrosshairHover(client, partial);

		primitives.submit(context.submitNodeCollector(), context.levelState().cameraRenderState, false);
		DrawableGizmoPrimitives hp = this.hoverPrimitives;
		if (hp != null && !hp.isEmpty()) {
			hp.submit(context.submitNodeCollector(), context.levelState().cameraRenderState, true);
		}
	}

	public void onExtractHud(GuiGraphicsExtractor gui, DeltaTracker deltaTracker) {
		Minecraft client = Minecraft.getInstance();
		if (client == null || this.currentMultiScene == null) {
			return;
		}

		float partial = deltaTracker != null
				? deltaTracker.getGameTimeDeltaPartialTick(false)
				: client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		refreshCrosshairHover(client, partial);

		HudCard card = this.cachedHudCard;
		if (card == null) {
			return;
		}

		Font font = client.font;
		if (font == null) {
			return;
		}

		int titleW = font.width(card.title());
		int badgeW = font.width(card.roleBadge()) + 8;
		int headerContentW = titleW + 10 + badgeW;

		int maxLabelW = 0;
		int maxValueW = 0;
		List<HudRow> rows = card.rows();
		for (int i = 0; i < rows.size(); i++) {
			HudRow row = rows.get(i);
			int lw = font.width(row.label());
			int vw = font.width(row.value());
			if (lw > maxLabelW) maxLabelW = lw;
			if (vw > maxValueW) maxValueW = vw;
		}

		int bodyContentW = maxLabelW + 8 + maxValueW;
		int padLeft = 8;
		int padRight = 8;
		int headerH = 16;
		int rowStepY = 11;
		int bodyTopPad = 4;
		int bodyBottomPad = 5;

		int boxW = padLeft + Math.max(headerContentW, bodyContentW) + padRight;
		int boxH = headerH + bodyTopPad + (rows.size() * rowStepY) + bodyBottomPad;

		int screenW = gui.guiWidth();
		int screenH = gui.guiHeight();
		int cx = screenW / 2;
		int cy = screenH / 2;

		int boxX;
		int boxY;
		if (cx + 12 + boxW <= screenW - 6) {
			// Fits cleanly to the right of the crosshair
			boxX = cx + 12;
			boxY = Math.min(cy + 8, Math.max(6, screenH - boxH - 6));
		} else if (cx - 12 - boxW >= 6) {
			// Fits cleanly to the left of the crosshair without crossing center
			boxX = cx - 12 - boxW;
			boxY = Math.min(cy + 8, Math.max(6, screenH - boxH - 6));
		} else {
			// Narrow viewport / high GUI scale (e.g. detail mode at GUI Scale 4):
			// place strictly below (or above) the crosshair exclusion zone so (cx, cy) is NEVER covered!
			boxX = Math.max(4, Math.min(cx - boxW / 2, screenW - boxW - 4));
			if (cy + 14 + boxH <= screenH - 4) {
				boxY = cy + 14;
			} else if (cy - 14 - boxH >= 4) {
				boxY = cy - 14 - boxH;
			} else {
				boxY = Math.max(4, screenH - boxH - 4);
			}
		}

		int accent = card.accentArgb();
		// Soft drop shadow + dark obsidian translucent card
		gui.fill(boxX + 2, boxY + 2, boxX + boxW + 2, boxY + boxH + 2, 0x52000000);
		gui.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xE20D1117);
		// Subtle accent header glow
		gui.fillGradient(boxX, boxY, boxX + boxW, boxY + headerH, (accent & 0x00FFFFFF) | 0x26000000, 0x00000000);

		// 1px outer border + 3px left accent bar + header divider
		int borderColor = 0x3294A3B8;
		gui.fill(boxX, boxY, boxX + boxW, boxY + 1, borderColor);
		gui.fill(boxX, boxY + boxH - 1, boxX + boxW, boxY + boxH, borderColor);
		gui.fill(boxX + boxW - 1, boxY, boxX + boxW, boxY + boxH, borderColor);
		gui.fill(boxX, boxY, boxX + 3, boxY + boxH, accent);
		gui.fill(boxX + 6, boxY + headerH, boxX + boxW - 6, boxY + headerH + 1, 0x22FFFFFF);

		// Header: trace title on left, role/count pill on right
		gui.text(font, card.title(), boxX + padLeft, boxY + 4, card.titleArgb(), true);
		int pillX = boxX + boxW - padRight - badgeW;
		int pillY = boxY + 3;
		gui.fill(pillX, pillY, pillX + badgeW, pillY + 11, 0x24FFFFFF);
		gui.text(font, card.roleBadge(), pillX + 4, boxY + 4, 0xFFF0F6FC, true);

		// Two-column pixel-aligned telemetry rows
		int labelX = boxX + padLeft;
		int valueX = labelX + maxLabelW + 8;
		int rowY = boxY + headerH + bodyTopPad;
		for (int i = 0; i < rows.size(); i++) {
			HudRow row = rows.get(i);
			gui.text(font, row.label(), labelX, rowY, TrajectoryHudFormatter.COLOR_LABEL, true);
			gui.text(font, row.value(), valueX, rowY, row.valueColor(), true);
			rowY += rowStepY;
		}
	}

	public void onClientTick(Minecraft client) {
		if (!autoEnabled || client.level == null) {
			return;
		}
		pollTickCounter++;
		if (pollTickCounter < AUTO_POLL_INTERVAL_TICKS) {
			return;
		}
		pollTickCounter = 0;

		if (!autoPollInFlight.compareAndSet(false, true)) {
			return;
		}

		RenderMode modeSnapshot = this.mode;
		CompletableFuture.runAsync(() -> pollLatestTraceAsync(client, modeSnapshot), AUTO_IO_EXECUTOR)
				.whenComplete((ok, err) -> autoPollInFlight.set(false));
	}

	private void pollLatestTraceAsync(Minecraft client, RenderMode modeSnapshot) {
		try {
			if (!autoEnabled) {
				return;
			}
			Optional<TraceFileResolver.TraceFileEntry> newestOpt = TraceFileResolver.resolve(tracesDir, "latest");
			if (newestOpt.isEmpty()) {
				return;
			}
			TraceFileResolver.TraceFileEntry newest = newestOpt.get();

			TraceSession activeSession = FuseTickMod.getActiveTraceSession();
			if (activeSession != null && !activeSession.isClosed()) {
				Path activePath = activeSession.getTraceFile().toAbsolutePath().normalize();
				if (activePath.equals(newest.path().toAbsolutePath().normalize())) {
					return;
				}
			}

			FileStamp loadedSnap = this.lastAutoLoaded;
			if (loadedSnap != null && loadedSnap.matches(newest)) {
				this.pendingCandidate = null;
				return;
			}

			FileStamp pendingSnap = this.pendingCandidate;
			if (pendingSnap == null || !pendingSnap.matches(newest)) {
				this.pendingCandidate = FileStamp.of(newest);
				return;
			}

			this.pendingCandidate = null;
			ParsedTrace parsed = TrajectoryBuilder.parseFile(newest.path());
			Path norm = newest.path().toAbsolutePath().normalize();
			String key = TrajectoryBuilder.defaultTraceKey(parsed.runId());

			// Pre-build both MultiRenderScene and DrawableGizmoPrimitives off-thread so the client
			// render thread only swaps object references (0.00ms hitch even on huge traces!).
			MultiRenderScene builtScene = TrajectoryBuilder.buildMultiScene(
					List.of(new TraceLayerInput(key, parsed, TrajectoryBuilder.MULTI_TRACE_PALETTE[0])),
					modeSnapshot
			);
			boolean showEmSnap = this.emLabelsEnabled;
			DrawableGizmoPrimitives builtPrimitives = buildGizmoPrimitives(builtScene, showEmSnap);

			client.execute(() -> {
				if (!autoEnabled || this.loadedEntries.size() >= 2) {
					return;
				}
				this.loadedEntries.clear();
				this.loadedEntries.put(key, new LoadedTraceEntry(key, parsed, norm, TrajectoryBuilder.MULTI_TRACE_PALETTE[0]));
				if (this.mode == modeSnapshot && this.emLabelsEnabled == showEmSnap) {
					applyBuiltScene(builtScene, builtPrimitives);
				} else {
					rebuildPrimitives();
				}
				this.lastAutoLoaded = FileStamp.of(newest);
				TraceLayerSummary summary = findLayerSummary(key);
				if (client.player != null && summary != null) {
					client.player.sendSystemMessage(FuseTickChat.renderPrefix()
							.append(Component.literal("Auto-switched ").withStyle(ChatFormatting.GRAY))
							.append(FuseTickChat.coloredDotBadge(summary.traceKey(), summary.displayColor()))
							.append(Component.literal("  "))
							.append(FuseTickChat.kv("colors", String.valueOf(summary.distinctClusterColorCount()), ChatFormatting.AQUA))
							.append(FuseTickChat.sep())
							.append(FuseTickChat.kv("tracks", String.valueOf(summary.warheadTrackCount() + summary.propellantTrackCount()), ChatFormatting.WHITE))
							.append(FuseTickChat.sep())
							.append(FuseTickChat.kv("explosions", String.valueOf(summary.explosionCount()), ChatFormatting.GOLD)));
				}
			});
		} catch (Exception e) {
			FuseTickMod.LOGGER.debug("Auto-refresh trace check skipped: {}", e.getMessage());
		}
	}

	public static String formatColorHex(int argb) {
		return String.format(Locale.ROOT, "#%06X", argb & 0xFFFFFF);
	}
}
