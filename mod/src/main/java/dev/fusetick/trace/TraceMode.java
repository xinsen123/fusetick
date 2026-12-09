package dev.fusetick.trace;

public enum TraceMode {
	CLUSTERED,
	FULL;

	public static TraceMode parseOrDefault(String raw) {
		if (raw == null || raw.isBlank()) return CLUSTERED;
		return switch (raw.trim().toLowerCase()) {
			case "full", "raw", "detail" -> FULL;
			default -> CLUSTERED;
		};
	}
}
