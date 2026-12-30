package dev.fusetick.trace;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import dev.fusetick.render.TraceFileResolver;
import java.io.BufferedWriter;
import java.util.ArrayList;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Single TNT physics blackbox recording session.
 * Supports FULL (every entity event) and CLUSTERED (identical-state per-tick folding
 * + same-tick same-origin explosion impulse folding, automatically splitting on any
 * divergence such as EM sub-tick push or block collision).
 */
public final class TraceSession {
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
	private static final String POISON_PILL = "\0__FUSETICK_STOP__";

	private final String runId;
	private final String name;
	private final TraceMode mode;
	private final Path traceFile;
	private final TraceLimits limits;
	private final long startTick;

	private final AtomicLong seqGen = new AtomicLong(0);
	private final AtomicInteger explosionIdGen = new AtomicInteger(0);
	private final Deque<Integer> activeExplosionStack = new ArrayDeque<>();
	private final Map<Integer, String> explosionPosKeys = new HashMap<>();

	private final TraceSummary summary = new TraceSummary();
	private final BlockingQueue<String> writeQueue;
	private final Thread writerThread;
	private final AtomicBoolean closed = new AtomicBoolean(false);
	private final AtomicReference<String> ioError = new AtomicReference<>(null);
	private Set<Integer> allowedEntityIds;
	private final Set<Integer> liveEntityIds = new HashSet<>();

	// Per-tick folding buffers (used only in CLUSTERED mode)
	private long bufferedTick = Long.MIN_VALUE;
	private final Map<String, FoldedGeneric> foldedEvents = new LinkedHashMap<>();
	private final Map<String, EntityTickImpulse> pendingImpulses = new LinkedHashMap<>();
	private final List<TraceSummary.ExplosionGroup> explosionGroupsOrdered = new ArrayList<>();
	private final Map<Integer, Integer> explosionIdToGroupId = new HashMap<>();

	// Per-tick EM explosion order tracking (run-length preserves interleaved A -> B -> A order)
	private long lastExplosionTick = Long.MIN_VALUE;
	private int tickExplosionSeq = 0;
	private int tickExplosionWave = 0;
	private String lastExplosionPosKey = null;
	private TraceSummary.ExplosionGroup lastExplosionGroup = null;

	private long lastTickSeen;

	public TraceSession(String runId, String name, Path traceFile, long startTick, TraceLimits limits) throws IOException {
		this(runId, name, TraceMode.CLUSTERED, traceFile, startTick, limits);
	}

	public TraceSession(String runId, String name, TraceMode mode, Path traceFile, long startTick, TraceLimits limits) throws IOException {
		this.runId = runId;
		this.name = name;
		this.mode = mode != null ? mode : TraceMode.CLUSTERED;
		this.traceFile = traceFile;
		this.startTick = startTick;
		this.lastTickSeen = startTick;
		this.limits = limits;

		this.summary.runId = runId;
		this.summary.name = name;
		this.summary.mode = this.mode.name().toLowerCase();
		this.summary.startTick = startTick;
		this.summary.endTick = startTick;
		this.summary.traceFile = traceFile.toAbsolutePath().toString();

		Path parent = traceFile.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		BufferedWriter writer = Files.newBufferedWriter(traceFile, StandardCharsets.UTF_8);
		this.writeQueue = new ArrayBlockingQueue<>(limits.writerQueueCapacity());
		this.writerThread = new Thread(() -> runWriterLoop(writer), "fusetick-trace-" + runId);
		this.writerThread.setDaemon(true);
		this.writerThread.start();
	}

