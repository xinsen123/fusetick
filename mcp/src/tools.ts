import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import { FuseTickClient } from "./client.js";
import { formatTraceSummary, type TraceSummary } from "./summarize.js";

const Vec3Schema = z.tuple([z.number(), z.number(), z.number()]);
const IntVec3Schema = z.tuple([z.number().int(), z.number().int(), z.number().int()]);

const WaveSpecSchema = z
  .object({
    delay: z.number().int().min(0).max(1200).optional().default(0).describe("Delay in game ticks from t=0"),
    pos: Vec3Schema.optional().describe("[x, y, z] spawn position"),
    vel: Vec3Schema.optional().describe("[vx, vy, vz] initial velocity"),
    x: z.number().optional(),
    y: z.number().optional(),
    z: z.number().optional(),
    vx: z.number().optional().default(0),
    vy: z.number().optional().default(0),
    vz: z.number().optional().default(0),
    fuse: z.number().int().min(0).max(1200).optional().default(80),
    count: z.number().int().min(1).max(2000).optional().default(1).describe("Number of identical TNTs in this wave"),
  })
  .refine(
    (w) => Array.isArray(w.pos) || (typeof w.x === "number" && typeof w.y === "number" && typeof w.z === "number"),
    { message: "Each wave must specify either pos:[x,y,z] or explicit x, y, z coordinates" },
  );

const SalvoRequestSchema = z.object({
  name: z.string().optional().default("salvo"),
  mode: z
    .enum(["clustered", "full"])
    .optional()
    .default("clustered")
    .describe("clustered (default) folds identical TNT states & same-origin impulses; full logs every entity separately"),
  stepMode: z
    .enum(["step", "sprint", "realtime"])
    .optional()
    .default("step")
    .describe(
      "step (default) fast-steps frozen ticks; sprint runs uncapped CPU tick sprint (fastest for batch sweeps); realtime plays live at 20 TPS for visual observation",
    ),
  dimension: z.string().optional(),
  snapshotName: z.string().optional().describe("Optional saved snapshot to restore before/after"),
  diffSnapshot: z
    .string()
    .min(1)
    .max(48)
    .optional()
    .describe("Optional saved snapshot name to diff against after simulation (before restoreAfter)"),
  detail: z
    .enum(["compact", "full"])
    .optional()
    .default("compact")
    .describe("Response detail level: compact (default) omits per-entity map; full returns complete TraceSummary"),
  restoreBefore: z.boolean().optional().default(false),
  restoreAfter: z.boolean().optional().default(false),
  trackOnlySalvoEntities: z
    .boolean()
    .optional()
    .default(true)
    .describe(
      "Track only TNT entities spawned by this salvo (default true, isolating stray loaded ghost TNTs from clusters/unexplodedEntities)",
    ),
  clearAllTnt: z
    .boolean()
    .optional()
    .default(false)
    .describe("Discard all loaded PrimedTnt entities in the dimension before starting the salvo"),
  clearTntBox: z
    .object({ min: Vec3Schema, max: Vec3Schema })
    .optional()
    .describe("Optional AABB to remove existing PrimedTnt before spawning"),
  waves: z
    .array(WaveSpecSchema)
    .optional()
    .describe(
      "Multi-wave TNT spawn list supporting delay GT and count. Within the same delay tick, waves spawn strictly in array index order with ascending entity IDs and tick/detonate in that same vanilla entity order.",
    ),
  tnts: z
    .array(
      z.object({
        delay: z.number().int().min(0).max(1200).optional().default(0),
        x: z.number(),
        y: z.number(),
        z: z.number(),
        vx: z.number().optional().default(0),
        vy: z.number().optional().default(0),
        vz: z.number().optional().default(0),
        fuse: z.number().int().min(0).max(1200).optional().default(80),
        count: z.number().int().min(1).max(2000).optional().default(1),
      }),
    )
    .optional(),
  steps: z
    .number()
    .int()
    .min(1)
    .max(1200)
    .optional()
    .describe("Simulation ticks to run; omit to auto-compute max(85, delay + fuse + 5) on the server"),
  freezeAfter: z.boolean().optional().default(true),
});

