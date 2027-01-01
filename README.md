# MC Agent Bridge（实验性原型 / 半成品）

> **状态声明：这是一个半成品。**
> 本项目是一个尚在开发中的实验性原型，功能不完整、接口可能变化，部分代码未经过系统测试。
> 请仅用于学习、实验和单人测试世界，不要用于正式存档、公开服务器或他人的游戏环境。
> 已知未完成项和局限见 [STATUS.md](STATUS.md)。

> **AI 制作声明：**
> 本仓库的代码、脚本与文档由 **AI 辅助制作**：使用豆包工作客户端内的 **DeepSeek-V4.1 flash 1017** 和 **DeepSeek-V4.1 flash 1214**，以及部分通过 DeepSeek Harness 调用的 **DeepSeek 官方 API 的 DeepSeek-V4.1 flash 1017**。大量代码与文字由 AI 生成或整理，人类作者负责提出目标、审阅修改与做取舍。
> AI 生成内容可能存在错误、遗漏、过时信息或不一致之处，使用者需要自行审阅并承担使用风险。

一个在 Minecraft 26.2 的 Fabric 客户端中运行的实验性模组原型。当前方向是把模组做成**模型的工作台与连接器**：模组负责提供受控的脚本工作区、受限 Lua 运行时、通用能力桥、任务日志以及 HTTP / MCP 接口；具体战斗、建造等适配逻辑尽量交给模型现场写 Lua 代码解决。项目原有的硬编码战斗/军团模块、旧 Agent 模块与本地小模型接入已在 2027-01-01 移除，只保留一个 OpenAI 兼容的云端大模型 API 配置。项目没有经过完整验证，请把它当作“可以拿来研究和继续开发的原型”，而不是成熟可用的产品。

## 当前状态

- 仅建议在**单人测试世界**中试验；使用前请备份存档。
- 开发环境为 Minecraft 26.2、Fabric Loader、Fabric API、Fabric Carpet 与 Java 25；其他版本未验证。
- 当前只在本机做过有限的功能测试，**不代表全部功能可用或稳定**。
- 模组的控制接口默认只监听 `127.0.0.1:25599`，没有账号鉴权，只适合在本机可信环境中使用。
- 项目依赖 Carpet 假人机制；普通服务器（尤其是 Paper/Leaf 等服务端）通常无法使用本模组。
- 仓库不包含游戏本体、Minecraft 资源文件、模型权重或任何 API Key。

## 模型工作台与连接器（当前方向）

模组（v1.20.0 起）新增 `/workbench/*` 接口，目录位于 `<存档>/mc-agent/workbench/`：

- `GET /workbench/guide`：给模型看的完整使用说明（写代码前先读）
- `GET /workbench/status`：工作台状态、脚本数量与运行中任务
- `GET /workbench/files` / `GET /workbench/file?path=...`：列出/读取脚本
- `POST /workbench/save` 或 `POST /workbench/file`：保存脚本（旧版本自动备份到 `.backup/`）
- `POST /workbench/run`：运行 Lua 脚本（支持 `path` 或内联 `source`、可选假人 `name`、`args`、`ms`、`async`）
- `GET /workbench/job?id=...` / `GET /workbench/jobs`：查看运行结果与日志
- MCP 端（`POST /mcp`）新增对应的 `mc_workbench_*` 工具
- 工作台脚本里可用 `mc.call("能力名", {...})` 调任意类型化能力、`mc.get("/路由", {...})` 查状态、`mc.cmd("命令")` 执行服务端命令、`mc.log(...)` 写日志
- 旧 `/module/*`、`/combat`、`/army` 等接口已移除，复杂适配统一走工作台；仅保留 `/hit` 等基础原语与 `mc.attack` 简易攻击

完整契约见 [docs/WORKBENCH.md](docs/WORKBENCH.md)，示例见 [examples/workbench/demo.lua](examples/workbench/demo.lua)。

### 实时寻路与奖励机制（实验性，2027-01-01 追加）

