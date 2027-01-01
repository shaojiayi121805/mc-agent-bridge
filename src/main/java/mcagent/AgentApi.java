/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 * 本文件由 McAgentMod.java 单文件版拆分而来（2026-12-02）。
 */

package mcagent;

import carpet.CarpetExtension;
import carpet.patches.EntityPlayerMPFake;
import java.io.*;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.Files;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.Deque;
import java.util.function.*;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.Mixin;

/**
 * HTTP 路由表。所有接口都返回 JSON? *
 * 读取类接口直接在 HTTP 线程读（只读公开字段，不碰世界修改）? * 修改类接口一律通过 AgentControl.call() 排队到服务器主线程? */
final class AgentApi {

    /*
     * 【2026-12-01】公共服保护开关：专用服务器上默认只读，见 AgentControl.onServerReady。
     * 单机/局域网永远为 true，行为和以前完全一样。
     */
    static volatile boolean allowControl = true;

    private static final java.util.Set<String> READ_ONLY = java.util.Set.of(
            "/help", "/routes", "/status", "/players", "/who", "/inv", "/scan", "/index", "/near", "/army/status", "/", "/panel",
            "/workbench", "/workbench/status", "/workbench/guide", "/workbench/files", "/workbench/file",
            "/workbench/jobs", "/workbench/job",
            "/reward", "/reward/guide", "/reward/status", "/reward/active", "/reward/rounds");

    private AgentApi() {
    }

    public static String dispatch(String method, String path, Map<String, String> q, String body) {
        /* 能力清单不依赖世界实例，离线/只读也能查 */
        if ("/capabilities".equals(path)) return CapabilityRegistry.INSTANCE.listJson();
        if ("/modules".equals(path)) return ModuleRegistry.INSTANCE.listJson();
        AgentControl c = AgentControl.INSTANCE;
        try {
            boolean writeFileRoute = "/workbench/file".equals(path) && !"GET".equalsIgnoreCase(method);
            if (!allowControl && (writeFileRoute || !READ_ONLY.contains(path))) {
                return "{\"ok\":\"false\",\"locked\":\"true\",\"error\":\""
                        + "当前是只读模式（存在 config/mcagent-readonly.txt）：指挥接口已关闭，查询类可用。"
                        + "删掉该文件并重启即可全开。\"}";
            }
            /* 模型工作台 / 连接器：/workbench/* 统一由 ModelWorkbench 处理 */
            if (path.equals("/workbench") || path.startsWith("/workbench/")) {
                return ModelWorkbench.INSTANCE.handle(method, path, q, body);
            }
            /* 奖励/惩罚机制：/reward/* 统一由 RewardSystem 处理 */
            if (path.equals("/reward") || path.startsWith("/reward/")) {
                return RewardSystem.handle(method, path, q, body);
            }
            switch (path) {

                /* MCP 服务端：POST /mcp 走 JSON-RPC 2.0，工具直接转已有 GET 路由 */
                case "/mcp": {
                    if (!"POST".equalsIgnoreCase(method)) {
                        return Json.obj("ok", "true",
                                "protocol", "MCP 2024-11-05（JSON-RPC 2.0 over HTTP）",
                                "usage", "POST JSON-RPC 到本路径：initialize / tools/list / tools/call",
                                "tools", "18");
                    }
                    return McpServer.handle(body);
                }

                /* ---------------- 类型化能力 / Agent 模块 ---------------- */
                case "/capabilities":
                    return CapabilityRegistry.INSTANCE.listJson();

                case "/capability": {
                    String cap = pick(q, "name", null);
                    if (cap == null || cap.isBlank()) return err("缺少参数 name（先用 /capabilities 看清单）");
                    Map<String, String> a = new LinkedHashMap<>(q);
                    a.remove("name");
                    return CapabilityRegistry.INSTANCE.call(cap, a);
                }

                case "/modules":
                    return ModuleRegistry.INSTANCE.listJson();

                case "/module":
                    return ModuleRegistry.INSTANCE.getJson(pick(q, "id", null));

                case "/module/save": {
                    String id = pick(q, "id", Json.field(body, "id"));
                    String name = pick(q, "name", Json.field(body, "name"));
                    String version = pick(q, "version", Json.field(body, "version"));
                    String kind = pick(q, "kind", Json.field(body, "kind"));
                    String source = pick(q, "source", Json.field(body, "source"));
                    String desc = pick(q, "description", Json.field(body, "description"));
                    return ModuleRegistry.INSTANCE.save(id, name, version, kind, source, desc);
                }

                case "/module/enable": {
                    String id = pick(q, "id", Json.field(body, "id"));
                    String en = pick(q, "enabled", Json.field(body, "enabled"));
                    return ModuleRegistry.INSTANCE.enable(id,
                            "true".equalsIgnoreCase(en) || "1".equals(en));
                }

                case "/module/select":
                    return ModuleRegistry.INSTANCE.selectCombat(
                            pick(q, "id", Json.field(body, "id")));

                case "/module/test":
                    return ModuleRegistry.INSTANCE.test(pick(q, "id", Json.field(body, "id")));

                case "/module/selftest":
                    return ModuleRegistry.INSTANCE.selftest();

                case "/module/status":
                    return ModuleRegistry.INSTANCE.statusJson();

                /* 网页控制面板：浏览器打开 /panel 即用，只读页面本身不锁 */
                case "/", "/panel": {
                    return PanelPage.HTML;
                }

                /* ------------------------- 心跳/状?------------------------- */
                /*
                 * /help ?/routes —??AI 冷启动时能自己发现全部接口?                 * 原来只有 default 分支的报错里带一份列表，而且那份严重过时
                 * （少?/tpto /lookat /useat /scan /craft 等一大半）?                 */
                case "/help", "/routes": {
                    return Json.obj("ok", "true",
                            "note", Json.q("全部接口都是 GET，参数放 query string。"
                                    + "改模组后要重启游戏才会生效。"),
                            "readme", Json.q("mc-agent/README.md"),
                            "routes", Json.arr(toQ(java.util.Arrays.asList(
                                    "/status", "/help",
                                    "/players", "/player", "/spawn", "/remove", "/action",
                                    "/mine", "/demolish", "/place", "/build",
                                    "/walk", "/walk/status", "/tp", "/tpto", "/lookat", "/useat",
                        "/eat", "/locate", "/interact", "/unequip", "/survive", "/mlg",
                                    "/who", "/hit", "/face",
                                    "/fight", "/follow", "/wait", "/sandbox", "/lua", "/skills", "/skill", "/fish", "/hook", "/slot", "/inv", "/near", "/equip",
                                    "/give", "/dropout",
                                    "/chest", "/take", "/clearcontainer", "/index", "/find", "/memory", "/mark", "/note",
                                    "/scan", "/ray",
                                    "/craft", "/craftable", "/craftauto", "/smelt",
                                    "/schematics", "/schematic", "/schemcheck", "/schembuild",
                                    "/chat/inbox", "/chat/send", "/chat/clear",
                                    "/agent", "/agentask", "/tier",
                                    "/combat", "/combat/help", "/combat/random",
                                    "/stylefight", "/brain", "/brainask", "/learn",
                                    "/doctrine", "/manage", "/learning",
                                    "/army", "/army/status", "/army/enable", "/army/plan", "/army/order",
                                    "/army/supply", "/army/air", "/army/doctrine", "/army/report",
                                    "/army/unit", "/army/formation", "/army/tactic", "/army/stratagem",
                                    "/kit", "/arena",
                                    "/selftest",
                                    "/mcp", "/panel",
                                    "/capabilities", "/capability",
                                    "/modules", "/module", "/module/save", "/module/enable",
                                    "/module/select", "/module/test", "/module/selftest", "/module/status",
                                    "/workbench", "/workbench/status", "/workbench/guide", "/workbench/files",
                                    "/workbench/file", "/workbench/save", "/workbench/run",
                                    "/workbench/jobs", "/workbench/job",
                                    "/reward", "/reward/guide", "/reward/start", "/reward/finish",
                                    "/reward/status", "/reward/active", "/reward/rounds",
                                    "/effect", "/item", "/enchant", "/cmd/page", "/summon",
                                    "/scanvolume", "/geom", "/geom/undo", "/geom/status", "/schemimport",
                                    "/file/list", "/file/read", "/file/write", "/file/zip",
                                    "/web", "/web/fetch",
                                    "/cmd"))));
                }

                case "/status": {
                    MinecraftServer srv = c.server();
                    List<String> fakeNames = new ArrayList<>();
                    for (ServerPlayer p : c.fakes()) fakeNames.add(Json.q(p.getGameProfile().name()));
                    return Json.obj(
                            "ok", "true",
                            "mod", Json.q("mc-agent (Carpet 假人扩展)"),
                            "ready", srv == null ? "false" : "true",
                            "port", String.valueOf(c.port()),
                            "chatPrefix", Json.q(c.chatPrefix()),
                            "brainBackend", Json.q(Brain.providerName()),
                            "brainKey", Json.q(Brain.maskedKey()),
                            "agentMode", Json.q(c.agentMode()),
                            "agentRunning", BuiltinAgent.running() ? "true" : "false",
                            "agentBusy", BuiltinAgent.busy() ? "true" : "false",
                            "agentMaxSteps", String.valueOf(c.agentMaxSteps()),
                            "agentMaxTokens", String.valueOf(c.agentMaxTokens()),
                            "agentHistory", String.valueOf(BuiltinAgent.historySize()),
                            "brainTier", Json.q(Brain.tier()),
                            "brainModel", Json.q(Brain.tierModel()),
                            "reasoner", Brain.reasonerActive() ? "true" : "false",
                            "fakePlayers", Json.arr(fakeNames),
                            "fakeCount", String.valueOf(fakeNames.size()),
                            "lastChatAt", String.valueOf(c.lastChatAt()),
                            "serverTick", srv == null ? "0" : String.valueOf(srv.getTickCount()),
                            "help", Json.q("GET /help 列出全部接口"));
                }

                /* ------------------------- 假人管理 ------------------------- */
                case "/players":
                    return Json.obj("ok", "true", "players", c.allFakesJson());

                /* ------------------ 真人玩家 / PVP?026-10-17 新增?------------------ */
                /* /who   列出真人玩家（坐标、血量、维度），排除假?*/
                case "/who":
                    return c.realPlayersJson();

                /* /hit?name=&target=   假人直接攻击某个玩家（不走视线射线，?damage?*/
                case "/hit": {
                    String name = pick(q, "name", null);
                    String target = pick(q, "target", null);
                    if (name == null || target == null) return err("缺少参数 name 或 target");
                    return c.attackPlayer(name, target);
                }

                /* /face?name=&target=   假人盯住某个玩家 */
                case "/face": {
                    String name = pick(q, "name", null);
                    String target = pick(q, "target", null);
                    if (name == null || target == null) return err("缺少参数 name 或 target");
                    return c.facePlayer(name, target);
                }

                /* /inv?name=   假人完整背包（含耐久、槽位号、是否在快捷栏） */
                case "/inv": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.inventoryJson(name);
                }

                /* /near?name=&r=&kind=   附近实体（玩?生物/掉落物），kind=all|player|mob|item */
                case "/near": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.nearbyJson(name, dbl(q, "r", 16), pick(q, "kind", "all"));
                }

                /* /equip?name=&item=&target=   把某个物品换到手?                 *   target: hotbar1..hotbar9 | offhand | main（默?hotbar1?                 *   纯交换：目标槽原有物品会被换到物品原来的槽，不会消失 */
                case "/equip": {
                    String name = pick(q, "name", null);
                    String item = pick(q, "item", null);
                    if (name == null || item == null) return err("缺少参数 name 或 item");
                    return c.equipItem(name, item, pick(q, "target", "hotbar1"));
                }

                /* /fight?name=&target=&seconds=   ?tick 打的战斗循环（TPS 1~20 都成立）
                 *   同步返回：打了几刻、命中几次、总伤害、打完剩余血?*/
                /* /follow?name=&target=&seconds=   跟着某人走（不打） */
                case "/follow": {
                    String name = pick(q, "name", null);
                    String target = pick(q, "target", null);
                    if (name == null || target == null) return err("缺少参数 name 或 target");
                    return c.follow(name, target, (int) dbl(q, "seconds", 10));
                }

                /* /wait?name=&seconds=   原地待命（Numen WaitTask） */
                case "/wait": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.waitFor(name, (int) dbl(q, "seconds", 30));
                }

