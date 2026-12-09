export interface ImpulseRecord {
  tick: number;
  relTick?: number;
  seq: number;
  explosionId: number;
  explosionGroupId?: number | null;
  explosionCount?: number;
  dv: [number, number, number];
  singleDv?: [number, number, number];
  velAfter: [number, number, number];
  dist?: number;
  exposure?: number;
}

export interface CollisionRecord {
  tick: number;
  relTick?: number;
  seq: number;
  pos: [number, number, number];
  requested: [number, number, number];
  actual: [number, number, number];
  hitX: boolean;
  hitY: boolean;
  hitZ: boolean;
  onGround: boolean;
}

export interface EntityCluster {
  clusterId: number;
  count: number;
  sampleEntityId: number;
  entityIdMin: number;
  entityIdMax: number;
  firstTick: number;
  lastTick: number;
  relFirstTick?: number;
  relLastTick?: number;
  initialFuse: number;
  finalFuse: number;
  startPos?: [number, number, number];
  startVel?: [number, number, number];
  endPos?: [number, number, number];
  endVel?: [number, number, number];
  maxSpeed: number;
  totalDistance: number;
  tickSamples: number;
  removeReason?: string;
  collisionCount: number;
  keyCollisions: CollisionRecord[];
  impulses: ImpulseRecord[];
}

export interface UnexplodedEntity {
  entityId: number;
  lastTick: number;
  relLastTick?: number;
  finalFuse: number;
  pos?: [number, number, number];
  vel?: [number, number, number];
  chunkPos?: [number, number];
}

export interface ExplosionTickSummary {
  tick: number;
  relTick?: number;
  groupCount: number;
  totalCount: number;
  maxChainSpread: number;
}

export interface BlockDiff {
  x: number;
  y: number;
  z: number;
  expected: string;
  actual: string;
}

export interface SnapshotDiffResult {
  name: string;
  dimension: string;
  totalBlocks: number;
  changedCount: number;
  truncated: boolean;
  diffs: BlockDiff[];
}

export interface TraceSummary {
  runId: string;
  name: string;
  mode?: string;
  baseTick?: number;
  startTick: number;
  endTick: number;
  rawEvents?: number;
  totalEvents: number;
  explosionCount: number;
  truncated: boolean;
  truncatedReason?: string;
  ioError?: string;
  traceFile: string;
  explosionGroups?: Array<{
    groupId?: number;
    tick: number;
    relTick?: number;
    count: number;
    firstExplosionId: number;
    sampleSourceEntityId?: number | null;
    pos: [number, number, number];
    radius: number;
  }>;
  explosionTicks?: ExplosionTickSummary[];
  explosions?: Array<{
    explosionId: number;
    tick: number;
    relTick?: number;
    sourceEntityId?: number | null;
    pos: [number, number, number];
    radius: number;
  }>;
  clusters?: EntityCluster[];
  unexplodedEntities?: UnexplodedEntity[];
  warnings?: string[];
  snapshotDiff?: SnapshotDiffResult;
  entities?: Record<
    string,
    {
      entityId: number;
      uuid?: string;
      firstTick: number;
      lastTick: number;
      relFirstTick?: number;
      relLastTick?: number;
      initialFuse: number;
      finalFuse: number;
      startPos?: [number, number, number];
      startVel?: [number, number, number];
      endPos?: [number, number, number];
      endVel?: [number, number, number];
      maxSpeed: number;
      totalDistance: number;
      tickSamples: number;
      removeReason?: string;
      collisionCount: number;
      keyCollisions: CollisionRecord[];
      impulses: ImpulseRecord[];
    }
  >;
}

function fmtVec(v?: [number, number, number]): string {
  if (!v) return "n/a";
  return `(${v[0].toFixed(5)}, ${v[1].toFixed(5)}, ${v[2].toFixed(5)})`;
}

