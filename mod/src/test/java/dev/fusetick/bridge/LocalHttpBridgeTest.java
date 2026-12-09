package dev.fusetick.bridge;

import dev.fusetick.sim.RegionSnapshotManager;
import dev.fusetick.sim.SalvoSimulator;
import dev.fusetick.trace.TraceManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LocalHttpBridgeTest {

	@Test
	void enforcesAuthWritesBridgeFileAndReleasesPortOnStop(@TempDir Path tempDir) throws Exception {
		Path bridgeFile = tempDir.resolve("bridge.json");
		TraceManager tm = new TraceManager(tempDir.resolve("traces"));
		RegionSnapshotManager sm = new RegionSnapshotManager();
		SalvoSimulator sim = new SalvoSimulator(tm, sm);

		LocalHttpBridge bridge = new LocalHttpBridge(null, tm, sm, sim, List.of(bridgeFile));
		bridge.start(0);
		try {
			assertTrue(bridge.isRunning());
			assertTrue(Files.isRegularFile(bridgeFile));
			int port = bridge.getPort();
			assertTrue(port > 0);

			HttpClient client = HttpClient.newHttpClient();
			URI healthUri = URI.create("http://127.0.0.1:" + port + "/health");

			// Missing token -> 401
			HttpResponse<String> unauth = client.send(
					HttpRequest.newBuilder(healthUri).GET().build(),
					HttpResponse.BodyHandlers.ofString());
			assertEquals(401, unauth.statusCode());

			// Valid token -> 200
			HttpResponse<String> ok = client.send(
					HttpRequest.newBuilder(healthUri)
							.header("Authorization", "Bearer " + bridge.getToken())
							.GET().build(),
					HttpResponse.BodyHandlers.ofString());
			assertEquals(200, ok.statusCode());
			assertTrue(ok.body().contains("\"status\":\"ok\""));

			// Validation errors -> 400 on new endpoints
			assertEquals(400, postJson(client, port, bridge.getToken(), "/snapshot/diff", "{}").statusCode());
			assertEquals(400, postJson(client, port, bridge.getToken(), "/blocks/apply", "{\"blocks\":[]}").statusCode());
			assertEquals(400, postJson(client, port, bridge.getToken(), "/blocks/apply", "{\"fillBoxes\":[]}").statusCode());
			assertEquals(400, postJson(client, port, bridge.getToken(), "/blocks/apply",
					"{\"fillBoxes\":[{\"min\":[0,0,0],\"max\":[50,50,50],\"block\":\"minecraft:air\"}]}").statusCode());
			assertEquals(400, postJson(client, port, bridge.getToken(), "/blocks/apply",
					"{\"fillBoxes\":[{\"min\":[0,0,0],\"max\":[1,1,1]}]}").statusCode());
			assertEquals(400, postJson(client, port, bridge.getToken(), "/commands/batch", "{\"commands\":[]}").statusCode());
			assertEquals(400, postJson(client, port, bridge.getToken(), "/simulate/batch", "{\"runs\":[]}").statusCode());
			assertEquals(400, postJson(client, port, bridge.getToken(), "/simulate/salvo",
					"{\"stepMode\":\"turbo\",\"waves\":[{\"pos\":[0,64,0]}]}").statusCode());
			assertEquals(400, postJson(client, port, bridge.getToken(), "/trace/stop", "{\"detail\":\"invalid\"}").statusCode());
		} finally {
			bridge.stop();
		}

		assertFalse(bridge.isRunning());
		assertFalse(Files.exists(bridgeFile), "Owned bridge.json must be removed on stop");
	}

	private static HttpResponse<String> postJson(HttpClient client, int port, String token, String path, String body) throws Exception {
		return client.send(
				HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
						.header("Authorization", "Bearer " + token)
						.header("Content-Type", "application/json")
						.POST(HttpRequest.BodyPublishers.ofString(body))
						.build(),
				HttpResponse.BodyHandlers.ofString());
	}
}
