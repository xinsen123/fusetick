package dev.fusetick.sim;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * Batch silent block placement helper for cannon construction and TNT dispenser filling.
 * Accepts both {@code {x, y, z, block}} and {@code {pos:[x,y,z], block}} while strictly
 * rejecting missing coordinates (never silently defaulting to world origin 0,0,0).
 */
public final class BlockApplier {
	public static final int MAX_BLOCKS = 4096;
	public static final int MAX_FILL_VOLUME = 65_536;

	private BlockApplier() {}

	public static void validate(ApplyRequest req) {
		if (req == null) {
			throw new IllegalArgumentException("Apply request must not be null");
		}
		boolean hasFillBoxes = req.fillBoxes != null && !req.fillBoxes.isEmpty();
		boolean hasBlocks = req.blocks != null && !req.blocks.isEmpty();
		if (!hasFillBoxes && !hasBlocks) {
			throw new IllegalArgumentException("At least one of 'fillBoxes' or 'blocks' must be a non-empty array");
		}
		if (hasFillBoxes) {
			long totalVolume = 0L;
			for (int i = 0; i < req.fillBoxes.size(); i++) {
				FillBoxSpec box = req.fillBoxes.get(i);
				if (box == null || box.min == null || box.max == null || box.min.length != 3 || box.max.length != 3) {
					throw new IllegalArgumentException("fillBoxes[" + i + "].min and max must be [x, y, z] integer arrays");
				}
				if (box.block == null || box.block.isBlank()) {
					throw new IllegalArgumentException("fillBoxes[" + i + "] must specify 'block'");
				}
				long dx = Math.abs((long) box.max[0] - (long) box.min[0]) + 1L;
				long dy = Math.abs((long) box.max[1] - (long) box.min[1]) + 1L;
				long dz = Math.abs((long) box.max[2] - (long) box.min[2]) + 1L;
				if (dx > MAX_FILL_VOLUME || dy > MAX_FILL_VOLUME || dz > MAX_FILL_VOLUME) {
					throw new IllegalArgumentException("fillBoxes[" + i + "] exceeds max fill volume " + MAX_FILL_VOLUME);
				}
				long vol = dx * dy * dz;
				if (vol > MAX_FILL_VOLUME || totalVolume + vol > MAX_FILL_VOLUME) {
					throw new IllegalArgumentException("Total fillBoxes volume exceeds limit " + MAX_FILL_VOLUME);
				}
				totalVolume += vol;
			}
		}
		if (hasBlocks) {
			if (req.blocks.size() > MAX_BLOCKS) {
				throw new IllegalArgumentException("Block count " + req.blocks.size() + " exceeds limit " + MAX_BLOCKS);
			}
			for (int i = 0; i < req.blocks.size(); i++) {
				BlockSpec spec = req.blocks.get(i);
				if (spec == null || spec.block == null || spec.block.isBlank()) {
					throw new IllegalArgumentException("Block entry at index " + i + " must specify 'block'");
				}
				spec.resolveCoordinates(i);
			}
		}
	}

	public static ApplyResult apply(ServerLevel level, ApplyRequest req) {
		validate(req);
		HolderLookup<Block> blockLookup = level.holderLookup(Registries.BLOCK);

		List<ParsedFillBox> parsedBoxes = new ArrayList<>();
		if (req.fillBoxes != null) {
			for (int i = 0; i < req.fillBoxes.size(); i++) {
				FillBoxSpec box = req.fillBoxes.get(i);
				try {
					BlockState state = BlockStateParser.parseForBlock(blockLookup, box.block, false).blockState();
					parsedBoxes.add(new ParsedFillBox(
							Math.min(box.min[0], box.max[0]),
							Math.min(box.min[1], box.max[1]),
							Math.min(box.min[2], box.max[2]),
							Math.max(box.min[0], box.max[0]),
							Math.max(box.min[1], box.max[1]),
							Math.max(box.min[2], box.max[2]),
							state
					));
				} catch (CommandSyntaxException e) {
					throw new IllegalArgumentException(
							"Invalid fillBoxes[" + i + "] block state '" + box.block + "': " + e.getMessage(), e);
				}
			}
		}

		List<ParsedPlacement> parsed = new ArrayList<>();
		if (req.blocks != null) {
			for (int i = 0; i < req.blocks.size(); i++) {
				BlockSpec spec = req.blocks.get(i);
				int[] coords = spec.resolveCoordinates(i);
				try {
					BlockState state = BlockStateParser.parseForBlock(blockLookup, spec.block, false).blockState();
					parsed.add(new ParsedPlacement(
							new BlockPos(coords[0], coords[1], coords[2]),
							state,
							Boolean.TRUE.equals(spec.fillTnt)
					));
				} catch (CommandSyntaxException e) {
					throw new IllegalArgumentException("Invalid block state '" + spec.block + "' at index " + i + ": " + e.getMessage(), e);
				}
			}
		}

		int flags = Boolean.TRUE.equals(req.updateNeighbors)
				? Block.UPDATE_ALL
				: (Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);

		int appliedCount = 0;
		int filledContainers = 0;

		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (ParsedFillBox box : parsedBoxes) {
			for (int y = box.minY; y <= box.maxY; y++) {
				for (int z = box.minZ; z <= box.maxZ; z++) {
					for (int x = box.minX; x <= box.maxX; x++) {
						cursor.set(x, y, z);
						level.setBlock(cursor, box.state, flags);
						appliedCount++;
					}
				}
			}
		}

		for (ParsedPlacement p : parsed) {
			level.setBlock(p.pos, p.state, flags);
			appliedCount++;
			if (p.fillTnt) {
				BlockEntity be = level.getBlockEntity(p.pos);
				if (be instanceof Container container) {
					int size = container.getContainerSize();
					for (int slot = 0; slot < size; slot++) {
						container.setItem(slot, new ItemStack(Items.TNT, 64));
					}
					container.setChanged();
					filledContainers++;
				}
			}
		}

		return new ApplyResult(level.dimension().identifier().toString(), appliedCount, filledContainers);
	}

	private record ParsedFillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, BlockState state) {}

	private record ParsedPlacement(BlockPos pos, BlockState state, boolean fillTnt) {}

	public static final class FillBoxSpec {
		public int[] min;
		public int[] max;
		public String block;
	}

	public static final class BlockSpec {
		public Integer x;
		public Integer y;
		public Integer z;
		public int[] pos;
		public String block;
		public Boolean fillTnt;

		public int[] resolveCoordinates(int index) {
			boolean hasPos = pos != null;
			boolean hasAnyXyz = x != null || y != null || z != null;
			if (hasPos) {
				if (pos.length != 3) {
					throw new IllegalArgumentException(
							"blocks[" + index + "].pos must be an [x, y, z] integer array of length 3");
				}
				if (hasAnyXyz && (x == null || y == null || z == null
						|| x != pos[0] || y != pos[1] || z != pos[2])) {
					throw new IllegalArgumentException(
							"blocks[" + index + "] specifies conflicting 'pos' and 'x'/'y'/'z' coordinates");
				}
				return pos;
			}
			if (x == null || y == null || z == null) {
				throw new IllegalArgumentException(
						"blocks[" + index + "] must specify explicit coordinates via 'x','y','z' or 'pos':[x,y,z]");
			}
			return new int[]{x, y, z};
		}
	}

	public static final class ApplyRequest {
		public String dimension;
		public Boolean updateNeighbors;
		public List<FillBoxSpec> fillBoxes;
		public List<BlockSpec> blocks;
	}

	public record ApplyResult(String dimension, int appliedCount, int filledContainers) {}
}
