# NOTICE — 外部来源、第三方许可与 AI 制作声明

本项目 `MC Agent Bridge` 的源码位于 `src/main/java/mcagent/`，由多个 Java 源文件组成，构建脚本会把它们打包成单个模组 jar。

## 1. AI 制作声明

- 本项目的代码、脚本与文档由 **AI 辅助制作**，使用的模型包括：豆包工作客户端内的 **DeepSeek-V4.1 flash 1017** 和 **DeepSeek-V4.1 flash 1214**，以及部分通过 DeepSeek Harness 调用的 **DeepSeek 官方 API 的 DeepSeek-V4.1 flash 1017**。结构整理、逻辑实现、缺陷修复、测试与文档整理均有 AI 参与。
- 人类作者提出目标、审阅修改并决定取舍；作者对最终仓库内容与许可合规负责。
- AI 生成内容可能存在错误、遗漏或不准确之处，使用者应自行审阅；如发现问题欢迎通过 Issue 指出。

### 1.1 关于 AI 生成内容的版权说明

- 不同法域对纯机器生成内容的著作权认定不同。本仓库不宣称所有内容都来自人类独立创作。
- 能主张权利的部分按 MIT 许可授权；如个别片段被认定不具可版权性，作者不主张相关权利，视为可在 MIT 允许的最大范围内自由使用。
- 如需严格的法律确定性，请将本声明与 `LICENSE` 一并阅读，必要时咨询专业人士。

## 2. 设计参考（非代码来源）

早期战斗实验曾参考通义千问（Qwen）生成的三份设计稿（`CombatModule`、`CombatSupplement`、`终极战斗核心 v12.0`）的分层思路与部分命名。相关战斗代码已于 2027-01-01 从本仓库移除，当前仓库不再包含这些实验实现；设计稿著作权归其生成方/作者，本项目不主张对其内容的权利。

## 3. 第三方组件与许可

以下组件**不随本仓库分发**（除标注由构建脚本按清单下载的依赖外），由使用者自行获取：

| 组件 | 用途 | 许可 / 归属 |
|---|---|---|
| Minecraft（Java Edition） | 运行平台 | Mojang Studios；受 Minecraft EULA 约束，**不可再分发**游戏本体 |
| Fabric Loader | 模组加载器（`fabricloader >= 0.19.3`） | Apache License 2.0，© FabricMC |
| Fabric Carpet | 假人（`EntityPlayerMPFake`）与扩展点（`CarpetExtension`） | LGPL-3.0，© gnembon 及贡献者；编译期与运行期硬依赖 |
| SpongePowered Mixin | 聊天钩子注入（`ChatHookMixin`） | MIT，© SpongePowered |
| SLF4J | 日志门面 | MIT，© QOS.ch |
| LuaJ（`luaj-jse 3.0.1`） | Lua 运行时（`deps.json` 列出，构建时下载并合入） | MIT，© LuaJ / luaj-jse |

本项目自身以 **MIT** 许可发布（见 `LICENSE`）。第三方组件仍按其各自许可使用；分发构建产物时请遵守对应组件许可与 Minecraft EULA。

## 4. 文件格式参考

`litematic` 结构文件解析器按 Litematica（Masa 的 Minecraft 投影模组）公开的文件格式说明自行实现，未复制其源码。Litematica 的项目与许可见其官方仓库。

## 5. 与 Minecraft EULA 的关系

- 本项目为非官方项目，与 Mojang Studios、Microsoft 无隶属、无赞助、未获背书。
- 仓库内不含任何游戏本体、贴图、音效、模型或 Mojang 资源。
- 项目免费发布，不售卖模组；不分发“Mod 化版本”的游戏客户端/服务端。
- 默认只监听本机回环接口；请勿将接口暴露到公网或用于他人服务器。

## 6. 仓库卫生说明

发布前已对纳入仓库的文件做过残留检查，未包含用户名、家目录路径、机器名、邮箱、令牌/私钥或真实服务器地址。
文档中的 `<你的 26.2 Fabric 实例目录>` 一类写法为占位示例；源码中若出现 `C:\Windows\win.ini` 等通用路径，仅作为路径穿越防护的测试样例，不指向任何人的本机路径。
