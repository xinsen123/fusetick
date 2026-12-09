package dev.fusetick.sim;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Exports compact 3D block geometry + block state properties for cannon chamber inspection.
 */
public final class BlockScanner {
	public static final int MAX_VOLUME = 64 * 64 * 64;

	private BlockScanner() {}

	public static ScanResult scan(ServerLevel level, int[] minRaw, int[] maxRaw, boolean includeAir) {
		int minX = Math.min(minRaw[0], maxRaw[0]);
		int minY = Math.min(minRaw[1], maxRaw[1]);
		int minZ = Math.min(minRaw[2], maxRaw[2]);
		int maxX = Math.max(minRaw[0], maxRaw[0]);
		int maxY = Math.max(minRaw[1], maxRaw[1]);
		int maxZ = Math.max(minRaw[2], maxRaw[2]);

		long dx = (long) maxX - minX + 1;
		long dy = (long) maxY - minY + 1;
		long dz = (long) maxZ - minZ + 1;
		long volume = dx * dy * dz;
		if (volume > MAX_VOLUME) {
			throw new IllegalArgumentException("Scan volume " + volume + " exceeds limit " + MAX_VOLUME + " (64x64x64)");
		}

		List<BlockEntry> blocks = new ArrayList<>();
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		int airCount = 0;

		for (int y = minY; y <= maxY; y++) {
			for (int z = minZ; z <= maxZ; z++) {
				for (int x = minX; x <= maxX; x++) {
					cursor.set(x, y, z);
					BlockState state = level.getBlockState(cursor);
					if (state.isAir()) {
						airCount++;
						if (!includeAir) continue;
					}
					String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
					Map<String, String> props = extractProperties(state);
					blocks.add(new BlockEntry(x, y, z, id, props.isEmpty() ? null : props));
				}
			}
		}

		return new ScanResult(
				level.dimension().identifier().toString(),
				new int[]{minX, minY, minZ},
				new int[]{maxX, maxY, maxZ},
				(int) volume,
				airCount,
				blocks.size(),
				blocks
		);
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
	private static Map<String, String> extractProperties(BlockState state) {
		Map<String, String> map = new LinkedHashMap<>();
		for (Property prop : state.getProperties()) {
			Comparable val = state.getValue(prop);
			map.put(prop.getName(), prop.getName(val));
		}
		return map;
	}

	public record BlockEntry(int x, int y, int z, String block, Map<String, String> props) {}

	public record ScanResult(
			String dimension,
			int[] min,
			int[] max,
			int volume,
			int airCount,
			int returnedCount,
			List<BlockEntry> blocks
	) {}
}
