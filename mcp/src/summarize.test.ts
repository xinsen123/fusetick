import test from "node:test";
import assert from "node:assert/strict";
import { formatTraceSummary, type TraceSummary } from "./summarize.js";

test("formatTraceSummary includes explosions, impulses, collisions, and truncation warning", () => {
  const sample: TraceSummary = {
    runId: "20261204-213000-1-demo",
    name: "demo",
    startTick: 100,
    endTick: 180,
    totalEvents: 42,
    explosionCount: 1,
    truncated: true,
    truncatedReason: "maxEvents exceeded",
    traceFile: "/tmp/fusetick/traces/demo.jsonl",
    explosions: [
      { explosionId: 1, tick: 140, sourceEntityId: 10, pos: [0.5, 64.0625, 0.5], radius: 4 },
    ],
    entities: {
      "11": {
        entityId: 11,
        firstTick: 100,
        lastTick: 180,
        initialFuse: 80,
        finalFuse: 0,
        startPos: [1.5, 64.0, 0.5],
        startVel: [0, 0, 0],
        endPos: [45.12345, 64.0, 0.5],
        endVel: [1.2, -0.04, 0],
        maxSpeed: 2.5,
        totalDistance: 43.62345,
        tickSamples: 80,
        removeReason: "DISCARDED",
        collisionCount: 1,
        keyCollisions: [
          {
            tick: 141,
            seq: 20,
            pos: [3.0, 64.0, 0.5],
            requested: [2.5, -0.04, 0],
            actual: [1.5, 0, 0],
            hitX: true,
            hitY: true,
            hitZ: false,
            onGround: true,
          },
        ],
        impulses: [
          {
            tick: 140,
            seq: 18,
            explosionId: 1,
            dv: [2.5, 0.1, 0],
            velAfter: [2.5, 0.1, 0],
            dist: 1.0,
            exposure: 1.0,
          },
        ],
      },
    },
  };

  const out = formatTraceSummary(sample);
  assert.match(out, /TRUNCATED/);
  assert.match(out, /TNT#11/);
  assert.match(out, /exp#1/);
  assert.match(out, /\[XY\]/);
});

test("formatTraceSummary renders high-charge trajectory clusters and folding ratio", () => {
  const clustered: TraceSummary = {
    runId: "20261204-223000-2-salvo100",
    name: "salvo100",
    mode: "clustered",
    startTick: 100,
    endTick: 220,
    rawEvents: 25000,
    totalEvents: 250,
    explosionCount: 102,
    truncated: false,
    traceFile: "/tmp/fusetick/traces/salvo100.jsonl",
    explosionGroups: [
      { tick: 180, count: 100, firstExplosionId: 1, sampleSourceEntityId: 2, pos: [1.5, 258.06125, -2.5], radius: 4 },
    ],
    explosions: [],
    clusters: [
      {
        clusterId: 1,
        count: 100,
        sampleEntityId: 2,
        entityIdMin: 2,
        entityIdMax: 101,
        firstTick: 100,
        lastTick: 180,
        initialFuse: 80,
        finalFuse: 0,
        startPos: [1.5, 258, -2.5],
        startVel: [0, 0, 0],
        endPos: [1.5, 258, -2.5],
        endVel: [0, 0, 0],
        maxSpeed: 0,
        totalDistance: 0,
        tickSamples: 80,
        removeReason: "DISCARDED",
        collisionCount: 80,
        keyCollisions: [],
        impulses: [],
      },
    ],
    entities: {},
  };

  const out = formatTraceSummary(clustered);
  assert.match(out, /100\.0x/);
  assert.match(out, /Cluster#1 \[x100 ids=#2\.\.#101\]/);
  assert.match(out, /exp#1 x100/);
  assert.match(out, /covering 100 TNT/);
});

test("formatTraceSummary renders compact mode with warnings, unexplodedEntities, and snapshotDiff", () => {
  const compact: TraceSummary = {
    runId: "20261205-200000-3-compact",
    name: "compact_cannon",
    mode: "clustered",
    startTick: 500,
    endTick: 600,
    rawEvents: 400,
    totalEvents: 20,
    explosionCount: 4,
    truncated: false,
    traceFile: "/tmp/fusetick/traces/compact.jsonl",
    explosionGroups: [],
    clusters: [
      {
        clusterId: 1,
        count: 1,
        sampleEntityId: 42,
        entityIdMin: 42,
        entityIdMax: 42,
        firstTick: 500,
        lastTick: 560,
        initialFuse: 80,
        finalFuse: 20,
        startPos: [0.5, 64, 0.5],
        startVel: [0, 0, 0],
        endPos: [320.5, 70.25, -12.5],
        endVel: [5.5, 0.1, -0.2],
        maxSpeed: 6.2,
        totalDistance: 325.0,
        tickSamples: 60,
        collisionCount: 0,
        keyCollisions: [],
        impulses: [],
      },
    ],
    warnings: [
      "1 TNT entity(ies) remained unexploded (finalFuse > 0, no remove event); may have entered unloaded chunks or require more simulation steps.",
    ],
    unexplodedEntities: [
      {
        entityId: 42,
        lastTick: 560,
        finalFuse: 20,
        pos: [320.5, 70.25, -12.5],
        vel: [5.5, 0.1, -0.2],
      },
    ],
    snapshotDiff: {
      name: "wall_target",
      dimension: "minecraft:overworld",
      totalBlocks: 200,
      changedCount: 2,
      truncated: false,
      diffs: [
        {
          x: 150,
          y: 65,
          z: 0,
          expected: "Block{minecraft:stone}",
          actual: "Block{minecraft:air}",
        },
        {
          x: 150,
          y: 66,
          z: 0,
          expected: "Block{minecraft:smooth_quartz_slab}[type=bottom,waterlogged=false]",
          actual: "Block{minecraft:air}",
        },
      ],
    },
  };

  const out = formatTraceSummary(compact);
  assert.match(out, /WARNING: 1 TNT entity\(ies\) remained unexploded/);
  assert.match(out, /UNEXPLODED \/ UNLOADED ENTITIES \(1\):/);
  assert.match(out, /TNT#42 fuse=20 lastTick=560 pos=\(320\.50000, 70\.25000, -12\.50000\)/);
  assert.match(out, /Snapshot Diff \(wall_target in minecraft:overworld\): changed=2\/200/);
  assert.match(out, /\(150, 65, 0\): Block\{minecraft:stone\} -> Block\{minecraft:air\}/);
  assert.match(out, /smooth_quartz_slab\}\[type=bottom,waterlogged=false\] -> Block\{minecraft:air\}/);
});

test("formatTraceSummary displays GT+0 relative ticks alongside 6-digit world ticks", () => {
  const sixDigit: TraceSummary = {
    runId: "20261207-210000-1-neon2_far",
    name: "neon2_far",
    mode: "clustered",
    baseTick: 795369,
    startTick: 795360,
    endTick: 795517,
    rawEvents: 800,
    totalEvents: 60,
    explosionCount: 19,
    truncated: false,
    traceFile: "/tmp/fusetick/traces/neon2_far.jsonl",
    explosionGroups: [
      { tick: 795449, relTick: 80, count: 12, firstExplosionId: 1, sampleSourceEntityId: 2, pos: [-159.5, 160.06125, -159.5], radius: 4 },
      { tick: 795482, relTick: 113, count: 6, firstExplosionId: 13, sampleSourceEntityId: 14, pos: [-159.5, 187.31, -159.5], radius: 4 },
    ],
    clusters: [
      {
        clusterId: 1,
        count: 6,
        sampleEntityId: 14,
        entityIdMin: 14,
        entityIdMax: 19,
        firstTick: 795402,
        lastTick: 795482,
        relFirstTick: 33,
        relLastTick: 113,
        initialFuse: 80,
        finalFuse: 0,
        startPos: [-159.5, 160.75, -159.5],
        startVel: [0, 0, 0],
        endPos: [-159.5, 187.24875, -159.5],
        endVel: [0, -0.06125, 0],
        maxSpeed: 1.5,
        totalDistance: 26.5,
        tickSamples: 80,
        removeReason: "DISCARDED",
        collisionCount: 0,
        keyCollisions: [],
        impulses: [
          {
            tick: 795449,
            relTick: 80,
            seq: 25,
            explosionId: 1,
            explosionCount: 12,
            dv: [0, 1.5, 0],
            velAfter: [0, 1.5, 0],
          },
        ],
      },
    ],
  };

  const out = formatTraceSummary(sixDigit);
  assert.match(out, /GT\+0=795369/);
  assert.match(out, /GT\+80 \(t=795449\) exp#1 x12/);
  assert.match(out, /GT\+113 \(t=795482\) exp#13 x6/);
  assert.match(out, /Cluster#1 \[x6 ids=#14\.\.#19\] GT\+33\.\.GT\+113 \(t=795402\.\.795482\)/);
  assert.match(out, /impulses: GT\+80\(t=795449\)\/exp#1x12/);
});
