package dev.fusetick.tnt;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;

/**
 * Authoritative server-side TNT spawning &amp; direct entity manipulation utilities.
 * Shared by {@code /fusetick spawn} and the creative right-click TNT editor GUI.
 */
public final class TntManipulator {
	public static final int DEFAULT_FUSE = 80;
	public static final int MIN_COUNT = 1;
	public static final int MAX_COUNT = 1000;
	public static final int MAX_GUI_CLONE_COUNT = 128;
	public static final int MIN_FUSE = 0;
	public static final int MAX_FUSE = 6000;
	public static final double MAX_VELOCITY = 500.0;
	public static final double MAX_HORIZONTAL_COORD = 30_000_000.0;
	public static final double MIN_Y = -1024.0;
	public static final double MAX_Y = 4096.0;
	public static final double STACK_MATCH_EPS = 1e-4;

	private TntManipulator() {}

	public static void validateSpawnParams(int count, double x, double y, double z, double vx, double vy, double vz, int fuse) {
		if (count < MIN_COUNT || count > MAX_COUNT) {
			throw new IllegalArgumentException("count must be in [" + MIN_COUNT + ", " + MAX_COUNT + "]");
		}
		validateEntityParams(x, y, z, vx, vy, vz, fuse);
	}

	public static void validateEntityParams(double x, double y, double z, double vx, double vy, double vz, int fuse) {
		if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
			throw new IllegalArgumentException("Position coordinates must be finite numbers");
		}
		if (Math.abs(x) > MAX_HORIZONTAL_COORD || Math.abs(z) > MAX_HORIZONTAL_COORD) {
			throw new IllegalArgumentException("Horizontal coordinates x/z must be within [" + (-MAX_HORIZONTAL_COORD) + ", " + MAX_HORIZONTAL_COORD + "]");
		}
		if (y < MIN_Y || y > MAX_Y) {
			throw new IllegalArgumentException("Vertical coordinate y must be in [" + MIN_Y + ", " + MAX_Y + "]");
		}
		if (!Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
			throw new IllegalArgumentException("Velocity components must be finite numbers");
		}
		if (Math.abs(vx) > MAX_VELOCITY || Math.abs(vy) > MAX_VELOCITY || Math.abs(vz) > MAX_VELOCITY) {
			throw new IllegalArgumentException("Velocity components must be within [" + (-MAX_VELOCITY) + ", " + MAX_VELOCITY + "]");
		}
		if (fuse < MIN_FUSE || fuse > MAX_FUSE) {
			throw new IllegalArgumentException("fuse must be in [" + MIN_FUSE + ", " + MAX_FUSE + "]");
		}
	}

	/**
	 * Spawns {@code count} deterministic {@link PrimedTnt} entities with exact double-precision
	 * position, explicit velocity (eliminating vanilla random horizontal kick), and fuse.
	 */
	public static List<PrimedTnt> spawnTnts(
			ServerLevel level,
			int count,
			double x, double y, double z,
			double vx, double vy, double vz,
			int fuse
	) {
		validateSpawnParams(count, x, y, z, vx, vy, vz, fuse);
		List<PrimedTnt> spawned = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			PrimedTnt tnt = new PrimedTnt(EntityTypes.TNT, level);
			tnt.setPos(x, y, z);
			tnt.setOldPosAndRot();
			tnt.setDeltaMovement(vx, vy, vz);
			tnt.setFuse(fuse);
			tnt.needsSync = true;
			if (level.addFreshEntity(tnt)) {
				spawned.add(tnt);
			}
		}
		return spawned;
	}

	/**
	 * Finds all live {@link PrimedTnt} entities sharing virtually the exact same position
	 * as {@code anchor} (within {@link #STACK_MATCH_EPS} on each axis), always including {@code anchor}.
	 */
	public static List<PrimedTnt> findStackedTnts(ServerLevel level, PrimedTnt anchor) {
		AABB box = new AABB(
				anchor.getX() - STACK_MATCH_EPS, anchor.getY() - STACK_MATCH_EPS, anchor.getZ() - STACK_MATCH_EPS,
				anchor.getX() + STACK_MATCH_EPS, anchor.getY() + STACK_MATCH_EPS, anchor.getZ() + STACK_MATCH_EPS
		).inflate(0.01);
		List<PrimedTnt> nearby = level.getEntitiesOfClass(PrimedTnt.class, box, Entity::isAlive);
		List<PrimedTnt> matched = new ArrayList<>(Math.max(1, nearby.size()));
		for (PrimedTnt other : nearby) {
			if (other == anchor
					|| (Math.abs(other.getX() - anchor.getX()) <= STACK_MATCH_EPS
					&& Math.abs(other.getY() - anchor.getY()) <= STACK_MATCH_EPS
					&& Math.abs(other.getZ() - anchor.getZ()) <= STACK_MATCH_EPS)) {
				matched.add(other);
			}
		}
		if (!matched.contains(anchor)) {
			matched.add(anchor);
		}
		return matched;
	}

	/**
	 * Applies exact double-precision position, velocity, and fuse to one or more {@link PrimedTnt} entities.
	 */
	public static int applyEdit(
			List<PrimedTnt> targets,
			double x, double y, double z,
			double vx, double vy, double vz,
			int fuse
	) {
		validateEntityParams(x, y, z, vx, vy, vz, fuse);
		int updated = 0;
		for (PrimedTnt tnt : targets) {
			if (tnt != null && tnt.isAlive()) {
				tnt.setPos(x, y, z);
				tnt.setOldPosAndRot();
				tnt.setDeltaMovement(vx, vy, vz);
				tnt.setFuse(fuse);
				tnt.needsSync = true;
				updated++;
			}
		}
		return updated;
	}
}
