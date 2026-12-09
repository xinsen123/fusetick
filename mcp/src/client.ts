import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export interface BridgeConfig {
  host: string;
  port: number;
  token: string;
  pid?: number;
  mcVersion?: string;
  startedAt?: string;
}

export class BridgeHttpError extends Error {
  constructor(
    public readonly status: number,
    public readonly body: string,
  ) {
    super(`FuseTick bridge HTTP ${status}: ${body}`);
    this.name = "BridgeHttpError";
  }
}

export function resolveBridgeFilePath(): string {
  const fromEnv = process.env.FUSETICK_BRIDGE_FILE;
  if (fromEnv && fs.existsSync(fromEnv)) {
    return fromEnv;
  }
  const userHomePath = path.join(os.homedir(), ".fusetick", "bridge.json");
  if (fs.existsSync(userHomePath)) {
    return userHomePath;
  }
  const localRunPath = path.resolve(process.cwd(), "mod", "run", "fusetick", "bridge.json");
  if (fs.existsSync(localRunPath)) {
    return localRunPath;
  }
  throw new Error(
    `FuseTick bridge.json not found. Start Minecraft 26.3 with FuseTick and enter a world, or set FUSETICK_BRIDGE_FILE. Checked: ${[
      fromEnv,
      userHomePath,
      localRunPath,
    ]
      .filter(Boolean)
      .join(", ")}`,
  );
}

export function loadBridgeConfig(): BridgeConfig {
  const filePath = resolveBridgeFilePath();
  const raw = fs.readFileSync(filePath, "utf-8");
  const parsed = JSON.parse(raw) as Partial<BridgeConfig>;
  if (!parsed.host || !parsed.port || !parsed.token) {
    throw new Error(`Invalid bridge.json at ${filePath}: missing host/port/token`);
  }
  return {
    host: parsed.host,
    port: parsed.port,
    token: parsed.token,
    pid: parsed.pid,
    mcVersion: parsed.mcVersion,
    startedAt: parsed.startedAt,
  };
}

export class FuseTickClient {
  async request<T>(
    method: "GET" | "POST",
    endpoint: string,
    body?: unknown,
    timeoutMs = 30_000,
  ): Promise<T> {
    const cfg = loadBridgeConfig();
    const url = `http://${cfg.host}:${cfg.port}${endpoint}`;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const res = await fetch(url, {
        method,
        headers: {
          Authorization: `Bearer ${cfg.token}`,
          ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
        },
        body: body !== undefined ? JSON.stringify(body) : undefined,
        signal: controller.signal,
      });
      const text = await res.text();
      if (!res.ok) {
        throw new BridgeHttpError(res.status, text);
      }
      return text ? (JSON.parse(text) as T) : ({} as T);
    } catch (err) {
      if (err instanceof BridgeHttpError) throw err;
      throw new Error(
        `Failed to reach FuseTick HTTP bridge at ${url}. Is Minecraft running and inside a world? Cause: ${
          err instanceof Error ? err.message : String(err)
        }`,
      );
    } finally {
      clearTimeout(timer);
    }
  }
}
