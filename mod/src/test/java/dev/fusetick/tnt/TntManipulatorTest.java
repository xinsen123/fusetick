package dev.fusetick.tnt;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TntManipulatorTest {

	@Test
	void validatesSpawnAndEntityParameterBounds() {
		assertDoesNotThrow(() -> TntManipulator.validateSpawnParams(1, 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, 80));
		assertDoesNotThrow(() -> TntManipulator.validateSpawnParams(1000, -100.25, 320.5, 999.75, -12.5, 25.0, 8.125, 0));
		assertDoesNotThrow(() -> TntManipulator.validateEntityParams(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 6000));
		assertDoesNotThrow(() -> TntManipulator.validateEntityParams(
				TntManipulator.MAX_HORIZONTAL_COORD, TntManipulator.MAX_Y, -TntManipulator.MAX_HORIZONTAL_COORD,
				TntManipulator.MAX_VELOCITY, -TntManipulator.MAX_VELOCITY, 150.0, 80));
		assertDoesNotThrow(() -> TntManipulator.validateEntityParams(
				0.0, TntManipulator.MIN_Y, 0.0, 0.0, 0.0, 0.0, 0));

		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateSpawnParams(0, 0, 64, 0, 0, 0, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateSpawnParams(1001, 0, 64, 0, 0, 0, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(Double.NaN, 64, 0, 0, 0, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(0, 64, 0, Double.POSITIVE_INFINITY, 0, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(TntManipulator.MAX_HORIZONTAL_COORD + 1.0, 64, 0, 0, 0, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(0, 64, -TntManipulator.MAX_HORIZONTAL_COORD - 1.0, 0, 0, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(0, TntManipulator.MIN_Y - 1.0, 0, 0, 0, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(0, TntManipulator.MAX_Y + 1.0, 0, 0, 0, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(0, 64, 0, TntManipulator.MAX_VELOCITY + 0.01, 0, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(0, 64, 0, 0, -TntManipulator.MAX_VELOCITY - 0.01, 0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(0, 64, 0, 0, 0, TntManipulator.MAX_VELOCITY + 1.0, 80));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(0, 64, 0, 0, 0, 0, -1));
		assertThrows(IllegalArgumentException.class,
				() -> TntManipulator.validateEntityParams(0, 64, 0, 0, 0, 0, 6001));
	}
}