- 实时反馈的走路/追人/绕障碍仍由模组自带的 Java 寻路完成，不交给模型现场写脚本；本轮补充了寻路诊断（访问节点数、失败原因）、8 邻域孤立快速失败、危险方块邻近代价、单次寻路可站缓存，以及卡住自动重算（每秒检查、连续 2 次卡住重算、最多 3 次后如实失败）。细节见 [docs/WORKBENCH.md](docs/WORKBENCH.md)。
- 新增 `/reward/*` 奖励/惩罚机制：每轮任务输出 `reward.score`、`reward.sign`（positive/negative/neutral）、`reward.components` 与 `reward.metrics`，让模型明确本轮是正收益还是负收益；工作台 `/workbench/run` 默认自动包一轮，结果附带 `reward` 对象。
- 权重为初始版本（伤害/受伤/击杀/死亡/目标成败/进度/时间/手动分），可用脚本 `mc.reward` / `mc.outcome` 或 `/reward/start`、`/reward/finish` 显式控制。
- **验证边界**：目前只做了 Java 编译与 `RewardSystem` / 工作台奖励函数的无头冒烟测试；寻路与奖励**尚未在游戏内实机验证**，权重也未经过实战调参。

### 移除战斗模型与本地小模型（2027-01-01，实验性）

- 移除了项目自带的战斗/军团/旧 Agent 模块源码（`Combat*`、`Army*`、`Arena`、`Kit`、`SkillBook`、`ModuleRegistry` 等 35 个 Java 文件）及对应 `/fight`、`/brain`、`/army/*`、`/combat/*`、`/module/*` 等路由与工具。
- 实时寻路行走部分从 `Army.java` 抽出为 `WalkController.java`，`/walk` 与 Lua `mc.walk` 保持不变；保留 `/hit` 单次攻击原语，并为 Lua 新增不追击的 `mc.attack(target, 秒)` 基础攻击实现。
- 模型配置只保留一个 OpenAI 兼容云端 API：`brain.apiKey`、`brain.baseUrl`、`brain.apiModel`（默认 DeepSeek）。F9 设置界面只保留云端 API Key 输入框；旧的本机 Ollama、本地小模型、模型档位、`brain.decisionModel` / `brain.microModel`、`/tier` 等均已移除；`/brainask` 改为只验证云端 API 问答链路。
- 验证边界：Java 编译通过（31 个源文件含 mixin），无头冒烟验证了配置默认值、未填 Key 报错、`/help` 路由清单与已移除路由返回错误；奖励系统旧冒烟回归通过。**本轮改动尚未在 Minecraft 游戏内实机验证。**

## 环境要求

- Minecraft Java Edition 26.2
- Fabric Loader ≥ 0.19.3
- Fabric API（开发时使用 0.161.0+26.2）
- Fabric Carpet 26.2（开发时使用 26.2+v260616）
- JDK 25（运行游戏自带或自行安装的均可）
- 构建脚本使用 PowerShell 7

## 目录结构

```
README.md               本文件
STATUS.md               当前完成度、已知问题与未完成项
NOTICE.md               AI 制作声明、第三方来源与许可说明
SECURITY.md             安全边界与问题报告方式
LICENSE                 MIT 许可
build-single.ps1        本地构建脚本
deps.json               构建依赖清单
tools/fetch-deps.ps1    下载/校验依赖
docs/                   配置示例与 WORKBENCH.md 工作台契约
examples/               Lua 模块示例与 workbench 示例
tests/                  少量 Lua 测试样例
src/main/java/mcagent/  Java 源码
src/main/resources/     Fabric 模组元数据与 Mixin 配置
```

## 构建（未在全新环境中验证）

构建脚本沿用开发环境，**未在全新机器上从零验证**；如果遇到问题，需要根据本机 JDK 与 .minecraft 路径自行调整。

