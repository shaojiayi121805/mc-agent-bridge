# 模型工作台与连接器（Workbench）

> 方向：模组本体不再把具体战斗/建造战术写死成 Java 模块，而是提供稳定的“底座”：
> 工作区 + 受限 Lua 运行时 + 能力桥 + 任务日志 + HTTP/MCP 接口，由模型现场写 Lua 代码来适配具体任务。
> 旧战斗/军团/Agent 模块与本地小模型接入已移除；模型侧只保留一个 OpenAI 兼容云端 API。

## 目录与入口

- 工作区：`<存档>/mc-agent/workbench/`
  - `scripts/`：模型写的脚本（允许 `.lua` / `.json` / `.md` / `.txt`，单文件 ≤ 256 KB）
  - `logs/<jobId>.json`：每次运行的完整日志
  - `runs.jsonl`：运行摘要
  - `.backup/`：覆盖保存时自动保留的旧版本
- HTTP：默认 `http://127.0.0.1:25599`
- MCP：`POST /mcp`（JSON-RPC 2.0），新增 `mc_workbench_*` 工具
- 内置 agent：系统提示已改为优先使用工作台写 Lua 适配

## HTTP 接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/workbench/status` | 工作台状态、脚本数量、运行中任务 |
| GET | `/workbench/guide` | 给模型看的完整使用说明 |
| GET | `/workbench/files` | 列出脚本 |
| GET | `/workbench/file?path=main.lua` | 读取脚本 |
| POST | `/workbench/file` 或 POST `/workbench/save` | 保存脚本；JSON：`{"path":"main.lua","content":"..."}`；覆盖时自动备份 |
| POST | `/workbench/run` | 运行脚本；JSON：`{"path":"main.lua","name":"Bot1","args":{},"ms":20000,"async":false}`，也可用 `source` 传内联代码；默认 `reward=true`，结果里附带 `reward` 对象 |
| GET | `/workbench/job?id=<jobId>` | 查看某次运行结果与日志 |
| GET | `/workbench/jobs?limit=20` | 最近运行摘要 |

GET 方式也支持 query 参数（例如 `/workbench/save?path=...&content=...`），方便能力和内置 agent 复用。

## Lua 契约

沙箱不提供 `io` / `os` / `package` / `require` / `luajava` / `loadfile`；默认 20 秒、最长 120 秒，指令预算 2000 万步，日志最多 200 行。

```lua
local name = mc.arg("name") or mc.fake
mc.log("target:", tostring(name))

-- 调类型化能力（与 HTTP / MCP 共用同一套校验）
local players = mc.call("players", {})
mc.log("players:", tostring(players.ok))

-- 调 GET 路由（禁止重入工作台 / agent / lua 等）
local near = mc.get("/near", {name = name, r = 8})
mc.log("near:", tostring(near.ok))

-- 以服务端权限执行命令
mc.cmd("say hello from workbench")

return "done"
```

可用字段/函数：

- `mc.log(...)`、`mc.sleep(秒)`、`mc.fake`、`mc.args`、`mc.arg(key)`
- `mc.call(cap, argsTable)` / `mc.cap(...)`：调用 `CapabilityRegistry` 中的能力，返回解析后的 Lua 表
- `mc.get(path, queryTable)` / `mc.route(...)`：调用 GET 路由，返回解析后的 Lua 表
- `mc.cmd(command)`：以服务端权限执行命令
- `mc.reward(delta, note?)`：给本轮奖励/惩罚追加手调分（±50 上限），返回是否成功
- `mc.outcome(true|false, note?)`：标记本轮目标是否完成（完成 +15 / 失败 -5）
- 传入 `name` 后还会挂上旧的假人快捷函数：`mc.pos()`、`mc.hp()`、`mc.near(r)`、`mc.walk(x,y,z)`、`mc.attack(target,秒)`（6 格内基础攻击，不追击）、`mc.follow(target,秒)`、`mc.wait(秒)`、`mc.fish(秒)`、`mc.use(物品,秒)`、`mc.place(x,y,z,方块,秒)`、`mc.mine(coords,collect)`、`mc.equip(物品,槽位)`、`mc.give(物品,数量)`