export function registerTools(server: McpServer, client: FuseTickClient): void {
  server.tool(
    "fusetick_status",
    "Check Minecraft 26.3 FuseTick bridge health, current world, tick freeze state, active trace session, and saved snapshots.",
    {},
    async () => {
      const data = await client.request<Record<string, unknown>>("GET", "/health");
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );

  server.tool(
    "fusetick_scan_blocks",
    "Export compact 3D non-air block structure (including block states like facing, half, waterlogged, powered, open) inside an AABB so the AI can accurately understand cannon chamber geometry.",
    {
      min: IntVec3Schema.describe("Minimum [x, y, z] block coordinate"),
      max: IntVec3Schema.describe("Maximum [x, y, z] block coordinate"),
      dimension: z.string().optional().describe("Dimension ID, default minecraft:overworld"),
      includeAir: z.boolean().optional().describe("Include air blocks (default false)"),
    },
    async (args) => {
      const data = await client.request<Record<string, unknown>>("POST", "/blocks/scan", args);
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );

  server.tool(
    "fusetick_snapshot_save",
    "Save a named snapshot of blocks and BlockEntity NBT (e.g. dispenser TNT contents) within an AABB before testing a cannon.",
    {
      name: z.string().min(1).max(48).describe("Snapshot name"),
      min: IntVec3Schema,
      max: IntVec3Schema,
      dimension: z.string().optional(),
    },
    async (args) => {
      const data = await client.request<Record<string, unknown>>("POST", "/snapshot/save", args);
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );

  server.tool(
    "fusetick_snapshot_restore",
    "Restore a previously saved block+BlockEntity snapshot and optionally clear residual PrimedTnt entities in the region.",
    {
      name: z.string().min(1).max(48).describe("Snapshot name"),
      clearTnt: z.boolean().optional().default(true),
    },
    async (args) => {
      const data = await client.request<Record<string, unknown>>("POST", "/snapshot/restore", args);
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );

  server.tool(
    "fusetick_snapshot_diff",
    "Compare current world BlockStates against a saved snapshot and return changed block coordinates with expected/actual state strings.",
    {
      name: z.string().min(1).max(48).describe("Snapshot name"),
      maxDiffs: z.number().int().min(1).max(512).optional().default(64),
    },
    async (args) => {
      const data = await client.request<Record<string, unknown>>("POST", "/snapshot/diff", args);
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );

  server.tool(
    "fusetick_snapshot_delete",
    "Delete a named snapshot or clear all in-memory snapshots (up to 16 slots).",
    {
      name: z.string().min(1).max(48).optional().describe("Snapshot name to delete"),
      all: z.boolean().optional().default(false).describe("Set true to clear all saved snapshots"),
    },
    async (args) => {
      if (!args.all && (!args.name || args.name.trim().length === 0)) {
        throw new Error("Provide either 'name' or 'all: true'");
      }
      const data = await client.request<Record<string, unknown>>("POST", "/snapshot/delete", args);
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );

  server.tool(
    "fusetick_apply_blocks",
    "Silently fill AABB regions (fillBoxes, up to 65536 total blocks) and/or place up to 4096 individual blocks (blocks) without neighbor updates by default, and optionally fill placed Containers with 64x TNT.",
    {
      dimension: z.string().optional().describe("Dimension ID, default minecraft:overworld"),
      updateNeighbors: z
        .boolean()
        .optional()
        .default(false)
        .describe("Trigger neighbor updates (default false for silent placement)"),
      fillBoxes: z
        .array(
          z.object({
            min: IntVec3Schema.describe("Minimum [x, y, z] block coordinate"),
            max: IntVec3Schema.describe("Maximum [x, y, z] block coordinate"),
            block: z
              .string()
              .min(1)
              .describe("Block state string, e.g. minecraft:air or minecraft:obsidian"),
          }),
        )
        .optional()
        .describe("Optional list of AABB boxes to fill first (total volume <= 65536)"),
      blocks: z
        .array(
          z
            .object({
              pos: IntVec3Schema.optional().describe("Optional [x, y, z] integer coordinate shorthand"),
              x: z.number().int().optional(),
              y: z.number().int().optional(),
              z: z.number().int().optional(),
              block: z
                .string()
                .min(1)
                .describe("Block state string, e.g. minecraft:smooth_quartz_slab[type=bottom]"),
              fillTnt: z
                .boolean()
                .optional()
                .default(false)
                .describe("If true and block entity is a Container, fill every slot with 64x TNT"),
            })
            .refine(
              (b) =>
                Array.isArray(b.pos) ||
                (typeof b.x === "number" && typeof b.y === "number" && typeof b.z === "number"),
              { message: "Each block placement requires pos:[x,y,z] or explicit x, y, z" },
            ),
        )
        .min(1)
        .max(4096)
        .optional()
        .describe("Optional individual block placements executed after fillBoxes (1..4096)"),
    },
    async (args) => {
      const hasFillBoxes = Array.isArray(args.fillBoxes) && args.fillBoxes.length > 0;
      const hasBlocks = Array.isArray(args.blocks) && args.blocks.length > 0;
      if (!hasFillBoxes && !hasBlocks) {
        throw new Error("At least one of 'fillBoxes' or 'blocks' must be non-empty");
      }
      const data = await client.request<Record<string, unknown>>("POST", "/blocks/apply", args, 60_000);
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );

  server.tool(
    "fusetick_simulate_tnt_salvo",
    "Spawn multi-wave PrimedTnt arrays (exact double pos/vel/fuse, delay GT, count), step or play realtime under blackbox recording, optionally restore snapshots before/after, and return the clustered physics summary plus JSONL path.",
    SalvoRequestSchema.shape,
    async (args) => {
      const estSteps = args.steps ?? 200;
      const timeoutMs = Math.max(30_000, estSteps * 150 + 15_000);
      const summary = await client.request<TraceSummary>("POST", "/simulate/salvo", args, timeoutMs);
      const report = formatTraceSummary(summary);
      return { content: [{ type: "text", text: report }] };
    },
  );

  server.tool(
    "fusetick_simulate_batch",
    "Run a sequential batch parameter sweep of up to 50 salvo simulations and return aggregated summaries.",
    {
      runs: z.array(SalvoRequestSchema).min(1).max(50).describe("Batch of salvo requests (1..50)"),
      stopOnError: z.boolean().optional().default(false),
      detail: z.enum(["compact", "full"]).optional().default("compact"),
    },
    async (args) => {
      const totalSteps = args.runs.reduce((acc, r) => acc + (r.steps ?? 200), 0);
      const timeoutMs = Math.max(60_000, totalSteps * 150 + 30_000);
      const res = await client.request<{
        totalRuns: number;
        succeeded: number;
        failed: number;
        results: Array<{
          index: number;
          name: string;
          status: string;
          summary?: TraceSummary;
          error?: string;
        }>;
      }>("POST", "/simulate/batch", args, timeoutMs);

      const lines: string[] = [
        `Batch Simulation: total=${res.totalRuns}, succeeded=${res.succeeded}, failed=${res.failed}`,
      ];
      for (const item of res.results) {
        lines.push("");
        lines.push(`--- Run [${item.index}] ${item.name}: ${item.status} ---`);
        if (item.status === "ok" && item.summary) {
          lines.push(formatTraceSummary(item.summary));
        } else if (item.error) {
          lines.push(`Error: ${item.error}`);
        }
      }
      return { content: [{ type: "text", text: lines.join("\n") }] };
    },
  );

  server.tool(
    "fusetick_salvo_preset",
    "List, save, or run named multi-wave salvo presets stored in fusetick/salvos/<name>.json. Saved presets can also be triggered by a single in-game command block: /fusetick salvo run <name>.",
    {
      action: z.enum(["list", "save", "run"]),
      name: z.string().min(1).max(48).optional(),
      stepMode: z.enum(["step", "sprint", "realtime"]).optional(),
      detail: z.enum(["compact", "full"]).optional(),
      request: SalvoRequestSchema.optional().describe("Required when action='save'"),
    },
    async (args) => {
      if (args.action === "list") {
        const res = await client.request<Record<string, unknown>>("GET", "/salvos");
        return { content: [{ type: "text", text: JSON.stringify(res, null, 2) }] };
      }
      if (args.action === "save") {
        const res = await client.request<Record<string, unknown>>("POST", "/salvos/save", {
          name: args.name,
          request: args.request,
        });
        return { content: [{ type: "text", text: JSON.stringify(res, null, 2) }] };
      }
      const summary = await client.request<TraceSummary>(
        "POST",
        "/salvos/run",
        { name: args.name, stepMode: args.stepMode, detail: args.detail },
        120_000,
      );
      return { content: [{ type: "text", text: formatTraceSummary(summary) }] };
    },
  );

  server.tool(
    "fusetick_trace_control",
    "Manually start or stop TNT blackbox recording (useful when firing a real redstone cannon via lever/button instead of synthetic salvo spawning).",
    {
      action: z.enum(["start", "stop"]),
      name: z.string().optional().default("manual"),
      mode: z.enum(["clustered", "full"]).optional().default("clustered"),
      detail: z.enum(["compact", "full"]).optional().default("compact"),
    },
    async (args) => {
      if (args.action === "start") {
        const res = await client.request<Record<string, unknown>>("POST", "/trace/start", {
          name: args.name,
          mode: args.mode,
        });
        return { content: [{ type: "text", text: JSON.stringify(res, null, 2) }] };
      }
      const summary = await client.request<TraceSummary>("POST", "/trace/stop", { detail: args.detail });
      return { content: [{ type: "text", text: formatTraceSummary(summary) }] };
    },
  );

  server.tool(
    "fusetick_get_trace",
    "Query filtered full-precision JSONL events from a recorded runId by entityId, tick range, and event types (spawn, tick_pre, move, explosion, impulse, remove).",
    {
      runId: z.string().min(1),
      entityId: z.number().int().optional(),
      tickFrom: z.number().int().optional(),
      tickTo: z.number().int().optional(),
      types: z.array(z.string()).optional(),
      limit: z.number().int().min(1).max(5000).optional().default(300),
    },
    async (args) => {
      const qs = new URLSearchParams();
      if (args.entityId !== undefined) qs.set("entityId", String(args.entityId));
      if (args.tickFrom !== undefined) qs.set("tickFrom", String(args.tickFrom));
      if (args.tickTo !== undefined) qs.set("tickTo", String(args.tickTo));
      if (args.types && args.types.length > 0) qs.set("types", args.types.join(","));
      qs.set("limit", String(args.limit));
      const data = await client.request<Record<string, unknown>>(
        "GET",
        `/trace/${encodeURIComponent(args.runId)}?${qs.toString()}`,
      );
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );

  server.tool(
    "fusetick_run_command",
    "Execute a Minecraft server command on the main thread (e.g. /fill, /setblock, /tick freeze, /carpet) and return command feedback.",
    {
      command: z.string().min(1).describe("Command without or with leading slash"),
    },
    async (args) => {
      const data = await client.request<Record<string, unknown>>("POST", "/command", args);
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );

  server.tool(
    "fusetick_run_commands_batch",
    "Execute up to 200 Minecraft server commands sequentially on the main thread in a single server.submit() call.",
    {
      commands: z.array(z.string().min(1)).min(1).max(200).describe("Commands to run sequentially"),
    },
    async (args) => {
      const data = await client.request<Record<string, unknown>>("POST", "/commands/batch", args, 60_000);
      return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
    },
  );
}
