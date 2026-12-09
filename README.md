# FuseTick（引信刻）

面向 **Minecraft 26.3（Fabric）** 红石炮与 TNT 实体物理的 AI 协同开发与调试工具链。

## 架构总览（两层解耦，便于分发与接入任意 Agent）

- **`mod/`（Fabric 26.3 / Java 25）**：打包为单一轻量 `.jar`（零第三方胖依赖），提供：
  - **纯 TNT 逐刻/亚刻物理黑匣子**：通过 `PrimedTntMixin`、`EntityPhysicsMixin`、`ServerExplosionMixin` 记录完整 IEEE-754 双精度 `spawn` / `tick_pre` / `move`（含 `hitX/Y/Z` 碰撞轴与 `onGround`）/ `explosion` / `impulse`（同刻精确 `dv` 与爆炸栈隔离 `explosionId`）/ `remove`，后台单线程异步落盘至 JSONL。
  - **炮膛 3D 空间扫描与无损快照复原**：导出非空气方块与完整状态属性（`facing`/`half`/`waterlogged`/`powered` 等）；保存与恢复方块 + `BlockEntity` NBT（如发射器内 TNT 弹药）。
  - **确定性炮口模拟闭环**：按精确坐标/初速/引信批量召唤 TNT 阵型，联动原生 `ServerTickRateManager` 异步步进 `N` 刻并直接回传结构化物理摘要。
  - **本地 HTTP JSON Bridge**：仅监听 `127.0.0.1`（默认端口 `26380`，冲突自动回退随机端口）+ 256-bit 随机 Bearer Token，自动写入含 `pid` 的 `bridge.json` 供外部 Agent 发现，停服时确定性释放端口与文件。
- **`mcp/`（TypeScript MCP Server）**：标准 `stdio` MCP 代理，把本地 HTTP Bridge 翻译为 14 个面向 LLM 优化的 MCP 工具（报告原生附带以首个 TNT 生成为基准的 `GT+0` 相对刻与完整双精度坐标），支持 Antigravity、Claude Code、Cursor、Codex 等任意 MCP 客户端即插即用。
- **`scripts/dev-client.ps1`**：完全隔离的 26.3 客户端启动脚本，不修改主 `.minecraft` 目录，仅同步 `carpet` / `carpet-tis-addition`（可选 `sodium` / `worldedit` / `litematica`）到 `mod/run/mods/`。

---

## 快速上手

### 1. 启动隔离的 26.3 完整客户端（含画面 + Carpet）

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\dev-client.ps1 -IncludeSodium
```

> 进入任意单人存档后，日志会出现 `FuseTick HTTP bridge listening on http://127.0.0.1:26380`，并在 `%USERPROFILE%\.fusetick\bridge.json` 自动生成连接凭证。

### 2. 接入任意支持 MCP 的 Agent

在你的 MCP 客户端配置中添加：

```json
{
  "mcpServers": {
    "fusetick": {
      "command": "node",
      "args": ["<path-to-fusetick>/mcp/dist/index.js"]
    }
  }
}
```

### 3. 游戏内手动命令

- `/fusetick status`：查看 HTTP 桥状态、当前录制会话与已存快照数
- `/fusetick trace start [name] [clustered|full]` / `/fusetick trace stop` / `/fusetick trace status`：手动开始、停止或查看当前黑匣子录制（受单段最长 GT 硬上限保护，超时自动截断落盘）
- `/fusetick trace auto [on|off]` / `/fusetick trace auto config <maxKeep> <waveGapGt> <maxDurationGt> [quietPreGt]`：成品红石炮无感自动抓拍（默认前置静默 `20 GT` 后捕获首个 TNT 自动起录，将相邻生成间隔 `< 80 GT` 的连续波次归为一炮，满 `80 GT` 且活跃 TNT 全部引爆或超出 `600 GT` 硬上限自动结单落盘，仅对 `auto_shot` 环形覆写保留最近 `10` 条，不误删手动与预设轨迹）
- `/fusetick snapshot save <name> <x1> <y1> <z1> <x2> <y2> <z2>`：保存炮膛方块与发射器 NBT 快照
- `/fusetick snapshot restore <name>` / `/fusetick snapshot delete <name|all>` / `/fusetick snapshot list`：无损还原、删除或列出炮膛快照
- `/fusetick salvo run <name> [realtime|sprint]` / `/fusetick salvo list` / `/fusetick salvo delete <name|all>`：运行、列出或删除已保存的多波次 TNT 齐射预设（支持动态 Tab 补全）
- `/fusetick scan <x1> <y1> <z1> <x2> <y2> <z2>`：统计区域内非空气方块数
- **客户端 3D 轨迹渲染（`/ftrender`，共 8 个精简子命令，完整支持 Tab 动态补全）**：
  - `/ftrender switch <target> [tick|axis]`：清空并切换渲染单条记录（自动关闭 `auto` 防刷新覆盖；单记录按生成 GT 与簇分工分配多色，共轨伴飞段优先显示先生成的轨迹）
  - `/ftrender add <target>`：叠加加载多条记录（自动关闭 `auto`；同时存在 2 条及以上记录时自动切换为「每条记录独占单色」）
  - `/ftrender delete <loaded|all>`：移除指定已加载记录（剩 1 条时自动回切 GT 分簇多色模式）
  - `/ftrender info [brief|detail]`：切换准星悬停 HUD 信息详略（`brief` 默认精简保留整数或最多 2 位小数；`detail` 展示完整 6 位双精度坐标、动量/速度、引信、累计位移、冲量 `dv`、碰撞轴与世界刻；自动受不透明方块遮挡）
  - `/ftrender mode <tick|axis>`：切换逐 GT 折线视图 / 轴向碰撞分解（先 Y 后 X/Z）视图
  - `/ftrender auto [on|off]` / `/ftrender status` / `/ftrender clear`：无参一键切换或显式开关自动追踪、查看当前图层配色列表与清空渲染
  - **准星悬停识别（相对 `GT 0` 基准）**：准星移至任意 3D 轨迹线或标记点上时，自动以首个 TNT 生成时刻为 `GT 0`，在轨迹点旁与准星右侧双列对齐战术浮窗中显示所属记录名、簇分工、相对 GT、位置与动量信息
