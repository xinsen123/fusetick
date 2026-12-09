package dev.fusetick.sim;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SalvoPresetStoreTest {

	@Test
	void savesLoadsListsMultiWavePresetAndRejectsInvalidInput(@TempDir Path tempDir) throws Exception {
		SalvoPresetStore store = new SalvoPresetStore(tempDir);

		SalvoSimulator.WaveSpec w1 = new SalvoSimulator.WaveSpec();
		w1.delay = 0;
		w1.pos = new double[]{0.5, 257.0, -13.5};
		w1.count = 10;
		w1.fuse = 80;

		SalvoSimulator.WaveSpec w2 = new SalvoSimulator.WaveSpec();
		w2.delay = 40;
		w2.pos = new double[]{0.5, 259.0, -13.5};
		w2.count = 2;
		w2.fuse = 80;

		SalvoSimulator.SalvoRequest req = new SalvoSimulator.SalvoRequest();
		req.waves = List.of(w1, w2);
		req.steps = 140;

		Path saved = store.save("ladder_v1", req);
		assertTrue(saved.toFile().isFile());
		assertEquals(List.of("ladder_v1"), store.list());

		SalvoSimulator.SalvoRequest loaded = store.load("ladder_v1");
		List<SalvoSimulator.WaveSpec> normalized = SalvoSimulator.collectWaves(loaded);
		assertEquals(2, normalized.size());
		assertEquals(0, normalized.get(0).delay);
		assertEquals(10, normalized.get(0).count);
		assertEquals(40, normalized.get(1).delay);
		assertEquals(2, normalized.get(1).count);
		assertEquals(259.0, normalized.get(1).y, 1e-12);

		// Delete single preset and clear remaining presets
		store.save("ladder_v2", req);
		assertEquals(List.of("ladder_v1", "ladder_v2"), store.list());
		assertTrue(store.delete("ladder_v1"));
		assertFalse(store.delete("ladder_v1"));
		assertEquals(List.of("ladder_v2"), store.list());
		assertEquals(1, store.clear());
		assertTrue(store.list().isEmpty());

		// Path traversal name rejected
		assertThrows(IllegalArgumentException.class, () -> store.save("../escape", req));

		// Excessive total count rejected
		SalvoSimulator.WaveSpec huge = new SalvoSimulator.WaveSpec();
		huge.pos = new double[]{0, 64, 0};
		huge.count = 2500;
		SalvoSimulator.SalvoRequest badReq = new SalvoSimulator.SalvoRequest();
		badReq.waves = List.of(huge);
		assertThrows(IllegalArgumentException.class, () -> store.save("too_big", badReq));
	}
}