function resolveBaseTick(summary: TraceSummary): number {
  if (typeof summary.baseTick === "number" && Number.isFinite(summary.baseTick)) {
    return summary.baseTick;
  }
  let minTick = Infinity;
  if (summary.clusters && summary.clusters.length > 0) {
    for (const c of summary.clusters) {
      if (c.firstTick < minTick) minTick = c.firstTick;
    }
  } else if (summary.entities) {
    for (const e of Object.values(summary.entities)) {
      if (e.firstTick < minTick) minTick = e.firstTick;
    }
  }
  if (!Number.isFinite(minTick)) {
    if (summary.explosionGroups && summary.explosionGroups.length > 0) {
      for (const g of summary.explosionGroups) {
        if (g.tick < minTick) minTick = g.tick;
      }
    } else if (summary.explosions && summary.explosions.length > 0) {
      for (const ex of summary.explosions) {
        if (ex.tick < minTick) minTick = ex.tick;
      }
    }
  }
  return Number.isFinite(minTick) ? minTick : summary.startTick;
}

function fmtRelGt(rel: number): string {
  return rel >= 0 ? `GT+${rel}` : `GT${rel}`;
}

/**
 * Formats a FuseTick TraceSummary into a compact, cluster-first LLM physics report
 * while preserving exact full-precision numbers in the underlying JSONL file.
 */
