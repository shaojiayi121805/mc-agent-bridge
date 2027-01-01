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
- 旧的 combat / army 硬编码模块保留作兼容，不再作为新功能的主要方向；具体适配逻辑交给模型现场写 Lua。
- 验证范围：Java 编译通过；`WorkbenchRuntime` 做过无头 Lua 冒烟测试（参数/日志/沙箱隔离/超时/路由重入拦截）。**尚未在 Minecraft 游戏内实际加载验证工作台 HTTP/MCP 流程和真实假人动作。**

## 寻路与奖励机制改造（2027-01-01，实验性）

- 寻路（`PathFinder` / `Army.tickWalkGoals`）：新增 `findDetailed` 诊断（`path`/`nodesVisited`/`truncated`/`reason`）、8 邻域孤立快速失败、危险方块邻近惩罚、单次寻路可站缓存；`Army` 的 `WalkStatus` 输出 `nodesVisited`/`repaths`，改进到达判定、起跳时机与卡住重算（每秒检查、连续 2 次卡住重算、最多 3 次后失败）。`AgentControl.walkTo` 已处理 `already_there` 并回传诊断。
- 奖励/惩罚（新增 `RewardSystem`）：`/reward/start|finish|status|active|rounds|guide` 路由、`reward_*` 能力、`mc_reward_*` MCP 工具；工作台 `/workbench/run` 默认自动开回合并在结果附带 `reward`（`score`/`sign`/`components`/`metrics`/`summary`），脚本可用 `mc.reward` / `mc.outcome`；回合保存到 `mc-agent/rewards/` 与 `rewards.jsonl`。
- 近战攻击钩子（`/hit`、`/fight`、战斗循环、`Army.duelAttack` 等）记录造成伤害与击杀；弓/投掷物等非近战伤害暂未逐发计入。
- 验证范围：Java 编译通过（66 个源文件）；`RewardSystem` 与 `WorkbenchRuntime` 奖励函数做过无头冒烟测试（正/负回合、`mc.reward` / `mc.outcome`、落盘与 HTTP 路由）。**寻路与奖励均尚未在 Minecraft 游戏内实机验证**，奖励权重是初始值、未经过实战调参。

## 尚未完成或需要处理的问题

- 战斗攻击冷却相关逻辑不完整，实战表现和伤害数据可能不准确。
- `/fight` 与 `/stylefight` 等不同执行路径尚未统一。
- 模块保存/加载时序存在问题，保存期间可能读到不完整的 Lua 文件。
- 假人循环与模型回路仍依赖外部或临时机制，断开会停止工作。
- 装备（胸甲/鞘翅）切换、传送与朝向同步等仍有未统一之处。
- 配置与状态文件的写入偶发异常，测试世界加载时可能遇到 `level.dat_old` 相关问题。
- 数据采集（ShadowLogger）的采样率、伤害记录与动作标注不完整。
- 数据包/测试环境的清理与防护逻辑仍较粗糙。
- 文档与源码可能不同步；旧文档不能完全相信，请以当前源码为准。

## 使用限制

- 仅适合在单人测试世界中试用，并先备份存档。
- 不要用于公开服务器、多人服务器或他人的存档。
- 默认 HTTP 接口无鉴权，只监听 `127.0.0.1:25599`；不要暴露到公网。
- 需要自行准备 Fabric Carpet 与模型 API Key；仓库不包含这些内容。

## 参与改进

这是一个半成品项目，欢迎指出问题，但请不要把它当作已经完成或稳定可用的软件。
提交问题时请先脱敏日志、路径、账号和服务器地址。