## 与旧 combat 模块的关系

旧的 `ModuleRegistry` / `/module/*` / `/combat` / `/army` 等模块接口与源码已经移除，不再兼容旧脚本；新任务统一通过工作台写 Lua 脚本完成。需要长期运行的逻辑可以用 `async=true` 提交，然后用 `/workbench/job` 查询状态。模型接入只保留一个云端大模型 API（`brain.apiKey`、`brain.baseUrl`、`brain.apiModel`）。

## 实时寻路（模组自带，不由模型现场写）

实时反馈的动作（走路、追人、绕障碍）由模组自己的 Java 寻路完成，工作台脚本只需要调用 `mc.walk(x,y,z)` / `mc.call("walk", ...)`：

- `PathFinder.findDetailed` 返回路径、访问节点数、是否撞到节点上限与失败原因（`start_no_ground` / `goal_no_ground` / `goal_isolated` / `already_there` / `node_limit` / `no_path` / `ok`）。
- 目标 8 邻域（含对角与上下 1 格）全部不可站时快速失败，不再空跑两万个节点。
- 贴着岩浆/火/岩浆块等危险方块行走会按邻近危险数增加代价（每处 +0.75），尽量绕开。
- 单次寻路内缓存可站判定；`/walk` 响应与 `/walk/status` 输出 `nodesVisited`、`pathNodes`、`repaths` 与失败原因。
- `WalkController.tickWalkGoals` 先判到达再算路径；只在接近需要抬高的路点（≤1.8 格）或水平碰撞（≤2.4 格）时起跳；每 1 秒检查位移，移动 <0.15 视为卡住，连续 2 次自动重算路径，最多重算 3 次后如实失败。
- 以上寻路改动仅通过 Java 编译，**未在游戏内实机验证**。

## 奖励 / 惩罚机制（reward）

目标：让模型每轮都能看到“这一轮到底有正收益还是负收益”，并能从明细知道该改什么。

- 显式回合：`/reward/start` → 执行动作 → `/reward/finish`，也支持 `/reward/status`、`/reward/active`、`/reward/rounds`、`/reward/guide`。
- 工作台每轮默认自动包一个回合；结果里的 `reward` 形如：

```json
{
  "score": 12.5,
  "sign": "positive",
  "positive": true,
  "negative": false,
  "goalSuccess": true,
  "components": {
    "damageDealt": 4.0, "damageTaken": -3.0, "kills": 4.0, "deaths": 0.0,
    "goal": 15.0, "progress": 0.5, "time": -0.2, "manual": 0.0
  },
  "metrics": {"damageDealt": 4.0, "damageTaken": 2.0, "kills": 1, "deaths": 0,
              "distance": 12.3, "progressBlocks": 10.0, "seconds": 20.0, "manualReward": 0.0},
  "summary": "本轮有收益 +20.30：..."
}
```

- 当前权重（常量集中写在 `RewardSystem`）：造成伤害 `+1.0/HP`、受到伤害 `-1.5/HP`、击杀 `+4`、死亡 `-12`、目标完成 `+15` / 失败 `-5`、时间 `-0.01/秒`（上限 -30）、朝目标进度 `+0.05/格`（上限 +10）、手动奖励 `±50`。
- 采样来源：服务器 tick 读取活动回合假人的血量/存活/位移/目标距离；攻击钩子（`/hit`、`/sandbox` 的单次 attack、Lua `mc.attack` 基础原语）记录造成伤害与击杀；脚本用 `mc.reward` / `mc.outcome` 手调；外部调用方用 `/reward/finish?success=...` 传入成败。
- 落盘：`<存档>/mc-agent/rewards/<id>.json` 保存完整快照，`mc-agent/rewards.jsonl` 追加摘要，并写 `audit.jsonl`。
- 限制：弓/投掷物等非近战伤害暂未逐发计入 `damageDealt`；脚本未调用 `mc.outcome` 时 `goalSuccess` 为 `null`；奖励公式是初始版本，尚未通过实机对局调参。
- 外显接口：HTTP `/reward/*`、能力 `reward_*`、MCP 工具 `mc_reward_*`。