	private void runWriterLoop(BufferedWriter writer) {
		try (writer) {
			while (true) {
				String line = writeQueue.take();
				if (POISON_PILL.equals(line)) {
					break;
				}
				writer.write(line);
				writer.newLine();
				if (writeQueue.isEmpty()) {
					writer.flush();
				}
			}
			writer.flush();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			ioError.compareAndSet(null, "Trace writer interrupted: " + e.getMessage());
		} catch (IOException e) {
			ioError.compareAndSet(null, "Trace write IOException: " + e.getMessage());
		} catch (Throwable t) {
			ioError.compareAndSet(null, "Trace writer error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
		}
	}

	public String getRunId() { return runId; }
	public TraceMode getMode() { return mode; }
	public long getStartTick() {
		return startTick;
	}

	public synchronized int getLiveEntityCount() {
		return liveEntityIds.size();
	}

	public synchronized void markExternalTruncated(String reason) {
		markTruncated(reason);
	}

	public Path getTraceFile() { return traceFile; }
	public boolean isClosed() { return closed.get(); }

	public synchronized void enableWhitelist() {
		if (this.allowedEntityIds == null) {
			this.allowedEntityIds = new HashSet<>();
		}
	}

	public synchronized void allowEntityId(int entityId) {
		if (this.allowedEntityIds == null) {
			this.allowedEntityIds = new HashSet<>();
		}
		this.allowedEntityIds.add(entityId);
	}

	public synchronized boolean isWhitelistEnabled() {
		return this.allowedEntityIds != null;
	}

	private boolean isEntityAllowed(Integer entityId) {
		return allowedEntityIds == null || (entityId != null && allowedEntityIds.contains(entityId));
	}

	public synchronized int pushExplosion(long tick, Integer sourceEntityId, double x, double y, double z, double radius) {
		if (!isEntityAllowed(sourceEntityId)) {
			return -1;
		}
		int expId = explosionIdGen.incrementAndGet();
		activeExplosionStack.push(expId);
		String posKey = vecKey(x, y, z) + "|" + dBits(radius);

		if (!checkLimits(tick, null)) {
			explosionPosKeys.put(expId, posKey);
			return expId;
		}
		if (mode == TraceMode.CLUSTERED) {
			advanceTickBuffer(tick);
		}
		explosionPosKeys.put(expId, posKey);
		summary.rawEvents++;
		summary.explosionCount++;

		if (tick != lastExplosionTick) {
			lastExplosionTick = tick;
			tickExplosionSeq = 0;
			tickExplosionWave = 0;
			lastExplosionPosKey = null;
			lastExplosionGroup = null;
		}
		int emOrder = ++tickExplosionSeq;
		boolean sameRun = posKey.equals(lastExplosionPosKey) && lastExplosionGroup != null;
		TraceSummary.ExplosionGroup grp;
		if (!sameRun) {
			tickExplosionWave++;
			grp = new TraceSummary.ExplosionGroup();
			grp.groupId = explosionGroupsOrdered.size() + 1;
			grp.tick = tick;
			grp.emWave = tickExplosionWave;
			grp.emOrderStart = emOrder;
			grp.emOrderEnd = emOrder;
			grp.count = 1;
			grp.firstExplosionId = expId;
			grp.sampleSourceEntityId = sourceEntityId;
			grp.sourceEntityIdMin = sourceEntityId;
			grp.sourceEntityIdMax = sourceEntityId;
			grp.pos = new double[]{x, y, z};
			grp.radius = radius;
			explosionGroupsOrdered.add(grp);
			lastExplosionPosKey = posKey;
			lastExplosionGroup = grp;
		} else {
			grp = lastExplosionGroup;
			grp.count++;
			grp.emOrderEnd = emOrder;
			if (sourceEntityId != null) {
				if (grp.sourceEntityIdMin == null || sourceEntityId < grp.sourceEntityIdMin) {
					grp.sourceEntityIdMin = sourceEntityId;
				}
				if (grp.sourceEntityIdMax == null || sourceEntityId > grp.sourceEntityIdMax) {
					grp.sourceEntityIdMax = sourceEntityId;
				}
			}
		}
		explosionIdToGroupId.put(expId, grp.groupId);

		if (summary.explosions.size() < 512) {
			TraceSummary.ExplosionRecord rec = new TraceSummary.ExplosionRecord();
			rec.explosionId = expId;
			rec.tick = tick;
			rec.emOrder = emOrder;
			rec.emWave = grp.emWave;
			rec.sourceEntityId = sourceEntityId;
			rec.pos = new double[]{x, y, z};
			rec.radius = radius;
			summary.explosions.add(rec);
		}

		if (mode == TraceMode.FULL) {
			long seq = seqGen.incrementAndGet();
			TraceEvent ev = TraceEvent.builder(seq, tick, "explosion")
					.explosionId(expId)
					.sourceEntityId(sourceEntityId)
					.emOrder(emOrder)
					.emWave(grp.emWave)
					.pos(x, y, z)
					.radius(radius)
					.build();
			emitLocked(ev);
		} else {
			String key = "explosion|" + grp.emWave + "|" + posKey;
			FoldedGeneric fg = foldedEvents.get(key);
			if (fg == null) {
				fg = new FoldedGeneric(tick, "explosion", sourceEntityId != null ? sourceEntityId : -1, null);
				fg.explosionId = expId;
				fg.sourceEntityId = sourceEntityId;
				fg.emWave = grp.emWave;
				fg.emOrderStart = emOrder;
				fg.emOrderEnd = emOrder;
				fg.pos = new double[]{x, y, z};
				fg.radius = radius;
				foldedEvents.put(key, fg);
			} else {
				fg.addEntity(sourceEntityId != null ? sourceEntityId : -1);
				fg.emOrderEnd = emOrder;
			}
		}
		return expId;
	}

	public synchronized void popExplosion(int expectedId) {
		if (expectedId < 0) return;
		if (!activeExplosionStack.isEmpty()) {
			Integer top = activeExplosionStack.peek();
			if (top != null && top == expectedId) {
				activeExplosionStack.pop();
			} else {
				activeExplosionStack.remove(expectedId);
			}
		}
	}

	public synchronized Integer currentExplosionId() {
		return activeExplosionStack.peek();
	}

	public synchronized void recordSpawn(long tick, int entityId, String uuid,
			double x, double y, double z, double vx, double vy, double vz, int fuse) {
		if (!isEntityAllowed(entityId)) return;
		if (!checkLimits(tick, entityId)) return;
		summary.rawEvents++;

		TraceSummary.EntitySummary es = getOrCreateEntity(entityId, uuid, tick, x, y, z, vx, vy, vz, fuse);
		liveEntityIds.add(entityId);
		es.hasExplicitSpawn = true;
		if (tick < es.firstTick) es.firstTick = tick;
		if (es.initialFuse < 0) es.initialFuse = fuse;
		es.finalFuse = fuse;

		if (mode == TraceMode.FULL) {
			long seq = seqGen.incrementAndGet();
			emitLocked(TraceEvent.builder(seq, tick, "spawn")
					.entityId(entityId).uuid(uuid)
					.pos(x, y, z).vel(vx, vy, vz).fuse(fuse)
					.build());
		} else {
			advanceTickBuffer(tick);
			String key = "spawn|" + vecKey(x, y, z) + "|" + vecKey(vx, vy, vz) + "|" + fuse;
			FoldedGeneric fg = foldedEvents.get(key);
			if (fg == null) {
				fg = new FoldedGeneric(tick, "spawn", entityId, uuid);
				fg.pos = new double[]{x, y, z};
				fg.vel = new double[]{vx, vy, vz};
				fg.fuse = fuse;
				foldedEvents.put(key, fg);
			} else {
				fg.addEntity(entityId);
			}
		}
	}

	public synchronized void recordTickPre(long tick, int entityId, String uuid,
			double x, double y, double z, double vx, double vy, double vz, int fuse) {
		if (!isEntityAllowed(entityId)) return;
		if (!checkLimits(tick, entityId)) return;
		summary.rawEvents++;

		TraceSummary.EntitySummary es = getOrCreateEntity(entityId, uuid, tick, x, y, z, vx, vy, vz, fuse);
		es.tickSamples++;
		es.lastTick = tick;
		es.finalFuse = fuse;
		updateEndState(es, x, y, z, vx, vy, vz);

		if (mode == TraceMode.FULL) {
			long seq = seqGen.incrementAndGet();
			emitLocked(TraceEvent.builder(seq, tick, "tick_pre")
					.entityId(entityId).uuid(uuid)
					.pos(x, y, z).vel(vx, vy, vz).fuse(fuse)
					.build());
		} else {
			advanceTickBuffer(tick);
			String key = "tick_pre|" + vecKey(x, y, z) + "|" + vecKey(vx, vy, vz) + "|" + fuse;
			FoldedGeneric fg = foldedEvents.get(key);
			if (fg == null) {
				fg = new FoldedGeneric(tick, "tick_pre", entityId, uuid);
				fg.pos = new double[]{x, y, z};
				fg.vel = new double[]{vx, vy, vz};
				fg.fuse = fuse;
				foldedEvents.put(key, fg);
			} else {
				fg.addEntity(entityId);
			}
		}
	}

	public synchronized void recordMove(long tick, int entityId, String uuid,
			double reqX, double reqY, double reqZ,
			double actX, double actY, double actZ,
			double posX, double posY, double posZ,
			double vx, double vy, double vz,
			boolean hitX, boolean hitY, boolean hitZ, boolean onGround) {
		if (!isEntityAllowed(entityId)) return;
		if (!checkLimits(tick, entityId)) return;
		summary.rawEvents++;

		TraceSummary.EntitySummary es = getOrCreateEntity(entityId, uuid, tick, posX, posY, posZ, vx, vy, vz, -1);
		es.lastTick = tick;
		es.totalDistance += Math.sqrt(actX * actX + actY * actY + actZ * actZ);
		updateEndState(es, posX, posY, posZ, vx, vy, vz);

		long seqForCollision = seqGen.get();
		if (mode == TraceMode.FULL) {
			long seq = seqGen.incrementAndGet();
			seqForCollision = seq;
			emitLocked(TraceEvent.builder(seq, tick, "move")
					.entityId(entityId).uuid(uuid)
					.requested(reqX, reqY, reqZ)
					.actual(actX, actY, actZ)
					.pos(posX, posY, posZ)
					.vel(vx, vy, vz)
					.hits(hitX, hitY, hitZ, onGround)
					.build());
		} else {
			advanceTickBuffer(tick);
			String key = "move|" + vecKey(reqX, reqY, reqZ) + "|" + vecKey(actX, actY, actZ)
					+ "|" + vecKey(posX, posY, posZ) + "|" + vecKey(vx, vy, vz)
					+ "|" + hitX + "|" + hitY + "|" + hitZ + "|" + onGround;
			FoldedGeneric fg = foldedEvents.get(key);
			if (fg == null) {
				fg = new FoldedGeneric(tick, "move", entityId, uuid);
				fg.requested = new double[]{reqX, reqY, reqZ};
				fg.actual = new double[]{actX, actY, actZ};
				fg.pos = new double[]{posX, posY, posZ};
				fg.vel = new double[]{vx, vy, vz};
				fg.hitX = hitX;
				fg.hitY = hitY;
				fg.hitZ = hitZ;
				fg.onGround = onGround;
				foldedEvents.put(key, fg);
			} else {
				fg.addEntity(entityId);
			}
		}

		if (hitX || hitY || hitZ) {
			es.collisionCount++;
			if (es.keyCollisions.size() < TraceSummary.EntitySummary.MAX_KEY_COLLISIONS
					&& !isRedundantStaticGroundCollision(es, posX, posY, posZ, actX, actY, actZ, hitX, hitY, hitZ, onGround)) {
				TraceSummary.CollisionRecord cr = new TraceSummary.CollisionRecord();
				cr.tick = tick;
				cr.seq = seqForCollision;
				cr.pos = new double[]{posX, posY, posZ};
				cr.requested = new double[]{reqX, reqY, reqZ};
				cr.actual = new double[]{actX, actY, actZ};
				cr.hitX = hitX;
				cr.hitY = hitY;
				cr.hitZ = hitZ;
				cr.onGround = onGround;
				es.keyCollisions.add(cr);
			}
		}
	}

	private static boolean isRedundantStaticGroundCollision(
			TraceSummary.EntitySummary es,
			double posX, double posY, double posZ,
			double actX, double actY, double actZ,
			boolean hitX, boolean hitY, boolean hitZ, boolean onGround) {
		if (!(onGround && hitY && !hitX && !hitZ
				&& Math.abs(actX) < 1e-6 && Math.abs(actY) < 1e-6 && Math.abs(actZ) < 1e-6)) {
			return false;
		}
		if (es.keyCollisions.isEmpty()) {
			return false;
		}
		TraceSummary.CollisionRecord prev = es.keyCollisions.getLast();
		if (!(prev.onGround && prev.hitY && !prev.hitX && !prev.hitZ)) {
			return false;
		}
		if (prev.actual == null
				|| Math.abs(prev.actual[0]) >= 1e-6
				|| Math.abs(prev.actual[1]) >= 1e-6
				|| Math.abs(prev.actual[2]) >= 1e-6) {
			return false;
		}
		return prev.pos != null
				&& Math.abs(prev.pos[0] - posX) < 1e-6
				&& Math.abs(prev.pos[1] - posY) < 1e-6
				&& Math.abs(prev.pos[2] - posZ) < 1e-6;
	}

	public synchronized void recordImpulse(long tick, int explosionId, int targetEntityId, String uuid,
			double dvx, double dvy, double dvz,
			double velAfterX, double velAfterY, double velAfterZ,
			Double dist, Double exposure) {
		if (!isEntityAllowed(targetEntityId)) return;
		if (!checkLimits(tick, targetEntityId)) return;
		summary.rawEvents++;

		String expPosKey = explosionPosKeys.getOrDefault(explosionId, "exp#" + explosionId);
		Integer currentGroupId = explosionIdToGroupId.get(explosionId);
		String expGroupKey = currentGroupId != null ? ("grp#" + currentGroupId) : expPosKey;
		TraceSummary.EntitySummary es = summary.entities.get(targetEntityId);

		if (mode == TraceMode.FULL) {
			long seq = seqGen.incrementAndGet();
			TraceEvent.Builder b = TraceEvent.builder(seq, tick, "impulse")
					.explosionId(explosionId)
					.entityId(targetEntityId)
					.uuid(uuid)
					.dv(dvx, dvy, dvz)
					.vel(velAfterX, velAfterY, velAfterZ);
			if (dist != null) b.dist(dist);
			if (exposure != null) b.exposure(exposure);
			emitLocked(b.build());

			if (es != null) {
				updateEntityImpulseSummary(es, tick, seq, explosionId, expPosKey, currentGroupId, dvx, dvy, dvz, velAfterX, velAfterY, velAfterZ, dist, exposure, false);
			}
		} else {
			advanceTickBuffer(tick);
			String entKey = targetEntityId + "|" + expGroupKey;
			EntityTickImpulse eti = pendingImpulses.get(entKey);
			if (eti == null) {
				eti = new EntityTickImpulse(tick, targetEntityId, uuid, explosionId, expGroupKey,
						dvx, dvy, dvz, velAfterX, velAfterY, velAfterZ, dist, exposure);
				pendingImpulses.put(entKey, eti);
			} else {
				eti.expCount++;
				eti.totalDvx += dvx;
				eti.totalDvy += dvy;
				eti.totalDvz += dvz;
				eti.velAfterX = velAfterX;
				eti.velAfterY = velAfterY;
				eti.velAfterZ = velAfterZ;
			}
			if (es != null) {
				updateEntityImpulseSummary(es, tick, seqGen.get(), explosionId, expPosKey, currentGroupId, dvx, dvy, dvz, velAfterX, velAfterY, velAfterZ, dist, exposure, true);
			}
		}
	}

	private void updateEntityImpulseSummary(TraceSummary.EntitySummary es, long tick, long seq,
			int explosionId, String expPosKey, Integer currentGroupId,
			double dvx, double dvy, double dvz,
			double velAfterX, double velAfterY, double velAfterZ,
			Double dist, Double exposure, boolean foldSameTick) {
		es.lastTick = tick;
		double speed = Math.sqrt(velAfterX * velAfterX + velAfterY * velAfterY + velAfterZ * velAfterZ);
		if (speed > es.maxSpeed) es.maxSpeed = speed;
		es.endVel = new double[]{velAfterX, velAfterY, velAfterZ};

		if (foldSameTick) {
			for (int i = es.impulses.size() - 1; i >= 0; i--) {
				TraceSummary.ImpulseRecord existing = es.impulses.get(i);
				if (existing.tick != tick) break;
				boolean sameGroup = currentGroupId != null
						? Objects.equals(existing.explosionGroupId, currentGroupId)
						: (existing.explosionGroupId == null
							&& explosionPosKeys.getOrDefault(existing.explosionId, "exp#" + existing.explosionId).equals(expPosKey));
				if (sameGroup) {
					existing.explosionCount++;
					existing.dv[0] += dvx;
					existing.dv[1] += dvy;
					existing.dv[2] += dvz;
					existing.velAfter = new double[]{velAfterX, velAfterY, velAfterZ};
					return;
				}
			}
		}
		if (es.impulses.size() < TraceSummary.EntitySummary.MAX_IMPULSES) {
			TraceSummary.ImpulseRecord ir = new TraceSummary.ImpulseRecord();
			ir.tick = tick;
			ir.seq = seq;
			ir.explosionId = explosionId;
			ir.explosionGroupId = currentGroupId;
			ir.explosionCount = 1;
			ir.dv = new double[]{dvx, dvy, dvz};
			ir.singleDv = new double[]{dvx, dvy, dvz};
			ir.velAfter = new double[]{velAfterX, velAfterY, velAfterZ};
			ir.dist = dist;
			ir.exposure = exposure;
			es.impulses.add(ir);
		}
	}

	public synchronized void recordRemove(long tick, int entityId, String uuid,
			String reason, double x, double y, double z, double vx, double vy, double vz, int fuse) {
		if (!isEntityAllowed(entityId)) return;
		if (!checkLimits(tick, entityId)) return;
		summary.rawEvents++;

		TraceSummary.EntitySummary es = getOrCreateEntity(entityId, uuid, tick, x, y, z, vx, vy, vz, fuse);
		liveEntityIds.remove(entityId);
		es.lastTick = tick;
		es.finalFuse = fuse;
		es.removeReason = reason;
		updateEndState(es, x, y, z, vx, vy, vz);

		if (mode == TraceMode.FULL) {
			long seq = seqGen.incrementAndGet();
			emitLocked(TraceEvent.builder(seq, tick, "remove")
					.entityId(entityId).uuid(uuid)
					.reason(reason)
					.pos(x, y, z).vel(vx, vy, vz).fuse(fuse)
					.build());
		} else {
			advanceTickBuffer(tick);
			String key = "remove|" + reason + "|" + vecKey(x, y, z) + "|" + vecKey(vx, vy, vz) + "|" + fuse;
			FoldedGeneric fg = foldedEvents.get(key);
			if (fg == null) {
				fg = new FoldedGeneric(tick, "remove", entityId, uuid);
				fg.reason = reason;
				fg.pos = new double[]{x, y, z};
				fg.vel = new double[]{vx, vy, vz};
				fg.fuse = fuse;
				foldedEvents.put(key, fg);
			} else {
				fg.addEntity(entityId);
			}
		}
	}

	private void advanceTickBuffer(long tick) {
		if (bufferedTick == Long.MIN_VALUE) {
			bufferedTick = tick;
			return;
		}
		if (tick != bufferedTick) {
			flushTickBufferLocked();
			bufferedTick = tick;
		}
	}

	private void flushTickBufferLocked() {
		if (foldedEvents.isEmpty() && pendingImpulses.isEmpty()) {
			return;
		}
		// 1. Emit folded non-impulse events in their first-seen causal order
		for (FoldedGeneric fg : foldedEvents.values()) {
			if (summary.totalEvents >= limits.maxEvents()) {
				markTruncated("maxEvents exceeded (" + limits.maxEvents() + ")");
				break;
			}
			long seq = seqGen.incrementAndGet();
			TraceEvent.Builder b = TraceEvent.builder(seq, fg.tick, fg.type);
			if (fg.count > 1) {
				b.count(fg.count).entityId(fg.sampleEntityId).entityIdRange(fg.minEntityId, fg.maxEntityId);
			} else {
				if (fg.sampleEntityId >= 0) b.entityId(fg.sampleEntityId);
				if (fg.uuid != null) b.uuid(fg.uuid);
			}
			if (fg.explosionId != null) b.explosionId(fg.explosionId);
			if (fg.sourceEntityId != null) b.sourceEntityId(fg.sourceEntityId);
			if ("explosion".equals(fg.type)) {
				if (fg.emWave != null) b.emWave(fg.emWave);
				if (fg.emOrderStart != null) {
					if (fg.emOrderEnd != null && !fg.emOrderEnd.equals(fg.emOrderStart)) {
						b.emOrderRange(fg.emOrderStart, fg.emOrderEnd);
					} else {
						b.emOrder(fg.emOrderStart);
					}
				}
				if (fg.count > 1 && fg.minEntityId >= 0) {
					b.sourceEntityIdRange(fg.minEntityId, fg.maxEntityId);
				}
			}
			if (fg.pos != null) b.pos(fg.pos[0], fg.pos[1], fg.pos[2]);
			if (fg.vel != null) b.vel(fg.vel[0], fg.vel[1], fg.vel[2]);
			if (fg.requested != null) b.requested(fg.requested[0], fg.requested[1], fg.requested[2]);
			if (fg.actual != null) b.actual(fg.actual[0], fg.actual[1], fg.actual[2]);
			if (fg.fuse != null) b.fuse(fg.fuse);
			if (fg.hitX != null) b.hits(fg.hitX, fg.hitY, fg.hitZ, fg.onGround);
			if (fg.radius != null) b.radius(fg.radius);
			if (fg.reason != null) b.reason(fg.reason);
			if ("explosion".equals(fg.type) && fg.count > 1) {
				b.explosionCount(fg.count);
			}
			emitLocked(b.build());
		}
		foldedEvents.clear();

		// 2. Group per-entity tick impulses that received identical impulse vectors & final velocities
		Map<String, FoldedImpulseCluster> impulseClusters = new LinkedHashMap<>();
		for (EntityTickImpulse eti : pendingImpulses.values()) {
			String key = eti.expPosKey + "|" + eti.expCount
					+ "|" + vecKey(eti.firstDvx, eti.firstDvy, eti.firstDvz)
					+ "|" + vecKey(eti.totalDvx, eti.totalDvy, eti.totalDvz)
					+ "|" + vecKey(eti.velAfterX, eti.velAfterY, eti.velAfterZ);
			FoldedImpulseCluster cluster = impulseClusters.get(key);
			if (cluster == null) {
				cluster = new FoldedImpulseCluster(eti);
				impulseClusters.put(key, cluster);
			} else {
				cluster.addEntity(eti.entityId);
			}
		}
		for (FoldedImpulseCluster fc : impulseClusters.values()) {
			if (summary.totalEvents >= limits.maxEvents()) {
				markTruncated("maxEvents exceeded (" + limits.maxEvents() + ")");
				break;
			}
			long seq = seqGen.incrementAndGet();
			TraceEvent.Builder b = TraceEvent.builder(seq, fc.sample.tick, "impulse")
					.explosionId(fc.sample.firstExplosionId)
					.entityId(fc.sample.entityId)
					.dv(fc.sample.totalDvx, fc.sample.totalDvy, fc.sample.totalDvz)
					.vel(fc.sample.velAfterX, fc.sample.velAfterY, fc.sample.velAfterZ);
			if (fc.count > 1) {
				b.count(fc.count).entityIdRange(fc.minEntityId, fc.maxEntityId);
			} else if (fc.sample.uuid != null) {
				b.uuid(fc.sample.uuid);
			}
			if (fc.sample.expCount > 1) {
				b.explosionCount(fc.sample.expCount)
						.singleDv(fc.sample.firstDvx, fc.sample.firstDvy, fc.sample.firstDvz);
			}
			if (fc.sample.dist != null) b.dist(fc.sample.dist);
			if (fc.sample.exposure != null) b.exposure(fc.sample.exposure);
			emitLocked(b.build());
		}
		pendingImpulses.clear();
		explosionPosKeys.clear();
		explosionIdToGroupId.clear();
	}

	private boolean checkLimits(long tick, Integer entityId) {
		if (closed.get()) return false;
		if (tick > lastTickSeen) {
			if (mode == TraceMode.FULL && activeExplosionStack.isEmpty()) {
				explosionPosKeys.clear();
				explosionIdToGroupId.clear();
			}
			lastTickSeen = tick;
			summary.endTick = tick;
		}
		if (tick - startTick > limits.maxTicks()) {
			markTruncated("maxTicks exceeded (" + limits.maxTicks() + ")");
			return false;
		}
		if (summary.totalEvents >= limits.maxEvents()) {
			markTruncated("maxEvents exceeded (" + limits.maxEvents() + ")");
			return false;
		}
		if (entityId != null && !summary.entities.containsKey(entityId)
				&& summary.entities.size() >= limits.maxEntities()) {
			markTruncated("maxEntities exceeded (" + limits.maxEntities() + ")");
			return false;
		}
		return true;
	}

	private void markTruncated(String reason) {
		if (!summary.truncated) {
			summary.truncated = true;
			summary.truncatedReason = reason;
		}
	}

	private void emitLocked(TraceEvent ev) {
		summary.totalEvents++;
		String json = GSON.toJson(ev);
		if (!writeQueue.offer(json)) {
			markTruncated("writerQueue full (" + limits.writerQueueCapacity() + ")");
		}
	}

	private TraceSummary.EntitySummary getOrCreateEntity(int entityId, String uuid, long tick,
			double x, double y, double z, double vx, double vy, double vz, int fuse) {
		TraceSummary.EntitySummary es = summary.entities.get(entityId);
		if (es == null) {
			es = new TraceSummary.EntitySummary();
			es.entityId = entityId;
			es.uuid = uuid;
			es.firstTick = tick;
			es.lastTick = tick;
			es.initialFuse = fuse;
			es.finalFuse = fuse;
			es.startPos = new double[]{x, y, z};
			es.startVel = new double[]{vx, vy, vz};
			es.endPos = new double[]{x, y, z};
			es.endVel = new double[]{vx, vy, vz};
			es.maxSpeed = Math.sqrt(vx * vx + vy * vy + vz * vz);
			summary.entities.put(entityId, es);
		}
		return es;
	}

	private void updateEndState(TraceSummary.EntitySummary es,
			double x, double y, double z, double vx, double vy, double vz) {
		es.endPos = new double[]{x, y, z};
		es.endVel = new double[]{vx, vy, vz};
		double speed = Math.sqrt(vx * vx + vy * vy + vz * vz);
		if (speed > es.maxSpeed) es.maxSpeed = speed;
	}

	private void rebuildSummaryClustersLocked() {
		long minExplicitSpawnTick = Long.MAX_VALUE;
		long minAnyEntityTick = Long.MAX_VALUE;
		for (TraceSummary.EntitySummary es : summary.entities.values()) {
			if (es.hasExplicitSpawn && es.firstTick < minExplicitSpawnTick) {
				minExplicitSpawnTick = es.firstTick;
			}
			if (es.firstTick < minAnyEntityTick) {
				minAnyEntityTick = es.firstTick;
			}
		}
		long baseTick = minExplicitSpawnTick != Long.MAX_VALUE ? minExplicitSpawnTick : minAnyEntityTick;
		if (baseTick == Long.MAX_VALUE) {
			for (TraceSummary.ExplosionGroup grp : explosionGroupsOrdered) {
				if (grp.tick < baseTick) {
					baseTick = grp.tick;
				}
			}
		}
		if (baseTick == Long.MAX_VALUE) {
			baseTick = summary.startTick;
		}
		summary.baseTick = baseTick;

		summary.explosionGroups.clear();
		summary.explosionTicks.clear();
		Map<Long, List<TraceSummary.ExplosionGroup>> groupsByTick = new LinkedHashMap<>();
		for (TraceSummary.ExplosionGroup grp : explosionGroupsOrdered) {
			grp.relTick = grp.tick - baseTick;
			summary.explosionGroups.add(grp);
			groupsByTick.computeIfAbsent(grp.tick, k -> new ArrayList<>()).add(grp);
		}
		for (Map.Entry<Long, List<TraceSummary.ExplosionGroup>> entry : groupsByTick.entrySet()) {
			List<TraceSummary.ExplosionGroup> tickGroups = entry.getValue();
			TraceSummary.ExplosionTickSummary ts = new TraceSummary.ExplosionTickSummary();
			ts.tick = entry.getKey();
			ts.relTick = ts.tick - baseTick;
			ts.groupCount = tickGroups.size();
			int total = 0;
			Map<String, double[]> uniquePositions = new LinkedHashMap<>();
			for (TraceSummary.ExplosionGroup g : tickGroups) {
				total += g.count;
				if (g.pos != null && g.pos.length >= 3) {
					uniquePositions.putIfAbsent(vecKey(g.pos[0], g.pos[1], g.pos[2]), g.pos);
				}
			}
			List<double[]> uniquePosList = new ArrayList<>(uniquePositions.values());
			double maxSpread = 0.0;
			for (int i = 0; i < uniquePosList.size(); i++) {
				double[] p1 = uniquePosList.get(i);
				for (int j = i + 1; j < uniquePosList.size(); j++) {
					double[] p2 = uniquePosList.get(j);
					double dx = p1[0] - p2[0];
					double dy = p1[1] - p2[1];
					double dz = p1[2] - p2[2];
					double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
					if (d > maxSpread) {
						maxSpread = d;
					}
				}
			}
			ts.totalCount = total;
			ts.maxChainSpread = maxSpread;
			summary.explosionTicks.add(ts);
		}
		for (TraceSummary.ExplosionRecord rec : summary.explosions) {
			rec.relTick = rec.tick - baseTick;
		}

		summary.clusters.clear();
		summary.unexplodedEntities.clear();
		summary.warnings.clear();
		Map<String, TraceSummary.EntityCluster> bySig = new LinkedHashMap<>();
		int nextClusterId = 1;
		for (TraceSummary.EntitySummary es : summary.entities.values()) {
			es.relFirstTick = es.firstTick - baseTick;
			es.relLastTick = es.lastTick - baseTick;
			for (TraceSummary.CollisionRecord cr : es.keyCollisions) {
				cr.relTick = cr.tick - baseTick;
			}
			for (TraceSummary.ImpulseRecord ir : es.impulses) {
				ir.relTick = ir.tick - baseTick;
			}

			if (es.removeReason == null && es.finalFuse > 0) {
				TraceSummary.UnexplodedEntity ue = new TraceSummary.UnexplodedEntity();
				ue.entityId = es.entityId;
				ue.lastTick = es.lastTick;
				ue.relLastTick = es.relLastTick;
				ue.finalFuse = es.finalFuse;
				ue.pos = es.endPos;
				ue.vel = es.endVel;
				if (es.endPos != null && es.endPos.length >= 3) {
					ue.chunkPos = new int[]{
							Math.floorDiv((int) Math.floor(es.endPos[0]), 16),
							Math.floorDiv((int) Math.floor(es.endPos[2]), 16)
					};
				}
				summary.unexplodedEntities.add(ue);
			}
			String sig = entityTrajectorySignature(es);
			TraceSummary.EntityCluster cluster = bySig.get(sig);
			if (cluster == null) {
				cluster = new TraceSummary.EntityCluster();
				cluster.clusterId = nextClusterId++;
				cluster.count = 1;
				cluster.sampleEntityId = es.entityId;
				cluster.entityIdMin = es.entityId;
				cluster.entityIdMax = es.entityId;
				cluster.firstTick = es.firstTick;
				cluster.lastTick = es.lastTick;
				cluster.relFirstTick = es.relFirstTick;
				cluster.relLastTick = es.relLastTick;
				cluster.initialFuse = es.initialFuse;
				cluster.finalFuse = es.finalFuse;
				cluster.startPos = es.startPos;
				cluster.startVel = es.startVel;
				cluster.endPos = es.endPos;
				cluster.endVel = es.endVel;
				cluster.maxSpeed = es.maxSpeed;
				cluster.totalDistance = es.totalDistance;
				cluster.tickSamples = es.tickSamples;
				cluster.removeReason = es.removeReason;
				cluster.collisionCount = es.collisionCount;
				cluster.keyCollisions = new ArrayList<>(es.keyCollisions);
				cluster.impulses = new ArrayList<>(es.impulses);
				bySig.put(sig, cluster);
				summary.clusters.add(cluster);
			} else {
				cluster.count++;
				if (es.entityId < cluster.entityIdMin) cluster.entityIdMin = es.entityId;
				if (es.entityId > cluster.entityIdMax) cluster.entityIdMax = es.entityId;
			}
		}
		if (!summary.unexplodedEntities.isEmpty()) {
			java.util.LinkedHashSet<String> chunkCoords = new java.util.LinkedHashSet<>();
			for (TraceSummary.UnexplodedEntity ue : summary.unexplodedEntities) {
				if (ue.chunkPos != null && ue.chunkPos.length >= 2) {
					chunkCoords.add("[" + ue.chunkPos[0] + "," + ue.chunkPos[1] + "]");
				}
			}
			String chunkHint = chunkCoords.isEmpty() ? "" : " chunks=" + chunkCoords;
			summary.warnings.add(
					summary.unexplodedEntities.size()
							+ " TNT entity(ies) remained unexploded (finalFuse > 0, no remove event);"
							+ chunkHint
							+ " may have entered unloaded chunks or require more simulation steps."
			);
		}
	}

	private static String entityTrajectorySignature(TraceSummary.EntitySummary es) {
		StringBuilder sb = new StringBuilder(160);
		boolean stationary = es.totalDistance == 0.0
				&& es.startPos != null && es.endPos != null
				&& vecKey(es.startPos[0], es.startPos[1], es.startPos[2])
						.equals(vecKey(es.endPos[0], es.endPos[1], es.endPos[2]));
		sb.append(es.firstTick).append('|').append(es.lastTick)
				.append('|').append(es.initialFuse).append('|').append(es.finalFuse)
				.append('|').append(es.collisionCount)
				.append('|').append(es.removeReason)
				.append('|').append(es.startPos != null ? vecKey(es.startPos[0], es.startPos[1], es.startPos[2]) : "n")
				.append('|').append(es.endPos != null ? vecKey(es.endPos[0], es.endPos[1], es.endPos[2]) : "n");
		// Stationary propellant stacks (e.g. 10 TNT on the same block) receive progressive
		// downward self-impulses in their final tick before exploding in place; group them
		// into one cluster instead of splitting into N singleton clusters.
		if (stationary) {
			sb.append("|stationary");
			return sb.toString();
		}
		sb.append('|').append(es.endVel != null ? vecKey(es.endVel[0], es.endVel[1], es.endVel[2]) : "n")
				.append('|').append(es.impulses.size());
		if (!es.impulses.isEmpty()) {
			TraceSummary.ImpulseRecord last = es.impulses.getLast();
			sb.append('|').append(last.tick).append('|').append(last.explosionCount)
					.append('|').append(vecKey(last.dv[0], last.dv[1], last.dv[2]));
		}
		return sb.toString();
	}

	public synchronized void updateEndTickIfLater(long currentTick) {
		if (currentTick > summary.endTick) {
			summary.endTick = currentTick;
		}
	}

	public TraceSummary finishAndFlush(long timeoutMs) {
		if (closed.compareAndSet(false, true)) {
			synchronized (this) {
				if (mode == TraceMode.CLUSTERED) {
					flushTickBufferLocked();
				}
				explosionPosKeys.clear();
				explosionIdToGroupId.clear();
				rebuildSummaryClustersLocked();
			}
			try {
				if (!writeQueue.offer(POISON_PILL, Math.max(500, timeoutMs), TimeUnit.MILLISECONDS)) {
					writerThread.interrupt();
					ioError.compareAndSet(null, "Timed out enqueuing writer stop sentinel");
				}
				writerThread.join(Math.max(1000, timeoutMs));
				if (writerThread.isAlive()) {
					writerThread.interrupt();
					ioError.compareAndSet(null, "Timed out waiting for trace writer flush");
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				ioError.compareAndSet(null, "Interrupted while flushing trace writer");
			}
			TraceFileResolver.invalidateCache();
		}
		synchronized (this) {
			summary.ioError = ioError.get();
			return summary;
		}
	}

	public synchronized TraceSummary snapshotSummary() {
		rebuildSummaryClustersLocked();
		summary.ioError = ioError.get();
		return summary.deepCopy();
	}

	private static long dBits(double v) {
		return Double.doubleToLongBits(v == 0.0 ? 0.0 : v);
	}

	private static String vecKey(double x, double y, double z) {
		return dBits(x) + "," + dBits(y) + "," + dBits(z);
	}

	private static final class FoldedGeneric {
		final long tick;
		final String type;
		final int sampleEntityId;
		final String uuid;
		int count = 1;
		int minEntityId;
		int maxEntityId;
		Integer explosionId;
		Integer sourceEntityId;
		Integer emWave;
		Integer emOrderStart;
		Integer emOrderEnd;
		double[] pos;
		double[] vel;
		double[] requested;
		double[] actual;
		Integer fuse;
		Boolean hitX, hitY, hitZ, onGround;
		Double radius;
		String reason;

		FoldedGeneric(long tick, String type, int entityId, String uuid) {
			this.tick = tick;
			this.type = type;
			this.sampleEntityId = entityId;
			this.uuid = uuid;
			this.minEntityId = entityId;
			this.maxEntityId = entityId;
		}

		void addEntity(int id) {
			this.count++;
			if (id >= 0) {
				if (this.minEntityId < 0 || id < this.minEntityId) this.minEntityId = id;
				if (id > this.maxEntityId) this.maxEntityId = id;
			}
		}
	}

	private static final class EntityTickImpulse {
		final long tick;
		final int entityId;
		final String uuid;
		final int firstExplosionId;
		final String expPosKey;
		int expCount = 1;
		final double firstDvx, firstDvy, firstDvz;
		double totalDvx, totalDvy, totalDvz;
		double velAfterX, velAfterY, velAfterZ;
		final Double dist;
		final Double exposure;

		EntityTickImpulse(long tick, int entityId, String uuid, int expId, String expPosKey,
				double dvx, double dvy, double dvz,
				double velAfterX, double velAfterY, double velAfterZ,
				Double dist, Double exposure) {
			this.tick = tick;
			this.entityId = entityId;
			this.uuid = uuid;
			this.firstExplosionId = expId;
			this.expPosKey = expPosKey;
			this.firstDvx = dvx; this.firstDvy = dvy; this.firstDvz = dvz;
			this.totalDvx = dvx; this.totalDvy = dvy; this.totalDvz = dvz;
			this.velAfterX = velAfterX; this.velAfterY = velAfterY; this.velAfterZ = velAfterZ;
			this.dist = dist;
			this.exposure = exposure;
		}
	}

	private static final class FoldedImpulseCluster {
		final EntityTickImpulse sample;
		int count = 1;
		int minEntityId;
		int maxEntityId;

		FoldedImpulseCluster(EntityTickImpulse sample) {
			this.sample = sample;
			this.minEntityId = sample.entityId;
			this.maxEntityId = sample.entityId;
		}

		void addEntity(int id) {
			this.count++;
			if (id < this.minEntityId) this.minEntityId = id;
			if (id > this.maxEntityId) this.maxEntityId = id;
		}
	}
}
