package dev.fusetick.trace;

import dev.fusetick.sim.RegionSnapshotManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact per-run summary built incrementally alongside JSONL logging.
 * Automatically groups identical TNT trajectories into clusters so high-charge
 * cannons (100+ TNT) stay readable for AI agents while preserving EM splits.
 */
public final class TraceSummary {
	public String runId;
	public String name;
	public String mode;
	public long baseTick;
	public long startTick;
	public long endTick;
	public long rawEvents;
	public long totalEvents;
	public int explosionCount;
	public boolean truncated;
	public String truncatedReason;
	public String ioError;
	public String traceFile;
	public final List<ExplosionGroup> explosionGroups = new ArrayList<>();
	public final List<ExplosionTickSummary> explosionTicks = new ArrayList<>();
	public final List<ExplosionRecord> explosions = new ArrayList<>();
	public final List<EntityCluster> clusters = new ArrayList<>();
	public final List<UnexplodedEntity> unexplodedEntities = new ArrayList<>();
	public final List<String> warnings = new ArrayList<>();
	public RegionSnapshotManager.DiffResult snapshotDiff;
	public final Map<Integer, EntitySummary> entities = new LinkedHashMap<>();

	/**
	 * Returns a compact response representation omitting the redundant full
	 * per-entity map and raw explosions list while retaining clusters, groups,
	 * unexploded entity warnings, and snapshot diff.
	 */
	public Map<String, Object> toCompactMap() {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("runId", runId);
		map.put("name", name);
		map.put("mode", mode);
		map.put("baseTick", baseTick);
		map.put("startTick", startTick);
		map.put("endTick", endTick);
		map.put("rawEvents", rawEvents);
		map.put("totalEvents", totalEvents);
		map.put("explosionCount", explosionCount);
		map.put("truncated", truncated);
		if (truncatedReason != null) {
			map.put("truncatedReason", truncatedReason);
		}
		if (ioError != null) {
			map.put("ioError", ioError);
		}
		map.put("traceFile", traceFile);
		map.put("explosionGroups", explosionGroups);
		map.put("explosionTicks", explosionTicks);
		map.put("clusters", clusters);
		map.put("unexplodedEntities", unexplodedEntities);
		map.put("warnings", warnings);
		if (snapshotDiff != null) {
			map.put("snapshotDiff", snapshotDiff);
		}
		return map;
	}

	public Map<String, Object> toCompact() {
		return toCompactMap();
	}

