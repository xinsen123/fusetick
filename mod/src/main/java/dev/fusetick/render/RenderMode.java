package dev.fusetick.render;

import java.util.Locale;

/**
 * Trajectory visualization view mode.
 * <ul>
 *   <li>{@link #TICK}: per-GT pos[t] -&gt; pos[t+1] polylines with tick nodes, collision &amp; explosion markers.</li>
 *   <li>{@link #AXIS}: additionally draws Minecraft's Y-first then X/Z L-shaped axial collision path
 *       and the truncated requested vector on collision ticks.</li>
 * </ul>
 */
public enum RenderMode {
	TICK,
	AXIS;

	public String cliName() {
		return name().toLowerCase(Locale.ROOT);
	}

	public static RenderMode parseStrict(String raw) {
		if (raw == null || raw.isBlank()) {
			throw new IllegalArgumentException("Render mode must be 'tick' or 'axis'");
		}
		return switch (raw.trim().toLowerCase(Locale.ROOT)) {
			case "tick" -> TICK;
			case "axis" -> AXIS;
			default -> throw new IllegalArgumentException("Unknown render mode '" + raw + "' (expected 'tick' or 'axis')");
		};
	}

	public static RenderMode parseOrDefault(String raw, RenderMode fallback) {
		if (raw == null || raw.isBlank()) {
			return fallback;
		}
		return switch (raw.trim().toLowerCase(Locale.ROOT)) {
			case "tick" -> TICK;
			case "axis" -> AXIS;
			default -> fallback;
		};
	}
}
