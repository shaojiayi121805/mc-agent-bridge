# 模型工作台与连接器（Workbench）

> 方向：模组本体不再把具体战斗/建造战术写死成 Java 模块，而是提供稳定的“底座”：
> 工作区 + 受限 Lua 运行时 + 能力桥 + 任务日志 + HTTP/MCP 接口，由模型现场写 Lua 代码来适配具体任务。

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
| POST | `/workbench/run` | 运行脚本；JSON：`{"path":"main.lua","name":"Bot1","args":{},"ms":20000,"async":false}`，也可用 `source` 传内联代码 |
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

-- 调 GET 路由（禁止重入工作台 / agent / brain / lua）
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
- 传入 `name` 后还会挂上旧的假人快捷函数：`mc.pos()`、`mc.hp()`、`mc.near(r)`、`mc.walk(x,y,z)`、`mc.attack(target,秒)`、`mc.follow(target,秒)`、`mc.wait(秒)`、`mc.fish(秒)`、`mc.use(物品,秒)`、`mc.place(x,y,z,方块,秒)`、`mc.mine(coords,collect)`、`mc.equip(物品,槽位)`、`mc.give(物品,数量)`

## 与旧 combat 模块的关系

旧的 `ModuleRegistry` / `/module/*` / `combat` 模块接口仍然保留以兼容已有脚本，但不再是新功能的主要方向；新任务优先通过工作台写 Lua 脚本完成。需要长期运行的逻辑可以用 `async=true` 提交，然后用 `/workbench/job` 查询状态。
