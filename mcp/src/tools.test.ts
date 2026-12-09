import test from "node:test";
import assert from "node:assert/strict";
import { z } from "zod";
import type { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { registerTools } from "./tools.js";
import type { FuseTickClient } from "./client.js";

interface CapturedTool {
  shape: z.ZodRawShape;
  handler: (args: Record<string, unknown>) => Promise<unknown>;
}

function setupCapturedTools() {
  const tools = new Map<string, CapturedTool>();
  const calls: Array<{ method: string; endpoint: string; body: unknown }> = [];

  const fakeServer = {
    tool(
      name: string,
      _description: string,
      shape: z.ZodRawShape,
      handler: (args: Record<string, unknown>) => Promise<unknown>,
    ) {
      tools.set(name, { shape, handler });
    },
  } as unknown as McpServer;

  const fakeClient = {
    async request(method: "GET" | "POST", endpoint: string, body?: unknown) {
      calls.push({ method, endpoint, body });
      if (endpoint === "/simulate/salvo" || endpoint === "/salvos/run") {
        return {
          runId: "20261205-1-test",
          name: "test",
          startTick: 100,
          endTick: 180,
          totalEvents: 1,
          explosionCount: 0,
          truncated: false,
          traceFile: "test.jsonl",
        };
      }
      return { ok: true };
    },
  } as unknown as FuseTickClient;

  registerTools(fakeServer, fakeClient);
  return { tools, calls };
}

test("fusetick_simulate_tnt_salvo supports sprint mode, trackOnlySalvoEntities, and clearAllTnt", async () => {
  const { tools, calls } = setupCapturedTools();
  const salvoTool = tools.get("fusetick_simulate_tnt_salvo");
  assert.ok(salvoTool);

  const schema = z.object(salvoTool.shape);
  const parsed = schema.parse({
    stepMode: "sprint",
    waves: [{ pos: [0.5, 64, 0.5], count: 4 }],
  });
  assert.equal(parsed.stepMode, "sprint");
  assert.equal(parsed.trackOnlySalvoEntities, true);
  assert.equal(parsed.clearAllTnt, false);

  assert.throws(() => schema.parse({ stepMode: "turbo" }));

  await salvoTool.handler(parsed as unknown as Record<string, unknown>);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].endpoint, "/simulate/salvo");
  assert.deepEqual((calls[0].body as { stepMode: string }).stepMode, "sprint");
});

test("fusetick_salvo_preset accepts sprint stepMode", () => {
  const { tools } = setupCapturedTools();
  const presetTool = tools.get("fusetick_salvo_preset");
  assert.ok(presetTool);

  const parsed = z.object(presetTool.shape).parse({
    action: "run",
    name: "my_cannon",
    stepMode: "sprint",
  });
  assert.equal(parsed.stepMode, "sprint");
});

test("fusetick_apply_blocks supports fillBoxes alone, blocks optional, and rejects empty both", async () => {
  const { tools, calls } = setupCapturedTools();
  const applyTool = tools.get("fusetick_apply_blocks");
  assert.ok(applyTool);

  const schema = z.object(applyTool.shape);

  const fillOnly = schema.parse({
    fillBoxes: [{ min: [0, 64, 0], max: [10, 70, 10], block: "minecraft:air" }],
  });
  await applyTool.handler(fillOnly as unknown as Record<string, unknown>);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].endpoint, "/blocks/apply");

  const emptyBoth = schema.parse({});
  await assert.rejects(
    () => applyTool.handler(emptyBoth as unknown as Record<string, unknown>),
    /fillBoxes.*blocks/,
  );

  // Supports pos:[x,y,z] shorthand on blocks and snapshot_delete tool
  const posShorthand = schema.parse({
    blocks: [{ pos: [-96, 160, 80], block: "minecraft:obsidian" }],
  });
  assert.equal(posShorthand.blocks?.[0].pos?.[0], -96);

  const deleteTool = tools.get("fusetick_snapshot_delete");
  assert.ok(deleteTool);
  await deleteTool.handler({ name: "old_snap", all: false });
  assert.equal(calls.at(-1)?.endpoint, "/snapshot/delete");
});
