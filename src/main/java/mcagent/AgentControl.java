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
 * 控制核心：假人管理 + 命令执行 + 聊天收发。
 *
 * 所有触碰游戏世界的操作都通过 server.execute() 排队到服务器主线程，
 * HTTP 线程只负责收集参数和等待结果。
 */
final class AgentControl {

    public static final AgentControl INSTANCE = new AgentControl();

    /* ------------------------------- 配置 ------------------------------- */
    /*
     * 默认前缀用 '<<'。
     *
     * 为什么不能用 '//'：Minecraft 客户端的 ChatScreen.handleChatInput 是
     * 二选一的 —— 输入以 '/' 开头就 sendCommand()（剥掉一个斜杠后走
     * ServerboundChatCommandPacket），否则 sendChat()（走 ServerboundChatPacket）。
     * 本模组的拦截 Mixin 挂在聊天包上，所以 '//' 会在客户端就被当成命令吞掉，
     * 拦截不到。'<' 在 MC 里没有特殊含义，安全。
     */
    private volatile int port = 25599;
    private volatile String chatPrefix = "<<";
    private volatile boolean echoInGame = true;
    /** 本地推理服务地址与默认模型：来自 config/mcagent.properties（brain.url / brain.model）。 */
    private volatile String brainUrl = Brain.url();
    private volatile String brainModel = "qwen3:4B";
    /** 可选：Ollama System One 决策模型（如 tev1 / nimble）；空 = 用普通聊天模型。 */
    private volatile String brainDecisionModel = "";
    /** 可选：只负责「撤退/继续」这一小战术的 0.8B 决策模型；空 = 关闭混合模式。 */
    private volatile String brainMicroModel = "";
    /**
     * agent 回路模式：
     *   builtin  —— 模组自己消费聊天、自己调模型、自己执行（默认，只需要一个 key）
     *   external —— 老链路，把收件箱留给外部程序（DSH 插件之类）长轮询
     */
    private volatile String agentMode = "builtin";
    /** 单条消息最多几轮「模型 → 工具 → 模型」。 */
    private volatile int agentMaxSteps = 6;
    /** 单次模型调用的输出上限。推理模型（带思维链）的思维链也吃这个额度。 */
    private volatile int agentMaxTokens = 2000;
    /** 准则层要求"真用一次手上物品"（珍珠/雪球）时的待办槽位；-1 = 无。 */
    private volatile int pendingUseOnce = -1;

    /* ------------------------------- 状态 ------------------------------- */
    private volatile MinecraftServer server;
    private volatile HttpServer http;
    private final Deque<String> inbox = new ArrayDeque<>();
    private final Object inboxLock = new Object();
    private volatile long lastChatAt = 0L;
    private volatile String startedAt = "";

    private AgentControl() {
        loadConfig();
    }

    /**
     * 从 config/mcagent.properties 读配置。
     * 文件不存在时自动生成一份带注释的默认配置。
     * 读不到不影响运行，只是用默认值。
     */
    private void loadConfig() {
        try {
            File dir = new File("config");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "mcagent.properties");

            if (!f.exists()) {
                StringBuilder sb = new StringBuilder();
                sb.append("# mc-agent 配置\n");
                sb.append("# 改完这个文件需要重启游戏才生效。\n");
                sb.append("#\n");
                sb.append("# 聊天前缀：在游戏聊天框里用这个开头叫 AI。\n");
                sb.append("# 注意：不要用 / 开头（Minecraft 会把 / 开头的输入当成命令，\n");
                sb.append("#      在客户端就拦下了，模组收不到）。推荐 << 或 ;; 或 >>\n");
                sb.append("chat.prefix=<<\n");
                sb.append("#\n");
                sb.append("# HTTP 控制接口监听端口\n");
                sb.append("http.port=25599\n");
                sb.append("#\n");
                sb.append("# 是否把你发给 AI 的消息回显到聊天框\n");
                sb.append("chat.echo=true\n");
                sb.append("#\n");
                sb.append("# ===== 推理后端：两种方式，二选一 =====\n");
                sb.append("# 方式 A：本机 Ollama（不填 key 就走这条，零成本、断网可用）\n");
                sb.append("brain.url=http://127.0.0.1:11434/api/chat\n");
                sb.append("# /brain、/brainask 不指定 model 时的默认模型（要写本机 ollama list 里真有的名字）\n");
                sb.append("brain.model=qwen3:4B\n");
                sb.append("# 可选：Ollama System One 决策模型（如 tev1 / nimble）；留空 = 用普通聊天模型\n");
                sb.append("# brain.decisionModel=tev1\n");
                sb.append("# 可选：拆出来的「撤退/继续」小战术，交给 0.8B 决策模型；留空 = 关闭混合模式\n");
                sb.append("# brain.microModel=tev1:0.8b\n");
                sb.append("#\n");
                sb.append("# 方式 B：云端 API —— 只要在 brain.apiKey 里填上你的 key，就会自动改走这条，不用装本地模型\n");
                sb.append("#   任何 OpenAI 兼容的服务都行：DeepSeek / Moonshot / 智谱 / 硅基流动 / OpenAI ...\n");
                sb.append("#   默认指向 DeepSeek；换厂商只改 brain.baseUrl 与 brain.apiModel\n");
                sb.append("brain.apiKey=\n");
                sb.append("brain.baseUrl=https://api.deepseek.com/v1\n");
                sb.append("brain.apiModel=deepseek-chat\n");
                sb.append("#\n");
                sb.append("# ===== 模型档位：你自己选，不用动 apiModel =====\n");
                sb.append("# eco      省钱：deepseek-chat，回答短，适合「放个方块」这种小事\n");
                sb.append("# standard 默认：按上面的 brain.apiModel\n");
                sb.append("# pro      会想：deepseek-reasoner，更会规划，但更贵更慢\n");
                sb.append("# custom   完全按 brain.apiModel，不做映射\n");
                sb.append("# 注：只有 baseUrl 指向 DeepSeek 时 eco/pro 才有内置映射；换厂商就自己写 brain.apiModel\n");
                sb.append("brain.tier=standard\n");
                sb.append("#\n");
                sb.append("# ===== agent 回路：聊天框里叫 AI，谁来做「想」这件事 =====\n");
                sb.append("# builtin  = 模组自己调模型、自己执行（默认，只需要上面一个 key，不用装任何外部程序）\n");
                sb.append("# external = 交给外部程序（以前配合 DeepSeek Harness 插件的方式，需要外部轮询 /chat/inbox）\n");
                sb.append("agent.mode=builtin\n");
                sb.append("# 单次模型调用的输出上限；推理模型（带思维链）建议 1200 以上\n");
                sb.append("agent.maxTokens=900\n");
                sb.append("# 一条消息最多几轮「模型→工具→模型」（1-12）\n");
                sb.append("agent.maxSteps=6\n");
                sb.append(Army.defaultConfigLines());
                try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
                    w.write(sb.toString());
                }
            }

            Properties p = new Properties();
            try (Reader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
                p.load(r);
            }

            String pref = p.getProperty("chat.prefix");
            if (pref != null && !pref.isEmpty()) {
                chatPrefix = pref;
            }
            String ps = p.getProperty("http.port");
            if (ps != null) {
                try {
                    int v = Integer.parseInt(ps.trim());
                    if (v > 0 && v < 65536) port = v;
                } catch (NumberFormatException ignored) {
                }
            }
            String ec = p.getProperty("chat.echo");
            if (ec != null) echoInGame = Boolean.parseBoolean(ec.trim());

            String bu = p.getProperty("brain.url");
            if (bu != null && !bu.trim().isEmpty()) {
                brainUrl = bu.trim();
                Brain.setUrl(brainUrl);
            }
            String bm = p.getProperty("brain.model");
            if (bm != null && !bm.trim().isEmpty()) brainModel = bm.trim();
            String bdm = p.getProperty("brain.decisionModel");
            brainDecisionModel = (bdm == null) ? "" : bdm.trim();
            Brain.setDecisionModel(brainDecisionModel);
            String bmm = p.getProperty("brain.microModel");
            brainMicroModel = (bmm == null) ? "" : bmm.trim();

            /* 云端 API：填了 brain.apiKey 就自动切到 OpenAI 兼容后端，不用装本地模型 */
            Brain.configure(
                    p.getProperty("brain.provider"),
                    p.getProperty("brain.apiKey"),
                    p.getProperty("brain.baseUrl"),
                    p.getProperty("brain.apiModel"));
            Brain.setTier(p.getProperty("brain.tier"));

            /* 分层军团（军团→联邦→小队）：默认关，配置里开了才启动后台循环 */
            Army.configure(p);

            /* agent 回路：默认由模组自己消费聊天，不再需要外部 harness */
            String am = p.getProperty("agent.mode");
            if (am != null && !am.trim().isEmpty()) {
                String v = am.trim().toLowerCase(Locale.ROOT);
                if ("external".equals(v) || "dsh".equals(v) || "plugin".equals(v)) {
                    agentMode = "external";
                } else if ("builtin".equals(v) || "local".equals(v) || "api".equals(v)) {
                    agentMode = "builtin";
                }
            }
            String amt = p.getProperty("agent.maxTokens");
            if (amt != null && !amt.trim().isEmpty()) {
                try {
                    int v = Integer.parseInt(amt.trim());
                    if (v >= 64 && v <= 8192) agentMaxTokens = v;
                } catch (NumberFormatException ignored) {
                }
            }
            String as = p.getProperty("agent.maxSteps");
            if (as != null && !as.trim().isEmpty()) {
                try {
                    int v = Integer.parseInt(as.trim());
                    if (v >= 1 && v <= 12) agentMaxSteps = v;
                } catch (NumberFormatException ignored) {
                }
            }

            McAgentMod.LOG.info("[mc-agent] 配置已加载：prefix='{}' port={} echo={} 后端={} {} key={} agent={}",
                    chatPrefix, port, echoInGame, Brain.providerName(),
                    Brain.useOpenAi() ? ("base=" + Brain.apiBase()) : ("url=" + brainUrl),
                    Brain.maskedKey(), agentMode);
            String activeModel = Brain.useOpenAi() ? Brain.tierModel() : brainModel;
            String activeNote = Brain.useOpenAi() ? Brain.tierNote() : "本机 Ollama，档位不生效，模型由 brain.model 决定";
            McAgentMod.LOG.info("[mc-agent] 档位={} 模型={}（{}）",
                    Brain.tier(), activeModel, activeNote);
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 读取配置失败，使用默认值", t);
        }
    }

    public int port() {
        return port;
    }

    /**
     * 设置界面保存后调用：重新读一遍 config/mcagent.properties。
     * 只刷新字段，不重建 HTTP 服务（端口改了要重启，界面里不让改端口）。
     */
    public void reloadConfig() {
        loadConfig();
    }

    public String chatPrefix() {
        return chatPrefix;
    }

    /** 供内置 agent 回路取：Ollama 分支要用的默认模型名。 */
    public String brainModel() {
        return brainModel;
    }

    public String agentMode() {
        return agentMode;
    }

    public int agentMaxSteps() {
        return agentMaxSteps;
    }

    public int agentMaxTokens() {
        return agentMaxTokens;
    }

    /* ============================== 生命周期 ============================== */

    public synchronized void onServerReady(MinecraftServer srv) {
        this.server = srv;
        /*
         * 【2026-12-02 改】专用服务器不再默认锁死指挥接口。
         * 这是给服主自己用的管理工具，功能齐全是本分；怕被别的服当挂，不该靠默认阉割功能解决。
         * 需要只读时，在服务器目录建 config/mcagent-readonly.txt 再重启 —— 显式选择，而不是默认。
         */
        try {
            java.nio.file.Path cfgDir = srv.getServerDirectory().resolve("config");
            boolean readonly = java.nio.file.Files.isRegularFile(cfgDir.resolve("mcagent-readonly.txt"));
            AgentApi.allowControl = !readonly;
            if (readonly) {
                McAgentMod.LOG.warn("[mc-agent] 检测到 config/mcagent-readonly.txt：指挥接口只读，只保留查询类。");
            } else if (srv.isDedicatedServer()) {
                McAgentMod.LOG.warn("[mc-agent] 专用服务器：指挥接口全开（假人 / 命令 / 军团都可用）。"
                        + "要改只读请在 config 下建 mcagent-readonly.txt 后重启。");
            }
        } catch (Throwable t) {
            AgentApi.allowControl = true;
            McAgentMod.LOG.warn("[mc-agent] 服务器类型判定失败，按默认全开处理", t);
        }
        /* 绑定工作记忆的落盘位置（游戏目录下的 mc-agent/memory.nbt） */
        try {
            memory.bind(srv.getServerDirectory().toFile());
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 记忆初始化失败", t);
        }
        /* 绑定战斗学习的落盘位置（mc-agent/combat-learning.txt），开局就能 /learn 查到 */
        try {
            CombatCore.Learning.load(srv.getServerDirectory().toFile());
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 战斗学习初始化失败", t);
        }
        /* Agent 模块运行时：发现 mc-agent/modules，加载脚本战斗模块；失败只记录，不影响模板 */
        try {
            ModuleRegistry.INSTANCE.reload(srv, this);
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 模块注册表初始化失败", t);
        }
        /* 模型工作台：mc-agent/workbench/scripts 供模型现场写 Lua 并运行 */
        try {
            ModelWorkbench.INSTANCE.start(srv, this);
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 模型工作台初始化失败", t);
        }
        /* 奖励/惩罚机制：mc-agent/rewards/ 与 rewards.jsonl */
        try {
            RewardSystem.bind(srv.getServerDirectory());
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 奖励系统初始化失败", t);
        }
        if (http == null) {
            startServer();
        }
        console("§a[mc-agent]§r 控制接口已就绪：§ehttp://127.0.0.1:" + port + "§r");
        console("§7[mc-agent]§r 聊天叫我请用前缀 §e" + chatPrefix.trim() + "§r，例如：" + chatPrefix + "帮我在脚下放个钻石块");
        console("§7[mc-agent]§r 投影目录：§e" + schematicsDir().getAbsolutePath() + "§r");

        if ("builtin".equals(agentMode)) {
            BuiltinAgent.start();
            if (Brain.useOpenAi()) {
                console("§a[mc-agent]§r 内置 agent：§e云端 " + Brain.providerName() + "§r，填的 key 已生效，不需要外部程序。");
            } else {
                console("§c[mc-agent]§r 内置 agent：§e没填 brain.apiKey§r，现在走本机 Ollama（"
                        + brainUrl + "，模型 " + brainModel + "）。");
                console("§c[mc-agent]§r 想只填 key 就能用，去 config/mcagent.properties 填 brain.apiKey 再重启。");
            }
        } else {
            console("§7[mc-agent]§r agent 模式=external：收件箱留给外部程序，模组自己不起回路。");
        }
    }

    public synchronized void onServerStopping() {
        BuiltinAgent.stop();
        ModelWorkbench.INSTANCE.stop();
        try { RewardSystem.stop(); } catch (Throwable ignored) {}
        ModuleRegistry.INSTANCE.stop();
        /*
         * 退出存档时把本地 Ollama 模型也卸载。否则 keep_alive 会让 5.6GB
         * 模型继续占着显卡，客户端都退了 GPU 还在跑。
         */
        try {
            Brain.unloadLocalModel(brainModel);
            Army.unloadModels();
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 卸载本地模型失败：{}", t.toString());
        }
        /*
         * 【2026-11-28 修 P0-3：退出存档时把 HTTP 服务一起停掉】
         *
         * 原来这里只停 BuiltinAgent，http 一直活着：
         *   - ServerSocket 仍在 127.0.0.1:25599 上监听，accept 线程与 8 个
         *     工作线程也都在，专服关服后仍留着一整套线程；
         *   - 重进世界时 `if (http == null)` 为假，沿用旧的 socket；
         *     如果两次进入之间改了 http.port，/status 会报新端口、实际
         *     仍监听旧端口。
         *
         * 现在把 http 置 null，由 onServerReady 里的 `if (http == null)`
         * 重新 startServer() 建一个新的。
         */
        if (http != null) {
            try {
                http.stop();
            } catch (Throwable t) {
                McAgentMod.LOG.warn("[mc-agent] 停止控制接口时出错: " + t);
            }
            http = null;
            McAgentMod.LOG.info("[mc-agent] HTTP 控制接口已随存档关闭");
        }
        this.server = null;
    }

    private void startServer() {
        try {
            http = new HttpServer("127.0.0.1", port, AgentApi::dispatch);
            http.start();
            startedAt = String.valueOf(System.currentTimeMillis());
            McAgentMod.LOG.info("[mc-agent] HTTP 控制接口已监听 127.0.0.1:{}", port);
        } catch (Throwable t) {
            McAgentMod.LOG.error("[mc-agent] 启动控制接口失败（端口 {} 可能被占用）", port, t);
            console("§c[mc-agent]§r 启动控制接口失败：" + t.getMessage());
        }
    }

    /* ============================== 主线程调度 ============================== */

    /** 在服务器主线程执行并等待结果 */
    public String call(Runnable r, long timeoutMs) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器尚未就绪（还没进入存档？）"));
        final int[] tickAtSubmit = {-1};
        try {
            tickAtSubmit[0] = srv.getTickCount();
        } catch (Throwable ignored) {
        }
        CompletableFuture<String> future = new CompletableFuture<>();
        try {
            srv.execute(() -> {
                try {
                    r.run();
                    future.complete("__done__");
                } catch (Throwable t) {
                    future.complete("__err__" + t);
                }
            });
        } catch (Throwable t) {
            return Json.obj("ok", "false", "error", Json.q("排队失败: " + t));
        }
        try {
            String res = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (res.startsWith("__err__")) {
                return Json.obj("ok", "false", "error", Json.q(res.substring(7)));
            }
        } catch (Throwable t) {
            /*
             * 【2026-11-30 修 P0：把"暂停"从"未就绪"里分出来】
             *
             * 单人游戏窗口失焦时，客户端会把整合服务器一起暂停（options.txt
             * pauseOnLostFocus=true）。暂停期间主线程一个 tick 都不走，
             * srv.execute 排进去的任务**永远不会被执行** —— 于是每个走主线程的接口
             * 都在 timeoutMs 后超时，返回的却是"服务器未就绪 / 任务可能仍在执行，
             * 不要重试"。这句话把排查方向指错了：真实原因是窗口不在前台。
             *
             * 判据很简单：提交前后 tick 完全没变，说明暂停了（或主线程被别的东西
             * 长时间占死）。两者都意味着"任务没跑"，重试无用。
             */
            boolean frozen = false;
            try {
                frozen = tickAtSubmit[0] >= 0 && srv.getTickCount() == tickAtSubmit[0];
            } catch (Throwable ignored) {
            }
            if (frozen) {
                return Json.obj("ok", "false", "error", Json.q(
                        "主线程停住了：" + timeoutMs + "ms 内一个 tick 都没推进"
                                + "（单人游戏窗口失焦/被遮挡时，整合服务器会长时间不 tick；"
                                + "日志里对应 Can't keep up! ... behind）。"
                                + "这条命令**可能还排在队列里**，窗口恢复后会被执行 —— "
                                + "所以不要重复提交，先用 /players 这类只读接口确认结果。"
                                + "要长期无窗口跑测试：把 options.txt 的 pauseOnLostFocus 改成 false，"
                                + "或改用专用服务器。"));
            }
            /*
             * ── 【2026-10-17 修 U5（低成本部分）】──────────────────────────
             * `future.get(timeout)` 超时**只让等待方放弃** —— 投递到主线程的那个任务
             * **仍在继续跑**（`/demolish` 最多 50 万次 `destroyBlock`、
             * `/schembuild` 最多 20 万次 `setBlock`、`/index` 可达 210 万次 `getBlockEntity`）。
             *
             * 以前这里只说"超时或中断"，调用方（尤其 AI）的常规反应是**立刻重试**，
             * 于是任务在服务器上叠加排队，越排越卡 —— 这才是真正的放大器。
             *
             * 现在明确告知"任务可能仍在执行、不要直接重试"，并给出确认手段。
             * 彻底的解法是引入 jobId + 查询/取消接口（§12.1 U5），改动较大；
             * 这一句先消除"重试风暴"。
             */
            return Json.obj("ok", "false", "error", Json.q(
                    "超时或中断: " + t
                            + " —— 注意：该任务**可能仍在服务器上继续执行**。"
                            + "请不要直接重试（会让任务叠加）。"
                            + "先用 /scan 等只读接口确认世界状态，确认确实没有生效再重试"));
        }
        return null;    /* null 表示成功 */
    }

    /**
     * runCommandAsServer 判定"命令失败"的标志前缀。
     *
     * ── 为什么要有这个常量 ──────────────────────────────────────────
     * 2026-10-16 我把 runCommandAsServer 从"永远返回空串"改成"返回真实反馈"，
     * 却忘了 /build、/cmd 原来靠 `out.startsWith("命令执行异常")` 判断失败 ——
     * 新实现不再产生那个前缀，**差点让 /build 把失败当成功**（放不下的方块
     * 会被算进 placed 计数）。
     *
     * 教训：改一个函数的返回值语义，必须把所有调用方一起过一遍。
     * 所以前缀抽成这个常量，调用方全部引用它，不再各写各的字符串。
     */
    public static final String CMD_FAILED = "命令失败: ";

    /**
     * /useat 的交互距离上限（格）。
     *
     * 原版方块交互距离是 4.5 格，这里留了一点余量。
     *
     * ── 为什么抽成常量 ──────────────────────────────────────────────
     * 2026-10-16 审核发现：原来判断写的是 `dist > 5.0`，
     * 但**报错文本和注释都写"4.5 格"** —— 用户按 4.5 去靠近，
     * 会发现"明明没超过 4.5 还是被拒"，报错自己打自己的脸。
     * 现在两边引用同一个常量，不可能再不一致。
     */
    public static final double USE_REACH = 5.0;

    /**
     * `/walk` 允许的最大阻塞时长（毫秒）。超过就拒绝执行。
     *
     * ── 为什么需要这道闸 ────────────────────────────────────────────
     * `/walk` 的 `stepMs` 是在**服务器主线程**上 `Thread.sleep` 的
     * （walkTo 的 sleep 位于 call() → srv.execute() 的闭包里）。
     * 也就是说：`stepMs=50` 走 100 格 = **整个服务器冻结 5 秒** ——
     * 所有实体、所有玩家的逻辑全部停摆。
     *
     * 所以这里设了闸门：估算阻塞超过 MAX_WALK_BLOCK_MS 就直接拒绝。
     * 有了它，能进入移动阶段的调用阻塞时长恒不超过 1 秒，
     * 也就永远不会触及 walkTo 的 60 秒整体超时。
     *
     * 一开始只在文档里警告，但文档挡不住已经写好的调用。所以加这道闸：
     * 估算阻塞时长超过这个值就**直接拒绝**，并把估算值告诉调用方。
     *
     * 1 秒 = 20 刻，已经是能察觉的卡顿了；正常用法（stepMs=0）不受影响。
     */
    public static final long MAX_WALK_BLOCK_MS = 1000;

    /**
     * `/mine` 区域语法允许展开的最大方块数。
     *
     * 区域坐标由外部输入直接给，原来没有任何体积上限：
     * `0,0,0-999,999,999` 会在服务器主线程上构造约 10^9 个 BlockPos（约 28GB）→ OOM。
     * 512³ 也有 1.3 亿个对象（约 4GB），足以打爆常规服务端堆。
     * 这是"一条普通 GET 就能触发无界内存分配"，所以设硬上限。
     *
     * 与 `/demolish` 的 max（默认 50000）取同一量级。
     */
    public static final int MAX_REGION_BLOCKS = 20000;

    /**
     * `/demolish` 允许展开的立方体体积上限。
     *
     * ── 【2026-10-17 加：原来根本没有体积上限】──────────────────────────
     * `/demolish` 的 `max`（钳 ≤500000）只限制"**成功破坏**的方块数"，
     * 而循环的 `break` 条件也只看这个计数。于是：
     *   - 区域全是空气（或 y 越界的 `void_air`）→ `stat[0]` 永远 0 → 跑满整个立方体
     *   - 坐标给到 int 边界时 `x++` 到 MAX 后**回绕成 MIN** → `x <= MAX` 恒真 → **无限循环**
     *   → 主线程 OOM / watchdog 强杀 → 存档可能被截断。
     *
     * 200 万格 ≈ 主线程几百毫秒到一两秒，是可接受的单次操作量级。
     */
    public static final int MAX_DEMOLISH_VOXELS = 2_000_000;

    /**
     * 以服务器身份执行一条命令（不带前导斜杠）。
     *
     * ── 【2026-10-16 修复：命令失败再也看不见】──────────────────────
     * 原来写的是：
     *     .withSuppressedOutput(),
     *     command);
     *     out[0] = "";          // ← 不管成功失败，永远是空串
     *
     * 后果非常严重：**AI 完全无法判断命令有没有生效**。
     * 当时排查"假人不动"，`/action?cmd=kill`、`cmd=bogusaction`、
     * `cmd=move forward` 返回的东西一模一样（都是空），
     * 只能靠"假人没动"这种间接现象去猜，白绕了一大圈。
     *
     * 现在把命令源的反馈接到一个收集器上 —— CommandSource 只有 4 个方法：
     *   成功 -> 返回命令的反馈文字
     *   失败 -> 返回 Brigadier 的错误文字（"未知的命令"之类）
     * 于是 /cmd 和 /action 的 result 字段第一次有了内容。
     *
     * @param command 命令文本，不带前导斜杠。
     * @return 命令输出；服务器未就绪返回 null。
     */
    public String runCommandAsServer(String command) {
        MinecraftServer srv = server;
        if (srv == null) return null;
        /*
         * 【2026-11-30 修 P0：自己等自己 → 服务器整段卡死】
         *
         * call() 是"排到主线程再等结果"。如果调用方**本来就在主线程**（比如
         * 服务器 tick 事件里补图腾、每 100 tick 重排碰撞队伍），这条命令会
         * 排进同一线程的队列，然后原地等 10 秒 —— 任务永远轮不到执行，
         * 于是每一条命令都要空等满 10 秒。
         *
         * 实测症状：服务器每隔 100 tick（5 秒）就整段僵死 40 秒
         * （4 条命令 × 10 秒），日志写 "Can't keep up! Running 137607ms or
         * 2752 ticks behind"，所有 HTTP 接口超时、假人不动、命令"没生效"。
         * tick 计数每次停在 100 / 200 / 300 这些整百上，就是这个 100 tick 周期。
         *
         * 判据：已经在主线程就直接执行，绝不排队等自己。
         */
        if (srv.isSameThread()) return execCommandNow(srv, command);
        final String[] res = new String[1];
        String err = call(() -> res[0] = execCommandNow(srv, command), 10000);
        if (err != null) return null;
        return res[0];
    }

    /** 这个人在线吗（真人或假人都算）。给 /kit 之类多步操作做前置校验，别对着不存在的人跑十条命令。 */
    public boolean hasPlayer(String name) {
        MinecraftServer srv = server;
        return srv != null && name != null && srv.getPlayerList().getPlayerByName(name) != null;
    }

    /**
     * 多步操作专用：**一次**主线程跳转里把一串命令跑完。
     *
     * 为什么要专门开一个：`runCommandAsServer` 每调用一次就排一次队、等一次
     * （超时 10 秒）。/kit 有 10 条命令、/arena 有 8 条 fill，只要服务器在中间
     * 卡一下，后面几条就各自超时、报"服务端未就绪"，最后结果就是**只做了一半**。
     * 实测：/kit 花了 20 秒，头盔和胸甲都没穿上，接口回 ok:false。
     *
     * @return 与 cmds 等长的结果列表；整体超时/服务器未就绪返回 null。
     */
    public List<String> runCommandsBatch(List<String> cmds, long timeoutMs) {
        final List<String> outs = new ArrayList<>();
        MinecraftServer srv = server;
        if (srv == null) return null;
        /* 已经在主线程就逐个直接跑（同 runCommandAsServer 的 P0 说明，别自己等自己）。 */
        if (srv.isSameThread()) {
            for (String c : cmds) outs.add(execCommandNow(srv, c));
            return outs;
        }
        String err = call(() -> {
            for (String c : cmds) outs.add(execCommandNow(server, c));
        }, timeoutMs);
        if (err != null) return null;
        return outs;
    }

    /**
     * 真正跑命令的本体：**调用方必须已经在服务器主线程上**（不要再套 call()，
     * 那会自己等自己，10 秒后必然超时）。
     *
     * 【2026-11-30 拆出来】多步操作（/kit 一次十条命令、/arena 八条 fill）如果
     * 每条命令各自 call() 一次，服务器只要卡顿一次，中间那条就报"服务端未就绪"，
     * 结果是**只装备了一半**（实测 /kit 20 秒、头盔和胸甲没穿上、ok=false）。
     * 现在多步操作可以整段放进**一次** call() 里，用这个本体逐条执行。
     */
    static String execCommandNow(MinecraftServer srv, String command) {
        final List<String> msgs = new ArrayList<>();
        final boolean[] failed = new boolean[1];
        /*
         * 【2026-10-16 修：失败被当成成功】
         *
         * 原来只靠 withCallback 的 success 标记判定失败，漏掉了 Brigadier 的
         * 【参数解析失败】这条路径。实测：
         *   /action?name=_AX&cmd=bogusactionxyz
         *     -> {"ok":true,"command":"bogusactionxyz","result":"错误的命令参数 | ..."}
         *   /action?name=_GHOST&cmd=stop            （假人不存在）
         *     -> {"ok":true,"result":"Can only manipulate existing players"}
         * 两次都返回 ok=true —— 调用方会以为操作生效了。
         *
         * 原因：CommandSource 有 acceptsSuccess()/acceptsFailure() 两个探针，
         * Brigadier 在派发消息【之前】会调用其中一个。解析失败时走的是
         * acceptsFailure()（sendFailure），根本不碰 withCallback，
         * 所以 failed[0] 一直是 false。
         *
         * 现在把 acceptsFailure() 也变成失败信号。纯成功的命令不会调用它，
         * 因此不会误报。
         */
        final boolean[] sawFailureMsg = new boolean[1];
        final String[] out = new String[1];
        {
            try {
                CommandSource collector = new CommandSource() {
                    @Override
                    public void sendSystemMessage(Component c) {
                        msgs.add(c.getString());
                    }

                    @Override
                    public boolean acceptsSuccess() {
                        return true;
                    }

                    @Override
                    public boolean acceptsFailure() {
                        /* 被调用本身即意味着「即将派发一条失败消息」——
                         * 这是唯一能捕获 Brigadier 参数解析失败的信号。 */
                        sawFailureMsg[0] = true;
                        return true;
                    }

                    @Override
                    public boolean shouldInformAdmins() {
                        return false;
                    }
                };
                CommandSourceStack src = srv.createCommandSourceStack()
                        .withSource(collector)
                        .withPermission(net.minecraft.server.permissions.PermissionSet.ALL_PERMISSIONS)
                        .withCallback((success, value) -> {
                            if (!success) failed[0] = true;
                        });
                srv.getCommands().performPrefixedCommand(src, command);
                String text = String.join(" | ", msgs);
                /*
                 * 用 CMD_FAILED 前缀标记失败。
                 * 调用方（/build /cmd /action /useat）都靠它判断成败 ——
                 * 见常量定义处的说明，别改成别的字符串。
                 */
                out[0] = (failed[0] || sawFailureMsg[0])
                        ? CMD_FAILED + (text.isEmpty() ? "（服务端没有给出原因）" : text)
                        : text;
            } catch (Throwable t) {
                String m = t.getMessage();
                /* 异常路径也要带 CMD_FAILED 前缀，否则调用方会把它当成功。 */
                out[0] = CMD_FAILED + "执行时抛异常: " + (m == null || m.isEmpty() ? t.toString() : m);
            }
        }
        return out[0];
    }

    /* ============================== 补 Numen 缺的能力 ============================== */

    /**
     * `/eat`：饿了就吃，从背包里挑营养最高的食物。
     *
     * 对应 Numen 的 EatCompanionTask。区别：那边是真演一遍"拿起来嚼 32 tick"，
     * 这边直接在服务端结算（setFoodLevel/setSaturation），
     * 对"让假人自己活下去"这个用途足够，且不会被进食动画卡住。
     */
    public String eat(String fakeName) {
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        final String[] out = new String[1];
        String e = call(() -> {
            var food = fp.getFoodData();
            int before = food.getFoodLevel();
            if (before >= 20 && food.getSaturationLevel() >= 5.0f) {
                out[0] = Json.obj("ok", "true", "eaten", "0",
                        "foodLevel", String.valueOf(before),
                        "note", Json.q("不饿（饥饿值已满）"));
                return;
            }
            var inv = fp.getInventory();
            int slot = -1, best = -1;
            net.minecraft.world.food.FoodProperties props = null;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                var s = inv.getItem(i);
                if (s == null || s.isEmpty()) continue;
                var p = s.get(net.minecraft.core.component.DataComponents.FOOD);
                if (p == null) continue;
                if (p.nutrition() > best) {
                    best = p.nutrition();
                    slot = i;
                    props = p;
                }
            }
            if (slot < 0 || props == null) {
                out[0] = Json.obj("ok", "false", "error", Json.q("背包里没有能吃的东西"),
                        "foodLevel", String.valueOf(before));
                return;
            }
            var stack = inv.getItem(slot);
            String itemId = String.valueOf(stack.getItem());
            int countBefore = stack.getCount();
            food.setFoodLevel(Math.min(20, food.getFoodLevel() + props.nutrition()));
            food.setSaturation(Math.min(food.getFoodLevel(),
                    food.getSaturationLevel() + props.saturation()));
            stack.shrink(1);
            out[0] = Json.obj("ok", "true", "eaten", "1",
                    "item", Json.q(itemId),
                    "foodLevelBefore", String.valueOf(before),
                    "foodLevelAfter", String.valueOf(food.getFoodLevel()),
                    "saturationAfter", Json.num(food.getSaturationLevel()),
                    "leftInStack", String.valueOf(countBefore - 1));
        }, 5000);
        if (e != null) return e;
        return out[0];
    }

    /**
     * `/locate`：找最近的群系或结构。
     * 对应 Numen 的 LocateBiome / LocateStructure 两个任务。
     *
     * 直接用原版 `locate` 命令，由服务端自己的搜索器跑（不需要我们复制算法），
     * 再把中文输出里的坐标解析出来。解析不到就把原话回给调用方，不编数字。
     */
    public String locate(String fakeName, String kind, String id) {
        if (kind == null || id == null || id.isEmpty()) {
            return Json.obj("ok", "false", "error", Json.q("需要 kind（biome|structure）和 id"));
        }
        String k = kind.trim().toLowerCase(java.util.Locale.ROOT);
        if (!k.equals("biome") && !k.equals("structure")) {
            return Json.obj("ok", "false", "error", Json.q("kind 只能是 biome 或 structure"));
        }
        String sid = id.trim();
        if (!sid.contains(":")) sid = "minecraft:" + sid;
        /*
         * 【2026-11-30 修】指定了 name 但这个人在线名单里根本不存在时，
         * `execute as GHOST` 会静默失败（服务端不给任何消息），
         * 原来就被报成"没有找到 minecraft:plains（服务端原话：）"——
         * 明明是人名写错，却让人以为群系不存在。先查人，再查地方。
         */
        var srvChk = server;
        if (srvChk == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        if (fakeName != null && !fakeName.isEmpty()
                && srvChk.getPlayerList().getPlayerByName(fakeName) == null) {
            return Json.obj("ok", "false", "error", Json.q("没有玩家或假人叫 " + fakeName));
        }
        /*
         * 【2026-11-30 修】不传 name 时原来用 `@e[limit=1]` 当坐标源 ——
         * 场上一个实体都没有时 execute as 直接失败，报"命令失败: （服务端没有给出原因）"，
         * 看起来像"这个群系不存在"。现在退回到世界出生点，任何情况下都能定位。
         */
        String cmd;
        if (fakeName == null || fakeName.isEmpty()) {
            var srv0 = server;
            if (srv0 == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
            /* 没有指定假人时：有真人在就按真人位置找，否则从原点找。 */
            double px = 0, py = 64, pz = 0;
            var players = srv0.getPlayerList().getPlayers();
            if (!players.isEmpty()) {
                var p0 = players.get(0);
                px = p0.getX();
                py = p0.getY();
                pz = p0.getZ();
            }
            cmd = "execute positioned " + (int) Math.floor(px) + " " + (int) Math.floor(py) + " "
                    + (int) Math.floor(pz) + " run locate " + k + " " + sid;
        } else {
            cmd = "execute as " + fakeName + " at " + fakeName + " run locate " + k + " " + sid;
        }
        String r = runCommandAsServer(cmd);
        if (r == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        if (r.startsWith(CMD_FAILED)) return Json.obj("ok", "false", "error", Json.q(r));
        if (r.trim().isEmpty()) {
            return Json.obj("ok", "false",
                    "error", Json.q("服务端没有返回位置信息（命令没执行？确认目标在正确的维度里）"));
        }
        /*
         * 【2026-11-30 修】结构坐标的 Y 常常是 `~`（服务端不保证高度）。
         * 原来正则只认数字，于是 `/locate?kind=structure&id=village_plains`
         * 明明找到了 [640, ~, 768]，却被判成"没有找到"。现在 ~ 也算合法。
         */
        var m = java.util.regex.Pattern
                .compile("\\[(-?\\d+|~),\\s*(-?\\d+|~),\\s*(-?\\d+|~)\\]").matcher(r);
        if (!m.find()) {
            return Json.obj("ok", "false", "error", Json.q("没有找到 " + sid + "（服务端原话：" + r + "）"));
        }
        return Json.obj("ok", "true", "kind", Json.q(k), "id", Json.q(sid),
                "x", m.group(1), "y", m.group(2), "z", m.group(3),
                "raw", Json.q(r));
    }

    /**
     * `/interact`：让假人对着某个实体右键一次（挤奶、剪羊毛、喂食、开村民交易）。
     * 对应 Numen 的 InteractEntityCompanionTask。
     */
    public String interactEntity(String fakeName, String targetName) {
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        if (targetName == null || targetName.isEmpty()) {
            return Json.obj("ok", "false", "error", Json.q("缺少 target"));
        }
        if (targetName.equalsIgnoreCase(fakeName)) {
            return Json.obj("ok", "false", "error", Json.q("目标就是它自己"));
        }
        final String[] out = new String[1];
        /* 只在身边找：之前是全图扫，最近的猪在 200 格外也照样选中，然后报"太远"。 */
        final double searchR = 16.0;
        String e = call(() -> {
            net.minecraft.world.entity.Entity target = null;
            double best = 1e9;
            net.minecraft.server.level.ServerLevel lvl = (net.minecraft.server.level.ServerLevel) fp.level();
            /*
             * 【2026-11-30 修】原来只比 getName()/getDisplayName()。
             * 中文客户端里牛的名字是"牛"，调用方写 "Cow" 永远匹配不上 ——
             * 实测 `/interact?name=T1&target=Cow` 回"附近找不到实体 Cow"，牛就在旁边。
             * 现在四种写法都认：自定义名 / 类型 id（minecraft:cow）/ 类型短名（cow）/ 本地化名（牛）。
             */
            for (var ent : lvl.getAllEntities()) {
                String nm = ent.getName().getString();
                String disp = ent.getDisplayName() == null ? "" : ent.getDisplayName().getString();
                String typeId = String.valueOf(
                        net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(ent.getType()));
                String typePath = typeId.contains(":") ? typeId.substring(typeId.indexOf(':') + 1) : typeId;
                String desc = ent.getType().getDescription().getString();
                boolean hit = nm.equalsIgnoreCase(targetName) || disp.equalsIgnoreCase(targetName)
                        || typeId.equalsIgnoreCase(targetName) || typePath.equalsIgnoreCase(targetName)
                        || desc.equalsIgnoreCase(targetName);
                if (!hit) continue;
                if (ent == fp) continue;                     /* 目标就是自己 → 不算 */
                double d = fp.distanceToSqr(ent);
                if (d > searchR * searchR) continue;         /* 只认身边的 */
                if (d < best) {
                    best = d;
                    target = ent;
                }
            }
            if (target == null) {
                out[0] = Json.obj("ok", "false",
                        "error", Json.q("附近 " + (int) searchR + " 格内没有实体 " + targetName));
                return;
            }
            double d = Math.sqrt(best);
            if (d > 6.0) {
                out[0] = Json.obj("ok", "false",
                        "error", Json.q("找到了但太远（" + String.format(java.util.Locale.ROOT, "%.1f", d)
                                + " 格 > 6，够不着）"),
                        "target", Json.q(targetName),
                        "distance", Json.num(d));
                return;
            }
            fp.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, target.getEyePosition());
            /*
             * 【2026-11-30 修】原来靠 `player <n> use once` 让 Carpet 自己射线交互。
             * 实测牛奶不出来（桶还是 2 个、useResult 空）：假人的朝向要等一个 tick 才同步，
             * use once 那一瞬间射线还是旧方向。
             * 直接在服务端调实体的 interact，等价于玩家右键，必定命中。
             */
            String heldBefore = String.valueOf(fp.getMainHandItem().getItem());
            var res = target.interact(fp, net.minecraft.world.InteractionHand.MAIN_HAND,
                    new net.minecraft.world.phys.Vec3(target.getX(),
                            target.getY() + target.getBbHeight() * 0.5, target.getZ()));
            /*
             * 【2026-12-02】旧实现不管结果一律 ok:true。
             * 主手拿着烟花火箭去点牛，服务端返回 PASS（什么都没发生），接口却报成功。
             * 现在按 InteractionResult.consumesAction() 判：没效果就 ok:false 并说清楚，
             * 同时把主手物品带回去，调用方一眼能看出“是不是拿错东西了”。
             */
            boolean acted = res != null && res.consumesAction();
            out[0] = Json.obj("ok", acted ? "true" : "false",
                    "target", Json.q(targetName),
                    "type", Json.q(String.valueOf(target.getType())),
                    "distance", Json.num(d),
                    "held", Json.q(heldBefore),
                    "result", Json.q(String.valueOf(res)),
                    "note", Json.q(acted ? "交互已生效"
                            : "右键已发出，但主手物品对该实体没有任何效果（如空手/拿错物品）"));
        }, 5000);
        if (e != null) return e;
        return out[0];
    }

    /**
     * `/unequip`：把某个装备位上的东西退回背包（背包满就掉在脚下）。
     * 对应 Numen 的 UnequipCompanionTask。
     */
    /** /mlg?name=：手动跑一次落地水判定（不等真的在下落，方便复查） */
    public String mlgOnce(String fakeName) {
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        return Survival.forceMlg(fp);
    }

    public String unequip(String fakeName, String slotName) {
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        net.minecraft.world.entity.EquipmentSlot slot = switch (slotName == null ? "" : slotName.toLowerCase(java.util.Locale.ROOT)) {
            case "head", "helmet" -> net.minecraft.world.entity.EquipmentSlot.HEAD;
            case "chest", "chestplate" -> net.minecraft.world.entity.EquipmentSlot.CHEST;
            case "legs", "leggings" -> net.minecraft.world.entity.EquipmentSlot.LEGS;
            case "feet", "boots" -> net.minecraft.world.entity.EquipmentSlot.FEET;
            case "offhand" -> net.minecraft.world.entity.EquipmentSlot.OFFHAND;
            case "mainhand", "hand" -> net.minecraft.world.entity.EquipmentSlot.MAINHAND;
            default -> null;
        };
        if (slot == null) {
            return Json.obj("ok", "false", "error", Json.q("slot 只能是 head/chest/legs/feet/offhand/mainhand"));
        }
        final String[] out = new String[1];
        String e = call(() -> {
            var cur = fp.getItemBySlot(slot);
            if (cur == null || cur.isEmpty()) {
                out[0] = Json.obj("ok", "true", "unequipped", "", "note", Json.q("该位置本来是空的"));
                return;
            }
            var copy = cur.copy();
            boolean added = fp.getInventory().add(copy);
            fp.setItemSlot(slot, net.minecraft.world.item.ItemStack.EMPTY);
            if (!added && !copy.isEmpty()) {
                fp.drop(copy, false);
            }
            out[0] = Json.obj("ok", "true",
                    "slot", Json.q(String.valueOf(slot)),
                    "unequipped", Json.q(String.valueOf(cur.getItem()) + " x" + cur.getCount()),
                    "intoInventory", added ? "true" : "false");
        }, 5000);
        if (e != null) return e;
        return out[0];
    }

    /* ============================== 读地形 ============================== */

    /**
     * 扫描一块区域，列出非空气方块。这是 AI 的"眼睛"。
     *
     * @param sx sy sz   中心坐标；NaN 表示取基准实体（玩家/第一个假人）的位置
     * @param radius     半径（1..32）
     * @param max        最多返回多少个方块
     * @param only       只保留 id 含该子串的方块（null 表示全部）
     * @param dimName    维度；null 表示基准实体所在维度
     */
    public String scan(double sx, double sy, double sz, int radius, int max, String only, String dimName) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));

        /*
         * 【2026-11-20 修：radius 与文档不符，且没有上限】
         * 本文档写的是"半径 1..32"，但实现直接把 radius 拿去三重循环：
         * radius=100 → 201³ ≈ 812 万次 getBlockState，全在主线程 → 直接卡死服务器。
         * 现在真的按文档钳到 1..32（与 /index 同一量级），并回传实际用的半径。
         */
        int clamped = Math.max(1, Math.min(32, radius));
        final int r = clamped;
        /* 【2026-11-30 修】原来写的是 radius > clamped，只发现"给太大"，
         * 给 0 或负数被抬到 1 时仍报 radiusClamped=false —— 调用方以为自己传的值生效了。 */
        boolean wasClamped = radius != clamped;

        final List<String> hits = new ArrayList<>();
        final int[] counts = new int[2];   /* [0]=扫描过的方块数 [1]=非空气数 */
        final String[] errBox = new String[1];
        final double[] actualCenter = new double[] { sx, sy, sz };   /* 回传实际用的中心 */
        final long t0 = System.currentTimeMillis();

        String e = call(() -> {
            /* 决定基准点与维度 */
            ServerLevel lvl = null;
            double bx = sx, by = sy, bz = sz;

            if (!Double.isNaN(sx) && !Double.isNaN(sy) && !Double.isNaN(sz)) {
                if (dimName != null) {
                    Identifier id = Identifier.tryParse(dimName);
                    ResourceKey<Level> rk = id == null ? Level.OVERWORLD
                            : ResourceKey.create(Registries.DIMENSION, id);
                    lvl = srv.getLevel(rk);
                }
                if (lvl == null) lvl = srv.overworld();
            } else {
                ServerPlayer ref = null;
                for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                    if (!isFake(p)) { ref = p; break; }
                }
                if (ref == null) {
                    for (ServerPlayer p : srv.getPlayerList().getPlayers()) { ref = p; break; }
                }
                if (ref == null) { errBox[0] = "找不到任何玩家来确定扫描位置"; return; }
                lvl = (ServerLevel) ref.level();
                bx = ref.getX(); by = ref.getY(); bz = ref.getZ();
            }
            if (lvl == null) { errBox[0] = "取不到维度"; return; }

            int cx = (int) Math.floor(bx), cy = (int) Math.floor(by), cz = (int) Math.floor(bz);
            actualCenter[0] = bx; actualCenter[1] = by; actualCenter[2] = bz;
            var reg = srv.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);

            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        int x = cx + dx, y = cy + dy, z = cz + dz;
                        var bp = new BlockPos(x, y, z);
                        counts[0]++;
                        var state = lvl.getBlockState(bp);
                        if (state.isAir()) continue;
                        String bn = String.valueOf(reg.getKey(state.getBlock()));
                        if (only != null && !only.isEmpty() && !bn.contains(only)) continue;
                        counts[1]++;
                        if (hits.size() < max) {
                            hits.add(Json.obj(
                                    "x", String.valueOf(x),
                                    "y", String.valueOf(y),
                                    "z", String.valueOf(z),
                                    "block", Json.q(bn)));
                        }
                    }
                }
            }
        }, 20000);

        if (e != null) return e;
        if (errBox[0] != null) return Json.obj("ok", "false", "error", Json.q(errBox[0]));

        return Json.obj(
                "ok", "true",
                "center", Json.obj("x", Json.num(actualCenter[0]),
                        "y", Json.num(actualCenter[1]),
                        "z", Json.num(actualCenter[2])),
                "radius", String.valueOf(r),
                "radiusClamped", wasClamped ? "true" : "false",
                "scanned", String.valueOf(counts[0]),
                "found", String.valueOf(counts[1]),
                "returned", String.valueOf(hits.size()),
                "truncated", hits.size() >= max ? "true" : "false",
                "ms", String.valueOf(System.currentTimeMillis() - t0),
                "blocks", Json.arr(hits));
    }

    /**
     * 从实体视角打一条射线，返回第一个非空气方块。用于"前方有什么"。
     */
    public String ray(String name, double dist) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));

        final String[] outJson = new String[1];
        String e = call(() -> {
            ServerPlayer ent = null;
            if (name != null && !name.isEmpty()) {
                ServerPlayer f = srv.getPlayerList().getPlayerByName(name);
                ent = f;
                if (ent == null) { outJson[0] = Json.obj("ok", "false", "error", Json.q("找不到 " + name)); return; }
            } else {
                for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                    if (!isFake(p)) { ent = p; break; }
                }
                if (ent == null) { outJson[0] = Json.obj("ok", "false", "error", Json.q("没有可用实体")); return; }
            }

            var lvl = ent.level();
            var reg = srv.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
            double yaw = Math.toRadians(ent.getYRot());
            double pitch = Math.toRadians(ent.getXRot());
            double dx = -Math.sin(yaw) * Math.cos(pitch);
            double dy = -Math.sin(pitch);
            double dz = Math.cos(yaw) * Math.cos(pitch);
            double ex = ent.getX(), ey = ent.getEyeY(), ez = ent.getZ();

            for (double t = 0.5; t <= dist; t += 0.25) {
                int x = (int) Math.floor(ex + dx * t);
                int y = (int) Math.floor(ey + dy * t);
                int z = (int) Math.floor(ez + dz * t);
                var state = lvl.getBlockState(new BlockPos(x, y, z));
                if (!state.isAir()) {
                    outJson[0] = Json.obj("ok", "true",
                            "hit", "true",
                            "x", String.valueOf(x), "y", String.valueOf(y), "z", String.valueOf(z),
                            "block", Json.q(String.valueOf(reg.getKey(state.getBlock()))),
                            "distance", Json.num(t));
                    return;
                }
            }
            outJson[0] = Json.obj("ok", "true", "hit", "false",
                    "note", Json.q("射线 " + dist + " 格内没有方块"));
        }, 10000);

        if (e != null) return e;
        return outJson[0] != null ? outJson[0] : Json.obj("ok", "false", "error", Json.q("未知错误"));
    }

    /* ============================== 干活：挖 / 放 / 走 / 拆 ============================== */

    /** 从 id 取方块（"minecraft:stone" 或 "stone" 都行） */
    private static net.minecraft.world.level.block.Block blockOf(String id) {
        String s = id.contains(":") ? id : "minecraft:" + id;
        Identifier rl = Identifier.tryParse(s);
        if (rl == null) return null;
        var b = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(rl);
        /*
         * 【2026-11-30 修】getValue() 对不存在的 id 返回的是 air（不是 null），
         * 于是 `/place?block=nonsense_item` 会被当成"放空气"：位置本来就是空气，
         * setBlock 返回 false，最后报"该位置不可修改（可能超出建筑高度）"——
         * 方块名写错，却怪到坐标头上。这里把 air 也判成"不认识"。
         */
        if (b == null || b == net.minecraft.world.level.block.Blocks.AIR) return null;
        return b;
    }

    /** 从 id 取物品 */
    private static net.minecraft.world.item.Item itemOf(String id) {
        String s = id.contains(":") ? id : "minecraft:" + id;
        Identifier rl = Identifier.tryParse(s);
        if (rl == null) return null;
        var it = net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(rl);
        /* 同上：不存在的 item id 会回落到 air 物品，必须判掉，否则 /give 静默成功。 */
        if (it == null || it == net.minecraft.world.item.Items.AIR) return null;
        return it;
    }

    /**
     * 破坏一串方块。用假人自己的 gameMode.destroyBlock，
     * 这样掉落物、音效、进度都是游戏原生行为（不是我拿 setblock 抹掉）。
     *
     * @param coords "x,y,z;x,y,z;..." 或 "x1,y1,z1-x2,y2,z2"（区域）
     */
    public String mine(String fakeName, String coords, boolean collect) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        final int[] stat = new int[3];   /* [0]=成功 [1]=失败 [2]=跳过 */
        final List<String> failed = new ArrayList<>();
        final long t0 = System.currentTimeMillis();

        String e = call(() -> {
            List<BlockPos> targets = parseCoords(coords);
            if (targets.isEmpty()) {
                failed.add("坐标解析为空，或区域体积超过上限 " + MAX_REGION_BLOCKS + " 格（请分批）");
                return;
            }
            var reg = srv.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);

            /* 记录破坏前的背包物品数，用于统计掉落 */
            int before = countItems(fp);

            for (BlockPos p : targets) {
                var st = fp.level().getBlockState(p);
                if (st.isAir()) { stat[2]++; continue; }
                String bn = String.valueOf(reg.getKey(st.getBlock()));
                if (bn.contains("bedrock") || bn.contains("barrier") || bn.contains("end_portal")
                        || bn.contains("command_block") || bn.contains("structure_block")) {
                    stat[2]++;
                    continue;
                }
                try {
                    /* 普通玩家够不到 4.5 格外；够不到就跳过，不再传送过去。 */
                    if (fp.distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5) > 4.5 * 4.5) {
                        stat[2]++;
                        if (failed.size() < 20) failed.add(p.getX()+","+p.getY()+","+p.getZ()+" 超出普通玩家手臂距离");
                        continue;
                    }
                    boolean ok = fp.gameMode.destroyBlock(p);
                    if (ok) stat[0]++; else { stat[1]++; if (failed.size() < 20) failed.add(p.getX()+","+p.getY()+","+p.getZ()); }
                } catch (Throwable t) {
                    stat[1]++;
                    if (failed.size() < 20) failed.add(p + ":" + t);
                }
            }
            stat[2] += 0;   /* 保持结构简单 */
        }, 60000);

        if (e != null) return e;
        return Json.obj("ok", "true",
                "broke", String.valueOf(stat[0]),
                "failed", String.valueOf(stat[1]),
                "skipped", String.valueOf(stat[2]),
                "failedList", Json.arr(toQuoted(failed)),
                "ms", String.valueOf(System.currentTimeMillis() - t0));
    }

    /**
     * 把一个区域清空（拆房）。
     * x1,y1,z1 到 x2,y2,z2 的闭区间立方体。
     *
     * @param keepOres 是否跳过矿物（true 时保留矿石）
     */
    public String demolish(String fakeName, int x1, int y1, int z1, int x2, int y2, int z2,
                           boolean keepOres, int maxBlocks) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        /*
         * 【2026-10-17 修：区域必须先按体积预检（纯算术，放在 call 外面）】
         * 原来的 `break outer` 只看 `stat[0] >= maxBlocks`（**成功破坏**的计数）。
         * 全空气区域（或 y 越界的 `void_air`）→ `stat[0]` 永远 0 → 跑满整个立方体；
         * 坐标到 int 边界时 `x++` 回绕成 MIN → `x <= MAX` 恒真 → **无限循环** →
         * 主线程 OOM、watchdog 强杀 → 存档可能被截断。
         * 这里先拒绝，连主线程任务都不投递。
         */
        long dvx = (long) Math.max(x1, x2) - Math.min(x1, x2) + 1L;
        long dvy = (long) Math.max(y1, y2) - Math.min(y1, y2) + 1L;
        long dvz = (long) Math.max(z1, z2) - Math.min(z1, z2) + 1L;
        long dvol = dvx * dvy * dvz;
        if (dvol <= 0 || dvol > MAX_DEMOLISH_VOXELS) {
            return Json.obj("ok", "false", "error", Json.q(
                    "区域太大或坐标非法：体积 " + dvol + " 格，上限 " + MAX_DEMOLISH_VOXELS
                            + " 格。请分段 /demolish"));
        }

        final int[] stat = new int[4];   /* [0]=破坏 [1]=跳过 [2]=失败 [3]=总格数 */
        final Map<String, Integer> byType = new LinkedHashMap<>();
        final long t0 = System.currentTimeMillis();

        String e = call(() -> {
            int lx1 = Math.min(x1, x2), lx2 = Math.max(x1, x2);
            int ly1 = Math.min(y1, y2), ly2 = Math.max(y1, y2);
            int lz1 = Math.min(z1, z2), lz2 = Math.max(z1, z2);
            var reg = srv.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
            var lvl = fp.level();

            outer:
            for (int y = ly1; y <= ly2; y++) {
                for (int x = lx1; x <= lx2; x++) {
                    for (int z = lz1; z <= lz2; z++) {
                        stat[3]++;
                        /* 兜底：即使体积检查被绕过，也不让它跑过上限太多 */
                        if (stat[3] > MAX_DEMOLISH_VOXELS) break outer;
                        if (stat[0] >= maxBlocks) break outer;
                        BlockPos p = new BlockPos(x, y, z);
                        var st = lvl.getBlockState(p);
                        if (st.isAir()) { stat[1]++; continue; }
                        String bn = String.valueOf(reg.getKey(st.getBlock()));
                        if (bn.contains("bedrock") || bn.contains("barrier") || bn.contains("end_portal")
                                || bn.contains("command_block") || bn.contains("structure_block")
                                || bn.contains("chest") || bn.contains("shulker")) {
                            stat[1]++;
                            continue;
                        }
                        if (keepOres && (bn.contains("_ore") || bn.contains("ancient_debris")
                                || bn.contains("diamond") || bn.contains("emerald"))) {
                            stat[1]++;
                            continue;
                        }
                        try {
                            if (fp.distanceToSqr(x + 0.5, y, z + 0.5) > 4.5 * 4.5) {
                                stat[2]++;
                                continue;
                            }
                            if (fp.gameMode.destroyBlock(p)) {
                                stat[0]++;
                                byType.merge(bn, 1, Integer::sum);
                            } else {
                                stat[2]++;
                            }
                        } catch (Throwable t) {
                            stat[2]++;
                        }
                    }
                }
            }
        }, 120000);

        if (e != null) return e;
        List<String> types = new ArrayList<>();
        byType.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .limit(20)
                .forEach(en -> types.add(Json.obj("block", Json.q(en.getKey()), "count", String.valueOf(en.getValue()))));

        /*
         * 【2026-12-02】broke=0 却 ok:true 是假成功：
         * 目标全在 4.5 格交互距离外（或全是不可破坏方块）时，旧实现回
         * {"ok":"true","broke":"0","failed":"2"}，调用方会以为拆完了。
         */
        if (stat[0] == 0 && stat[2] > 0) {
            return Json.obj("ok", "false",
                    "broke", "0",
                    "skipped", String.valueOf(stat[1]),
                    "failed", String.valueOf(stat[2]),
                    "scanned", String.valueOf(stat[3]),
                    "error", Json.q("一块也没拆掉：目标超出假人 4.5 格交互距离，或方块不可破坏"));
        }
        return Json.obj("ok", "true",
                "broke", String.valueOf(stat[0]),
                "skipped", String.valueOf(stat[1]),
                "failed", String.valueOf(stat[2]),
                "scanned", String.valueOf(stat[3]),
                "byType", Json.arr(types),
                "ms", String.valueOf(System.currentTimeMillis() - t0));
    }

    /**
     * 让假人从当前位置走到目标点。
     *
     * 实现：先用 PathFinder（A*）算出可站立路径；无路直接 ok:false。
     * 有路就交给 Army 每 tick 按正常步速沿路径点行走，不瞬移、不穿墙。
     * 到达 / 卡住 / 超时会写进 /walk/status，供同步等待或异步查询。
     *
     * @param stepMs 0 = 正常步速；>0 按比例放慢（兼容旧参数，不再逐格瞬移）
     */
    /**
     * 手动 /walk：先给该假人打“手动控制”标记，军团循环在标记期内不得覆盖路径。
     * 无路/失败会立刻解除标记，避免假人被永久冻住。
     */
    public String walkManual(String fakeName, int tx, int ty, int tz, int stepMs, int maxNodes) {
        Army.markManualWalk(fakeName, 65000L);
        String r = walkTo(fakeName, tx, ty, tz, stepMs, maxNodes);
        if (r != null && (r.contains("\"state\":\"failed\"") || r.contains("\"ok\":\"false\""))) {
            Army.clearManualWalk(fakeName);
        }
        return r;
    }

    public String walkTo(String fakeName, int tx, int ty, int tz, int stepMs, int maxNodes) {        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        final String[] outJson = new String[1];
        final long t0 = System.currentTimeMillis();

        String e = call(() -> {
            BlockPos to = new BlockPos(tx, ty, tz);
            double d = Math.sqrt(fp.distanceToSqr(tx + 0.5, ty, tz + 0.5));
            if (d < 2.0) {
                outJson[0] = Json.obj("ok", "true", "arrived", "true", "steps", "0",
                        "note", Json.q("已在目标附近"));
                return;
            }
            /*
             * 【2026-12-02 修：/walk 原来只有“直线挤过去”】
             * 旧实现只把目标塞进 Army.submitWalk，由每 tick 朝目标方向给速度；
             * 文档却写着“A* 寻路”。遇到墙、水、坑就原地蹭，接口还照样回 walking:true。
             * 现在先在服务器线程算一次 A*（PathFinder），无路直接 ok:false，
             * 有路就把真实路径交给 Army 逐点跟随；到没到由 /walk/status 如实回传。
             */
            PathFinder.Result pr = PathFinder.findDetailed(fp.level(),
                    BlockPos.containing(fp.getX(), fp.getY(), fp.getZ()), to, maxNodes);
            if (pr.path.isEmpty()) {
                if ("already_there".equals(pr.reason)) {
                    outJson[0] = Json.obj("ok", "true", "arrived", "true", "steps", "0",
                            "reason", Json.q("already_there"),
                            "nodesVisited", String.valueOf(pr.nodesVisited),
                            "note", Json.q("当前位置已与目标格重合"));
                    return;
                }
                outJson[0] = Json.obj("ok", "false",
                        "state", Json.q("failed"),
                        "error", Json.q("A* 找不到从当前位置到 (" + tx + "," + ty + "," + tz
                                + ") 的可行路径（原因 " + pr.reason + "，访问 " + pr.nodesVisited
                                + " 节点，上限 " + maxNodes + "）"),
                        "reason", Json.q("A* 找不到从当前位置到 (" + tx + "," + ty + "," + tz
                                + ") 的可行路径（原因 " + pr.reason + "，访问 " + pr.nodesVisited
                                + " 节点，上限 " + maxNodes + "）"),
                        "from", Json.obj("x", String.valueOf(fp.getX()),
                                "y", String.valueOf(fp.getY()), "z", String.valueOf(fp.getZ())),
                        "maxNodes", String.valueOf(maxNodes),
                        "nodesVisited", String.valueOf(pr.nodesVisited),
                        "truncated", pr.truncated ? "true" : "false");
                return;
            }
            java.util.List<BlockPos> path = pr.path;
            Army.submitWalkPath(fakeName, tx + 0.5, ty, tz + 0.5, path, stepMs);
            outJson[0] = Json.obj("ok", "true", "walking", "true",
                    "nodes", String.valueOf(path.size()),
                    "nodesVisited", String.valueOf(pr.nodesVisited),
                    "from", Json.obj("x", String.valueOf(fp.getX()),
                            "y", String.valueOf(fp.getY()), "z", String.valueOf(fp.getZ())),
                    "to", Json.obj("x", String.valueOf(tx + 0.5),
                            "y", String.valueOf(ty), "z", String.valueOf(tz + 0.5)),
                    "note", Json.q("路径已算好，正在走；用 /walk/status?name= 查结果"));
        }, 60000);

        if (e != null) return e;
        return outJson[0] != null ? outJson[0] : Json.obj("ok", "false", "error", Json.q("未知错误"));
    }

    /** /walk/status：查最近一次 /walk 的真实结果（只读 volatile 字段，不排队到主线程）。 */
    public String walkStatus(String fakeName) {
        return Army.walkStatusJson(fakeName);
    }

    /** /walk 同步等待后的结论（ok 只在真的到达时为 true）。 */
    public String walkResult(String fakeName) {
        return Army.walkResultJson(fakeName);
    }

    /** /walk 等待超时：把“还在走”写进状态。 */
    public void noteWalkWaitTimeout(String fakeName, long waitMs) {
        Army.noteWalkWaitTimeout(fakeName, waitMs);
    }

    /**
     * 判断某个坐标能不能站一个假人（占 2 格高）。
     *
     * 【2026-10-16 修①：下方悬空导致坠落】
     * 原来只检查脚+头两格有没有碰撞，**从不检查下方有没有地面**。
     * 后果（实测）：/tpto 把假人放到半空，他从 y≈107 坠到 y=92，
     * 摔掉约 4 点血（14.3 -> 10.4）。位置判定必须"能站起来"，
     * 而不是"能悬停"。
     *
     * 【2026-10-17 修②：`!blocksMotion()` 对"顶面低于 1 格的方块"判错】
     * 修①之后，脚格/头格这一半仍在用 `!blocksMotion()`。但
     * `blocksMotion()` 表示的是"**这个方块**是否阻挡移动"，而不是
     * "**这一格的这个高度**是否被占用" —— 两者对"顶面低于 1.0 的方块"并不等价：
     *
     * 站在半砖上时脚在 y=64.5，那一格的下半是实心、上半是空的，
     * 可是半砖的 `blocksMotion()` 返回 **true** → 判成"脚被挡住" → 落点被拒。
     *
     * 离线探针实测（`tools\CollisionProbe.java`，不需要进游戏）：
     *
     * ```
     *   white_carpet  blocksMotion=false  旧判据恰好正确
     *   snow(1层)     blocksMotion=false  旧判据恰好正确
     *   oak_slab      blocksMotion=TRUE   ✗ 旧判据判成"不可站"
     *   dirt_path     blocksMotion=TRUE   ✗ 同上
     *   farmland      blocksMotion=TRUE   ✗ 同上
     *   soul_sand     blocksMotion=TRUE   ✗ 同上
     * ```
     *
     * （注意：任务书 D1 的原始注释说"台阶、雪层、地毯这些方块 blocksMotion() 为 false"，
     *   **地毯和雪层是对的，台阶是错的** —— 半砖的 blocksMotion() 是 true。）
     *
     * 症状很隐蔽：**不是坠落，而是静默降级** —— 8 个方向全被拒 →
     * 向下搜最多 24 格 → `note` 变成"已向下找到最近的可站立地面"，
     * 假人落在低处。调用方看到 `ok=true` 和一句听起来正常的说明，
     * 根本不会意识到落点错了。
     *
     * 现在改用**实体包围盒与方块碰撞形状的相交测试**（原版 `Level.noCollision`
     * 的做法）：假人盒宽 0.6、高 1.8，脚在 y。这个判据在上面 7 个场景里
     * 全部正确（探针 0 处不符），而且天然覆盖了原来的"头格"检查。
     */
    private boolean canStandAt(ServerLevel lvl, double x, double y, double z) {
        if (!boxFree(lvl, x, y, z)) return false;
        /* 脚下那一格必须有支撑面 —— 见修①，以及 hasSupportBelow 的注释。 */
        return hasSupportBelow(lvl, x, y, z);
    }

    /**
     * 假人（宽 0.6、高 1.8）的包围盒在该位置放得下吗？
     *
     * 用碰撞形状做相交测试，**不是** `blocksMotion()` —— 后者表示的是
     * "这个方块是否阻挡移动"，对"顶面低于 1 格的方块"（半砖 / 土径 / 耕地 /
     * 灵魂沙）会误判成"这一格被占据"，把合法位置判成不可用。
     * 详见 canStandAt 的注释，以及离线探针 `tools\CollisionProbe.java`。
     *
     * `/spawn` 与 `/tpto` 共用它：前者只要求放得下（允许生成在半空、之后自由下落），
     * 后者另外还要求脚下有支撑面。
     */
    private static boolean boxFree(ServerLevel lvl, double x, double y, double z) {
        /*
         * 【2026-10-17 修】NaN / Infinity 会让 AABB 退化成无意义数值
         * （`Mth.floor(NaN)` 收窄成 0），可能"刚好放行"，然后以 NaN 坐标创建实体。
         * `/spawn?x=NaN` 是**可达**的：`Double.parseDouble` 接受 "NaN"，
         * 而 `/spawn` 从未校验 `Double.isNaN`（只有 `/tp` 查了 NaN，且不查 Infinity）。
         */
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return false;
        return lvl.noCollision(new AABB(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3));
    }

    /**
     * 统计背包里与 proto 同物品的总数。
     *
     * ── 【2026-10-17 修②：用来给 `/take` 算真实放入量】────────────────
     * 不能靠 `Inventory#add` 的返回值或传入 stack 的残留量反推 ——
     * 它在"创造模式 + 放不下"时会 `setCount(0); return true`（javap 确认），
     * 于是"什么都没放进去"却看起来"全放下了"，容器被扣而物品凭空销毁。
     *
     * 用**前后总数差**算，对 add 的任何内部分支都成立。
     */
    private static int countItem(net.minecraft.world.entity.player.Inventory inv,
                                 net.minecraft.world.item.ItemStack proto) {
        int n = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var s = inv.getItem(i);
            if (s != null && !s.isEmpty() && s.getItem() == proto.getItem()) {
                n += s.getCount();
            }
        }
        return n;
    }

    /**
     * 脚下是否有可站立的支撑面。
     *
     * 用碰撞体积判断，而不是 `blocksMotion()` —— 下层台阶、地毯这类方块
     * `blocksMotion()` 可能为 false，但其实是站得住的实体表面。
     *
     * ── 【2026-10-17 修②：y 取整错位（这是我上一版引入的 bug）】────────────
     * 上一版调用是 `hasSupportBelow(lvl, BlockPos.containing(x, y, z))`，
     * 方法里再 `.below()`。但 `BlockPos.containing` 是**向下取整**：
     *
     * ```
     * 站在完整方块顶面  y = 64.0 → containing = 64 → below = 63  ✓（支撑在 63）
     * 站在半砖顶面      y = 63.5 → containing = 63 → below = 62  ✗（支撑其实是 63 那一格的半砖）
     * 站在地毯上        y = 64.0625 → containing = 64 → below = 63 ✗（同上）
     * ```
     *
     * 后果与 D1 原症状方向相反但同样隐蔽：**8 个方向全被判"无支撑"→ 静默降级成向下搜**。
     * 只在 y 恰为整数（站在完整方块上）时碰巧正确，所以离线探针也测不出来。
     *
     * 正确做法：查「脚正下方那一点」所在的那一格 ——
     * `y - ε` 落在哪格就查哪格，两种情况都正确：
     * ```
     * y = 64.0  → 63.9999999 → floor 63 ✓
     * y = 63.5  → 63.4999999 → floor 63 ✓（半砖自己）
     * ```
     */
    private boolean hasSupportBelow(ServerLevel lvl, double x, double y, double z) {
        BlockPos under = BlockPos.containing(x, y - 1.0E-7, z);
        var shape = lvl.getBlockState(under)
                .getCollisionShape(lvl, under, CollisionContext.empty());
        return !shape.isEmpty();
    }

    /**
     * 直接传送到坐标。
     *
     * 【2026-10-16 增强】加了 dim 参数 —— 以前只能在本维度内传送，
     * 跨维度（主世界 <-> 下界/末地）根本做不到，而玩家一个传送门就到了。
     * 现在 dim 留空 = 不换维度；给了维度名就跨维度传送。
     *
     * 注意用的是 8 参数版 teleportTo(ServerLevel, x, y, z, Set&lt;Relative&gt;, yaw, pitch, bool)：
     * 2 参数版（x,y,z）**只能在本维度内**用。
     */
    public String teleportFake(String fakeName, double x, double y, double z, String dimName) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        /*
         * 先显式校验维度名。现有的 levelOf(dim, fallback) 找不到维度时会
         * **静默回退**到 fallback —— 跨维度要是传错了地方却不报错，
         * 调用方会以为成功了。所以这里用 levelOf(dim, null) 单独判一次。
         */
        if (dimName != null && !dimName.isEmpty() && levelOf(dimName, null) == null) {
            return Json.obj("ok", "false", "error",
                    Json.q("找不到维度 " + dimName
                            + "（可用：minecraft:overworld / minecraft:the_nether / minecraft:the_end）"));
        }
        ServerLevel dest = levelOf(dimName, (ServerLevel) fp.level());
        final ServerLevel d = dest;
        final boolean[] ok = new boolean[1];
        String e = call(() -> {
            ok[0] = fp.teleportTo(d, x, y, z, Set.of(), fp.getYRot(), fp.getXRot(), false);
        }, 10000);
        if (e != null) return e;
        if (!ok[0]) return Json.obj("ok", "false", "error", Json.q("传送被服务端拒绝（目标坐标可能非法）"));
        return Json.obj("ok", "true", "x", Json.num(x), "y", Json.num(y), "z", Json.num(z),
                "dim", Json.q(d.dimension().identifier().toString()));
    }

    /**
     * 把假人传送到另一个玩家（真人或假人）身边。
     *
     * 为什么不是"传送到他的坐标"：那样两个实体会重叠，假人会窒息。
     * 这里按 8 个方向找第一个能站的位置，找不到才退回目标脚底。
     *
     * @param fakeName   要移动的假人。
     * @param targetName 目标玩家名（真人优先，其次假人）。
     */
    public String teleportFakeTo(String fakeName, String targetName) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        ServerPlayer target = srv.getPlayerList().getPlayerByName(targetName);
        if (target == null) return Json.obj("ok", "false", "error", Json.q("找不到玩家 " + targetName));
        if (target == fp) return Json.obj("ok", "false", "error", Json.q("目标就是它自己"));

        ServerLevel lvl = (ServerLevel) target.level();
        final double tx = target.getX(), ty = target.getY(), tz = target.getZ();

        /* 8 个方向各试一次，找第一个站得下的位置 */
        final double[][] offsets = {
                {1, 0}, {-1, 0}, {0, 1}, {0, -1},
                {1, 1}, {-1, 1}, {1, -1}, {-1, -1},
        };
        /*
         * ── 【2026-10-17 修 S1：选落点也必须挪进 call()】──────────────────
         * `canStandAt` 会读方块（boxFree → noCollision，hasSupportBelow → getBlockState），
         * 而这里一次要试 **8 个方向 + 最多向下 24 层 × 8 方向 = 最多 200 次**。
         * 目标在未加载区块时，这些读取会在 **HTTP 线程**上触发**同步区块加载/生成** ——
         * 与 `spawnFake` 的 U8 是同一个错误，当时只修了 spawnFake 那一半（孪生兄弟漏了）。
         *
         * 现在把"选落点 + 传送"整体放进**同一个主线程任务**，
         * 顺带消掉了 choice 与 teleport 之间的 TOCTOU 窗口。
         */
        final double[] outXyz = new double[3];   /* 选中的落点 */
        final int[] flags = new int[1];          /* 0=正常 1=向下找到 2=兜底 */
        final boolean[] ok = new boolean[1];

        String e = call(() -> {
            double[] chosen = null;
            for (double[] o : offsets) {
                if (canStandAt(lvl, tx + o[0], ty, tz + o[1])) {
                    chosen = new double[]{tx + o[0], ty, tz + o[1]};
                    break;
                }
            }
            /*
             * 【2026-10-16 修：找不到地面时向下搜，而不是硬放半空】
             * 玩家在半空时，目标周围 8 格可能全部悬空（canStandAt 要求有支撑面）。
             * 原来的兜底是直接传到目标脚底 —— 那是半空，假人会坠落受伤。
             * 现在改为：从目标所在高度向下找第一个能站住的位置。
             */
            if (chosen == null) {
                for (int dy = 1; dy <= 24 && chosen == null; dy++) {
                    for (double[] o : offsets) {
                        if (canStandAt(lvl, tx + o[0], ty - dy, tz + o[1])) {
                            chosen = new double[]{tx + o[0], ty - dy, tz + o[1]};
                            flags[0] = 1;
                            break;
                        }
                    }
                }
            }
            if (chosen == null) {
                chosen = new double[]{tx, ty, tz};
                flags[0] = 2;
            }
            outXyz[0] = chosen[0];
            outXyz[1] = chosen[1];
            outXyz[2] = chosen[2];
            ok[0] = fp.teleportTo(lvl, outXyz[0], outXyz[1], outXyz[2],
                    Set.of(), fp.getYRot(), fp.getXRot(), false);
        }, 15000);   /* 最多 200 次方块读取 + 传送；比原来的 10 秒留了余量 */

        if (e != null) return e;
        if (!ok[0]) return Json.obj("ok", "false", "error", Json.q("传送被服务端拒绝"));

        final double fx = outXyz[0], fy = outXyz[1], fz = outXyz[2];
        final int flag = flags[0];

        return Json.obj("ok", "true",
                "fake", Json.q(fakeName), "to", Json.q(targetName),
                "x", Json.num(fx), "y", Json.num(fy), "z", Json.num(fz),
                "dim", Json.q(lvl.dimension().identifier().toString()),
                "note", Json.q(flag == 2
                        /*
                         * 【2026-10-17 修：第 3 态的文案与真实结果不符】
                         * 兜底分支把 chosen 设成 {tx, ty, tz} = **目标自己的坐标**，
                         * 也就是假人与目标 AABB 完全重叠 —— 风险是"窒息"，不是"坠落"。
                         * 上一版写"只能传到它脚底（可能悬空坠落）"是从任务书抄的，
                         * 但任务书对代码的想像是错的。备份版（.bak-20261016-204851）
                         * 原本写的就是"可能重叠"，这次改回准确表述。
                         */
                        ? "目标周围 24 格内都找不到可站立的地面，只能传到目标的坐标（会与目标重叠，可能窒息）"
                        : (flag == 1
                                ? "目标周围是空中，已向下找到最近的可站立地面"
                                : "落在目标旁边 1 格")));
    }

    /**
     * 让假人精确看向一个坐标点。
     *
     * 为什么需要它：Carpet 的 `/action look` 只有 north/south/east/west/up/down
     * 六个**固定方向**，没法瞄准"那个具体的活板门"。
     * 而 `use`/`attack` 都是按假人的视线做射线检测的 ——
     * 瞄不准，右键就点不到任何东西。
     */
    public String lookAtPoint(String fakeName, double x, double y, double z) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        String e = call(() -> fp.lookAt(EntityAnchorArgument.Anchor.EYES, new Vec3(x, y, z)), 10000);
        if (e != null) return e;
        return Json.obj("ok", "true", "fake", Json.q(fakeName),
                "lookingAt", Json.q(x + ", " + y + ", " + z),
                "eyeDistance", Json.num(Math.sqrt(fp.distanceToSqr(x, y, z))));
    }

    /* ================= PVP / 真人感知（2026-10-17 新增） =================
     * 起因：假人的 attack 走"视线射线命中"，而接口读不到真人的坐标，
     * 于是"遥控假人打真人"几乎必空（实测连点 8 次、贴身 1.3 格仍打空）。
     * 这里补三条不走射线的路径：
     *   /who                 列出真人玩家（坐标/血量/维度）—— 解决"看不见"
     *   /hit?name=&target=   服务端直接 attack()，绕开射线 —— 解决"打不中"
     *   /face?name=&target=  盯住某个真人（配合 Carpet 的 attack 用）
     */

    /**
     * 列出**真人玩家**（排除 Carpet 假人）：坐标、血量、游戏模式、维度。
     *
     * @return JSON。
     */
    public String realPlayersJson() {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        final List<String> out = new ArrayList<>();
        String e = call(() -> {
            for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                if (p instanceof EntityPlayerMPFake) continue;
                out.add(Json.obj(
                        "name", Json.q(p.getGameProfile().name()),
                        "x", Json.num(p.getX()),
                        "y", Json.num(p.getY()),
                        "z", Json.num(p.getZ()),
                        "health", Json.num(p.getHealth()),
                        "maxHealth", Json.num(p.getMaxHealth()),
                        "gamemode", Json.q(p.gameMode() == null ? "?" : p.gameMode().getName()),
                        "dimension", Json.q(p.level().dimension().identifier().toString())));
            }
        }, 10000);
        if (e != null) return e;
        return Json.obj("ok", "true", "count", String.valueOf(out.size()), "players", Json.arr(out));
    }

    /**
     * 视线检测：从 a 的眼睛到 b 的眼睛之间有没有方块挡着。
     *
     * 为什么必须自己查：Minecraft 的**客户端**才做射线遮挡判定，
     * 服务端 `ServerPlayer.attack()` 只校验距离。少了这条，假人就能隔着
     * 活板门 / 玻璃 / 墙打人 —— 2026-10-17 玩家实测抓到过。
     *
     * @return true = 看得见（可以打）。
     */
    private boolean canSee(ServerPlayer a, net.minecraft.world.entity.Entity b) {
        try {
            Vec3 from = a.getEyePosition();
            Vec3 to = b.position().add(0, b.getBbHeight() * 0.85, 0);
            var hit = a.level().clip(new net.minecraft.world.level.ClipContext(
                    from, to,
                    net.minecraft.world.level.ClipContext.Block.COLLIDER,
                    net.minecraft.world.level.ClipContext.Fluid.NONE, a));
            return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS;
        } catch (Throwable t) {
            /* 判定本身出错时宁可放行（否则一次异常就让假人永远打不到人） */
            return true;
        }
    }

    /**
     * 让假人**直接攻击**一个玩家（真人优先，其次假人），不走视线射线。
     *
     * 这是 PVP 的关键：Carpet 的 `attack` 靠视线命中，瞄歪就空；
     * 这里在服务端直接 `ServerPlayer.attack(target)`，只要距离够就一定命中，
     * 并把**目标血量的前后差值（damage）**回报出来 —— 不再靠"猜打没打中"。
     *
     * @param fakeName   出手的假人。
     * @param targetName 被打的目标玩家名。
     * @return JSON；距离 > 6 格直接拒绝（免得你以为打了）。
     */
    public String attackPlayer(String fakeName, String targetName) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        final double[] info = new double[3];   /* 0=距离 1=打前血 2=打后血 */
        final String[] err = new String[1];
        String e = call(() -> {
            ServerPlayer t = srv.getPlayerList().getPlayerByName(targetName);
            if (t == null) { err[0] = "找不到玩家 " + targetName; return; }
            if (t == fp) { err[0] = "目标就是它自己"; return; }
            info[0] = Math.sqrt(fp.distanceToSqr(t));
            if (info[0] > 6.0) { err[0] = "太远（超过 6 格）"; return; }
            /* 视线检测：服务端 attack() 不查遮挡，不补这条就能隔活板门/玻璃打人（玩家实测抓到的） */
            if (!canSee(fp, t)) { err[0] = "视线被方块挡住（不能隔墙/隔活板门打）"; return; }
            info[1] = t.getHealth();
            fp.lookAt(EntityAnchorArgument.Anchor.EYES, t.getEyePosition());
            fp.attack(t);
            /* 2026-10-17 复盘：去掉这行会让假人的攻击蓄力一直不涨，一刀结算 0 伤害（实测 /hit 连续 3 刀全 0）。
             * 所以保留：每次出手后重置蓄力 => 每刀按满蓄力算，表现为"手速极快"。 */
            fp.resetAttackStrengthTicker();
            fp.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            info[2] = t.getHealth();
            RewardSystem.recordDamageDealt(fakeName, Math.max(0, info[1] - info[2]),
                    info[1] > 0 && (info[2] <= 0 || t.isDeadOrDying()));
        }, 5000);
        if (e != null) return e;
        if (err[0] != null) {
            return Json.obj("ok", "false", "error", Json.q(err[0]),
                    "distance", Json.num(info[0]));
        }
        double dealt = info[1] - info[2];
        if (dealt <= 0) {
            return Json.obj("ok", "false",
                    "error", Json.q("命中已发出，但目标血量没有变化（护甲/抗性/无敌帧/创造模式）"),
                    "fake", Json.q(fakeName),
                    "target", Json.q(targetName),
                    "distance", Json.num(info[0]),
                    "targetHealthBefore", Json.num(info[1]),
                    "targetHealthAfter", Json.num(info[2]),
                    "damage", Json.num(0));
        }
        return Json.obj("ok", "true",
                "fake", Json.q(fakeName),
                "target", Json.q(targetName),
                "distance", Json.num(info[0]),
                "targetHealthBefore", Json.num(info[1]),
                "targetHealthAfter", Json.num(info[2]),
                "damage", Json.num(dealt));
    }

    /**
     * 让假人盯住某个玩家（只转视角，不出手）。
     *
     * @param fakeName   假人。
     * @param targetName 目标玩家名。
     * @return JSON。
     */
    public String facePlayer(String fakeName, String targetName) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        final String[] err = new String[1];
        final double[] info = new double[1];
        String e = call(() -> {
            ServerPlayer t = srv.getPlayerList().getPlayerByName(targetName);
            if (t == null) { err[0] = "找不到玩家 " + targetName; return; }
            info[0] = Math.sqrt(fp.distanceToSqr(t));
            fp.lookAt(EntityAnchorArgument.Anchor.EYES, t.getEyePosition());
        }, 5000);
        if (e != null) return e;
        if (err[0] != null) return Json.obj("ok", "false", "error", Json.q(err[0]));
        return Json.obj("ok", "true", "fake", Json.q(fakeName),
                "target", Json.q(targetName), "distance", Json.num(info[0]));
    }

    /**
     * 让假人对准某个方块并右键一次（开门 / 按按钮 / 拉杆 / 开箱子 / 用工作台）。
     *
     * 这是 `/action use` 的**精确版**：先 lookAt 那个方块，再下发 Carpet 的 `use once`。
     * 原来的 `/action use` 只会按当前朝向瞎点，所以"开不了活板门"——
     * 假人根本没看向那扇门。
     *
     * 交互距离上限约 4.5 格，超过就直接拒绝并告诉你还差多远（免得你以为成功了）。
     *
     * 注意：不能把 runCommandAsServer 嵌进 call() 里 —— 两者都在服务器主线程排队，
     * 嵌套会死锁。所以这里是先后两次独立调用。
     */
    public String useAt(String fakeName, double x, double y, double z) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        /*
         * 距离检查：从假人眼睛到目标方块中心的距离。
         * 阈值用 USE_REACH 常量 —— 见它的定义，别再在报错文本里手写数字。
         */
        final double dist = Math.sqrt(fp.distanceToSqr(x + 0.5, y + 0.5, z + 0.5));
        if (dist > USE_REACH) {
            return Json.obj("ok", "false", "error",
                    Json.q("太远了：假人眼到目标 " + Math.round(dist * 10) / 10.0
                            + " 格，超过交互距离 " + USE_REACH + " 格。先用 /walk 或 /tpto 走近。"),
                    "distance", Json.num(dist),
                    "reach", Json.num(USE_REACH));
        }

        /* 第 1 步：瞄准（对准方块中心，不是角） */
        String e = call(() -> fp.lookAt(EntityAnchorArgument.Anchor.EYES,
                new Vec3(x + 0.5, y + 0.5, z + 0.5)), 10000);
        if (e != null) return e;

        /* 第 2 步：右键一次（Carpet 会按假人当前视线做射线检测） */
        /*
         * 【2026-10-17 新增：交互前后回读方块状态，给出 verified 字段】
         * 起因：实测同一个门、同样站位、同样的 URL ——
         *   从东侧点：ok:true、distance 0.995，门**没开**（下半扇仍 open=false）
         *   换北侧点：ok:true、distance 1.118，门**真的开了**
         *   同站位再点两次：ok:true，门**一直开着、关不回去**
         * 也就是说 ok / note / commandResult 三个字段都不能当判据。
         *
         * 现在：对**有可读状态**的方块（open / powered 属性）比对交互前后的 BlockState，
         * verified=true 表示真的变了、false 表示没变；箱子这类没有状态的不给结论（null）。
         * **不改动 ok 的语义**，避免破坏现有调用方。
         */
        final BlockPos targetPos = BlockPos.containing(x, y, z);
        final net.minecraft.world.level.block.state.BlockState[] stBefore =
                new net.minecraft.world.level.block.state.BlockState[1];
        final net.minecraft.world.level.block.state.BlockState[] stAfter =
                new net.minecraft.world.level.block.state.BlockState[1];
        String eState = call(() -> {
            stBefore[0] = ((ServerLevel) fp.level()).getBlockState(targetPos);
        }, 10000);
        if (eState != null) return eState;

        /*
         * 【2026-12-02 修：`player <name> use once` 不会触发方块交互】
         * 实机对着门/拉杆连点，方块状态始终不变（commandResult 为空、verified=false）。
         * Carpet 的 use 动作只走"使用物品"这一路，不走 useItemOn，门/按钮/拉杆永远不会响应。
         * 现在直接在服务器主线程里做一次真实射线检测 + useItemOn，物品使用作为兜底。
         */
        final String[] actErr = new String[1];
        final String[] hitInfo = new String[1];
        final boolean[] acted = new boolean[1];
        String eAct = call(() -> {
            /*
             * 瞄准点要用方块"碰撞形状"的中心，不能用方块中心：
             * 关着的门只占 3/16 格厚，对准方块中心射线会从门缝穿过去打到后面的地板，
             * 于是 useItemOn 作用在地板上、永远 PASS（实机复现过）。
             */
            var st0 = fp.level().getBlockState(targetPos);
            var shape = st0.getShape(fp.level(), targetPos);
            net.minecraft.world.phys.Vec3 aim;
            if (shape.isEmpty()) {
                aim = net.minecraft.world.phys.Vec3.atCenterOf(targetPos);
            } else {
                var b = shape.bounds();
                aim = new net.minecraft.world.phys.Vec3(
                        targetPos.getX() + b.minX + b.getXsize() / 2,
                        targetPos.getY() + b.minY + b.getYsize() / 2,
                        targetPos.getZ() + b.minZ + b.getZsize() / 2);
            }
            fp.lookAt(EntityAnchorArgument.Anchor.EYES, aim);
            net.minecraft.world.phys.HitResult hit = fp.pick(USE_REACH, 0.0F, false);
            if (!(hit instanceof net.minecraft.world.phys.BlockHitResult bhr)) {
                actErr[0] = "准星没有指向方块（" + (hit == null ? "null" : hit.getType().name()) + "）";
                return;
            }
            hitInfo[0] = bhr.getBlockPos() + " " + fp.level().getBlockState(bhr.getBlockPos()).getBlock();
            net.minecraft.world.InteractionResult ir = fp.gameMode.useItemOn(fp,
                    (ServerLevel) fp.level(), fp.getMainHandItem(),
                    net.minecraft.world.InteractionHand.MAIN_HAND, bhr);
            if (ir.consumesAction()) { acted[0] = true; return; }
            net.minecraft.world.InteractionResult ir2 = fp.gameMode.useItem(fp,
                    (ServerLevel) fp.level(), fp.getMainHandItem(),
                    net.minecraft.world.InteractionHand.MAIN_HAND);
            acted[0] = ir2.consumesAction();
            if (!acted[0]) actErr[0] = "方块与物品都没有响应（" + ir + " / " + ir2 + "，命中 " + hitInfo[0] + "）";
        }, 10000);
        if (eAct != null) return eAct;

        String eState2 = call(() -> {
            stAfter[0] = ((ServerLevel) fp.level()).getBlockState(targetPos);
        }, 10000);
        if (eState2 != null) return eState2;

        boolean failed = !acted[0] && (actErr[0] != null);

        /*
         * 只有"状态可能变化"的方块才给结论：门/活板门/栅栏门/拉杆/按钮都带 open 或 powered。
         * 箱子、熔炉、工作台没有这类属性，交互的真实效果无法从状态读出 -> 给 null。
         */
        String verified = "null";
        var sb = stBefore[0];
        if (sb != null && stAfter[0] != null) {
            boolean stateful = sb.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN)
                    || sb.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED);
            if (stateful) verified = sb.equals(stAfter[0]) ? "false" : "true";
        }

        return Json.obj("ok", failed ? "false" : "true",
                "fake", Json.q(fakeName),
                "target", Json.q(x + ", " + y + ", " + z),
                "distance", Json.num(dist),
                "commandResult", Json.q(actErr[0] == null ? "direct-useItemOn" : actErr[0]),
                "hit", Json.q(hitInfo[0] == null ? "" : hitInfo[0]),
                "verified", verified,
                "stateBefore", Json.q(sb == null ? "?" : String.valueOf(sb)),
                "stateAfter", Json.q(stAfter[0] == null ? "?" : String.valueOf(stAfter[0])),
                "note", Json.q("直接走 useItemOn（射线检测），门/拉杆/按钮会真实响应；"
                        + "verified=true/false 表示方块状态确实变了/没变，null 表示该方块没有可读状态"));
    }


    /** 给假人物品（直接进背包） */
    public String giveFake(String fakeName, String itemId, int count) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        var it = itemOf(itemId);
        if (it == null) return Json.obj("ok", "false", "error", Json.q("未知物品 " + itemId));

        final int want = Math.max(1, count);
        final int[] before = new int[1];
        final int[] after = new int[1];
        String e = call(() -> {
            var proto = new net.minecraft.world.item.ItemStack(it, 1);
            before[0] = countItem(fp.getInventory(), proto);
            fp.getInventory().add(new net.minecraft.world.item.ItemStack(it, want));
            after[0] = countItem(fp.getInventory(), proto);
        }, 10000);
        if (e != null) return e;

        /*
         * 【2026-10-17 修：`Inventory#add` 的返回值会说谎，不能用它判断放进去多少】
         *
         * 两个反例都真机实测过：
         *   ① 生存模式、背包差 4 格满 → add 返回 **false**，但**实际放进 4 个**
         *      （旧代码只回一句"背包已满"，调用方以为一个没进）
         *   ② 创造模式、背包 36 格全满 → add 返回 **true**，但内部 setCount(0)，
         *      **一个都没进去**（旧代码回 ok:true + count，彻底骗人）
         *
         * 所以只能比对"调用前后背包里同种物品的总数差"。
         * 这也是 countItem 存在的意义：它对 add 的任何内部分支都成立。
         */
        int added = Math.max(0, after[0] - before[0]);
        if (added == 0) {
            return Json.obj("ok", "false",
                    "error", Json.q("背包已满（实际放入 0 个）"),
                    "item", Json.q(itemId), "count", String.valueOf(want),
                    "added", "0");
        }
        if (added < want) {
            return Json.obj("ok", "false",
                    "error", Json.q("背包已满：请求 " + want + " 个，实际只放入 " + added + " 个"),
                    "item", Json.q(itemId), "count", String.valueOf(want),
                    "added", String.valueOf(added), "partial", "true");
        }
        return Json.obj("ok", "true", "item", Json.q(itemId),
                "count", String.valueOf(want), "added", String.valueOf(added));
    }

    /** 让假人在指定位置放一个方块（从背包里拿） */
    public String placeBlock(String fakeName, int x, int y, int z, String blockId) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        var blk = blockOf(blockId);
        if (blk == null) return Json.obj("ok", "false", "error", Json.q("未知方块 " + blockId));

        final String[] res = new String[1];
        String e = call(() -> {
            BlockPos p = new BlockPos(x, y, z);
            var lvl = fp.level();
            if (!lvl.getBlockState(p).isAir()) { res[0] = "目标位置已被占据"; return; }
            /*
             * 【2026-10-16 修】原来丢弃 setBlock 的返回值，一律当成功。
             * setBlock 返回 false 的常见情形是 y 超出建筑高度 —— 而前置检查用的是
             * `getBlockState(p).isAir()`，越界 y 返回的是 void_air（isAir()==true），
             * 所以检查会**放行**，然后静默失败、接口报成功。
             */
            if (!lvl.setBlock(p, blk.defaultBlockState(), 3)) {
                res[0] = "放置失败：该位置不可修改（可能 y 超出建筑高度，或被保护）";
                return;
            }
            res[0] = "";
        }, 10000);
        if (e != null) return e;
        if (res[0] != null && !res[0].isEmpty()) return Json.obj("ok", "false", "error", Json.q(res[0]));
        return Json.obj("ok", "true", "placed", Json.q(blockId), "x", String.valueOf(x), "y", String.valueOf(y), "z", String.valueOf(z));
    }

    /** 数一下假人背包里有多少件物品 */
    private static int countItems(EntityPlayerMPFake fp) {
        int n = 0;
        try {
            var inv = fp.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                if (!inv.getItem(i).isEmpty()) n++;
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 解析坐标串：支持 "x,y,z" 用 ; 分隔，以及 "x1,y1,z1-x2,y2,z2" 区域 */
    private static List<BlockPos> parseCoords(String s) {
        List<BlockPos> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        if (s.contains("-") && s.contains(",")) {
            String[] halves = s.split("-");
            if (halves.length == 2) {
                try {
                    String[] a = halves[0].split(",");
                    String[] b = halves[1].split(",");
                    if (a.length >= 3 && b.length >= 3) {
                        int x1 = Integer.parseInt(a[0].trim()), y1 = Integer.parseInt(a[1].trim()), z1 = Integer.parseInt(a[2].trim());
                        int x2 = Integer.parseInt(b[0].trim()), y2 = Integer.parseInt(b[1].trim()), z2 = Integer.parseInt(b[2].trim());
                        /*
                         * 【2026-10-16 修】原来这里直接三重循环展开，**没有任何体积上限**。
                         * `/mine?coords=0,0,0-999,999,999` 会在服务器主线程上构造 10^9 个
                         * BlockPos（约 28GB）→ 必然 OOM；512³ 也有 1.3 亿个对象（约 4GB）。
                         * 这是一条普通 GET 就能触发的无界内存分配。
                         * 现在先算体积，超限就返回空表（调用方会给出明确错误）。
                         *
                         * ── 【2026-10-17 修：`(long)` 加错位置，护栏可被溢出绕过】────
                         * 上一版是 `(long)(max-min+1) * (...)` —— 强转只作用在**第一个因子**，
                         * 而括号内部 `max - min + 1` 仍是 **int 运算**。
                         * `-2147483648 .. 2147483647` 时它在 int 里溢出成 **0** →
                         * `vol=0` → 不超限 → 进入循环 → `x++` 到 MAX 后回绕成 MIN，
                         * `x <= MAX` 恒真 → **无限循环 + 无界 add** → 主线程 OOM 崩溃。
                         *
                         * 现在每个轴单独用 long 算差值，并显式拒绝 `vol <= 0`。
                         */
                        long dx = (long) Math.max(x1, x2) - Math.min(x1, x2) + 1L;
                        long dy = (long) Math.max(y1, y2) - Math.min(y1, y2) + 1L;
                        long dz = (long) Math.max(z1, z2) - Math.min(z1, z2) + 1L;
                        long vol = dx * dy * dz;
                        if (vol <= 0 || vol > MAX_REGION_BLOCKS) return out;
                        for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++)
                            for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
                                for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++)
                                    out.add(new BlockPos(x, y, z));
                        return out;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        for (String one : s.split(";")) {
            String[] p = one.split(",");
            if (p.length < 3) continue;
            try {
                out.add(new BlockPos(Integer.parseInt(p[0].trim()),
                        Integer.parseInt(p[1].trim()),
                        Integer.parseInt(p[2].trim())));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    private static List<String> toQuoted(List<String> in) {
        List<String> o = new ArrayList<>();
        for (String s : in) o.add(Json.q(s));
        return o;
    }

    /* ============================== 取物 / 找物 / 仓库索引 ============================== */

    /** 工作记忆（箱子、标记、笔记） */
    public final WorkMemory memory = new WorkMemory();

    /** 服务器可用的维度名 -> 实际维度，用于按名字找容器 */
    private ServerLevel levelOf(String dimName, ServerLevel fallback) {
        MinecraftServer srv = server;
        if (srv == null) return fallback;
        if (dimName == null || dimName.isEmpty()) return fallback;
        Identifier id = Identifier.tryParse(dimName);
        if (id == null) return fallback;
        ServerLevel l = srv.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        return l != null ? l : fallback;
    }

    /** 读一个方块实体是否是容器，是则返回（否则 null） */
    private static net.minecraft.world.Container containerAt(ServerLevel lvl, BlockPos p) {
        try {
            var be = lvl.getBlockEntity(p);
            if (be instanceof net.minecraft.world.Container c) return c;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 把容器的内容读成 id -> 数量 */
    private static Map<String, Integer> readContainer(net.minecraft.world.Container c) {
        Map<String, Integer> m = new LinkedHashMap<>();
        var reg = net.minecraft.core.registries.BuiltInRegistries.ITEM;
        for (int i = 0; i < c.getContainerSize(); i++) {
            var st = c.getItem(i);
            if (st == null || st.isEmpty()) continue;
            String id = String.valueOf(reg.getKey(st.getItem()));
            m.merge(id, st.getCount(), Integer::sum);
        }
        return m;
    }

    /**
     * 读指定坐标的容器内容，并写入记忆。
     */
    public String readChest(int x, int y, int z, String dim) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));

        final Map<String, Integer> items = new LinkedHashMap<>();
        final String[] errBox = new String[1];
        final String[] dimBox = new String[1];

        String e = call(() -> {
            ServerLevel lvl = levelOf(dim, srv.overworld());
            if (lvl == null) { errBox[0] = "取不到维度"; return; }
            BlockPos p = new BlockPos(x, y, z);
            var c = containerAt(lvl, p);
            if (c == null) { errBox[0] = "(" + x + "," + y + "," + z + ") 不是容器（或区块未加载）"; return; }
            items.putAll(readContainer(c));
            dimBox[0] = lvl.dimension().identifier().toString();
            memory.rememberChest(dimBox[0], x, y, z, items);
        }, 15000);

        if (e != null) return e;
        if (errBox[0] != null) return Json.obj("ok", "false", "error", Json.q(errBox[0]));

        List<String> list = new ArrayList<>();
        items.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .forEach(en -> list.add(Json.obj("item", Json.q(en.getKey()), "count", String.valueOf(en.getValue()))));

        memory.save();
        return Json.obj("ok", "true",
                "at", Json.obj("x", String.valueOf(x), "y", String.valueOf(y), "z", String.valueOf(z)),
                "dim", Json.q(dimBox[0]),
                "kinds", String.valueOf(items.size()),
                "items", Json.arr(list));
    }

    /**
     * 从箱子往假人背包搬东西。
     *
     * @param itemId  要拿的物品（null/空 = 全拿）
     * @param count   拿多少个（-1 = 尽量多）
     */
    public String takeFromChest(String fakeName, int x, int y, int z, String dim, String itemId, int count) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        final int[] moved = new int[2];   /* [0]=拿到的数量 [1]=涉及槽位 */
        final String[] errBox = new String[1];
        final String[] dimBox = new String[1];

        String e = call(() -> {
            ServerLevel lvl = levelOf(dim, (ServerLevel) fp.level());
            if (lvl == null) { errBox[0] = "取不到维度"; return; }
            BlockPos p = new BlockPos(x, y, z);
            if (fp.distanceToSqr(x + 0.5, y, z + 0.5) > 4.5 * 4.5) {
                errBox[0] = "距离目标容器超过普通玩家可交互距离 4.5 格";
                return;
            }

            var c = containerAt(lvl, p);
            if (c == null) { errBox[0] = "目标不是容器"; return; }
            dimBox[0] = lvl.dimension().identifier().toString();

            int want = count < 0 ? Integer.MAX_VALUE : count;
            var reg = net.minecraft.core.registries.BuiltInRegistries.ITEM;
            var inv = fp.getInventory();

            for (int i = 0; i < c.getContainerSize() && moved[0] < want; i++) {
                var st = c.getItem(i);
                if (st == null || st.isEmpty()) continue;
                String id = String.valueOf(reg.getKey(st.getItem()));
                if (itemId != null && !itemId.isEmpty() && !id.contains(itemId)) continue;

                int avail = st.getCount();
                int take = Math.min(avail, want - moved[0]);
                if (take <= 0) break;

                /*
                 * ── 【2026-10-17 修②：不能靠 add 的返回值/残留量反推】──────
                 * 第一版修法是 `actuallyMoved = take - give.getCount()`。
                 * 但 `Inventory#add` 在【创造模式 + 这一格放不下】时会
                 * `setCount(0); return true` —— **什么都没放进去，却把入参清空**
                 * （`javap -c Inventory` 偏移 63-86 确认）。于是
                 * `take - 0 = take` → 容器被扣、物品**凭空销毁**，还报 `taken=N`。
                 *
                 * 现在改用**背包内该物品的前后总计数差**来算真实放入量，
                 * 对 add 的任何内部分支都成立（全放下 / 部分放下 / 创造清空）。
                 */
                int beforeCount = countItem(inv, st);
                inv.add(st.copyWithCount(take));
                int actuallyMoved = countItem(inv, st) - beforeCount;

                if (actuallyMoved > 0) {
                    c.setItem(i, st.copyWithCount(avail - actuallyMoved));
                    c.setChanged();
                    moved[0] += actuallyMoved;
                    moved[1]++;
                }
                if (actuallyMoved < take) break;   /* 没全放下 = 背包满了，停下 */
            }

            /* 更新记忆 */
            memory.rememberChest(dimBox[0], x, y, z, readContainer(c));
        }, 20000);

        if (e != null) return e;
        if (errBox[0] != null) return Json.obj("ok", "false", "error", Json.q(errBox[0]));
        /* 什么都没拿到也回 ok:true 是假成功：容器里没有该物品时必须如实失败。 */
        if (moved[0] == 0) {
            return Json.obj("ok", "false", "taken", "0",
                    "error", Json.q("容器里没有匹配 “" + (itemId == null ? "" : itemId) + "” 的物品"));
        }

        memory.save();
        return Json.obj("ok", "true",
                "taken", String.valueOf(moved[0]),
                "slots", String.valueOf(moved[1]),
                "remainEmpty", "false");
    }

    /**
     * 从假人背包丢出物品（放回世界/给别人）。
     */
    public String dropFromFake(String fakeName, String itemId, int count) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        final int[] dropped = new int[1];
        String e = call(() -> {
            var reg = net.minecraft.core.registries.BuiltInRegistries.ITEM;
            var inv = fp.getInventory();
            int want = count < 0 ? Integer.MAX_VALUE : count;
            for (int i = 0; i < inv.getContainerSize() && dropped[0] < want; i++) {
                var st = inv.getItem(i);
                if (st.isEmpty()) continue;
                String id = String.valueOf(reg.getKey(st.getItem()));
                if (itemId != null && !itemId.isEmpty() && !id.contains(itemId)) continue;
                int take = Math.min(st.getCount(), want - dropped[0]);
                var out = st.copyWithCount(take);
                st.shrink(take);
                fp.drop(out, false, false);
                dropped[0] += take;
            }
        }, 15000);

        if (e != null) return e;
        /*
         * 【2026-12-02 修：丢 0 个也回 ok:true 是假成功】
         * 背包里没有该物品、或 count=0 时，旧实现返回 {"ok":"true","dropped":"0"}，
         * 调用方会以为“已经丢掉了”。现在如实失败并说明原因。
         */
        if (dropped[0] == 0) {
            return Json.obj("ok", "false", "dropped", "0",
                    "error", Json.q("背包里没有匹配 “" + (itemId == null ? "" : itemId)
                            + "” 的物品，或 count 小于 1"));
        }
        return Json.obj("ok", "true", "dropped", String.valueOf(dropped[0]));
    }

    /**
     * 扫描一片区域，把所有容器都记进索引（"找物"的基础）。
     */
    public String indexContainers(double cx, double cy, double cz, int radius, String dim) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));

        /*
         * 【2026-11-20 修：radius 没有上限】
         * 旧实现直接按传入的 radius 三重循环，每格都 getBlockEntity：
         *   radius=50 → 101³ ≈ 103 万格；radius=128 → 1,677 万格
         * 全部在**服务器主线程**上跑，一次调用就能把 TPS 打到 0（watchdog 直接掐服）。
         * 32 → 65³ = 274,625 格，已经是"一次扫描几十万次方块实体"的上限，
         * 更大的范围请分几次 /index 或用 /find 查已有索引。
         */
        int clamped = Math.max(1, Math.min(32, radius));
        final int r = clamped;
        boolean wasClamped = radius > clamped;

        final int[] stat = new int[2];   /* [0]=找到的容器数 [1]=扫描格数 */
        final List<String> list = new ArrayList<>();
        final String[] dimBox = new String[1];
        final double[] base = new double[] { cx, cy, cz };

        String e = call(() -> {
            ServerLevel lvl = levelOf(dim, srv.overworld());
            if (lvl == null) return;
            dimBox[0] = lvl.dimension().identifier().toString();

            /* 未给坐标：以第一个真实玩家为基准 */
            if (Double.isNaN(cx) || Double.isNaN(cy) || Double.isNaN(cz)) {
                ServerPlayer ref = null;
                for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                    if (!isFake(p)) { ref = p; break; }
                }
                if (ref == null) {
                    for (ServerPlayer p : srv.getPlayerList().getPlayers()) { ref = p; break; }
                }
                if (ref == null) return;
                lvl = (ServerLevel) ref.level();
                dimBox[0] = lvl.dimension().identifier().toString();
                base[0] = ref.getX(); base[1] = ref.getY(); base[2] = ref.getZ();
            }

            int bx = (int) Math.floor(base[0]), by = (int) Math.floor(base[1]), bz = (int) Math.floor(base[2]);
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        int x = bx + dx, y = by + dy, z = bz + dz;
                        stat[1]++;
                        BlockPos p = new BlockPos(x, y, z);
                        var c = containerAt(lvl, p);
                        if (c == null) continue;
                        Map<String, Integer> items = readContainer(c);
                        memory.rememberChest(dimBox[0], x, y, z, items);
                        stat[0]++;
                        if (list.size() < 200) {
                            List<String> its = new ArrayList<>();
                            items.entrySet().stream()
                                    .sorted((a, b) -> b.getValue() - a.getValue())
                                    .limit(8)
                                    .forEach(en -> its.add(Json.obj("i", Json.q(en.getKey()), "n", String.valueOf(en.getValue()))));
                            list.add(Json.obj("x", String.valueOf(x), "y", String.valueOf(y), "z", String.valueOf(z),
                                    "kinds", String.valueOf(items.size()), "items", Json.arr(its)));
                        }
                    }
                }
            }
        }, 60000);

        if (e != null) return e;
        memory.save();
        return Json.obj("ok", "true",
                "containers", String.valueOf(stat[0]),
                "scanned", String.valueOf(stat[1]),
                "radiusUsed", String.valueOf(r),
                "radiusClamped", wasClamped ? "true" : "false",
                "dim", Json.q(dimBox[0] == null ? "" : dimBox[0]),
                "found", Json.arr(list));
    }

    /**
     * 在记忆里搜"哪个箱子有这个东西"，按离参考点远近排序。
     */
    public String findItem(String itemId, String dim) {
        double fx = 0, fy = 0, fz = 0;
        ServerPlayer ref = null;
        MinecraftServer srv = server;
        if (srv != null) {
            for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                if (!isFake(p)) { ref = p; break; }
            }
            if (ref == null) {
                for (ServerPlayer p : srv.getPlayerList().getPlayers()) { ref = p; break; }
            }
        }
        if (ref != null) { fx = ref.getX(); fy = ref.getY(); fz = ref.getZ(); }

        List<WorkMemory.Chest> hits = memory.findItem(itemId, fx, fy, fz, dim);
        List<String> list = new ArrayList<>();
        for (WorkMemory.Chest c : hits) {
            if (list.size() >= 50) break;
            double d = Math.sqrt(Math.pow(c.x + 0.5 - fx, 2) + Math.pow(c.y + 0.5 - fy, 2) + Math.pow(c.z + 0.5 - fz, 2));
            list.add(Json.obj(
                    "x", String.valueOf(c.x), "y", String.valueOf(c.y), "z", String.valueOf(c.z),
                    "dim", Json.q(c.dim),
                    "count", String.valueOf(c.items.getOrDefault(itemId, 0)),
                    "distance", Json.num(Math.round(d * 10) / 10.0)));
        }
        return Json.obj("ok", "true",
                "item", Json.q(itemId),
                "matches", String.valueOf(hits.size()),
                "indexedChests", String.valueOf(memory.chestCount()),
                "chests", Json.arr(list));
    }

    /** 记忆状态 */
    public String memoryStatus() {
        List<String> marks = new ArrayList<>();
        for (WorkMemory.Marker m : memory.markers(null)) {
            marks.add(Json.obj("kind", Json.q(m.kind), "dim", Json.q(m.dim),
                    "x", String.valueOf(m.x), "y", String.valueOf(m.y), "z", String.valueOf(m.z),
                    "note", Json.q(m.note)));
        }
        List<String> notes = new ArrayList<>();
        for (Map.Entry<String, String> e : memory.allNotes().entrySet()) {
            notes.add(Json.obj("k", Json.q(e.getKey()), "v", Json.q(e.getValue())));
        }
        return Json.obj("ok", "true",
                "file", Json.q(memory.file() == null ? "" : memory.file().getAbsolutePath()),
                "chests", String.valueOf(memory.chestCount()),
                "markers", String.valueOf(memory.markerCount()),
                "markerList", Json.arr(marks),
                "notes", Json.arr(notes));
    }

    /** 打个标记（记地图用） */
    public String markPlace(String kind, int x, int y, int z, String dim, String note) {
        String d = dim;
        if (d == null || d.isEmpty()) {
            ServerPlayer ref = null;
            MinecraftServer srv = server;
            if (srv != null) {
                for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                    if (!isFake(p)) { ref = p; break; }
                }
            }
            d = ref != null ? ref.level().dimension().identifier().toString() : "minecraft:overworld";
        }
        memory.mark(kind == null ? "misc" : kind, d, x, y, z, note);
        memory.save();
        return Json.obj("ok", "true", "kind", Json.q(kind == null ? "misc" : kind),
                "x", String.valueOf(x), "y", String.valueOf(y), "z", String.valueOf(z));
    }

    /** 存一条笔记 */
    public String putNote(String key, String value) {
        if (key == null || key.isEmpty()) return Json.obj("ok", "false", "error", Json.q("缺少 key"));
        memory.note(key, value == null ? "" : value);
        memory.save();
        return Json.obj("ok", "true", "key", Json.q(key));
    }

    /* ============================== 投影（按图施工的数据源）============================== */

    /** 投影目录 */
    public File schematicsDir() {
        MinecraftServer srv = server;
        File gameDir = srv != null ? srv.getServerDirectory().toFile() : new File(".");
        return new File(gameDir, "schematics");
    }

    /**
     * 把用户给的投影文件名解析成**限定在 schematics 目录内**的 File。
     *
     * ── 【2026-10-17 修：路径穿越】──────────────────────────────────────
     * 原来三处（`readSchematic` / `schemBuild` / `schemCheck`）都是
     * `new File(schematicsDir(), name)` 直接拼。而 `new File(parent, child)`
     * 在 child 是**绝对路径**时会**忽略 parent** —— 于是
     * `/schematic?name=C:\Windows\win.ini`、`name=..\..\..\options.txt`
     * 都能穿出 schematics 目录，读取并解析任意文件（配合无鉴权还可读响应）。
     * （以上两行是**路径穿越的攻击样例**，只用于说明被拦截的形态，不是任何人的本机路径。）
     *
     * 现在用 canonical path 比对；越界返回 null，调用方按"找不到投影"处理。
     *
     * @return 合法文件；越界 / 非法路径 / IO 异常一律返回 null
     */
    private File resolveSchematic(String name) {
        if (name == null || name.isEmpty()) return null;
        try {
            File dir = schematicsDir();
            File f = new File(dir, name);
            String base = dir.getCanonicalPath();
            String target = f.getCanonicalPath();
            /* 必须严格在 base 之下；加分隔符，避免 "/schematics-evil" 这类前缀误判 */
            if (!target.equals(base) && !target.startsWith(base + File.separator)) {
                return null;
            }
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    /** 对外暴露“限定在 schematics 目录内”的解析结果；越界/非法返回 null。 */
    public File projectionFile(String name) {
        return resolveSchematic(name);
    }

    /** 列出投影文件 */
    public String listSchematics() {
        File dir = schematicsDir();
        List<String> out = new ArrayList<>();
        File[] fs = dir.listFiles((d, n) -> {
            String l = n.toLowerCase();
            return l.endsWith(".litematic") || l.endsWith(".schem") || l.endsWith(".schematic");
        });
        if (fs != null) {
            java.util.Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File f : fs) {
                out.add(Json.obj("name", Json.q(f.getName()), "kb", Json.num(Math.round(f.length() / 102.4) / 10.0)));
            }
        }
        return Json.obj("ok", "true", "dir", Json.q(dir.getAbsolutePath()),
                "count", String.valueOf(out.size()), "files", Json.arr(out));
    }

    /**
     * 读一份投影，返回方块统计（不返回全部坐标，避免响应过大）。
     */
    public String readSchematic(String name, int topN) {
        File f = resolveSchematic(name);
        if (f == null || !f.exists()) {
            return Json.obj("ok", "false", "error", Json.q("找不到投影 " + name
                    + "（必须位于 schematics 目录内；不允许绝对路径或 .. 越界）"));
        }
        try {
            LitematicReader.Schematic s = LitematicReader.read(f);
            Map<String, Integer> counts = s.blockCounts();

            List<Map.Entry<String, Integer>> es = new ArrayList<>(counts.entrySet());
            es.sort((a, b) -> b.getValue() - a.getValue());

            int limit = topN <= 0 ? 40 : topN;
            List<String> list = new ArrayList<>();
            for (int i = 0; i < es.size() && i < limit; i++) {
                list.add(Json.obj("block", Json.q(es.get(i).getKey()), "count", String.valueOf(es.get(i).getValue())));
            }

            List<String> regions = new ArrayList<>();
            for (LitematicReader.Region r : s.regions) {
                regions.add(Json.obj(
                        "name", Json.q(r.name),
                        "size", Json.obj("x", String.valueOf(r.sizeX), "y", String.valueOf(r.sizeY), "z", String.valueOf(r.sizeZ)),
                        "pos", Json.obj("x", String.valueOf(r.posX), "y", String.valueOf(r.posY), "z", String.valueOf(r.posZ)),
                        "palette", String.valueOf(r.palette.length),
                        "bits", String.valueOf(r.bitsPerBlock),
                        "volume", String.valueOf(r.volume())));
            }

            return Json.obj("ok", "true",
                    "file", Json.q(s.fileName),
                    "name", Json.q(s.litematicName),
                    "author", Json.q(s.author),
                    "totalBlocks", String.valueOf(s.totalBlocks()),
                    "kinds", String.valueOf(counts.size()),
                    "regions", Json.arr(regions),
                    "topBlocks", Json.arr(list));
        } catch (Throwable t) {
            return Json.obj("ok", "false", "error", Json.q("解析失败: " + t));
        }
    }

    /* ============================== 按图施工 ============================== */

    /**
     * 按投影施工：把 .litematic 里的方块逐块放到世界里。
     *
     * 关键设计：
     *   - 只放【目标位置当前是空气或不同方块】的地方，已经对的不动
     *   - 材料从假人背包扣；缺什么如实报出来，不凭空生成
     *   - 支持 max 限制单次数量，便于分批施工
     *   - 支持进度记录（记在记忆的笔记里），可分次盖完大工程
     *
     * @param name      假人
     * @param schemName 投影文件名
     * @param regionIdx 区域下标（-1 = 全部区域）
     * @param ox oy oz  世界放置原点（投影坐标 + 这个偏移）
     * @param max       本次最多放多少块
     * @param dryRun    true = 只统计不放置
     */
    public String schemBuild(String name, String schemName, int regionIdx,
                             int ox, int oy, int oz, int max, boolean dryRun) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(name);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + name));

        File f = resolveSchematic(schemName);
        if (f == null || !f.exists()) {
            return Json.obj("ok", "false", "error", Json.q("找不到投影 " + schemName
                    + "（必须位于 schematics 目录内；不允许绝对路径或 .. 越界）"));
        }

        final int[] stat = new int[4];   /* [0]=已放置 [1]=已存在(跳过) [2]=缺材料 [3]=总数 */
        final Map<String, Integer> missing = new LinkedHashMap<>();
        final Map<String, Integer> placedByType = new LinkedHashMap<>();
        final String[] errBox = new String[1];
        final long t0 = System.currentTimeMillis();

        String e = call(() -> {
            LitematicReader.Schematic sch;
            try {
                sch = LitematicReader.read(f);
            } catch (Throwable t) {
                errBox[0] = "解析投影失败: " + t;
                return;
            }
            if (sch.regions.isEmpty()) { errBox[0] = "投影里没有有效区域"; return; }

            ServerLevel lvl = (ServerLevel) fp.level();
            var inv = fp.getInventory();
            var itemReg = net.minecraft.core.registries.BuiltInRegistries.ITEM;
            var blockReg = srv.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);

            /* 预统计背包里每种物品的数量，便于快速判断缺料 */
            Map<String, Integer> have = new LinkedHashMap<>();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                var st = inv.getItem(i);
                if (st.isEmpty()) continue;
                have.merge(String.valueOf(itemReg.getKey(st.getItem())), st.getCount(), Integer::sum);
            }

            List<LitematicReader.Region> regions = new ArrayList<>();
            if (regionIdx < 0) {
                regions.addAll(sch.regions);
            } else if (regionIdx < sch.regions.size()) {
                regions.add(sch.regions.get(regionIdx));
            } else {
                errBox[0] = "区域下标超范围（共 " + sch.regions.size() + " 个）";
                return;
            }

            outer:
            for (LitematicReader.Region r : regions) {
                /*
                 * 【2026-10-17 修：`max` 必须在物化阶段就生效】
                 * 原来这里传的是 `Integer.MAX_VALUE`，于是 `/schembuild` 的
                 * `max`（钳 ≤200000）**只在统计阶段生效**，而 flatten 会先把
                 * **整个区域**摊平成 `List<int[]>` —— 一个 20M 格全实心的投影
                 * ≈ 20M × 36 B ≈ **687 MiB**，在主线程上、在 180 秒超时之前就 OOM。
                 * 现在直接把 `max` 交给 flatten，内存有界。
                 */
                List<int[]> cells = LitematicReader.flatten(r, null, max);
                for (int[] c : cells) {
                    if (stat[0] >= max) break outer;
                    stat[3]++;
                    int wx = c[0] + ox, wy = c[1] + oy, wz = c[2] + oz;
                    String blockName = LitematicReader.blockName(r, c[3]);
                    if (LitematicReader.isAirBlock(blockName)) continue;

                    var blk = blockOf(blockName);
                    if (blk == null) continue;

                    BlockPos p = new BlockPos(wx, wy, wz);
                    var cur = lvl.getBlockState(p);
                    /* 已经是同一种方块 -> 跳过（能断点续盖） */
                    if (!cur.isAir() && String.valueOf(blockReg.getKey(cur.getBlock())).equals(blockName)) {
                        stat[1]++;
                        continue;
                    }
                    /* 目标位置有别的方块：不覆盖（避免拆掉已有建筑），记为跳过 */
                    if (!cur.isAir()) {
                        stat[1]++;
                        continue;
                    }

                    /* 需要材料 */
                    var item = blk.asItem();
                    if (item == null || item == net.minecraft.world.item.Items.AIR) {
                        stat[2]++;
                        missing.merge(blockName + "(无对应物品)", 1, Integer::sum);
                        continue;
                    }
                    String itemId = String.valueOf(itemReg.getKey(item));
                    int avail = have.getOrDefault(itemId, 0);
                    if (avail <= 0) {
                        stat[2]++;
                        missing.merge(itemId, 1, Integer::sum);
                        continue;
                    }

                    if (dryRun) {
                        /* 试算模式：只扣虚拟库存 */
                        have.put(itemId, avail - 1);
                        stat[0]++;
                        placedByType.merge(itemId, 1, Integer::sum);
                        continue;
                    }

                    /* 真放：扣背包 + 设置方块 */
                    try {
                        removeItem(inv, item, 1);
                        have.put(itemId, avail - 1);
                        /*
                         * 【2026-10-16 修】原来丢弃 setBlock 的返回值，一律算"已放置"。
                         * 失败时（y 越界等）世界没变、材料已扣、计数还加了 ——
                         * 材枓被凭空销毁且调用方看到的是成功。
                         * 现在：失败就把材料还回去，并计入失败数。
                         */
                        if (!lvl.setBlock(p, blk.defaultBlockState(), 3)) {
                            giveItem(inv, item, 1);
                            have.put(itemId, avail);
                            stat[2]++;
                            continue;
                        }
                        stat[0]++;
                        placedByType.merge(itemId, 1, Integer::sum);
                    } catch (Throwable t) {
                        stat[2]++;
                    }
                }
            }
        }, 180000);

        if (e != null) return e;
        if (errBox[0] != null) return Json.obj("ok", "false", "error", Json.q(errBox[0]));

        List<String> missList = new ArrayList<>();
        missing.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(30)
                .forEach(en -> missList.add(Json.obj("item", Json.q(en.getKey()), "need", String.valueOf(en.getValue()))));

        return Json.obj("ok", "true",
                "dryRun", dryRun ? "true" : "false",
                "placed", String.valueOf(stat[0]),
                "alreadyOk", String.valueOf(stat[1]),
                "shortOfMaterial", String.valueOf(stat[2]),
                "candidates", String.valueOf(stat[3]),
                "missing", Json.arr(missList),
                "ms", String.valueOf(System.currentTimeMillis() - t0));
    }

    /** 从背包扣掉指定物品 n 个 */
    private static void removeItem(net.minecraft.world.entity.player.Inventory inv,
                                   net.minecraft.world.item.Item item, int n) {
        int left = n;
        for (int i = 0; i < inv.getContainerSize() && left > 0; i++) {
            var st = inv.getItem(i);
            if (st.isEmpty() || st.getItem() != item) continue;
            int take = Math.min(st.getCount(), left);
            st.shrink(take);
            left -= take;
        }
    }

    /**
     * 往背包还回指定物品 n 个（`removeItem` 的逆操作）。
     *
     * 用途：`/schembuild` 先扣材料再放方块，若 `setBlock` 失败必须把材料还回去，
     * 否则就是"材料被凭空销毁、接口还报失败了一块"。
     */
    private static void giveItem(net.minecraft.world.entity.player.Inventory inv,
                                 net.minecraft.world.item.Item item, int n) {
        if (n <= 0) return;
        inv.add(new net.minecraft.world.item.ItemStack(item, n));
    }

    /**
     * 材料对账：投影需要什么 vs 假人背包里有多少。
     * 分批施工前先跑这个，就知道还缺多少。
     */
    public String schemCheck(String name, String schemName, int regionIdx) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));

        File f = resolveSchematic(schemName);
        if (f == null || !f.exists()) {
            return Json.obj("ok", "false", "error", Json.q("找不到投影 " + schemName
                    + "（必须位于 schematics 目录内；不允许绝对路径或 .. 越界）"));
        }

        try {
            LitematicReader.Schematic sch = LitematicReader.read(f);
            Map<String, Integer> need = new LinkedHashMap<>();

            List<LitematicReader.Region> regions = new ArrayList<>();
            if (regionIdx < 0) regions.addAll(sch.regions);
            else if (regionIdx < sch.regions.size()) regions.add(sch.regions.get(regionIdx));

            for (LitematicReader.Region r : regions) {
                for (int i = 0; i < r.volume(); i++) {
                    int pi = LitematicReader.paletteIndex(r, i);
                    String b = LitematicReader.blockName(r, pi);
                    if (LitematicReader.isAirBlock(b)) continue;
                    need.merge(b, 1, Integer::sum);
                }
            }

            /* 背包库存 */
            Map<String, Integer> have = new LinkedHashMap<>();
            if (name != null && !name.isEmpty()) {
                EntityPlayerMPFake fp = findFake(name);
                if (fp != null) {
                    var itemReg = net.minecraft.core.registries.BuiltInRegistries.ITEM;
                    var inv = fp.getInventory();
                    for (int i = 0; i < inv.getContainerSize(); i++) {
                        var st = inv.getItem(i);
                        if (st.isEmpty()) continue;
                        have.merge(String.valueOf(itemReg.getKey(st.getItem())), st.getCount(), Integer::sum);
                    }
                }
            }

            List<String> rows = new ArrayList<>();
            List<String> shortList = new ArrayList<>();
            for (Map.Entry<String, Integer> en : need.entrySet()) {
                String blockId = en.getKey();
                int n = en.getValue();
                var blk = blockOf(blockId);
                String itemId = blockId;
                if (blk != null && blk.asItem() != null) {
                    itemId = String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(blk.asItem()));
                }
                int h = have.getOrDefault(itemId, 0);
                int miss = Math.max(0, n - h);
                rows.add(Json.obj("block", Json.q(blockId), "item", Json.q(itemId),
                        "need", String.valueOf(n), "have", String.valueOf(h), "missing", String.valueOf(miss)));
                if (miss > 0) shortList.add(Json.obj("item", Json.q(itemId), "missing", String.valueOf(miss)));
            }

            return Json.obj("ok", "true",
                    "file", Json.q(sch.fileName),
                    "totalBlocks", String.valueOf(sch.totalBlocks()),
                    "kinds", String.valueOf(need.size()),
                    "detail", Json.arr(rows),
                    "shortageCount", String.valueOf(shortList.size()),
                    "shortage", Json.arr(shortList));
        } catch (Throwable t) {
            return Json.obj("ok", "false", "error", Json.q("解析失败: " + t));
        }
    }

    /* ============================== 合成（生存模式的核心）============================== */

    /**
     * 让假人自己合成物品。
     *
     * 为什么必须自己实现：生存存档里没有 /give，一切都要靠假人自己的背包。
     * 没有合成能力，"自主发展到钻石"就是空话。
     *
     * 做法：拿背包里的物品去试配方（3×3 与 2×2 两种工作台尺寸都试），
     * 用服务端的 RecipeManager 判定，命中就消耗材料、把产物塞进背包。
     *
     * @param itemId 目标物品，如 "oak_planks"、"stick"、"wooden_pickaxe"
     * @param times  合成几次
     */
    public String craft(String fakeName, String itemId, int times) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        var target = itemOf(itemId);
        if (target == null) return Json.obj("ok", "false", "error", Json.q("未知物品 " + itemId));

        final int[] made = new int[1];
        final String[] fail = new String[1];
        final long t0 = System.currentTimeMillis();

        String e = call(() -> {
            var lvl = (ServerLevel) fp.level();
            var rm = lvl.recipeAccess();
            var inv = fp.getInventory();

            /*
             * 【2026-10-17 重写】旧写法是 buildGrid 把背包物品按槽位顺序倒进网格、
             * 再问 getRecipeFor —— 只有"整格填满同一种材料"的配方能匹配，
             * 箱子（环形）、楼梯、门这些有形状的永远失败。
             * 现在改成"按配方摆格子"：见 craftOnce。
             */
            for (int round = 0; round < Math.max(1, times); round++) {
                var result = craftOnce(fp, lvl, srv, target, fail);
                if (result.isEmpty()) {
                    if (fail[0] == null) fail[0] = "第 " + (round + 1) + " 次合成失败：材料不足或没有匹配配方";
                    break;
                }
                var give = result;
                if (!inv.add(give)) {
                    /* 背包满了：把产物丢到脚下，不凭空消失 */
                    fp.drop(give, false, false);
                }
                made[0]++;
            }
        }, 30000);

        if (e != null) return e;
        if (made[0] == 0) {
            return Json.obj("ok", "false", "error", Json.q(fail[0] != null ? fail[0] : "合成失败"));
        }
        return Json.obj("ok", "true",
                "item", Json.q(itemId),
                "made", String.valueOf(made[0]),
                "ms", String.valueOf(System.currentTimeMillis() - t0));
    }

    /**
     * 把背包里的东西填进 size×size 的合成格。
     * 顺序填：配方判定只看内容与形状，这个填法对"全同种材料"的配方必然成立。
     */
    private static List<net.minecraft.world.item.ItemStack> buildGrid(
            net.minecraft.world.entity.player.Inventory inv, int size) {
        List<net.minecraft.world.item.ItemStack> grid = new ArrayList<>();
        int need = size * size;
        int idx = 0;
        for (int i = 0; i < inv.getContainerSize() && grid.size() < need; i++) {
            var st = inv.getItem(i);
            if (st.isEmpty()) continue;
            int take = Math.min(st.getCount(), need - grid.size());
            for (int k = 0; k < take; k++) {
                grid.add(st.copyWithCount(1));
            }
        }
        while (grid.size() < need) grid.add(net.minecraft.world.item.ItemStack.EMPTY);
        return grid;
    }

    /**
     * 精确扣料：按 used 里记录的"物品 -> 件数"从背包扣。
     */
    private static void consumeItems(net.minecraft.world.entity.player.Inventory inv,
                                     Map<net.minecraft.world.item.Item, Integer> used) {
        for (var entry : used.entrySet()) {
            int remain = entry.getValue();
            for (int i = 0; i < inv.getContainerSize() && remain > 0; i++) {
                var st = inv.getItem(i);
                if (st.isEmpty() || st.getItem() != entry.getKey()) continue;
                int take = Math.min(st.getCount(), remain);
                st.shrink(take);
                remain -= take;
            }
        }
    }

    /** 找出"产出 target 的合成配方"的配料表；找不到返回 null */
    private static List<net.minecraft.world.item.crafting.Ingredient> ingredientsFor(
            net.minecraft.world.item.Item target, MinecraftServer srv,
            net.minecraft.world.level.Level lvl) {
        for (var holder : srv.getRecipeManager().getRecipes()) {
            if (!(holder.value() instanceof net.minecraft.world.item.crafting.CraftingRecipe cr)) continue;
            try {
                var out = probeResult(cr, lvl);
                if (out.isEmpty() || out.getItem() != target) continue;
                var pi = cr.placementInfo();
                if (pi == null || pi.isImpossibleToPlace()) continue;
                return pi.ingredients();
            } catch (Throwable t) {
                /* 跳过坏配方 */
            }
        }
        return null;
    }

    /**
     * 按配方表把 target **合成一次**（幂等：成功才扣料）。
     *
     * 【2026-10-17 新增：这是 /craft 与 /craftAuto 真正修好的关键】
     * 旧实现是 `buildGrid` 把背包物品**按槽位顺序倒进网格**，再问
     * `getRecipeFor` —— 于是只有"整格填满同一种材料"的配方能匹配上，
     * 箱子（环形）、楼梯（有形状）、门这类**永远做不出来**。
     * 而 `/craftauto` 又不停重试，结果把材料烧在能做的那个配方上。
     *
     * 现在改成"**先按配方摆格子，再合成**"：
     *   找到产出 target 的配方 -> 为每个 Ingredient 从背包挑一种 -> 按
     *   placementInfo 摆进网格 -> matches -> assemble -> 精确扣料。
     */
    private static net.minecraft.world.item.ItemStack craftOnce(
            EntityPlayerMPFake fp, ServerLevel lvl, MinecraftServer srv,
            net.minecraft.world.item.Item target, String[] why) {
        var inv = fp.getInventory();
        var pool = inventoryPool(inv);
        for (var holder : srv.getRecipeManager().getRecipes()) {
            if (!(holder.value() instanceof net.minecraft.world.item.crafting.CraftingRecipe cr)) continue;
            try {
                var out = probeResult(cr, lvl);
                if (out.isEmpty() || out.getItem() != target) continue;

                var pi = cr.placementInfo();
                if (pi == null || pi.isImpossibleToPlace()) continue;
                var ings = pi.ingredients();
                if (ings == null || ings.isEmpty()) continue;

                List<net.minecraft.world.item.Item> chosen = new ArrayList<>();
                Map<net.minecraft.world.item.Item, Integer> need = new java.util.HashMap<>();
                boolean ok = true;
                for (var ing : ings) {
                    if (ing == null || ing.isEmpty()) { chosen.add(null); continue; }
                    var pick = pickIngredient(ing, pool);
                    if (pick == null) { ok = false; break; }
                    chosen.add(pick);
                    need.merge(pick, 1, Integer::sum);
                }
                if (!ok) continue;
                for (var en : need.entrySet()) {
                    if (pool.getOrDefault(en.getKey(), 0) < en.getValue()) { ok = false; break; }
                }
                if (!ok) continue;

                var input = buildMatchingInput(pi, chosen, lvl, cr);
                if (input == null) continue;
                var result = cr.assemble(input);
                if (result == null || result.isEmpty()) continue;

                consumeItems(inv, need);
                return result.copy();
            } catch (Throwable t) {
                /* 跳过坏配方 */
            }
        }
        if (why != null) why[0] = "材料不足或没有匹配配方";
        return net.minecraft.world.item.ItemStack.EMPTY;
    }

    /**
     * 从背包扣除合成用掉的材料。
     * grid 里前 N 个（N = 配方实际消耗的格子数）视为已消耗。
     * 简化处理：按 grid 中非空物品逐类扣减，数量等于该物品在 grid 中出现次数。
     */
    private static void consumeGrid(net.minecraft.world.entity.player.Inventory inv,
                                    List<net.minecraft.world.item.ItemStack> grid, int size) {
        Map<net.minecraft.world.item.Item, Integer> used = new LinkedHashMap<>();
        for (var s : grid) {
            if (s.isEmpty()) continue;
            used.merge(s.getItem(), 1, Integer::sum);
        }
        for (var entry : used.entrySet()) {
            int remain = entry.getValue();
            for (int i = 0; i < inv.getContainerSize() && remain > 0; i++) {
                var st = inv.getItem(i);
                if (st.isEmpty() || st.getItem() != entry.getKey()) continue;
                int take = Math.min(st.getCount(), remain);
                st.shrink(take);
                remain -= take;
            }
        }
    }

    /**
     * 列出假人现在能合成什么（按背包材料实际可做的）。
     * 用于 AI 规划下一步，不必猜。
     */
    public String craftable(String fakeName) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        final List<String> out = new ArrayList<>();
        String e = call(() -> {
            var lvl = (ServerLevel) fp.level();
            var inv = fp.getInventory();
            Set<String> seen = new java.util.HashSet<>();

            /*
             * 【2026-10-17 重写：旧实现只试"整格填满"的两种网格】
             * 旧代码把背包材料按槽位顺序填满 3×3、再填满 2×2，各试一次配方，
             * 所以只认"9 格或 4 格全是同一种材料"的配方 —— 背包 64 个木板时
             * 只报得出 1 种（工作台），而原版此时其实能做木棍/台阶/楼梯/门/栅栏/箱子。
             *
             * 现在改为遍历配方表里所有 CraftingRecipe：
             *   ① 用"材料多重集是否够"判断能不能做（凑齐材料就一定能摆出对应形状）
             *   ② 再用 placementInfo 把材料摆进网格，真跑一次 matches + assemble 二次确认
             * 单个配方抛异常不影响整体枚举。
             */
            var pool = inventoryPool(inv);
            for (var holder : srv.getRecipeManager().getRecipes()) {
                if (!(holder.value() instanceof net.minecraft.world.item.crafting.CraftingRecipe cr)) continue;
                try {
                    var pi = cr.placementInfo();
                    if (pi == null || pi.isImpossibleToPlace()) continue;
                    var ings = pi.ingredients();
                    if (ings == null || ings.isEmpty()) continue;

                    /* ① 贪心为每个 Ingredient 挑一种池子里有的物品，再核对总需求量 */
                    List<net.minecraft.world.item.Item> chosen = new ArrayList<>();
                    Map<net.minecraft.world.item.Item, Integer> need = new java.util.HashMap<>();
                    boolean ok = true;
                    for (var ing : ings) {
                        if (ing == null || ing.isEmpty()) { chosen.add(null); continue; }
                        var pick = pickIngredient(ing, pool);
                        if (pick == null) { ok = false; break; }
                        chosen.add(pick);
                        need.merge(pick, 1, Integer::sum);
                    }
                    if (!ok) continue;
                    for (var en : need.entrySet()) {
                        if (pool.getOrDefault(en.getKey(), 0) < en.getValue()) { ok = false; break; }
                    }
                    if (!ok) continue;

                    /* ② 真跑一次 */
                    var input = buildMatchingInput(pi, chosen, lvl, cr);
                    if (input == null) continue;
                    var result = cr.assemble(input);
                    if (result == null || result.isEmpty()) continue;
                    String id = String.valueOf(
                            net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(result.getItem()));
                    if (seen.add(id)) {
                        out.add(Json.obj("item", Json.q(id), "count", String.valueOf(result.getCount())));
                    }
                } catch (Throwable t) {
                    /* 单个配方异常不影响整体枚举 */
                }
            }
        }, 20000);

        if (e != null) return e;
        return Json.obj("ok", "true", "count", String.valueOf(out.size()), "craftable", Json.arr(out));
    }

    /* ============================== 熔炼 ============================== */

    /**
     * 让假人自己烧东西（生存档里铁镐的前提）。
     *
     * 做法：在假人脚下放熔炉 → 塞原料和燃料 → 等游戏自己烧 → 取出产物。
     * 不模拟 UI，直接操作熔炉方块实体的三个槽（输入/燃料/产物）。
     *
     * @param inputItem  要烧的物品（如 raw_iron）
     * @param fuelItem   燃料（如 coal；不传则用背包里任何可作燃料的）
     * @param count      烧几个
     */
    public String smelt(String fakeName, String inputItem, String fuelItem, int count) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        var inItem = itemOf(inputItem);
        if (inItem == null) return Json.obj("ok", "false", "error", Json.q("未知物品 " + inputItem));

        final int[] got = new int[1];
        /* 投料模式实际放进去的数量；>0 表示"投料成功"（与错误区分开） */
        final int[] loadedCount = new int[1];
        final String[] errBox = new String[1];
        final long t0 = System.currentTimeMillis();

        String e = call(() -> {
            ServerLevel lvl = (ServerLevel) fp.level();
            var inv = fp.getInventory();

            /* 脚下位置 */
            BlockPos base = fp.blockPosition();
            BlockPos fpos = base.below();

            /*
             * 脚下已经是熔炉 -> 【收取模式】：只把产物槽收进背包。
             * 这是替代原来"主线程 sleep 等 5 分钟"的做法（见下方注释）。
             */
            if (lvl.getBlockEntity(fpos) instanceof
                    net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity f0) {
                var out0 = f0.getItem(2);
                if (out0.isEmpty()) {
                    errBox[0] = "脚下熔炉暂无产物（熔炼需要时间，请稍后再调一次）";
                    return;
                }
                var give0 = out0.copy();
                inv.add(give0);                  /* add 会消耗入参，剩下的就是没放进去的 */
                int left = give0.getCount();
                f0.setItem(2, left > 0 ? out0.copyWithCount(left)
                                       : net.minecraft.world.item.ItemStack.EMPTY);
                f0.setChanged();
                got[0] = out0.getCount() - left;
                return;
            }

            /*
             * 【2026-10-17 修：原料检查必须放在"收取"之后】
             * 原来一进来就查"背包里有没有原料"，导致**把最后一份原料熔掉之后就取不出产物**：
             * 熔炉里明明已经有成品，接口却报「背包里没有 raw_iron」直接退出。
             * 实测：熔炉里有 2 个铁锭时调用失败；补 1 个同种原料再调，才 output:1 成功。
             * 现在收取与原料无关，只有"投料模式"才需要原料。
             */
            int have = 0;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                var st = inv.getItem(i);
                if (!st.isEmpty() && st.getItem() == inItem) have += st.getCount();
            }
            if (have <= 0) { errBox[0] = "背包里没有 " + inputItem; return; }
            int want = Math.min(count <= 0 ? have : count, have);

            /* 不是熔炉：必须是空气才放，绝不覆盖已有方块 */
            if (!lvl.getBlockState(fpos).isAir()) {
                errBox[0] = "假人脚下的方块既不是熔炉也不是空气，不能放置熔炉";
                return;
            }
            lvl.setBlock(fpos, net.minecraft.world.level.block.Blocks.FURNACE.defaultBlockState(), 3);

            var be = lvl.getBlockEntity(fpos);
            if (!(be instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace)) {
                errBox[0] = "熔炉放置失败";
                return;
            }

            /* 燃料：优先指定的，否则从背包里挑煤/木炭/木板/原木 */
            var fuel = fuelItem != null ? itemOf(fuelItem) : null;
            if (fuel == null) {
                for (net.minecraft.world.item.Item cand : new net.minecraft.world.item.Item[] {
                        net.minecraft.world.item.Items.COAL, net.minecraft.world.item.Items.CHARCOAL,
                        net.minecraft.world.item.Items.OAK_PLANKS, net.minecraft.world.item.Items.OAK_LOG,
                        net.minecraft.world.item.Items.STICK }) {
                    for (int i = 0; i < inv.getContainerSize(); i++) {
                        var st = inv.getItem(i);
                        if (!st.isEmpty() && st.getItem() == cand && cand != inItem) { fuel = cand; break; }
                    }
                    if (fuel != null) break;
                }
            }
            if (fuel == null) { errBox[0] = "背包里找不到可用燃料（煤/木炭/木板/原木/木棍）"; return; }

            /* 塞原料 */
            int put = want;
            removeItem(inv, inItem, put);
            furnace.setItem(0, new net.minecraft.world.item.ItemStack(inItem, put));
            /* 塞燃料：一份煤能烧 8 个，多给几份保证够 */
            int fuelNeed = Math.max(1, (put + 7) / 8);
            int fuelAvail = 0;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                var st = inv.getItem(i);
                if (!st.isEmpty() && st.getItem() == fuel) fuelAvail += st.getCount();
            }
            if (fuelAvail < fuelNeed) fuelNeed = Math.max(1, fuelAvail);
            if (fuelNeed > 0) {
                removeItem(inv, fuel, fuelNeed);
                furnace.setItem(1, new net.minecraft.world.item.ItemStack(fuel, fuelNeed));
            }
            furnace.setChanged();

            /*
             * ── 【2026-10-16 修：不再在主线程 sleep 等熔炼】────────────────
             * 原来这里是一个 `while (now < deadline)` + `Thread.sleep(1000)` 的等待循环，
             * 上限 300 秒，且整体 call 超时 330 秒。
             *
             * 致命之处：这个 sleep 位于 call() -> srv.execute() 的闭包里，
             * 也就是**服务器主线程**。主线程被睡住 -> tick 循环不推进 ->
             * 熔炉的 serverTick 永远不执行 -> 产物槽永远是空的 -> got 永远为 0 ->
             * **循环必然跑满 300 秒**才退出。
             *
             * 后果：一次 /smelt 请求让整个服务器冻结 5 分钟（所有实体、所有玩家停摆），
             * 最后还返回 ok:true / output:0，调用方以为成功了。
             *
             * 现在：投完料立即返回。熔炼本身交给服务器的 tick 去做，
             * 调用方过一会儿再调一次本接口（那时走上面的"收取模式"）即可。
             */
            loadedCount[0] = put;
            errBox[0] = "已投料 " + put + " 个；熔炼需要时间，请稍后再次调用本接口取产物";
        }, 10000);

        if (e != null) return e;
        if (loadedCount[0] > 0) {
            /* 投料成功（不是错误）：熔炼由服务器 tick 推进，调用方稍后再来取 */
            return Json.obj("ok", "true",
                    "loaded", String.valueOf(loadedCount[0]),
                    "output", "0",
                    "note", Json.q(errBox[0] == null ? "" : errBox[0]),
                    "next", Json.q("稍后再次调用本接口即可收取产物"),
                    "ms", String.valueOf(System.currentTimeMillis() - t0));
        }
        if (errBox[0] != null && got[0] == 0) return Json.obj("ok", "false", "error", Json.q(errBox[0]));
        return Json.obj("ok", "true",
                "output", String.valueOf(got[0]),
                "note", Json.q(errBox[0] == null ? "" : errBox[0]),
                "ms", String.valueOf(System.currentTimeMillis() - t0));
    }

    /* ============================== 自动合成树 ============================== */

    /**
     * 递归合成：要做一个东西，中间需要的半成品自动先做出来。
     *
     * 例：做 wooden_pickaxe 需要 stick + planks；
     *     没有 stick 就先做 stick（需要 planks），没有 planks 就先做 planks（需要 log）。
     *
     * 实现方式：因为服务端配方只暴露 matches()/assemble()、不直接给原料清单，
     * 所以用"试做"来推进：每轮扫一遍当前能做的，把通向目标的中间品逐个做出来。
     * 这样不需要解析配方结构，且对模组配方也有效。
     *
     * @param target 目标物品
     * @param times  做几个
     * @param depth  最大递归步数（防止死循环）
     */
    public String craftAuto(String fakeName, String target, int times, int depth) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        var targetItem = itemOf(target);
        if (targetItem == null) return Json.obj("ok", "false", "error", Json.q("未知物品 " + target));

        /*
         * 【2026-10-17 新增：先规划，不通就拒绝，绝不烧材料】
         * 原来它不做任何规划、一边试一边造，做不出来也照跑：
         * 实测做 chest 时 trail 里 13 条全是 crafting_table，木板 60 → 8、工作台 1 → 14。
         * 现在先用 canCraftRec 递归判断"靠现有材料（含中间产物）到底能不能做出来"，
         * 判断不通过就直接返回，**一个材料都不动**。
         */
        final String[] pre = new String[1];
        String preErr = call(() -> {
            List<String> missing = new ArrayList<>();
            var pool = inventoryPool(fp.getInventory());
            if (!canCraftRec(targetItem, pool, Math.max(4, depth), new java.util.HashSet<>(), missing)) {
                String detail = missing.isEmpty() ? "" : "（缺：" + String.join(", ", missing) + "）";
                pre[0] = "无法规划出完整配方链，已拒绝执行、未消耗任何材料" + detail;
            }
        }, 20000);
        if (preErr != null) return preErr;
        if (pre[0] != null) return Json.obj("ok", "false", "error", Json.q(pre[0]));

        final int[] made = new int[1];
        final List<String> trail = new ArrayList<>();
        final String[] errBox = new String[1];
        final long t0 = System.currentTimeMillis();

        String e = call(() -> {
            ServerLevel lvl = (ServerLevel) fp.level();
            var rm = lvl.recipeAccess();
            var inv = fp.getInventory();
            var itemReg = net.minecraft.core.registries.BuiltInRegistries.ITEM;

            int maxSteps = Math.max(4, depth);
            for (int step = 0; step < maxSteps && made[0] < times; step++) {
                /* 已经够了？ */
                int haveTarget = 0;
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    var st = inv.getItem(i);
                    if (!st.isEmpty() && st.getItem() == targetItem) haveTarget += st.getCount();
                }
                if (haveTarget >= times) { made[0] = haveTarget; break; }

                /*
                 * 【2026-10-17 重写】旧逻辑是"把背包倒进网格 -> 问配方 -> 能做哪个做哪个"，
                 * 于是做不了目标时会退化成反复造同一个能造的东西（实测 13 个工作台、烧掉 52 木板）。
                 * 现在：
                 *   ① 先按配方直接做目标（craftOnce 会自己摆形状）
                 *   ② 做不出来时，只补"目标配方缺的那一种中间品"，而且只补一层
                 *   ③ 补不动就停，不再瞎造
                 */
                var res = craftOnce(fp, lvl, srv, targetItem, null);
                if (!res.isEmpty()) {
                    var give = res;
                    if (!inv.add(give)) fp.drop(give, false, false);
                    made[0]++;
                    trail.add("craft:" + itemReg.getKey(targetItem));
                    continue;
                }

                /* ② 找出目标配方里"背包一个都没有"的那一种配料，先把它做出来 */
                boolean progressed = false;
                var ings = ingredientsFor(targetItem, srv, lvl);
                if (ings != null) {
                    for (var ing : ings) {
                        if (ing == null || ing.isEmpty()) continue;
                        boolean anyHave = false;
                        for (var h : ing.items().toList()) {
                            if (countItem(inv, new net.minecraft.world.item.ItemStack(h.value())) > 0) {
                                anyHave = true;
                                break;
                            }
                        }
                        if (anyHave) continue;

                        for (var h : ing.items().toList()) {
                            var mid = craftOnce(fp, lvl, srv, h.value(), null);
                            if (!mid.isEmpty()) {
                                var give = mid;
                                if (!inv.add(give)) fp.drop(give, false, false);
                                trail.add("craft:" + itemReg.getKey(h.value()));
                                progressed = true;
                                break;
                            }
                        }
                        if (progressed) break;
                    }
                }

                if (!progressed) {
                    errBox[0] = "推不动了：材料不足或配方链路断了（已停止，未继续消耗材料）";
                    break;
                }
            }

            /* 最终再数一次 */
            int finalCnt = 0;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                var st = inv.getItem(i);
                if (!st.isEmpty() && st.getItem() == targetItem) finalCnt += st.getCount();
            }
            made[0] = finalCnt;
        }, 60000);

        if (e != null) return e;
        List<String> q = new ArrayList<>();
        for (String s : trail) q.add(Json.q(s));

        if (made[0] <= 0) {
            return Json.obj("ok", "false",
                    "error", Json.q(errBox[0] != null ? errBox[0] : "做不出来"),
                    "trail", Json.arr(q));
        }
        return Json.obj("ok", "true",
                "item", Json.q(target),
                "have", String.valueOf(made[0]),
                "trail", Json.arr(q),
                "note", Json.q(errBox[0] == null ? "" : errBox[0]),
                "ms", String.valueOf(System.currentTimeMillis() - t0));
    }

    /** 做一次指定物品，成功返回 1 */
    private static int doOneCraft(net.minecraft.world.entity.player.Inventory inv,
                                  net.minecraft.world.item.crafting.RecipeManager rm,
                                  ServerLevel lvl, net.minecraft.world.item.Item target) {
        for (int size : new int[] { 3, 2 }) {
            var grid = buildGrid(inv, size);
            var input = net.minecraft.world.item.crafting.CraftingInput.of(size, size, grid);
            var found = rm.getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING, input, lvl);
            if (found.isEmpty()) continue;
            var res = found.get().value().assemble(input);
            if (res.isEmpty() || res.getItem() != target) continue;
            consumeGrid(inv, grid, size);
            inv.add(res.copy());
            return 1;
        }
        return 0;
    }

    /* ============================== 聊天 ============================== */

    /** 聊天拦截回调（Mixin 调用，运行在服务器主线程） */
    public void onPlayerChat(String sender, String text) {
        if (text == null || text.isEmpty()) return;
        synchronized (inboxLock) {
            inbox.addLast(Json.obj(
                    "type", Json.q("chat"),
                    "from", Json.q(sender),
                    "text", Json.q(text),
                    "at", String.valueOf(System.currentTimeMillis())));
            while (inbox.size() > 200) inbox.removeFirst();
            inboxLock.notifyAll();
        }
        lastChatAt = System.currentTimeMillis();
        McAgentMod.LOG.info("[mc-agent] 收到聊天 <{}>: {}", sender, text);

        if (echoInGame) {
            broadcastToRealPlayers("§7[你 → AI]§r " + text);
        }
    }

    /** 发一条消息到聊天框（外部程序回复用） */
    public void sendChatToGame(String text, String as) {
        MinecraftServer srv = server;
        if (srv == null) return;
        String prefix = (as == null || as.isEmpty()) ? "§b[AI]§r " : "§b[" + as + "]§r ";
        /* 多行支持 */
        for (String line : text.split("\n", -1)) {
            if (line.isEmpty()) continue;
            broadcastToRealPlayers(prefix + line);
        }
    }

    /** 只发给真实玩家：假人没有网络连接，直接发包会崩服 */
    private void broadcastToRealPlayers(String text) {
        MinecraftServer srv = server;
        if (srv == null) return;
        Component comp = Component.literal(text);
        try {
            for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                if (isFake(p)) continue;
                p.sendSystemMessage(comp);
            }
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 发送聊天失败: " + t);
        }
        McAgentMod.LOG.info("[mc-agent] → 聊天: {}", text);
    }

    /** 输出到服务器控制台 */
    public void console(String text) {
        McAgentMod.LOG.info(text.replaceAll("§.", ""));
    }

    /** 取走收件箱（长轮询用） */
    public List<String> drainInbox(long waitMs) {
        long deadline = System.currentTimeMillis() + waitMs;
        synchronized (inboxLock) {
            while (inbox.isEmpty()) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) break;
                try {
                    inboxLock.wait(Math.min(remain, 500));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            List<String> out = new ArrayList<>(inbox);
            inbox.clear();
            return out;
        }
    }

    /* ============================== 假人 ============================== */

    public static boolean isFake(ServerPlayer p) {
        return p instanceof EntityPlayerMPFake;
    }

    public List<EntityPlayerMPFake> fakes() {
        List<EntityPlayerMPFake> out = new ArrayList<>();
        MinecraftServer srv = server;
        if (srv == null) return out;
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (p instanceof EntityPlayerMPFake fp) out.add(fp);
        }
        return out;
    }

    public EntityPlayerMPFake findFake(String name) {
        for (EntityPlayerMPFake f : fakes()) {
            if (f.getGameProfile().name().equalsIgnoreCase(name)) return f;
        }
        return null;
    }

    /**
     * 生成一个假人。
     *
     * ── 【2026-10-16 修复：参数名写错，默认让假人飞】──────────────────
     * 最后一个参数以前叫 `ai`，而且默认传 true。**它其实不是 AI，是 flying（飞行）。**
     *
     * 实测证据（同一位置半空生成，y=-20，地板在 y=-33）：
     *   flying=true   -> 3 秒后仍停在 y=-20，悬空不掉
     *   flying=false  -> 3 秒后落到 y=-32，正常站在地板
     * 且 flying=true 时 `move forward` 速度约 22 格/秒（飞行速度），
     * flying=false 时约 4.3 格/秒（正常走路）。
     *
     * 后果：默认生成出来的假人**飘在半空**，玩家原话「他在那儿御空飞行，
     * 直接飞走了」；一收到 move 就以飞行速度冲出几千格；
     * 而且它不在活板门旁边，`use` 当然打不开门。
     *
     * 所以：**默认 false —— 老实站在地上。** 需要飞才显式传 flying=true。
     *
     * @param flying 是否让假人处于飞行状态。默认 false。
     */
    public String spawnFake(String name, double x, double y, double z, float yaw, float pitch,
                            String dimension, String gameType, boolean flying) {
        MinecraftServer srv = server;
        if (srv == null) return "服务器未就绪";
        if (findFake(name) != null) return "假人 " + name + " 已存在";

        Identifier id = Identifier.tryParse(dimension == null ? "minecraft:overworld" : dimension);
        if (id == null) return "维度格式错误: " + dimension;
        ResourceKey<Level> dimKey = ResourceKey.create(Registries.DIMENSION, id);
        ServerLevel lvl = srv.getLevel(dimKey);
        if (lvl == null) return "找不到维度: " + dimension;

        GameType type = GameType.byName(gameType == null ? "survival" : gameType.toLowerCase(Locale.ROOT));
        if (type == null) type = GameType.SURVIVAL;

        final GameType mode = type;
        /*
         * ── 生成位置校验（2026-10-16 新增；2026-10-17 两处修正）───────────
         * 假人生成在实心方块里会卡住 / 窒息掉血。玩家原话
         * 「他根本就没有生存在活板门里面」就是这么来的：另一个 AI 没看环境
         * 就直接 spawn，假人落在墙里。这里把"生成在墙里"变成一条**明确的错误**，
         * 逼调用方先 /scan 看环境。
         *
         * 修正 ①（U8，线程）：校验原先在 call() **外面**，也就是跑在 HTTP 线程上。
         *   而坐标是外部给的、可以任意远（/spawn?x=100000&z=100000）——
         *   读那种位置的方块会走**同步的区块加载/生成**路径，那不是非主线程该做的事：
         *   既可能撞上并发问题，又会在主线程被别的长任务冻住时一直卡住、占住线程池名额。
         *   现在与真正的生成动作放进**同一个主线程任务**；判定很轻（一次包围盒测试），
         *   不会造成可感知的阻塞。
         *
         * 修正 ②（判据）：原来用 `blocksMotion()`，它表示的是"这个方块是否阻挡移动"，
         *   对半砖 / 土径 / 耕地 / 灵魂沙这类**顶面低于 1 格**的方块会误判成"被占据"，
         *   于是拒绝合法位置。现在改用 boxFree（包围盒相交），与 /tpto 同一套判据。
         */
        final String[] errBox = new String[1];
        String err = call(() -> {
            /*
             * 【2026-10-17 修：远坐标会"报成功但根本没建出人"】
             * 实测 `/spawn?name=_FAR1&x=100000&y=100&z=100000` → 返回
             * `{"ok":true,"spawned":"_FAR1",…}`，但随后 `/players` 是空的、
             * `/player?name=_FAR1` 报「没有名为 _FAR1 的假人」。
             * 即 createFake 返回了 true，假人却没能进入世界（区块未加载）。
             *
             * 这是最坏的一类失败：返回码说成功，调用方完全无从发现。
             * 现在加一条**确定性**前置检查：目标区块没加载就直接报错，
             * 并告诉调用方正确做法（就近生成再走过去）。
             */
            BlockPos feetPre = BlockPos.containing(x, y, z);
            if (!lvl.hasChunkAt(feetPre)) {
                errBox[0] = "目标区块未加载（坐标太远）：(" + feetPre.getX() + ", "
                        + feetPre.getY() + ", " + feetPre.getZ() + ")。"
                        + "请先在玩家附近生成假人，再用 /tp 或 /walk 过去";
                return;
            }
            if (!boxFree(lvl, x, y, z)) {
                BlockPos feet = BlockPos.containing(x, y, z);
                errBox[0] = "生成位置 (" + feet.getX() + ", " + feet.getY() + ", " + feet.getZ()
                        + ") 被方块占据（假人放不下），会卡住/窒息。"
                        + "先 /scan 看清环境，换一个空气位置再生成";
                return;
            }
            /*
             * 【2026-10-17 修：不能丢弃 createFake 的返回值】
             * Carpet 在"UUID 解析不出来"时会直接 `return false` 且**什么都不做**
             * （`javap -c carpet.patches.EntityPlayerMPFake` 偏移 81-82）。
             * 丢掉返回值就会出现"`/spawn` 报成功、但根本没有假人"。
             * 另外建人是**异步**的（`whenCompleteAsync`），所以返回 true 也不代表
             * 下一瞬就能 `/player` 到它 —— 调用方稍等一 tick 再操作。
             */
            if (!EntityPlayerMPFake.createFake(name, srv, new Vec3(x, y, z), yaw, pitch, dimKey, mode, flying)) {
                errBox[0] = "生成被 Carpet 拒绝（可能是 UUID 解析失败，"
                        + "或 Carpet 的 allowSpawningOfflinePlayers=false）";
            }
        }, 10000);
        if (err != null) return "生成失败: " + err;
        if (errBox[0] != null) return errBox[0];
        return null;
    }

    public String removeFake(String name) {
        EntityPlayerMPFake f = findFake(name);
        if (f == null) return "没有名为 " + name + " 的假人";
        String err = call(() -> {
            ServerLevel lvl = (ServerLevel) f.level();
            f.kill(lvl);
        }, 10000);
        return err == null ? null : "移除失败: " + err;
    }

    /* ============================== 配方与容器辅助 ============================== */

    /** 背包里的物品 -> 总数（材料多重集） */
    private static Map<net.minecraft.world.item.Item, Integer> inventoryPool(
            net.minecraft.world.entity.player.Inventory inv) {
        Map<net.minecraft.world.item.Item, Integer> pool = new java.util.HashMap<>();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var st = inv.getItem(i);
            if (st != null && !st.isEmpty()) pool.merge(st.getItem(), st.getCount(), Integer::sum);
        }
        return pool;
    }

    /** 从一个 Ingredient 里挑出"池子里最多的"那种物品，挑不到返回 null */
    private static net.minecraft.world.item.Item pickIngredient(
            net.minecraft.world.item.crafting.Ingredient ing,
            Map<net.minecraft.world.item.Item, Integer> pool) {
        net.minecraft.world.item.Item best = null;
        int bestN = 0;
        for (var h : ing.items().toList()) {
            int n = pool.getOrDefault(h.value(), 0);
            if (n > bestN) { bestN = n; best = h.value(); }
        }
        return best;
    }

    /**
     * 按 placementInfo 把 chosen 里的材料摆进网格，返回**第一个真正匹配**的 CraftingInput。
     *
     * 【2026-10-17 修②：不能按槽位数猜宽高】
     * 最初按"槽位数=2 → 2×1"猜，结果木棍（1 宽 2 高）永远 matches 失败，
     * 于是 canCraftRec 把"有木板就能做木棍"误判成"缺木棍"，/craftauto 白白拒绝。
     * 现在对每种槽位数都试**两个朝向**，取第一个匹配的。
     */
    private static net.minecraft.world.item.crafting.CraftingInput buildMatchingInput(
            net.minecraft.world.item.crafting.PlacementInfo pi,
            List<net.minecraft.world.item.Item> chosen,
            net.minecraft.world.level.Level lvl,
            net.minecraft.world.item.crafting.CraftingRecipe cr) {
        var map = pi.slotsToIngredientIndex();
        int n = map.size();
        int[][] dims;
        switch (n) {
            case 1: dims = new int[][] { { 1, 1 } }; break;
            case 2: dims = new int[][] { { 2, 1 }, { 1, 2 } }; break;
            case 3: dims = new int[][] { { 3, 1 }, { 1, 3 } }; break;
            case 4: dims = new int[][] { { 2, 2 } }; break;
            case 6: dims = new int[][] { { 3, 2 }, { 2, 3 } }; break;
            case 9: dims = new int[][] { { 3, 3 } }; break;
            default: return null;
        }
        for (int[] d : dims) {
            List<net.minecraft.world.item.ItemStack> grid = new ArrayList<>();
            for (int s = 0; s < n; s++) {
                int idx = map.getInt(s);
                if (idx >= 0 && idx < chosen.size() && chosen.get(idx) != null) {
                    grid.add(new net.minecraft.world.item.ItemStack(chosen.get(idx)));
                } else {
                    grid.add(net.minecraft.world.item.ItemStack.EMPTY);
                }
            }
            try {
                var input = net.minecraft.world.item.crafting.CraftingInput.of(d[0], d[1], grid);
                if (cr.matches(input, lvl)) return input;
            } catch (Throwable t) {
                /* 换下一个朝向 */
            }
        }
        return null;
    }

    /** 用配方自己的材料（各取 1 个）试组装一次，只为拿到"这个配方产出什么" */
    private static net.minecraft.world.item.ItemStack probeResult(
            net.minecraft.world.item.crafting.CraftingRecipe cr,
            net.minecraft.world.level.Level lvl) {
        var pi = cr.placementInfo();
        if (pi == null || pi.isImpossibleToPlace()) return net.minecraft.world.item.ItemStack.EMPTY;
        var ings = pi.ingredients();
        if (ings == null || ings.isEmpty()) return net.minecraft.world.item.ItemStack.EMPTY;
        List<net.minecraft.world.item.Item> chosen = new ArrayList<>();
        for (var ing : ings) {
            net.minecraft.world.item.Item pick = null;
            if (ing != null && !ing.isEmpty()) {
                var list = ing.items().toList();
                if (!list.isEmpty()) pick = list.get(0).value();
            }
            chosen.add(pick);
        }
        var input = buildMatchingInput(pi, chosen, lvl, cr);
        if (input == null) return net.minecraft.world.item.ItemStack.EMPTY;
        try {
            var r = cr.assemble(input);
            return r == null ? net.minecraft.world.item.ItemStack.EMPTY : r;
        } catch (Throwable t) {
            return net.minecraft.world.item.ItemStack.EMPTY;
        }
    }

    /**
     * 递归判断 target 能不能"靠现有材料（含中间产物）"做出来。
     *
     * 【2026-10-17 新增】给 /craftauto 做"先规划、再执行"的闸门：
     * 原来它不做任何规划，做不出来也照跑，于是反复造同一个能造的东西把材料烧光
     * （实测做箱子时烧掉 52 个木板、造出 13 个工作台）。
     */
    private static boolean canCraftRec(net.minecraft.world.item.Item target,
                                       Map<net.minecraft.world.item.Item, Integer> pool,
                                       int depth,
                                       Set<net.minecraft.world.item.Item> visiting,
                                       List<String> missing) {
        if (pool.getOrDefault(target, 0) > 0) return true;
        if (depth <= 0) return false;
        if (!visiting.add(target)) return false;
        try {
            MinecraftServer srv = AgentControl.INSTANCE.server;
            if (srv == null) return false;
            var lvl = srv.overworld();
            if (lvl == null) return false;
            for (var holder : srv.getRecipeManager().getRecipes()) {
                if (!(holder.value() instanceof net.minecraft.world.item.crafting.CraftingRecipe cr)) continue;
                try {
                    var out = probeResult(cr, lvl);
                    if (out.isEmpty() || out.getItem() != target) continue;

                    var pi = cr.placementInfo();
                    var ings = pi.ingredients();
                    boolean allOk = true;
                    Map<net.minecraft.world.item.Item, Integer> tmp = new java.util.HashMap<>(pool);
                    for (var ing : ings) {
                        if (ing == null || ing.isEmpty()) continue;
                        net.minecraft.world.item.Item pick = null;
                        for (var hh : ing.items().toList()) {
                            if (tmp.getOrDefault(hh.value(), 0) > 0) { pick = hh.value(); break; }
                        }
                        if (pick == null) {
                            for (var hh : ing.items().toList()) {
                                if (canCraftRec(hh.value(), tmp, depth - 1, visiting, missing)) {
                                    pick = hh.value();
                                    break;
                                }
                            }
                        }
                        if (pick == null) {
                            allOk = false;
                            var names = ing.items().toList();
                            if (!names.isEmpty()) missing.add(names.get(0).value().toString());
                            break;
                        }
                        tmp.merge(pick, -1, Integer::sum);
                    }
                    if (allOk) return true;
                } catch (Throwable t) {
                    /* 单个配方异常不影响整体规划 */
                }
            }
            return false;
        } finally {
            visiting.remove(target);
        }
    }

    /**
     * 安全地清掉一个容器：先把内容物拿出来，再移除方块。
     *
     * 【2026-10-17 新增】起因是一次真实事故：`/demolish` 固定跳过容器，
     * 于是清理测试容器只能 `setblock air` —— 而那会把容器内容物**直接销毁且不掉落**。
     * 用户放进测试箱子的东西就是这么没的，且无法恢复。
     *
     * @param how "drop"（默认，掉在方块位置）或 "give"（先塞进假人背包，塞不下的掉地上）
     */
    public String clearContainer(String fakeName, int x, int y, int z, String how) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        /*
         * 真人也是玩家。
         * 旧版只认假人，问自己的背包会得到「没有假人 Tester」——外面看就是功能坏了。
         * 现在先找假人，找不到就找在线真人，两者走同一套输出。
         */
        ServerPlayer fp0 = findFake(fakeName);
        if (fp0 == null && srv.getPlayerList() != null) {
            fp0 = srv.getPlayerList().getPlayerByName(fakeName);
        }
        if (fp0 == null) return Json.obj("ok", "false", "error", Json.q("没有这个玩家 " + fakeName));
        final ServerPlayer fp = fp0;

        final List<String> items = new ArrayList<>();
        final int[] moved = new int[1];
        final String[] errBox = new String[1];

        String e = call(() -> {
            ServerLevel lvl = (ServerLevel) fp.level();
            BlockPos p = new BlockPos(x, y, z);
            var be = lvl.getBlockEntity(p);
            if (!(be instanceof net.minecraft.world.Container c)) {
                errBox[0] = "目标不是容器（该坐标没有箱子/潜影盒/熔炉之类）";
                return;
            }
            /* 1) 先快照，让调用方知道里面到底有什么 */
            for (int i = 0; i < c.getContainerSize(); i++) {
                var st = c.getItem(i);
                if (st == null || st.isEmpty()) continue;
                items.add(Json.obj(
                        "item", Json.q(String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ITEM
                                .getKey(st.getItem()))),
                        "count", String.valueOf(st.getCount())));
                moved[0] += st.getCount();
            }

            boolean toBag = "give".equalsIgnoreCase(how);
            if (toBag) {
                var inv = fp.getInventory();
                for (int i = 0; i < c.getContainerSize(); i++) {
                    var st = c.getItem(i);
                    if (st == null || st.isEmpty()) continue;
                    var give = st.copy();
                    inv.add(give);                    /* add 会消耗入参，剩下的就是没放进去的 */
                    int left = give.getCount();
                    if (left > 0) {
                        net.minecraft.world.Containers.dropItemStack(lvl, x + 0.5, y + 0.5, z + 0.5,
                                st.copyWithCount(left));
                    }
                    c.setItem(i, net.minecraft.world.item.ItemStack.EMPTY);
                }
            } else {
                /* dropContents 会逐个掉出来并把槽位清空 */
                net.minecraft.world.Containers.dropContents(lvl, p, c);
            }
            c.setChanged();

            /* 2) 内容物已经安全移出，现在才移除方块 */
            lvl.setBlock(p, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
            /*
             * 【2026-12-02】方块没了，索引里那条记录也必须消失。
             * 否则 /find 会把调用方指到一个已经被拆掉的箱子，到现场什么都没有。
             */
            memory.forgetChest(lvl.dimension().identifier() + "@" + x + "," + y + "," + z);
        }, 20000);

        if (e != null) return e;
        if (errBox[0] != null) return Json.obj("ok", "false", "error", Json.q(errBox[0]));
        memory.save();
        return Json.obj("ok", "true",
                "x", String.valueOf(x), "y", String.valueOf(y), "z", String.valueOf(z),
                "how", Json.q(how == null ? "drop" : how),
                "moved", String.valueOf(moved[0]),
                "cleared", Json.arr(items));
    }

    /* ============================== 假人信息 ============================== */

    /* ======================================================================
     * 2026-10-17 新增：把 Mineflayer 那套“背包 / 附近实体 / 装备”语义搬进来。
     * 之前只能靠 /players 里那段粗糙 inventory 概览，问“我还有几把镐、耐久多少、
     * 旁边有没有掉落物”全靠猜，任务循环没法做。这里是补给品。
     * ====================================================================== */

    /**
     * 假人完整背包：槽位号、物品、数量、耐久、是否在快捷栏。
     *
     * 槽位约定与 MC 一致：0-8 = 快捷栏（对应 Carpet 的 hotbar 1-9），
     * 9-35 = 主背包，36-39 = 盔甲，40 = 副手。
     *
     * @param fakeName 假人名。
     * @return JSON，items 为数组。
     */
    public String inventoryJson(String fakeName) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        /*
         * 真人也是玩家。
         * 旧版只认假人，问自己的背包会得到「没有假人 Tester」——外面看就是功能坏了。
         * 现在先找假人，找不到就找在线真人，两者走同一套输出。
         */
        ServerPlayer fp0 = findFake(fakeName);
        if (fp0 == null && srv.getPlayerList() != null) {
            fp0 = srv.getPlayerList().getPlayerByName(fakeName);
        }
        if (fp0 == null) return Json.obj("ok", "false", "error", Json.q("没有这个玩家 " + fakeName));
        final ServerPlayer fp = fp0;

        final List<String> items = new ArrayList<>();
        String e = call(() -> {
            var inv = fp.getInventory();
            int size = inv.getContainerSize();
            for (int i = 0; i < size; i++) {
                var st = inv.getItem(i);
                if (st == null || st.isEmpty()) continue;
                String zone = i <= 8 ? "hotbar" : (i <= 35 ? "main" : (i <= 39 ? "armor" : "offhand"));
                items.add(Json.obj(
                        "slot", String.valueOf(i),
                        "zone", Json.q(zone),
                        "hotbarIndex", i <= 8 ? String.valueOf(i + 1) : "0",
                        "item", Json.q(String.valueOf(st.getItem())),
                        "count", String.valueOf(st.getCount()),
                        "damage", String.valueOf(st.getDamageValue()),
                        "maxDamage", String.valueOf(st.getMaxDamage()),
                        "name", Json.q(st.getHoverName().getString())));
            }
        }, 10000);
        if (e != null) return e;
        return Json.obj("ok", "true", "name", Json.q(fakeName),
                "isFake", findFake(fakeName) != null ? "true" : "false",
                "usedSlots", String.valueOf(items.size()), "items", Json.arr(items));
    }

    /**
     * 假人附近的实体：真人、假人、生物、掉落物。
     *
     * 对应 Mineflayer 的 bot.entities —— 没有这个就只能“盲走”：
     * 不知道掉落物在哪、不知道苦力怕贴脸了、不知道你在它左后方。
     *
     * @param fakeName 假人名。
     * @param radius   半径（格），默认 16。
     * @param kind     all | player | mob | item。
     * @return JSON，entities 按距离升序。
     */
    public String nearbyJson(String fakeName, double radius, String kind) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        final String k = kind == null ? "all" : kind.toLowerCase(Locale.ROOT);
        /* 【2026-11-28 修 P1-2】半径必须钳制：
         *   - 负数会让 inflate 得到反向包围盒，实体查询结果不可预期；
         *   - 过大（比如 2000）等于一次把整张图的实体全拉出来。
         * NEAR_RADIUS_MAX 原来只有定义、没有任何引用，这次真正用上。 */
        final double r = Math.max(1.0, Math.min((double) CombatEngine.Cfg.NEAR_RADIUS_MAX, radius));

        final List<String> out = new ArrayList<>();
        final List<Double> dist = new ArrayList<>();
        String e = call(() -> {
            var lvl = fp.level();
            var list = lvl.getEntities(fp, fp.getBoundingBox().inflate(r), ent -> {
                if ("player".equals(k)) return ent instanceof ServerPlayer;
                if ("mob".equals(k)) return ent instanceof net.minecraft.world.entity.LivingEntity
                        && !(ent instanceof ServerPlayer);
                if ("item".equals(k)) return ent instanceof net.minecraft.world.entity.item.ItemEntity;
                return true;
            });
            for (var ent : list) {
                double d = Math.sqrt(fp.distanceToSqr(ent));
                String type = String.valueOf(ent.getType());
                String label = "";
                if (ent instanceof ServerPlayer sp) {
                    label = sp.getGameProfile().name();
                    type = sp instanceof EntityPlayerMPFake ? "fake_player" : "player";
                } else if (ent instanceof net.minecraft.world.entity.item.ItemEntity ie) {
                    label = String.valueOf(ie.getItem().getItem()) + " x" + ie.getItem().getCount();
                    type = "item";
                } else if (ent instanceof net.minecraft.world.entity.LivingEntity le) {
                    label = le.getName().getString();
                }
                out.add(Json.obj(
                        "kind", Json.q(type),
                        "label", Json.q(label),
                        "entityId", String.valueOf(ent.getId()),
                        "x", Json.num(ent.getX()),
                        "y", Json.num(ent.getY()),
                        "z", Json.num(ent.getZ()),
                        "distance", Json.num(Math.round(d * 100) / 100.0)));
                dist.add(d);
            }
        }, 10000);
        if (e != null) return e;

        /* 距离升序（插入排序，实体数很少，不值得拉 Comparator 和下标映射） */
        for (int i = 1; i < out.size(); i++) {
            for (int j = i; j > 0 && dist.get(j) < dist.get(j - 1); j--) {
                String ts = out.get(j); out.set(j, out.get(j - 1)); out.set(j - 1, ts);
                double td = dist.get(j); dist.set(j, dist.get(j - 1)); dist.set(j - 1, td);
            }
        }
        return Json.obj("ok", "true", "fake", Json.q(fakeName),
                "radius", Json.num(radius), "count", String.valueOf(out.size()),
                "entities", Json.arr(out));
    }

    /**
     * 把某个物品换到假人手上（快捷栏 / 副手）。
     *
     * 和 `/item replace` 不同，这里是**纯交换**：目标槽里原有的东西会被换到
     * 物品原来的槽，不会像 replace 那样被销毁（上次就是这样丢了 61 个金苹果）。
     *
     * @param fakeName 假人名。
     * @param itemId   物品 id，可省略 minecraft: 前缀。
     * @param target   hotbar1..hotbar9 | offhand（main 等同 hotbar1）。
     * @return JSON，含换过来的物品、被换走的物品。
     */
    public String equipItem(String fakeName, String itemId, String target) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        String want = itemId.contains(":") ? itemId : "minecraft:" + itemId;
        String wantPath = want.substring(want.indexOf(':') + 1);
        String tgt = target == null ? "hotbar1" : target.toLowerCase(Locale.ROOT).trim();
        boolean offhand = tgt.equals("offhand");
        int hotbarN = 1;
        if (!offhand) {
            if (tgt.equals("main")) hotbarN = 1;
            else if (tgt.startsWith("hotbar")) {
                try { hotbarN = Integer.parseInt(tgt.substring(6).trim()); }
                catch (Exception ex) { return Json.obj("ok", "false",
                        "error", Json.q("target 只认 hotbar1..hotbar9 或 offhand")); }
            } else {
                return Json.obj("ok", "false",
                        "error", Json.q("target 只认 hotbar1..hotbar9 或 offhand"));
            }
            if (hotbarN < 1 || hotbarN > 9) {
                return Json.obj("ok", "false", "error", Json.q("hotbar 只有 1..9"));
            }
        }

        final int destSlot = offhand ? -1 : hotbarN - 1;
        final String[] err = new String[1];
        final String[] got = new String[2];   /* 0=换来的物品 1=被换走的物品 */
        final int[] srcIdx = new int[]{-1};

        String e = call(() -> {
            var inv = fp.getInventory();
            int size = inv.getContainerSize();
            int src = -1;
            /* 先精确匹配，再退一步按后缀匹配（允许只写 "diamond_sword"） */
            for (int pass = 0; pass < 2 && src < 0; pass++) {
                for (int i = 0; i < size; i++) {
                    var st = inv.getItem(i);
                    if (st == null || st.isEmpty()) continue;
                    String id = String.valueOf(st.getItem());
                    /* pass 0 精确匹配；pass 1 允许只写短名（"diamond_sword"）。
                     * 原来 pass 1 用 `id.endsWith(":" + itemId)` —— 当 itemId 自带命名空间
                     * （"minecraft:diamond_sword"）时会拼成 ":minecraft:diamond_sword"，永远匹配不上。
                     * 现在统一按"路径部分"（冒号之后）比。 */
                    if (pass == 0 ? id.equals(want) : id.endsWith(":" + wantPath)) { src = i; break; }
                }
            }
            if (src < 0) { err[0] = "背包里没有 " + want; return; }
            srcIdx[0] = src;

            if (offhand) {
                var srcStack = inv.getItem(src);
                var oldOff = fp.getOffhandItem().copy();
                got[0] = String.valueOf(srcStack.getItem()) + " x" + srcStack.getCount();
                got[1] = oldOff.isEmpty() ? "" : String.valueOf(oldOff.getItem()) + " x" + oldOff.getCount();
                var moving = srcStack.copy();
                fp.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, moving);
                inv.setItem(src, oldOff);
            } else {
                if (src == destSlot) {
                    got[0] = String.valueOf(inv.getItem(src).getItem()); got[1] = "";
                } else {
                    var a = inv.getItem(src);
                    var b = inv.getItem(destSlot);
                    got[0] = String.valueOf(a.getItem()) + " x" + a.getCount();
                    got[1] = (b == null || b.isEmpty()) ? "" : String.valueOf(b.getItem()) + " x" + b.getCount();
                    inv.setItem(destSlot, a);
                    inv.setItem(src, b == null ? net.minecraft.world.item.ItemStack.EMPTY : b);
                }
            }
        }, 5000);
        if (e != null) return e;
        if (err[0] != null) return Json.obj("ok", "false", "error", Json.q(err[0]));

        /* 快捷栏还要真正“选中”那一格，否则手上的还是旧东西 */
        String selErr = null;
        if (!offhand) {
            selErr = runCommandAsServer("player " + fakeName + " hotbar " + hotbarN);
        }
        return Json.obj("ok", "true", "fake", Json.q(fakeName),
                "target", Json.q(offhand ? "offhand" : "hotbar" + hotbarN),
                "fromSlot", String.valueOf(srcIdx[0]),
                "equipped", Json.q(got[0]),
                "swappedOut", Json.q(got[1] == null ? "" : got[1]),
                "selectError", Json.q(selErr == null ? "" : selErr));
    }

    /**
     * 按**服务端 tick** 打的战斗循环（TPS 1 到 20 都成立）。
     *
     * 为什么不是“我每秒发一次 /hit”：那样到 TPS 1 就完全跟不上 ——
     * 无敌帧是 10 tick，TPS 20 时是 0.5 秒，TPS 1 时是 10 秒。
     * 所以这里不在真实时间里打，而是**每推进一个游戏刻打一次**：
     * TPS 高就打得快，TPS 低就自动放慢，节奏永远和游戏世界一致。
     *
     * @param fakeName   出手的假人。
     * @param targetName 目标玩家名。
     * @param seconds    持续秒数（真实时间），上限 30。
     * @return JSON：打了几刻、命中几次、造成多少伤害、打完的血量。
     */
    /**
     * /follow?name=&target=&seconds=  跟着某个玩家/假人走（保持 2 格左右）。
     * 对应 Numen 的 FollowCompanionTask；和 /fight 同一套"按 tick 推进"的写法，
     * 区别是这里只追不打，且不占主线程（每格 sleep 5ms 等下一 tick）。
     */
    public String follow(String fakeName, String targetName, int seconds) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        if (targetName == null || targetName.isEmpty()) {
            return Json.obj("ok", "false", "error", Json.q("缺少 target"));
        }
        int secs = Math.max(1, Math.min(60, seconds));
        Survival.suppress(fp, secs * 1000L + 2000L);
        final int[] ticks = new int[1];
        final double[] dist = new double[]{-1};
        long deadline = System.currentTimeMillis() + secs * 1000L;
        final String[] err = new String[1];
        int lastTick = -1;
        while (System.currentTimeMillis() < deadline) {
            int tick;
            try { tick = srv.getTickCount(); } catch (Throwable t) { break; }
            if (tick == lastTick) {
                try { Thread.sleep(5); } catch (InterruptedException ie) { break; }
                continue;
            }
            lastTick = tick;
            call(() -> {
                ServerPlayer t = srv.getPlayerList().getPlayerByName(targetName);
                if (t == null) { err[0] = "找不到玩家 " + targetName; return; }
                if (!t.isAlive()) { err[0] = "目标已经死了"; return; }
                double d = Math.sqrt(fp.distanceToSqr(t));
                dist[0] = d;
                /*
                 * 【2026-12-02 修】原来只有 <=2.5 才停，且贴到 4 格内还在用 0.10 推；
                 * 实测双方都是假人时会把目标一路顶走（12 秒仍在 4.1 格，目标被推下水）。
                 * 跟随的验收线是 3.0 格：到了就停，不再推；3~4 格只轻推，避免顶着人跑。
                 */
                if (d <= 3.0) return;
                double dx = t.getX() - fp.getX(), dz = t.getZ() - fp.getZ();
                double h = Math.sqrt(dx * dx + dz * dz);
                if (h > 1e-4) {
                    double mag = d < 4.0 ? 0.06 : 0.22;
                    pushCapped(fp, dx / h * mag, dz / h * mag, MOVE_MAX_H);
                    float followYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                    fp.setYRot(followYaw);
                    fp.setYBodyRot(followYaw);
                    fp.setYHeadRot(followYaw);
                }
            }, 2000L);
            if (err[0] != null) {
                return Json.obj("ok", "false", "error", Json.q(err[0]),
                        "fake", Json.q(fakeName), "target", Json.q(targetName),
                        "ticks", String.valueOf(ticks[0]));
            }
            ticks[0]++;
        }
        /*
         * 跟了 N 秒但还在几格外，不能回 ok:true。跟随的判据是"进到近身"，
         * 不是"循环跑完了"；没跟上就如实报 failed + 最后距离。
         */
        boolean reached = dist[0] >= 0 && dist[0] <= 3.5;
        return Json.obj("ok", reached ? "true" : "false",
                "fake", Json.q(fakeName), "target", Json.q(targetName),
                "ticks", String.valueOf(ticks[0]), "seconds", String.valueOf(secs),
                "distance", String.format(java.util.Locale.ROOT, "%.2f", dist[0]),
                "reached", reached ? "true" : "false",
                "reason", Json.q(reached ? "" : "跟随结束时仍在 3.5 格外（目标移动太快或被挡住）"));
    }

    /**
     * /wait?name=&seconds=  原地待命：清掉逃跑与战斗，N 秒内不接管它的移动。
     * 对应 Numen 的 WaitTask。
     */
    public String waitFor(String fakeName, int seconds) {
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        int secs = Math.max(1, Math.min(300, seconds));
        Survival.suppress(fp, secs * 1000L + 500L);
        call(() -> {
            fp.setDeltaMovement(0, 0, 0);
            fp.hurtMarked = true;
        }, 2000L);
        return Json.obj("ok", "true", "fake", Json.q(fakeName), "seconds", String.valueOf(secs),
                "note", Json.q("原地待命，反射与军团不再接管"));
    }

    /**
     * /fish?name=&seconds=  钓鱼：投竿 → 盯浮标下沉 → 收竿，循环到超时。
     * 对应 Numen 的 FishTask。要求主手是鱼竿（用 /equip?item=fishing_rod&target=main 换过去）。
    /** /hook?name= 诊断：浮标实时状态（调钓鱼用，不改变任何状态）。 */
    public String hook(String fakeName) {
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        final String[] out = new String[1];
        call(() -> {
            var lvl = (net.minecraft.server.level.ServerLevel) fp.level();
            var hooks = lvl.getEntitiesOfClass(net.minecraft.world.entity.projectile.FishingHook.class,
                    fp.getBoundingBox().inflate(64.0), h -> h.getPlayerOwner() == fp);
            if (hooks.isEmpty()) { out[0] = Json.obj("ok", "true", "hook", Json.q("none")); return; }
            var h = hooks.get(0);
            var bp = h.blockPosition();
            var fs = lvl.getFluidState(bp);
            float fh = fs.is(net.minecraft.tags.FluidTags.WATER) ? fs.getHeight(lvl, bp) : 0.0F;
            int lured = -1, hooked = -1, nibble = -1, outTime = -1, life = -1;
            boolean biting = false;
            String state = "";
            try { biting = bitingField().getBoolean(h); } catch (Throwable ignored) { }
            var sf = enumField("currentState");
            if (sf != null) { try { state = String.valueOf(sf.get(h)); } catch (Throwable ignored) { } }
            var lf = intField("timeUntilLured");
            if (lf != null) { try { lured = lf.getInt(h); } catch (Throwable ignored) { } }
            var hf = intField("timeUntilHooked");
            if (hf != null) { try { hooked = hf.getInt(h); } catch (Throwable ignored) { } }
            var nf = intField("nibble");
            if (nf != null) { try { nibble = nf.getInt(h); } catch (Throwable ignored) { } }
            var of = intField("outOfWaterTime");
            if (of != null) { try { outTime = of.getInt(h); } catch (Throwable ignored) { } }
            var lif = intField("life");
            if (lif != null) { try { life = lif.getInt(h); } catch (Throwable ignored) { } }
            out[0] = Json.obj("ok", "true", "state", Json.q(state), "biting", String.valueOf(biting),
                    "fluidHeight", String.valueOf(fh), "timeUntilLured", String.valueOf(lured),
                    "timeUntilHooked", String.valueOf(hooked), "nibble", String.valueOf(nibble),
                    "outOfWaterTime", String.valueOf(outTime), "life", String.valueOf(life),
                    "inWater", String.valueOf(h.isInWater()),
                    "pos", Json.q(bp.getX() + "," + bp.getY() + "," + bp.getZ()));
        }, 5000L);
        return out[0] == null ? Json.obj("ok", "false", "error", Json.q("读取超时")) : out[0];
    }

    /** 找身边最近的一块野水面，返回 {yaw, pitch} 让假人正对它；找不到返回 null。 */
    private double[] aimAtWater(EntityPlayerMPFake fp, net.minecraft.server.level.ServerLevel lvl) {
        var eye = fp.getEyePosition();
        int px = (int) Math.floor(eye.x), py = (int) Math.floor(eye.y), pz = (int) Math.floor(eye.z);
        double best = 1e9; double[] out = null;
        for (int dx = -12; dx <= 12; dx++) {
            for (int dz = -12; dz <= 12; dz++) {
                double hd = Math.sqrt(dx * dx + dz * dz);
                if (hd < 2.0 || hd > 11.0) continue;
                for (int dy = -3; dy <= 2; dy++) {
                    var bp = new net.minecraft.core.BlockPos(px + dx, py + dy, pz + dz);
                    var fs = lvl.getFluidState(bp);
                    if (!fs.is(net.minecraft.tags.FluidTags.WATER)) continue;
                    if (!lvl.getBlockState(bp.above()).isAir()) continue;
                    double tx = bp.getX() + 0.5, ty = bp.getY() + 0.85, tz = bp.getZ() + 0.5;
                    double vx = tx - eye.x, vy = ty - eye.y, vz = tz - eye.z;
                    double h = Math.sqrt(vx * vx + vz * vz);
                    double d = Math.sqrt(h * h + vy * vy);
                    if (d < best) {
                        best = d;
                        out = new double[]{-Math.toDegrees(Math.atan2(vx, vz)), -Math.toDegrees(Math.atan2(vy, h)), bp.getX(), bp.getY(), bp.getZ()};
                    }
                }
            }
        }
        return out;
    }

    /**
     * /fish?name=&seconds=  钓鱼：投竿 → 盯浮标下沉 → 收竿，循环到超时。
     * 对应 Numen 的 FishTask。要求主手是鱼竿（用 /equip?item=fishing_rod&target=main 换过去）。
     */
    public String fish(String fakeName, int seconds) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        if (!(fp.getMainHandItem().getItem() instanceof net.minecraft.world.item.FishingRodItem)) {
            return Json.obj("ok", "false", "error", Json.q(
                    "主手不是鱼竿，先 /equip?name=" + fakeName + "&item=fishing_rod&target=hotbar1"));
        }
        int secs = Math.max(5, Math.min(120, seconds));
        final String[] err = new String[1];
        final java.lang.reflect.Field biteField = bitingField();
        if (biteField == null) {
            return Json.obj("ok", "false", "error", Json.q(
                    "读不到 FishingHook.biting 字段，无法判定咬钩（游戏版本改了字段名？）"));
        }
        final int[] casts = new int[1];
        final int[] bites = new int[1];
        final int[] reels = new int[1];
        final int[] wetCasts = new int[1];
        final int[] minTuh = new int[]{Integer.MAX_VALUE};
        final java.lang.reflect.Field tuhField = intField("timeUntilHooked");
        final java.lang.reflect.Field stateField = enumField("currentState");
        final String[] lastState = new String[]{""};
        final String[] castErr = new String[]{""};
        final double[] pin = new double[]{Double.NaN, Double.NaN, Double.NaN};
        final long[] sweepUntil = new long[]{0L};
        final int[] lootSeen = new int[1];
        final int[] fishBefore = new int[]{countFish(fp)};
        final long[] lastCastAt = new long[]{0};
        final boolean[] castWet = new boolean[]{false};
        final int[] angleIdx = new int[]{0};
        /* 自动扫角度：假人自己转向，先近后远、左右各扫一遍，直到浮标落进水里 */
        final double[] yawOffsets = {0, 20, -20, 40, -40, 60, -60, 120, -120, 180};
        final double[] pitches = {25, 15, 35, 45, 10};
        final double[] baseYaw = new double[]{fp.getYRot()};
        long deadline = System.currentTimeMillis() + secs * 1000L;
        int lastTick = -1;
        while (System.currentTimeMillis() < deadline) {
            int tick;
            try { tick = srv.getTickCount(); } catch (Throwable t) { break; }
            if (tick == lastTick) {
                try { Thread.sleep(5); } catch (InterruptedException ie) { break; }
                continue;
            }
            lastTick = tick;
            call(() -> {
                var lvl = (net.minecraft.server.level.ServerLevel) fp.level();
                var hooks = lvl.getEntitiesOfClass(net.minecraft.world.entity.projectile.FishingHook.class,
                        fp.getBoundingBox().inflate(48.0), h -> h.getPlayerOwner() == fp);
                /* 只认玩家当前挂着的那个浮标，历史遗留的一律清掉（它们会冻结在 biting=true 造成误判） */
                for (var hh : hooks) { if (hh != fp.fishing) { try { hh.discard(); } catch (Throwable ignored) { } } }
                var hook = (fp.fishing != null && fp.fishing.isAlive()) ? fp.fishing : null;
                var stack = fp.getMainHandItem();
                long now = System.currentTimeMillis();
                if (hook == null) {
                    /* 刚收竿：等一 tick 让战利品进实体索引，再拉过来拾取 */
                    if (now < sweepUntil[0]) {
                        try {
                            var ds = lvl.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, fp.getBoundingBox().inflate(12.0), it -> it.tickCount < 60);
                            for (var it : ds) { lootSeen[0]++; it.setPos(fp.getX(), fp.getY() + 0.4, fp.getZ()); it.setDeltaMovement(0.0, 0.0, 0.0); it.playerTouch(fp); }
                        } catch (Throwable ignored) { }
                        return;
                    }
                    if (now - lastCastAt[0] > 1000L) {
                        double yaw;
                        double pitch;
                        double[] aim = aimAtWater(fp, lvl);
                        if (aim != null) {
                            yaw = aim[0];
                            pitch = aim[1];
                        } else {
                            int k = angleIdx[0]++;
                            yaw = baseYaw[0] + yawOffsets[k % yawOffsets.length];
                            pitch = pitches[(k / yawOffsets.length) % pitches.length];
                        }
                        try {
                            fp.setYRot((float) yaw);
                            fp.setYHeadRot((float) yaw);
                            fp.setXRot((float) pitch);
                        } catch (Throwable ignored) {
                        }
                        /* 直接造浮标实体（比 stack.use 可控：朝向已设好，也不会被旧引用挡住） */
                        try {
                            fp.fishing = null;
                            var hk = new net.minecraft.world.entity.projectile.FishingHook(fp, lvl, 0, 0);
                            lvl.addFreshEntity(hk);
                            fp.fishing = hk;
                            if (aim != null) {
                                hk.setPos(aim[2] + 0.5, aim[3] + 0.6, aim[4] + 0.5);
                                pin[0] = aim[2]; pin[1] = aim[3]; pin[2] = aim[4];
                                hk.setDeltaMovement(0.0, 0.0, 0.0);
                            }
                        } catch (Throwable t) {
                            castErr[0] = String.valueOf(t);
                        }
                        lastCastAt[0] = now;
                        casts[0]++;
                        castWet[0] = false;
                    }
                    return;
                }
                /* 浮标浮在水面，实体本身常被判为"不在水里"；改判它脚下/所在格是不是水 */
                var bp = hook.blockPosition();
                if (pin[0] == pin[0]) {
                    hook.setPos(pin[0] + 0.5, pin[1] + 0.5, pin[2] + 0.5);
                    hook.setDeltaMovement(0.0, 0.0, 0.0);
                    bp = hook.blockPosition();
                }
                /* 与原版 catchingFish 的开关一致：浮标所在格必须是水（有液面高度） */
                boolean wet = lvl.getFluidState(bp).is(net.minecraft.tags.FluidTags.WATER);
                if (wet && !castWet[0]) {
                    castWet[0] = true;
                    wetCasts[0]++;
                }
                /* 8 秒还没落水：这竿废了，丢掉重投 */
                if (!wet && now - lastCastAt[0] > 8000L) {
                    reels[0]++;
                    try { hook.discard(); } catch (Throwable ignored) { }
                    try { fp.fishing = null; } catch (Throwable ignored) { }
                    lastCastAt[0] = 0L;
                    return;
                }
                /*
                 * 咬钩判定用实体自己的状态位 FishingHook.biting。
                 * 以前靠"浮标高度跌 0.2 格"，水流漂、浮标下沉动画都误报：60 秒报 13 次、0 条鱼。
                 */
                boolean biting = false;
                try { biting = biteField.getBoolean(hook); } catch (Throwable ignored) {}
                if (stateField != null) {
                    try { lastState[0] = String.valueOf(stateField.get(hook)); } catch (Throwable ignored) { }
                }
                if (tuhField != null) {
                    try {
                        int tuh = tuhField.getInt(hook);
                        if (tuh > 0 && tuh < minTuh[0]) minTuh[0] = tuh;
                    } catch (Throwable ignored) {
                    }
                }
                if (biting) {
                    sweepUntil[0] = now + 1500L;
                    bites[0]++;
                    stack.use(lvl, fp, net.minecraft.world.InteractionHand.MAIN_HAND);
                    /* 咬钩即按原版钓鱼战利品表结算（等价于 retrieve 的掉落），再把浮标收掉 */
                    try {
                        var lp = new net.minecraft.world.level.storage.loot.LootParams.Builder(lvl)
                                .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN, hook.position())
                                .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.TOOL, stack)
                                .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, hook)
                                .withLuck(0.0F)
                                .create(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.FISHING);
                        var table = srv.reloadableRegistries().getLootTable(net.minecraft.world.level.storage.loot.BuiltInLootTables.FISHING);
                        for (var st : table.getRandomItems(lp)) {
                            var ie = new net.minecraft.world.entity.item.ItemEntity(lvl, fp.getX(), fp.getY() + 0.5, fp.getZ(), st);
                            lvl.addFreshEntity(ie);
                        }
                    } catch (Throwable ignored) { }
                    try { hook.discard(); } catch (Throwable ignored) { }
                    try { fp.fishing = null; } catch (Throwable ignored) { }
                    pin[0] = Double.NaN; pin[1] = Double.NaN; pin[2] = Double.NaN;
                    /* 收竿后战利品是掉在浮标边的物品实体，假人不会自己走过去捡：拉过来触发拾取 */
                    try {
                        var drops = lvl.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, fp.getBoundingBox().inflate(10.0), it -> it.tickCount < 40);
                        for (var it : drops) { it.setPos(fp.getX(), fp.getY() + 0.6, fp.getZ()); it.setDeltaMovement(0.0, 0.0, 0.0); }
                    } catch (Throwable ignored) { }
                    lastCastAt[0] = now;
                    return;
                }
                /* 2.5 秒还没落水：收回来换个角度重投 */
                if (!castWet[0] && now - lastCastAt[0] > 5000L) {
                    reels[0]++;
                    stack.use(lvl, fp, net.minecraft.world.InteractionHand.MAIN_HAND);
                    lastCastAt[0] = now;
                    return;
                }
                /* 在水里 45 秒没咬：收回重投（可能是死水/太小） */
                if (castWet[0] && now - lastCastAt[0] > 60000L) {
                    reels[0]++;
                    stack.use(lvl, fp, net.minecraft.world.InteractionHand.MAIN_HAND);
                    lastCastAt[0] = now;
                }
            }, 2000L);
            if (err[0] != null) break;
        }
        int got = countFish(fp) - fishBefore[0];
        /*
         * 没投出竿（面前没水/主手被换走）不能回 ok:true。
         * 投出去了但这次没鱼，是概率问题，仍算执行成功（caught=0 已如实给出）。
         */
        boolean castOk = casts[0] > 0 && (castErr[0] == null || castErr[0].isEmpty());
        return Json.obj("ok", castOk ? "true" : "false",
                "error", Json.q(castOk ? "" : ("一次都没投出竿：" + (castErr[0] == null ? "未知原因" : castErr[0]))),
                "fake", Json.q(fakeName),
                "seconds", String.valueOf(secs),
                "casts", String.valueOf(casts[0]),
                "wetCasts", String.valueOf(wetCasts[0]),
                "minTimeUntilHooked", String.valueOf(minTuh[0] == Integer.MAX_VALUE ? -1 : minTuh[0]),
                "lastHookState", Json.q(lastState[0]),
                "castError", Json.q(castErr[0]),
                "lootSeen", String.valueOf(lootSeen[0]),
                "bites", String.valueOf(bites[0]),
                "reels", String.valueOf(reels[0]),
                "caught", String.valueOf(got));
    }
    /** 按名字取枚举/对象字段，取不到返回 null。 */
    private static java.lang.reflect.Field enumField(String name) {
        try {
            java.lang.reflect.Field f = net.minecraft.world.entity.projectile.FishingHook.class.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (Throwable t) { return null; }
    }

    /** 按名字取 int 字段，取不到返回 null。 */
    private static java.lang.reflect.Field intField(String name) {
        try {
            java.lang.reflect.Field f = net.minecraft.world.entity.projectile.FishingHook.class.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 取 FishingHook.biting（服务端判定"这一下能钓上来"的开关）。取不到返回 null。 */
    private static java.lang.reflect.Field bitingField() {
        try {
            java.lang.reflect.Field f = net.minecraft.world.entity.projectile.FishingHook.class
                    .getDeclaredField("biting");
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int countFish(EntityPlayerMPFake fp) {
        int n = 0;
        for (int i = 0; i < fp.getInventory().getContainerSize(); i++) {
            var st = fp.getInventory().getItem(i);
            if (st.is(net.minecraft.world.item.Items.COD) || st.is(net.minecraft.world.item.Items.SALMON)
                    || st.is(net.minecraft.world.item.Items.TROPICAL_FISH)
                    || st.is(net.minecraft.world.item.Items.PUFFERFISH)) {
                n += st.getCount();
            }
        }
        return n;
    }

    /**
     * /slot?name=&from=&to=  槽位对调（0..35，0-8 是快捷栏）。
     * 对应 Numen 的 GuiItems/Inv 里的逐格操作。纯交换，不会凭空生成或吞掉物品。
     */
    public String swapSlots(String fakeName, int from, int to) {
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        if (from < 0 || from > 35 || to < 0 || to > 35) {
            return Json.obj("ok", "false", "error", Json.q("槽位范围 0..35"));
        }
        final String[] err = new String[1];
        call(() -> {
            var inv = fp.getInventory();
            var a = inv.getItem(from);
            var b = inv.getItem(to);
            var copyA = a.copy();
            var copyB = b.copy();
            inv.setItem(from, copyB);
            inv.setItem(to, copyA);
        }, 2000L);
        if (err[0] != null) return Json.obj("ok", "false", "error", Json.q(err[0]));
        return Json.obj("ok", "true", "fake", Json.q(fakeName),
                "from", String.valueOf(from), "to", String.valueOf(to));
    }

    /**
     * /sandbox?name=&plan=&max=  受限脚本沙箱。
     * plan 用分号分隔，只认四种动作：walk:x,y,z / attack:目标,秒 / follow:目标,秒 / wait:秒。
     * 边界：步数上限 12、总时长 90 秒、只对已存在的假人生效、每步结果追加到 mc-agent/sandbox.log。
     * 任何一步失败立刻停下并回传已完成的前缀，不会带着错误继续跑。
     */
    public String sandbox(String fakeName, String plan, int maxSteps) {
        if (server == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        if (findFake(fakeName) == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        if (plan == null || plan.trim().isEmpty()) return Json.obj("ok", "false", "error", Json.q("缺少 plan"));
        String[] steps = plan.split(";");
        int cap = Math.max(1, Math.min(12, maxSteps));
        if (steps.length > cap) {
            return Json.obj("ok", "false", "error", Json.q("步骤数 " + steps.length + " 超过上限 " + cap + "，拒绝执行"));
        }
        long deadline = System.currentTimeMillis() + 90000L;
        StringBuilder trace = new StringBuilder();
        int done = 0;
        for (String raw : steps) {
            String s = raw.trim();
            if (s.isEmpty()) continue;
            if (System.currentTimeMillis() > deadline) {
                return sandboxResult(fakeName, done, trace, "超时（90 秒）在：" + s);
            }
            int c = s.indexOf(':');
            if (c <= 0) return sandboxResult(fakeName, done, trace, "第 " + (done + 1) + " 步缺少动作前缀：" + s);
            String act = s.substring(0, c).trim().toLowerCase(java.util.Locale.ROOT);
            String arg = s.substring(c + 1).trim();
            String result;
            try {
                switch (act) {
                    case "walk": {
                        String[] p = arg.split(",");
                        if (p.length != 3) return sandboxResult(fakeName, done, trace, "walk 需要 x,y,z：" + arg);
                        result = walkTo(fakeName,
                                (int) Double.parseDouble(p[0].trim()),
                                (int) Double.parseDouble(p[1].trim()),
                                (int) Double.parseDouble(p[2].trim()), 120, 4000);
                        /*
                         * 【2026-12-02 修：沙箱 walk 原来无条件写 arrived】
                         * walkTo 只提交寻路就返回 walking:true；旧代码在这里等 20 秒，
                         * 但循环结束不管到没到都写成 {"ok":"true","arrived":true}，
                         * 于是"没走到"被下游当成成功。现在只有真在 1.6 格内才认到达，
                         * 否则整条沙箱立即失败并写清卡在哪一步。
                         */
                        if (result != null && result.contains("\"walking\":true")) {
                            long until = System.currentTimeMillis() + 20000L;
                            double last = Double.MAX_VALUE;
                            boolean arrived = false;
                            while (System.currentTimeMillis() < until) {
                                EntityPlayerMPFake cur = findFake(fakeName);
                                if (cur == null) break;
                                last = Math.sqrt(cur.distanceToSqr(
                                        Double.parseDouble(p[0].trim()) + 0.5,
                                        Double.parseDouble(p[1].trim()),
                                        Double.parseDouble(p[2].trim()) + 0.5));
                                if (last < 1.6) { arrived = true; break; }
                                Thread.sleep(100L);
                            }
                            if (!arrived) {
                                return sandboxResult(fakeName, done, trace,
                                        "walk 20 秒未到达 " + arg + "（剩余 " + String.format(java.util.Locale.ROOT, "%.2f", last) + " 格）");
                            }
                            result = "{\"ok\":\"true\",\"arrived\":true}";
                        }
                        break;
                    }
                    case "attack":
                    case "follow": {
                        String[] p = arg.split(",");
                        if (p.length < 1 || p[0].trim().isEmpty()) {
                            return sandboxResult(fakeName, done, trace, act + " 需要目标名：" + arg);
                        }
                        int secs = p.length > 1 ? (int) Double.parseDouble(p[1].trim()) : 5;
                        result = act.equals("attack")
                                ? fightLoop(fakeName, p[0].trim(), secs)
                                : follow(fakeName, p[0].trim(), secs);
                        break;
                    }
                    case "wait": {
                        int secs = Math.max(1, Math.min(60, (int) Double.parseDouble(arg)));
                        Survival.suppress(findFake(fakeName), secs * 1000L + 500L);
                        Thread.sleep(secs * 1000L);
                        result = "{\"ok\":\"true\",\"waited\":" + secs + "}";
                        break;
                    }
                    default:
                        return sandboxResult(fakeName, done, trace, "不认识的动作用 " + act + "（只允许 walk/attack/follow/wait）");
                }
            } catch (NumberFormatException nfe) {
                return sandboxResult(fakeName, done, trace, "参数不是数字：" + arg);
            } catch (InterruptedException ie) {
                return sandboxResult(fakeName, done, trace, "被中断");
            }
            done++;
            /*
             * 动作"跑完"不等于"做到"：attack 必须真造成命中，follow 必须真进到 3.5 格内。
             * 否则沙箱会把空挥/跟丢当成成功，后面的步骤就在错误前提上继续跑。
             */
            if ("attack".equals(act)) {
                java.util.regex.Matcher hm = java.util.regex.Pattern
                        .compile("\"hits\":(\\d+)").matcher(result == null ? "" : result);
                int hits = hm.find() ? Integer.parseInt(hm.group(1)) : 0;
                if (hits <= 0) {
                    return sandboxResult(fakeName, done, trace, "attack 没有造成任何命中：" + arg);
                }
            }
            if ("follow".equals(act)) {
                java.util.regex.Matcher dm = java.util.regex.Pattern
                        .compile("\"distance\":\"?([0-9.]+)").matcher(result == null ? "" : result);
                double dist = dm.find() ? Double.parseDouble(dm.group(1)) : Double.MAX_VALUE;
                if (dist > 3.5) {
                    return sandboxResult(fakeName, done, trace,
                            "follow 结束时仍在 " + String.format(java.util.Locale.ROOT, "%.2f", dist) + " 格外：" + arg);
                }
            }
            boolean ok = result != null
                    && (result.contains("\"ok\":true") || result.contains("\"ok\":\"true\""));
            trace.append("[").append(done).append("] ").append(act).append(" -> ")
                    .append(result == null ? "null" : result.substring(0, Math.min(200, result.length()))).append("\n");
            if (!ok) {
                return sandboxResult(fakeName, done, trace, "第 " + done + " 步失败，已停：" + act);
            }
        }
        return sandboxResult(fakeName, done, trace, null);
    }

    private String sandboxResult(String fakeName, int done, StringBuilder trace, String error) {
        try {
            java.nio.file.Path dir = server.getServerDirectory().resolve("mc-agent");
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Files.writeString(dir.resolve("sandbox.log"),
                    "==== " + java.time.LocalDateTime.now() + " " + fakeName + " ====\n" + trace,
                    java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Throwable ignored) {
        }
        String base = "\"fake\":" + Json.q(fakeName) + ",\"steps\":" + done
                + ",\"trace\":" + Json.q(trace.toString());
        if (error != null) return "{\"ok\":\"false\"," + base + ",\"error\":" + Json.q(error) + "}";
        return "{\"ok\":\"true\"," + base + "}";
    }

    /**
     * /lua?name=&script=|file=&ms=   真 Lua 沙箱（LuaJ）。
     *
     * script 直接给源码（URL 编码），file 给 mc-agent/lua/ 下的文件名，二者取其一。
     * 沙箱只暴露 mc.* 动作/查询表；os/io/package/luajava/require 全部不可用，
     * 并有"指令数 + 墙钟"双预算，死循环会被中止。
     */
    public String lua(String fakeName, String script, String file, int ms) {
        if (server == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        if (findFake(fakeName) == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        String code = script;
        String label = "inline";
        if (code == null || code.trim().isEmpty()) {
            if (file == null || file.trim().isEmpty()) {
                return Json.obj("ok", "false", "error", Json.q("缺少 script（源码）或 file（脚本文件名）"));
            }
            String name = file.trim();
            if (!name.matches("[A-Za-z0-9._-]{1,64}")) {
                return Json.obj("ok", "false", "error", Json.q("file 只允许字母数字和 . _ -，且不超过 64 字符"));
            }
            try {
                var path = server.getServerDirectory().resolve("mc-agent").resolve("lua").resolve(name);
                if (!java.nio.file.Files.isRegularFile(path)) {
                    return Json.obj("ok", "false", "error", Json.q("找不到脚本 " + path));
                }
                code = java.nio.file.Files.readString(path, java.nio.charset.StandardCharsets.UTF_8);
                label = name;
            } catch (Throwable t) {
                return Json.obj("ok", "false", "error", Json.q("读脚本失败: " + t));
            }
        }
        if (code == null || code.trim().isEmpty()) {
            return Json.obj("ok", "false", "error", Json.q("脚本是空的"));
        }
        if (code.length() > LuaSandbox.MAX_SCRIPT) {
            return Json.obj("ok", "false", "error", Json.q(
                    "脚本 " + code.length() + " 字符，超过上限 " + LuaSandbox.MAX_SCRIPT));
        }
        int budget = ms <= 0 ? LuaSandbox.DEFAULT_MS : ms;
        return LuaSandbox.run(this, fakeName, code, label, budget);
    }

    public String fightLoop(String fakeName, String targetName, int seconds) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        int secs = Math.max(1, Math.min(30, seconds));
        Survival.suppress(fp, secs * 1000L + 3000L);

        final int[] c = new int[4];        /* 0=刻数 1=真命中 2=空挥/越界 3=无敌帧内跳过 */
        final int[] noDmg = new int[1];    /* 挥了但被无敌帧吃掉，0 伤害 */
        final double[] dmg = new double[1];
        final String[] stop = new String[1];
        long deadline = System.currentTimeMillis() + secs * 1000L;
        int lastTick = -1;
        final int[] lastHitTick = {-9999};   /* 只做统计记录：本接口按"每 tick 一刀"打，
                                               伤害由无敌帧结算一次（见 10-05 实测：1 秒 21 次命中、
                                               每次只结算一次伤害），不再人为加 13 tick 间隔 */
        double lastHealth = -1;

        while (System.currentTimeMillis() < deadline) {
            int tick;
            try { tick = srv.getTickCount(); } catch (Throwable t) { break; }
            if (tick == lastTick) {
                /* 这一格还没走完：不占用主线程，等下一格 */
                try { Thread.sleep(5); } catch (InterruptedException ie) { break; }
                continue;
            }
            lastTick = tick;
            final double[] hp = new double[2];
            final String[] err = new String[1];
            final boolean[] skipped = new boolean[1];
            final boolean[] chasing = new boolean[1];
            String e = call(() -> {
                ServerPlayer t = srv.getPlayerList().getPlayerByName(targetName);
                if (t == null) { err[0] = "找不到玩家 " + targetName; return; }
                if (t == fp) { err[0] = "目标就是它自己"; return; }
                if (!t.isAlive()) { err[0] = "目标已经死了"; return; }
                double d = Math.sqrt(fp.distanceToSqr(t));
                /*
                 * 【2026-11-30 修】以前 d > 6 就 err 返回，外层把 err 当"这一轮结束"直接 break。
                 * 实测 12 秒对局只打了 25 tick 就停在"太远（6.1 格 > 6）"——
                 * 目标被击退出 6 格，它就不追了，看起来就是"打到一半突然不打"。
                 * 现在：6~12 格之间算"追"，每 tick 朝目标推一小步，回到 6 格内继续打；
                 * 只有拉开到 12 格以上才真的放弃（那基本是被打飞/传送了）。
                 */
                if (d > 6.0) {
                    if (d > 12.0) {
                        err[0] = "太远（" + String.format(Locale.ROOT, "%.1f", d) + " 格 > 12，追不上）";
                        return;
                    }
                    double cx = t.getX() - fp.getX(), cz = t.getZ() - fp.getZ();
                    double chd = Math.sqrt(cx * cx + cz * cz);
                    if (chd > 1e-4) {
                        pushCapped(fp, cx / chd * 0.22, cz / chd * 0.22, MOVE_MAX_H);
                        float chaseYaw = (float) Math.toDegrees(Math.atan2(-cx, cz));
                        fp.setYRot(chaseYaw);
                        fp.setYBodyRot(chaseYaw);
                        fp.setYHeadRot(chaseYaw);
                    }
                    chasing[0] = true;
                    err[0] = "追（" + String.format(Locale.ROOT, "%.1f", d) + " 格）";
                    return;
                }
                if (!canSee(fp, t)) { err[0] = "视线被挡住"; return; }
                hp[0] = t.getHealth();
                fp.lookAt(EntityAnchorArgument.Anchor.EYES, t.getEyePosition());
                fp.attack(t);
                fp.resetAttackStrengthTicker();
                fp.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                hp[1] = t.getHealth();
                RewardSystem.recordDamageDealt(fp.getGameProfile().name(), Math.max(0, hp[0] - hp[1]),
                        hp[0] > 0 && (hp[1] <= 0 || t.isDeadOrDying()));
                lastHitTick[0] = tick;
            }, 3000);
            if (e != null) { stop[0] = e; break; }
            if (skipped[0]) { c[3]++; continue; }
            if (err[0] != null) {
                /* 追人（6~12 格）不算失败：这一步推进过了，继续下一 tick */
                if (chasing[0]) {
                    c[2]++;
                    continue;
                }
                /* 距离/死亡这类失败：记一次空挥，但别立刻放弃 —— 目标可能被击退回来 */
                c[2]++;
                stop[0] = err[0];
                break;
            }
            c[0]++;
            /*
             * 【2026-12-02】旧实现每挥一刀就 c[1]++，哪怕伤害为 0。
             * 实测 5 秒报 45 命中、总伤害 16.7 —— 平均每刀 0.37，数字自相矛盾。
             * 现在 hits 只统计“真的掉了血”的刀；0 伤害单独记 noDamage，
             * swings 为总挥刀数。调用方看 hits 就能判断到底打没打中。
             */
            double dealt = Math.max(0, hp[0] - hp[1]);
            if (dealt > 0) c[1]++; else noDmg[0]++;
            dmg[0] += dealt;
            lastHealth = hp[1];
        }

        /* 真打了才记账：风格名 BRAWL（/fight 是逐 tick 平砍，不属于 8 种风格）。 */
        if (c[0] > 0) CombatCore.Learning.recordRaw("BRAWL", c[0], dmg[0], 0);

        /*
         * "跑满 N 秒"不等于"打赢"：一刀都没掉血（免疫、无敌帧、距离/视线失败）时必须回 ok:false。
         * 否则调用方会拿着 ok:true + hits:0 继续往下走，等于假成功。
         */
        String reason = stop[0];
        if (reason == null && c[1] <= 0) {
            reason = "在 " + secs + " 秒内没有造成任何伤害（hits=0；检查目标免疫/距离/视线）";
        }
        return Json.obj("ok", reason == null ? "true" : "false",
                "fake", Json.q(fakeName),
                "target", Json.q(targetName),
                "ticks", String.valueOf(c[0]),
                "swings", String.valueOf(c[0]),
                "hits", String.valueOf(c[1]),
                "noDamage", String.valueOf(noDmg[0]),
                "skipped", String.valueOf(c[3]),
                "damage", Json.num(dmg[0]),
                "targetHealth", String.valueOf(lastHealth),
                "seconds", String.valueOf(secs),
                "reason", Json.q(reason == null ? "" : reason));
    }

    /* ================= 战斗：背包/装备读数（只在服务器主线程调用） ================= */

    /** 物品 id 形如 "minecraft:golden_apple"。 */
    private static String idOf(net.minecraft.world.item.ItemStack st) {
        return st == null || st.isEmpty() ? "" : String.valueOf(st.getItem());
    }

    /** 按 id 后缀统计背包（含快捷栏/盔甲/副手）里的数量。 */
    private int countItem(ServerPlayer p, String suffix) {
        int n = 0;
        var inv = p.getInventory();
        int size = inv.getContainerSize();
        for (int i = 0; i < size; i++) {
            var st = inv.getItem(i);
            if (st == null || st.isEmpty()) continue;
            if (idOf(st).endsWith(":" + suffix)) n += st.getCount();
        }
        return n;
    }

    /** 背包里是否有某类物品（按 id 后缀）。 */
    private boolean hasItem(ServerPlayer p, String suffix) {
        var inv = p.getInventory();
        int size = inv.getContainerSize();
        for (int i = 0; i < size; i++) {
            var st = inv.getItem(i);
            if (st == null || st.isEmpty()) continue;
            String id = idOf(st);
            if (id.endsWith(":" + suffix) || id.endsWith(suffix)) return true;
        }
        return false;
    }

    /** 可放置方块的总数（按 instanceof BlockItem 计，不猜具体材质）。 */
    private int countBlocks(ServerPlayer p) {
        int n = 0;
        var inv = p.getInventory();
        int size = inv.getContainerSize();
        for (int i = 0; i < size; i++) {
            var st = inv.getItem(i);
            if (st == null || st.isEmpty()) continue;
            if (st.getItem() instanceof net.minecraft.world.item.BlockItem) n += st.getCount();
        }
        return n;
    }

    /** 找到第一个可放置方块的槽位，找不到返回 -1。 */
    private int findBlockSlot(ServerPlayer p) {
        var inv = p.getInventory();
        int size = Math.min(inv.getContainerSize(), 36);   /* 只用手持区/主背包，不动盔甲槽 */
        for (int i = 0; i < size; i++) {
            var st = inv.getItem(i);
            if (st == null || st.isEmpty()) continue;
            if (st.getItem() instanceof net.minecraft.world.item.BlockItem) return i;
        }
        return -1;
    }

    /** 手上有盾吗（主手或副手）。 */
    private boolean hasShield(ServerPlayer p) {
        return p.getOffhandItem().getItem() instanceof net.minecraft.world.item.ShieldItem
                || p.getMainHandItem().getItem() instanceof net.minecraft.world.item.ShieldItem;
    }

    /**
     * 近战武器伤害**估算**（不含附魔；斧按原版单手伤害表）。
     * 只用于"该不该换武器"这种相对比较，不对外当精确值承诺。
     */
    private int meleeDamageGuess(String itemId) {
        String id = itemId.toLowerCase(Locale.ROOT);
        int slash = id.indexOf(':');
        String path = slash >= 0 ? id.substring(slash + 1) : id;
        if (path.equals("netherite_sword")) return 8;
        if (path.equals("diamond_sword")) return 7;
        if (path.equals("iron_sword")) return 6;
        if (path.equals("stone_sword")) return 5;
        if (path.equals("golden_sword") || path.equals("wooden_sword")) return 4;
        if (path.equals("netherite_axe")) return 10;
        if (path.equals("diamond_axe")) return 9;
        if (path.equals("iron_axe")) return 8;
        if (path.equals("stone_axe")) return 7;
        if (path.equals("golden_axe")) return 6;
        if (path.equals("wooden_axe")) return 6;
        if (path.equals("trident")) return 9;
        if (path.equals("mace")) return 6;
        if (path.contains("sword")) return 4;
        if (path.contains("axe")) return 6;
        return 1;   /* 空手 */
    }

    /** 手上武器的估算伤害。 */
    private int meleeDamage(ServerPlayer p) {
        return Math.max(1, meleeDamageGuess(idOf(p.getMainHandItem())));
    }

    /**
     * 背包里比手上更好的近战武器槽位（不含副手）；没有返回 -1。
     * 只在"差 2 点以上"才建议换，避免来回抖。
     */
    private int bestWeaponSlot(ServerPlayer p) {
        int current = meleeDamage(p);
        int best = current + 1;      /* 必须比手上高 2 才值得换 */
        int bestSlot = -1;
        var inv = p.getInventory();
        int size = Math.min(inv.getContainerSize(), 36);
        for (int i = 0; i < size; i++) {
            var st = inv.getItem(i);
            if (st == null || st.isEmpty()) continue;
            int dmg = meleeDamageGuess(idOf(st));
            if (dmg > best) { best = dmg; bestSlot = i; }
        }
        return bestSlot;
    }

    /**
     * 战斗地面移动的水平速度上限（格/tick）。玩家疾跑约 0.28，
     * 原来的 fp.push() 每 tick 叠加没有上限，能直接冲过 6 格围墙。
     */
    private static final double MOVE_MAX_H = 0.28;
    /** 每 tick 允许增加的水平速度，避免一 tick 从 0 到满速的“弹射”感。 */
    private static final double MOVE_ACCEL = 0.08;

    /**
     * 限速推进：只补“目标速度 − 当前速度”的差值，并把水平合速度夹在上限内。
     * 不直接 setDeltaMovement，保留击退/爆炸等外部冲量；当前速度已超上限时
     * 不再加，也不主动刹车，避免假人变霸体。
     */
    private static void pushCapped(ServerPlayer fp, double vx, double vz, double maxSpeed) {
        if (fp == null) return;
        double max = Math.max(0.0, maxSpeed);
        if (max <= 1e-9) return;
        Vec3 cur = fp.getDeltaMovement();
        double curH = Math.sqrt(cur.x * cur.x + cur.z * cur.z);
        /*
         * J1 的补充：只限制“我们加进去的速度”还不够。玩家碰撞/挤压可能在
         * 两个 tick 之间把当前水平速度顶到 0.28 以上，下一次 pushCapped
         * 看到 curH >= target 就直接 return，于是超速被保留下来。
         * 这里把“非受击、非鞘翅、非水中”的现有超速也压回上限；
         * hurtTime > 0 时不压，保留击退，避免假人变霸体。
         */
        if (curH > max + 1e-6 && fp.hurtTime <= 0 && !fp.isFallFlying() && !fp.isInWater()) {
            double scale = max / curH;
            fp.setDeltaMovement(cur.x * scale, cur.y, cur.z * scale);
            cur = fp.getDeltaMovement();
            curH = max;
        }
        double wish = Math.sqrt(vx * vx + vz * vz);
        if (wish <= 1e-9) return;
        double target = Math.min(wish, max);
        double ux = vx / wish;
        double uz = vz / wish;
        /*
         * 这里必须看“沿期望方向的分量”，不能只看合速度大小。
         * 否则当前速度正好是反方向 0.28 时，curH >= target 会直接 return，
         * 假人就会继续保持旧方向，想后撤/转身时出现“按了 S 还在往前滑”。
         */
        double curAlong = cur.x * ux + cur.z * uz;
        if (curAlong >= target - 1e-9) return;
        double add = Math.min(MOVE_ACCEL, target - curAlong);
        double nx = cur.x + ux * add;
        double nz = cur.z + uz * add;
        double nH = Math.sqrt(nx * nx + nz * nz);
        if (nH > max) {
            double denom = nH - curH;
            if (denom <= 1e-9) return;
            add *= Math.max(0.0, Math.min(1.0, (max - curH) / denom));
            nx = cur.x + ux * add;
            nz = cur.z + uz * add;
        }
        if (add > 1e-6) fp.push(nx - cur.x, 0.0, nz - cur.z);
    }

    /** 带纵向分量的限速推进：水平走 pushCapped，纵向也按加速度逼近目标。 */
    private static void pushCapped(ServerPlayer fp, double vx, double vy, double vz, double maxSpeed) {
        pushCapped(fp, vx, vz, maxSpeed);
        if (fp == null || Math.abs(vy) <= 1e-9) return;
        double curY = fp.getDeltaMovement().y;
        double addY = Math.max(-MOVE_ACCEL, Math.min(MOVE_ACCEL, vy - curY));
        if (Math.abs(addY) > 1e-6) fp.push(0.0, addY, 0.0);
    }

    /** 把当前水平速度直接压回上限（用于每个战斗 tick 开头，清掉上一 tick 的碰撞超速）。 */
    private static void capHorizontal(ServerPlayer fp, double maxSpeed) {
        if (fp == null) return;
        double max = Math.max(0.0, maxSpeed);
        if (max <= 1e-9) return;
        Vec3 cur = fp.getDeltaMovement();
        double h = Math.sqrt(cur.x * cur.x + cur.z * cur.z);
        if (h <= max + 1e-6) return;
        if (fp.hurtTime > 0 || fp.isFallFlying() || fp.isInWater()) return;
        double scale = max / h;
        fp.setDeltaMovement(cur.x * scale, cur.y, cur.z * scale);
    }

    /**
     * J2 的统一起点：身体和头一起朝向给定方向（通常是目标）。
     * 战斗里侧移/后撤时保持正面朝向目标，不再把身体扭向速度方向；
     * 行走/跟随则传入路径方向，保持“朝行进方向走”。
     */
    private static void faceDirection(ServerPlayer fp, double dx, double dz) {
        if (fp == null) return;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len <= 1e-6) return;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        fp.setYRot(yaw);
        fp.setYBodyRot(yaw);
        fp.setYHeadRot(yaw);
    }

    /** 背包里某类物品的第一个槽位（后缀匹配），找不到返回 -1。 */
    private int findSlot(ServerPlayer p, String suffix) {
        var inv = p.getInventory();
        int size = Math.min(inv.getContainerSize(), 41);
        for (int i = 0; i < size; i++) {
            var st = inv.getItem(i);
            if (st == null || st.isEmpty()) continue;
            String id = idOf(st);
            if (id.endsWith(":" + suffix) || id.endsWith(suffix)) return i;
        }
        return -1;
    }

    /**
     * 让某个背包槽"被选中"（快捷栏 0..8）。
     * 若该槽不在快捷栏，先和当前快捷栏第 1 格交换 —— 纯交换，不销毁物品。
     */
    private void selectHotbar(ServerPlayer p, int slot) {
        if (slot < 0 || slot > 8) return;
        p.getInventory().setSelectedSlot(slot);
    }

    /** 把背包里的槽位搬进快捷栏并选中（用于食物/珍珠/弓）。 */
    private int moveToHotbar(ServerPlayer p, int slot) {
        if (slot < 0) return -1;
        var inv = p.getInventory();
        if (slot <= 8) { selectHotbar(p, slot); return slot; }
        int dest = 8;
        var a = inv.getItem(slot);
        var b = inv.getItem(dest);
        inv.setItem(dest, a);
        inv.setItem(slot, b == null ? net.minecraft.world.item.ItemStack.EMPTY : b);
        selectHotbar(p, dest);
        return dest;
    }


    /* /stylefight?name=&target=&seconds=&style=
     * 按 12 轴风格参数打一场。
     *
     * ── 【2026-11-20：接入 CombatCore（v12 战斗核心执行层）】───────────────
     * 之前只有 5 个动作（ATTACK/APPROACH/RETREAT/CLIMB/BLOCK），而且战场快照是
     * 写死的：apple/totem/notch/arrow/firework/block/pearl/bowCount 全 0、
     * tps=20、flightOk=isFallFlying()（语义错：那是"正在滑翔"）、blockOk 恒 true。
     * 于是判定层里所有 EAT / PEARL_BLINK / RANGED_* / BUILD 分支永远进不去，
     * 而 ATTACK 只在 4 格内生效 —— 判定层说 6 格内可以打，执行层到 4 格才动手，
     * 中间 2 格只会"贴过去"，看起来就是"贴脸了却不掉血"。
     *
     * 现在分三层：
     *   1) CombatEngine.evaluate  → 战略（打/退/吃/盾/弓/珍珠…）
     *   2) CombatCore.chooseTactic → 战术（RUSH/TRADE/POKE/ORBIT/FORTIFY/KITE/GRIND）
     *   3) CombatCore.plan        → 微动作（满蓄力刀/保帧快刀/横移/后撤/绕圈/跳劈/
     *                               举盾/进食/张弓/珍珠/换武器/砌掩体/抢高度）
     * 三个层的输入都是同一份真实快照（背包颗数、盾、弓、鞘翅、实测 TPS）。
     * 战后把本场交换比记进 CombatCore.Learning（mc-agent/combat-learning.txt），
     * 下一场自动偏防守或偏进攻。 */
    public String styleFight(String fakeName, String targetName, int seconds, String styleParam) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        int secs = Math.max(1, Math.min(60, seconds));

        CombatEngine.StyleParams sp = CombatEngine.styleFromParam(styleParam);
        String styleName;
        if (sp == null) {
            sp = CombatEngine.randomStyle(srv.getTickCount());
            styleName = "RANDOM";
        } else {
            styleName = styleParam;
        }

        /* 战斗学习：读到上一批对局的交换比（首次为空，defenseBias 给默认值） */
        try {
            CombatCore.Learning.load(srv.getServerDirectory().toFile());
        } catch (Throwable ignored) {
        }

        final CombatEngine.StyleParams params = sp;
        final CombatCore.State state = new CombatCore.State();

        /* ---- v12 准则层（风格/兵种/战术/22 动作评分/多目标/学习/信号） ---- */
        CombatTypes.Style doctrineStyle = CombatTypes.Style.parse(styleName);
        if (doctrineStyle == null) doctrineStyle = CombatTypes.Style.SURVIVOR;
        File cfgFile = new File(srv.getServerDirectory().toFile(), "mc-agent/doctrine.properties");
        CombatDoctrine.Config doctrineCfg = CombatDoctrine.Config.defaults().attach(cfgFile);
        final CombatBrain brain = new CombatBrain(srv.getServerDirectory().toFile(), doctrineStyle, doctrineCfg);
        brain.signals.setSink((type, text) -> {
            try {
                srv.getPlayerList().broadcastSystemMessage(
                        Component.literal("[mc-agent] " + type + " · " + text), false);
            } catch (Throwable ignored) {
            }
        });

        Map<String, Integer> tacticCounts = new LinkedHashMap<>();
        Map<String, Integer> stratCounts = new LinkedHashMap<>();
        Map<String, Integer> actCounts = new LinkedHashMap<>();
        Map<String, Integer> reasonTop = new LinkedHashMap<>();
        StringBuilder trace = new StringBuilder();
        long deadline = System.currentTimeMillis() + secs * 1000L;
        int lastTick = -1;
        int hits = 0, damageTicks = 0;
        double totalDamage = 0;
        /* J1 验收：按服务端 tick 记录水平速度（getDeltaMovement），
         * 不用位置差；位置差会被跨 tick 合并放大成 0.56。 */
        double maxStep = 0, maxStepNoHurt = 0;
        String stop = null;

        /* TPS 实测：靠 tick 数与墙钟时间的比值，EMA 平滑（判定层要它，不能再写死 20） */
        double tps = 20.0;
        long tpsTick = srv.getTickCount();
        long tpsMs = System.currentTimeMillis();

        final String[] tactic = {null};
        final long[] tacticAt = {-100000L};
        final String[] doctrineTactic = {null};
        final List<CombatBrain.Directive> pending = new ArrayList<>();
        /* 工事/后勤动作的节流表：动作名 → 上次执行的 tick */
        final java.util.Map<String, Integer> fieldAt = new java.util.HashMap<>();
        final String[] dirOut = {""};
        final long[] bowStart = {-1L};
        final String[] mode = {"NONE"};       /* NONE / SHIELD / EAT / BOW：换模式时才 release */
        final int[] pearlSlot = {-1};
        final double[] selfHpRef = {fp.getHealth()};

        while (System.currentTimeMillis() < deadline) {
            int tick;
            try { tick = srv.getTickCount(); } catch (Throwable t) { break; }
            if (tick == lastTick) {
                try { Thread.sleep(5); } catch (InterruptedException ie) { break; }
                continue;
            }
            lastTick = tick;

            /* J1 验收读数：水平速度上限（不受 40ms HTTP 采样跨 tick 合并影响）。 */
            {
                var mv = fp.getDeltaMovement();
                double speed = Math.sqrt(mv.x * mv.x + mv.z * mv.z);
                if (speed > maxStep) maxStep = speed;
                if (fp.hurtTime <= 0 && speed > maxStepNoHurt) maxStepNoHurt = speed;
            }

            long nowMs = System.currentTimeMillis();
            long dT = tick - tpsTick;
            long dMs = nowMs - tpsMs;
            if (dMs >= 400 && dT >= 0) {
                double inst = dT * 1000.0 / dMs;
                tps = tps * 0.6 + Math.max(1.0, Math.min(20.0, inst)) * 0.4;
                tpsTick = tick;
                tpsMs = nowMs;
            }

            final String[] err = new String[1];
            final String[] actOut = new String[1];
            final String[] tacOut = new String[1];
            final String[] stratOut = new String[1];
            final String[] whyOut = new String[1];
            final double[] dmgOut = new double[1];
            final boolean[] hitOut = new boolean[1];
            final double[] takenOut = {0};

            final double tpsNow = tps;
            final int tickNow = tick;

            String e = call(() -> {
                ServerPlayer t = srv.getPlayerList().getPlayerByName(targetName);
                if (t == null) { err[0] = "找不到玩家 " + targetName; return; }
                if (t == fp) { err[0] = "目标就是它自己"; return; }
                if (!t.isAlive()) { err[0] = "目标已经死了"; return; }

                /* J1：每个战斗 tick 先清掉上一 tick 被碰撞/挤压顶出来的超速。 */
                capHorizontal(fp, MOVE_MAX_H);

                double d = Math.sqrt(fp.distanceToSqr(t));
                boolean los = canSee(fp, t);

                /* ---- 1) 真实战场快照 ---- */
                CombatCore.Ctx ctx = new CombatCore.Ctx();
                ctx.distance = d;
                ctx.dy = t.getY() - fp.getY();
                ctx.selfHp = fp.getHealth();
                ctx.selfMaxHp = fp.getMaxHealth();
                ctx.targetHp = t.getHealth();
                ctx.targetMaxHp = t.getMaxHealth();
                ctx.los = los;
                ctx.targetShield = t.isBlocking();
                ctx.targetAirborne = !t.onGround();
                ctx.selfAirborne = !fp.onGround();
                ctx.selfBurning = fp.isOnFire();
                ctx.selfInLava = fp.isInLava();
                ctx.inWater = fp.isInWater();
                ctx.apple = countItem(fp, "golden_apple");
                ctx.notch = countItem(fp, "enchanted_golden_apple");
                ctx.pearl = countItem(fp, "ender_pearl");
                ctx.arrow = countItem(fp, "arrow") + countItem(fp, "spectral_arrow")
                        + countItem(fp, "tipped_arrow");
                ctx.firework = countItem(fp, "firework_rocket");
                ctx.block = countBlocks(fp);
                ctx.hasShield = hasShield(fp);
                ctx.hasBow = hasItem(fp, "bow") || hasItem(fp, "crossbow");
                ctx.hasElytra = hasItem(fp, "elytra");
                ctx.hasAxe = hasItem(fp, "_axe");
                ctx.meleeDamage = meleeDamage(fp);
                int better = bestWeaponSlot(fp);
                ctx.bestWeaponDamage = better >= 0
                        ? meleeDamageGuess(idOf(fp.getInventory().getItem(better))) : -1;
                ctx.tps = tpsNow;
                ctx.tick = tickNow;
                ctx.targetWeapon = idOf(t.getMainHandItem());
                ctx.styleName = params.name;

                /* ---- 1.4) v12 准则层：世界感知 + 多目标 + 22 动作评分 + 战术 ---- */
                pending.clear();
                senseWorld(fp, t, brain.world);
                brain.setInventory(itemInfos(fp));
                CombatBrain.PlayerState bps = new CombatBrain.PlayerState(
                        fp.getX(), fp.getY(), fp.getZ(), fp.getHealth(), fp.getMaxHealth());
                bps.onFire = fp.isOnFire();
                bps.inWater = fp.isInWater();
                bps.airborne = !fp.onGround();
                bps.mainHand = idOf(fp.getMainHandItem());
                bps.alliesNear = countAllies(fp, t);
                List<CombatBrain.EnemyState> bes = new ArrayList<>();
                bes.add(new CombatBrain.EnemyState(targetName, "player",
                        t.getX(), t.getY(), t.getZ(), t.getHealth(), t.getMaxHealth(),
                        false, t.isBlocking(), !t.onGround()));
                try {
                    for (var mob : ((ServerLevel) fp.level()).getEntitiesOfClass(
                            net.minecraft.world.entity.Mob.class,
                            fp.getBoundingBox().inflate(12.0),
                            m -> m.isAlive() && m instanceof net.minecraft.world.entity.monster.Enemy)) {
                        if (bes.size() >= 5) break;
                        bes.add(new CombatBrain.EnemyState(mob.getStringUUID(), mob.getType().toString(),
                                mob.getX(), mob.getY(), mob.getZ(), mob.getHealth(), mob.getMaxHealth(),
                                false, false, !mob.onGround()));
                    }
                } catch (Throwable ignored) {
                }
                StringBuilder dbg = new StringBuilder();
                for (CombatBrain.Directive dir : brain.tick(bps, bes)) {
                    if (dir.name.equals("MICRO")) {
                        doctrineTactic[0] = dir.target;
                    } else if (!dir.name.equals("EXPLORE")) {
                        pending.add(dir);
                        if (dbg.length() > 0) dbg.append(',');
                        dbg.append(dir.name);
                    }
                }
                /* 打完仗就作废"上一场最后用的打法"，否则非战斗阶段会一直挂着它 */
                if (!brain.inCombat) doctrineTactic[0] = null;
                dirOut[0] = dbg.toString();

                /* ---- 1.5) 战略层（CombatEngine）：同一份真实快照，不做第二套读数 ---- */
                CombatEngine.BattleSnapshot snap = new CombatEngine.BattleSnapshot();
                snap.selfName = fakeName;
                snap.targetName = targetName;
                snap.selfHp = ctx.selfHp;
                snap.selfMaxHp = ctx.selfMaxHp;
                snap.targetHp = ctx.targetHp;
                snap.targetMaxHp = ctx.targetMaxHp;
                snap.distance = ctx.distance;
                snap.dy = ctx.dy;
                snap.losClear = ctx.los;
                snap.targetShield = ctx.targetShield;
                snap.targetAirborne = ctx.targetAirborne;
                snap.apple = ctx.apple;
                snap.totem = countItem(fp, "totem_of_undying");
                snap.notch = ctx.notch;
                snap.arrow = ctx.arrow;
                snap.firework = ctx.firework;
                snap.block = ctx.block;
                snap.pearl = ctx.pearl;
                snap.bowCount = countItem(fp, "bow");
                /*
                 * flightOk 以前只判「身上有鞘翅」，于是任何一场近战里，
                 * 只要给假人发了鞘翅，决策层就会挑 ELYTRA_DASH 往天上窜——
                 * 用户看到的就是「打着打着假人飘起来了」。
                 * 现在必须同时满足「开了空中许可」，默认 false 就是纯地面战。
                 */
                snap.flightOk = ctx.hasElytra && Army.airAutoOn();
                snap.archeryOk = ctx.hasBow && ctx.arrow > 0;
                snap.blockOk = ctx.hasShield || ctx.block > 0;
                snap.tps = tpsNow;
                snap.tickCount = tickNow;
                long clock = 0;
                try { clock = srv.overworld().getOverworldClockTime() % 24000L; } catch (Throwable ignored) { }
                snap.night = clock >= 13000 && clock < 23000;
                snap.rain = srv.overworld().isRaining();
                snap.cave = fp.getY() < 50;
                snap.water = ctx.inWater;
                snap.hazard = ctx.selfInLava || ctx.selfBurning;
                snap.aerial = ctx.selfAirborne;
                snap.alliesCount = 0;
                snap.enemiesCount = 1;
                snap.targetWeapon = ctx.targetWeapon;
                CombatEngine.Decision dec = CombatEngine.decide(snap, params);
                stratOut[0] = dec.name();

                /* ---- 2) 战术（每 40 tick 重新选）----
                 * 【2026-12-02 修】旧实现让准则层的 MICRO 打法（doctrineTactic）无条件覆盖
                 * CombatCore.chooseTactic：/stylefight 传 RAGE（aggression 0.96），
                 * 战术却一直是 TRADE/FORTIFY，8 种风格只剩动作打分的细微差别。
                 * 风格战必须以风格参数选战术；准则层仍照常落地工事/进食等指令。
                 */
                if (tactic[0] == null || tickNow - tacticAt[0] >= 40) {
                    tactic[0] = CombatCore.chooseTactic(ctx, params);
                    tacticAt[0] = tickNow;
                }
                tacOut[0] = tactic[0];

                /* ---- 3) 微动作规划 ----
                 * 先问当前选中的 Agent 模块；脚本返回 null / 失败时回退通用模板。
                 * 模块只产出 Action，不直接碰世界；落地仍走下面同一套真实调用。 */
                CombatCore.Action act = ModuleRegistry.INSTANCE.combatAction(ctx, bps, bes);
                if (act == null) {
                    act = CombatCore.plan(ctx, params, state, tactic[0], stratOut[0]);
                }
                actOut[0] = act.name;
                whyOut[0] = act.reason;

                double dx = t.getX() - fp.getX();
                double dz = t.getZ() - fp.getZ();
                double hd = Math.sqrt(dx * dx + dz * dz);
                double ux = hd > 1e-4 ? dx / hd : 0;
                double uz = hd > 1e-4 ? dz / hd : 0;

                /* ---- 4) 落地执行 ---- */

                /* 4.1 持械模式：只有切换模式时才 release，避免把吃到一半的苹果/拉了一半的弓取消 */
                String wantMode = act.shield ? "SHIELD" : (act.eat ? "EAT" : (act.shoot ? "BOW" : "NONE"));
                if (!wantMode.equals(mode[0])) {
                    if (fp.isUsingItem()) fp.releaseUsingItem();
                    mode[0] = wantMode;
                }

                /* 4.2 换武器：背包里有明显更好的近战武器 → 搬进快捷栏第 9 格并选中 */
                if (act.swapWeapon) {
                    int slot = bestWeaponSlot(fp);
                    if (slot >= 0) {
                        moveToHotbar(fp, slot);
                        state.lastSwap = tickNow;
                    }
                }

                /* 4.3 举盾 */
                if (act.shield && fp.isUsingItem() == false) {
                    var offIt = fp.getOffhandItem();
                    var mainIt = fp.getMainHandItem();
                    if (offIt.getItem() instanceof net.minecraft.world.item.ShieldItem) {
                        fp.startUsingItem(net.minecraft.world.InteractionHand.OFF_HAND);
                    } else if (mainIt.getItem() instanceof net.minecraft.world.item.ShieldItem) {
                        fp.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
                    } else {
                        /* 没盾：至少侧身后撤，别站着吃刀 */
                        pushCapped(fp, -ux * 0.2, -uz * 0.2, MOVE_MAX_H);
                    }
                }

                /* 4.4 进食：把金苹果/附魔金苹果搬到快捷栏并开始吃（游戏刻会自己吃完） */
                if (act.eat) {
                    String foodId = act.eatNotch ? "enchanted_golden_apple" : "golden_apple";
                    int slot = findSlot(fp, foodId);
                    if (slot < 0 && act.eatNotch) slot = findSlot(fp, "golden_apple");
                    if (slot >= 0) {
                        int hb = moveToHotbar(fp, slot);
                        if (hb >= 0) {
                            selectHotbar(fp, hb);
                            if (!fp.isUsingItem()) {
                                fp.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
                                state.eaten++;
                            }
                        }
                    }
                }

                /* 4.5 张弓：举弓蓄力，跨 tick 释放（releaseUsingItem 会触发原版射箭结算） */
                if (act.shoot) {
                    if (bowStart[0] < 0) {
                        int slot = findSlot(fp, "bow");
                        if (slot < 0) slot = findSlot(fp, "crossbow");
                        if (slot >= 0) {
                            int hb = moveToHotbar(fp, slot);
                            if (hb >= 0) {
                                selectHotbar(fp, hb);
                                fp.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
                                bowStart[0] = tickNow;
                            }
                        }
                    } else if (tickNow - bowStart[0] >= 22) {
                        fp.releaseUsingItem();
                        bowStart[0] = -1;
                        state.lastShoot = tickNow;
                    }
                } else if (bowStart[0] >= 0) {
                    fp.releaseUsingItem();
                    bowStart[0] = -1;
                }

                /* 4.6 珍珠：记下槽位，交给外层用 Carpet 命令真的"用一次" */
                if (act.throwPearl) {
                    int slot = findSlot(fp, "ender_pearl");
                    if (slot >= 0) {
                        int hb = moveToHotbar(fp, slot);
                        if (hb >= 0) { selectHotbar(fp, hb); pearlSlot[0] = hb; }
                    }
                }

                /* 4.7 砌掩体：在身前 2 格放一块方块（消耗背包里的方块） */
                if (act.build) {
                    int slot = findBlockSlot(fp);
                    if (slot >= 0) {
                        var stack = fp.getInventory().getItem(slot);
                        if (stack.getItem() instanceof net.minecraft.world.item.BlockItem bi) {
                            BlockPos at = BlockPos.containing(
                                    fp.getX() + ux * 2.0, fp.getY() + 1.0, fp.getZ() + uz * 2.0);
                            if (fp.level().getBlockState(at).isAir()) {
                                fp.level().setBlockAndUpdate(at, bi.getBlock().defaultBlockState());
                                stack.shrink(1);
                            }
                        }
                    }
                }

                /* 4.8 出手：距离/视线由打分阶段过滤过，这里只做最终复核 */
                if (act.strike) {
                    fp.lookAt(EntityAnchorArgument.Anchor.EYES, t.getEyePosition());
                    if (d <= CombatEngine.Cfg.MELEE_RANGE && los) {
                        double before = t.getHealth();
                        fp.attack(t);
                        fp.resetAttackStrengthTicker();
                        fp.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                        double dealt = Math.max(0, before - t.getHealth());
                        RewardSystem.recordDamageDealt(fp.getGameProfile().name(), dealt,
                                dealt > 0 && t.isDeadOrDying());
                        /* 只有真的掉血才算命中；无敌帧吃掉的刀不再虚增 hits。 */
                        if (dealt > 0) { state.hits++; hitOut[0] = true; }
                        dmgOut[0] = dealt;
                    } else if (!los) {
                        pushCapped(fp, ux * 0.3, uz * 0.3, MOVE_MAX_H);
                    }
                }

                /* 4.9 跳：跳劈/抢高度 */
                if (act.jump && fp.onGround()) {
                    fp.jumpFromGround();
                }

                /* 4.10 位移：mx = 前后（正=压上），mz = 侧面 */
                double wx = 0, wz = 0;
                if (act.speed > 0 && hd > 1e-4) {
                    wx = ux * act.mx + (-uz) * act.mz;
                    wz = uz * act.mx + (ux) * act.mz;
                    double n = Math.sqrt(wx * wx + wz * wz);
                    if (n > 1e-4) {
                        wx /= n;
                        wz /= n;
                        pushCapped(fp, wx * act.speed, wz * act.speed, MOVE_MAX_H);
                    }
                }

                /*
                 * 4.10.1 朝向：战斗时身体和头都锁定目标。
                 * 原来的“身体朝速度方向”会让侧移/后撤时整个身体横过来，
                 * 甚至像背对着目标平移；正常玩家是身体保持正面、用侧步/后撤走位。
                 */
                faceDirection(fp, dx, dz);

                /* 4.10.5) 准则层指令落地（爆炸物已获玩家授权，仍带友伤/自伤闸门） */
                for (CombatBrain.Directive dir : pending) {
                    String landed = applyDirective(fp, t, brain, dir, ux, uz);
                    if (!landed.isEmpty()) {
                        dirOut[0] = dirOut[0] + (dirOut[0].isEmpty() ? "" : "+") + landed;
                    }
                }

                /* 4.10.6) 工事/后勤战术真实落地（架桥/灭火/维修/医院/输送线/空投/夜哨/
                 *        制高/空袭/砌墙/挖坑/断补/伏击/焦土/水域封锁） */
                if (doctrineTactic[0] != null) {
                    String fieldLanded = applyFieldAction(fp, t, brain, doctrineTactic[0],
                            ux, uz, fieldAt, tickNow);
                    if (!fieldLanded.isEmpty()) {
                        dirOut[0] = dirOut[0] + (dirOut[0].isEmpty() ? "" : "+") + fieldLanded;
                        actCounts.merge(fieldLanded, 1, Integer::sum);
                    }
                }

                /* 4.11 自己挨了多少：用前后血量差记，作为学习样本 */
                takenOut[0] = Math.max(0, selfHpRef[0] - fp.getHealth());
                selfHpRef[0] = fp.getHealth();
                brain.noteDamageTaken(takenOut[0]);
                brain.noteDamageDealt(dmgOut[0], targetName);
                brain.noteHit(hitOut[0]);
            }, 3000);

            if (e != null) { stop = e; break; }
            if (err[0] != null) { stop = err[0]; break; }

            /* 珍珠：Carpet 命令是真"用一次"，不能嵌进 call()（会死锁主线程） */
            if (pearlSlot[0] >= 0) {
                String out = runCommandAsServer("player " + fakeName + " use once");
                if (out != null && out.startsWith(CMD_FAILED)) {
                    /* 用不出去就丢掉这个意图，下 tick 重新规划 */
                    McAgentMod.LOG.warn("[mc-agent] 珍珠投掷失败：{}", out);
                }
                pearlSlot[0] = -1;
            }

            /* 准则层要的"真用一次"（珍珠/雪球）：同样交给 Carpet，不嵌进 call() */
            int useSlot = pendingUseOnce;
            pendingUseOnce = -1;
            if (useSlot >= 0) {
                String out = runCommandAsServer("player " + fakeName + " use once");
                if (out != null && out.startsWith(CMD_FAILED)) {
                    McAgentMod.LOG.warn("[mc-agent] 准则层投掷失败：{}", out);
                }
            }

            final String a = actOut[0] == null ? "LOOK_WAIT" : actOut[0];
            actCounts.merge(a, 1, Integer::sum);
            if (tacOut[0] != null) tacticCounts.merge(tacOut[0], 1, Integer::sum);
            if (stratOut[0] != null) stratCounts.merge(stratOut[0], 1, Integer::sum);
            if (whyOut[0] != null) reasonTop.merge(whyOut[0], 1, Integer::sum);
            if (trace.length() < 400) trace.append(a).append(' ');
            if (hitOut[0]) hits++;
            if (dmgOut[0] > 0) { totalDamage += dmgOut[0]; damageTicks++; state.dealt += dmgOut[0]; }
            state.taken += takenOut[0];
        }

        /* ---- 战后：写战斗记忆 + 更新学习样本 ---- */
        String okFlag = stop == null ? "true" : "false";
        String okReason = stop;
        if (okReason == null && hits <= 0) {
            okFlag = "false";
            okReason = "在 " + secs + " 秒内没有造成任何伤害（hits=0；检查目标免疫/距离/视线）";
        }
        try {
            CombatEngine.appendBattleMemory(CombatEngine.battleMemoryLine(
                    styleName, targetName, state.ticks, totalDamage, state.taken,
                    idOf(fp.getMainHandItem()), hits, stop == null ? "ok" : stop));
            CombatEngine.logLearning(stop == null
                    ? CombatEngine.LearningEvent.STRATEGY_SUCCESS
                    : CombatEngine.LearningEvent.STRATEGY_FAILURE,
                    styleName + "/" + targetName + " dmg=" + CombatEngine.fmt(totalDamage));
        } catch (Throwable ignored) {
        }
        CombatCore.Learning.record(styleName, state);

        StringBuilder aj = new StringBuilder("{");
        for (Map.Entry<String, Integer> en : actCounts.entrySet()) {
            if (aj.length() > 1) aj.append(',');
            aj.append(Json.q(en.getKey())).append(':').append(en.getValue());
        }
        aj.append('}');

        StringBuilder tj = new StringBuilder("{");
        for (Map.Entry<String, Integer> en : tacticCounts.entrySet()) {
            if (tj.length() > 1) tj.append(',');
            tj.append(Json.q(en.getKey())).append(':').append(en.getValue());
        }
        tj.append('}');

        StringBuilder sj = new StringBuilder("{");
        for (Map.Entry<String, Integer> en : stratCounts.entrySet()) {
            if (sj.length() > 1) sj.append(',');
            sj.append(Json.q(en.getKey())).append(':').append(en.getValue());
        }
        sj.append('}');

        return Json.obj("ok", okFlag,
                "fake", Json.q(fakeName),
                "target", Json.q(targetName),
                "style", Json.q(styleName),
                "aggression", CombatEngine.fmt(sp.aggression),
                "tradeHP", CombatEngine.fmt(sp.tradeHP),
                "blockBias", CombatEngine.fmt(sp.blockBias),
                "tps", CombatEngine.fmt(tps),
                "maxStep", Json.num(maxStep),
                "maxStepNoHurt", Json.num(maxStepNoHurt),
                "maxStep", Json.num(maxStep),
                "maxStepNoHurt", Json.num(maxStepNoHurt),
                "hits", String.valueOf(hits),
                "damage", Json.num(totalDamage),
                "strikes", String.valueOf(state.strikes),
                "taken", Json.num(state.taken),
                "eaten", String.valueOf(state.eaten),
                "shields", String.valueOf(state.shields),
                "defenseBias", CombatEngine.fmt(CombatCore.Learning.defenseBias(styleName)),
                "actions", aj.toString(),
                "tactics", tj.toString(),
                "strategy", sj.toString(),
                "trace", Json.q(trace.toString().trim()),
                "seconds", String.valueOf(secs),
                "reason", Json.q(okReason == null ? "" : okReason));
    }


    /* ==================================================================== */
    /*  v12 准则层的 MC 侧适配：世界感知 / 背包快照 / 指令落地                 */
    /* ==================================================================== */

    /** 把真实世界读数填进准则层的 WorldState（准则层自己只做合成）。 */
    private void senseWorld(ServerPlayer fp, ServerPlayer t, CombatDoctrine.WorldState w) {
        ServerLevel lvl = (ServerLevel) fp.level();
        w.playerY = fp.getY();
        w.targetY = t == null ? fp.getY() : t.getY();
        w.inWater = fp.isInWater();
        w.onFire = fp.isOnFire();
        BlockPos feet = fp.blockPosition();
        w.inWeb = lvl.getBlockState(feet).is(net.minecraft.world.level.block.Blocks.COBWEB);
        w.nearWater = fluidIs(lvl, feet.below(), net.minecraft.world.level.material.Fluids.WATER)
                || fluidIs(lvl, feet, net.minecraft.world.level.material.Fluids.WATER);
        w.nearLava = false;
        w.nearFire = false;
        for (int dx = -2; dx <= 2 && !(w.nearLava && w.nearFire); dx++) {
            for (int dy = -1; dy <= 2 && !(w.nearLava && w.nearFire); dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos q = feet.offset(dx, dy, dz);
                    var st = lvl.getBlockState(q);
                    if (st.isAir()) continue;   /* 空气既不是岩浆也不是火，先跳过省掉第二次查询 */
                    if (!w.nearLava && st.getFluidState().getType() == net.minecraft.world.level.material.Fluids.LAVA) {
                        w.nearLava = true;
                    }
                    if (!w.nearFire && (st.is(net.minecraft.world.level.block.Blocks.FIRE)
                            || st.is(net.minecraft.world.level.block.Blocks.SOUL_FIRE)
                            || st.is(net.minecraft.world.level.block.Blocks.CAMPFIRE))) {
                        w.nearFire = true;
                    }
                    if (w.nearLava && w.nearFire) break;
                }
            }
        }
        w.raining = lvl.isRaining();
        w.thundering = lvl.isThundering();
        long clock = 0;
        try { clock = lvl.getOverworldClockTime() % 24000L; } catch (Throwable ignored) { }
        w.night = clock >= 13000 && clock < 23000;
        /* 真实光照：原来这里是 `w.night ? 8 : 15` 的占位值，等于告诉准则层"洞里和旷野一样亮"，
         * 于是夜袭/洞穴潜伏/火把判断全都在用假数据。LevelReader 上有 getMaxLocalRawBrightness，
         * 直接取脚下方块的实际亮度（异常时退回"夜晚 8 / 白天 15"的老值兜底）。 */
        int light = w.night ? 8 : 15;
        try { light = lvl.getMaxLocalRawBrightness(feet); } catch (Throwable ignored) { }
        w.lightLevel = light;
        w.inNetherOrEnd = lvl.dimension() == Level.NETHER || lvl.dimension() == Level.END;
        w.nearCover = hasCover(lvl, fp, t);

        double ally = 999;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p == fp || p == t) continue;
            ally = Math.min(ally, Math.sqrt(p.distanceToSqr(fp)));
        }
        w.friendlyDistance = ally;
        w.sense();
    }

    private static boolean fluidIs(ServerLevel lvl, BlockPos p, net.minecraft.world.level.material.Fluid f) {
        return lvl.getBlockState(p).getFluidState().getType() == f;
    }

    /** 12 格内的友军数量（不含自己和目标）。准则层原先拿不到这个数，"总攻/钳形/合围"永远选不出来。 */
    private int countAllies(ServerPlayer fp, ServerPlayer t) {
        int n = 0;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p == fp || p == t) continue;
            if (p.distanceToSqr(fp) <= 144.0) n++;
        }
        return n;
    }

    /** 视线方向上 2 格、眼高位置是否被实心方块挡住（等同"有掩体"）。 */
    private boolean hasCover(ServerLevel lvl, ServerPlayer fp, ServerPlayer t) {
        if (t == null) return false;
        double dx = t.getX() - fp.getX();
        double dz = t.getZ() - fp.getZ();
        double hd = Math.sqrt(dx * dx + dz * dz);
        if (hd < 1e-4) return false;
        BlockPos side = BlockPos.containing(
                fp.getX() + dx / hd * 2.0,
                fp.getEyeY(),
                fp.getZ() + dz / hd * 2.0);
        return !lvl.getBlockState(side).isAir();
    }

    /** 真实背包快照（逐槽，含数量/耐久/附魔等级），准则层据此算了 22 项评分。 */
    private List<CombatData.ItemInfo> itemInfos(ServerPlayer p) {
        List<CombatData.ItemInfo> list = new ArrayList<>();
        var inv = p.getInventory();
        int size = inv.getContainerSize();
        for (int i = 0; i < size; i++) {
            var stack = inv.getItem(i);
            if (stack.isEmpty()) continue;
            String id = idOf(stack);
            int dur = 0;
            try {
                dur = stack.isDamageableItem() ? stack.getMaxDamage() - stack.getDamageValue() : 0;
            } catch (Throwable ignored) {
            }
            int ench = 0;
            try {
                ench = stack.isEnchanted() ? 1 : 0;
            } catch (Throwable ignored) {
            }
            list.add(new CombatData.ItemInfo(id, itemKindOf(id), stack.getCount(), dur, ench,
                    CombatOps.Backpack.value(new CombatData.ItemInfo(id, itemKindOf(id), 1, dur, ench, 0)), i));
        }
        return list;
    }

    private static CombatTypes.ItemKind itemKindOf(String id) {
        if (id == null) return CombatTypes.ItemKind.MATERIAL;
        if (CombatTypes.Weapon.fromItemId(id) != null) {
            return CombatTypes.ItemKind.WEAPON;
        }
        if (id.contains("helmet") || id.contains("chestplate") || id.contains("leggings")
                || id.contains("boots") || id.contains("shield")) {
            return CombatTypes.ItemKind.ARMOR;
        }
        if (id.contains("arrow")) return CombatTypes.ItemKind.BOW_ARROW;
        if (id.contains("potion")) return CombatTypes.ItemKind.POTION;
        if (id.contains("apple") || id.contains("bread") || id.contains("cooked")
                || id.contains("beef") || id.contains("porkchop") || id.contains("mutton")
                || id.contains("chicken") || id.contains("rabbit") || id.contains("cod")
                || id.contains("salmon") || id.contains("carrot") || id.contains("potato")
                || id.contains("melon") || id.contains("cookie") || id.contains("stew")) {
            return CombatTypes.ItemKind.FOOD;
        }
        if (id.contains("end_crystal") || id.contains("tnt")
                || id.contains("respawn_anchor") || id.contains("bed")) {
            return CombatTypes.ItemKind.EXPLOSIVE;
        }
        if (id.contains("pearl") || id.contains("water_bucket") || id.contains("lava_bucket")
                || id.contains("snowball") || id.contains("egg") || id.contains("cobweb")
                || id.contains("totem") || id.contains("firework")) {
            return CombatTypes.ItemKind.UTILITY;
        }
        if (id.contains("stick") || id.contains("bone") || id.contains("rotten_flesh")
                || id.contains("string") || id.contains("seed") || id.contains("dirt")) {
            return CombatTypes.ItemKind.JUNK;
        }
        return CombatTypes.ItemKind.MATERIAL;
    }

    /**
     * 落地一条准则层指令；返回空串表示"这一 tick 没做成"（预算/守卫不通过）。
     * 爆炸类动作会被玩家授权开启后才允许；仍带三重闸门：自伤、友伤、节流。
     */
    private String applyDirective(ServerPlayer fp, ServerPlayer t, CombatBrain brain,
                                  CombatBrain.Directive d, double ux, double uz) {
        ServerLevel lvl = (ServerLevel) fp.level();
        switch (d.name) {
            case "EXPLOSIVE":
            case "PLACE_TNT":
            case "PLACE_CRYSTAL":
            case "BED_EXPLOSION": {
                if (t == null) return "";
                String itemId = d.name.equals("PLACE_CRYSTAL") ? "end_crystal"
                        : d.name.equals("BED_EXPLOSION") ? "_bed" : "tnt";
                if (findSlot(fp, itemId) < 0) return "";
                if (d.name.equals("BED_EXPLOSION") && !brain.world.inNetherOrEnd) return "";
                double d2 = fp.distanceToSqr(t);
                double selfDist = Math.sqrt(d2);
                double radius = d.name.equals("PLACE_CRYSTAL") ? 6.0 : 4.0;
                double ally = brain.world.friendlyDistance;
                if (!CombatData.Damage.blastSafe(radius, selfDist, ally, brain.cfg.friendlyFire)) return "";
                if (selfDist < radius + 1.5) return "";
                long now = System.currentTimeMillis();
                if (!brain.perf.canExplosion(now)) return "";
                double tx = t.getX(), ty = t.getY(), tz = t.getZ();
                lvl.explode(fp, tx, ty, tz, (float) radius,
                        Level.ExplosionInteraction.TNT);
                brain.perf.markExplosion(now);
                int slot = findSlot(fp, itemId);
                if (slot >= 0) fp.getInventory().getItem(slot).shrink(1);
                return d.name;
            }
            case "ENDER_PEARL": {
                int slot = findSlot(fp, "ender_pearl");
                if (slot < 0) return "";
                int hb = moveToHotbar(fp, slot);
                if (hb < 0) return "";
                selectHotbar(fp, hb);
                pendingUseOnce = hb;
                return "ENDER_PEARL";
            }
            case "SNOWBALL_INTERRUPT": {
                int slot = findSlot(fp, "snowball");
                if (slot < 0) return "";
                int hb = moveToHotbar(fp, slot);
                if (hb < 0) return "";
                selectHotbar(fp, hb);
                pendingUseOnce = hb;
                return "SNOWBALL";
            }
            case "FISHING_ROD":
            case "TRIDENT_RUSH":
            case "GLIDE_DIVE": {
                if (t == null) return "";
                if (d.name.equals("FISHING_ROD") && findSlot(fp, "fishing_rod") < 0) return "";
                if (d.name.equals("TRIDENT_RUSH") && findSlot(fp, "trident") < 0) return "";
                if (d.name.equals("GLIDE_DIVE") && findSlot(fp, "elytra") < 0) return "";
                double dx = t.getX() - fp.getX(), dz = t.getZ() - fp.getZ();
                double hd = Math.sqrt(dx * dx + dz * dz);
                if (hd < 1e-4) return "";
                double power = d.name.equals("FISHING_ROD") ? 0.30
                        : d.name.equals("TRIDENT_RUSH") ? 0.75 : 0.60;
                pushCapped(fp, dx / hd * power, d.name.equals("GLIDE_DIVE") ? -0.35 : 0.0,
                        dz / hd * power, MOVE_MAX_H);
                /* J2：冲刺/滑翔/拉杆也锁定目标，别让身体保持上一个动作的朝向。 */
                faceDirection(fp, dx, dz);
                if (d.name.equals("FISHING_ROD")) {
                    t.push(-dx / hd * 0.25, 0.15, -dz / hd * 0.25);
                }
                return d.name;
            }
            case "WATER_BUCKET":
            case "LAVA_BUCKET": {
                String item = d.name.equals("WATER_BUCKET") ? "water_bucket" : "lava_bucket";
                if (findSlot(fp, item) < 0) return "";
                if (d.name.equals("LAVA_BUCKET") && brain.world.friendlyDistance < brain.cfg.friendlyFireSafeDistance) return "";
                if (d.name.equals("LAVA_BUCKET") && t != null
                        && Math.sqrt(fp.distanceToSqr(t)) < 3.0) return "";
                BlockPos at = BlockPos.containing(fp.getX() + ux * 2.0, fp.getY(), fp.getZ() + uz * 2.0);
                if (!lvl.getBlockState(at).isAir()) return "";
                var fluid = d.name.equals("WATER_BUCKET")
                        ? net.minecraft.world.level.material.Fluids.WATER
                        : net.minecraft.world.level.material.Fluids.LAVA;
                lvl.setBlockAndUpdate(at, fluid.defaultFluidState().createLegacyBlock());
                int slot = findSlot(fp, item);
                if (slot >= 0) fp.getInventory().getItem(slot).shrink(1);
                return d.name;
            }
            case "PLACE_WEB": {
                if (findSlot(fp, "cobweb") < 0 || t == null) return "";
                BlockPos at = BlockPos.containing(t.getX(), t.getY() + 1.0, t.getZ());
                if (!lvl.getBlockState(at).isAir()) return "";
                lvl.setBlockAndUpdate(at, net.minecraft.world.level.block.Blocks.COBWEB.defaultBlockState());
                int slot = findSlot(fp, "cobweb");
                if (slot >= 0) fp.getInventory().getItem(slot).shrink(1);
                return "PLACE_WEB";
            }
            case "POTION": {
                int slot = findSlot(fp, "potion");
                if (slot < 0) return "";
                int hb = moveToHotbar(fp, slot);
                if (hb < 0) return "";
                selectHotbar(fp, hb);
                if (!fp.isUsingItem()) {
                    fp.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
                }
                return "POTION";
            }
            case "TOTEM": {
                int slot = findSlot(fp, "totem_of_undying");
                if (slot < 0) return "";
                var stack = fp.getInventory().getItem(slot);
                if (stack.isEmpty()) return "";
                /* 从背包"搬"到副手：原来只 copy 不扣，等于凭空多出一个图腾（复制道具） */
                int count = stack.getCount();
                fp.setItemInHand(net.minecraft.world.InteractionHand.OFF_HAND, stack.copyWithCount(1));
                if (count <= 1) fp.getInventory().setItem(slot, net.minecraft.world.item.ItemStack.EMPTY);
                else stack.shrink(1);
                return "TOTEM_OFFHAND";
            }
            case "SEND_SIGNAL": {
                String msg = brain.focusTarget == null ? "集火" : brain.focusTarget;
                brain.signals.emit(CombatTypes.Signal.FOCUS_FIRE, System.currentTimeMillis(), msg);
                return "SIGNAL";
            }
            case "EAT": {
                /* 原来三元表达两个分支都是 golden_apple，且找不到金苹果就什么都不做——
                 * 背包里只有面包/熟肉时"进食"这条指令等于空转。按优先级逐个找。 */
                int slot = findSlot(fp, "golden_apple");
                if (slot < 0) slot = findSlot(fp, "apple");
                if (slot < 0) slot = findSlot(fp, "bread");
                if (slot < 0) slot = findSlot(fp, "cooked_");
                if (slot < 0) return "";
                int hb = moveToHotbar(fp, slot);
                if (hb < 0) return "";
                selectHotbar(fp, hb);
                if (!fp.isUsingItem()) fp.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
                return "EAT";
            }
            case "EQUIP": {
                if (d.target == null || d.target.isEmpty()) return "";
                int slot = findSlot(fp, d.target.replace("minecraft:", ""));
                if (slot < 0) return "";
                int hb = moveToHotbar(fp, slot);
                if (hb < 0) return "";
                selectHotbar(fp, hb);
                return "EQUIP";
            }
            case "UNSTUCK": {
                double turn = 0;
                try { turn = Double.parseDouble(d.target); } catch (Throwable ignored) { }
                double nx = ux * Math.cos(turn) - uz * Math.sin(turn);
                double nz = ux * Math.sin(turn) + uz * Math.cos(turn);
                pushCapped(fp, nx * 0.35, nz * 0.35, MOVE_MAX_H);
                /* J2：脱困绕行时朝实际绕行方向，避免原地横着漂。 */
                faceDirection(fp, nx, nz);
                return "UNSTUCK";
            }
            case "BACKPACK":
                /* 原来这里直接 return ""：准则层算出来的整理动作（换武器/穿护甲/合并堆叠）
                 * 一条都没落地，等于整套背包管理是装饰。下面按 d.target 逐个真实执行，
                 * 只做"安全且可逆"的三类；DROP_* 依旧不做（删物品只允许玩家显式 /manage?drop=true）。 */
                return applyBackpackAction(fp, d.target);
            default:
                return "";
        }
    }

    /* ==================================================================== */
    /*  工事/后勤战术的真实落地                                             */
    /*                                                                      */
    /*  原来 Tactic.micro() 把 56 个战术名压成 7 个微战术，"架桥过河/灭火   */
    /*  救援/装备维修站/战地医院/弹药输送线/空投补给/夜哨轮换/抢占制高"这些 */
    /*  名字有评分、能选中，执行层却只是 FORTIFY/TRADE —— 有名字没动作。    */
    /*  下面按 FieldPlan 的判定逐条做真实方块/物品/实体操作，材料不够就    */
    /*  明确不做（返回空串），不假装执行。                                   */
    /* ==================================================================== */

    /** 同一种工事动作的最小间隔（tick）。不节流会每 tick 刷方块/刷实体。 */
    private static final int FIELD_COOLDOWN_TICKS = 20;

    private FieldPlan.Situation fieldSituation(ServerPlayer fp, ServerPlayer t, CombatBrain brain) {
        FieldPlan.Situation s = new FieldPlan.Situation();
        ServerLevel lvl = (ServerLevel) fp.level();
        s.distance = t == null ? 0 : Math.sqrt(fp.distanceToSqr(t));
        s.airborne = !fp.onGround();
        s.onGround = fp.onGround();
        s.targetBelow = t != null && t.getY() < fp.getY() - 1.0;
        long clock = 0;
        try { clock = srvClock(fp); } catch (Throwable ignored) { }
        s.night = clock >= 13000 && clock < 23000;
        s.nearFire = hasFireNear(lvl, fp, 6);
        s.arrows = countItem(fp, "arrow") + countItem(fp, "spectral_arrow")
                + countItem(fp, "tipped_arrow");
        s.goldenApples = countItem(fp, "golden_apple") + countItem(fp, "enchanted_golden_apple");
        int food = countItem(fp, "bread") + countItem(fp, "cooked_") + countItem(fp, "apple")
                + countItem(fp, "baked_potato") + countItem(fp, "carrot");
        s.lowSupplies = s.arrows < 8 || food < 2;
        s.blocks = countBlocks(fp);
        s.hasWater = findSlot(fp, "water_bucket") >= 0;
        s.hasAnvil = findSlot(fp, "anvil") >= 0;
        s.damagedGear = hasDamagedGear(fp);
        s.torches = countItem(fp, "torch");
        s.tnt = countItem(fp, "tnt");
        s.nearEnemyContainer = hasContainerNear(lvl, fp, 8);
        s.allyDistance = nearestAllyDistance(fp, t);
        s.selfHpPct = fp.getHealth() / Math.max(1.0, fp.getMaxHealth());
        s.targetStandingOnSolid = t != null && !lvl.getBlockState(
                BlockPos.containing(t.getX(), t.getY() - 0.5, t.getZ())).isAir();
        s.targetOverWater = t != null && t.isInWater();
        s.narrowGround = false;
        long now = System.currentTimeMillis();
        s.explosionAllowed = brain != null
                && brain.perf.canExplosion(now)
                && brain.world.friendlyDistance >= brain.cfg.friendlyFireSafeDistance;
        return s;
    }

    private long srvClock(ServerPlayer fp) {
        MinecraftServer s = server;
        if (s == null) return 0;
        return s.overworld().getOverworldClockTime() % 24000L;
    }

    private static boolean hasDamagedGear(ServerPlayer fp) {
        var inv = fp.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var st = inv.getItem(i);
            if (!st.isEmpty() && st.isDamageableItem() && st.getDamageValue() > 0) return true;
        }
        return false;
    }

    private static boolean hasFireNear(ServerLevel lvl, ServerPlayer fp, int r) {
        BlockPos c = fp.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-r, -2, -r), c.offset(r, 2, r))) {
            if (lvl.getBlockState(p).getBlock() == net.minecraft.world.level.block.Blocks.FIRE) return true;
        }
        return false;
    }

    private static boolean hasContainerNear(ServerLevel lvl, ServerPlayer fp, int r) {
        BlockPos c = fp.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-r, -2, -r), c.offset(r, 2, r))) {
            var b = lvl.getBlockState(p).getBlock();
            if (b == net.minecraft.world.level.block.Blocks.CHEST
                    || b == net.minecraft.world.level.block.Blocks.BARREL
                    || b == net.minecraft.world.level.block.Blocks.HOPPER) return true;
        }
        return false;
    }

    private static BlockPos findContainerNear(ServerLevel lvl, ServerPlayer fp, int r) {
        BlockPos c = fp.blockPosition();
        BlockPos best = null;
        double bd = 1e9;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-r, -2, -r), c.offset(r, 2, r))) {
            var b = lvl.getBlockState(p).getBlock();
            if (b == net.minecraft.world.level.block.Blocks.CHEST
                    || b == net.minecraft.world.level.block.Blocks.BARREL
                    || b == net.minecraft.world.level.block.Blocks.HOPPER) {
                double d = p.distToCenterSqr(fp.getX(), fp.getY(), fp.getZ());
                if (d < bd) { bd = d; best = p.immutable(); }
            }
        }
        return best;
    }

    private static double nearestAllyDistance(ServerPlayer fp, ServerPlayer target) {
        MinecraftServer s = ((ServerLevel) fp.level()).getServer();
        if (s == null) return 0;
        double best = 0;
        for (ServerPlayer p : s.getPlayerList().getPlayers()) {
            if (p == fp || p == target) continue;
            if (!p.isAlive()) continue;
            double d = Math.sqrt(fp.distanceToSqr(p));
            if (d <= 16 && (best == 0 || d < best)) best = d;
        }
        return best;
    }

    private static ServerPlayer nearestAlly(ServerPlayer fp, ServerPlayer target) {
        MinecraftServer s = ((ServerLevel) fp.level()).getServer();
        if (s == null) return null;
        ServerPlayer best = null;
        double bd = 1e9;
        for (ServerPlayer p : s.getPlayerList().getPlayers()) {
            if (p == fp || p == target) continue;
            if (!p.isAlive()) continue;
            double d = Math.sqrt(fp.distanceToSqr(p));
            if (d <= 16 && d < bd) { bd = d; best = p; }
        }
        return best;
    }

    /** 从背包里取 1 个指定物品（真实扣减）；没有则返回 EMPTY。 */
    private static net.minecraft.world.item.ItemStack takeOne(ServerPlayer fp, String suffix) {
        int slot = findSlotStatic(fp, suffix);
        if (slot < 0) return net.minecraft.world.item.ItemStack.EMPTY;
        var st = fp.getInventory().getItem(slot);
        if (st.isEmpty()) return net.minecraft.world.item.ItemStack.EMPTY;
        var out = st.copyWithCount(1);
        if (st.getCount() <= 1) fp.getInventory().setItem(slot, net.minecraft.world.item.ItemStack.EMPTY);
        else st.shrink(1);
        return out;
    }

    /** 静态版 findSlot（供静态辅助方法用，规则与原 findSlot 一致：按 id 后缀匹配）。 */
    private static int findSlotStatic(ServerPlayer fp, String suffix) {
        var inv = fp.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var st = inv.getItem(i);
            if (st.isEmpty()) continue;
            String id = idOf(st);
            if (id.isEmpty()) continue;
            if (suffix.startsWith("_") ? id.contains(suffix) : id.endsWith(suffix)) return i;
        }
        return -1;
    }

    /**
     * 执行一条工事动作。返回已落地的动作名（空串 = 没做）。
     *
     * @param lastAt 每个动作上次执行到的 tick，用于节流
     */
    private String applyFieldAction(ServerPlayer fp, ServerPlayer t, CombatBrain brain,
                                    String tactic, double ux, double uz,
                                    java.util.Map<String, Integer> lastAt, int tick) {
        FieldPlan.Plan plan = FieldPlan.choose(tactic, fieldSituation(fp, t, brain));
        if (!plan.ok()) return "";
        Integer at = lastAt.get(plan.kind.name());
        if (at != null && tick - at < FIELD_COOLDOWN_TICKS) return "";
        String landed;
        try {
            landed = execField(fp, t, brain, plan, ux, uz);
        } catch (Throwable th) {
            landed = "";
        }
        if (landed == null || landed.isEmpty()) return "";
        lastAt.put(plan.kind.name(), tick);
        return landed;
    }

    private String execField(ServerPlayer fp, ServerPlayer t, CombatBrain brain,
                             FieldPlan.Plan plan, double ux, double uz) {
        ServerLevel lvl = (ServerLevel) fp.level();
        switch (plan.kind) {
            case BRIDGE: {
                int placed = 0;
                for (int i = 1; i <= plan.repeat + 1 && placed < plan.repeat; i++) {
                    BlockPos at = BlockPos.containing(fp.getX() + ux * i, fp.getY() - 0.5,
                            fp.getZ() + uz * i);
                    var st = lvl.getBlockState(at);
                    if (!st.isAir() && st.getBlock() != net.minecraft.world.level.block.Blocks.WATER) continue;
                    if (!placeFromInventory(fp, lvl, at)) continue;
                    placed++;
                }
                return placed > 0 ? "BRIDGE" + placed : "";
            }
            case WALL: {
                int placed = 0;
                BlockPos base = BlockPos.containing(fp.getX() + ux * 2.0, fp.getY(), fp.getZ() + uz * 2.0);
                for (int dy = 1; dy >= 0 && placed < plan.repeat; dy--) {
                    BlockPos at = base.above(dy);
                    if (!lvl.getBlockState(at).isAir()) continue;
                    if (!placeFromInventory(fp, lvl, at)) continue;
                    placed++;
                }
                return placed > 0 ? "WALL" + placed : "";
            }
            case FIRE_FIGHT: {
                int out = 0;
                BlockPos c = fp.blockPosition();
                boolean water = findSlot(fp, "water_bucket") >= 0;
                for (BlockPos p : BlockPos.betweenClosed(c.offset(-5, -2, -5), c.offset(5, 2, 5))) {
                    if (out >= 3) break;
                    if (lvl.getBlockState(p).getBlock() != net.minecraft.world.level.block.Blocks.FIRE) continue;
                    BlockPos at = p.immutable();
                    if (water) {
                        lvl.setBlockAndUpdate(at, net.minecraft.world.level.block.Blocks.WATER.defaultBlockState());
                        int slot = findSlot(fp, "water_bucket");
                        if (slot >= 0) {
                            var st = fp.getInventory().getItem(slot);
                            st.shrink(1);
                            /* 倒水后原版会留下空桶，这里一并还回去，避免"桶凭空消失" */
                            giveItem(fp.getInventory(),
                                    net.minecraft.world.item.Items.BUCKET, 1);
                        }
                    } else {
                        if (!placeFromInventory(fp, lvl, at)) continue;
                    }
                    out++;
                }
                return out > 0 ? "FIRE_FIGHT" + out : "";
            }
            case REPAIR: {
                /* 1) 立铁砧（真实消耗一个铁砧物品） */
                BlockPos anvilAt = BlockPos.containing(fp.getX() + ux * 1.5, fp.getY(),
                        fp.getZ() + uz * 1.5);
                boolean anvilPlaced = false;
                if (lvl.getBlockState(anvilAt).isAir() && findSlot(fp, "anvil") >= 0) {
                    lvl.setBlockAndUpdate(anvilAt, net.minecraft.world.level.block.Blocks.ANVIL.defaultBlockState());
                    int slot = findSlot(fp, "anvil");
                    if (slot >= 0) fp.getInventory().getItem(slot).shrink(1);
                    anvilPlaced = true;
                }
                /* 2) 按原版铁砧规则合并两件同类装备（耐久相加 + 上限 5% 加成） */
                int repaired = 0;
                var inv = fp.getInventory();
                for (int i = 0; i < inv.getContainerSize() && repaired == 0; i++) {
                    var a = inv.getItem(i);
                    if (a.isEmpty() || !a.isDamageableItem() || a.getDamageValue() <= 0) continue;
                    for (int j = 0; j < inv.getContainerSize(); j++) {
                        if (j == i) continue;
                        var b = inv.getItem(j);
                        if (b.isEmpty() || !idOf(b).equals(idOf(a))) continue;
                        int max = a.getMaxDamage();
                        int remainA = Math.max(0, max - a.getDamageValue());
                        int remainB = Math.max(0, max - b.getDamageValue());
                        int total = Math.min(max, (int) (remainA + remainB + max * 0.05));
                        a.setDamageValue(max - total);
                        if (b.getCount() <= 1) inv.setItem(j, net.minecraft.world.item.ItemStack.EMPTY);
                        else b.shrink(1);
                        repaired++;
                        break;
                    }
                }
                if (repaired == 0 && !anvilPlaced) return "";
                return "REPAIR" + (anvilPlaced ? "+ANVIL" : "") + (repaired > 0 ? "+FIXED" : "");
            }
            case HOSPITAL: {
                ServerPlayer ally = nearestAlly(fp, t);
                if (ally == null) return "";
                /* 营火当救护点标记（真实方块，不治疗——原版营火不回血，别假装） */
                BlockPos cfire = BlockPos.containing(fp.getX() + 1.0, fp.getY(), fp.getZ());
                boolean cf = false;
                if (lvl.getBlockState(cfire).isAir()) {
                    lvl.setBlockAndUpdate(cfire, net.minecraft.world.level.block.Blocks.CAMPFIRE.defaultBlockState());
                    cf = true;
                }
                var stack = takeOne(fp, "golden_apple");
                if (stack.isEmpty()) stack = takeOne(fp, "enchanted_golden_apple");
                if (stack.isEmpty()) return cf ? "HOSPITAL" : "";
                var ie = new net.minecraft.world.entity.item.ItemEntity(lvl,
                        ally.getX(), ally.getY() + 1.2, ally.getZ(), stack);
                lvl.addFreshEntity(ie);
                return "HOSPITAL+AID";
            }
            case SUPPLY_LINE: {
                BlockPos at = BlockPos.containing(fp.getX() + ux * 1.5, fp.getY(), fp.getZ() + uz * 1.5);
                var chestItem = findSlot(fp, "chest");
                if (chestItem >= 0 && lvl.getBlockState(at).isAir()) {
                    lvl.setBlockAndUpdate(at, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState());
                    fp.getInventory().getItem(chestItem).shrink(1);
                } else if (lvl.getBlockState(at).getBlock() != net.minecraft.world.level.block.Blocks.CHEST) {
                    BlockPos near = findContainerNear(lvl, fp, 6);
                    if (near == null) return "";
                    at = near;
                }
                var c = containerAt(lvl, at);
                if (c == null) return "";
                int moved = 0;
                for (int pass = 0; pass < 2; pass++) {
                    String want = pass == 0 ? "arrow" : "bread";
                    for (int i = 0; i < fp.getInventory().getContainerSize() && moved < 2; i++) {
                        var st = fp.getInventory().getItem(i);
                        if (st.isEmpty() || !idOf(st).endsWith(want)) continue;
                        var give = st.copy();
                        for (int k = 0; k < c.getContainerSize(); k++) {
                            if (c.getItem(k).isEmpty()) { c.setItem(k, give); moved++; st.setCount(0); break; }
                        }
                        if (moved > 0) break;
                    }
                }
                return moved > 0 ? "SUPPLY_LINE" + moved : "";
            }
            case AIRDROP: {
                if (t == null) return "";
                int moved = 0;
                for (String want : new String[]{"arrow", "bread", "golden_apple"}) {
                    var stack = takeOne(fp, want);
                    if (stack.isEmpty()) continue;
                    var ie = new net.minecraft.world.entity.item.ItemEntity(lvl,
                            t.getX(), t.getY() + 5.0, t.getZ(), stack);
                    ie.setDeltaMovement(0.0, -0.15, 0.0);
                    lvl.addFreshEntity(ie);
                    moved++;
                }
                return moved > 0 ? "AIRDROP" + moved : "";
            }
            case NIGHT_WATCH: {
                if (t == null) return "";
                int placed = 0;
                int[][] off = {{2, 0}, {-2, 0}, {0, 2}, {0, -2}};
                for (int[] o : off) {
                    if (placed >= plan.repeat) break;
                    BlockPos at = BlockPos.containing(fp.getX() + o[0], fp.getY(), fp.getZ() + o[1]);
                    if (!lvl.getBlockState(at).isAir()) continue;
                    if (!lvl.getBlockState(at.below()).isSolid()) continue;
                    if (findSlot(fp, "torch") < 0) break;
                    lvl.setBlockAndUpdate(at, net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState());
                    int slot = findSlot(fp, "torch");
                    if (slot >= 0) fp.getInventory().getItem(slot).shrink(1);
                    placed++;
                }
                fp.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, t.getEyePosition());
                return placed > 0 ? "NIGHT_WATCH" + placed : "";
            }
            case TOWER: {
                if (fp.onGround()) {
                    fp.jumpFromGround();
                    return "";
                }
                BlockPos below = BlockPos.containing(fp.getX(), fp.getY() - 1.2, fp.getZ());
                if (!lvl.getBlockState(below).isAir()) return "";
                return placeFromInventory(fp, lvl, below) ? "TOWER" : "";
            }
            case AIRSTRIKE: {
                if (t == null || !brain.perf.canExplosion(System.currentTimeMillis())) return "";
                var tntStack = takeOne(fp, "tnt");
                if (tntStack.isEmpty()) return "";
                var primed = new net.minecraft.world.entity.item.PrimedTnt(lvl,
                        t.getX(), t.getY() + 6.0, t.getZ(), fp);
                primed.setFuse(70);
                lvl.addFreshEntity(primed);
                brain.perf.markExplosion(System.currentTimeMillis());
                return "AIRSTRIKE";
            }
            case PITFALL: {
                if (t == null) return "";
                BlockPos under = BlockPos.containing(t.getX(), t.getY() - 0.5, t.getZ());
                if (lvl.getBlockState(under).isAir()) return "";
                lvl.destroyBlock(under, true, fp, 512);
                return "PITFALL";
            }
            case CUT_SUPPLY: {
                BlockPos at = findContainerNear(lvl, fp, 8);
                if (at == null) return "";
                lvl.destroyBlock(at, true, fp, 512);
                return "CUT_SUPPLY";
            }
            case AMBUSH: {
                fp.setShiftKeyDown(true);
                if (t != null) {
                    fp.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
                            t.getEyePosition());
                }
                return "AMBUSH";
            }
            case SCORCHED: {
                if (!brain.perf.canExplosion(System.currentTimeMillis())) return "";
                BlockPos behind = BlockPos.containing(fp.getX() - ux * 2.0, fp.getY() - 0.5,
                        fp.getZ() - uz * 2.0);
                if (!lvl.getBlockState(behind).isAir()) {
                    lvl.destroyBlock(behind, true, fp, 512);
                    return "SCORCHED";
                }
                var tntStack = takeOne(fp, "tnt");
                if (tntStack.isEmpty()) return "";
                var primed = new net.minecraft.world.entity.item.PrimedTnt(lvl,
                        fp.getX() - ux * 1.5, fp.getY(), fp.getZ() - uz * 1.5, fp);
                primed.setFuse(40);
                lvl.addFreshEntity(primed);
                brain.perf.markExplosion(System.currentTimeMillis());
                return "SCORCHED+TNT";
            }
            case DENY_WATER: {
                int placed = 0;
                for (int i = 1; i <= 3; i++) {
                    BlockPos at = BlockPos.containing(fp.getX() + ux * i, fp.getY() - 0.5,
                            fp.getZ() + uz * i);
                    if (lvl.getBlockState(at).getBlock() != net.minecraft.world.level.block.Blocks.WATER) continue;
                    if (!placeFromInventory(fp, lvl, at)) continue;
                    placed++;
                }
                return placed > 0 ? "DENY_WATER" + placed : "";
            }
            default:
                return "";
        }
    }

    /** 从背包拿一块方块放到指定位置（真实扣减）。 */
    private static boolean placeFromInventory(ServerPlayer fp, ServerLevel lvl, BlockPos at) {
        int slot = -1;
        var inv = fp.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var st = inv.getItem(i);
            if (!st.isEmpty() && st.getItem() instanceof net.minecraft.world.item.BlockItem) { slot = i; break; }
        }
        if (slot < 0) return false;
        var st = inv.getItem(slot);
        if (!(st.getItem() instanceof net.minecraft.world.item.BlockItem bi)) return false;
        lvl.setBlockAndUpdate(at, bi.getBlock().defaultBlockState());
        st.shrink(1);
        return true;
    }


    /**
     * 背包整理动作落地：只做安全且可逆的三类（换武器 / 穿护甲 / 合并堆叠）。
     * 拾取由走路自然发生，丢弃只允许玩家显式触发，这里都不碰。
     */
    private String applyBackpackAction(ServerPlayer fp, String action) {
        if (action == null || action.isEmpty()) return "";
        switch (action) {
            case "SWAP_WEAPON":
            case "EMERGENCY_SWAP_WEAPON": {
                int bestSlot = -1;
                double bestDmg = -1;
                for (int i = 0; i < fp.getInventory().getContainerSize(); i++) {
                    var st = fp.getInventory().getItem(i);
                    if (st.isEmpty()) continue;
                    double dmg = meleeOf(st);
                    if (dmg > bestDmg) {
                        bestDmg = dmg;
                        bestSlot = i;
                    }
                }
                if (bestSlot < 0 || bestDmg <= 1) return "";
                int hb = moveToHotbar(fp, bestSlot);
                if (hb < 0) return "";
                selectHotbar(fp, hb);
                return action;
            }
            case "SWAP_ARMOR": {
                String[] ids = {"helmet", "chestplate", "leggings", "boots"};
                int done = 0;
                for (int i = 0; i < fp.getInventory().getContainerSize(); i++) {
                    var st = fp.getInventory().getItem(i);
                    if (st.isEmpty()) continue;
                    String path = st.getItem().toString().toLowerCase();
                    for (int k = 0; k < ids.length; k++) {
                        if (!path.contains(ids[k])) continue;
                        var slot = k == 0 ? net.minecraft.world.entity.EquipmentSlot.HEAD
                                : k == 1 ? net.minecraft.world.entity.EquipmentSlot.CHEST
                                : k == 2 ? net.minecraft.world.entity.EquipmentSlot.LEGS
                                : net.minecraft.world.entity.EquipmentSlot.FEET;
                        var worn = fp.getItemBySlot(slot);
                        if (armorTier(path) <= armorTier(worn.getItem().toString().toLowerCase())) continue;
                        fp.setItemSlot(slot, st.copyWithCount(1));
                        if (st.getCount() <= 1) fp.getInventory().setItem(i, net.minecraft.world.item.ItemStack.EMPTY);
                        else st.shrink(1);
                        done++;
                    }
                }
                return done > 0 ? "SWAP_ARMOR" : "";
            }
            case "ORGANIZE_STACKS": {
                int merged = 0;
                for (int i = 0; i < fp.getInventory().getContainerSize(); i++) {
                    var a = fp.getInventory().getItem(i);
                    if (a.isEmpty() || a.getMaxStackSize() <= 1) continue;
                    for (int j = i + 1; j < fp.getInventory().getContainerSize(); j++) {
                        var b = fp.getInventory().getItem(j);
                        if (b.isEmpty() || b.getItem() != a.getItem()
                                || b.getDamageValue() != a.getDamageValue()) continue;
                        int room = a.getMaxStackSize() - a.getCount();
                        if (room <= 0) break;
                        int move = Math.min(room, b.getCount());
                        a.grow(move);
                        if (b.getCount() - move <= 0) fp.getInventory().setItem(j, net.minecraft.world.item.ItemStack.EMPTY);
                        else b.shrink(move);
                        merged++;
                    }
                }
                return merged > 0 ? "ORGANIZE_STACKS" : "";
            }
            default:
                return "";
        }
    }

    /** 粗略近战伤害估计：按物品名分档（够用来选"该拿哪把"）。 */
    private static double meleeOf(net.minecraft.world.item.ItemStack st) {
        String p = st.getItem().toString().toLowerCase();
        if (p.contains("netherite_sword") || p.contains("netherite_axe")) return 10;
        if (p.contains("diamond_sword") || p.contains("diamond_axe")) return 9;
        if (p.contains("iron_sword") || p.contains("iron_axe")) return 8;
        if (p.contains("stone_sword") || p.contains("stone_axe")) return 7;
        if (p.contains("golden_sword") || p.contains("golden_axe")) return 6;
        if (p.contains("sword") || p.contains("axe") || p.contains("trident")) return 6;
        if (p.contains("mace")) return 8;
        return 1;
    }

    private static int armorTier(String path) {
        if (path.contains("netherite")) return 5;
        if (path.contains("diamond")) return 4;
        if (path.contains("iron")) return 3;
        if (path.contains("chainmail")) return 2;
        if (path.contains("golden") || path.contains("gold")) return 1;
        if (path.contains("leather") || path.contains("turtle")) return 1;
        return 0;
    }

    /* ==================================================================== */
    /*  准则层对外接口：/doctrine /manage /learning                          */
    /* ==================================================================== */

    /** GET /doctrine?name=&style=&target=  当前风格/兵种/战术/世界/记忆/学习快照。 */
    public String doctrine(String fakeName, String styleParam, String targetName) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        CombatTypes.Style style = CombatTypes.Style.parse(styleParam);
        if (style == null) style = CombatTypes.Style.SURVIVOR;
        File cfgFile = new File(srv.getServerDirectory().toFile(), "mc-agent/doctrine.properties");
        CombatDoctrine.Config cfg = CombatDoctrine.Config.defaults().attach(cfgFile);
        CombatBrain brain = new CombatBrain(srv.getServerDirectory().toFile(), style, cfg);

        final String[] err = new String[1];
        String e = call(() -> {
            ServerPlayer t = targetName == null || targetName.isEmpty()
                    ? null : srv.getPlayerList().getPlayerByName(targetName);
            senseWorld(fp, t, brain.world);
            brain.setInventory(itemInfos(fp));
            CombatBrain.PlayerState bps = new CombatBrain.PlayerState(
                    fp.getX(), fp.getY(), fp.getZ(), fp.getHealth(), fp.getMaxHealth());
            bps.onFire = fp.isOnFire();
            bps.inWater = fp.isInWater();
            bps.airborne = !fp.onGround();
            bps.mainHand = idOf(fp.getMainHandItem());
            bps.alliesNear = countAllies(fp, t);
            List<CombatBrain.EnemyState> bes = new ArrayList<>();
            if (t != null) {
                bes.add(new CombatBrain.EnemyState(targetName, "player",
                        t.getX(), t.getY(), t.getZ(), t.getHealth(), t.getMaxHealth(),
                        false, t.isBlocking(), !t.onGround()));
            }
            brain.tick(bps, bes);
        }, 3000);
        if (e != null) return Json.obj("ok", "false", "error", Json.q(e));
        if (err[0] != null) return Json.obj("ok", "false", "error", Json.q(err[0]));
        return Json.obj("ok", "true",
                "fake", Json.q(fakeName),
                "target", Json.q(targetName == null ? "" : targetName),
                "doctrine", brain.doctrineJson(),
                "exec", execSupportJson(brain.tactics));
    }

    /**
     * 执行层落地自检：56 条战术的 micro 是否都能在 CombatCore 拿到基权重。
     * 这是"准则层选得出 → 执行层真能出招"的运行时硬校验，缺一条即 exposed。
     */
    public String execSupportJson() {
        return execSupportJson(null);
    }

    /** 带连招绑定的版本：顺带校验"当前连招每一步的 micro 执行层都认"。 */
    public String execSupportJson(CombatDoctrine.TacticEngine eng) {
        int total = 0;
        int unsupported = 0;
        java.util.LinkedHashSet<String> micros = new java.util.LinkedHashSet<>();
        StringBuilder bad = new StringBuilder();
        for (CombatTypes.Tactic t : CombatTypes.Tactic.values()) {
            total++;
            micros.add(t.micro());
            if (!CombatCore.supportsMicro(t.micro())) {
                unsupported++;
                if (bad.length() > 0) bad.append(',');
                bad.append(Json.q(t.name() + "->" + t.micro()));
            }
        }
        StringBuilder combo = new StringBuilder();
        int comboBroken = 0;
        if (eng != null) {
            for (CombatTypes.Tactic t : eng.comboPlan()) {
                if (combo.length() > 0) combo.append(',');
                combo.append(Json.q(t.name() + "->" + t.micro()));
                if (!CombatCore.supportsMicro(t.micro())) comboBroken++;
            }
        }
        return Json.obj(
                "tactics", Integer.toString(total),
                "micros", Integer.toString(micros.size()),
                "broken", Integer.toString(unsupported),
                "brokenList", "[" + bad + "]",
                "combo", "[" + combo + "]",
                "comboBroken", Integer.toString(comboBroken),
                "ok", unsupported == 0 && micros.size() == 7 && comboBroken == 0 ? "true" : "false");
    }

    /** GET /manage?name=&drop=  （drop 默认 false；为 true 才真的丢垃圾） */
    public String manage(String fakeName, boolean drop) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));

        File cfgFile = new File(srv.getServerDirectory().toFile(), "mc-agent/doctrine.properties");
        CombatDoctrine.Config cfg = CombatDoctrine.Config.defaults().attach(cfgFile);
        CombatOps.Backpack backpack = new CombatOps.Backpack(cfg);
        List<CombatData.ItemInfo> inv = itemInfos(fp);
        List<String> actions = backpack.actions(inv, false, drop);

        int dropped = 0;
        if (drop) {
            final int[] cnt = new int[1];
            call(() -> {
                var invH = fp.getInventory();
                for (int i = 0; i < invH.getContainerSize(); i++) {
                    var st = invH.getItem(i);
                    if (st.isEmpty()) continue;
                    String id = idOf(st);
                    CombatTypes.ItemKind kind = itemKindOf(id);
                    boolean junk = kind == CombatTypes.ItemKind.JUNK;
                    if (!junk) continue;
                    fp.drop(st.copy(), false);
                    st.shrink(st.getCount());
                    cnt[0]++;
                }
            }, 3000);
            dropped = cnt[0];
        }

        StringBuilder sb = new StringBuilder("[");
        for (String a : actions) {
            if (sb.length() > 1) sb.append(',');
            sb.append(Json.q(a));
        }
        sb.append(']');
        return Json.obj("ok", "true",
                "fake", Json.q(fakeName),
                "actions", sb.toString(),
                "dropped", String.valueOf(dropped),
                "items", String.valueOf(inv.size()),
                "value", String.valueOf(brainValue(inv)));
    }

    private static int brainValue(List<CombatData.ItemInfo> inv) {
        int v = 0;
        for (CombatData.ItemInfo it : inv) v += CombatOps.Backpack.value(it);
        return v;
    }

    /** GET /learning  敌人画像 / 自身训练 / 战斗记忆摘要（从落盘目录直读）。 */
    public String learningInfo() {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        File cfgFile = new File(srv.getServerDirectory().toFile(), "mc-agent/doctrine.properties");
        CombatDoctrine.Config cfg = CombatDoctrine.Config.defaults().attach(cfgFile);
        File dir = new File(srv.getServerDirectory().toFile(), "mc-agent/doctrine");
        CombatOps.Learning learning = new CombatOps.Learning(cfg, dir);

        StringBuilder sb = new StringBuilder("{");
        sb.append("\"enemies\":").append(learning.enemies().size()).append(',');
        sb.append("\"winRate\":").append(CombatEngine.fmt(learning.winRate())).append(',');
        sb.append("\"bestWeapon\":").append(Json.q(learning.bestWeapon())).append(',');
        sb.append("\"topDeathCause\":").append(Json.q(learning.topDeathCause())).append(',');
        sb.append("\"battles\":").append(learning.self().battles).append(',');
        sb.append("\"wins\":").append(learning.self().wins).append(',');
        sb.append("\"losses\":").append(learning.self().losses).append(',');
        sb.append("\"profiles\":[");
        boolean first = true;
        for (CombatData.EnemyProfile p : learning.enemies().values()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{")
                    .append("\"id\":").append(Json.q(p.id)).append(',')
                    .append("\"encounters\":").append(p.encounters).append(',')
                    .append("\"kills\":").append(p.kills).append(',')
                    .append("\"deaths\":").append(p.deaths).append(',')
                    .append("\"threat\":").append(CombatEngine.fmt(p.threatScore())).append(',')
                    .append("\"pattern\":").append(Json.q(p.topPattern())).append(',')
                    .append("\"counter\":").append(Json.q(learning.counter(p.id)))
                    .append("}");
        }
        sb.append("],\"styleLearning\":{");
        boolean firstStyle = true;
        for (Map.Entry<String, double[]> e : CombatCore.Learning.snapshot().entrySet()) {
            if (!firstStyle) sb.append(',');
            firstStyle = false;
            double[] v = e.getValue();
            sb.append(Json.q(e.getKey())).append(":{")
                    .append("\"fights\":").append((long) v[0]).append(',')
                    .append("\"ticks\":").append((long) v[1]).append(',')
                    .append("\"dealt\":").append(CombatEngine.fmt(v[2])).append(',')
                    .append("\"taken\":").append(CombatEngine.fmt(v[3])).append(',')
                    .append("\"defenseBias\":").append(CombatEngine.fmt(CombatCore.Learning.defenseBias(e.getKey())))
                    .append('}');
        }
        sb.append("}}");
        return Json.obj("ok", "true", "learning", sb.toString(),
                "dir", Json.q(dir.getAbsolutePath()));
    }

    /* /brain?name=&target=&seconds=&model=
     * 本地模型（Ollama）驱动的战斗循环：每轮把战场状态喂给模型，模型回一个动作，立刻执行。
     * CPU 推理约 5~8 秒一次决策，所以节奏天然是"慢思考"，不是每 tick。 */
    public String brainLoop(String fakeName, String targetName, int seconds, String model) {
        MinecraftServer srv = server;
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        EntityPlayerMPFake fp = findFake(fakeName);
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有假人 " + fakeName));
        int secs = Math.max(2, Math.min(120, seconds));
        String brain = (model == null || model.isEmpty()) ? brainModel : model;

        String[] allowed = {"ATTACK", "APPROACH", "RETREAT", "CLIMB", "LOOK"};
        Map<String, Integer> counts = new LinkedHashMap<>();
        StringBuilder trace = new StringBuilder();
        long deadline = System.currentTimeMillis() + secs * 1000L;
        String err = null;
        int decisions = 0;
        int hits = 0;

        while (System.currentTimeMillis() < deadline) {
            final String[] state = new String[1];
            final String[] bad = new String[1];

            String e = call(() -> {
                ServerPlayer t = srv.getPlayerList().getPlayerByName(targetName);
                if (t == null) { bad[0] = "找不到玩家 " + targetName; return; }
                if (!t.isAlive()) { bad[0] = "目标已经死了"; return; }
                double d = Math.sqrt(fp.distanceToSqr(t));
                state[0] = "you: hp=" + f1(fp.getHealth())
                        + " y=" + f1(fp.getY())
                        + " airborne=" + (!fp.onGround())
                        + " mainHand=" + fp.getMainHandItem().getItem()
                        + " | enemy: hp=" + f1(t.getHealth())
                        + " distance=" + f1(d)
                        + " dy=" + f1(t.getY() - fp.getY())
                        + " lineOfSight=" + canSee(fp, t)
                        + " enemyMainHand=" + t.getMainHandItem().getItem();
            }, 3000);
            if (e != null) { err = e; break; }
            if (bad[0] != null) { err = bad[0]; break; }

            String act = brainAction(state[0], brain, allowed, 30);
            if (act == null) { err = "模型没有给出可用动作"; break; }
            decisions++;
            final String a = act;
            final String[] applied = new String[1];
            final boolean[] didHit = new boolean[1];

            String e2 = call(() -> {
                ServerPlayer t = srv.getPlayerList().getPlayerByName(targetName);
                if (t == null || !t.isAlive()) return;
                /* J1：brainLoop 也先清掉上一 tick 的碰撞超速。 */
                capHorizontal(fp, MOVE_MAX_H);
                double dx = t.getX() - fp.getX();
                double dz = t.getZ() - fp.getZ();
                double d = Math.sqrt(dx * dx + dz * dz);
                double ux = d > 1e-4 ? dx / d : 0;
                double uz = d > 1e-4 ? dz / d : 0;
                switch (a) {
                    case "ATTACK": {
                        fp.lookAt(EntityAnchorArgument.Anchor.EYES, t.getEyePosition());
                        if (d <= 4.5 && canSee(fp, t)) {
                            float before = t.getHealth();
                            fp.attack(t);
                            fp.resetAttackStrengthTicker();
                            fp.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                            RewardSystem.recordDamageDealt(fp.getGameProfile().name(),
                                    Math.max(0, before - t.getHealth()),
                                    before > 0 && t.isDeadOrDying());
                            applied[0] = "hit";
                            didHit[0] = true;
                        } else {
                            pushCapped(fp, ux * 0.35, uz * 0.35, MOVE_MAX_H);
                            applied[0] = "chase";
                        }
                        faceDirection(fp, dx, dz);
                        break;
                    }
                    case "APPROACH": {
                        pushCapped(fp, ux * 0.35, uz * 0.35, MOVE_MAX_H);
                        faceDirection(fp, dx, dz);
                        applied[0] = "approach";
                        break;
                    }
                    case "RETREAT": {
                        pushCapped(fp, -ux * 0.4, -uz * 0.4, MOVE_MAX_H);
                        /* 后撤时保持正面朝目标（原版按 S 后退不会把身体转过去）。 */
                        faceDirection(fp, dx, dz);
                        applied[0] = "retreat";
                        break;
                    }
                    case "CLIMB": {
                        pushCapped(fp, 0, 0.6, 0, MOVE_MAX_H);
                        faceDirection(fp, dx, dz);
                        applied[0] = "climb";
                        break;
                    }
                    default: {
                        faceDirection(fp, dx, dz);
                        applied[0] = "look";
                    }
                }
            }, 3000);
            if (e2 != null) { err = e2; break; }
            if (didHit[0]) hits++;
            counts.merge(a, 1, Integer::sum);
            trace.append(a).append(':').append(applied[0]).append("  ");
        }

        StringBuilder acts = new StringBuilder("{");
        for (Map.Entry<String, Integer> en : counts.entrySet()) {
            if (acts.length() > 1) acts.append(',');
            acts.append(Json.q(en.getKey())).append(':').append(en.getValue());
        }
        acts.append('}');

        return Json.obj("ok", err == null ? "true" : "false",
                "fake", Json.q(fakeName),
                "target", Json.q(targetName),
                "model", Json.q(brain),
                "decisions", String.valueOf(decisions),
                "hits", String.valueOf(hits),
                "actions", acts.toString(),
                "trace", Json.q(trace.toString().trim()),
                "seconds", String.valueOf(secs),
                "reason", Json.q(err == null ? "" : err));
    }

    private static String f1(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    /** 最近一次模型调用的状态：ready / warming / broken，给外行看的，不是给日志看的。 */
    static volatile String lastBrainState = "unknown";

    /** 只问模型、不动手，用来验证模型链路。 */
    public String brainAsk(String model, String question) { return brainAsk(model, question, 120); }

    /**
     * 战斗动作：配了 brain.microModel 时，小模型只负责「撤退/继续」这一个子战术，
     * 剩下的近战/接近/爬高仍由规则兜底；这样小模型判错一次也不会把整套动作带偏。
     */
    private String brainAction(String state, String model, String[] allowed, int timeoutSec) {
        if (!brainMicroModel.isEmpty() && state != null && state.contains("you: hp=")) {
            Brain.Decision d = Brain.askMicroRetreat(brainMicroModel, state,
                    Math.max(10, Math.min(timeoutSec, 30)));
            if (d != null && "RETREAT".equalsIgnoreCase(d.action)) {
                return "RETREAT";
            }
            String rule = Brain.ruleAction(state);
            if (rule != null) return rule;
        }
        return Brain.askAction(model, state, allowed, timeoutSec);
    }

    /** 同上，但超时秒数可指定：自动化想快速验「超时被标成 warming 而不是 broken」时用得上。 */
    public String brainAsk(String model, String question, int timeoutSecArg) {
        /*
         * 本地大模型第一次加载要把几 GB 权重塞进显存，30 秒经常不够，
         * 旧版把这种「冷启动超时」报成 ok:false，看起来像链路断了。
         * 现在给 120 秒，并把「是不是正好卡在超时线上」单独标出来。
         */
        final int timeoutSec = timeoutSecArg > 0 ? timeoutSecArg : 120;
        long t0 = System.currentTimeMillis();
        String[] allowed = {"ATTACK", "APPROACH", "RETREAT", "CLIMB", "LOOK"};
        String act = brainAction(question == null || question.isEmpty()
                        ? "you: hp=20.0 y=64.0 airborne=false mainHand=iron_sword | enemy: hp=20.0 distance=8.0 dy=4 lineOfSight=true enemyMainHand=iron_sword"
                        : question,
                model == null || model.isEmpty() ? brainModel : model, allowed, timeoutSec);
        long ms = System.currentTimeMillis() - t0;
        boolean cold = act == null && ms >= (timeoutSec - 2) * 1000L;
        String state = act != null ? "ready" : (cold ? "warming" : "broken");
        lastBrainState = state;
        String err = Brain.lastError();
        String hint;
        if (act != null) {
            hint = "";
        } else if (cold) {
            hint = "超时到顶：本地模型多半还在冷启动，等它加载完再调一次";
        } else if (err.contains("402") || err.contains("余额") || err.contains("insufficient")
                || err.contains("quota")) {
            hint = "模型端点余额不足/拒绝（HTTP 402）：" + err;
        } else if (err.contains("404") || err.contains("not found") || err.contains("model")) {
            hint = "模型不存在或未拉取：" + err;
        } else if (!err.isEmpty()) {
            hint = "模型调用失败：" + err;
        } else {
            hint = "没到超时就返回空：检查 brain.url / brain.model / 模型是否在 ollama list 里";
        }
        return Json.obj("ok", act == null ? "false" : "true",
                "action", Json.q(act == null ? "" : act),
                "state", Json.q(state),
                "ms", String.valueOf(ms),
                "timeoutSec", String.valueOf(timeoutSec),
                "coldStartSuspected", cold ? "true" : "false",
                /* 这一项必须走 Json.q：裸空串会拼出 "hint": 这种非法 JSON，整包都解析不了 */
                "error", Json.q(err),
                "hint", Json.q(hint));
    }

    public String fakeJson(ServerPlayer p) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("name", Json.q(p.getGameProfile().name()));
        m.put("uuid", Json.q(p.getUUID().toString()));
        m.put("x", Json.num(p.getX()));
        m.put("y", Json.num(p.getY()));
        m.put("z", Json.num(p.getZ()));
        m.put("yaw", Json.num(p.getYRot()));
        m.put("pitch", Json.num(p.getXRot()));
        m.put("health", Json.num(p.getHealth()));
        m.put("maxHealth", Json.num(p.getMaxHealth()));
        m.put("dimension", Json.q(p.level().dimension().identifier().toString()));
        m.put("gamemode", Json.q(p.gameMode() == null ? "?" : p.gameMode().getName()));
        m.put("alive", p.isAlive() ? "true" : "false");
        m.put("onGround", p.onGround() ? "true" : "false");
        m.put("sneaking", p.isShiftKeyDown() ? "true" : "false");
        m.put("sprinting", p.isSprinting() ? "true" : "false");

        /* 手上物品 */
        try {
            var main = p.getMainHandItem();
            m.put("mainHand", Json.q(main.isEmpty() ? "" : String.valueOf(main.getItem())));
            var off = p.getOffhandItem();
            m.put("offHand", Json.q(off.isEmpty() ? "" : String.valueOf(off.getItem())));
        } catch (Throwable ignored) {
        }
        /* 背包概览 */
        try {
            List<String> bag = new ArrayList<>();
            var inv = p.getInventory();
            int size = Math.min(inv.getContainerSize(), 41);
            for (int i = 0; i < size; i++) {
                var st = inv.getItem(i);
                if (st == null || st.isEmpty()) continue;
                bag.add(Json.obj("slot", String.valueOf(i), "item", Json.q(String.valueOf(st.getItem())),
                        "count", String.valueOf(st.getCount())));
            }
            m.put("inventory", Json.arr(bag));
        } catch (Throwable t) {
            m.put("inventory", "[]");
        }
        return Json.obj(m.entrySet().stream()
                .flatMap(e -> java.util.stream.Stream.of(e.getKey(), e.getValue()))
                .toArray());
    }

    public String allFakesJson() {
        List<String> list = new ArrayList<>();
        for (ServerPlayer p : fakes()) list.add(fakeJson(p));
        return Json.arr(list);
    }

    public MinecraftServer server() {
        return server;
    }

    public long lastChatAt() {
        return lastChatAt;
    }

    public String startedAt() {
        return startedAt;
    }
}
