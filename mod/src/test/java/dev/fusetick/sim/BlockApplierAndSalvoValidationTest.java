package dev.fusetick.sim;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BlockApplierAndSalvoValidationTest {

	@Test
	void validatesFillBoxesAndBlocksCombinationsAndVolumeCap() {
		BlockApplier.ApplyRequest empty = new BlockApplier.ApplyRequest();
		assertThrows(IllegalArgumentException.class, () -> BlockApplier.validate(empty));

		// fillBoxes alone at exact MAX_FILL_VOLUME (65,536 = 16 * 16 * 256) succeeds
		BlockApplier.FillBoxSpec exactMax = new BlockApplier.FillBoxSpec();
		exactMax.min = new int[]{0, 0, 0};
		exactMax.max = new int[]{15, 255, 15};
		exactMax.block = "minecraft:air";
		BlockApplier.ApplyRequest fillOnly = new BlockApplier.ApplyRequest();
		fillOnly.fillBoxes = List.of(exactMax);
		assertDoesNotThrow(() -> BlockApplier.validate(fillOnly));

		// Exceeding MAX_FILL_VOLUME across multiple boxes is rejected
		BlockApplier.FillBoxSpec oneExtra = new BlockApplier.FillBoxSpec();
		oneExtra.min = new int[]{100, 64, 100};
		oneExtra.max = new int[]{100, 64, 100};
		oneExtra.block = "minecraft:stone";
		BlockApplier.ApplyRequest overLimit = new BlockApplier.ApplyRequest();
		overLimit.fillBoxes = List.of(exactMax, oneExtra);
		assertThrows(IllegalArgumentException.class, () -> BlockApplier.validate(overLimit));

		// Combined fillBoxes + blocks succeeds
		BlockApplier.BlockSpec block = new BlockApplier.BlockSpec();
		block.x = 0;
		block.y = 64;
		block.z = 0;
		block.block = "minecraft:obsidian";
		BlockApplier.ApplyRequest combined = new BlockApplier.ApplyRequest();
		combined.fillBoxes = List.of(oneExtra);
		combined.blocks = List.of(block);
		assertDoesNotThrow(() -> BlockApplier.validate(combined));
	}

	@Test
	void validatesSalvoStepModesAndNewDefaults() {
		SalvoSimulator.SalvoRequest req = new SalvoSimulator.SalvoRequest();
		assertTrue(req.trackOnlySalvoEntities, "trackOnlySalvoEntities must default to true");
		assertFalse(req.clearAllTnt, "clearAllTnt must default to false");

		SalvoSimulator.WaveSpec wave = new SalvoSimulator.WaveSpec();
		wave.pos = new double[]{0.5, 64.0, 0.5};
		req.waves = List.of(wave);

		for (String valid : List.of("step", "sprint", "realtime", "SPRINT")) {
			req.stepMode = valid;
			assertDoesNotThrow(() -> SalvoSimulator.validateRequest(req));
		}

		req.stepMode = "invalid_mode";
		assertThrows(IllegalArgumentException.class, () -> SalvoSimulator.validateRequest(req));
	}

	@Test
	void blockSpecAcceptsPosArrayAndRejectsMissingCoordinatesInsteadOfDefaultingToOrigin() {
		// Missing both x/y/z and pos (e.g. malformed JSON key) must throw instead of silently hitting (0,0,0)
		BlockApplier.BlockSpec missingCoords = new BlockApplier.BlockSpec();
		missingCoords.block = "minecraft:obsidian";
		BlockApplier.ApplyRequest badReq = new BlockApplier.ApplyRequest();
		badReq.blocks = List.of(missingCoords);
		assertThrows(IllegalArgumentException.class, () -> BlockApplier.validate(badReq));

		// Accepts pos:[x,y,z] shorthand cleanly
		BlockApplier.BlockSpec withPos = new BlockApplier.BlockSpec();
		withPos.pos = new int[]{-96, 160, 80};
		withPos.block = "minecraft:obsidian";
		BlockApplier.ApplyRequest okReq = new BlockApplier.ApplyRequest();
		okReq.blocks = List.of(withPos);
		assertDoesNotThrow(() -> BlockApplier.validate(okReq));
		assertArrayEquals(new int[]{-96, 160, 80}, withPos.resolveCoordinates(0));

		// Rejects conflicting pos and x/y/z
		BlockApplier.BlockSpec conflict = new BlockApplier.BlockSpec();
		conflict.pos = new int[]{1, 2, 3};
		conflict.x = 9;
		conflict.y = 2;
		conflict.z = 3;
		conflict.block = "minecraft:obsidian";
		BlockApplier.ApplyRequest conflictReq = new BlockApplier.ApplyRequest();
		conflictReq.blocks = List.of(conflict);
		assertThrows(IllegalArgumentException.class, () -> BlockApplier.validate(conflictReq));

		// WaveSpec missing coordinates must also fail fast instead of silently spawning TNT at (0,0,0)
		SalvoSimulator.WaveSpec missingWaveCoords = new SalvoSimulator.WaveSpec();
		missingWaveCoords.count = 4;
		SalvoSimulator.SalvoRequest badWaveReq = new SalvoSimulator.SalvoRequest();
		badWaveReq.waves = List.of(missingWaveCoords);
		assertThrows(IllegalArgumentException.class, () -> SalvoSimulator.validateRequest(badWaveReq));
	}
}
