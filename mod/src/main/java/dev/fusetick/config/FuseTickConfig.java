package dev.fusetick.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.fusetick.FuseTickMod;
import dev.fusetick.render.RenderMode;
import dev.fusetick.render.TrajectoryData.HudInfoMode;
import dev.fusetick.trace.AutoCaptureController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * File-backed persistent configuration for FuseTick ({@code <gameDir>/fusetick/config.json}).
 * Persists both client rendering toggles ({@code /ftrender}) and server auto-capture settings
 * ({@code /fusetick trace auto}) across world disconnects and game restarts.
 */
public final class FuseTickConfig {
	public static final int SCHEMA_VERSION = 1;
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	public static final RenderSettings DEFAULT_RENDER = new RenderSettings(
			RenderMode.TICK,
			HudInfoMode.BRIEF,
			false,
			true
	);

	public static final AutoCaptureSettings DEFAULT_AUTO_CAPTURE = new AutoCaptureSettings(
			false,
			AutoCaptureController.DEFAULT_MAX_KEEP,
			AutoCaptureController.DEFAULT_WAVE_GAP_GT,
			AutoCaptureController.DEFAULT_MAX_DURATION_GT,
			AutoCaptureController.DEFAULT_QUIET_PRE_GT
	);

	public record RenderSettings(RenderMode mode, HudInfoMode infoMode, boolean auto, boolean emLabels) {}

	public record AutoCaptureSettings(
			boolean enabled,
			int maxKeep,
			int waveGapGt,
			int maxDurationGt,
			int quietPreGt
	) {}

	private static final class RawConfig {
		int version = SCHEMA_VERSION;
		RawRender render = new RawRender();
		RawAutoCapture autoCapture = new RawAutoCapture();
	}

	private static final class RawRender {
		String mode = DEFAULT_RENDER.mode().cliName();
		String infoMode = DEFAULT_RENDER.infoMode().cliName();
		Boolean auto = DEFAULT_RENDER.auto();
		Boolean emLabels = DEFAULT_RENDER.emLabels();
	}

	private static final class RawAutoCapture {
		Boolean enabled = DEFAULT_AUTO_CAPTURE.enabled();
		Integer maxKeep = DEFAULT_AUTO_CAPTURE.maxKeep();
		Integer waveGapGt = DEFAULT_AUTO_CAPTURE.waveGapGt();
		Integer maxDurationGt = DEFAULT_AUTO_CAPTURE.maxDurationGt();
		Integer quietPreGt = DEFAULT_AUTO_CAPTURE.quietPreGt();
	}

	private final Path configFile;
	private RenderSettings renderSettings = DEFAULT_RENDER;
	private AutoCaptureSettings autoCaptureSettings = DEFAULT_AUTO_CAPTURE;

	public FuseTickConfig(Path configFile) {
		this.configFile = configFile;
		load();
	}

	public Path getConfigFile() {
		return configFile;
	}

	public synchronized RenderSettings getRenderSettings() {
		return renderSettings;
	}

	public synchronized AutoCaptureSettings getAutoCaptureSettings() {
		return autoCaptureSettings;
	}

	public synchronized void updateRenderSettings(RenderMode mode, HudInfoMode infoMode, boolean auto, boolean emLabels) {
		RenderSettings next = new RenderSettings(
				mode != null ? mode : DEFAULT_RENDER.mode(),
				infoMode != null ? infoMode : DEFAULT_RENDER.infoMode(),
				auto,
				emLabels
		);
		if (next.equals(this.renderSettings)) {
			return;
		}
		this.renderSettings = next;
		saveQuietly();
	}

	public synchronized void updateAutoCaptureSettings(
			boolean enabled,
			int maxKeep,
			int waveGapGt,
			int maxDurationGt,
			int quietPreGt
	) {
		AutoCaptureSettings next = new AutoCaptureSettings(
				enabled,
				clamp(maxKeep, 1, 100),
				clamp(waveGapGt, 1, 1200),
				clamp(maxDurationGt, 20, 12000),
				clamp(quietPreGt, 0, 1200)
		);
		if (next.equals(this.autoCaptureSettings)) {
			return;
		}
		this.autoCaptureSettings = next;
		saveQuietly();
	}

