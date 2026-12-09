package dev.fusetick.trace;

public record TraceLimits(
		int maxTicks,
		int maxEvents,
		int maxEntities,
		int writerQueueCapacity
) {
	public static final TraceLimits DEFAULT = new TraceLimits(1200, 200_000, 10_000, 16_384);

	public TraceLimits {
		if (maxTicks <= 0) throw new IllegalArgumentException("maxTicks must be > 0");
		if (maxEvents <= 0) throw new IllegalArgumentException("maxEvents must be > 0");
		if (maxEntities <= 0) throw new IllegalArgumentException("maxEntities must be > 0");
		if (writerQueueCapacity <= 0) throw new IllegalArgumentException("writerQueueCapacity must be > 0");
	}
}
