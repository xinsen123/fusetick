package dev.fusetick.sim;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * File-backed store for named salvo presets (<gameDir>/fusetick/salvos/<name>.json)
 * so both in-game command blocks (/fusetick salvo run <name>) and AI agents can reuse them.
 */
public final class SalvoPresetStore {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private final Path presetsDir;

	public SalvoPresetStore(Path presetsDir) {
		this.presetsDir = presetsDir;
	}

	public Path getPresetsDir() {
		return presetsDir;
	}

	public synchronized Path save(String name, SalvoSimulator.SalvoRequest request) throws IOException {
		String safe = validateName(name);
		if (request == null) {
			throw new IllegalArgumentException("Salvo request must not be null");
		}
		request.name = safe;
		SalvoSimulator.validateRequest(request);
		Files.createDirectories(presetsDir);
		Path file = resolveSafe(safe);
		Files.writeString(file, GSON.toJson(request), StandardCharsets.UTF_8);
		return file;
	}

	public synchronized SalvoSimulator.SalvoRequest load(String name) throws IOException {
		String safe = validateName(name);
		Path file = resolveSafe(safe);
		if (!Files.isRegularFile(file)) {
			throw new IllegalArgumentException("Salvo preset not found: " + safe);
		}
		String json = Files.readString(file, StandardCharsets.UTF_8);
		SalvoSimulator.SalvoRequest req = GSON.fromJson(json, SalvoSimulator.SalvoRequest.class);
		if (req == null) {
			throw new IllegalArgumentException("Invalid preset JSON: " + safe);
		}
		req.name = safe;
		return req;
	}

	public synchronized List<String> list() throws IOException {
		if (!Files.isDirectory(presetsDir)) {
			return List.of();
		}
		List<String> names = new ArrayList<>();
		try (Stream<Path> stream = Files.list(presetsDir)) {
			stream.filter(Files::isRegularFile)
					.map(p -> p.getFileName().toString())
					.filter(fn -> fn.endsWith(".json"))
					.map(fn -> fn.substring(0, fn.length() - ".json".length()))
					.sorted(Comparator.naturalOrder())
					.forEach(names::add);
		}
		return names;
	}

	public synchronized boolean delete(String name) throws IOException {
		String safe = validateName(name);
		Path file = resolveSafe(safe);
		return Files.deleteIfExists(file);
	}

	public synchronized int clear() throws IOException {
		if (!Files.isDirectory(presetsDir)) {
			return 0;
		}
		int removed = 0;
		try (Stream<Path> stream = Files.list(presetsDir)) {
			List<Path> jsonFiles = stream
					.filter(Files::isRegularFile)
					.filter(p -> p.getFileName().toString().endsWith(".json"))
					.toList();
			for (Path p : jsonFiles) {
				if (Files.deleteIfExists(p)) {
					removed++;
				}
			}
		}
		return removed;
	}

	private Path resolveSafe(String safeName) {
		Path base = presetsDir.toAbsolutePath().normalize();
		Path resolved = base.resolve(safeName + ".json").normalize();
		if (!resolved.startsWith(base)) {
			throw new IllegalArgumentException("Invalid preset name: " + safeName);
		}
		return resolved;
	}

	private static String validateName(String raw) {
		if (raw == null || raw.isBlank()) {
			throw new IllegalArgumentException("Preset name must not be blank");
		}
		String trimmed = raw.trim();
		if (!trimmed.matches("[a-zA-Z0-9_-]{1,48}")) {
			throw new IllegalArgumentException("Preset name must match [a-zA-Z0-9_-]{1,48}");
		}
		return trimmed;
	}
}