	public synchronized void load() {
		if (configFile == null || !Files.isRegularFile(configFile)) {
			this.renderSettings = DEFAULT_RENDER;
			this.autoCaptureSettings = DEFAULT_AUTO_CAPTURE;
			return;
		}
		try {
			String json = Files.readString(configFile, StandardCharsets.UTF_8);
			RawConfig raw = GSON.fromJson(json, RawConfig.class);
			if (raw == null) {
				this.renderSettings = DEFAULT_RENDER;
				this.autoCaptureSettings = DEFAULT_AUTO_CAPTURE;
				return;
			}
			RawRender rr = raw.render != null ? raw.render : new RawRender();
			RenderMode mode = parseRenderModeOrDefault(rr.mode);
			HudInfoMode infoMode = parseInfoModeOrDefault(rr.infoMode);
			boolean renderAuto = rr.auto != null ? rr.auto : DEFAULT_RENDER.auto();
			boolean emLabels = rr.emLabels != null ? rr.emLabels : DEFAULT_RENDER.emLabels();
			this.renderSettings = new RenderSettings(mode, infoMode, renderAuto, emLabels);

			RawAutoCapture ra = raw.autoCapture != null ? raw.autoCapture : new RawAutoCapture();
			this.autoCaptureSettings = new AutoCaptureSettings(
					ra.enabled != null ? ra.enabled : DEFAULT_AUTO_CAPTURE.enabled(),
					clamp(ra.maxKeep != null ? ra.maxKeep : DEFAULT_AUTO_CAPTURE.maxKeep(), 1, 100),
					clamp(ra.waveGapGt != null ? ra.waveGapGt : DEFAULT_AUTO_CAPTURE.waveGapGt(), 1, 1200),
					clamp(ra.maxDurationGt != null ? ra.maxDurationGt : DEFAULT_AUTO_CAPTURE.maxDurationGt(), 20, 12000),
					clamp(ra.quietPreGt != null ? ra.quietPreGt : DEFAULT_AUTO_CAPTURE.quietPreGt(), 0, 1200)
			);
		} catch (Exception e) {
			FuseTickMod.LOGGER.warn("Failed to load FuseTick config from {}, using defaults: {}", configFile, e.getMessage());
			this.renderSettings = DEFAULT_RENDER;
			this.autoCaptureSettings = DEFAULT_AUTO_CAPTURE;
		}
	}

	public synchronized void save() throws IOException {
		if (configFile == null) {
			return;
		}
		Path parent = configFile.toAbsolutePath().normalize().getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		RawConfig raw = new RawConfig();
		raw.version = SCHEMA_VERSION;
		raw.render.mode = renderSettings.mode().cliName();
		raw.render.infoMode = renderSettings.infoMode().cliName();
		raw.render.auto = renderSettings.auto();
		raw.render.emLabels = renderSettings.emLabels();

		raw.autoCapture.enabled = autoCaptureSettings.enabled();
		raw.autoCapture.maxKeep = autoCaptureSettings.maxKeep();
		raw.autoCapture.waveGapGt = autoCaptureSettings.waveGapGt();
		raw.autoCapture.maxDurationGt = autoCaptureSettings.maxDurationGt();
		raw.autoCapture.quietPreGt = autoCaptureSettings.quietPreGt();

		String json = GSON.toJson(raw) + "\n";
		Path tmp = configFile.resolveSibling(configFile.getFileName().toString() + ".tmp");
		Files.writeString(tmp, json, StandardCharsets.UTF_8);
		try {
			Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private void saveQuietly() {
		try {
			save();
		} catch (Exception e) {
			FuseTickMod.LOGGER.warn("Failed to save FuseTick config to {}: {}", configFile, e.getMessage());
		}
	}

	private static RenderMode parseRenderModeOrDefault(String raw) {
		if (raw == null || raw.isBlank()) {
			return DEFAULT_RENDER.mode();
		}
		try {
			return RenderMode.parseStrict(raw.trim().toLowerCase(Locale.ROOT));
		} catch (Exception ignored) {
			return DEFAULT_RENDER.mode();
		}
	}

	private static HudInfoMode parseInfoModeOrDefault(String raw) {
		if (raw == null || raw.isBlank()) {
			return DEFAULT_RENDER.infoMode();
		}
		try {
			return HudInfoMode.parseStrict(raw.trim().toLowerCase(Locale.ROOT));
		} catch (Exception ignored) {
			return DEFAULT_RENDER.infoMode();
		}
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}
}