	/**
	 * Creates an isolated defensive copy for thread-safe live inspection while a trace is still recording.
	 */
	public TraceSummary deepCopy() {
		TraceSummary copy = new TraceSummary();
		copy.runId = this.runId;
		copy.name = this.name;
		copy.mode = this.mode;
		copy.baseTick = this.baseTick;
		copy.startTick = this.startTick;
		copy.endTick = this.endTick;
		copy.rawEvents = this.rawEvents;
		copy.totalEvents = this.totalEvents;
		copy.explosionCount = this.explosionCount;
		copy.truncated = this.truncated;
		copy.truncatedReason = this.truncatedReason;
		copy.ioError = this.ioError;
		copy.traceFile = this.traceFile;
		copy.snapshotDiff = this.snapshotDiff;
		copy.warnings.addAll(this.warnings);

		for (ExplosionGroup g : this.explosionGroups) {
			ExplosionGroup gc = new ExplosionGroup();
			gc.groupId = g.groupId;
			gc.tick = g.tick;
			gc.relTick = g.relTick;
			gc.emWave = g.emWave;
			gc.emOrderStart = g.emOrderStart;
			gc.emOrderEnd = g.emOrderEnd;
			gc.count = g.count;
			gc.firstExplosionId = g.firstExplosionId;
			gc.sampleSourceEntityId = g.sampleSourceEntityId;
			gc.sourceEntityIdMin = g.sourceEntityIdMin;
			gc.sourceEntityIdMax = g.sourceEntityIdMax;
			gc.pos = g.pos != null ? g.pos.clone() : null;
			gc.radius = g.radius;
			copy.explosionGroups.add(gc);
		}
		for (ExplosionTickSummary t : this.explosionTicks) {
			ExplosionTickSummary tc = new ExplosionTickSummary();
			tc.tick = t.tick;
			tc.relTick = t.relTick;
			tc.groupCount = t.groupCount;
			tc.totalCount = t.totalCount;
			tc.maxChainSpread = t.maxChainSpread;
			copy.explosionTicks.add(tc);
		}
		for (ExplosionRecord r : this.explosions) {
			ExplosionRecord rc = new ExplosionRecord();
			rc.explosionId = r.explosionId;
			rc.tick = r.tick;
			rc.relTick = r.relTick;
			rc.emOrder = r.emOrder;
			rc.emWave = r.emWave;
			rc.sourceEntityId = r.sourceEntityId;
			rc.pos = r.pos != null ? r.pos.clone() : null;
			rc.radius = r.radius;
			copy.explosions.add(rc);
		}
		for (UnexplodedEntity u : this.unexplodedEntities) {
			UnexplodedEntity uc = new UnexplodedEntity();
			uc.entityId = u.entityId;
			uc.lastTick = u.lastTick;
			uc.relLastTick = u.relLastTick;
			uc.finalFuse = u.finalFuse;
			uc.pos = u.pos != null ? u.pos.clone() : null;
			uc.vel = u.vel != null ? u.vel.clone() : null;
			uc.chunkPos = u.chunkPos != null ? u.chunkPos.clone() : null;
			copy.unexplodedEntities.add(uc);
		}
		for (EntityCluster c : this.clusters) {
			EntityCluster cc = new EntityCluster();
			cc.clusterId = c.clusterId;
			cc.count = c.count;
			cc.sampleEntityId = c.sampleEntityId;
			cc.entityIdMin = c.entityIdMin;
			cc.entityIdMax = c.entityIdMax;
			cc.firstTick = c.firstTick;
			cc.lastTick = c.lastTick;
			cc.relFirstTick = c.relFirstTick;
			cc.relLastTick = c.relLastTick;
			cc.initialFuse = c.initialFuse;
			cc.finalFuse = c.finalFuse;
			cc.startPos = c.startPos != null ? c.startPos.clone() : null;
			cc.startVel = c.startVel != null ? c.startVel.clone() : null;
			cc.endPos = c.endPos != null ? c.endPos.clone() : null;
			cc.endVel = c.endVel != null ? c.endVel.clone() : null;
			cc.maxSpeed = c.maxSpeed;
			cc.totalDistance = c.totalDistance;
			cc.tickSamples = c.tickSamples;
			cc.removeReason = c.removeReason;
			cc.collisionCount = c.collisionCount;
			cc.keyCollisions = copyCollisions(c.keyCollisions);
			cc.impulses = copyImpulses(c.impulses);
			copy.clusters.add(cc);
		}
		for (Map.Entry<Integer, EntitySummary> entry : this.entities.entrySet()) {
			EntitySummary es = entry.getValue();
			EntitySummary ec = new EntitySummary();
			ec.entityId = es.entityId;
			ec.uuid = es.uuid;
			ec.hasExplicitSpawn = es.hasExplicitSpawn;
			ec.firstTick = es.firstTick;
			ec.lastTick = es.lastTick;
			ec.relFirstTick = es.relFirstTick;
			ec.relLastTick = es.relLastTick;
			ec.initialFuse = es.initialFuse;
			ec.finalFuse = es.finalFuse;
			ec.startPos = es.startPos != null ? es.startPos.clone() : null;
			ec.startVel = es.startVel != null ? es.startVel.clone() : null;
			ec.endPos = es.endPos != null ? es.endPos.clone() : null;
			ec.endVel = es.endVel != null ? es.endVel.clone() : null;
			ec.maxSpeed = es.maxSpeed;
			ec.totalDistance = es.totalDistance;
			ec.tickSamples = es.tickSamples;
			ec.removeReason = es.removeReason;
			ec.collisionCount = es.collisionCount;
			ec.keyCollisions.addAll(copyCollisions(es.keyCollisions));
			ec.impulses.addAll(copyImpulses(es.impulses));
			copy.entities.put(entry.getKey(), ec);
		}
		return copy;
	}

