# 项目状态说明（半成品）

最后更新：2027-01-01

本项目是一个**实验性原型 / 半成品**，不是完整产品。下面列出当前能确认的范围和仍然明显未完成的部分；未列出的功能也可能存在问题。

## 已做过的有限验证

- 在作者本地有限的 Minecraft 26.2 + Fabric + Carpet 环境中做过部分功能测试（主要是移动与朝向相关的若干场景）。
- 开发环境内曾用构建脚本生成过单个模组 jar。
- 以上验证仅限当时环境，**没有在全新机器、其他 Minecraft 版本或其他模组组合上验证**。

## 工作台改造（2027-01-01，v1.20.0）

- 新增 `ModelWorkbench` 与 `WorkbenchRuntime`，提供 `/workbench/*` 工作区、脚本保存/读取、同步与异步运行、任务日志和 `mc.call` / `mc.get` 能力桥。
- 新增 MCP 工具 `mc_workbench_*`、类型化能力 `workbench_*`，并更新 `/help`、只读模式白名单与内置 agent 的系统提示。
- 旧的 combat / army / 旧 Agent 模块源码与接口已移除；具体适配逻辑统一交给模型在工作台写 Lua。
- 验证范围：Java 编译通过；`WorkbenchRuntime` 做过无头 Lua 冒烟测试（参数/日志/沙箱隔离/超时/路由重入拦截）。**尚未在 Minecraft 游戏内实际加载验证工作台 HTTP/MCP 流程和真实假人动作。**

## 寻路与奖励机制改造（2027-01-01，实验性）

- 寻路（`PathFinder` / `WalkController.tickWalkGoals`）：新增 `findDetailed` 诊断（`path`/`nodesVisited`/`truncated`/`reason`）、8 邻域孤立快速失败、危险方块邻近惩罚、单次寻路可站缓存；`WalkController` 的 `WalkStatus` 输出 `nodesVisited`/`repaths`，改进到达判定、起跳时机与卡住重算（每秒检查、连续 2 次卡住重算、最多 3 次后失败）。`AgentControl.walkTo` 已处理 `already_there` 并回传诊断。
- 奖励/惩罚（新增 `RewardSystem`）：`/reward/start|finish|status|active|rounds|guide` 路由、`reward_*` 能力、`mc_reward_*` MCP 工具；工作台 `/workbench/run` 默认自动开回合并在结果附带 `reward`（`score`/`sign`/`components`/`metrics`/`summary`），脚本可用 `mc.reward` / `mc.outcome`；回合保存到 `mc-agent/rewards/` 与 `rewards.jsonl`。
- 近战攻击钩子（`/hit`、`/sandbox` 的单次 attack、Lua `mc.attack` 基础原语）记录造成伤害与击杀；弓/投掷物等远程伤害暂未逐发计入。
- 验证范围：Java 编译通过（66 个源文件）；`RewardSystem` 与 `WorkbenchRuntime` 奖励函数做过无头冒烟测试（正/负回合、`mc.reward` / `mc.outcome`、落盘与 HTTP 路由）。**寻路与奖励均尚未在 Minecraft 游戏内实机验证**，奖励权重是初始值、未经过实战调参。

## 移除战斗模型与本地小模型（2027-01-01，实验性）

- 移除了项目自带的战斗/军团/旧 Agent 模块源码与旧模块示例：`Combat*`、`Army*`、`Arena`、`Kit`、`SkillBook`、`ModuleRegistry`、`ScriptedCombatModule` 等 35 个 Java 文件，以及对应的 `/fight`、`/brain`、`/stylefight`、`/combat/*`、`/army/*`、`/kit`、`/arena`、`/skills`、`/module*` 路由、能力与 MCP 工具。
- 实时寻路行走逻辑从 `Army.java` 抽出到 `WalkController.java`；`/walk`、`/walk/status` 与 Lua `mc.walk` 继续可用。
- 仅保留基础攻击原语 `/hit`（玩家）与 Lua `mc.attack(target, 秒)`（6 格内、不追击）；旧战斗循环、战术/军团/学习代码全部移除。
- 模型接入改为一个 OpenAI 兼容云端 API：`brain.apiKey`、`brain.baseUrl`、`brain.apiModel`；`Brain.java` 重写为只保留云端 `/chat/completions` 请求；F9 设置界面只保留云端 API Key 输入框（接口地址与模型名在配置文件里改）。
- 本机 Ollama、本地小模型、`brain.provider`、`brain.tier`、`brain.decisionModel`、`brain.microModel`、`/tier` 与退出卸载本地模型逻辑均已移除；`/brainask` 改为只验证云端 API 问答链路。
- 验证范围：Java 编译通过（31 个源文件：29 个 mcagent 类 + 2 个 mixin；修改前为 66 个，减少 35 个）；无头冒烟验证了云端配置默认值、未填 Key 报错、`/help` 路由清单、已移除路由返回错误，奖励系统旧冒烟回归通过。**本轮改动尚未在 Minecraft 游戏内实机验证，也未用真实云端 API Key 实测。**

## 尚未完成或需要处理的问题

- 许多功能仍只有原型实现，可能缺失、报错或与预期不一致。
- 工作台沙箱脚本拥有调用能力与命令的权限，沙箱不是强安全隔离；只应运行可信代码。
- 假人循环与模型回路仍依赖外部或临时机制，断开会停止工作。
- 装备切换、传送与朝向同步等仍有未统一之处。
- 配置与状态文件的写入偶发异常，测试世界加载时可能遇到 `level.dat_old` 相关问题。
- 文档与源码可能不同步；旧文档不能完全相信，请以当前源码为准。

## 使用限制

- 仅适合在单人测试世界中试用，并先备份存档。
- 不要用于公开服务器、多人服务器或他人的存档。
- 默认 HTTP 接口无鉴权，只监听 `127.0.0.1:25599`；不要暴露到公网。
- 需要自行准备 Fabric Carpet 与云端模型 API Key；仓库不包含这些内容。
- 已移除战斗/军团能力，不再提供自动战斗、军团指挥或本机小模型推理。

## 参与改进

这是一个半成品项目，欢迎指出问题，但请不要把它当作已经完成或稳定可用的软件。
提交问题时请先脱敏日志、路径、账号和服务器地址。