- **HTTP Bridge 摘要契约与同刻 `waves` 顺序**：
  - `/simulate/salvo` 与 `/salvos/run` 直接返回 `TraceSummary`（含 `explosionGroups`、`explosionTicks` 同刻 `maxChainSpread`、`clusters[].impulses[].explosionGroupId` 及 `unexplodedEntities[].chunkPos`）；`/simulate/batch` 在 `results[i].summary` 中返回同构的 `TraceSummary` 并附带 `index/name/status/error`。
  - 同一 `delay` 刻内的多个 `waves` 严格按数组下标顺序生成并分配递增 `entityId`，在原版 `ServerLevel.tick()` 中按该实体顺序依次移动与结算爆炸。

### 4. MCP 工具一览（共 14 个）

| 工具名 | 用途 |
| --- | --- |
| `fusetick_status` | 检查游戏连接、MC 版本、tick 冻结状态、最近录制与已存快照 |
| `fusetick_scan_blocks` | 导出炮膛 AABB 内 3D 非空气方块与属性状态 |
| `fusetick_apply_blocks` | 静默批量填充 AABB 区域（`fillBoxes`）与单点放置方块（`blocks`，支持 `pos:[x,y,z]` 或 `x/y/z` 及容器自动装填 TNT） |
| `fusetick_snapshot_save` | 保存测试区方块 + BlockEntity NBT 快照 |
| `fusetick_snapshot_restore` | 无损还原测试区并清理残留 TNT |
| `fusetick_snapshot_diff` | 对比当前世界方块与已保存快照，检查炮膛是否被炸损（零战损校验） |
| `fusetick_snapshot_delete` | 删除指定快照或清空全部内存快照槽位 |
| `fusetick_simulate_tnt_salvo` | 精确召唤多波次 TNT 阵型，支持 `step` / `sprint`（极速扫参）/ `realtime`（实景慢放）并返回带 `GT+0` 相对刻的聚类物理摘要 |
| `fusetick_simulate_batch` | 单次请求顺序执行最多 50 轮齐射参数扫描并返回聚合摘要 |
| `fusetick_salvo_preset` | 列出、保存或触发持久化齐射预设（`fusetick/salvos/<name>.json`） |
| `fusetick_trace_control` | 手动启停录制（适合真实红石电路拉杆点火测试） |
| `fusetick_get_trace` | 按 `runId`、`entityId`、`tickFrom/To`、`types` 过滤查询完整双精度 JSONL 明细 |
| `fusetick_run_command` | 在游戏服务端主线程执行单条命令（如 `/fill`、`/setblock`、`/tick`、`/carpet`） |
| `fusetick_run_commands_batch` | 在单次主线程提交内顺序批量执行最多 200 条服务端命令 |

---

## 构建与测试

```powershell
# 构建 Fabric Mod + 运行 JUnit 5 单测（需要 Java 25）
$env:JAVA_HOME = "$env:APPDATA\.hmcl\java\windows-x86_64\mojang-java-runtime-epsilon"
cd mod; .\gradlew.bat build --no-daemon

# 构建并测试 TypeScript MCP Server
cd mcp; npm.cmd test
```