                /* /fish?name=&seconds=   钓鱼（Numen FishTask），主手需持鱼竿 */
                /* /hook?name=  钓鱼诊断：浮标实时状态 */
                case "/hook": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.hook(name);
                }

                case "/fish": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.fish(name, (int) dbl(q, "seconds", 30));
                }

                /* /slot?name=&from=&to=  槽位对调（逐格物品操作） */
                case "/slot": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    int from = (int) dbl(q, "from", -1);
                    int to = (int) dbl(q, "to", -1);
                    if (from < 0 || to < 0) return err("缺少参数 from 或 to（0..35）");
                    return c.swapSlots(name, from, to);
                }

                /* /skills 列出技能包；/skill?name=xxx 取全文（11 个，对应 Numen 的知识包） */
                case "/skills":
                    return SkillBook.list();

                case "/skill": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name，先用 /skills 看有哪些");
                    return SkillBook.get(name);
                }

                /* /sandbox?name=&plan=&max=  受限脚本沙箱（walk/attack/follow/wait，分号分隔） */
                /* /lua?name=&script=|file=&ms=   真 Lua 沙箱 */
                case "/lua": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.lua(name, pick(q, "script", null), pick(q, "file", null), (int) dbl(q, "ms", 20000));
                }

                case "/sandbox": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.sandbox(name, pick(q, "plan", ""), (int) dbl(q, "max", 12));
                }

                case "/fight": {
                    String name = pick(q, "name", null);
                    String target = pick(q, "target", null);
                    if (name == null || target == null) return err("缺少参数 name 或 target");
                    return c.fightLoop(name, target, (int) dbl(q, "seconds", 10));
                }

                /* /brain?name=&target=&seconds=&model=   本地模型(Ollama)驱动的战斗循环 */
                case "/brain": {
                    String name = pick(q, "name", null);
                    String target = pick(q, "target", null);
                    if (name == null || target == null) return err("缺少参数 name 或 target");
                    return c.brainLoop(name, target, (int) dbl(q, "seconds", 20),
                            pick(q, "model", null));
                }

                /* /brainask?model=&q=   只问模型不给动作，验证链路 */
                case "/brainask": {
                    return c.brainAsk(pick(q, "model", null), pick(q, "q", null), numParamSafe(q, "timeoutSec", 120));
                }

                /*
                 * /selftest?q=&model=   端到端自检，给自动化用（不需要在游戏里打字）
                 *
                 * 一次验三件事：
                 *   1) 服务端是否就绪（ready）
                 *   2) 本地模型链路（brainOk / brainReply）
                 *   3) 聊天链路（chatOk；会真的走 onPlayerChat 往游戏聊天回一条）
                 * 任何一步抛异常都只记在对应字段里，不中断其它两步。
                 */
                case "/selftest": {
                    MinecraftServer srv = c.server();
                    String qs = pick(q, "q", "用一句话确认你在工作");
                    String model = pick(q, "model", null);

                    String brainReply = "";
                    boolean brainOk = false;
                    try {
                        brainReply = c.brainAsk(model, qs, numParamSafe(q, "timeoutSec", 120));
                        /*
                         * brainAsk 永远会返回一段 JSON 文本（哪怕里面写的是 ok:false），
                         * 所以「非空」不等于「模型答了」。旧版按非空判 brainOk，
                         * 结果超时也报 brainOk:true、把失败藏在字符串里，外行根本看不出来。
                         * 现在只认里面的 state=ready。
                         */
                        brainOk = brainReply != null && brainReply.contains("\"state\":\"ready\"");
                    } catch (Throwable t) {
                        brainReply = "异常: " + t;
                    }

                    boolean chatOk;
                    try {
                        /*
                         * 注意：不要再走 onPlayerChat —— 那会把消息塞进收件箱，
                         * 内置 agent 模式下属实会触发一整轮真实处理（6 轮模型调用、
                         * 真改世界）。自检只验证「能往聊天框发出东西」就够。
                         */
                        MinecraftServer cs = c.server();
                        if (cs == null) {
                            chatOk = false;
                        } else {
                            c.sendChatToGame("[selftest] " + qs, "selftest");
                            chatOk = true;
                        }
                    } catch (Throwable t) {
                        chatOk = false;
                    }

                    return Json.obj(
                            "ok", "true",
                            "ready", srv == null ? "false" : "true",
                            "port", String.valueOf(c.port()),
                            "chatPrefix", Json.q(c.chatPrefix()),
                            "question", Json.q(qs),
                            "backend", Json.q(Brain.providerName()),
                            "brainOk", brainOk ? "true" : "false",
                            "brainState", Json.q(AgentControl.lastBrainState),
                            "verdict", Json.q((srv != null && brainOk && chatOk) ? "healthy"
                                    : ("warming".equals(AgentControl.lastBrainState) ? "warming" : "broken")),
                            "brainReply", Json.q(brainReply),
                            "agentMode", Json.q(c.agentMode()),
                            "agentRunning", BuiltinAgent.running() ? "true" : "false",
                            "chatOk", chatOk ? "true" : "false",
                            "at", String.valueOf(System.currentTimeMillis()));
                }

                /* ------------------ 性格战斗引擎 v1.0（2026-10-19）------------------ */
                /* /learn   战斗学习表：每个风格打了多少、挨了多少、当前防守倾向 */
                case "/learn": {
                    return Json.obj("ok", "true", "learning", CombatCore.Learning.json(),
                            "file", Json.q("mc-agent/combat-learning.txt"));
                }

                /* ------------------ 准则层 v12（2026-11-20）------------------ */
                /* /doctrine?name=&style=&target=  风格/兵种/战术/世界/记忆/学习快照 */
                case "/doctrine": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.doctrine(name, pick(q, "style", "SURVIVOR"), pick(q, "target", ""));
                }

                /* /manage?name=&drop=  背包管理建议；drop=true 才真的丢垃圾 */
                case "/manage": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.manage(name, "true".equals(pick(q, "drop", "false")));
                }

                /* /learning  敌人画像 / 自身训练摘要（从落盘目录直读） */
                case "/learning": {
                    return c.learningInfo();
                }

                /* ------------------------------------------------------------------
                 * 分层军团（军团 → 联邦 → 小队）：默认关，开了才动
                 *   /army/status            看编制、职责、资源份额、各层姿态与报错
                 *   /army/enable?on=true     开关（同时写回 config/mcagent.properties）
                 *   /army/plan               立刻重排一轮（战略/联邦/小队）
                 *   /army/order?objective=&target=&x=&y=&z=   给军团下任务、指定交战目标与锚点
                 *   /army/supply?item=&count= 按职责权重发补给
                 * ------------------------------------------------------------------ */
                case "/army", "/army/status": {
                    return Army.statusJson();
                }
                case "/army/enable": {
                    String on = pick(q, "on", "true");
                    boolean v = !("false".equalsIgnoreCase(on) || "0".equals(on)
                            || "off".equalsIgnoreCase(on) || "no".equalsIgnoreCase(on));
                    return Army.setEnabled(v);
                }
                case "/army/plan": {
                    return Army.planNow();
                }
                case "/army/order": {
                    return Army.order(pick(q, "objective", null), pick(q, "target", null),
                            dbl(q, "x", Double.NaN), dbl(q, "y", Double.NaN), dbl(q, "z", Double.NaN));
                }
                case "/army/supply": {
                    return Army.supply(pick(q, "item", null), (int) dbl(q, "count", 1));
                }
                /* /kit?target=_T1   顶配装备（鞘翅/满附魔甲/剑/长矛/烟花）+ 副手图腾锁 */
                /* /arena?cx=&cz=&y=&size=   50×50 地板 + 四边 4 格围栏，显式落在主世界并回读校验 */
                case "/arena": {
                    return Arena.build((int) dbl(q, "cx", 1024), (int) dbl(q, "cz", 1024),
                            (int) dbl(q, "y", 150), (int) dbl(q, "size", 50));
                }
                /* /army/air?on=1|0   假人是否允许自己起飞 */
                case "/army/air": {
                    return Army.setAirAuto(pick(q, "on", null), pick(q, "reset", null));
                }
                case "/kit": {
                    return Kit.equip(pick(q, "target", null));
                }
                case "/army/doctrine": {
                    return Army.doctrineJson();
                }
                case "/army/report": {
                    return Army.report();
                }
                /* /army/unit?name=_J1   单兵血量/装备/角色，排障用 */
                case "/army/unit": {
                    return Army.unitInfo(pick(q, "name", null));
                }
                /* /army/formation?name=<队名/联邦名，留空=全军团>&f=WEDGE|LINE|...|clear */
                case "/army/formation": {
                    String f = pick(q, "f", null);
                    if (f == null || f.isEmpty() || "clear".equalsIgnoreCase(f)) {
                        return Army.clearFormation();
                    }
                    return Army.forceFormation(pick(q, "name", null), f);
                }
                /* /army/tactic?role=ASSAULT&name=PINCER；name=AUTO 解除 */
                case "/army/tactic": {
                    String name = pick(q, "name", null);
                    if (name == null || name.isEmpty() || "AUTO".equalsIgnoreCase(name)) {
                        return Army.clearTactic();
                    }
                    return Army.forceTactic(pick(q, "role", null), name);
                }
                /* /army/stratagem?role=ASSAULT&name=AVOID_STRONG；name=AUTO 解除 */
                case "/army/stratagem": {
                    String name = pick(q, "name", null);
                    if (name == null || name.isEmpty() || "AUTO".equalsIgnoreCase(name)) {
                        return Army.clearStratagem();
                    }
                    return Army.forceStratagem(pick(q, "role", null), name);
                }

                /* /combat/help   列出全部8种性格及其参数 */
                case "/combat/help": {
                    return Json.obj("ok", "true",
                            "styles", CombatEngine.allStylesJson(),
                            "params", Json.q("aggression,tradeHP,blockBias,coverBias,eatGate,"
                                    + "desperation,ammoWeight,mobility,switchPatience,attritionBias,airAffinity,teamCoop"),
                            "usage", Json.q("GET /combat?selfHp=&selfMaxHp=&targetHp=&targetMaxHp="
                                    + "&distance=&losClear=1&style=RAGE&..."));
                }

                /* /combat/random?tick=   用tickCount取末两位做物理熵随机抽签 */
                case "/combat/random": {
                    long tick = (long) dbl(q, "tick", 0);
                    CombatEngine.StyleParams sp = CombatEngine.randomStyle(tick);
                    return Json.obj("ok", "true",
                            "style", Json.q(sp.name),
                            "desc", Json.q(sp.desc),
                            "r", String.valueOf(tick % 100),
                            "params", Json.obj(
                                    "aggression", fmt(sp.aggression),
                                    "tradeHP", fmt(sp.tradeHP),
                                    "blockBias", fmt(sp.blockBias),
                                    "coverBias", fmt(sp.coverBias),
                                    "eatGate", fmt(sp.eatGate),
                                    "desperation", fmt(sp.desperation),
                                    "ammoWeight", fmt(sp.ammoWeight),
                                    "mobility", fmt(sp.mobility),
                                    "switchPatience", fmt(sp.switchPatience),
                                    "attritionBias", fmt(sp.attritionBias),
                                    "airAffinity", fmt(sp.airAffinity),
                                    "teamCoop", fmt(sp.teamCoop)));
                }

                /* /combat?style=RAGE&selfHp=&selfMaxHp=&targetHp=&targetMaxHp=&distance=&losClear=1&...
                 *   战场态势 + 性格参数 → 下一个动作 */
                case "/combat": {
                    CombatEngine.BattleSnapshot s = new CombatEngine.BattleSnapshot();
                    s.targetName   = pick(q, "target", "enemy");
                    s.selfName     = pick(q, "self", "self");
                    s.selfHp       = dbl(q, "selfHp", 20);
                    s.selfMaxHp    = dbl(q, "selfMaxHp", 20);
                    s.targetHp     = dbl(q, "targetHp", 20);
                    s.targetMaxHp  = dbl(q, "targetMaxHp", 20);
                    s.distance     = dbl(q, "distance", 6);
                    s.losClear     = !"0".equals(pick(q, "losClear", "1"));
                    s.targetAirborne = "1".equals(pick(q, "targetAirborne", "0"));
                    s.targetShield = "1".equals(pick(q, "targetShield", "0"));
                    s.targetHealing= "1".equals(pick(q, "targetHealing", "0"));
                    s.apple        = (int) dbl(q, "appleCount", 0);
                    s.totem        = (int) dbl(q, "totemCount", 0);
                    s.notch        = (int) dbl(q, "notchCount", 0);
                    s.arrow        = (int) dbl(q, "arrowCount", 0);
                    s.firework     = (int) dbl(q, "fireworkCount", 0);
                    s.block        = (int) dbl(q, "blockCount", 0);
                    s.pearl        = (int) dbl(q, "pearlCount", 0);
                    s.bowCount     = (int) dbl(q, "bowCount", 0);
                    s.flightOk     = "1".equals(pick(q, "flightOk", "0"));
                    s.archeryOk    = "1".equals(pick(q, "archeryOk", "0"));
                    s.blockOk      = "1".equals(pick(q, "blockOk", "0"));
                    s.tps          = dbl(q, "tps", 20);
                    s.night        = "1".equals(pick(q, "night", "0"));
                    s.rain         = "1".equals(pick(q, "rain", "0"));
                    s.cave         = "1".equals(pick(q, "cave", "0"));
                    s.water        = "1".equals(pick(q, "water", "0"));
                    s.hazard       = "1".equals(pick(q, "hazard", "0"));
                    s.aerial       = "1".equals(pick(q, "aerial", "0"));
                    s.alliesCount  = (int) dbl(q, "alliesCount", 1);
                    s.enemiesCount = (int) dbl(q, "enemiesCount", 1);
                    s.targetWeapon = pick(q, "targetWeapon", "");

                    CombatEngine.StyleParams sp = CombatEngine.styleFromParam(pick(q, "style", null));
                    if (sp == null) {
                        // 未提供有效性格: 用 tick 物理抽签
                        long tick = c.server() != null ? c.server().getTickCount() : 0L;
                        sp = CombatEngine.randomStyle(tick);
                    }

                    CombatEngine.Decision d = CombatEngine.decide(s, sp);
                    return Json.obj("ok", "true",
                            "decision", Json.q(d.name()),
                            "style", Json.q(sp.name),
                            "params", Json.obj(
                                    "aggression", fmt(sp.aggression),
                                    "tradeHP", fmt(sp.tradeHP),
                                    "blockBias", fmt(sp.blockBias),
                                    "coverBias", fmt(sp.coverBias),
                                    "eatGate", fmt(sp.eatGate),
                                    "desperation", fmt(sp.desperation),
                                    "ammoWeight", fmt(sp.ammoWeight),
                                    "mobility", fmt(sp.mobility)));
                }

                /* /stylefight?name=&target=&seconds=&style=   按风格参数打（CombatEngine 决策） */
                case "/stylefight": {
                    String name = pick(q, "name", null);
                    String target = pick(q, "target", null);
                    if (name == null || target == null) return err("缺少参数 name 或 target");
                    return c.styleFight(name, target, (int) dbl(q, "seconds", 10),
                            pick(q, "style", null));
                }

                case "/spawn": {
                    String name = pick(q, "name", null);
                    if (name == null || name.isEmpty()) {
                        return err("缺少参数 name");
                    }
                    ServerPlayer hb = c.server() == null ? null : c.server().getPlayerList().getPlayerByName(
                            pick(q, "near", null));
                    double x = dbl(q, "x", hb != null ? hb.getX() + 1 : 0);
                    double y = dbl(q, "y", hb != null ? hb.getY() : 64);
                    double z = dbl(q, "z", hb != null ? hb.getZ() : 0);
                    float yaw = (float) dbl(q, "yaw", 0);
                    float pitch = (float) dbl(q, "pitch", 0);
                    String dim = pick(q, "dim", hb != null ? hb.level().dimension().identifier().toString()
                            : "minecraft:overworld");
                    String gm = pick(q, "gamemode", "survival");
                    /*
                     * ?026-10-16 修复】这里原来叫 `ai`、默?true?                     * 并直接喂?createFake 的最后一个参?—?而那个参数其实是 flying?                     *
                     * 后果（实测）：默认生成的假人**会飞**?                     *   flying=true  -> 半空 y=-20 生成后悬空不?                     *   flying=false -> 正常落到地板 y=-32
                     * 玩家原话「他在那儿御空飞行，直接飞走了」就是它?                     * 而且飞着的假人不在活板门旁边，`use` 当然开不了门?                     *
                     * 现在：参数改?flying?*默认 false**（老实站地上）?                     * 旧的 `ai=` 参数被忽略，老调用不会报错，只是不再飞?                     */
                    boolean flying = "true".equalsIgnoreCase(pick(q, "flying", "false"));
                    String e = c.spawnFake(name, x, y, z, yaw, pitch, dim, gm, flying);
                    if (e != null) return err(e);
                    /*
                     * 【2026-11-30 修复】/spawn 以前在“已提交生成”时就返回 true，但假人还没进玩家列表。
                     * 于是紧跟一句 /kit 会拿到 applied=0（找不到这个人），用户看到的就是“刚召出来
                     * 装备没穿上，重跑一次就好”。现在等它真的进世界再回话，最多等 2 秒。
                     */
                    long t0 = System.currentTimeMillis();
                    while (c.findFake(name) == null && System.currentTimeMillis() - t0 < 2000L) {
                        try { Thread.sleep(50L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                    }
                    if (c.findFake(name) == null) {
                        return err("假人 " + name + " 已提交生成，但 2 秒内没进世界（可能卡在登录阶段）");
                    }
                    return Json.obj("ok", "true", "spawned", Json.q(name),
                            "x", Json.num(x), "y", Json.num(y), "z", Json.num(z),
                            "dim", Json.q(dim), "gamemode", Json.q(gm),
                            "flying", flying ? "true" : "false",
                            "joinedInMs", String.valueOf(System.currentTimeMillis() - t0));
                }

                case "/remove": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    String e = c.removeFake(name);
                    return e != null ? err(e) : Json.obj("ok", "true", "removed", Json.q(name));
                }

                case "/player": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    ServerPlayer fp = c.findFake(name);
                    if (fp == null) return err("没有名为 " + name + " 的假人");
                    return Json.obj("ok", "true", "player", c.fakeJson(fp));
                }

                /* ------------------------- 假人控制 ------------------------- */
                /* /action?name=Bot&cmd=move%20forward  —?直接下发 Carpet ?/player 子命?*/
                case "/action": {
                    String name = pick(q, "name", null);
                    String cmd = pick(q, "cmd", null);
                    if (name == null || cmd == null) return err("缺少参数 name 或 cmd");
                    String out = c.runCommandAsServer("player " + name + " " + cmd);
                    if (out == null) return err("服务器未就绪");
                    /*
                     * 命令失败要如实上报。以?runCommandAsServer 永远返回空串?                     * 所以这里无论如何都?ok=true —?Carpet ?未知动作"也看不出来?                     */
                    if (out.startsWith(AgentControl.CMD_FAILED)) {
                        return Json.obj("ok", "false", "command", Json.q(cmd), "error", Json.q(out));
                    }
                    return Json.obj("ok", "true", "command", Json.q(cmd), "result", Json.q(out));
                }

                /* ------------------------- 服务器命?------------------------- */
                /* /cmd?c=setblock%2010%2064%2010%20minecraft:diamond_block */
                case "/cmd": {
                    String cmd = pick(q, "c", null);
                    if (cmd == null && body != null && !body.isEmpty()) cmd = Json.field(body, "command");
                    if (cmd == null || cmd.isEmpty()) return err("缺少参数 c（命令，不带斜杠）");
                    if (cmd.startsWith("/")) cmd = cmd.substring(1);
                    String out = c.runCommandAsServer(cmd);
                    if (out == null) return err("命令执行失败（服务器未就绪？）");
                    if (out.startsWith(AgentControl.CMD_FAILED)) return err(out);
                    return Json.obj("ok", "true", "command", Json.q(cmd), "result", Json.q(out));
                }

                /* ---------------------- DivZero 对齐：其余服务端功能 ---------------------- */

                /* /summon?entity=&x=&y=&z=&nbt=   原生生成实体（含 NBT） */
                case "/summon": {
                    String ent = pick(q, "entity", null);
                    if (ent == null || !ent.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
                        return err("entity 必须是命名空间 ID，如 minecraft:zombie");
                    }
                    String nbt = pick(q, "nbt", null);
                    if (nbt != null && nbt.length() > 8192) return err("nbt 超过 8 KiB 上限");
                    StringBuilder cmd = new StringBuilder("summon ").append(ent);
                    if (has(q, "x") && has(q, "y") && has(q, "z")) {
                        cmd.append(' ').append((int) dbl(q, "x", 0)).append(' ')
                                .append((int) dbl(q, "y", 0)).append(' ')
                                .append((int) dbl(q, "z", 0));
                    } else if (has(q, "at")) {
                        String at = pick(q, "at", null);
                        if (c.server() == null || c.server().getPlayerList().getPlayerByName(at) == null) {
                            return err("找不到 at 玩家 " + at);
                        }
                        cmd.insert(0, "execute at " + at + " run ");
                        cmd.append(" ~ ~ ~");
                    }
                    if (nbt != null && !nbt.isBlank()) cmd.append(' ').append(nbt);
                    String out = c.runCommandAsServer(cmd.toString());
                    boolean ok = out != null && !out.startsWith(AgentControl.CMD_FAILED);
                    return Json.obj("ok", ok ? "true" : "false", "command", Json.q(cmd.toString()),
                            "result", Json.q(out == null ? "" : out));
                }

                /* /effect?name=&action=list|give|remove|clear&effect=&seconds=&amplifier= */
                case "/effect": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return WorldTools.effect(c.server(), name,
                            pick(q, "action", "list"),
                            pick(q, "effect", null),
                            (int) dbl(q, "seconds", 30),
                            (int) dbl(q, "amplifier", 0),
                            !"false".equalsIgnoreCase(pick(q, "hideParticles", "true")));
                }

                /* /item?name=&action=name|lore|clear&text=   改主手物品名称/描述 */
                case "/item": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return WorldTools.item(c.server(), name,
                            pick(q, "action", null), pick(q, "text", null),
                            (int) dbl(q, "level", 1));
                }

                /* /enchant?name=&enchantment=&level=   给主手物品附魔 */
                case "/enchant": {
                    String name = pick(q, "name", null);
                    String ench = pick(q, "enchantment", null);
                    if (name == null || ench == null) return err("缺少参数 name 或 enchantment");
                    return WorldTools.enchant(c, name, ench, (int) dbl(q, "level", 1));
                }

                /* /cmd/page?c=&page=&size=   完整命令输出分页（不截断） */
                case "/cmd/page": {
                    String cmd = pick(q, "c", null);
                    if (cmd == null && body != null && !body.isEmpty()) cmd = Json.field(body, "command");
                    if (cmd == null || cmd.isEmpty()) return err("缺少参数 c（命令，不带斜杠）");
                    if (cmd.startsWith("/")) cmd = cmd.substring(1);
                    return WorldTools.commandPage(c, cmd,
                            (int) dbl(q, "page", 1), (int) dbl(q, "size", 40));
                }

                /* /scanvolume?from=x,y,z&to=x,y,z&cursor=&max=&only=&dim=   4096³ 游标分页扫描 */
                case "/scanvolume": {
                    int[] from = vec3(q, "from");
                    int[] to = vec3(q, "to");
                    if (from == null || to == null) return err("需要 from=x,y,z 与 to=x,y,z");
                    return WorldTools.scanVolume(c.server(), pick(q, "dim", null),
                            from[0], from[1], from[2], to[0], to[1], to[2],
                            (long) dbl(q, "cursor", 0), (int) dbl(q, "max", 5000),
                            pick(q, "only", null));
                }

                /* /geom?shape=line|box|plane|wall|cylinder|sphere|dome|bezier&from=&to=&block=&hollow=&radius=&segments=&control= */
                case "/geom": {
                    int[] from = vec3(q, "from");
                    int[] to = vec3(q, "to");
                    if (from == null || to == null) return err("需要 from=x,y,z 与 to=x,y,z");
                    return WorldTools.geometry(c.server(), pick(q, "shape", "line"),
                            pick(q, "dim", null), from, to, vec3(q, "control"),
                            pick(q, "block", "minecraft:stone"),
                            "true".equalsIgnoreCase(pick(q, "hollow", "false")),
                            (int) dbl(q, "radius", 8),
                            (int) dbl(q, "segments", 64));
                }

                case "/geom/undo":
                    return WorldTools.geometryUndo(c.server(), (int) dbl(q, "steps", 1));

                case "/geom/status":
                    return WorldTools.geometryStatus();

                /* /schemimport?name=x.schem&x=&y=&z=&max=&replace=   导入 Sponge .schem 并放置 */
                case "/schemimport": {
                    String sn = pick(q, "name", null);
                    if (sn == null) return err("缺少参数 name（投影文件名）");
                    java.io.File sf = c.projectionFile(sn);
                    if (sf == null || !sf.isFile()) return err("找不到投影或路径越界: " + sn);
                    if (!sn.toLowerCase().endsWith(".schem")) {
                        return err("当前 /schemimport 只支持 Sponge .schem；.litematic 用 /schembuild");
                    }
                    return WorldTools.importSchematic(c.server(), sf,
                            (int) dbl(q, "x", 0), (int) dbl(q, "y", 64), (int) dbl(q, "z", 0),
                            pick(q, "dim", null), (int) dbl(q, "max", 50000),
                            !"false".equalsIgnoreCase(pick(q, "replace", "true")));
                }

                /* /file/list?path=&max=   安全文件区列目录 */
                case "/file/list":
                    return WorldTools.fileList(c.server(), pick(q, "path", ""), (int) dbl(q, "max", 200));

                case "/file/read": {
                    String fp = pick(q, "path", null);
                    if (fp == null) return err("缺少参数 path");
                    return WorldTools.fileRead(c.server(), fp, (int) dbl(q, "max", 262144));
                }

                case "/file/write": {
                    String fp = pick(q, "path", null);
                    String text = pick(q, "text", null);
                    if (fp == null || text == null) return err("缺少参数 path 或 text");
                    return WorldTools.fileWrite(c.server(), fp, text,
                            "true".equalsIgnoreCase(pick(q, "append", "false")));
                }

                case "/file/zip": {
                    String fp = pick(q, "path", "");
                    return WorldTools.fileZip(c.server(), fp, pick(q, "out", "bundle.zip"));
                }

                /* /web?q=   公网搜索；/web/fetch?url=   抓网页正文 */
                case "/web": {
                    String qq = pick(q, "q", null);
                    if (qq == null) return err("缺少参数 q");
                    return WorldTools.webSearch(qq, (int) dbl(q, "max", 10));
                }

                case "/web/fetch": {
                    String url = pick(q, "url", null);
                    if (url == null) return err("缺少参数 url");
                    return WorldTools.webFetch(url, (int) dbl(q, "max", 20000));
                }

                /* ------------------------- 干活：挖 / ?/ ?/ ?------------------------- */
                /*
                 * /mine?name=<假人>&coords=x,y,z;x,y,z   ? x1,y1,z1-x2,y2,z2
                 * 让假人亲手破坏方块（掉落物、音效都是原生的?                 */
                case "/mine": {
                    String name = pick(q, "name", null);
                    String coords = pick(q, "coords", null);
                    if (name == null || coords == null) return err("缺少参数 name 或 coords");
                    return c.mine(name, coords, !"false".equalsIgnoreCase(pick(q, "collect", "true")));
                }

                /*
                 * /demolish?name=<假人>&x1=&y1=&z1=&x2=&y2=&z2=&keepOres=false&max=50000
                 * 清空一个立方体区域
                 */
                case "/demolish": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    int x1 = (int) dbl(q, "x1", Double.NaN), y1 = (int) dbl(q, "y1", Double.NaN), z1 = (int) dbl(q, "z1", Double.NaN);
                    int x2 = (int) dbl(q, "x2", Double.NaN), y2 = (int) dbl(q, "y2", Double.NaN), z2 = (int) dbl(q, "z2", Double.NaN);
                    if (!has(q, "x1") || !has(q, "y1") || !has(q, "z1")
                            || !has(q, "x2") || !has(q, "y2") || !has(q, "z2")) {
                        return err("需要 x1 y1 z1 x2 y2 z2 六个坐标");
                    }
                    boolean keepOres = "true".equalsIgnoreCase(pick(q, "keepOres", "false"));
                    int max = (int) dbl(q, "max", 50000);
                    if (max < 1) max = 1;
                    if (max > 500000) max = 500000;
                    return c.demolish(name, x1, y1, z1, x2, y2, z2, keepOres, max);
                }

                /* /tp?name=<假人>&x=&y=&z=[&dim=]   直接传送（给了 dim 就跨维度?*/
                case "/tp": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    double tx = dbl(q, "x", Double.NaN), ty = dbl(q, "y", Double.NaN), tz = dbl(q, "z", Double.NaN);
                    if (Double.isNaN(tx) || Double.isNaN(ty) || Double.isNaN(tz)) return err("需要 x y z");
                    return c.teleportFake(name, tx, ty, tz, pick(q, "dim", null));
                }

                /* /tpto?name=<假人>&to=<玩家?   传送到某个玩家身边（自己找空位落脚?*/
                case "/tpto": {
                    String name = pick(q, "name", null);
                    String to = pick(q, "to", null);
                    if (name == null || to == null) return err("缺少参数 name 或 to");
                    return c.teleportFakeTo(name, to);
                }

                /*
                 * /lookat?name=<假人>&x=&y=&z=   让假人精确看向一个点?                 *
                 * Carpet ?look 只有 north/south/east/west/up/down 六个固定方向?                 * 瞄不?那个具体的活板门"。?use/attack 都是按视线做射线检测的 —?                 * 瞄不准，右键就点不到任何东西?                 */
                case "/lookat": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    double lx = dbl(q, "x", Double.NaN), ly = dbl(q, "y", Double.NaN), lz = dbl(q, "z", Double.NaN);
                    if (Double.isNaN(lx) || Double.isNaN(ly) || Double.isNaN(lz)) return err("需要 x y z");
                    return c.lookAtPoint(name, lx, ly, lz);
                }

                /*
                 * /useat?name=<假人>&x=&y=&z=   对准那个方块右键一次?                 * 可交互方块：?/ 活板?/ 按钮 / 拉杆 / 箱子 / 工作?/ 熔炉?                 * 这是 /action use ?*精确?*（先瞄准再点），
                 * 距离超过 4.5 格会直接报错并告诉你差多远?                 */
                case "/useat": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    double ux = dbl(q, "x", Double.NaN), uy = dbl(q, "y", Double.NaN), uz = dbl(q, "z", Double.NaN);
                    if (Double.isNaN(ux) || Double.isNaN(uy) || Double.isNaN(uz)) return err("需要 x y z");
                    return c.useAt(name, ux, uy, uz);
                }

                /* ---------------- 以下四个是照 Numen 的任务类型补的 ---------------- */

                /* /mlg?name=   立刻试一次落地水（要有水桶；不等真下落，方便验证） */
                case "/mlg": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.mlgOnce(name);
                }

                /* /survive?on=1   生存反射总开关（饿了自己吃 / 卡墙自救 / 被围撤退 / 落地水 / 憋气上浮） */
                case "/survive": {
                    if (has(q, "on")) {
                        Survival.on = !"0".equals(pick(q, "on", "1"));
                    }
                    return Survival.json();
                }

                /* /eat?name=   饿了自己吃（对应 EatCompanionTask） */
                case "/eat": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.eat(name);
                }

                /* /locate?kind=biome|structure&id=plains&name=   找最近的群系/结构
                 * （对应 LocateBiome / LocateStructure 两个任务） */
                case "/locate": {
                    String kind = pick(q, "kind", null);
                    String id = pick(q, "id", null);
                    if (kind == null || id == null) return err("需要 kind（biome|structure）和 id");
                    return c.locate(pick(q, "name", ""), kind, id);
                }

                /* /interact?name=&target=   对着某个实体右键一次
                 * （对应 InteractEntityCompanionTask：挤奶/剪羊毛/开交易） */
                case "/interact": {
                    String name = pick(q, "name", null);
                    String target = pick(q, "target", null);
                    if (name == null || target == null) return err("需要 name 和 target");
                    return c.interactEntity(name, target);
                }

                /* /unequip?name=&slot=head|chest|legs|feet|offhand|mainhand
                 * （对应 UnequipCompanionTask） */
                case "/unequip": {
                    String name = pick(q, "name", null);
                    String slot = pick(q, "slot", null);
                    if (name == null || slot == null) return err("需要 name 和 slot");
                    return c.unequip(name, slot);
                }

                /* /walk?name=&x=&y=&z=&stepMs=   A* 寻路走过?*/
                case "/walk": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    /*
                     * ?026-10-17 修：垃圾坐标会被静默当成 0?                     * 原来??(int) 转换、再?has()"?                     *   x=abc ?dbl 返回 NaN ?(int)NaN == 0 ?has() 通过 ?真的?(0, y, z)
                     * 实测 `/walk?name=_T&x=abc&y=-32&z=11` 返回「找不到通往 (0,-32,11) 的路」，
                     * 而同样的输入 `/tp` 却报「需要 x y z」—?两套行为不一致，且错的那套是**静默**的?                     * 现在?/tp 对齐：先?NaN，再?int?                     */
                    double dx0 = dbl(q, "x", Double.NaN), dy0 = dbl(q, "y", Double.NaN), dz0 = dbl(q, "z", Double.NaN);
                    if (!has(q, "x") || !has(q, "y") || !has(q, "z")
                            || Double.isNaN(dx0) || Double.isNaN(dy0) || Double.isNaN(dz0)) {
                        return err("需要 x y z（三个都必须是数字）");
                    }
                    int tx = (int) dx0, ty = (int) dy0, tz = (int) dz0;
                    int stepMs = (int) dbl(q, "stepMs", 0);
                    if (stepMs < 0) stepMs = 0;
                    if (stepMs > 2000) stepMs = 2000;
                    int maxNodes = (int) dbl(q, "maxNodes", 20000);
                    /*
                     * ?026-10-16 修】maxNodes 原来没有任何钳制：紧邻的 stepMs 钳了 0~2000?                     * 它却是原样下发。一?/walk?...&maxNodes=2000000000 就能让服务器主线?                     * ?A* 里跑?open 集耗尽 —?gScore/cameFrom 持续增长直接 OOM?                     * 而且 call() ?60 秒超时只让客户端收到错误，主线程不会停?                     */
                    if (maxNodes < 1000) maxNodes = 1000;
                    if (maxNodes > 50000) maxNodes = 50000;
                    String out = c.walkManual(name, tx, ty, tz, stepMs, maxNodes);
                    /*
                     * 【2026-12-02】默认等一段真实结果再返回。
                     * 旧行为是“提交即 ok:true”，哪怕前面是墙、是水、A* 根本没路。
                     * wait=0 可恢复异步；异步时用 /walk/status 查 state。
                     * 注意 Json.obj 会把 "true"/"false" 直接输出成布尔量，所以这里不能
                     * 按带引号的字符串去匹配（第一版就是这样漏掉的）。
                     */
                    long wait = (long) dbl(q, "wait", 15000);
                    if (wait < 0) wait = 0;
                    if (wait > 60000) wait = 60000;
                    boolean submitted = out.contains("\"walking\":true")
                            || out.contains("\"walking\":\"true\"");
                    if (wait == 0 || !submitted) return out;
                    long until = System.currentTimeMillis() + wait;
                    while (System.currentTimeMillis() < until) {
                        String st = c.walkStatus(name);
                        if (!st.contains("\"state\":\"walking\"")) return c.walkResult(name);
                        try { Thread.sleep(120L); } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                    c.noteWalkWaitTimeout(name, wait);
                    return c.walkResult(name);
                }

                /* /walk/status?name=   查最近一次行走的真实状态：walking/arrived/failed/timeout */
                case "/walk/status": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.walkStatus(name);
                }

                /* /give?name=&item=&count=   给假人物?*/
                case "/give": {
                    String name = pick(q, "name", null);
                    String item = pick(q, "item", null);
                    if (name == null || item == null) return err("缺少参数 name 或 item");
                    int count = (int) dbl(q, "count", 1);
                    return c.giveFake(name, item, count);
                }

                /* /place?name=&x=&y=&z=&block=  放一个方?*/
                case "/place": {
                    String name = pick(q, "name", null);
                    String block = pick(q, "block", null);
                    if (name == null || block == null) return err("缺少参数 name 或 block");
                    /*
                     * 省事写法：不给 x/y/z，只给 near=<实体名>（通常就是叫你的玩家），
                     * 就放到对方脚下（~ ~-1 ~）。实测模型很爱这么用"脚下"这种相对说法，
                     * 逼它先查坐标再算一遍反而容易错。
                     */
                    if (!has(q, "x") && has(q, "y") && !has(q, "z")) { /* 占位，不会命中 */ }
                    if (!has(q, "x") && !has(q, "y") && !has(q, "z")) {
                        String near = pick(q, "near", null);
                        if (near != null && !near.isEmpty()) {
                            String cmd = "execute at " + near + " run setblock ~ ~-1 ~ " + block;
                            String out = c.runCommandAsServer(cmd);
                            if (out == null) return err("命令执行失败（服务器未就绪？）");
                            if (out.startsWith(AgentControl.CMD_FAILED)) return err(out);
                            return Json.obj("ok", "true", "near", Json.q(near), "block", Json.q(block),
                                    "command", Json.q(cmd), "result", Json.q(out));
                        }
                    }
                    int px = (int) dbl(q, "x", Double.NaN), py = (int) dbl(q, "y", Double.NaN), pz = (int) dbl(q, "z", Double.NaN);
                    if (!has(q, "x") || !has(q, "y") || !has(q, "z")) return err("需要 x y z（或给 near=<玩家名> 放其脚下）");
                    return c.placeBlock(name, px, py, pz, block);
                }

                /* ------------------------- 取物 / 找物 / 仓库索引 ------------------------- */
                /* /chest?x=&y=&z=&dim=   读一个容器并存进索引 */
                case "/chest": {
                    int x = (int) dbl(q, "x", Double.NaN), y = (int) dbl(q, "y", Double.NaN), z = (int) dbl(q, "z", Double.NaN);
                    if (!has(q, "x") || !has(q, "y") || !has(q, "z")) return err("需要 x y z");
                    return c.readChest(x, y, z, pick(q, "dim", null));
                }

                /* /clearcontainer?name=&x=&y=&z=[&how=drop|give]   安全清容器：先取内容物，再拆方块 */
                case "/clearcontainer": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    double cdx = dbl(q, "x", Double.NaN), cdy = dbl(q, "y", Double.NaN), cdz = dbl(q, "z", Double.NaN);
                    if (!has(q, "x") || !has(q, "y") || !has(q, "z")
                            || Double.isNaN(cdx) || Double.isNaN(cdy) || Double.isNaN(cdz)) {
                        return err("需要 x y z（三个都必须是数字）");
                    }
                    return c.clearContainer(name, (int) cdx, (int) cdy, (int) cdz, pick(q, "how", "drop"));
                }

                /* /take?name=&x=&y=&z=&item=&count=   从箱子往假人背包搬东?*/
                case "/take": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    int x = (int) dbl(q, "x", Double.NaN), y = (int) dbl(q, "y", Double.NaN), z = (int) dbl(q, "z", Double.NaN);
                    if (!has(q, "x") || !has(q, "y") || !has(q, "z")) return err("需要 x y z");
                    String item = pick(q, "item", null);
                    int count = (int) dbl(q, "count", -1);
                    return c.takeFromChest(name, x, y, z, pick(q, "dim", null), item, count);
                }

                /* /index?radius=N[&x=&y=&z=&dim=]   扫描区域，把所有容器记进索?*/
                case "/index": {
                    int radius = (int) dbl(q, "radius", 24);
                    if (radius < 1) radius = 1;
                    if (radius > 64) radius = 64;
                    return c.indexContainers(dbl(q, "x", Double.NaN), dbl(q, "y", Double.NaN), dbl(q, "z", Double.NaN),
                            radius, pick(q, "dim", null));
                }

                /* /find?item=&dim=   按记忆找"哪个箱子有它" */
                case "/find": {
                    String item = pick(q, "item", null);
                    if (item == null || item.isEmpty()) return err("缺少参数 item");
                    return c.findItem(item, pick(q, "dim", null));
                }

                /* /memory   看记忆状态（箱子数、标记、笔记） */
                case "/memory":
                    return c.memoryStatus();

                /* /mark?kind=&x=&y=&z=&note=   打标记（记地图） */
                case "/mark": {
                    int x = (int) dbl(q, "x", Double.NaN), y = (int) dbl(q, "y", Double.NaN), z = (int) dbl(q, "z", Double.NaN);
                    if (!has(q, "x") || !has(q, "y") || !has(q, "z")) return err("需要 x y z");
                    return c.markPlace(pick(q, "kind", "misc"), x, y, z, pick(q, "dim", null), pick(q, "note", ""));
                }

                /* /note?key=&value=   存一条笔?*/
                case "/note": {
                    String k = pick(q, "key", null);
                    if (k == null) return err("缺少参数 key");
                    return c.putNote(k, pick(q, "value", ""));
                }

                /* /drop?name=&item=&count=   从假人背包丢?*/
                case "/dropout": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.dropFromFake(name, pick(q, "item", null), (int) dbl(q, "count", -1));
                }

                /* ------------------------- 投影（按图施工） ------------------------- */
                /* /schematics   列出投影文件 */
                case "/schematics":
                    return c.listSchematics();

                /* /schematic?name=xxx.litematic&top=40   读投影，返回方块统计 */
                case "/schematic": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.readSchematic(name, (int) dbl(q, "top", 40));
                }

                /* /craftauto?name=&item=&times=&depth=   递归合成（中间品自动先做?*/
                case "/craftauto": {
                    String name = pick(q, "name", null);
                    String item = pick(q, "item", null);
                    if (name == null || item == null) return err("缺少参数 name 或 item");
                    int times = (int) dbl(q, "times", 1);
                    if (times < 1) times = 1;
                    if (times > 64) times = 64;
                    int depth = (int) dbl(q, "depth", 24);
                    if (depth < 4) depth = 4;
                    if (depth > 100) depth = 100;
                    return c.craftAuto(name, item, times, depth);
                }

                /* /smelt?name=&item=&fuel=&count=   放熔炉烧东西 */
                case "/smelt": {
                    String name = pick(q, "name", null);
                    String item = pick(q, "item", null);
                    if (name == null || item == null) return err("缺少参数 name 或 item");
                    return c.smelt(name, item, pick(q, "fuel", null), (int) dbl(q, "count", 1));
                }

                /* ------------------------- 按图施工 ------------------------- */
                /*
                 * /schembuild?name=<假人>&schem=<文件?&region=-1&ox=&oy=&oz=&max=&dryRun=
                 * 按投影把方块逐块放到世界。材料从假人背包扣，缺料如实报告?                 * dryRun=true 只试算不放?                 */
                case "/schembuild": {
                    String name = pick(q, "name", null);
                    String schem = pick(q, "schem", null);
                    if (name == null || schem == null) return err("缺少参数 name 或 schem");
                    int region = (int) dbl(q, "region", -1);
                    int ox = (int) dbl(q, "ox", 0), oy = (int) dbl(q, "oy", 0), oz = (int) dbl(q, "oz", 0);
                    int max = (int) dbl(q, "max", 4096);
                    if (max < 1) max = 1;
                    if (max > 200000) max = 200000;
                    boolean dry = "true".equalsIgnoreCase(pick(q, "dryRun", "false"));
                    return c.schemBuild(name, schem, region, ox, oy, oz, max, dry);
                }

                /* /schemcheck?name=&schem=&region=   材料对账 */
                case "/schemcheck": {
                    String schem = pick(q, "schem", null);
                    if (schem == null) return err("缺少参数 schem");
                    return c.schemCheck(pick(q, "name", null), schem, (int) dbl(q, "region", -1));
                }

                /* ------------------------- 合成（生存模式命门）------------------------- */
                /*
                 * /craft?name=<假人>&item=<物品>&times=N
                 * 让假人用自己背包里的材料合成?×3 ?2×2 都试?                 */
                case "/craft": {
                    String name = pick(q, "name", null);
                    String item = pick(q, "item", null);
                    if (name == null || item == null) return err("缺少参数 name 或 item");
                    int times = (int) dbl(q, "times", 1);
                    if (times < 1) times = 1;
                    if (times > 64) times = 64;
                    return c.craft(name, item, times);
                }

                /* /craftable?name=<假人>   列出它现在能做什?*/
                case "/craftable": {
                    String name = pick(q, "name", null);
                    if (name == null) return err("缺少参数 name");
                    return c.craftable(name);
                }

                /* ------------------------- 读地形（AI ?眼睛"?------------------------ */
                /*
                 * /scan?x=&y=&z=&radius=&max=
                 * 扫描?(x,y,z) 为中心、radius 为半径的立方区域，列出非空气方块?                 * 没有这个接口，AI 就只能靠截图猜地形，无法精确指挥假人?放?                 * 默认 max=2000 防止返回体过大?                 * ?x/y/z 未给，则默认?dim 里玩家附近扫?                 */
                case "/scan": {
                    double sx = dbl(q, "x", Double.NaN);
                    double sy = dbl(q, "y", Double.NaN);
                    double sz = dbl(q, "z", Double.NaN);
                    /*
                     * 【2026-11-30 修】这里原来先把 radius 钳到 1..32 再交给 c.scan()，
                     * 于是 scan 里再钳一次时永远看不出"被钳过"，radiusClamped 恒为 false：
                     * `/scan?radius=999` 实际用 32 却报 radiusClamped=false。
                     * 现在把钳制交给 scan 自己做（只有它能如实回传），这里原样透传。
                     */
                    int radius = (int) dbl(q, "radius", 8);
                    int max = (int) dbl(q, "max", 2000);
                    if (max < 1) max = 1;
                    if (max > 20000) max = 20000;
                    String only = pick(q, "only", null);   /* 可选：只列出包含该子串的方?*/
                    String dimName = pick(q, "dim", null);
                    return c.scan(sx, sy, sz, radius, max, only, dimName);
                }

                /* 从假?玩家视角打一条射线，看前方第一个方?*/
                case "/ray": {
                    String name = pick(q, "name", null);
                    double dist = dbl(q, "dist", 5);
                    if (dist < 1) dist = 1;
                    if (dist > 64) dist = 64;
                    return c.ray(name, dist);
                }

                /* ------------------------- 聊天：收/?------------------------- */
                /* 长轮询取消息，wait 毫秒（默?25000，最?60000?*/
                case "/chat/inbox": {
                    if ("builtin".equals(c.agentMode())) {
                        return Json.obj("ok", "true", "count", "0", "mode", Json.q("builtin"),
                                "note", Json.q("agent.mode=builtin：收件箱由模组自己消费（内置 agent 回路），"
                                        + "外部程序轮询会拿不到消息。要让外部程序接管，把 agent.mode 改成"
                                        + " external 再重启游戏"));
                    }
                    long wait = (long) dbl(q, "wait", 25000);
                    if (wait < 0) wait = 0;
                    if (wait > 60000) wait = 60000;
                    List<String> msgs = c.drainInbox(wait);
                    return Json.obj("ok", "true", "count", String.valueOf(msgs.size()), "messages", Json.arr(msgs));
                }

                /* ?AI 的回复打到聊天框 */
                case "/chat/send": {
                    String text = pick(q, "text", null);
                    if (text == null && body != null && !body.isEmpty()) text = Json.field(body, "text");
                    if (text == null || text.isEmpty()) return err("缺少参数 text");
                    String as = pick(q, "as", null);
                    c.sendChatToGame(text, as);
                    return Json.obj("ok", "true", "sent", Json.q(text));
                }

                /* 清空收件?*/
                case "/chat/clear": {
                    c.drainInbox(0);
                    return Json.obj("ok", "true");
                }

                /* ------------------------- 内置 agent ------------------------- */
                /*
                 * /agent — 内置回路状态：模式、是否在跑、当前是否忙、上一轮用了
                 * 几步、每一步调了什么、最近错误。调试时先看这个。
                 */
                case "/agent": {
                    return Json.obj(
                            "ok", "true",
                            "mode", Json.q(c.agentMode()),
                            "running", BuiltinAgent.running() ? "true" : "false",
                            "busy", BuiltinAgent.busy() ? "true" : "false",
                            "maxSteps", String.valueOf(c.agentMaxSteps()),
                            "backend", Json.q(Brain.providerName()),
                            "key", Json.q(Brain.maskedKey()),
                            "tier", Json.q(Brain.tier()),
                            "model", Json.q(Brain.tierModel()),
                            "lastSteps", String.valueOf(BuiltinAgent.lastSteps()),
                            "lastUser", Json.q(BuiltinAgent.lastUser()),
                            "lastReply", Json.q(BuiltinAgent.lastReply()),
                            "lastError", Json.q(BuiltinAgent.lastError()),
                            "trace", Json.q(BuiltinAgent.lastTrace()),
                            "history", String.valueOf(BuiltinAgent.historySize()));
                }

                /*
                 * /tier            — 看当前档位
                 * /tier?set=pro    — 切档（内存生效，重启回到配置文件的值）
                 */
                case "/tier": {
                    String set = pick(q, "set", null);
                    if (set == null) set = pick(q, "t", null);
                    if (set != null && !set.trim().isEmpty()) {
                        Brain.setTier(set);
                    }
                    return Json.obj(
                            "ok", "true",
                            "tier", Json.q(Brain.tier()),
                            "model", Json.q(Brain.tierModel()),
                            "reasoner", Brain.reasonerActive() ? "true" : "false",
                            "note", Json.q(Brain.tierNote()),
                            "howto", Json.q("GET /tier?set=eco|standard|pro|custom（只改内存，重启回配置）"));
                }

                /*
                 * /agentask?text=... — 不经过游戏聊天框，直接让内置 agent 跑一轮。
                 * 用来验证「填了 key 到底能不能干活」，也是自动化测试的入口。
                 */
                case "/agentask": {
                    if (!"builtin".equals(c.agentMode())) {
                        return err("agent.mode=external，内置回路没开；改回 builtin 再试");
                    }
                    String text = pick(q, "text", null);
                    if (text == null && body != null && !body.isEmpty()) text = Json.field(body, "text");
                    if (text == null || text.trim().isEmpty()) return err("缺少参数 text");
                    String from = pick(q, "from", "Player");
                    String reply = BuiltinAgent.ask(from, text);
                    return Json.obj(
                            "ok", BuiltinAgent.lastError().isEmpty() ? "true" : "false",
                            "reply", Json.q(reply),
                            "steps", String.valueOf(BuiltinAgent.lastSteps()),
                            "error", Json.q(BuiltinAgent.lastError()),
                            "trace", Json.q(BuiltinAgent.lastTrace()));
                }

                /* ------------------------- 便捷世界操作 ------------------------- */
                /* 批量方块?build?blocks=x,y,z,block;x,y,z,block */
                case "/build": {
                    String spec = pick(q, "blocks", null);
                    if (spec == null || spec.isEmpty()) return err("缺少参数 blocks");
                    int n = 0;
                    List<String> failed = new ArrayList<>();
                    for (String one : spec.split(";")) {
                        if (one.trim().isEmpty()) continue;
                        String[] parts = one.split(",");
                        if (parts.length < 4) {
                            failed.add(one);
                            continue;
                        }
                        try {
                            int bx = Integer.parseInt(parts[0].trim());
                            int by = Integer.parseInt(parts[1].trim());
                            int bz = Integer.parseInt(parts[2].trim());
                            StringBuilder blk = new StringBuilder();
                            for (int i = 3; i < parts.length; i++) {
                                if (i > 3) blk.append(',');
                                blk.append(parts[i].trim());
                            }
                            String out = c.runCommandAsServer(
                                    "setblock " + bx + " " + by + " " + bz + " " + blk);
                            /*
                             * ?026-10-16】原来判的是 "命令执行异常" 前缀?                             * runCommandAsServer 改成返回真实反馈后不再产生那个前缀?                             * 这个判断会永远为 false —?放不下的方块会被算成成功?                             * 现在统一?AgentControl.CMD_FAILED?                             */
                            if (out == null || out.startsWith(AgentControl.CMD_FAILED)) {
                                failed.add(one);
                            } else {
                                n++;
                            }
                        } catch (NumberFormatException ex) {
                            failed.add(one);
                        }
                    }
                    return Json.obj("ok", failed.isEmpty() ? "true" : "false",
                            "placed", String.valueOf(n),
                            "failed", Json.arr(toQ(failed)));
                }

                default:
                    /*
                     * 【2026-12-02】这里原来抄了一份手工维护的接口表，早已落后于真实路由
                     * （少 /tpto /lookat /useat /scan /craft /army/* 等）。现在统一指向 /help，
                     * 不再维护第二份会过期的清单。
                     */
                    return err("未知接口: " + path + "（GET /help 列出全部接口）");
            }
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 接口 {} 异常", path, t);
            return err(String.valueOf(t));
        }
    }

    /* ------------------------------- 小工?------------------------------- */

    /** 取数值参数：缺省或写错都回默认值，不抛异常、不把 500 甩给调用方。 */
    private static int numParamSafe(Map<String, String> q, String key, int def) {
        try {
            String v = pick(q, key, null);
            if (v == null || v.trim().isEmpty()) return def;
            int n = Integer.parseInt(v.trim());
            return n > 0 ? n : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static String pick(Map<String, String> q, String key, String def) {
        String v = q.get(key);
        return v == null ? def : v;
    }

    /**
     * 参数是否真的出现?query 里?     *
     * ── 为什么需要它?026-10-16 修）────────────────────────────────
     * 原来六处"缺少坐标"的校验是这么写的?     *     int tx = (int) dbl(q, "x", Double.NaN), ...;
     *     if (Double.isNaN(tx) || ...) return err("需要 x y z");
     * ?JLS 规定 NaN 收窄?int ?0，于?`Double.isNaN(0)` 恒为 false —?     * **这行校验是死代码，永远不会触?*?     *
     * 后果不是报错，而是静默作用?(0,0,0)?     * `/take?name=Bot&item=iron` 少写坐标，会先把假人传送到 (0.5, 1, 0.5)?     * 调用方少写一个参数就得到"看似成功"的错位操作?     *
     * 所以缺参判断必须看"键在不在"，而不是看解析出来的数值?     */
    private static boolean has(Map<String, String> q, String key) {
        String v = q.get(key);
        return v != null && !v.trim().isEmpty();
    }

    private static double dbl(Map<String, String> q, String key, double def) {
        String v = q.get(key);
        if (v == null) return def;
        try {
            return Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static int[] vec3(Map<String, String> q, String key) {
        String v = pick(q, key, null);
        if (v == null) return null;
        String[] p = v.trim().split("[,;\\s]+");
        if (p.length < 3) return null;
        try {
            return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static List<String> toQ(List<String> in) {
        List<String> out = new ArrayList<>();
        for (String s : in) out.add(Json.q(s));
        return out;
    }

    private static String err(String message) {
        return Json.obj("ok", "false", "error", Json.q(message));
    }

    /** 保留 2 位小数（与 CombatEngine.fmt 一致）。 */
    private static String fmt(double v) {
        return CombatEngine.fmt(v);
    }
}
