package dev.fusetick.sim;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded in-memory region snapshot manager saving both BlockStates and BlockEntity NBT
 * (e.g. dispenser TNT inventory) for lossless cannon test restoration.
 */
public final class RegionSnapshotManager {
	public static final int MAX_SNAPSHOTS = 16;
	public static final int MAX_VOLUME = BlockScanner.MAX_VOLUME;

	private final Map<String, Snapshot> snapshots = new LinkedHashMap<>();

	public synchronized SnapshotInfo save(ServerLevel level, String name, int[] minRaw, int[] maxRaw) {
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("Snapshot name must not be blank");
		}
		if (!snapshots.containsKey(name) && snapshots.size() >= MAX_SNAPSHOTS) {
			throw new IllegalStateException("Snapshot limit reached (" + MAX_SNAPSHOTS + "); overwrite an existing name or clear snapshots");
		}
		int minX = Math.min(minRaw[0], maxRaw[0]);
		int minY = Math.min(minRaw[1], maxRaw[1]);
		int minZ = Math.min(minRaw[2], maxRaw[2]);
		int maxX = Math.max(minRaw[0], maxRaw[0]);
		int maxY = Math.max(minRaw[1], maxRaw[1]);
		int maxZ = Math.max(minRaw[2], maxRaw[2]);

		long volume = ((long) maxX - minX + 1) * ((long) maxY - minY + 1) * ((long) maxZ - minZ + 1);
		if (volume > MAX_VOLUME) {
			throw new IllegalArgumentException("Snapshot volume " + volume + " exceeds limit " + MAX_VOLUME);
		}

		List<SavedBlock> entries = new ArrayList<>((int) volume);
		int beCount = 0;
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (int y = minY; y <= maxY; y++) {
			for (int z = minZ; z <= maxZ; z++) {
				for (int x = minX; x <= maxX; x++) {
					cursor.set(x, y, z);
					BlockState state = level.getBlockState(cursor);
					BlockEntity be = level.getBlockEntity(cursor);
					CompoundTag tag = null;
					if (be != null) {
						tag = be.saveWithFullMetadata(level.registryAccess()).copy();
						beCount++;
					}
					entries.add(new SavedBlock(cursor.immutable(), state, tag));
				}
			}
		}

		String dimId = level.dimension().identifier().toString();
		Snapshot snap = new Snapshot(name, dimId, minX, minY, minZ, maxX, maxY, maxZ, entries, beCount);
		snapshots.put(name, snap);
		return snap.toInfo();
	}

	public synchronized RestoreResult restore(MinecraftServer server, String name, boolean clearTnt) {
		Snapshot snap = snapshots.get(name);
		if (snap == null) {
			throw new IllegalArgumentException("Snapshot not found: " + name);
		}
		ServerLevel level = DimensionHelper.resolveLevel(server, snap.dimension);

		int clearedTnt = 0;
		if (clearTnt) {
			AABB box = new AABB(
					snap.minX - 1.0, snap.minY - 1.0, snap.minZ - 1.0,
					snap.maxX + 2.0, snap.maxY + 2.0, snap.maxZ + 2.0
			);
			List<PrimedTnt> tnts = level.getEntitiesOfClass(PrimedTnt.class, box);
			for (PrimedTnt tnt : tnts) {
				tnt.discard();
				clearedTnt++;
			}
		}

		int restoredBe = 0;
		for (SavedBlock sb : snap.blocks) {
			level.removeBlockEntity(sb.pos);
			level.setBlock(sb.pos, sb.state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
			if (sb.blockEntityTag != null) {
				BlockEntity loaded = BlockEntity.loadStatic(sb.pos, sb.state, sb.blockEntityTag.copy(), level.registryAccess());
				if (loaded != null) {
					level.setBlockEntity(loaded);
					restoredBe++;
				}
			}
		}

		return new RestoreResult(snap.name, snap.dimension, snap.blocks.size(), restoredBe, clearedTnt);
	}

	public synchronized DiffResult diff(MinecraftServer server, String name, int maxDiffs) {
		Snapshot snap = snapshots.get(name);
		if (snap == null) {
			throw new IllegalArgumentException("Snapshot not found: " + name);
		}
		int limit = Math.min(maxDiffs <= 0 ? 64 : maxDiffs, 512);
		ServerLevel level = DimensionHelper.resolveLevel(server, snap.dimension);

		int changedCount = 0;
		boolean truncated = false;
		List<BlockDiff> diffs = new ArrayList<>();
		for (SavedBlock sb : snap.blocks) {
			BlockState actual = level.getBlockState(sb.pos);
			if (!actual.equals(sb.state)) {
				changedCount++;
				if (diffs.size() < limit) {
					diffs.add(new BlockDiff(
							sb.pos.getX(),
							sb.pos.getY(),
							sb.pos.getZ(),
							sb.state.toString(),
							actual.toString()
					));
				} else {
					truncated = true;
				}
			}
		}

		return new DiffResult(snap.name, snap.dimension, snap.blocks.size(), changedCount, truncated, diffs);
	}

	public synchronized List<SnapshotInfo> list() {
		List<SnapshotInfo> out = new ArrayList<>(snapshots.size());
		for (Snapshot s : snapshots.values()) {
			out.add(s.toInfo());
		}
		return out;
	}

	public synchronized boolean delete(String name) {
		if (name == null || name.isBlank()) {
			return false;
		}
		return snapshots.remove(name.trim()) != null;
	}

	public synchronized int clear() {
		int count = snapshots.size();
		snapshots.clear();
		return count;
	}

	private record SavedBlock(BlockPos pos, BlockState state, CompoundTag blockEntityTag) {}

	private record Snapshot(
			String name,
			String dimension,
			int minX, int minY, int minZ,
			int maxX, int maxY, int maxZ,
			List<SavedBlock> blocks,
			int blockEntityCount
	) {
		SnapshotInfo toInfo() {
			return new SnapshotInfo(name, dimension, new int[]{minX, minY, minZ}, new int[]{maxX, maxY, maxZ}, blocks.size(), blockEntityCount);
		}
	}

	public record SnapshotInfo(
			String name,
			String dimension,
			int[] min,
			int[] max,
			int blockCount,
			int blockEntityCount
	) {}

	public record RestoreResult(
			String name,
			String dimension,
			int blocksRestored,
			int blockEntitiesRestored,
			int tntCleared
	) {}

	public record BlockDiff(
			int x,
			int y,
			int z,
			String expected,
			String actual
	) {}

	public record DiffResult(
			String name,
			String dimension,
			int totalBlocks,
			int changedCount,
			boolean truncated,
			List<BlockDiff> diffs
	) {}
}