	private static List<CollisionRecord> copyCollisions(List<CollisionRecord> src) {
		List<CollisionRecord> out = new ArrayList<>(src.size());
		for (CollisionRecord cr : src) {
			CollisionRecord cc = new CollisionRecord();
			cc.tick = cr.tick;
			cc.relTick = cr.relTick;
			cc.seq = cr.seq;
			cc.pos = cr.pos != null ? cr.pos.clone() : null;
			cc.requested = cr.requested != null ? cr.requested.clone() : null;
			cc.actual = cr.actual != null ? cr.actual.clone() : null;
			cc.hitX = cr.hitX;
			cc.hitY = cr.hitY;
			cc.hitZ = cr.hitZ;
			cc.onGround = cr.onGround;
			out.add(cc);
		}
		return out;
	}

	private static List<ImpulseRecord> copyImpulses(List<ImpulseRecord> src) {
		List<ImpulseRecord> out = new ArrayList<>(src.size());
		for (ImpulseRecord ir : src) {
			ImpulseRecord ic = new ImpulseRecord();
			ic.tick = ir.tick;
			ic.relTick = ir.relTick;
			ic.seq = ir.seq;
			ic.explosionId = ir.explosionId;
			ic.explosionGroupId = ir.explosionGroupId;
			ic.explosionCount = ir.explosionCount;
			ic.dv = ir.dv != null ? ir.dv.clone() : null;
			ic.singleDv = ir.singleDv != null ? ir.singleDv.clone() : null;
			ic.velAfter = ir.velAfter != null ? ir.velAfter.clone() : null;
			ic.dist = ir.dist;
			ic.exposure = ir.exposure;
			out.add(ic);
		}
		return out;
	}

	public static final class UnexplodedEntity {
		public int entityId;
		public long lastTick;
		public long relLastTick;
		public int finalFuse;
		public double[] pos;
		public double[] vel;
		public int[] chunkPos;
	}

	public static final class ExplosionRecord {
		public int explosionId;
		public long tick;
		public long relTick;
		public int emOrder;
		public int emWave;
		public Integer sourceEntityId;
		public double[] pos;
		public double radius;
	}

	public static final class ExplosionGroup {
		public int groupId;
		public long tick;
		public long relTick;
		public int emWave;
		public int emOrderStart;
		public int emOrderEnd;
		public int count;
		public int firstExplosionId;
		public Integer sampleSourceEntityId;
		public Integer sourceEntityIdMin;
		public Integer sourceEntityIdMax;
		public double[] pos;
		public double radius;
	}

	public static final class ExplosionTickSummary {
		public long tick;
		public long relTick;
		public int groupCount;
		public int totalCount;
		public double maxChainSpread;
	}

	public static final class CollisionRecord {
		public long tick;
		public long relTick;
		public long seq;
		public double[] pos;
		public double[] requested;
		public double[] actual;
		public boolean hitX;
		public boolean hitY;
		public boolean hitZ;
		public boolean onGround;
	}

	public static final class ImpulseRecord {
		public long tick;
		public long relTick;
		public long seq;
		public int explosionId;
		public Integer explosionGroupId;
		public int explosionCount = 1;
		public double[] dv;
		public double[] singleDv;
		public double[] velAfter;
		public Double dist;
		public Double exposure;
	}

	public static final class EntityCluster {
		public int clusterId;
		public int count;
		public int sampleEntityId;
		public int entityIdMin;
		public int entityIdMax;
		public long firstTick;
		public long lastTick;
		public long relFirstTick;
		public long relLastTick;
		public int initialFuse;
		public int finalFuse;
		public double[] startPos;
		public double[] startVel;
		public double[] endPos;
		public double[] endVel;
		public double maxSpeed;
		public double totalDistance;
		public int tickSamples;
		public String removeReason;
		public int collisionCount;
		public List<CollisionRecord> keyCollisions = new ArrayList<>();
		public List<ImpulseRecord> impulses = new ArrayList<>();
	}

	public static final class EntitySummary {
		public int entityId;
		public String uuid;
		public boolean hasExplicitSpawn;
		public long firstTick;
		public long lastTick;
		public long relFirstTick;
		public long relLastTick;
		public int initialFuse = -1;
		public int finalFuse = -1;
		public double[] startPos;
		public double[] startVel;
		public double[] endPos;
		public double[] endVel;
		public double maxSpeed;
		public double totalDistance;
		public int tickSamples;
		public String removeReason;
		public int collisionCount;
		public final List<CollisionRecord> keyCollisions = new ArrayList<>();
		public final List<ImpulseRecord> impulses = new ArrayList<>();

		public static final int MAX_KEY_COLLISIONS = 32;
		public static final int MAX_IMPULSES = 64;
	}
}
