# FuseTick（引信刻）

面向 **Minecraft 26.3（Fabric）** 红石炮与 TNT 实体物理的轨迹黑匣子、3D 弹道可视化与 AI 协同调试工具。

- **普通红石炮玩家（无需 AI）**：只装单个 `.jar` 即可使用——支持成品炮无感自动抓拍、3D 弹道叠加对比与同刻爆炸 EM 顺序浮标、准星悬停双精度 HUD 读数、`/fusetick spawn` 精确召唤与创造模式空手右键 TNT 实体编辑弹窗、炮膛快照无损防炸膛，以及 Carpet 风格可点击状态卡片与配置持久化。
- **AI 协同调试（可选）**：内置本地 `127.0.0.1` HTTP Bridge 与独立 TypeScript MCP Server，可接入 Antigravity、Claude Code、Cursor、Codex 等任意 MCP 客户端。

---

## 一、普通玩家使用指南（无需 AI / 无需 MCP）

### 1. 安装方法

- **前置环境**：Minecraft **26.3** + **Fabric Loader 0.20.1+** + **Fabric API 0.165.0+26.3** + **Java 25**（无需安装 Node.js 或任何 AI 组件）。
- **安装步骤**：从 [GitHub Releases](https://github.com/xinsen123/fusetick/releases) 下载 `fusetick-<version>.jar`，放入 `.minecraft/mods/` 目录后启动游戏即可。

### 2. 三分钟上手：成品红石炮自动录制与 3D 看轨

1. **开启自动抓拍与自动渲染**（状态会自动保存到 `<游戏目录>/fusetick/config.json`，重进存档或重启游戏均保持生效）：
   ```mcfunction
   /fusetick trace auto on
   /ftrender auto on
   ```
2. **正常拉杆开炮**：
   - 炮口生成第一颗 TNT 时会自动起录，将相邻生成间隔 `< 80 GT` 的连续波次归为同一发，全部引爆（或超出 `600 GT` 上限）后自动保存为 `auto_<时间>-auto_shot.jsonl`（默认环形保留最近 10 发，不会误删手动录制）。
   - 录制完成后，3D 视图会自动刷新渲染本次开炮轨迹，并按 TNT 出生 GT 自动分色。
3. **准星悬停读数**：
   - 将准星对准任意 3D 轨迹线或折点，准星旁会实时显示浮窗（以首个 TNT 生成刻为 `GT 0` 基准，展示相对 GT、坐标、动量/速度、引信与碰撞轴，且自动受不透明方块遮挡）。
   - 输入 `/ftrender info` 可点击切换 `brief`（简略，保留整数或 2 位小数）与 `detail`（完整 6 位双精度 + 冲量 `dv` + 世界刻）。
4. **多发弹道叠加对比**：
   ```mcfunction
   /ftrender switch <轨迹名1>
   /ftrender add <轨迹名2>
   /ftrender add <轨迹名3>
   ```
   - 加载 1 条轨迹时按**出生 GT 多色渲染**；叠加 2 条及以上时自动切换为**每条轨迹独占单色**（同时自动暂停 `auto` 防止被覆盖），便于对比落点分布与误差。
   - 输入 `/ftrender status` 查看已加载列表，可直接点击每条轨迹旁的 `[×]` 移除或点 `[Clear All]` 清空。
5. **防炸膛：炮膛快照保存与一键还原**：
   ```mcfunction
   /fusetick snapshot save cannon <x1> <y1> <z1> <x2> <y2> <z2>
   /fusetick snapshot restore cannon
   ```
   - 完整记录方块状态与容器 NBT（含发射器内 TNT 弹药），炸膛后一键无损复原并清理残留 TNT。
6. **精确召唤与创造模式右键编辑 TNT**：
   - 使用 `/fusetick spawn [count] [x y z] [vx vy vz] [fuse]`（需 OP 权限）可一次生成 1~1000 颗无随机偏移的精确参数 TNT（支持最高 `±500 b/gt` 高速弹头）。
   - 在**创造模式空手右键**准星指向的任意点燃 TNT，会直接弹出轻量化编辑窗口，实时查看与修改双精度坐标、速度（含一键清零）、引信，并支持一键作用于同位堆叠 TNT、克隆最多 128 颗同参 TNT 或直接删除（推荐配合 `/tick freeze` 精调炮口参数）。
7. **同刻爆炸 EM 顺序浮标**：
   - 当同一 GT 内出现多波次/交错爆炸（如 `A → B → A`）时，爆心上方会自动显示 3D EM 波次浮标（如 `#1,#3`、`#2`），准星悬停 HUD 也会同步展示波次序与源实体 ID 范围；可通过 `/ftrender em [on|off]` 随时开关并持久化。

### 3. 交互式状态卡片与常用命令速查

所有开关/模式类命令**不带参数直接执行**时，均会在聊天栏弹出 Carpet 风格状态卡片（展示说明、当前值、`(default)`/`(modified)` 标记及绿色可点击切换按钮），直接点击即可修改并持久化。

#### 客户端 3D 渲染命令（`/ftrender`，支持完整 Tab 补全）

| 命令 | 说明 |
| --- | --- |
| `/ftrender` / `/ftrender status` | 查看当前渲染设置（可点击切换）与已加载轨迹列表 |
| `/ftrender switch <target> [tick\|axis]` | 切换渲染单条记录（支持 `latest`、预设名或文件名；自动暂停 `auto`） |
| `/ftrender add <target>` | 叠加一条轨迹进行多发对比（2 条及以上自动单色区分） |
| `/ftrender delete <loaded\|all>` | 移除指定已加载轨迹（剩 1 条时自动恢复出生 GT 多色） |
| `/ftrender clear` | 清空当前渲染的全部 3D 轨迹 |
| `/ftrender auto [on\|off]` | 无参查看状态卡；开启后自动追踪并刷新最新录制的轨迹 |
| `/ftrender mode [tick\|axis]` | 无参查看状态卡；切换逐刻直线（`tick`）或轴向碰撞分解（`axis`）视图 |
| `/ftrender info [brief\|detail]` | 无参查看状态卡；切换准星悬停 HUD 信息详略 |
| `/ftrender em [on\|off]` | 无参查看状态卡；开关 3D 爆心上方的同刻爆炸 EM 顺序浮标 |

#### 服务端录制、快照与齐射命令（`/fusetick`）

| 命令 | 说明 |
| --- | --- |
| `/fusetick` / `/fusetick status` | 查看运行概览、当前录制会话与快照数量 |
| `/fusetick trace auto [on\|off]` | 无参查看状态卡；开关成品炮无感自动抓拍 |
| `/fusetick trace auto config [maxKeep waveGapGt maxDurationGt [quietPreGt]]` | 无参查看当前抓拍参数卡（默认 `10 / 80 / 600 / 20`），带参修改并持久化 |
| `/fusetick trace start [name] [clustered\|full]` | 手动开始黑匣子录制（适合单次精确采样） |
| `/fusetick trace stop` / `/fusetick trace status` | 停止录制（聊天栏附 `[Render]` 一键渲染按钮）或查看录制状态 |
| `/fusetick snapshot save <name> <from> <to>` | 保存炮膛区域方块与容器 NBT 快照 |
| `/fusetick snapshot restore\|delete\|list [name\|all]` | 无损还原、删除或列出已保存快照 |
| `/fusetick salvo run <name> [realtime\|sprint]` | 复现已保存的多波次 TNT 齐射预设（另有 `list` / `delete`） |
| `/fusetick scan <from> <to>` | 统计选区内非空气与空气方块数量 |
| `/fusetick spawn [count] [x y z] [vx vy vz] [fuse]` | 精确召唤无随机初速的 TNT（需 OP 权限，支持 1~1000 颗、速度 `±500 b/gt`） |

### 4. 本地数据与配置文件位置

所有数据均保存在 `<游戏目录>/fusetick/` 下：
- `config.json`：渲染开关与自动抓拍参数持久化文件
- `traces/*.jsonl`：双精度 TNT 物理轨迹记录（纯文本 JSONL，可用任意脚本做二次分析）
- `salvos/*.json`：齐射预设文件

> 说明：仅单人或手动使用时，内置本地 HTTP Bridge 只绑定本机回环地址 `127.0.0.1` 且带随机 Token，不对外网开放，不影响正常游玩。

---

## 二、AI / MCP 协同开发指南（可选进阶）

### 架构总览（两层解耦，便于分发与接入任意 Agent）

- **`mod/`（Fabric 26.3 / Java 25）**：打包为单一轻量 `.jar`（零第三方胖依赖），提供：
  - **纯 TNT 逐刻/亚刻物理黑匣子**：通过 `PrimedTntMixin`、`EntityPhysicsMixin`、`ServerExplosionMixin` 记录完整 IEEE-754 双精度 `spawn` / `tick_pre` / `move`（含 `hitX/Y/Z` 碰撞轴与 `onGround`）/ `explosion` / `impulse`（同刻精确 `dv` 与爆炸栈隔离 `explosionId`）/ `remove`，后台单线程异步落盘至 JSONL。
  - **炮膛 3D 空间扫描与无损快照复原**：导出非空气方块与完整状态属性（`facing`/`half`/`waterlogged`/`powered` 等）；保存与恢复方块 + `BlockEntity` NBT（如发射器内 TNT 弹药）。
  - **确定性炮口模拟闭环**：按精确坐标/初速/引信批量召唤 TNT 阵型，联动原生 `ServerTickRateManager` 异步步进 `N` 刻并直接回传结构化物理摘要。
  - **本地 HTTP JSON Bridge**：仅监听 `127.0.0.1`（默认端口 `26380`，冲突自动回退随机端口）+ 256-bit 随机 Bearer Token，自动写入含 `pid` 的 `bridge.json` 供外部 Agent 发现，停服时确定性释放端口与文件。
- **`mcp/`（TypeScript MCP Server）**：标准 `stdio` MCP 代理，把本地 HTTP Bridge 翻译为 14 个面向 LLM 优化的 MCP 工具（报告原生附带以首个 TNT 生成为基准的 `GT+0` 相对刻与完整双精度坐标），支持 Antigravity、Claude Code、Cursor、Codex 等任意 MCP 客户端即插即用。
- **`scripts/dev-client.ps1`**：完全隔离的 26.3 客户端启动脚本，不修改主 `.minecraft` 目录，仅同步 `carpet` / `carpet-tis-addition`（可选 `sodium` / `worldedit` / `litematica`）到 `mod/run/mods/`。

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

### 3. HTTP Bridge 摘要契约与同刻 `waves` 顺序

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

## 三、从源码构建与测试

```powershell
# 构建 Fabric Mod + 运行 JUnit 5 单测（需要 Java 25）
$env:JAVA_HOME = "$env:APPDATA\.hmcl\java\windows-x86_64\mojang-java-runtime-epsilon"
cd mod; .\gradlew.bat build --no-daemon

# 构建并测试 TypeScript MCP Server
cd mcp; npm.cmd test
```