1. 把 Fabric Carpet 26.2 的 jar 放到项目的 `.libs\` 目录（或对应实例的 `mods\` 目录）。
2. 下载依赖：

   ```powershell
   pwsh -NoProfile -ExecutionPolicy Bypass -File .\tools\fetch-deps.ps1
   ```

3. 执行构建（`-InstanceDir` 和 `-MinecraftDir` 可按需指定）：

   ```powershell
   pwsh -NoProfile -ExecutionPolicy Bypass -File .\build-single.ps1 -InstanceDir "<你的 26.2 Fabric 实例目录>"
   ```

   产物默认在 `build\mcagent-single.jar`。脚本的具体参数以 `build-single.ps1` 文件头注释为准。

## 使用概述

1. 将构建出的 jar 放入测试实例的 `mods\` 目录，并确保同时装有 Fabric API 和 Fabric Carpet。
2. 首次启动后，模组会在实例目录生成 `config/mcagent.properties`；可从 [docs/mcagent.properties.example](docs/mcagent.properties.example) 查看配置示例。
3. 默认只监听本机 `http://127.0.0.1:25599`，不要做端口转发或暴露到公网。
4. 如果配置了模型后端，需要自行填写 API Key；不要把自己的配置文件、密钥或日志提交到仓库。
5. 建议先在独立测试世界中备份存档，再尝试各项功能。

## 已知限制与注意事项

- **半成品**：许多功能只有原型实现，可能缺失、报错或与预期不一致。
- **无鉴权**：本机 HTTP 接口没有身份验证，只监听回环地址；任何本机程序都可以调用。
- **只适合单机测试**：不要用于公开服务器、多人服务器或他人的存档。
- **依赖 Carpet**：假人、部分扩展点依赖 Fabric Carpet。
- **模型接口可选**：模型输出不保证可靠，相关行为需要人工检查；项目不附带任何密钥。工作台脚本同样在本机运行并拥有调用能力/命令的权限，请只运行可信代码。
- 详细问题见 [STATUS.md](STATUS.md) 和 [SECURITY.md](SECURITY.md)。

## AI 制作声明

- 本项目的源代码、脚本与文档由 **AI 辅助制作**，并非全部由人类逐行原创：使用豆包工作客户端内的 **DeepSeek-V4.1 flash 1017** 和 **DeepSeek-V4.1 flash 1214**，以及部分通过 DeepSeek Harness 调用的 **DeepSeek 官方 API 的 DeepSeek-V4.1 flash 1017**。
- 人类作者负责提出需求、确定方向、审阅修改并决定是否保留 AI 产出。
- 发布者不对 AI 生成内容的正确性、完整性或适用范围作保证；如发现错误，欢迎通过 Issue 指出。

## 许可与第三方说明

- 本项目以 [MIT](LICENSE) 许可发布。
- 使用/参考的第三方项目、设计参考与 AI 参与说明见 [NOTICE.md](NOTICE.md)。
- 本项目为非官方项目，与 Mojang Studios、Microsoft、Fabric、Fabric Carpet 均无隶属或背书关系。
- 仓库不包含 Minecraft 游戏本体或 Mojang 资源；使用本项目需要自行拥有正版 Minecraft。

## English（short）

`MC Agent Bridge` is an **experimental, work-in-progress** Fabric mod prototype for Minecraft 26.2.
It exposes a local HTTP/MCP interface for controlling Carpet fake players and, since v1.20.0, includes a model workbench: models can write and run sandboxed Lua scripts in a workspace under `mc-agent/workbench/` through `/workbench/*` endpoints.
It is **not complete, not fully tested, and not production-ready**. Use only in an isolated test world.
Code and documentation were **produced with AI assistance** (DeepSeek-V4.1 flash 1017 and DeepSeek-V4.1 flash 1214 via the Doubao Work client, and DeepSeek-V4.1 flash 1017 via the DeepSeek official API inside DeepSeek Harness); review before use.
Licensed under MIT; see [NOTICE.md](NOTICE.md) for third-party notices.
