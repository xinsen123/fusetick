package dev.fusetick.render;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Pure-Java resolver for locating trace JSONL files under {@code fusetick/traces/}.
 * Uses single-pass {@link Files#walkFileTree} (which obtains Windows {@code WIN32_FIND_DATA}
 * size + mtime during directory enumeration with zero per-file stat syscalls) plus a short
 * directory-mtime cache so thousands of trace files never stall tab-completion or polling.
 */
public final class TraceFileResolver {
	private static final Pattern RUN_ID_PATTERN = Pattern.compile("^\\d{8}-\\d{6}-\\d+-(.+)$");
	private static final long CACHE_TTL_NANOS = 1_000_000_000L; // 1.0s

	private static volatile CachedTraceListing cachedListing;

	private record CachedTraceListing(
			Path normalizedDir,
			long dirLastModifiedMillis,
			long cachedAtNanos,
			List<TraceFileEntry> entries
	) {}

	private TraceFileResolver() {}

	/**
	 * Invalidates the directory listing cache immediately (called when a new trace finishes flushing on Windows NTFS).
	 */
	public static void invalidateCache() {
		cachedListing = null;
	}

	public record TraceFileEntry(Path path, String runId, String presetName, long lastModifiedMillis, long sizeBytes) {}

	/**
	 * Lists all non-empty {@code .jsonl} files in {@code tracesDir}, sorted newest-first.
	 */
	public static List<TraceFileEntry> listTracesNewestFirst(Path tracesDir) throws IOException {
		if (tracesDir == null || !Files.isDirectory(tracesDir)) {
			return List.of();
		}
		Path normDir = tracesDir.toAbsolutePath().normalize();
		long dirMtime = Files.getLastModifiedTime(normDir).toMillis();
		long nowNanos = System.nanoTime();

		CachedTraceListing snap = cachedListing;
		if (snap != null
				&& snap.normalizedDir().equals(normDir)
				&& snap.dirLastModifiedMillis() == dirMtime
				&& (nowNanos - snap.cachedAtNanos()) < CACHE_TTL_NANOS) {
			return snap.entries();
		}

		List<TraceFileEntry> entries = new ArrayList<>();
		Files.walkFileTree(normDir, EnumSet.noneOf(FileVisitOption.class), 1, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
				if (!attrs.isRegularFile()) {
					return FileVisitResult.CONTINUE;
				}
				long size = attrs.size();
				if (size <= 0L) {
					return FileVisitResult.CONTINUE;
				}
				String name = file.getFileName().toString();
				if (!name.regionMatches(true, name.length() - 6, ".jsonl", 0, 6)) {
					return FileVisitResult.CONTINUE;
				}
				String runId = name.substring(0, name.length() - 6);
				String presetName = extractPresetName(runId);
				entries.add(new TraceFileEntry(file, runId, presetName, attrs.lastModifiedTime().toMillis(), size));
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFileFailed(Path file, IOException exc) {
				return FileVisitResult.CONTINUE;
			}
		});

		entries.sort(Comparator.comparingLong(TraceFileEntry::lastModifiedMillis).reversed()
				.thenComparing(TraceFileEntry::runId, Comparator.reverseOrder()));

		List<TraceFileEntry> immutable = List.copyOf(entries);
		cachedListing = new CachedTraceListing(normDir, dirMtime, nowNanos, immutable);
		return immutable;
	}

	public static Optional<TraceFileEntry> resolve(Path tracesDir, String query) throws IOException {
		List<TraceFileEntry> all = listTracesNewestFirst(tracesDir);
		if (all.isEmpty()) {
			return Optional.empty();
		}
		if (query == null || query.isBlank() || "latest".equalsIgnoreCase(query.trim())) {
			return Optional.of(all.getFirst());
		}

		String q = query.trim();
		if (q.toLowerCase(Locale.ROOT).endsWith(".jsonl")) {
			q = q.substring(0, q.length() - 6);
		}
		String qLower = q.toLowerCase(Locale.ROOT);

		for (TraceFileEntry e : all) {
			if (e.runId().equalsIgnoreCase(q)) {
				return Optional.of(e);
			}
		}
		for (TraceFileEntry e : all) {
			if (e.presetName() != null && e.presetName().equalsIgnoreCase(q)) {
				return Optional.of(e);
			}
		}
		for (TraceFileEntry e : all) {
			if (e.runId().toLowerCase(Locale.ROOT).startsWith(qLower)
					|| (e.presetName() != null && e.presetName().toLowerCase(Locale.ROOT).startsWith(qLower))) {
				return Optional.of(e);
			}
		}
		for (TraceFileEntry e : all) {
			if (e.runId().toLowerCase(Locale.ROOT).contains(qLower)) {
				return Optional.of(e);
			}
		}
		return Optional.empty();
	}

	public static String extractPresetName(String runId) {
		if (runId == null) return null;
		if (runId.startsWith("auto_")) {
			return "auto_shot";
		}
		Matcher m = RUN_ID_PATTERN.matcher(runId);
		return m.matches() ? m.group(1) : null;
	}

	public static List<String> listPresetNames(Path salvosDir) throws IOException {
		if (salvosDir == null || !Files.isDirectory(salvosDir)) {
			return List.of();
		}
		List<String> names = new ArrayList<>();
		try (Stream<Path> stream = Files.list(salvosDir)) {
			stream.filter(Files::isRegularFile)
					.map(p -> p.getFileName().toString())
					.filter(fn -> fn.toLowerCase(Locale.ROOT).endsWith(".json"))
					.map(fn -> fn.substring(0, fn.length() - 5))
					.sorted(Comparator.naturalOrder())
					.forEach(names::add);
		}
		return names;
	}

	public static List<String> collectLoadSuggestions(
			Path tracesDir,
			Path salvosDir,
			String prefix,
			int maxRuns
	) throws IOException {
		String pLower = prefix == null ? "" : prefix.trim().toLowerCase(Locale.ROOT);
		int cap = Math.max(1, maxRuns);
		LinkedHashSet<String> ordered = new LinkedHashSet<>();

		ordered.add("latest");

		for (String preset : listPresetNames(salvosDir)) {
			if (!preset.isBlank()) {
				ordered.add(preset);
			}
		}

		List<TraceFileEntry> traces = listTracesNewestFirst(tracesDir);
		int limit = Math.min(traces.size(), cap);
		for (int i = 0; i < limit; i++) {
			TraceFileEntry e = traces.get(i);
			if (e.presetName() != null && !e.presetName().isBlank()) {
				ordered.add(e.presetName());
			}
		}
		for (int i = 0; i < limit; i++) {
			ordered.add(traces.get(i).runId());
		}

		List<String> filtered = new ArrayList<>();
		for (String candidate : ordered) {
			if (pLower.isEmpty() || candidate.toLowerCase(Locale.ROOT).startsWith(pLower)) {
				filtered.add(candidate);
			}
		}
		return filtered;
	}
}