export function formatTraceSummary(summary: TraceSummary, maxGroupsToShow = 24): string {
  const lines: string[] = [];
  const baseTick = resolveBaseTick(summary);
  const rawPart =
    summary.rawEvents && summary.rawEvents > summary.totalEvents
      ? ` (folded from ${summary.rawEvents}, ${(summary.rawEvents / Math.max(1, summary.totalEvents)).toFixed(1)}x)`
      : "";
  lines.push(
    `Run: ${summary.runId} (${summary.name}, mode=${summary.mode ?? "clustered"}) | GT+0=${baseTick} (ticks ${summary.startTick}..${summary.endTick}, span=${summary.endTick - baseTick}gt) | events=${summary.totalEvents}${rawPart} | explosions=${summary.explosionCount}`,
  );
  lines.push(`Trace JSONL: ${summary.traceFile}`);
  if (summary.truncated) {
    lines.push(`WARNING: TRUNCATED (${summary.truncatedReason ?? "limit reached"})`);
  }
  if (summary.ioError) {
    lines.push(`WARNING: IO_ERROR (${summary.ioError})`);
  }
  if (summary.warnings && summary.warnings.length > 0) {
    for (const warning of summary.warnings) {
      lines.push(`WARNING: ${warning}`);
    }
  }
  if (summary.unexplodedEntities && summary.unexplodedEntities.length > 0) {
    lines.push("");
    lines.push(`UNEXPLODED / UNLOADED ENTITIES (${summary.unexplodedEntities.length}):`);
    for (const ue of summary.unexplodedEntities.slice(0, 16)) {
      const rel = ue.relLastTick ?? ue.lastTick - baseTick;
      const chunkPart = ue.chunkPos ? ` chunk=[${ue.chunkPos[0]},${ue.chunkPos[1]}]` : "";
      lines.push(
        `  TNT#${ue.entityId} fuse=${ue.finalFuse} lastTick=${ue.lastTick} pos=${fmtVec(ue.pos)} vel=${fmtVec(ue.vel)}${chunkPart} (${fmtRelGt(rel)})`,
      );
    }
    if (summary.unexplodedEntities.length > 16) {
      lines.push(`  ... (${summary.unexplodedEntities.length - 16} more unexploded entities)`);
    }
  }

  if (summary.explosionTicks && summary.explosionTicks.length > 0) {
    lines.push("");
    lines.push(`Explosion Tick Spread (${summary.explosionTicks.length} ticks):`);
    for (const et of summary.explosionTicks.slice(0, 16)) {
      const rel = et.relTick ?? et.tick - baseTick;
      lines.push(
        `  ${fmtRelGt(rel)} (t=${et.tick}) groups=${et.groupCount} total=${et.totalCount} maxChainSpread=${et.maxChainSpread.toFixed(6)}`,
      );
    }
    if (summary.explosionTicks.length > 16) {
      lines.push(`  ... (${summary.explosionTicks.length - 16} more explosion ticks)`);
    }
  }

  if (summary.explosionGroups && summary.explosionGroups.length > 0) {
    lines.push("");
    lines.push(`Explosion Groups (${summary.explosionGroups.length}, total=${summary.explosionCount}):`);
    for (const grp of summary.explosionGroups.slice(0, 16)) {
      const mult = grp.count > 1 ? ` x${grp.count}` : "";
      const rel = grp.relTick ?? grp.tick - baseTick;
      const gid = grp.groupId != null ? `G#${grp.groupId} ` : "";
      lines.push(
        `  ${gid}${fmtRelGt(rel)} (t=${grp.tick}) exp#${grp.firstExplosionId}${mult} src=${grp.sampleSourceEntityId ?? "none"} pos=${fmtVec(grp.pos)} r=${grp.radius}`,
      );
    }
    if (summary.explosionGroups.length > 16) {
      lines.push(`  ... (${summary.explosionGroups.length - 16} more explosion groups in JSONL)`);
    }
  } else if (summary.explosions && summary.explosions.length > 0) {
    lines.push("");
    lines.push(`Explosions (${summary.explosions.length}):`);
    for (const exp of summary.explosions.slice(0, 16)) {
      const rel = exp.relTick ?? exp.tick - baseTick;
      lines.push(
        `  #${exp.explosionId} ${fmtRelGt(rel)} (t=${exp.tick}) src=${exp.sourceEntityId ?? "none"} pos=${fmtVec(exp.pos)} r=${exp.radius}`,
      );
    }
  }

  const totalEntityCount =
    summary.clusters && summary.clusters.length > 0
      ? summary.clusters.reduce((acc, c) => acc + c.count, 0)
      : Object.keys(summary.entities ?? {}).length;
  if (summary.clusters && summary.clusters.length > 0) {
    lines.push("");
    lines.push(`TNT Trajectory Clusters (${summary.clusters.length} clusters covering ${totalEntityCount} TNT):`);
    for (const c of summary.clusters.slice(0, maxGroupsToShow)) {
      const idSpan = c.count > 1 ? `x${c.count} ids=#${c.entityIdMin}..#${c.entityIdMax}` : `TNT#${c.sampleEntityId}`;
      const relFirst = c.relFirstTick ?? c.firstTick - baseTick;
      const relLast = c.relLastTick ?? c.lastTick - baseTick;
      const header =
        `  Cluster#${c.clusterId} [${idSpan}] ${fmtRelGt(relFirst)}..${fmtRelGt(relLast)} (t=${c.firstTick}..${c.lastTick}) fuse=${c.initialFuse}->${c.finalFuse} ` +
        `maxV=${c.maxSpeed.toFixed(4)} dist=${c.totalDistance.toFixed(4)} ` +
        `collisions=${c.collisionCount} impulses=${c.impulses.length}` +
        (c.removeReason ? ` end=${c.removeReason}` : "");
      lines.push(header);
      lines.push(`    start=${fmtVec(c.startPos)} v0=${fmtVec(c.startVel)}`);
      lines.push(`    end  =${fmtVec(c.endPos)} v1=${fmtVec(c.endVel)}`);

      if (c.impulses.length > 0) {
        const impStr = c.impulses
          .slice(0, 6)
          .map((i) => {
            const mult = i.explosionCount && i.explosionCount > 1 ? `x${i.explosionCount}` : "";
            const rel = i.relTick ?? i.tick - baseTick;
            const grpTag = i.explosionGroupId != null ? `G#${i.explosionGroupId}/` : "";
            return `${fmtRelGt(rel)}(t=${i.tick})/${grpTag}exp#${i.explosionId}${mult} dv=${fmtVec(i.dv)}`;
          })
          .join("; ");
        lines.push(`    impulses: ${impStr}${c.impulses.length > 6 ? ` (+${c.impulses.length - 6} more)` : ""}`);
      }
      if (c.keyCollisions.length > 0) {
        const colStr = c.keyCollisions
          .slice(0, 4)
          .map((col) => {
            const axes = `${col.hitX ? "X" : ""}${col.hitY ? "Y" : ""}${col.hitZ ? "Z" : ""}`;
            const rel = col.relTick ?? col.tick - baseTick;
            return `${fmtRelGt(rel)}(t=${col.tick})[${axes}]@${fmtVec(col.pos)}`;
          })
          .join("; ");
        lines.push(`    hits: ${colStr}${c.keyCollisions.length > 4 ? ` (+${c.keyCollisions.length - 4} more)` : ""}`);
      }
    }
    if (summary.clusters.length > maxGroupsToShow) {
      lines.push(`  ... (${summary.clusters.length - maxGroupsToShow} more clusters; use fusetick_get_trace to inspect)`);
    }
  } else {
    const entities = Object.values(summary.entities ?? {});
    lines.push("");
    lines.push(`TNT Entities (${entities.length}):`);
    for (const e of entities.slice(0, maxGroupsToShow)) {
      const relFirst = e.relFirstTick ?? e.firstTick - baseTick;
      const relLast = e.relLastTick ?? e.lastTick - baseTick;
      const header =
        `  TNT#${e.entityId} ${fmtRelGt(relFirst)}..${fmtRelGt(relLast)} (t=${e.firstTick}..${e.lastTick}) fuse=${e.initialFuse}->${e.finalFuse} ` +
        `maxV=${e.maxSpeed.toFixed(4)} dist=${e.totalDistance.toFixed(4)} ` +
        `collisions=${e.collisionCount} impulses=${e.impulses.length}` +
        (e.removeReason ? ` end=${e.removeReason}` : "");
      lines.push(header);
      lines.push(`    start=${fmtVec(e.startPos)} v0=${fmtVec(e.startVel)}`);
      lines.push(`    end  =${fmtVec(e.endPos)} v1=${fmtVec(e.endVel)}`);
      if (e.impulses.length > 0) {
        const impStr = e.impulses
          .slice(0, 6)
          .map((i) => `${fmtRelGt(i.relTick ?? i.tick - baseTick)}(t=${i.tick})/exp#${i.explosionId} dv=${fmtVec(i.dv)}`)
          .join("; ");
        lines.push(`    impulses: ${impStr}`);
      }
      if (e.keyCollisions.length > 0) {
        const colStr = e.keyCollisions
          .slice(0, 4)
          .map((col) => `${fmtRelGt(col.relTick ?? col.tick - baseTick)}(t=${col.tick})[${col.hitX ? "X" : ""}${col.hitY ? "Y" : ""}${col.hitZ ? "Z" : ""}]@${fmtVec(col.pos)}`)
          .join("; ");
        lines.push(`    hits: ${colStr}`);
      }
    }
  }

  if (summary.snapshotDiff) {
    const d = summary.snapshotDiff;
    lines.push("");
    lines.push(
      `Snapshot Diff (${d.name} in ${d.dimension}): changed=${d.changedCount}/${d.totalBlocks}${d.truncated ? " (truncated)" : ""}`,
    );
    for (const diff of d.diffs.slice(0, 32)) {
      lines.push(`  (${diff.x}, ${diff.y}, ${diff.z}): ${diff.expected} -> ${diff.actual}`);
    }
    if (d.diffs.length > 32) {
      lines.push(`  ... (${d.diffs.length - 32} more diffs)`);
    }
  }

  return lines.join("\n");
}
