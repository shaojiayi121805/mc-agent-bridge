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
 * 军团总控 v2。全静态：不持有服务器引用，每轮从 AgentControl 现取。
 */
final class Army {

    /* ------------------------------ 配置 ------------------------------ */
    private static volatile boolean enabled = true;
    private static volatile int fedCount = 4;
    private static volatile int squadMin = 3;
    private static volatile int squadMax = 8;
    private static volatile int tickSeconds = 5;
    private static volatile int strategySeconds = 300;
    private static volatile int fedSeconds = 120;
    private static volatile int squadSeconds = 60;
    private static volatile String localUrl = "";
    private static volatile String fedModel = "qwen3:4B";
    private static volatile String squadModel = "qwen3:4B";
    private static volatile String corpsModel = "";
    private static volatile String rolesSpec = "LOGISTICS,ASSAULT,MAIN,SPEARHEAD";
    private static volatile double engageRadius = 24;
    private static volatile int maxAttackers = 3;
    private static volatile int engageSeconds = 2;
    private static volatile boolean issueKit = true;
    /**
     * 假人是否允许自己起飞。
     * 默认 false：上一轮给全员发了鞘翅+烟花，skyLaunch 每 3 秒补一发，
     * 结果一进场地就集体飘走，看着像坏了。要空战再手动打开。
     */
    private static volatile boolean airAuto = false;
    /** 只读入口：同包的决策层要判「允不允许自己起飞」，但字段本身不开成 public。 */
    static boolean airAutoOn() { return airAuto; }
    private static volatile boolean autoObjective = true;

    /* ------------------------------ 运行态 ------------------------------ */
    private static final Object LOCK = new Object();
    private static final List<ArmyFederation> feds = new ArrayList<>();
    /** 空中诱敌的起飞冷却：每人 8 秒最多一次，避免每 tick 放烟花。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> AIR_LAUNCH_AT =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 每架 SKY_LURE 的起飞原点：空中追击不许离开原点太远，否则会追到未加载区坠毁。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, double[]> AIR_HOME =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 当前空中目标 UUID，用于统计“起飞后目标真的死了”而不是“放过箭就算赢”。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> AIR_TARGET =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final double AIR_LEASH = 48.0;
    private static volatile long airSorties = 0L;
    private static volatile long airKills = 0L;
    private static volatile Thread worker;
    private static volatile long lastStrategyAt = 0L;
    private static volatile long lastFedAt = 0L;
    private static volatile long lastSquadAt = 0L;
    private static volatile String corpsPlan = "待命";
    private static volatile ArmyObjective currentObjective = ArmyObjective.DEFEND_POINT;
    private static volatile String objectiveReason = "尚未开局";
    private static volatile String objectiveMode = "AUTO";
    private static volatile String manualObjectiveWord = "";
    private static volatile String engageTarget = null;
    private static volatile String lastError = "";
    private static volatile String lastReport = "";
    private static volatile double anchorX = Double.NaN, anchorY = 0, anchorZ = Double.NaN;
    /** 锚点 Y 是否被显式设置；没设时空中行军改用小队中心高度，避免被默认 0 拉进深坑。 */
    private static volatile boolean anchorYExplicit = false;
    private static volatile String lastTickNote = "";
    private static volatile long lastEmptyWarnAt = 0L;
    private static volatile long cycles = 0L;
    private static volatile long lastMoveCount = 0L;
    private static volatile long lastAttackCount = 0L;
    private static volatile long lastBowCount = 0L;
    private static volatile long lastSupplyCount = 0L;
    /** lastCounts 的采样时刻：这些数只在每战略轮刷新一次，别当实时计数读。 */
    private static volatile long lastCountsAt = 0L;
    /*
     * 本局累计：永不重置。
     * 上一轮快照会被误读成“一直没打”，累计数不会——0 就是真的一刀没出过。
     */
    private static volatile long totalMoveCount = 0L;
    private static volatile long totalAttackCount = 0L;
    private static volatile long totalBowCount = 0L;
    private static volatile long totalSupplyCount = 0L;
    private static volatile BattleView lastView = new BattleView();
    private static volatile long lastModelObjectiveAt = 0L;
    private static volatile ArmyObjective modelObjective = null;
    private static volatile String rosterSig = "";
    private static volatile long lastFormationSwitchAt = 0L;
    private static volatile String lastFormationKey = "";
    /** 常驻自卫：每个假人上一次真正挥拳的 tick，避免每 tick 连击。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> SELF_DEF_LAST_ATTACK =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile long lastSelfDefTick = 0L;
    private static final java.util.concurrent.ConcurrentHashMap<String, Float> LAST_FAKE_HEALTH =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 普通行走目标：不用 teleport，按 A* 路径每 tick 给一个正常步速的水平速度。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, WalkGoal> WALK_GOALS =
            new java.util.concurrent.ConcurrentHashMap<>();
    /*
     * 【2026-12-02】手动 /walk 与军团自动行军的抢占问题。
     * 军团循环每 1~2.5 秒会给编制内假人 submitWalk 回锚点/队形位；
     * 旧实现直接覆盖 WALK_GOALS，于是 /walk 刚提交就被换掉，
     * 接口却拿新目标的 WalkStatus 报 arrived —— 实测请求 (1040,1018)，
     * 返回 arrived，实际人停在 (1034.8,1010.5)。
     * 现在手动 /walk 给该假人打 65 秒标记：军团不再给它下步行指令，
     * 手动任务结束（到达/失败/超时）即解除。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> MANUAL_WALK =
            new java.util.concurrent.ConcurrentHashMap<>();

    static void markManualWalk(String name, long ttlMs) {
        if (name == null) return;
        MANUAL_WALK.put(name, System.currentTimeMillis() + Math.max(1000L, ttlMs));
    }

    static boolean manualWalkActive(String name) {
        if (name == null) return false;
        Long until = MANUAL_WALK.get(name);
        if (until == null) return false;
        if (System.currentTimeMillis() > until) {
            MANUAL_WALK.remove(name);
            return false;
        }
        return true;
    }

    static void clearManualWalk(String name) {
        if (name != null) MANUAL_WALK.remove(name);
    }
    /** 最近一次行走的结果；即使目标已移除也保留，供 /walk/status 查询。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, WalkStatus> WALK_STATUS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static final class WalkGoal {
        final double x, y, z;
        final long expire;
        final long startedAt;
        final int stepMs;                /* 0 = 正常步速；>0 = 按比例放慢（兼容旧参数） */
        java.util.List<BlockPos> path;   /* null = 尚未计算；空表 = 无路可走 */
        int idx;
        double lastX, lastZ;
        long lastProgressAt;
        int stuck;
        int repaths;
        int nodesVisited;
        String pathReason = "";
        WalkGoal(double x, double y, double z, long expire, long startedAt, int stepMs) {
            this.x = x; this.y = y; this.z = z;
            this.expire = expire; this.startedAt = startedAt;
            this.stepMs = Math.max(0, stepMs);
        }
    }

    /** 一条行走任务的可查询状态。字段都是短字符串/数值，HTTP 线程直接读。 */
    static final class WalkStatus {
        final String name;
        volatile String state = "walking";      /* walking | arrived | failed | timeout */
        volatile String reason = "";
        volatile double remaining = -1;
        volatile double tx, ty, tz;
        volatile long updatedAt = System.currentTimeMillis();
        volatile long startedAt = System.currentTimeMillis();
        volatile int pathNodes = 0;
        volatile int nodesVisited = 0;
        volatile int repaths = 0;

        WalkStatus(String name) { this.name = name; }

        String json() {
            return Json.obj("ok", "true", "name", Json.q(name),
                    "state", Json.q(state),
                    "arrived", "arrived".equals(state) ? "true" : "false",
                    "walking", "walking".equals(state) ? "true" : "false",
                    "reason", Json.q(reason),
                    "remaining", String.format(Locale.ROOT, "%.2f", remaining),
                    "target", Json.obj("x", String.valueOf(tx), "y", String.valueOf(ty),
                            "z", String.valueOf(tz)),
                    "pathNodes", String.valueOf(pathNodes),
                    "nodesVisited", String.valueOf(nodesVisited),
                    "repaths", String.valueOf(repaths),
                    "elapsedMs", String.valueOf(updatedAt - startedAt));
        }
    }

    /** 写死的战术常量（改条令就改这里）。 */
    static final double FOCUS_PRIMARY_RATIO = 0.6;
    static final double FORMATION_SWITCH_COOLDOWN_MS = 1500;
    static final double MELEE_RANGE = 3.0;
    static final double SNIPER_MIN = 6.0;
    static final double SNIPER_MAX = 16.0;
    static final double RETREAT_HP_RATIO = 0.35;

    private Army() {
    }

    /* ------------------------------ 配置读取 ------------------------------ */

    static void configure(Properties p) {
        if (p == null) return;
        enabled = bool(p, "army.enabled", true);
        fedCount = clamp(intOf(p, "army.federations", fedCount), 1, 8);
        squadMin = clamp(intOf(p, "army.squadMin", squadMin), 1, 8);
        squadMax = clamp(intOf(p, "army.squadMax", squadMax), squadMin, 12);
        tickSeconds = clamp(intOf(p, "army.tickSeconds", tickSeconds), 2, 600);
        strategySeconds = clamp(intOf(p, "army.strategySeconds", strategySeconds), 30, 3600);
        fedSeconds = clamp(intOf(p, "army.fedSeconds", fedSeconds), 20, 1800);
        squadSeconds = clamp(intOf(p, "army.squadSeconds", squadSeconds), 15, 900);
        String lu = p.getProperty("army.localUrl");
        localUrl = lu == null ? "" : lu.trim();
        String fm = p.getProperty("army.fedModel");
        if (fm != null && !fm.trim().isEmpty()) fedModel = fm.trim();
        String sm = p.getProperty("army.squadModel");
        if (sm != null && !sm.trim().isEmpty()) squadModel = sm.trim();
        String cm = p.getProperty("army.corpsModel");
        if (cm != null && !cm.trim().isEmpty()) corpsModel = cm.trim();
        else corpsModel = fedModel;
        String rs = p.getProperty("army.roles");
        if (rs != null && !rs.trim().isEmpty()) rolesSpec = rs.trim();
        engageRadius = clampD(dblOf(p, "army.engageRadius", engageRadius), 8, 64);
        maxAttackers = clamp(intOf(p, "army.maxAttackers", maxAttackers), 1, 8);
        engageSeconds = clamp(intOf(p, "army.engageSeconds", engageSeconds), 1, 10);
        issueKit = bool(p, "army.issueKit", issueKit);
        autoObjective = bool(p, "army.autoObjective", autoObjective);
        if (!autoObjective) objectiveMode = "MANUAL";

        if (enabled) startWorker();
        McAgentMod.LOG.info("[mc-agent] 军团 v2：{}（联邦 {}，小队 {}-{} 人，交战半径 {}，每轮最多 {} 人出手，模型 本地={} / 联邦={} / 小队={}）",
                enabled ? "已启用" : "未启用（默认关）", fedCount, squadMin, squadMax,
                (int) engageRadius, maxAttackers,
                localUrl.isEmpty() ? Brain.url() : localUrl, fedModel, squadModel);
    }

    /** 退出存档时把联邦/小队/总司令用到的本地模型一并卸载，避免客户端退了还占显存。 */
    static void unloadModels() {
        Brain.unloadLocalModel(fedModel);
        if (!squadModel.equals(fedModel)) Brain.unloadLocalModel(squadModel);
        if (!corpsModel.isEmpty() && !corpsModel.equals(fedModel) && !corpsModel.equals(squadModel)) {
            Brain.unloadLocalModel(corpsModel);
        }
    }

    /** 生成默认配置时插进 mcagent.properties 的那一段。 */
    static String defaultConfigLines() {
        StringBuilder sb = new StringBuilder();
        sb.append("#\n");
        sb.append("# ===== 分层军团 v2（军团 → 联邦 → 小队；真打，默认关）=====\n");
        sb.append("# 默认开启：假人进服即待命，被玩家/怪物攻击会先自卫，不等手动 enable。\n");
        sb.append("# 关着只停编队进攻，自卫反应仍由服务端 tick 常驻。\n");
        sb.append("army.enabled=true\n");
        sb.append("# 一个军团下分几个联邦（1-8）\n");
        sb.append("army.federations=4\n");
        sb.append("# 每个小队几个人（1-8；设计值 3~5，人不够自动缩）\n");
        sb.append("army.squadMin=3\n");
        sb.append("army.squadMax=8\n");
        sb.append("# 主循环间隔（秒）；有敌人时会自动压到 1.5 秒一轮\n");
        sb.append("army.tickSeconds=5\n");
        sb.append("army.strategySeconds=300\n");
        sb.append("army.fedSeconds=120\n");
        sb.append("army.squadSeconds=60\n");
        sb.append("# 交战半径（格）、每轮最多几个人真的挥刀/放箭、每人每次打几秒\n");
        sb.append("army.engageRadius=24\n");
        sb.append("army.maxAttackers=3\n");
        sb.append("army.engageSeconds=2\n");
        sb.append("# 开局补装：没有武器/盾/食物的假人，由后勤发一套基础装（关掉就完全靠 /army/supply）\n");
        sb.append("army.issueKit=true\n");
        sb.append("# 战略自动裁决；false = 只认 /army/order?objective=\n");
        sb.append("army.autoObjective=true\n");
        sb.append("# 联邦与小队的本地模型端点；留空 = 跟 brain.url 一致（本机 Ollama）\n");
        sb.append("# 支持 Ollama 原生 /api/chat，也支持 OpenAI 兼容的 /v1/chat/completions\n");
        sb.append("army.localUrl=\n");
        sb.append("army.fedModel=qwen3:4B\n");
        sb.append("army.squadModel=qwen3:4B\n");
        sb.append("# 军团总司令的模型名；留空 = 用 brain.tier 那套\n");
        sb.append("army.corpsModel=\n");
        sb.append("# 联邦职责，按顺序分；支持 LOGISTICS/ASSAULT/MAIN/SPEARHEAD，也可写中文\n");
        sb.append("army.roles=LOGISTICS,ASSAULT,MAIN,SPEARHEAD\n");
        return sb.toString();
    }

    /** UI 上那个开关：改内存 + 写回配置文件，立即生效。 */
    static synchronized String setEnabled(boolean on) {
        enabled = on;
        if (on) startWorker();
        try {
            writeConfig("army.enabled", Boolean.toString(on));
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 写 army.enabled 失败：{}", t.toString());
        }
        McAgentMod.LOG.info("[mc-agent] 军团 v2 已{}", on ? "启用" : "关闭");
        return statusJson();
    }

    static boolean isEnabled() {
        return enabled;
    }

    static void submitWalk(String name, double x, double y, double z) {
        /* 手动 /walk 生效期间，军团自动行军不得覆盖它。 */
        if (manualWalkActive(name)) return;
        submitWalkPath(name, x, y, z, null);
    }

    /**
     * 提交一条行走任务。
     * path 非 null 时按这条 A* 路径走；null 则在下一个服务器 tick 现算（tpto 这类场景）。
     */
    static void submitWalkPath(String name, double x, double y, double z,
                               java.util.List<BlockPos> path) {
        submitWalkPath(name, x, y, z, path, 0);
    }

    static void submitWalkPath(String name, double x, double y, double z,
                               java.util.List<BlockPos> path, int stepMs) {
        long now = System.currentTimeMillis();
        WalkGoal g = new WalkGoal(x, y, z, now + 60000L, now, stepMs);
        g.path = path;
        WALK_GOALS.put(name, g);
        WalkStatus st = new WalkStatus(name);
        st.tx = x; st.ty = y; st.tz = z;
        st.pathNodes = path == null ? 0 : path.size();
        WALK_STATUS.put(name, st);
    }

    /** /walk/status 用；没有记录时返回 idle。 */
    static String walkStatusJson(String name) {
        WalkStatus st = WALK_STATUS.get(name);
        if (st == null) {
            return Json.obj("ok", "true", "name", Json.q(name), "state", Json.q("idle"),
                    "arrived", "false", "walking", "false", "reason", Json.q("没有行走记录"));
        }
        return st.json();
    }

    /** /walk 同步等待后的结论：ok 只在真的到达时为 true。 */
    static String walkResultJson(String name) {
        WalkStatus st = WALK_STATUS.get(name);
        if (st == null) {
            return Json.obj("ok", "false", "name", Json.q(name), "state", Json.q("idle"),
                    "arrived", "false", "reason", Json.q("没有行走记录"));
        }
        boolean arrived = "arrived".equals(st.state);
        return Json.obj("ok", arrived ? "true" : "false",
                "name", Json.q(name),
                "state", Json.q(st.state),
                "arrived", arrived ? "true" : "false",
                "walking", "walking".equals(st.state) ? "true" : "false",
                "reason", Json.q(st.reason),
                "remaining", String.format(Locale.ROOT, "%.2f", st.remaining),
                "pathNodes", String.valueOf(st.pathNodes),
                "elapsedMs", String.valueOf(System.currentTimeMillis() - st.startedAt));
    }

    /** /walk 同步等待超时：把“还在走”这件事写清楚，别让调用方以为到了。 */
    static void noteWalkWaitTimeout(String name, long waitMs) {
        WalkStatus st = WALK_STATUS.get(name);
        if (st != null && "walking".equals(st.state)) {
            st.reason = "等待 " + waitMs + " ms 仍未到达，任务仍在走（可继续查 /walk/status）";
            st.updatedAt = System.currentTimeMillis();
        }
    }

    private static void finishWalk(String name, WalkGoal g, String state, String reason) {
        WALK_GOALS.remove(name);
        MANUAL_WALK.remove(name);
        WalkStatus st = WALK_STATUS.get(name);
        if (st != null) {
            st.state = state;
            st.reason = reason == null ? "" : reason;
            st.updatedAt = System.currentTimeMillis();
            st.nodesVisited = g.nodesVisited;
            st.repaths = g.repaths;
            if (st.remaining < 0) st.remaining = 0;
        }
    }

    /**
     * 普通行走：不调用 teleportTo，沿 A* 路径每 tick 按正常步速给水平速度并转向路径点。
     * 到了报 arrived；无路、卡住、超时都写进 WalkStatus，调用方可以问 /walk/status。
     */
    private static void tickWalkGoals(MinecraftServer srv) {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, WalkGoal> en : WALK_GOALS.entrySet()) {
            String name = en.getKey();
            WalkGoal g = en.getValue();
            EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
            WalkStatus st = WALK_STATUS.get(name);
            if (fp == null || !fp.isAlive()) {
                finishWalk(name, g, "failed", "假人不在或已死亡");
                continue;
            }
            if (now > g.expire) {
                finishWalk(name, g, "timeout", "超过 60 秒未到达");
                fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                continue;
            }
            double fdx = g.x - fp.getX(), fdz = g.z - fp.getZ();
            double finalDist = Math.sqrt(fdx * fdx + fdz * fdz);
            if (finalDist <= 1.2 && Math.abs(g.y - fp.getY()) <= 1.5) {
                finishWalk(name, g, "arrived", "已到达目标");
                fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                continue;
            }
            if (g.path == null) {
                PathFinder.Result pr = PathFinder.findDetailed(fp.level(),
                        BlockPos.containing(fp.getX(), fp.getY(), fp.getZ()),
                        new BlockPos((int) Math.floor(g.x), (int) Math.floor(g.y), (int) Math.floor(g.z)),
                        8000);
                g.path = pr.path;
                g.idx = 0;
                g.nodesVisited = pr.nodesVisited;
                g.pathReason = pr.reason;
                g.lastX = fp.getX(); g.lastZ = fp.getZ(); g.lastProgressAt = now;
                if (st != null) {
                    st.pathNodes = g.path.size();
                    st.nodesVisited = pr.nodesVisited;
                    st.repaths = g.repaths;
                }
                if ("already_there".equals(pr.reason)) {
                    finishWalk(name, g, "arrived", "已在目标位置");
                    fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                    continue;
                }
                if (g.path.isEmpty()) {
                    String why = pr.truncated
                            ? "A* 在 8000 个节点内找不到可行路径（node_limit）"
                            : "A* 找不到可行路径（" + pr.reason + "，访问 " + pr.nodesVisited + " 节点）";
                    finishWalk(name, g, "failed", why);
                    fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                    continue;
                }
            }
            /* 吃掉已经走过的路径点；如果越界（重算后路径变短）立即回到末尾并重算 */
            if (g.idx > g.path.size()) g.idx = 0;
            while (g.idx < g.path.size()) {
                BlockPos wp0 = g.path.get(g.idx);
                double wdx = wp0.getX() + 0.5 - fp.getX();
                double wdz = wp0.getZ() + 0.5 - fp.getZ();
                double wh = Math.sqrt(wdx * wdx + wdz * wdz);
                if (wh <= 0.8 && Math.abs(wp0.getY() - fp.getY()) <= 1.2) { g.idx++; continue; }
                break;
            }
            BlockPos wp = g.idx < g.path.size() ? g.path.get(g.idx) : null;
            double tx = wp != null ? wp.getX() + 0.5 : g.x;
            double tz = wp != null ? wp.getZ() + 0.5 : g.z;
            double dx = tx - fp.getX(), dz = tz - fp.getZ();
            double horiz = Math.sqrt(dx * dx + dz * dz);
            double waypointHoriz = horiz;
            float walkYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            /* 正常步行：不保留战斗/追击遗留的疾跑状态，身体和头一起转向路径点。 */
            fp.setSprinting(false);
            fp.setYRot(walkYaw);
            fp.setYBodyRot(walkYaw);
            fp.setYHeadRot(walkYaw);
            /* 只在接近需要抬高的路径点或真的被水平挡住时起跳，不再从远处提前跳 */
            boolean stepUp = wp != null && wp.getY() > fp.getY() + 0.45 && waypointHoriz <= 1.8;
            boolean blocked = fp.horizontalCollision && wp != null
                    && wp.getY() >= fp.getY() - 0.1 && waypointHoriz <= 2.4;
            if (fp.onGround() && (stepUp || blocked)) {
                fp.jumpFromGround();
            }
            /* 0.215 格/tick ≈ 原版步行速度；0.16 会被看成“疾跑却走得很慢”的异常状态。 */
            double speed = g.stepMs <= 0 ? 0.215
                    : Math.max(0.03, 0.215 * 50.0 / g.stepMs); // 兼容旧 stepMs：越大越慢，最低 0.03
            fp.setDeltaMovement(dx / Math.max(horiz, 0.001) * speed,
                    fp.getDeltaMovement().y, dz / Math.max(horiz, 0.001) * speed);

            if (st != null) {
                st.remaining = finalDist;
                st.updatedAt = now;
                st.repaths = g.repaths;
                st.nodesVisited = g.nodesVisited;
            }
            /* 每秒核对一次“真的在前进”；连续 2 秒几乎没动 → 重算一次路，再不行如实失败 */
            if (now - g.lastProgressAt >= 1000L) {
                double moved = Math.hypot(fp.getX() - g.lastX, fp.getZ() - g.lastZ);
                if (moved < 0.15) {
                    g.stuck++;
                    if (g.stuck >= 2) {
                        if (g.repaths < 3) {
                            g.repaths++;
                            g.stuck = 0;
                            g.path = null;   /* 下一 tick 重算，g.idx 在重算处归零 */
                            g.idx = 0;
                            if (st != null) st.reason = "被挡住，重算路径（第 " + g.repaths + " 次）";
                        } else {
                            finishWalk(name, g, "failed",
                                    "连续卡住未前进（已重算 " + g.repaths + " 次，原因 "
                                            + (g.pathReason == null ? "" : g.pathReason) + "）");
                            fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                            continue;
                        }
                    }
                } else {
                    g.stuck = 0;
                }
                g.lastX = fp.getX(); g.lastZ = fp.getZ(); g.lastProgressAt = now;
            }
        }
    }

    /**
     * 轻量威胁画像 + 权重决策的记忆。
     * 不调模型，只记最近位置、是否创造、垂直差、是否被地形挡住、最近被打时间；
     * 决策就是几项分数相加，服务器线程内微秒级。
     */
    static final class ThreatMemory {
        double lastX, lastY, lastZ;
        long lastSeen, lastHitUs;
        int contacts, hitsTaken, edgeHazards;
        double caution;
        boolean creative, below, unreachable;
        /* ---- 对手习惯画像（轻量学习；只记行为，不记身份） ---- */
        int swingsSeen, shieldSeen, jumpSeen, eatSeen, spearSeen;
        long lastSwingMs, lastShieldMs, lastJumpMs, lastEatMs, lastSpearMs;
        double shieldBias, jumpBias, eatBias, aggressionBias, spearBias;
        double lastRange;
        long lastRangeMs;

        void decay() {
            caution = Math.max(0.0, caution - 0.002);
            shieldBias = Math.max(0.0, shieldBias - 0.001);
            jumpBias = Math.max(0.0, jumpBias - 0.001);
            eatBias = Math.max(0.0, eatBias - 0.001);
            spearBias = Math.max(0.0, spearBias - 0.001);
        }

        String summary() {
            return String.format(Locale.ROOT,
                    "creative=%s below=%s unreachable=%s hits=%d edge=%d caution=%.2f " +
                    "swing=%d shield=%.2f jump=%.2f eat=%.2f spear=%.2f range=%.1f",
                    creative, below, unreachable, hitsTaken, edgeHazards, caution,
                    swingsSeen, shieldBias, jumpBias, eatBias, spearBias, lastRange);
        }
    }

    /** 每个攻击者一份画像；只存内存，不落盘，杀掉后由下一次接触重建。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, ThreatMemory> THREATS =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 常驻守卫的“保命/护甲/药水/爆炸/断路器/日志”小模块，全部在服务器线程内跑。 */
    static final class DuelKit {
        static final class AttackStat {
            int fails;
            long breakerUntil;
            long lastAt;
        }
        private static final Map<String, AttackStat> ATTACKS = new java.util.concurrent.ConcurrentHashMap<>();
        private static final Map<String, Long> UPKEEP_AT = new java.util.concurrent.ConcurrentHashMap<>();
        private static final Map<String, Long> JOURNAL_AT = new java.util.concurrent.ConcurrentHashMap<>();

        static boolean breakerOpen(String name) {
            AttackStat st = ATTACKS.get(name);
            return st != null && System.currentTimeMillis() < st.breakerUntil;
        }

        static boolean hasTotem(ServerPlayer p) {
            return p != null && isTotem(p.getOffhandItem());
        }

        static int breakerFails(String name) {
            AttackStat st = ATTACKS.get(name);
            return st == null ? 0 : st.fails;
        }

        /** 连续 3 刀没造成伤害（被盾/护甲/距离吃掉）→ 1.2 秒不许再送同一刀。 */
        static void recordAttack(String name, boolean dealt) {
            AttackStat st = ATTACKS.computeIfAbsent(name, k -> new AttackStat());
            st.lastAt = System.currentTimeMillis();
            if (dealt) {
                st.fails = 0;
                return;
            }
            st.fails++;
            if (st.fails >= 3) {
                st.fails = 0;
                st.breakerUntil = System.currentTimeMillis() + 1200L;
            }
        }

        private static String id(ItemStack st) {
            return st == null || st.isEmpty() ? ""
                    : String.valueOf(st.getItem()).toLowerCase(Locale.ROOT);
        }

        private static boolean isTotem(ItemStack st) {
            return id(st).contains("totem_of_undying");
        }

        private static int find(ServerPlayer p, String part) {
            var inv = p.getInventory();
            for (int i = 0; i < 36; i++) {
                if (id(inv.getItem(i)).contains(part)) return i;
            }
            return -1;
        }

        /**
         * 图腾优先于盾：残血且快捷/背包里有不死图腾时，先把副手换成图腾。
         * 不是“永远举盾”，也不是“永远带图腾”；只在保命阈值下换。
         */
        static void ensureTotem(ServerPlayer p) {
            if (p.getHealth() <= 8.0F && !isTotem(p.getOffhandItem())) {
                int slot = find(p, "totem_of_undying");
                if (slot >= 0) {
                    ItemStack st = p.getInventory().getItem(slot);
                    p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, st.copy());
                    p.getInventory().setItem(slot, ItemStack.EMPTY);
                }
            }
        }

        private static int armorScore(ItemStack st) {
            String s = id(st);
            int base;
            if (s.contains("netherite")) base = 20;
            else if (s.contains("diamond")) base = 16;
            else if (s.contains("iron")) base = 12;
            else if (s.contains("chain")) base = 8;
            else if (s.contains("golden")) base = 6;
            else if (s.contains("leather")) base = 4;
            else base = 0;
            if (base == 0) return 0;
            if (s.contains("helmet") || s.contains("chestplate")
                    || s.contains("leggings") || s.contains("boots")) {
                return base;
            }
            return 0;
        }

        /** 护甲判官：只换更硬/更完整的同类件，不把盾牌/方块当护甲。 */
        static void ensureArmor(ServerPlayer p) {
            net.minecraft.world.entity.EquipmentSlot[] slots = {
                    net.minecraft.world.entity.EquipmentSlot.HEAD,
                    net.minecraft.world.entity.EquipmentSlot.CHEST,
                    net.minecraft.world.entity.EquipmentSlot.LEGS,
                    net.minecraft.world.entity.EquipmentSlot.FEET
            };
            var inv = p.getInventory();
            for (var slot : slots) {
                int cur = armorScore(p.getItemBySlot(slot));
                int best = cur, bestSlot = -1;
                for (int i = 0; i < 36; i++) {
                    int score = armorScore(inv.getItem(i));
                    if (score > best) {
                        best = score;
                        bestSlot = i;
                    }
                }
                if (bestSlot >= 0) {
                    p.setItemSlot(slot, inv.getItem(bestSlot).copy());
                    inv.setItem(bestSlot, ItemStack.EMPTY);
                }
            }
        }

        /** 每 40 tick 整理一次副手/护甲；平常不扫背包，避免每 tick 41 格。 */
        static void upkeep(ServerPlayer p, long tick) {
            String name = p.getGameProfile().name();
            Long last = UPKEEP_AT.get(name);
            if (last != null && tick - last < 40L) return;
            UPKEEP_AT.put(name, tick);
            ensureTotem(p);
            ensureArmor(p);
        }

        /** 战斗中的药水：只有距离拉开、盾不在正面时才允许喝；否则算裸喝。 */
        static boolean drinkSafe(ServerPlayer p, double d, boolean covered) {
            if (d < 4.2 || covered) return false;
            int slot = find(p, "potion");
            if (slot < 0) return false;
            if (p.isUsingItem()) {
                if (p.getUseItem().getItem() instanceof net.minecraft.world.item.ShieldItem) {
                    p.stopUsingItem();
                }
                return p.getUseItem().has(net.minecraft.core.component.DataComponents.POTION_CONTENTS);
            }
            p.getInventory().setSelectedSlot(slot);
            p.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
            return true;
        }

        /** 长矛/三叉戟：26.2 的长矛是“相对速度动能武器”，不能按普通 3 格刀处理；重锤单独算。 */
        static boolean isSpearLike(ItemStack st) {
            String s = id(st);
            return s.contains("spear") || s.contains("trident");
        }

        static boolean spearHeld(ServerPlayer p) {
            return p != null && isSpearLike(p.getMainHandItem());
        }

        static boolean spearCharging(ServerPlayer p) {
            return spearHeld(p) && p.isUsingItem();
        }

        static boolean spearCrouched(ServerPlayer p) {
            return spearHeld(p) && p.isShiftKeyDown();
        }

        static boolean axeHeld(ServerPlayer p) {
            return p != null && id(p.getMainHandItem()).contains("axe");
        }

        static boolean maceHeld(ServerPlayer p) {
            return p != null && id(p.getMainHandItem()).contains("mace");
        }

        static boolean windChargeHeld(ServerPlayer p) {
            return p != null && id(p.getMainHandItem()).contains("wind_charge");
        }

        static boolean pearlHeld(ServerPlayer p) {
            return p != null && id(p.getMainHandItem()).contains("ender_pearl");
        }

        /** 盾被斧头破掉后，玩家会进 5 秒冷却；此时再举盾只是原地挨打。 */
        static boolean shieldDisabled(EntityPlayerMPFake fp) {
            return fp.getCooldowns().isOnCooldown(new ItemStack(net.minecraft.world.item.Items.SHIELD));
        }

        /** 26.2 长矛蓄力材质倍率；非长矛返回 0。 */
        static double spearMultiplier(ServerPlayer p) {
            String s = id(p.getMainHandItem());
            if (!s.contains("spear")) return 0.0;
            if (s.contains("netherite")) return 1.20;
            if (s.contains("diamond")) return 1.075;
            if (s.contains("iron")) return 0.95;
            if (s.contains("copper") || s.contains("stone")) return 0.82;
            if (s.contains("wood") || s.contains("gold")) return 0.70;
            return 0.95;
        }

        /**
         * 双方沿“攻击者→假人”轴的接近速度（格/秒）。
         * 长矛蓄力伤害吃这个投影：假人俯冲/对冲会把伤害抬到能秒人的档位。
         */
        static double closingSpeed(LivingEntity attacker, Entity defender) {
            Vec3 axis = new Vec3(defender.getX() - attacker.getX(),
                    defender.getY() - attacker.getY(),
                    defender.getZ() - attacker.getZ());
            if (axis.lengthSqr() < 1e-6) return 0;
            axis = axis.normalize();
            Vec3 rel = attacker.getDeltaMovement().subtract(defender.getDeltaMovement());
            return rel.dot(axis) * 20.0; // 每 tick 位移 → 格/秒
        }

        /** 仅用于防守估算：不算 Sharpness/护甲/保护，真实伤害由服务端结算。 */
        static double spearChargeDamage(ServerPlayer attacker, Entity defender) {
            double mult = spearMultiplier(attacker);
            if (mult <= 0.0) return 0.0;
            double closing = closingSpeed(attacker, defender);
            if (closing < 4.6) return 0.0;
            return Math.floor(closing * mult) + 1.0;
        }

        /** 空中遇到长矛蓄力：先拉平/后撤，禁止把俯冲速度送给对面的动能伤害。 */
        static void brakeForSpear(EntityPlayerMPFake fp, ServerPlayer attacker) {
            Vec3 away = new Vec3(fp.getX() - attacker.getX(), 0.0, fp.getZ() - attacker.getZ());
            if (away.lengthSqr() < 0.01) away = new Vec3(1.0, 0.0, 0.0);
            away = away.normalize();
            double vy = fp.getDeltaMovement().y;
            fp.setDeltaMovement(away.x * 0.28, Math.max(0.12, vy * 0.35), away.z * 0.28);
        }

        /** 重生锚已充能就是便携炸弹；原版 PVP 会拿它逼你离开掩体。 */
        static boolean anchorNear(EntityPlayerMPFake fp, double radius) {
            ServerLevel level = (ServerLevel) fp.level();
            BlockPos center = BlockPos.containing(fp.getX(), fp.getY(), fp.getZ());
            int r = (int) Math.ceil(radius);
            for (BlockPos p : BlockPos.betweenClosed(center.offset(-r, -2, -r), center.offset(r, 2, r))) {
                BlockState st = level.getBlockState(p);
                if (!st.getBlock().getDescriptionId().contains("respawn_anchor")) continue;
                try {
                    if (st.getValue(net.minecraft.world.level.block.RespawnAnchorBlock.CHARGE) > 0) {
                        return true;
                    }
                } catch (Throwable ignored) {
                    // 方块状态不含 CHARGE 时忽略，不让一次异常打断整轮自卫。
                }
            }
            return false;
        }

        /** 末影水晶单独识别：它的爆炸范围比普通 TNT 更“垂直”，要优先拉开。 */
        static boolean crystalNear(EntityPlayerMPFake fp, double radius) {            try {
                for (Entity e : ((ServerLevel) fp.level()).getEntitiesOfClass(Entity.class,
                        fp.getBoundingBox().inflate(radius))) {
                    if (e == null || !e.isAlive() || e == fp) continue;
                    if (String.valueOf(e.getType()).toLowerCase(Locale.ROOT).contains("end_crystal")) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
            return false;
        }

        /** 战斗日志：只在动作变化时写一行；文件超过 2MB 就转成 .1，不无限膨胀。 */
        static void journal(MinecraftServer srv, ServerPlayer p, LivingEntity t,
                            String action, double d, float hp, String extra) {
            if (srv == null) return;
            String name = p.getGameProfile().name();
            long now = System.currentTimeMillis();
            Long last = JOURNAL_AT.get(name + "|" + action);
            if (last != null && now - last < 1200L) return;
            JOURNAL_AT.put(name + "|" + action, now);
            try {
                File dir = new File(srv.getServerDirectory().toFile(), "mc-agent");
                if (!dir.isDirectory() && !dir.mkdirs()) return;
                File f = new File(dir, "duel-journal.tsv");
                if (f.isFile() && f.length() > 2L * 1024L * 1024L) {
                    File old = new File(dir, "duel-journal.tsv.1");
                    java.nio.file.Files.move(f.toPath(), old.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                boolean fresh = !f.isFile() || f.length() == 0L;
                String line = (fresh ? "# time\tfake\taction\ttarget\td\thp\textra\n" : "")
                        + now + "\t" + name + "\t" + action + "\t"
                        + (t == null ? "" : t.getName().getString()) + "\t"
                        + String.format(Locale.ROOT, "%.1f", d) + "\t"
                        + String.format(Locale.ROOT, "%.1f", hp) + "\t"
                        + (extra == null ? "" : extra) + "\n";
                java.nio.file.Files.writeString(f.toPath(), line,
                        java.nio.charset.StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 进攻战术调度：把真人 PVP 的“起手—命中—收招”拆成可执行状态。
     * 不用 /tp、不用 teleportTo；位移只给正常速度，落点不安全就放弃这次起手，
     * 崖边/环境危险仍交给上面的防守分支。所有战术都只对“正在打我的目标”使用。
     */
    static final class DuelOffense {
        static final class State {
            long jumpUntil, jumpStarted, maceUntil, maceStarted, spearUntil, spearStarted;
            long bowAt, counterUntil, wtapUntil, pearlAt;
            String lastTactic = "";
            int jumpTries, jumpHits, spearTries, spearHits, maceTries, maceHits, axeTries, axeHits;
            int lungeTries, lungeHits, windTries, windHits, pearlTries, pearlHits;
        }

        private static final Map<String, State> STATES = new java.util.concurrent.ConcurrentHashMap<>();

        static State state(String name) {
            return STATES.computeIfAbsent(name, k -> new State());
        }

        static String path(ItemStack st) {
            return ArmyUnit.Gear.pathOf(st);
        }

        /** 先查快捷栏，再查背包；真到要换时把背包物品和当前快捷格对调，不凭空生成。 */
        static int findSlot(ServerPlayer p, String part) {
            if (p == null || part == null || part.isEmpty()) return -1;
            var inv = p.getInventory();
            for (int i = 0; i <= 8; i++) {
                String id = path(inv.getItem(i));
                if (id.contains(part)) return i;
            }
            for (int i = 9; i < 36; i++) {
                String id = path(inv.getItem(i));
                if (id.contains(part)) return i;
            }
            return -1;
        }

        static boolean has(ServerPlayer p, String part) {
            return findSlot(p, part) >= 0;
        }

        static boolean equip(ServerPlayer p, String part) {
            int slot = findSlot(p, part);
            if (slot < 0) return false;
            if (p.isUsingItem()) p.stopUsingItem();
            if (slot > 8) {
                int hot = p.getInventory().getSelectedSlot();
                ItemStack weapon = p.getInventory().getItem(slot).copy();
                ItemStack old = p.getInventory().getItem(hot).copy();
                p.getInventory().setItem(slot, old);
                p.getInventory().setItem(hot, weapon);
                slot = hot;
            }
            p.getInventory().setSelectedSlot(slot);
            return true;
        }

        static boolean targetBlocking(LivingEntity t) {
            return t instanceof ServerPlayer sp && sp.isBlocking();
        }

        static boolean targetCreative(LivingEntity t) {
            return t instanceof ServerPlayer sp && sp.isCreative();
        }

        static Vec3 horizontal(EntityPlayerMPFake p, LivingEntity t) {
            Vec3 v = new Vec3(t.getX() - p.getX(), 0.0, t.getZ() - p.getZ());
            return v.lengthSqr() < 1e-6 ? new Vec3(0.0, 0.0, 1.0) : v.normalize();
        }

        static boolean safeStart(EntityPlayerMPFake p, Vec3 dir) {
            if (nearEdgeAny(p) || opennessAt(p, p.getX(), p.getZ()) < 0.45) return false;
            if (hazardNear(p, 2.5)) return false;
            return standableAt(p, p.getX() + dir.x * 1.2, p.getZ() + dir.z * 1.2);
        }

        static void clearJump(State s) {
            s.jumpUntil = 0;
        }

        static void clearMace(State s) {
            s.maceUntil = 0;
        }

        static void clearSpear(State s) {
            s.spearUntil = 0;
        }

        static void clearAll(State s) {
            clearJump(s);
            clearMace(s);
            clearSpear(s);
        }

        /** 普通跳劈：跳起，下落时再 hit；命中要求不冲刺、蓄力满。 */
        static boolean startJumpCrit(EntityPlayerMPFake p, LivingEntity t, long tick, double d) {
            if (!p.onGround() || d < 2.2 || d > 3.4) return false;
            if (targetBlocking(t) || targetCreative(t)) return false;
            if (p.getAttackStrengthScale(0.5F) < 0.9F) return false;
            Vec3 dir = horizontal(p, t);
            if (!safeStart(p, dir)) return false;
            if (!equip(p, "_sword")) return false;
            State s = state(p.getGameProfile().name());
            clearAll(s);
            p.setSprinting(false);
            WALK_GOALS.remove(p.getGameProfile().name());
            p.jumpFromGround();
            p.setDeltaMovement(dir.x * 0.20, p.getDeltaMovement().y, dir.z * 0.20);
            s.jumpStarted = tick;
            s.jumpUntil = tick + 14;
            s.lastTactic = "jump_crit";
            s.jumpTries++;
            return true;
        }

        /** 重锤 smash：起跳后下落命中；只对无盾目标，盾交给斧头。 */
        static boolean startMace(EntityPlayerMPFake p, LivingEntity t, long tick, double d) {
            if (!p.onGround() || d < 2.4 || d > 4.0) return false;
            if (targetBlocking(t) || targetCreative(t)) return false;
            if (!has(p, "mace")) return false;
            if (p.getAttackStrengthScale(0.5F) < 0.9F) return false;
            Vec3 dir = horizontal(p, t);
            if (!safeStart(p, dir)) return false;
            if (!equip(p, "mace")) return false;
            State s = state(p.getGameProfile().name());
            clearAll(s);
            p.setSprinting(false);
            WALK_GOALS.remove(p.getGameProfile().name());
            p.jumpFromGround();
            p.setDeltaMovement(dir.x * 0.21, p.getDeltaMovement().y, dir.z * 0.21);
            s.maceStarted = tick;
            s.maceUntil = tick + 40;
            s.lastTactic = "mace_smash";
            s.maceTries++;
            return true;
        }

        /**
         * 长矛蓄力：26.2 的动能伤害吃“接近速度”，所以不是站着戳，
         * 而是先起手蓄力、再以正常冲刺速度压上去，接近 4.6 格/秒后出矛。
         */
        static boolean startSpear(EntityPlayerMPFake p, LivingEntity t, long tick, double d) {
            if (!p.onGround() || d < 2.6 || d > 4.4) return false;
            if (targetBlocking(t) || targetCreative(t)) return false;
            if (!has(p, "_spear")) return false;
            Vec3 dir = horizontal(p, t);
            if (!safeStart(p, dir)) return false;
            if (!equip(p, "_spear")) return false;
            State s = state(p.getGameProfile().name());
            clearAll(s);
            p.setSprinting(true);
            WALK_GOALS.remove(p.getGameProfile().name());
            p.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
            s.spearStarted = tick;
            s.spearUntil = tick + 24;
            s.lastTactic = "spear_charge";
            s.spearTries++;
            return true;
        }

        /**
         * Lunge：长矛的冲刺附魔打法。和站桩蓄力区分开：从 4.4~6.2 格先蓄力，
         * 保留冲刺速度压进 4.8 格内再出矛，争取 Jab/Lunge 的额外突进。
         */
        static boolean startLunge(EntityPlayerMPFake p, LivingEntity t, long tick, double d) {
            if (!p.onGround() || d < 4.4 || d > 6.2) return false;
            if (targetBlocking(t) || targetCreative(t)) return false;
            if (!has(p, "_spear")) return false;
            Vec3 dir = horizontal(p, t);
            if (!safeStart(p, dir)) return false;
            if (!equip(p, "_spear")) return false;
            State s = state(p.getGameProfile().name());
            clearAll(s);
            p.setSprinting(true);
            WALK_GOALS.remove(p.getGameProfile().name());
            p.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
            s.spearStarted = tick;
            s.spearUntil = tick + 20;
            s.lastTactic = "lunge";
            s.lungeTries++;
            return true;
        }

        /**
         * 风弹起飞接重锤：脚下打风弹，借爆炸把自己抬起来，再按 smash 规则落下。
         * 这是真正的风弹物品使用，不是给假人直接加一个向上速度。
         */
        static boolean startWind(EntityPlayerMPFake p, LivingEntity t, long tick, double d) {
            if (!p.onGround() || d < 4.0 || d > 8.0) return false;
            if (targetBlocking(t) || targetCreative(t)) return false;
            if (!has(p, "wind_charge") || !has(p, "mace")) return false;
            if (p.getAttackStrengthScale(0.5F) < 0.9F) return false;
            Vec3 dir = horizontal(p, t);
            if (!safeStart(p, dir)) return false;
            if (!equip(p, "wind_charge")) return false;
            State s = state(p.getGameProfile().name());
            p.setXRot(88.0F);
            var result = p.gameMode.useItem(p, p.level(), p.getMainHandItem(),
                    net.minecraft.world.InteractionHand.MAIN_HAND);
            if (!result.consumesAction()) {
                equip(p, "_sword");
                return false;
            }
            clearAll(s);
            p.jumpFromGround();
            p.setDeltaMovement(dir.x * 0.12, 0.62, dir.z * 0.12);
            if (!equip(p, "mace")) return false;
            s.maceStarted = tick;
            s.maceUntil = tick + 40;
            s.lastTactic = "wind_mace";
            s.windTries++;
            return true;
        }

        /** 珍珠绕后：从 6~14 格把珍珠丢到目标脚后，落地后从侧后接刀。 */
        static boolean throwPearl(EntityPlayerMPFake p, LivingEntity t, long tick, double d) {
            if (d < 6.0 || d > 14.0) return false;
            if (targetBlocking(t) || targetCreative(t)) return false;
            if (!has(p, "ender_pearl")) return false;
            State s = state(p.getGameProfile().name());
            long now = System.currentTimeMillis();
            if (now - s.pearlAt < 4500L) return false;
            if (!equip(p, "ender_pearl")) return false;
            p.setXRot(0.0F);
            var result = p.gameMode.useItem(p, p.level(), p.getMainHandItem(),
                    net.minecraft.world.InteractionHand.MAIN_HAND);
            if (!result.consumesAction()) {
                equip(p, "_sword");
                return false;
            }
            s.pearlAt = now;
            s.pearlTries++;
            s.lastTactic = "pearl_flank";
            return true;
        }


        /** 斧破盾：只砍正在举盾的目标；砍完立刻换回剑，避免拿慢斧继续拼。 */
        static boolean tryAxeBreak(EntityPlayerMPFake p, LivingEntity t, long tick, double d) {
            if (d > 3.2 || !targetBlocking(t) || !has(p, "_axe")) return false;
            if (!duelAttackReady(p, t, true)) return false;
            if (!equip(p, "_axe")) return false;
            State s = state(p.getGameProfile().name());
            float before = t.getHealth();
            duelAttack(p, t);
            boolean hit = t.getHealth() < before - 0.01F || t.isDeadOrDying();
            s.axeTries++;
            if (hit) s.axeHits++;
            s.lastTactic = "axe_break";
            equip(p, "_sword");
            DuelKit.journal(p.level().getServer(), p, t, "斧破盾", d, p.getHealth(),
                    "tactic=axe_break hit=" + hit);
            return true;
        }

        /** 盾反：挡完这一刀后，在对手收招的窗口还手。 */
        static void markCounter(EntityPlayerMPFake p, long tick) {
            State s = state(p.getGameProfile().name());
            s.counterUntil = tick + 12;
        }

        static boolean tryCounter(EntityPlayerMPFake p, LivingEntity t, long tick, double d) {
            State s = state(p.getGameProfile().name());
            if (s.counterUntil <= tick || d > 3.2 || targetBlocking(t)) return false;
            if (!duelAttackReady(p, t, false)) return false;
            s.counterUntil = 0;
            s.lastTactic = "shield_counter";
            duelAttack(p, t);
            return true;
        }

        /** 远程压制：有弓有箭、距离够远时射一箭；近战分支不抢它的窗口。 */
        static boolean bowPressure(EntityPlayerMPFake p, LivingEntity t, long tick, double d, boolean los) {
            if (!los || d < 5.0 || d > 16.0 || targetBlocking(t) || targetCreative(t)) return false;
            if (!has(p, "bow")) return false;
            State s = state(p.getGameProfile().name());
            long now = System.currentTimeMillis();
            if (now - s.bowAt < 2200L) return false;
            s.bowAt = now;
            boolean fired = bowShot(p.getGameProfile().name(), t.getUUID().toString());
            if (fired) s.lastTactic = "bow_pressure";
            return fired;
        }

        /** Sprint 起手：3.2–4.6 格之间重新起冲刺，下一刀带击退。 */
        static boolean startSprint(EntityPlayerMPFake p, LivingEntity t, long tick, double d) {
            if (!p.onGround() || d < 3.2 || d > 4.6 || targetBlocking(t)) return false;
            if (p.isUsingItem()) return false;
            State s = state(p.getGameProfile().name());
            p.setSprinting(true);
            s.wtapUntil = tick + 8;
            s.lastTactic = "sprint_wtap";
            return true;
        }

        /**
         * 每个 tick 推进已经起手的战术；返回 null 表示这次战术结束/放弃，
         * 交回外层防守分支重新裁决。返回动作名表示本 tick 仍由战术接管。
         */
        static String tickOngoing(EntityPlayerMPFake p, LivingEntity t, long tick) {
            State s = state(p.getGameProfile().name());
            double d = p.distanceTo(t);
            if (targetCreative(t) || hazardNear(p, 2.5)
                    || (p.onGround() && (nearEdgeAny(p)
                        || opennessAt(p, p.getX(), p.getZ()) < 0.45))) {
                clearAll(s);
                if (p.isUsingItem()) p.stopUsingItem();
                p.setSprinting(false);
                return null;
            }

            if (s.maceUntil > 0 && tick <= s.maceUntil) {
                if (p.getDeltaMovement().y < -0.02 && !p.onGround() && d <= 3.3
                        && !targetBlocking(t)
                        && !DuelKit.breakerOpen(p.getGameProfile().name())) {
                    float before = t.getHealth();
                    duelAttack(p, t);
                    boolean hit = t.getHealth() < before - 0.01F || t.isDeadOrDying();
                    s.maceHits += hit ? 1 : 0;
                    clearMace(s);
                    equip(p, "_sword");
                    return hit ? "重锤砸击/命中" : "重锤砸击/落空";
                }
                if (p.onGround() && tick > s.maceStarted + 6) {
                    clearMace(s);
                    equip(p, "_sword");
                    return null;
                }
                return "重锤起跳/下落";
            }
            if (s.spearUntil > 0 && tick <= s.spearUntil) {
                boolean lunge = "lunge".equals(s.lastTactic);
                if (!p.isUsingItem()) {
                    clearSpear(s);
                    p.setSprinting(false);
                    equip(p, "_sword");
                    return null;
                }
                Vec3 dir = horizontal(p, t);
                double speed = d > 3.4 ? 0.26 : (d < 1.9 ? -0.10 : 0.18);
                if (!standableAt(p, p.getX() + dir.x * 0.7, p.getZ() + dir.z * 0.7)) {
                    p.stopUsingItem();
                    clearSpear(s);
                    p.setSprinting(false);
                    equip(p, "_sword");
                    return null;
                }
                p.setDeltaMovement(dir.x * speed, p.getDeltaMovement().y, dir.z * speed);
                double closing = DuelKit.closingSpeed(p, t);
                if (tick - s.spearStarted >= 4 && d >= 1.9 && d <= 4.6 && closing >= 4.4) {
                    p.stopUsingItem();
                    p.setSprinting(true);
                    float before = t.getHealth();
                    duelAttack(p, t);
                    boolean hit = t.getHealth() < before - 0.01F || t.isDeadOrDying();
                    if (lunge) s.lungeHits += hit ? 1 : 0;
                    else s.spearHits += hit ? 1 : 0;
                    clearSpear(s);
                    p.setSprinting(false);
                    equip(p, "_sword");
                    return hit ? (lunge ? "Lunge/命中" : "长矛蓄力/命中")
                            : (lunge ? "Lunge/落空" : "长矛蓄力/落空");
                }
                return lunge ? "Lunge/突进" : "长矛蓄力/突进";
            }
            if (s.jumpUntil > 0 && tick <= s.jumpUntil) {
                if (!p.onGround() && p.getDeltaMovement().y < -0.02 && d <= 3.4
                        && !targetBlocking(t) && duelAttackReady(p, t, false)) {
                    float before = t.getHealth();
                    duelAttack(p, t);
                    boolean hit = t.getHealth() < before - 0.01F || t.isDeadOrDying();
                    s.jumpHits += hit ? 1 : 0;
                    clearJump(s);
                    equip(p, "_sword");
                    return hit ? "跳劈暴击/命中" : "跳劈暴击/落空";
                }
                if (p.onGround() && tick > s.jumpStarted + 5) {
                    clearJump(s);
                    return null;
                }
                return "跳劈起跳/下落";
            }
            return null;
        }
    }

    /** 最近一次挨打的真实时间；用于“被击退后先恢复，不马上冲回去”。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> FAKE_LAST_HIT =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile String lastBrain = "";
    private static volatile boolean THREAT_LOADED = false;
    private static volatile long lastThreatSaveMs = 0L;

    private static File duelProfileFile(MinecraftServer srv) {
        if (srv == null) return null;
        try {
            return new File(srv.getServerDirectory().toFile(), "mc-agent/duel-profiles.tsv");
        } catch (Throwable t) {
            return null;
        }
    }

    /** 跨局学习：只存行为统计，不存聊天/身份信息。坏行丢弃，不阻断战斗。 */
    private static void loadDuelProfiles(MinecraftServer srv) {
        THREAT_LOADED = true;
        File f = duelProfileFile(srv);
        if (f == null || !f.isFile()) return;
        try {
            for (String raw : java.nio.file.Files.readAllLines(f.toPath(),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                if (raw == null || raw.startsWith("#") || raw.isBlank()) continue;
                String[] p = raw.split("\\t");
                if (p.length < 11 || p[0].isBlank()) continue;
                try {
                    ThreatMemory m = new ThreatMemory();
                    m.contacts = Integer.parseInt(p[1]);
                    m.hitsTaken = Integer.parseInt(p[2]);
                    m.edgeHazards = Integer.parseInt(p[3]);
                    m.caution = Double.parseDouble(p[4]);
                    m.swingsSeen = Integer.parseInt(p[5]);
                    m.shieldBias = Double.parseDouble(p[6]);
                    m.jumpBias = Double.parseDouble(p[7]);
                    m.eatBias = Double.parseDouble(p[8]);
                    m.aggressionBias = Double.parseDouble(p[9]);
                    m.lastRange = Double.parseDouble(p[10]);
                    if (p.length >= 12) m.spearBias = Double.parseDouble(p[11]);
                    THREATS.put(p[0], m);
                } catch (NumberFormatException ignored) {
                    /* 一行坏了就丢一行，不拿坏数据参与战斗 */
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void saveDuelProfiles(MinecraftServer srv) {
        File f = duelProfileFile(srv);
        if (f == null) return;
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            StringBuilder sb = new StringBuilder("# name\tcontacts\thits\tedge\tcaution\tswings\tshield\tjump\teat\taggr\t_range\tspear\n");
            for (Map.Entry<String, ThreatMemory> e : THREATS.entrySet()) {
                ThreatMemory m = e.getValue();
                sb.append(e.getKey()).append('\t')
                        .append(m.contacts).append('\t')
                        .append(m.hitsTaken).append('\t')
                        .append(m.edgeHazards).append('\t')
                        .append(String.format(Locale.ROOT, "%.3f", m.caution)).append('\t')
                        .append(m.swingsSeen).append('\t')
                        .append(String.format(Locale.ROOT, "%.3f", m.shieldBias)).append('\t')
                        .append(String.format(Locale.ROOT, "%.3f", m.jumpBias)).append('\t')
                        .append(String.format(Locale.ROOT, "%.3f", m.eatBias)).append('\t')
                        .append(String.format(Locale.ROOT, "%.3f", m.aggressionBias)).append('\t')
                        .append(String.format(Locale.ROOT, "%.2f", m.lastRange)).append('\t')
                        .append(String.format(Locale.ROOT, "%.3f", m.spearBias)).append('\n');
            }
            java.nio.file.Files.write(f.toPath(), sb.toString().getBytes(
                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private static boolean groundAt(EntityPlayerMPFake fp, double x, double z) {
        BlockPos p = new BlockPos((int) Math.floor(x),
                (int) Math.floor(fp.getY() - 1.0), (int) Math.floor(z));
        return !fp.level().getBlockState(p).isAir();
    }

    /** 这一格是不是"踩上去会受伤/会卡住"的方块。 */
    private static boolean badBlock(BlockState st) {
        return st.is(net.minecraft.world.level.block.Blocks.LAVA)
                || st.getFluidState().getType() == net.minecraft.world.level.material.Fluids.LAVA
                || st.is(net.minecraft.world.level.block.Blocks.FIRE)
                || st.is(net.minecraft.world.level.block.Blocks.SOUL_FIRE)
                || st.is(net.minecraft.world.level.block.Blocks.CAMPFIRE)
                || st.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK)
                || st.is(net.minecraft.world.level.block.Blocks.CACTUS)
                || st.is(net.minecraft.world.level.block.Blocks.POWDER_SNOW)
                || st.is(net.minecraft.world.level.block.Blocks.COBWEB);
    }

    /** 地板是否实心、可站（排除岩浆/火/仙人掌/细雪/蛛网）。 */
    private static boolean floorSolidAt(EntityPlayerMPFake fp, double x, double z, int floorY) {
        BlockPos p = new BlockPos((int) Math.floor(x), floorY, (int) Math.floor(z));
        BlockState st = fp.level().getBlockState(p);
        if (badBlock(st)) return false;
        if (!st.getFluidState().isEmpty()) return false;
        return !st.getCollisionShape(fp.level(), p, CollisionContext.empty()).isEmpty();
    }

    /** 站立点：地板实心、脚/头两格无碰撞、不在危害方块里。 */
    private static boolean standableAt(EntityPlayerMPFake fp, double x, double z) {
        double y = fp.getY();
        if (y < -20) return false;
        int fy = (int) Math.floor(y - 1.0);
        int by = (int) Math.floor(y);
        if (!floorSolidAt(fp, x, z, fy)) return false;
        for (int dy = 0; dy <= 1; dy++) {
            BlockPos p = new BlockPos((int) Math.floor(x), by + dy, (int) Math.floor(z));
            BlockState st = fp.level().getBlockState(p);
            if (badBlock(st) || !st.getFluidState().isEmpty()) return false;
            if (!st.getCollisionShape(fp.level(), p, CollisionContext.empty()).isEmpty()) return false;
        }
        return true;
    }

    /** 附近 3 格内的岩浆/火/仙人掌/细雪/蛛网；有就返回 true。 */
    private static boolean hazardNear(EntityPlayerMPFake fp, double radius) {
        BlockPos c = fp.blockPosition();
        int r = (int) Math.ceil(radius);
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-r, -1, -r), c.offset(r, 2, r))) {
            if (badBlock(fp.level().getBlockState(p))) return true;
        }
        return false;
    }

    /** 附近的引信/爆炸物：苦力怕、点燃 TNT、末影水晶。 */
    private static boolean blastNear(EntityPlayerMPFake fp, double radius) {
        try {
            for (Entity e : ((ServerLevel) fp.level()).getEntitiesOfClass(Entity.class,
                    fp.getBoundingBox().inflate(radius))) {
                if (e == null || !e.isAlive() || e == fp) continue;
                String type = String.valueOf(e.getType()).toLowerCase(Locale.ROOT);
                if (type.contains("tnt") || type.contains("creeper") || type.contains("end_crystal")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 站立点周围 1.2/2.6 格的地面开放度 0~1；越接近 1，越不像孤岛/崖角。 */
    private static double opennessAt(EntityPlayerMPFake fp, double x, double z) {
        int safe = 0, total = 0;
        for (int i = 0; i < 16; i++) {
            double a = Math.PI * i / 8.0;
            for (double r : new double[]{1.2, 2.6}) {
                total++;
                if (standableAt(fp, x + Math.cos(a) * r, z + Math.sin(a) * r)) safe++;
            }
        }
        return total == 0 ? 0 : (double) safe / total;
    }

    /** 从当前位置到候选点，每 0.35 格都要有落脚面；不穿崖、不跨空。 */
    private static boolean pathHasFloor(EntityPlayerMPFake fp, double tx, double tz) {
        double dx = tx - fp.getX(), dz = tz - fp.getZ();
        double n = Math.sqrt(dx * dx + dz * dz);
        if (n < 1e-4) return true;
        int steps = Math.max(1, (int) Math.ceil(n / 0.35));
        for (int i = 1; i <= steps; i++) {
            double f = (double) i / steps;
            if (!standableAt(fp, fp.getX() + dx * f, fp.getZ() + dz * f)) return false;
        }
        return true;
    }

    /**
     * 选一个"能站、能走过去、离崖边不近"的下一落脚点。
     * 不做 teleport；找到后用 submitWalk 交给正常步行。
     */
    private static boolean moveSafe(EntityPlayerMPFake fp, LivingEntity target, String mode) {
        double tx = target == null ? fp.getX() : target.getX();
        double tz = target == null ? fp.getZ() : target.getZ();
        double dx = tx - fp.getX(), dz = tz - fp.getZ();
        double base = Math.atan2(dz, dx);
        double d = Math.sqrt(dx * dx + dz * dz);
        double[] offsets;
        double radius;
        if ("retreat".equals(mode)) {
            offsets = new double[]{Math.PI, Math.PI - 0.45, Math.PI + 0.45,
                    Math.PI - 0.9, Math.PI + 0.9};
            radius = 2.6;
        } else if ("flank".equals(mode)) {
            offsets = new double[]{Math.PI / 2, -Math.PI / 2,
                    Math.PI / 2 + 0.5, -Math.PI / 2 - 0.5};
            radius = 2.8;
        } else if ("strafe".equals(mode)) {
            /* 对手正在挥刀/拉弓：横向错半步，不做直线靶子。 */
            offsets = new double[]{Math.PI / 2, -Math.PI / 2, 0.65, -0.65};
            radius = 2.4;
        } else if ("zigzag".equals(mode)) {
            /* 远程/跳劈：左右折线压上，落点仍必须过落脚面检查。 */
            offsets = new double[]{0.55, -0.55, 0.95, -0.95, 0.2, -0.2};
            radius = Math.max(2.4, Math.min(4.0, d - 1.4));
        } else if ("center".equals(mode)) {
            /* 被推到崖边：从当前位置找最开阔的落脚点，先回到可战区域。 */
            offsets = new double[]{0, 0.45, -0.45, 0.9, -0.9, 1.35, -1.35};
            radius = 4.4;
        } else { /* approach：斜着压上，不直线送脸 */
            offsets = new double[]{0, 0.35, -0.35, 0.7, -0.7};
            radius = Math.max(2.2, Math.min(4.0, d - 1.4));
        }
        double bestScore = -1e9;
        double bestX = 0, bestZ = 0;
        for (double off : offsets) {
            double a = base + off;
            double x = fp.getX() + Math.cos(a) * radius;
            double z = fp.getZ() + Math.sin(a) * radius;
            if (!standableAt(fp, x, z) || !pathHasFloor(fp, x, z)) continue;
            if (hazardNear(fp, 2.0)) continue;
            double open = opennessAt(fp, x, z);
            double targetDist = Math.sqrt((x - tx) * (x - tx) + (z - tz) * (z - tz));
            double score = open * 4.0;
            if ("retreat".equals(mode)) score += targetDist * 0.8;
            else if ("flank".equals(mode)) score += Math.min(targetDist, 4.0) * 0.25;
            else score -= Math.abs(targetDist - 2.7) * 0.7;
            /* 站在崖角/孤岛上，分再高也不去 */
            if (open < 0.45) score -= 8.0;
            if (score > bestScore) { bestScore = score; bestX = x; bestZ = z; }
        }
        if (bestScore < -1e8) return false;
        submitWalk(fp.getGameProfile().name(), bestX, fp.getY(), bestZ);
        return true;
    }

    private static boolean nearEdgeAny(EntityPlayerMPFake fp) {
        for (int i = 0; i < 8; i++) {
            double a = Math.PI * i / 4.0;
            double ux = Math.cos(a), uz = Math.sin(a);
            if (!groundAt(fp, fp.getX() + ux * 1.2, fp.getZ() + uz * 1.2)
                    || !groundAt(fp, fp.getX() + ux * 2.2, fp.getZ() + uz * 2.2)) {
                return true;
            }
        }
        return false;
    }

    /** 假人副手是否持盾。 */
    private static boolean duelHasShield(ServerPlayer p) {
        return p.getOffhandItem().getItem() instanceof net.minecraft.world.item.ShieldItem;
    }

    /** 只切盾，不动刀：举盾/落盾都只在"需要挡一下"时做，不做永久缩壳。 */
    private static void duelSetShield(ServerPlayer p, boolean up) {
        if (!duelHasShield(p)) return;
        boolean usingShield = p.isUsingItem()
                && p.getUseItem().getItem() instanceof net.minecraft.world.item.ShieldItem;
        if (up && !p.isUsingItem()) {
            p.startUsingItem(net.minecraft.world.InteractionHand.OFF_HAND);
        } else if (!up && usingShield) {
            p.stopUsingItem();
        }
    }

    /** 目标盾牌是否正罩着假人（正面才挡；侧后方可以打）。 */
    private static boolean duelShieldCovers(ServerPlayer defender, LivingEntity attacker) {
        if (!(attacker instanceof ServerPlayer sp) || !sp.isBlocking()) return false;
        Vec3 look = sp.getViewVector(1.0F).normalize();
        Vec3 to = new Vec3(defender.getX() - sp.getX(),
                defender.getEyeY() - sp.getEyeY(),
                defender.getZ() - sp.getZ());
        if (to.lengthSqr() < 1e-6) return true;
        return look.dot(to.normalize()) > 0.35;
    }

    /** 更新对手行为画像：举盾、跳劈、进食、出手频率、常站距离。 */
    private static void updateThreatProfile(ThreatMemory mem, LivingEntity attacker, double d, long nowMs) {
        if (!(attacker instanceof ServerPlayer sp)) return;
        if (sp.swinging && nowMs - mem.lastSwingMs > 250L) {
            mem.swingsSeen++;
            mem.lastSwingMs = nowMs;
            mem.aggressionBias = Math.min(1.0, mem.aggressionBias + 0.06);
        }
        if (sp.isBlocking()) {
            mem.shieldSeen++;
            mem.lastShieldMs = nowMs;
            mem.shieldBias = Math.min(1.0, mem.shieldBias + 0.10);
        }
        if (!sp.onGround() && sp.getDeltaMovement().y < 0.25 && nowMs - mem.lastJumpMs > 500L) {
            mem.jumpSeen++;
            mem.lastJumpMs = nowMs;
            mem.jumpBias = Math.min(1.0, mem.jumpBias + 0.12);
        }
        if (sp.isUsingItem() && !sp.isBlocking() && nowMs - mem.lastEatMs > 600L) {
            mem.eatSeen++;
            mem.lastEatMs = nowMs;
            mem.eatBias = Math.min(1.0, mem.eatBias + 0.12);
        }
        if (DuelKit.spearHeld(sp) && nowMs - mem.lastSpearMs > 500L) {
            mem.spearSeen++;
            mem.lastSpearMs = nowMs;
            mem.spearBias = Math.min(1.0, mem.spearBias + 0.12);
        }
        if (nowMs - mem.lastRangeMs > 400L) {
            mem.lastRange = d;
            mem.lastRangeMs = nowMs;
        }
        mem.aggressionBias = Math.max(0.0, mem.aggressionBias - 0.005);
    }

    /** 假人快捷栏里第一份能吃的食物槽位；找不到返回 -1。 */
    private static int duelFoodSlot(ServerPlayer p) {
        var inv = p.getInventory();
        for (int i = 0; i <= 8; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            String id = String.valueOf(st.getItem()).toLowerCase(Locale.ROOT);
            if (id.contains("golden_apple") || id.contains("apple") || id.contains("bread")
                    || id.contains("cooked_") || id.contains("golden_carrot")
                    || id.contains("baked_potato")) {
                return i;
            }
        }
        return -1;
    }

    /** 低血且拉开距离时吃一口；吃完/在吃返回 true。 */
    private static boolean duelEat(ServerPlayer p, double d) {
        if (p.getHealth() > 14.0F || d < 3.2) return false;
        if (p.isUsingItem()) {
            if (p.getUseItem().getItem() instanceof net.minecraft.world.item.ShieldItem) {
                p.stopUsingItem();
            }
            return p.getUseItem().has(net.minecraft.core.component.DataComponents.FOOD);
        }
        int slot = duelFoodSlot(p);
        if (slot < 0) return false;
        p.getInventory().setSelectedSlot(slot);
        p.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
        return true;
    }

    /** 一刀是否值得出：蓄力够，且这一刀不会先把自己送到对方盾正面。 */
    private static boolean duelAttackReady(ServerPlayer p, LivingEntity target, boolean shieldCovered) {
        if (DuelKit.breakerOpen(p.getGameProfile().name())) return false;
        if (p.getAttackStrengthScale(0.5F) < 0.9F) return false;
        if (shieldCovered && p.distanceTo(target) < 2.2) return false;
        return true;
    }

    private static void duelAttack(ServerPlayer p, LivingEntity target) {
        float before = target.getHealth();
        duelSetShield(p, false);
        p.lookAt(EntityAnchorArgument.Anchor.EYES, target.getEyePosition());
        p.attack(target);
        p.resetAttackStrengthTicker();
        p.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        RewardSystem.recordDamageDealt(p.getGameProfile().name(),
                Math.max(0, before - target.getHealth()),
                before > 0 && (target.isDeadOrDying() || target.getHealth() <= 0));
        DuelKit.recordAttack(p.getGameProfile().name(),
                target.getHealth() < before - 0.01F || target.isDeadOrDying());
        /* W-tap：打完这一刀先松开冲刺，下一拍再按；不是一直顶着冲刺砍。 */
        p.setSprinting(false);
        SELF_DEF_LAST_ATTACK.put(p.getGameProfile().name(),
                (long) p.level().getServer().getTickCount());
    }

    /**
     * 离开危险点：往远离攻击者的方向找两块连续有地面的位置，用正常步行过去。
     * 找不到就原地停下，不传送、不从悬崖边硬挤。
     */
    private static void stepToSafety(EntityPlayerMPFake fp, LivingEntity attacker) {
        double ax = fp.getX() - attacker.getX();
        double az = fp.getZ() - attacker.getZ();
        double len = Math.sqrt(ax * ax + az * az);
        if (len < 0.01) { ax = 0; az = 1; len = 1; }
        ax /= len; az /= len;
        double[][] dirs = {
                {ax, az}, {-az, ax}, {az, -ax}, {-ax, -az},
                {0, 1}, {0, -1}, {1, 0}, {-1, 0}
        };
        for (double[] d : dirs) {
            double x1 = fp.getX() + d[0] * 2.2, z1 = fp.getZ() + d[1] * 2.2;
            double x2 = fp.getX() + d[0] * 3.4, z2 = fp.getZ() + d[1] * 3.4;
            if (groundAt(fp, x1, z1) && groundAt(fp, x2, z2)) {
                submitWalk(fp.getGameProfile().name(), x1, fp.getY(), z1);
                return;
            }
        }
        WALK_GOALS.remove(fp.getGameProfile().name());
        fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
    }

    /**
     * 常驻自卫反应，运行在服务器主线程。
     * 不依赖军团轮询、不依赖 /army/enable：谁打了假人，16 格内的同伴都会先转身，
     * 3 格内且冷却满的人立刻用原版 attack 还手。没有传送、没有超距攻击。
     */
    static void onServerTick(net.minecraft.server.MinecraftServer srv) {
        if (srv == null) return;
        long tick = srv.getTickCount();
        List<EntityPlayerMPFake> fakes = AgentControl.INSTANCE.fakes();
        int interval = (fakes != null && fakes.size() > 10) ? 3 : 2;
        if (tick - lastSelfDefTick < interval) return;
        lastSelfDefTick = tick;
        try {
            tickWalkGoals(srv);
            if (!THREAT_LOADED) loadDuelProfiles(srv);
            long wallNow = System.currentTimeMillis();
            if (wallNow - lastThreatSaveMs > 10000L) {
                lastThreatSaveMs = wallNow;
                saveDuelProfiles(srv);
            }
            if (fakes == null || fakes.isEmpty()) return;
            for (EntityPlayerMPFake f : fakes) {
                if (f == null || !f.isAlive()) continue;
                DuelKit.upkeep(f, tick);
                Float prev = LAST_FAKE_HEALTH.put(f.getGameProfile().name(), f.getHealth());
                LivingEntity hurtBy = f.getLastHurtByMob();
                double vx = f.getDeltaMovement().x, vz = f.getDeltaMovement().z;
                /*
                 * 被盾挡住、没掉血也可能被击退；水平速度突然超过正常步速(0.16)时
                 * 同样进入“受击恢复”，不马上冲回去。
                 */
                if (hurtBy != null && vx * vx + vz * vz > 0.55 * 0.55) {
                    long old = FAKE_LAST_HIT.getOrDefault(f.getGameProfile().name(), 0L);
                    long nowMs = System.currentTimeMillis();
                    if (nowMs - old > 200L) {
                        FAKE_LAST_HIT.put(f.getGameProfile().name(), nowMs);
                        McAgentMod.LOG.info("[mc-agent] 受击恢复 {} 0.9s（击退速度 {})",
                                f.getGameProfile().name(),
                                String.format(Locale.ROOT, "%.2f", Math.sqrt(vx * vx + vz * vz)));
                    }
                }
                if (prev != null && f.getHealth() < prev - 0.35F) {
                    FAKE_LAST_HIT.put(f.getGameProfile().name(), System.currentTimeMillis());
                    LivingEntity lp = f.getLastHurtByMob();
                    if (lp != null && !(lp instanceof EntityPlayerMPFake)) {
                        ThreatMemory mem = THREATS.computeIfAbsent(lp.getName().getString(),
                                k -> new ThreatMemory());
                        mem.hitsTaken++;
                        mem.lastHitUs = System.currentTimeMillis();
                        mem.caution = Math.min(1.0, mem.caution + 0.15);
                    }
                    McAgentMod.LOG.info("[mc-agent] 受击 {} HP {} -> {}",
                            f.getGameProfile().name(),
                            String.format(Locale.ROOT, "%.2f", prev),
                            String.format(Locale.ROOT, "%.2f", f.getHealth()));
                }
            }
            for (EntityPlayerMPFake victim : fakes) {
                if (victim == null || !victim.isAlive()) continue;
                LivingEntity attacker = victim.getLastHurtByMob();
                if (attacker == null || attacker == victim || !attacker.isAlive()) continue;
                if (attacker instanceof EntityPlayerMPFake) continue; // 假人之间不内讧
                if (victim.distanceToSqr(attacker) > 256.0) continue; // 16 格内才算有效挑衅

                long nowMs = System.currentTimeMillis();
                ThreatMemory mem = THREATS.computeIfAbsent(attacker.getName().getString(),
                        k -> new ThreatMemory());
                mem.decay();
                if (nowMs - mem.lastSeen > 1000L) mem.contacts++;
                mem.lastSeen = nowMs;
                mem.lastX = attacker.getX(); mem.lastY = attacker.getY(); mem.lastZ = attacker.getZ();
                mem.creative = attacker instanceof ServerPlayer sp && sp.isCreative();
                double victimDy = attacker.getY() - victim.getY();
                mem.below = victimDy < -1.8;
                boolean victimLos = victim.hasLineOfSight(attacker);
                boolean verticalGlobal = Math.abs(victimDy) > 1.8;
                /*
                 * 「垂直/隔墙不可达 → 关军团」只该针对玩家 PVP。
                 * 旧写法把从头顶俯冲的幻翼也当成不可达，结果第一只幻翼咬到 A3，
                 * Army 直接 enabled=false，整支军团停摆，对空链路永远打不完。
                 */
                boolean hazardGlobal = attacker instanceof ServerPlayer
                        && (mem.creative || verticalGlobal
                        || (!victimLos && victim.distanceTo(attacker) > 3.0));
                mem.unreachable = hazardGlobal;
                if (hazardGlobal) mem.caution = Math.min(1.0, mem.caution + 0.05);

                long victimLastHit = FAKE_LAST_HIT.getOrDefault(victim.getGameProfile().name(), 0L);
                boolean victimRecovering = nowMs - victimLastHit < 900L;
                /*
                 * 关键修正：攻击者在创造/在平台下方/隔着地形看不到时，不把目标交给军团，
                 * 也不把 enabled 打开，否则 Army 会一直发 moveTo 把它送到平台边缘站着；
                 * 被击退后的 0.9 秒也不追，避免“被推下去又冲回来送死”。
                 */
                if (hazardGlobal) {
                    engageTarget = "";
                    enabled = false;
                } else {
                    /*
                     * 常驻自卫只负责“反应/还手/避让”，不负责替玩家打 PVP。
                     * 不在这里强行把 enabled 打开：军团是否运行由配置决定，
                     * 避免一个玩家碰一下就把整支军团唤醒、开始追人。
                     */
                    engageTarget = attacker.getName().getString();
                    if (enabled) startWorker();
                }

                for (EntityPlayerMPFake defender : fakes) {
                    if (defender == null || !defender.isAlive()) continue;
                    if (defender.distanceToSqr(victim) > 256.0) continue;
                    double d = defender.distanceTo(attacker);
                    if (d > 24.0) continue;
                    defender.lookAt(EntityAnchorArgument.Anchor.EYES, attacker.getEyePosition());
                    boolean hasShield = duelHasShield(defender);
                    double dy = attacker.getY() - defender.getY();
                    boolean verticalGap = Math.abs(dy) > 1.8;
                    boolean los = defender.hasLineOfSight(attacker);
                    boolean nearEdge = nearEdgeAny(defender);
                    boolean corner = opennessAt(defender, defender.getX(), defender.getZ()) < 0.45;
                    boolean crystal = DuelKit.crystalNear(defender, 6.0);
                    boolean anchor = DuelKit.anchorNear(defender, 5.0);
                    boolean hazard = hazardNear(defender, 2.5) || blastNear(defender, 6.0)
                            || crystal || anchor;
                    boolean breaker = DuelKit.breakerOpen(defender.getGameProfile().name());
                    boolean totem = DuelKit.hasTotem(defender);
                    long lastHit = FAKE_LAST_HIT.getOrDefault(defender.getGameProfile().name(), 0L);
                    boolean recovering = nowMs - lastHit < 900L;
                    boolean lowHp = defender.getHealth() < 10.0F;
                    boolean hungry = defender.getHealth() <= 14.0F;
                    boolean targetBlocking = attacker instanceof ServerPlayer sp && sp.isBlocking();
                    boolean targetWinding = attacker instanceof ServerPlayer sw && sw.swinging;
                    boolean targetJumping = attacker instanceof ServerPlayer sj && !sj.onGround()
                            && sj.getDeltaMovement().y < -0.08 && d <= 4.2;
                    boolean targetAirborne = attacker instanceof ServerPlayer sa && !sa.onGround();
                    boolean targetLowFlight = targetAirborne && d <= 6.0
                            && Math.abs(attacker.getY() - defender.getY()) < 2.4;
                    boolean targetEating = attacker instanceof ServerPlayer se && se.isUsingItem()
                            && !se.isBlocking();
                    boolean targetSpear = attacker instanceof ServerPlayer ss && DuelKit.spearHeld(ss);
                    boolean spearCharging = attacker instanceof ServerPlayer sc && DuelKit.spearCharging(sc);
                    boolean spearCrouched = attacker instanceof ServerPlayer sk && DuelKit.spearCrouched(sk);
                    boolean targetCrouch = attacker instanceof ServerPlayer sc2 && sc2.isShiftKeyDown();
                    double closing = DuelKit.closingSpeed(attacker, defender);
                    double spearDamage = targetSpear && attacker instanceof ServerPlayer spd
                            ? DuelKit.spearChargeDamage(spd, defender) : 0.0;
                    boolean spearDanger = targetSpear && d <= 5.2
                            && (spearCharging || spearCrouched)
                            && (closing > 3.8 || spearDamage >= defender.getHealth());
                    String attackerHand = String.valueOf(attacker.getMainHandItem().getItem())
                            .toLowerCase(Locale.ROOT);
                    boolean targetRanged = attackerHand.contains("bow") || attackerHand.contains("crossbow");
                    boolean targetAxe = attacker instanceof ServerPlayer sAxe && DuelKit.axeHeld(sAxe);
                    boolean targetMace = attacker instanceof ServerPlayer sMace && DuelKit.maceHeld(sMace);
                    boolean targetWind = attacker instanceof ServerPlayer sWind && DuelKit.windChargeHeld(sWind);
                    boolean targetPearl = attacker instanceof ServerPlayer sPearl && DuelKit.pearlHeld(sPearl);
                    boolean targetMounted = attacker.getVehicle() != null;
                    boolean targetLunge = targetSpear && d <= 8.0
                            && attacker instanceof ServerPlayer sl && (sl.isSprinting() || sl.swinging);
                    boolean shieldDisabled = DuelKit.shieldDisabled(defender);
                    boolean shieldCovered = duelShieldCovers(defender, attacker);
                    updateThreatProfile(mem, attacker, d, nowMs);

                    /*
                     * 权重库（纯算术，服务器线程内微秒级）：
                     * 正常同层+有视线 → 进攻分最高；
                     * 创造/垂直高差/悬崖边/刚被打退/低血 → 避让分上升，进攻分下降。
                     * 对手爱举盾/爱跳劈/爱进食也会改权重，而不是每次都直线送脸。
                     */
                    double engage = 0.85;
                    if (mem.creative) engage -= 2.2;
                    if (verticalGap) engage -= 1.4;
                    if (!los) engage -= 0.7;
                    if (nearEdge || corner) engage -= 0.9;
                    if (hazard) engage -= 1.2;
                    if (recovering) engage -= 0.75;
                    if (lowHp) engage -= 0.5;
                    engage -= mem.caution * 0.35;
                    if (targetBlocking) engage -= 0.35;
                    if (targetJumping) engage -= 0.25;
                    if (targetEating) engage += 0.25;
                    if (targetAxe && d <= 3.2) engage -= 0.35;
                    if (targetLunge) engage -= 0.45;
                    if (targetMace) engage -= 0.35;

                    double avoid = 0.0;
                    if (mem.creative) avoid += 1.4;
                    if (verticalGap) avoid += 1.2;
                    if (nearEdge || corner) avoid += 1.0;
                    if (hazard) avoid += 1.1;
                    if (recovering) avoid += 0.8;
                    if (lowHp) avoid += 0.6;
                    if (mem.caution > 0.5) avoid += (mem.caution - 0.5) * 0.5;
                    if (mem.jumpBias > 0.35 && d < 3.6) avoid += 0.35;
                    if (mem.shieldBias > 0.4 && d < 3.2) avoid += 0.15;

                    String action = "观察";
                    boolean shieldUp = false;
                    boolean moved = false;
                    boolean attacked = false;
                    String mode = null;
                    DuelOffense.State off = DuelOffense.state(defender.getGameProfile().name());
                    String offAction = DuelOffense.tickOngoing(defender, attacker, tick);

                    if (offAction != null) {
                        /* 已经起手的跳劈/重锤/长矛：这一拍由战术状态机接管，不重新裁决。 */
                        action = offAction;
                        attacked = offAction.endsWith("命中");
                    } else if (targetSpear && !defender.onGround() && d <= 7.0) {
                        /*
                         * 26.2 长矛蓄力吃“双方接近速度”：空中俯冲等于把动能伤害白送。
                         * 空中不俯冲、不硬拼；先拉平/后撤，落点安全后再按地面规则打。
                         */
                        action = spearDanger ? "空中避矛/动能危险" : "空中避矛/停止俯冲";
                        shieldUp = hasShield;
                        if (attacker instanceof ServerPlayer sp2) DuelKit.brakeForSpear(defender, sp2);
                    } else if (targetSpear && spearCharging && d <= 7.0) {
                        /* 蓄力阶段还没接触就要拉距，不能等进了 3 格才反应。 */
                        action = "长矛蓄力预警/拉距";
                        shieldUp = hasShield && !shieldDisabled;
                        mode = "retreat";
                    } else if (targetLunge) {
                        /* Lunge 是矛专属冲刺附魔，Jab 命中后把自己平推出去，下一段可接蓄力。 */
                        action = "长矛突进预警/侧闪";
                        shieldUp = hasShield && !shieldDisabled;
                        mode = "strafe";
                    } else if (targetMace && d <= 5.0) {
                        /*
                         * 重锤 smash 吃坠落高度；站桩举盾等它下来，等于给它选落点。
                         * 先横向让出落点，盾保持正面。
                         */
                        action = "防重锤/不站桩";
                        shieldUp = hasShield && !shieldDisabled;
                        mode = "strafe";
                    } else if (targetAxe && d <= 3.2) {
                        /*
                         * 斧头命中盾牌会直接把盾锁 5 秒；举盾硬接斧头是最差选择。
                         * 盾还活着就侧闪，已经被破就拉开，不原地等第二下。
                         */
                        if (shieldDisabled) {
                            action = "盾已破/拉开";
                            shieldUp = false;
                            mode = "retreat";
                        } else {
                            action = targetWinding ? "斧破盾预警/侧闪" : "防斧破盾/侧闪";
                            shieldUp = false;
                            mode = "strafe";
                        }
                    } else if (targetMounted && d <= 5.0) {
                        action = targetSpear ? "防骑乘长矛/侧闪" : "防骑乘冲锋/侧闪";
                        shieldUp = hasShield && !shieldDisabled;
                        mode = "strafe";
                    } else if (targetWind && d <= 6.0) {
                        /* 风弹把自己炸上天接重锤/长矛；别站在它正上方。 */
                        action = "防风弹起飞/侧闪";
                        shieldUp = hasShield && !shieldDisabled;
                        mode = "strafe";
                    } else if (targetPearl && d > 4.0) {
                        action = "防珍珠绕后/保正面";
                        shieldUp = false;
                        mode = "strafe";
                    } else if (targetSpear && d <= 5.2) {
                        if (d < 2.0 && !spearCharging) {
                            /* 长矛打不到贴脸内侧：钻进 2 格内再出刀，不从 3~4.5 格送。 */
                            action = "贴身压矛";
                            if (duelAttackReady(defender, attacker, shieldCovered)) {
                                duelAttack(defender, attacker);
                                attacked = true;
                            }
                        } else {
                            action = spearDanger ? "长矛动能危险/拉距" : "长矛压制/拉距";
                            shieldUp = hasShield;
                            mode = "retreat";
                        }
                    } else if (targetLowFlight && d <= 5.2) {
                        /*
                         * 贴地/低空掠袭不是“跳劈”：目标没有落地，不能按近战换血。
                         * 横移让出俯冲线，盾朝上，等他自己贴地或拉高。
                         */
                        action = "防低空掠袭/不跳劈";
                        shieldUp = hasShield;
                        mode = "strafe";
                    } else if ((nearEdge || corner) && defender.onGround()) {
                        /*
                         * 被连续空手/轻击往崖边推时，不能再用“后退”当默认解：
                         * 退一步就少一块落脚面，越退越接近悬崖。
                         * 能还手就先还手；不能还手就往开阔中心走，先站住。
                         */
                        if (d <= 3.2 && duelAttackReady(defender, attacker, shieldCovered)) {
                            duelAttack(defender, attacker);
                            attacked = true;
                            action = "崖边反打";
                            shieldUp = false;
                        } else {
                            action = "回中/守崖";
                            shieldUp = hasShield;
                            mode = "center";
                        }
                    } else if (mem.creative || verticalGap || hazard
                            || (lowHp && d < 3.2)) {
                        action = mem.creative ? "避战/不追创造"
                                : (verticalGap ? "避战/不追垂直差"
                                : (crystal ? "避开末影水晶"
                                : (anchor ? "避开重生锚"
                                : (hazard ? "避开环境危害" : "低血后撤"))));
                        shieldUp = hasShield;
                        if (d < 5.0 || hazard) mode = "retreat";
                    } else if (targetEating && d <= 3.2) {
                        if (duelAttackReady(defender, attacker, shieldCovered)) {
                            duelAttack(defender, attacker);
                            attacked = true;
                            action = "抓进食";
                        } else {
                            mode = "approach";
                            action = "逼近进食目标";
                        }
                    } else if (targetJumping && d <= 3.6) {
                        /* 人跳劈时脚不在地上；站着对刀就是白吃暴击，先侧闪/后撤。 */
                        action = "闪避跳劈";
                        shieldUp = hasShield;
                        mode = "flank";
                    } else if (targetBlocking && d <= 3.2) {
                        /*
                         * 盾只挡正面：正面硬砍是送盾，先绕侧后；侧后方再出刀。
                         * 如果快捷栏里有斧，先用斧把盾锁掉，再换剑打 5 秒空窗。
                         */
                        if (DuelOffense.tryAxeBreak(defender, attacker, tick, d)) {
                            action = "斧破盾/换剑追击";
                            attacked = true;
                            shieldUp = false;
                        } else if (!shieldCovered && duelAttackReady(defender, attacker, false)) {
                            duelAttack(defender, attacker);
                            attacked = true;
                            action = "绕后打击";
                        } else {
                            action = "绕盾找侧后";
                            mode = "flank";
                            shieldUp = false;
                        }
                    } else if (targetRanged && d > 2.8) {
                        action = "蛇形接近/盾防远程";
                        shieldUp = hasShield;
                        mode = "zigzag";
                    } else if (!targetWinding && d >= 2.2 && d <= 4.4
                            && DuelOffense.startSpear(defender, attacker, tick, d)) {
                        action = "长矛蓄力起手";
                    } else if (!targetWinding && d >= 4.4 && d <= 6.2
                            && DuelOffense.startLunge(defender, attacker, tick, d)) {
                        action = "Lunge 突进起手";
                    } else if (!targetWinding && d >= 2.4 && d <= 4.0
                            && DuelOffense.startMace(defender, attacker, tick, d)) {
                        action = "重锤起跳起手";
                    } else if (!targetWinding && d >= 2.2 && d <= 3.4
                            && DuelOffense.startJumpCrit(defender, attacker, tick, d)) {
                        action = "跳劈起跳";
                    } else if (dy > 0.6 && dy <= 1.6 && d <= 3.2 && defender.onGround()) {
                        /* 人跳上一格高台时，原版玩家会跳上去打；这里也跳，不贴着墙发呆。 */
                        action = "跳上台阶";
                        defender.jumpFromGround();
                    } else if (d > 3.2) {
                        if ((hungry || lowHp) && DuelKit.drinkSafe(defender, d, shieldCovered)) {
                            action = "安全喝药";
                            mode = "retreat";
                        } else if ((hungry || lowHp) && duelEat(defender, d)) {
                            action = "进食回血";
                            mode = "retreat";
                        } else if (!los) {
                            action = "不追无视线";
                            mode = "retreat";
                        } else if (DuelOffense.startWind(defender, attacker, tick, d)) {
                            action = "风弹起手/升空";
                            shieldUp = false;
                        } else if (DuelOffense.bowPressure(defender, attacker, tick, d, los)) {
                            action = "弓压制/消耗";
                            shieldUp = false;
                            mode = "strafe";
                        } else if (DuelOffense.throwPearl(defender, attacker, tick, d)) {
                            action = "珍珠绕后/投掷";
                            shieldUp = false;
                        } else if (!targetWinding
                                && DuelOffense.startSprint(defender, attacker, tick, d)) {
                            action = "Sprint 起手/W-tap";
                            mode = "approach";
                        } else {
                            action = "战术接近";
                            if (targetWinding && hasShield) shieldUp = true;
                            mode = targetWinding ? "strafe" : "approach";
                        }
                    } else if (d <= 3.2 && los) {
                        if (breaker) {
                            action = "破防受挫/换侧";
                            mode = "flank";
                            shieldUp = false;
                        } else if (targetWinding && hasShield && d < 2.5) {
                            action = "举盾挡刀/盾反窗口";
                            shieldUp = true;
                            /* 挡刀时不要一边后退一边把反击窗口退没；站住，等它收招。 */
                            WALK_GOALS.remove(defender.getGameProfile().name());
                            defender.setDeltaMovement(0.0, defender.getDeltaMovement().y, 0.0);
                            DuelOffense.markCounter(defender, tick);
                        } else if (DuelOffense.tryCounter(defender, attacker, tick, d)) {
                            action = "盾反";
                            attacked = true;
                            shieldUp = false;
                        } else if (duelAttackReady(defender, attacker, shieldCovered)) {
                            boolean sprintHit = defender.isSprinting();
                            duelAttack(defender, attacker);
                            attacked = true;
                            if (shieldCovered) {
                                action = "侧击盾边";
                                mode = "flank";
                            } else if (sprintHit) {
                                action = "冲刺击退/W-tap";
                            } else {
                                action = "正常还手";
                            }
                        } else {
                            action = "等蓄力";
                            shieldUp = hasShield && targetWinding;
                        }
                    } else {
                        action = "保持距离";
                        mode = "approach";
                    }

                    if (mode != null && !attacked) {
                        moved = moveSafe(defender, attacker, mode);
                        if (!moved) {
                            /* 没有能站、能走过去、又不靠崖边的下一格：原地守，不硬挤。 */
                            WALK_GOALS.remove(defender.getGameProfile().name());
                            defender.setDeltaMovement(0.0, defender.getDeltaMovement().y, 0.0);
                            if (action.equals("战术接近") || action.equals("绕盾找侧后")) {
                                action = "无安全落点/原地守";
                            }
                        }
                    }
                    if (shieldDisabled) shieldUp = false;
                    duelSetShield(defender, shieldUp);
                    lastBrain = String.format(Locale.ROOT,
                            "%s %s d=%.1f dy=%.1f edge=%s corner=%s haz=%s crystal=%s anchor=%s rec=%s creative=%s caution=%.2f hp=%.0f tgt=%s%s%s%s%s%s%s%s%s%s%s%s%s%s%s%s",
                            defender.getGameProfile().name(), action, d, dy, nearEdge, corner, hazard,
                            crystal, anchor, recovering, mem.creative, mem.caution, defender.getHealth(),
                            targetBlocking ? "盾" : "", targetWinding ? "挥" : "",
                            targetJumping ? "跳" : "", targetEating ? "吃" : "",
                            targetSpear ? "矛" : "", targetCrouch ? "蹲" : "",
                            targetAxe ? "斧" : "", targetMace ? "锤" : "",
                            targetLunge ? "突" : "", shieldDisabled ? "破" : "",
                            anchor ? "锚" : "", targetAirborne ? "空" : "",
                            targetLowFlight ? "低" : "", targetRanged ? "远" : "",
                            totem ? "图" : "", breaker ? "断" : "")
                            + " tac=" + off.lastTactic;
                    DuelKit.journal(srv, defender, attacker, action, d, defender.getHealth(),
                            "edge=" + nearEdge + " corner=" + corner + " haz=" + hazard
                                    + " crystal=" + crystal + " anchor=" + anchor
                                    + " breaker=" + breaker
                                    + " axe=" + targetAxe + " mace=" + targetMace
                                    + " lunge=" + targetLunge + " shieldBroken=" + shieldDisabled
                                    + " mounted=" + targetMounted + " wind=" + targetWind
                                    + " pearl=" + targetPearl
                                    + " spear=" + targetSpear + " crouch=" + targetCrouch
                                    + " closing=" + String.format(Locale.ROOT, "%.1f", closing)
                                    + " spearDamage=" + String.format(Locale.ROOT, "%.1f", spearDamage)
                                    + " spearDanger=" + spearDanger
                                    + " tactic=" + off.lastTactic
                                    + " jump=" + off.jumpTries + "/" + off.jumpHits
                                    + " spearTac=" + off.spearTries + "/" + off.spearHits
                                    + " mace=" + off.maceTries + "/" + off.maceHits
                                    + " axe=" + off.axeTries + "/" + off.axeHits
                                    + " lunge=" + off.lungeTries + "/" + off.lungeHits
                                    + " wind=" + off.windTries + "/" + off.windHits
                                    + " pearl=" + off.pearlTries + "/" + off.pearlHits);
                    if (nearEdge || corner) mem.edgeHazards++;
                }
            }
        } catch (Throwable t) {
            lastError = "自卫反应失败：" + t;
        }
    }

    private static void startWorker() {
        if (worker != null && worker.isAlive()) return;
        Thread t = new Thread(Army::loop, "mc-agent-army");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    /* ------------------------------ 主循环 ------------------------------ */

    private static void loop() {
        while (true) {
            try {
                if (!enabled) {
                    Thread.sleep(3000L);
                    continue;
                }
                MinecraftServer srv = AgentControl.INSTANCE.server();
                if (srv == null) {
                    Thread.sleep(3000L);
                    continue;
                }
                List<String> roster = roster();
                if (roster.isEmpty()) {
                    long now = System.currentTimeMillis();
                    if (now - lastEmptyWarnAt > 600000L) {
                        lastEmptyWarnAt = now;
                        lastTickNote = "军团没有可用假人：先用 /spawn 造几个，或等玩家进服";
                        McAgentMod.LOG.debug("[mc-agent] {}", lastTickNote);
                    }
                    Thread.sleep(5000L);
                    continue;
                }

                BattleView view = sample();
                lastView = view;
                cycles++;

                if (view.anchorX == view.anchorX) {
                    anchorX = view.anchorX;
                    anchorY = view.anchorY;
                    anchorZ = view.anchorZ;
                }

                rebuild(roster, view);
                decideObjective(view);

                long now = System.currentTimeMillis();
                boolean combat = !view.enemies.isEmpty();
                if (!combat && now - lastStrategyAt >= strategySeconds * 1000L) {
                    planCorps(roster.size());
                    lastStrategyAt = now;
                }
                if (!combat && now - lastFedAt >= fedSeconds * 1000L) {
                    planFeds();
                    lastFedAt = now;
                }
                if (!combat && now - lastSquadAt >= squadSeconds * 1000L) {
                    planSquads();
                    lastSquadAt = now;
                }

                execute(view);

                /*
                 * 空中单位必须有「自己的返场时钟」。
                 * 旧链路只在 fightSquad 里调 skySteer；目标一死，focus 为空，
                 * skySteer 再也不跑，SKY_LURE 会保持最后一脚航向一直飞出加载区。
                 */
                airReturnAll(view);

                Thread.sleep(combat ? 1200L
                        : Math.min(2500L, Math.max(1000, tickSeconds * 1000L)));
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable t) {
                lastError = t.toString();
                McAgentMod.LOG.warn("[mc-agent] 军团循环异常：{}", t.toString());
                try {
                    Thread.sleep(5000L);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    /**
     * 每轮都对在空中的 SKY_LURE 做一次“还有没有空中目标”的检查：
     * 有就继续咬最近空中目标，没有就回原点收翼。
     */
    private static void airReturnAll(BattleView v) {
        for (ArmyUnit u : v.units) {
            if (!u.alive) continue;
            /*
             * 【2026-12-02 修】目标一死，objective 会从 AIR_SUPREMACY 切回 DEFEND_POINT，
             * 角色重算后 A3 不再是 SKY_LURE，airReturnAll 整段被跳过，A3 保持最后航向
             * 一直滑到 966 格以外才落地。返场是“还在滑翔的鞘翅单位”的职责，不是当前
             * 角色名的职责：只要快照里还带鞘翅，就交给 skySteer；它自己会判 isFallFlying，
             * 已经落地的不会重复操作。
             */
            if (u.role != ArmyUnitRole.SKY_LURE && (u.gear == null || !u.gear.elytra)) continue;
            ArmyTarget best = null;
            /*
             * BattleView 的 enemies 可能比实体死亡晚一拍：靶机已经没了，快照里还留着
             * hp=4 的旧目标，skySteer 就会继续朝旧坐标飞，等快照刷新时 A3 已经冲到
             * 40 格以外、高度只剩 2 格，返不回来。AIR_TARGET 是 refreshAirKills 按
             * 实体 uuid 结账的，它一旦为空就说明这一趟的目标真没了，立刻转返场。
             */
            if (AIR_TARGET.get(u.name) != null) {
                double bestD = Double.MAX_VALUE;
                for (ArmyTarget t : v.enemies) {
                    if (!t.air || t.hp <= 0) continue;
                    double d = t.dist(u.x, u.z);
                    if (d < bestD) { bestD = d; best = t; }
                }
            }
            if (best != null) skySteer(u.name, best);
            else skySteer(u.name, null);
            /*
             * 收翼后还在原点 5~16 格：鞘翅单位落地并不等于归位，最后这一段用走的。
             * 只在已经落地（离地不超过 2 格）且离原点超过 4 格时触发；moveTo 自带
             * manualWalk 互斥和 2 格完成半径，不会每 tick 重发路径。
             */
            double[] home = AIR_HOME.get(u.name);
            if (home != null && u.y <= home[1] + 2.0) {
                double dh = Math.hypot(u.x - home[0], u.z - home[2]);
                if (dh > 4.0) moveTo(u.name, home[0], home[1], home[2], 2.0);
            }
        }
    }

    private static List<String> roster() {
        List<String> out = new ArrayList<>();
        for (EntityPlayerMPFake f : AgentControl.INSTANCE.fakes()) {
            String n = f.getGameProfile().name();
            if (n != null && !n.isEmpty()) out.add(n);
        }
        Collections.sort(out);
        return out;
    }

    /**
     * 编成：按职责摊到联邦/小队；v2 保留已有角色，只有人员变化才重排，避免每轮角色乱跳。
     */
    private static void rebuild(List<String> roster, BattleView view) {
        synchronized (LOCK) {
            /*
             * 4 个联邦是上限，不是死数：8 个人硬拆成 4 个 2 人队，
             * 角色表只剩盾墙/空中诱敌，连 SNIPER 都没有，更不可能放箭。
             * 每个联邦至少凑 4 个人，人少就自动并成 1~2 个联邦。
             */
            int effectiveFeds = Math.min(fedCount, Math.max(1, roster.size() / 4));
            String sig = roster.size() + "|" + String.join(",", roster)
                    + "|" + effectiveFeds + "|" + rolesSpec;
            boolean changed = !sig.equals(rosterSig);
            rosterSig = sig;

            List<ArmyRole> roles = new ArrayList<>();
            for (String s : rolesSpec.split(",")) {
                if (s.trim().isEmpty()) continue;
                ArmyRole r = ArmyRole.parse(s, null);
                if (r != null) roles.add(r);
            }
            while (roles.size() < effectiveFeds) {
                roles.add(ArmyRole.values()[roles.size() % ArmyRole.values().length]);
            }
            if (roles.size() > effectiveFeds) roles = new ArrayList<>(roles.subList(0, effectiveFeds));

            if (feds.size() != roles.size()) {
                feds.clear();
                for (int i = 0; i < roles.size(); i++) {
                    ArmyFederation f = new ArmyFederation("第" + (i + 1) + "联邦·" + roles.get(i).cn, roles.get(i));
                    f.model = fedModel;
                    feds.add(f);
                }
                changed = true;
            }
            for (ArmyFederation f : feds) {
                f.model = fedModel;
                for (ArmySquad s : f.squads) {
                    s.model = squadModel;
                    s.fedForward = f.role.forward;
                }
            }

            List<List<String>> buckets = new ArrayList<>();
            for (int i = 0; i < feds.size(); i++) buckets.add(new ArrayList<>());
            for (int i = 0; i < roster.size(); i++) buckets.get(i % feds.size()).add(roster.get(i));

            for (int fi = 0; fi < feds.size(); fi++) {
                ArmyFederation f = feds.get(fi);
                List<String> mine = buckets.get(fi);
                // 默认 8 人一队，正好吃满 VANGUARD/SHIELD_WALL/SKY_LURE/SNIPER/FLANKER/SUPPORT/MEDIC/SCOUT 八个单兵角色；
                // 10 人 1 联邦就是 2 个 5 人队，20 人 4 联邦就是 5 人队。
                int squads = Math.max(1, (int) Math.ceil(mine.size()
                        / (double) Math.max(1, squadMax)));
                if (squads > Math.max(1, mine.size())) squads = Math.max(1, mine.size());
                boolean squadCountChanged = f.squads.size() != squads;
                while (f.squads.size() < squads) {
                    f.squads.add(new ArmySquad(f.name + "·" + (f.squads.size() + 1) + "队", f.role));
                }
                while (f.squads.size() > squads) f.squads.remove(f.squads.size() - 1);
                for (int si = 0; si < f.squads.size(); si++) {
                    f.squads.get(si).mirror = (si % 2 == 0 ? -1 : 1);
                }
                for (ArmySquad s : f.squads) {
                    s.members.clear();
                    s.model = squadModel;
                }
                for (int i = 0; i < mine.size(); i++) {
                    f.squads.get(i % f.squads.size()).members.add(mine.get(i));
                }
                /*
                 * 每轮都按当前装备重算一次角色，而不是只在名单变化时算。
                 * 否则战斗中给空中诱敌补了鞘翅，角色仍停在 SHIELD_WALL，
                 * skyLaunch 这一整轮都找不到人。
                 */
                for (ArmySquad s : f.squads) {
                    s.fedForward = f.role.forward;
                    Map<String, ArmyUnit.Gear> gear = new LinkedHashMap<>();
                    for (String n : s.members) {
                        ArmyUnit u = view.unit(n);
                        gear.put(n, u == null ? new ArmyUnit.Gear() : u.gear);
                    }
                    LinkedHashMap<String, ArmyUnitRole> newRoles = ArmyUnitRole.assign(s.members, gear);
                    s.roles.clear();
                    s.roles.putAll(newRoles);
                }
                // 把角色写回本轮快照，装备发放/状态报告才能看到真实角色
                for (ArmySquad s : f.squads) {
                    for (Map.Entry<String, ArmyUnitRole> e : s.roles.entrySet()) {
                        ArmyUnit vu = view.unit(e.getKey());
                        if (vu != null) vu.role = e.getValue();
                    }
                }
            }
        }
    }

    /* ------------------------------ 战场采样 ------------------------------ */

    /**
     * 一轮原子快照：假人位置/血量/背包 + 半径内敌对生物。
     * 只在服务器主线程读，工作线程拿到的都是不可变值。
     */
    private static BattleView sample() {
        BattleView v = new BattleView();
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return v;
        final List<ArmyUnit> units = new ArrayList<>();
        final List<ArmyTarget> enemies = new ArrayList<>();
        final double[] center = new double[]{anchorX, anchorY, anchorZ};
        final boolean[] ok = {false};
        try {
            CountDownLatch latch = new CountDownLatch(1);
            srv.execute(() -> {
                try {
                    List<EntityPlayerMPFake> fakes = AgentControl.INSTANCE.fakes();
                    ServerLevel level = null;
                    for (EntityPlayerMPFake fp : fakes) {
                        if (level == null) level = fp.level();
                        String name = fp.getGameProfile().name();
                        if (name == null || name.isEmpty()) continue;
                        ArmyUnit u = new ArmyUnit(name);
                        u.hp = fp.getHealth();
                        u.maxHp = Math.max(1, fp.getMaxHealth());
                        u.x = fp.getX();
                        u.y = fp.getY();
                        u.z = fp.getZ();
                        u.alive = fp.isAlive();
                        u.gear = ArmyUnit.Gear.of(fp);
                        units.add(u);
                    }
                    // 扫描中心跟着队伍走（不是死守指令锚点），否则推进后就看不到敌人
                    if (!units.isEmpty()) {
                        double sx = 0, sy = 0, sz = 0;
                        int sn = 0;
                        for (ArmyUnit u : units) {
                            if (!u.alive) continue;
                            sx += u.x; sy += u.y; sz += u.z; sn++;
                        }
                        if (sn > 0) {
                            center[0] = sx / sn;
                            center[1] = sy / sn;
                            center[2] = sz / sn;
                        }
                    }
                    if (level != null && !Double.isNaN(center[0])) {
                        double r = engageRadius;
                        AABB box = new AABB(center[0] - r, center[1] - r, center[2] - r,
                                center[0] + r, center[1] + r, center[2] + r);
                        /*
                         * 敌对生物判定用 Enemy 标记，不能用 Monster。
                         * 幻翼、恶魂、史莱姆都 implements Enemy 但不继承 Monster；
                         * 旧写法会让整条对空链路连目标都看不见。
                         */
                        List<net.minecraft.world.entity.Mob> mobs = level.getEntitiesOfClass(
                                net.minecraft.world.entity.Mob.class, box,
                                m -> m != null && m.isAlive()
                                        && m instanceof net.minecraft.world.entity.monster.Enemy);
                        for (net.minecraft.world.entity.Mob m : mobs) {
                            String path = pathOfEntity(m);
                            double threat = threatOf(path);
                            double y = m.getY();
                            boolean air = y > center[1] + 4.0
                                    || path.equals("phantom") || path.equals("ghast")
                                    || path.equals("breeze") || path.equals("wither");
                            boolean aoe = path.equals("creeper");
                            enemies.add(new ArmyTarget(
                                    m.getUUID().toString(),
                                    m.getName().getString() + "(" + path + ")",
                                    path, m.getX(), y, m.getZ(),
                                    m.getHealth(), Math.max(1, m.getMaxHealth()),
                                    threat, aoe, air));
                        }
                    }
                    if (engageTarget != null && !engageTarget.isEmpty()) {
                        ServerPlayer p = srv.getPlayerList().getPlayerByName(engageTarget);
                        if (p != null && p.isAlive() && !isFakeName(units, p.getGameProfile().name())) {
                            String path = "player";
                            enemies.add(new ArmyTarget(p.getUUID().toString(),
                                    p.getGameProfile().name() + "(player)", path,
                                    p.getX(), p.getY(), p.getZ(),
                                    p.getHealth(), Math.max(1, p.getMaxHealth()),
                                    threatOf(path), false, p.getY() > center[1] + 4));
                        }
                    }
                    ok[0] = true;
                } catch (Throwable t) {
                    lastError = "采样失败：" + t;
                } finally {
                    latch.countDown();
                }
            });
            latch.await(5, TimeUnit.SECONDS);
        } catch (Throwable t) {
            lastError = "采样超时：" + t;
        }
        if (!ok[0]) {
            v.atMs = System.currentTimeMillis();
            return v;
        }

        v.units = units;
        v.enemies = enemies;
        v.anchorX = Double.isNaN(anchorX) ? center[0] : anchorX;
        /*
         * 没显式给过 y 的时候，锚点的 y 必须跟着队伍实际高度走。
         * 旧写法 anchorY 默认 0：x/z 会退化成队伍中心，y 却固定是 0，
         * 于是队形点全在「地底 150 格」，走路的目标永远到不了，
         * 假人就会贴着地面反复起跳、越跳越偏——外面看到的就是「飘起来」。
         */
        v.anchorY = (anchorYExplicit && !Double.isNaN(anchorY)) ? anchorY : center[1];
        v.anchorZ = Double.isNaN(anchorZ) ? center[2] : anchorZ;
        v.atMs = System.currentTimeMillis();

        double sum = 0;
        int n = 0, elytra = 0;
        for (ArmyUnit u : v.units) {
            if (!u.alive) continue;
            n++;
            sum += u.hpRatio();
            if (u.gear.elytra) elytra++;
        }
        v.aliveUnits = n;
        v.hpRatio = n == 0 ? 0 : sum / n;
        v.elytraCount = elytra;
        for (ArmyTarget t : v.enemies) {
            v.topThreat = Math.max(v.topThreat, t.threat);
            if (t.air) v.airThreat = true;
            if (t.aoe && t.dist(center[0], center[2]) <= 7) v.aoeNear = true;
        }
        return v;
    }

    private static boolean isFakeName(List<ArmyUnit> units, String name) {
        if (name == null) return false;
        for (ArmyUnit u : units) if (u.name.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static void decideObjective(BattleView v) {
        if (!autoObjective && !"AUTO".equalsIgnoreCase(objectiveMode)) {
            objectiveReason = "手动指定：" + currentObjective.cn;
            return;
        }
        /*
         * 制空权是硬规则，不能被模型建议覆盖。
         * 之前 modelObjective=ASSASSINATE 在 6 个敌人以内一直合法，
         * 空中目标已经进表却仍被压成斩首，SKY_LURE 永远等不到 AIR_SUPREMACY。
         */
        if (v.elytraCount > 0 && v.airThreat) {
            currentObjective = ArmyObjective.AIR_SUPREMACY;
            objectiveReason = "制空权：空中目标优先（规则硬裁决）";
            return;
        }
        ArmyObjective auto = ArmyObjective.decide(v);
        if (auto == ArmyObjective.DEFEND_POINT && !v.enemies.isEmpty()) {
            auto = ArmyObjective.FRONTLINE_ANNIHILATION;
        }
        if (auto == ArmyObjective.DISENGAGE_HOME || auto == ArmyObjective.DEFEND_POINT) {
            currentObjective = auto;
            objectiveReason = auto.desc;
            return;
        }
        ArmyObjective model = modelObjective;
        if (model != null && model != ArmyObjective.DISENGAGE_HOME
                && model != ArmyObjective.DEFEND_POINT
                && validFor(model, v)) {
            currentObjective = model;
            objectiveReason = "模型建议：" + model.cn;
            return;
        }
        currentObjective = auto;
        objectiveReason = auto.desc;
    }

    private static boolean validFor(ArmyObjective o, BattleView v) {
        if (o == ArmyObjective.AIR_SUPREMACY) return v.elytraCount > 0;
        if (o == ArmyObjective.ASSASSINATE) return v.enemies.size() <= 6;
        return true;
    }

    /* ------------------------------ 三层模型（只提建议） ------------------------------ */

    /** 军团总司令：云端 API 只回一个战略词，且不覆盖生存/据点两条硬规则。 */
    private static void planCorps(int total) {
        String sys = "你是 Minecraft 军团总司令，只做战略决心。人员 " + total
                + " 人，编成 " + fedCount + " 个联邦（后勤/突击/主力/推进）。";
        String usr = "当前任务：" + currentObjective.cn + "。请只回一个词（"
                + "正面歼灭 / 斩首 / 制空权 / 运动战 / 资源破袭 / 护航），不要解释。";
        String out = null;
        try {
            List<String[]> msgs = new ArrayList<>();
            msgs.add(new String[]{"system", sys});
            msgs.add(new String[]{"user", usr});
            out = Brain.chat(corpsModel.isEmpty() ? fedModel : corpsModel, msgs, 200, 45);
        } catch (Throwable t) {
            lastError = "总司令模型调用失败：" + t;
        }
        ArmyObjective o = ArmyObjective.parse(out, null);
        if (o != null && o != ArmyObjective.DISENGAGE_HOME && o != ArmyObjective.DEFEND_POINT) {
            modelObjective = o;
            lastModelObjectiveAt = System.currentTimeMillis();
        }
        corpsPlan = modelObjective == null ? "规则裁决" : modelObjective.cn;
        McAgentMod.LOG.info("[mc-agent] 军团总司令 → {}", corpsPlan);
    }

    /** 联邦本地模型：只允许在 8 个战术词里选一个建议。 */
    private static void planFeds() {
        List<ArmyFederation> snapshot;
        synchronized (LOCK) {
            snapshot = new ArrayList<>(feds);
        }
        for (ArmyFederation f : snapshot) {
            if (f.size() == 0) continue;
            String prompt = "你是" + f.name + "的本地指挥模型，职责是" + f.role.cn
                    + "。军团决心：" + currentObjective.cn + "。只看战术名词选一个："
                    + "向上诱敌 / 高处固守 / 垂直伏击 / 侧翼包抄 / 掩护风筝 / 诱换 / 正面强压 / 奔袭"
                    + "。只回词，不要解释。";
            String out = localAsk(f.model, prompt, 30);
            ArmyTactic t = ArmyTactic.parse(out, null);
            if (t != null) {
                f.tactic = t;
                f.plan = t.cn;
            } else {
                f.plan = "规则战术";
            }
            f.lastPlanAt = System.currentTimeMillis();
        }
    }

    /** 小队本地模型：只影响行军姿态词，不影响接敌后的硬战术。 */
    private static void planSquads() {
        List<ArmySquad> snapshot = new ArrayList<>();
        synchronized (LOCK) {
            for (ArmyFederation f : feds) snapshot.addAll(f.squads);
        }
        for (ArmySquad s : snapshot) {
            if (s.members.isEmpty()) continue;
            String prompt = "你是" + s.name + "的本地战术模型，职责" + s.role.cn
                    + "，共 " + s.members.size() + " 人。上级战术：" + s.tactic.cn
                    + "。只回一个词：紧密 / 散开 / 突进 / 待命，不要解释。";
            String out = localAsk(s.model, prompt, 30);
            s.stance = pickWord(out, new String[]{"紧密", "散开", "突进", "待命"}, "紧密");
        }
    }

    private static String pickWord(String raw, String[] allowed, String dft) {
        if (raw == null || raw.isEmpty()) return dft;
        for (String a : allowed) if (raw.contains(a)) return a;
        return dft;
    }

    /**
     * 本地模型调用：Ollama 原生 /api/chat 或 OpenAI 兼容端点都认。
     * 端点留空 → 退回 Brain.url()；模型没回/回错都不抛给执行层。
     */
    private static String localAsk(String model, String prompt, int timeoutSec) {
        String ep = localUrl.isEmpty() ? Brain.url() : localUrl;
        if (ep == null || ep.trim().isEmpty()) return null;
        boolean oai = ep.contains("/v1") || ep.contains("chat/completions");
        String url = ep.trim();
        if (oai && !url.endsWith("/chat/completions")) {
            url = (url.endsWith("/") ? url.substring(0, url.length() - 1) : url) + "/chat/completions";
        }
        String body;
        if (oai) {
            body = "{\"model\":\"" + Json.esc(model) + "\",\"stream\":false,\"temperature\":0.2,"
                    + "\"max_tokens\":64,\"messages\":[{\"role\":\"user\",\"content\":\""
                    + Json.esc(prompt) + "\"}]}";
        } else {
            body = "{\"model\":\"" + Json.esc(model) + "\",\"stream\":false,\"think\":false,"
                    + "\"options\":{\"num_predict\":32,\"temperature\":0.2},"
                    + "\"messages\":[{\"role\":\"user\",\"content\":\"" + Json.esc(prompt) + "\"}]}";
        }
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setConnectTimeout(Math.min(6000, timeoutSec * 1000));
            conn.setReadTimeout(Math.max(5000, timeoutSec * 1000));
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String text = readAll(is);
            if (code >= 400) {
                lastError = "本地模型 HTTP " + code;
                return null;
            }
            String content = Json.field(text, "content");
            if (content != null && !content.trim().isEmpty()) lastError = "";
            return content;
        } catch (Throwable t) {
            lastError = "本地模型请求失败：" + t;
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /* ------------------------------ 执行层 ------------------------------ */

    private static void execute(BattleView v) {
        List<ArmyFederation> snapshot;
        synchronized (LOCK) {
            snapshot = new ArrayList<>(feds);
        }
        if (v.units.isEmpty()) return;
        long moved = 0, attacks = 0, bows = 0, supplies = 0;

        /*
         * 全军团只认一个“主目标”：威胁分最高、距离最近的敌人。
         * 只有敌人已经贴到某个小队 6 格内，才允许该小队就近自卫——
         * 否则各打各的，就会被敌人逐个击破（第一轮实机就是这么死的两个人）。
         */
        ArmyTarget principal = v.principal(v.anchorX, v.anchorZ);

        for (ArmyFederation f : snapshot) {
            ArmyStratagem strat = f.manualStratagem != null
                    ? f.manualStratagem
                    : ArmyStratagem.decide(f.role, currentObjective, v);
            f.stratagem = strat;
            ArmyTactic tactic = f.manualTactic != null ? f.manualTactic : strat.tactic;
            f.tactic = tactic;
            f.objectiveCn = currentObjective.cn;

            for (ArmySquad s : f.squads) {
                if (s.members.isEmpty()) continue;
                double cx = squadX(s, v), cz = squadZ(s, v), cy = squadY(s, v);
                ArmyTarget nearest = v.nearest(cx, cz);
                ArmyTarget target = strat.pick(v, cx, cz, principal);
                // 敌人贴脸时允许就近自卫，否则按战略目标规则打
                if (nearest != null && nearest.dist(cx, cz) <= 6.0
                        && (target == null || nearest.dist(cx, cz) < target.dist(cx, cz))) {
                    target = nearest;
                }
                // 目标牵引绳：战略可以挑最弱/最强，但不许跨半张地图追人
                if (target != null && nearest != null && target.dist(cx, cz) > 28.0) {
                    target = nearest;
                }
                double dist = target == null ? 999 : target.dist(cx, cz);

                ArmyFormation form = s.manualFormation;
                if (form == null) {
                    form = strat.formation != null ? strat.formation
                            : ArmyFormation.pick(tactic, v.aoeNear(cx, cz, 7), v.elytraCount > 0);
                }
                // 爆炸物贴脸时，战略/手动队形一律让位于散开保命
                if (form != ArmyFormation.SCATTER && v.aoeNear(cx, cz, 7)) {
                    form = ArmyFormation.SCATTER;
                }
                if (form != s.formation) {
                    String key = s.name + ":" + form.name();
                    long now = System.currentTimeMillis();
                    if (!key.equals(lastFormationKey)
                            && now - lastFormationSwitchAt < FORMATION_SWITCH_COOLDOWN_MS) {
                        form = s.formation; // 防抖：1.5 秒内不许来回跳
                    } else {
                        s.formation = form;
                        lastFormationKey = key;
                        lastFormationSwitchAt = now;
                    }
                }
                s.tactic = tactic;
                /*
                 * 制空权是军团级目标，不是某个联邦的战术。
                 * 旧写法只在 LURE_UPWARD/HOLD_HIGH/VERTICAL_AMBUSH/BAIT_AND_SWITCH 下起飞；
                 * 如果唯一带鞘翅的人恰好分在 LOGISTICS（默认就是 SCREEN_KITE），
                 * 整场对空都不会有一次 skyLaunch。制空权下所有 SKY_LURE 都必须起飞。
                 */
                if (currentObjective == ArmyObjective.AIR_SUPREMACY
                        || tactic == ArmyTactic.LURE_UPWARD || tactic == ArmyTactic.HOLD_HIGH
                        || tactic == ArmyTactic.VERTICAL_AMBUSH || tactic == ArmyTactic.BAIT_AND_SWITCH) {
                    for (String n : s.members) {
                        if (s.roleOf(n) == ArmyUnitRole.SKY_LURE && v.unit(n) != null
                                && v.unit(n).gear.elytra && v.unit(n).gear.fireworks > 0) {
                            skyLaunch(n, target);
                        }
                    }
                }

                if (currentObjective == ArmyObjective.DISENGAGE_HOME) {
                    /*
                     * 撤退不等于白挨打。
                     * 旧写法一进「脱离回防」就只会往后退，敌人贴到身边也不还手，
                     * 外面看到的就是「血一直掉、战报一直 0」，这就是坏了，不是没测到。
                     * 贴脸先还一手，再撤。
                     */
                    if (nearest != null && nearest.dist(cx, cz) <= 3.5) {
                        int[] back = fightSquad(s, v, nearest, nearest.dist(cx, cz));
                        attacks += back[0];
                        bows += back[1];
                    }
                    supplies += retreatSquad(s, v, nearest);
                    continue;
                }
                if (target == null) {
                    supplies += marchSquad(s, v, form);
                    s.state = "行军";
                    s.focus = "";
                    s.note = "按" + form.cn + "队形回锚点";
                    continue;
                }
                // 单队战术性撤退：不是全局崩溃，而是这一路先脱离保存实力
                if (strat.retreatHp > 0 && squadHpRatio(s, v) < strat.retreatHp) {
                    supplies += retreatSquad(s, v, target);
                    s.state = "战术脱离";
                    s.note = strat.cn + "：队均血量低于 " + (int) (strat.retreatHp * 100) + "%";
                    continue;
                }
                // 通用保命线：任何战略下，2 人以下小队被打残/只剩 1 人都不许硬顶
                if (squadHpRatio(s, v) < 0.28 || (squadAlive(s, v) <= 1 && v.enemies.size() >= 2)) {
                    supplies += retreatSquad(s, v, target);
                    s.state = "残队脱离";
                    s.note = "保命优先：存活 " + squadAlive(s, v) + " 人";
                    continue;
                }
                // 固守：敌人还没进圈就不追，避免被钓走
                if (strat.holdGround && dist > 18) {
                    s.state = "固守";
                    s.note = strat.cn + "：敌 " + String.format(Locale.ROOT, "%.1f", dist) + " 格，未进圈";
                    continue;
                }

                if (v.aoeNear(cx, cz, 7)) {
                    s.state = "散开避爆";
                } else if (dist <= MELEE_RANGE) {
                    s.state = "近战";
                } else if (dist <= 18) {
                    s.state = "展开";
                } else {
                    s.state = "接敌";
                }

                supplies += supportActions(s, v);
                int[] done = formationMove(s, v, form, target, dist, strat.standoff);
                moved += done[0];

                int[] fight = fightSquad(s, v, target, dist);
                attacks += fight[0];
                bows += fight[1];

                // 打完就换位：游击/诱敌类战略，近战出手后立刻后撤，不让敌人咬住
                if (strat.hitAndRun && fight[0] > 0 && target != null) {
                    backOff(s, v, target, 5.0);
                    moved += 1;
                }

                s.note = String.format(Locale.ROOT,
                        "%s｜%s 敌 %.1f 格 出手 %d 箭 %d", s.state, strat.cn, dist, fight[0], fight[1]);
            }
        }

        lastMoveCount = moved;
        lastAttackCount = attacks;
        lastBowCount = bows;
        lastSupplyCount = supplies;
        lastCountsAt = System.currentTimeMillis();
        totalMoveCount += moved;
        totalAttackCount += attacks;
        totalBowCount += bows;
        totalSupplyCount += supplies;
        lastReport = String.format(Locale.ROOT,
                "第 %d 轮：敌 %d，我 %d，战略 %s，移动 %d，近战 %d，放箭 %d，补给 %d",
                cycles, v.enemies.size(), v.aliveUnits, currentObjective.cn,
                moved, attacks, bows, supplies);
        lastTickNote = lastReport;
        if (issueKit) issueKits(v);
    }

    /** 小队当前中心（活人平均）。 */
    private static double squadX(ArmySquad s, BattleView v) {
        double sum = 0;
        int n = 0;
        for (String m : s.members) {
            ArmyUnit u = v.unit(m);
            if (u != null && u.alive) { sum += u.x; n++; }
        }
        return n == 0 ? anchorX : sum / n;
    }

    private static double squadZ(ArmySquad s, BattleView v) {
        double sum = 0;
        int n = 0;
        for (String m : s.members) {
            ArmyUnit u = v.unit(m);
            if (u != null && u.alive) { sum += u.z; n++; }
        }
        return n == 0 ? anchorZ : sum / n;
    }

    private static double squadY(ArmySquad s, BattleView v) {
        double sum = 0;
        int n = 0;
        for (String m : s.members) {
            ArmyUnit u = v.unit(m);
            if (u != null && u.alive) { sum += u.y; n++; }
        }
        return n == 0 ? anchorY : sum / n;
    }

    private static double squadHpRatio(ArmySquad s, BattleView v) {
        double sum = 0;
        int n = 0;
        for (String m : s.members) {
            ArmyUnit u = v.unit(m);
            if (u != null && u.alive) { sum += u.hpRatio(); n++; }
        }
        return n == 0 ? 0 : sum / n;
    }

    private static int squadAlive(ArmySquad s, BattleView v) {
        int n = 0;
        for (String m : s.members) {
            ArmyUnit u = v.unit(m);
            if (u != null && u.alive) n++;
        }
        return n;
    }

    /** 无敌人：回锚点按队形站好；后勤顺便发东西。 */
    private static int marchSquad(ArmySquad s, BattleView v, ArmyFormation form) {
        double dirX = 0, dirZ = 1;
        double ox = anchorX + dirX * s.fedForward, oz = anchorZ + dirZ * s.fedForward;
        double oy = anchorYExplicit ? anchorY : squadY(s, v);
        int moved = 0;
        for (int i = 0; i < s.members.size(); i++) {
            String name = s.members.get(i);
            ArmyUnit u = v.unit(name);
            if (u == null || !u.alive) continue;
            ArmyUnitRole role = s.roleOf(name);
            double[] slot = slotFor(form, i, s.members.size(), role, u.gear.elytra, false);
            if (form == ArmyFormation.CIRCLE && role == ArmyUnitRole.FLANKER && s.mirror < 0) {
                slot[1] = -slot[1];
            }
            double fx = ox + dirX * slot[0] - dirZ * slot[1];
            double fz = oz + dirZ * slot[0] + dirX * slot[1];
            double fy = oy + slot[2];
            s.ax = ox; s.ay = oy; s.az = oz;
            if (moveTo(name, fx, fy, fz, 2.2)) moved++;
        }
        return moved;
    }

    /**
     * 阵型移动：以最近的敌人为朝向；近战圈用敌人中心，远程展开用敌人前 4.5 格。
     * standoff > 0 时，推进到该距离就停（消耗战/诱敌不贴脸）。
     */
    private static int[] formationMove(ArmySquad s, BattleView v, ArmyFormation form,
                                       ArmyTarget target, double dist, double standoff) {
        double cx = squadX(s, v), cz = squadZ(s, v), cy = squadY(s, v);
        double hold = standoff > 0 ? standoff : 4.5;
        double dirX = 0, dirZ = 1;
        if (target != null) {
            double dx = target.x - cx, dz = target.z - cz;
            double len = Math.sqrt(dx * dx + dz * dz);
            if (len > 0.001) { dirX = dx / len; dirZ = dz / len; }
        }
        double ox, oz, oy;
        if (form == ArmyFormation.SCATTER) {
            ox = cx; oz = cz; oy = cy;
        } else if (form == ArmyFormation.CIRCLE && target != null) {
            ox = target.x; oz = target.z; oy = target.y;
        } else if (target != null && dist <= 18) {
            ox = target.x - dirX * hold;
            oz = target.z - dirZ * hold;
            oy = target.y;
        } else if (target != null) {
            // 远距离接敌：先推到目标前 18 格，下一轮再进 hold 格展开——不能原地打转
            ox = target.x - dirX * 18;
            oz = target.z - dirZ * 18;
            oy = target.y;
        } else {
            ox = cx; oz = cz; oy = cy;
        }
        // 联邦层只影响“还没接敌”的行军位置；进 18 格后统一按队形/角色收敛
        if (!(form == ArmyFormation.CIRCLE && target != null) && (target == null || dist > 18)) {
            ox += dirX * s.fedForward;
            oz += dirZ * s.fedForward;
        }

        int moved = 0;
        for (int i = 0; i < s.members.size(); i++) {
            String name = s.members.get(i);
            ArmyUnit u = v.unit(name);
            if (u == null || !u.alive) continue;
            ArmyUnitRole role = s.roleOf(name);
            /*
             * 制空权下鞘翅单位已经由 skyLaunch 展翼升空，不能再被 walkTo 拉回地面。
             * walkTo 会重置 onGround/清除 fall-flying，上一版起飞 3 格就被踩回地面。
             */
            if (currentObjective == ArmyObjective.AIR_SUPREMACY
                    && role == ArmyUnitRole.SKY_LURE && u.gear.elytra) {
                continue;
            }
            double[] slot = slotFor(form, i, s.members.size(), role,
                    u.gear.elytra, true);
            if (form == ArmyFormation.CIRCLE && role == ArmyUnitRole.FLANKER && s.mirror < 0) {
                slot[1] = -slot[1];
            }
            /*
             * 保持距离只约束“有远程武器的人”。拿刀的必须自己压到近战圈，
             * 否则整个小队停在 10~12 格，只有狙击手能放箭，近战全程看戏。
             */
            double push = 0;
            if (standoff > MELEE_RANGE && role != ArmyUnitRole.SNIPER
                    && role != ArmyUnitRole.MEDIC && !u.gear.bow) {
                push = Math.max(0, standoff - 5.7 - slot[0]);
            }
            double fx = ox + dirX * (slot[0] + push) - dirZ * slot[1];
            double fz = oz + dirZ * (slot[0] + push) + dirX * slot[1];
            double fy = oy + slot[2];
            if (form == ArmyFormation.SCATTER && target != null
                    && target.dist(fx, fz) < 3.0) {
                fx += dirX * -6; fz += dirZ * -6;
            }
            s.ax = ox; s.ay = oy; s.az = oz;
            if (moveTo(name, fx, fy, fz, 2.2)) moved++;
        }
        return new int[]{moved};
    }

    /**
     * 角色在队形格上的偏置。写死：
     * 先锋再前 1.8；盾墙前 0.9 并左右各让 0.8；狙击后 5；医疗后 4；斥候前 8；
     * 侧翼横向 ±4.5 准备包抄；空中诱敌有鞘翅才抬高，否则跟队形走。
     */
    private static double[] slotFor(ArmyFormation form, int i, int n,
                                    ArmyUnitRole role, boolean airCapable, boolean combat) {
        double[] base = form.slot(i, n);
        double f = base[0], l = base[1], y = form.heightOffset(i, airCapable);
        if (form == ArmyFormation.SCATTER) {
            return new double[]{f, l, y};
        }
        if (form == ArmyFormation.CIRCLE) {
            // 合围不是均匀站圈：先锋卡正面，侧翼在外圈拉宽，狙击/盾墙在内圈
            switch (role) {
                case VANGUARD:
                    return new double[]{3.4, 0, y};
                case FLANKER:
                    return new double[]{f * 1.55, l * 1.55, y};
                case SNIPER:
                    return new double[]{f * 0.75, l * 0.75, y};
                case SHIELD_WALL:
                    return new double[]{f * 0.7, l * 0.7, y};
                default:
                    return new double[]{f, l, y};
            }
        }
        switch (role) {
            case VANGUARD: f += 1.8; break;
            case SHIELD_WALL:
                f += 0.9;
                l += (i % 2 == 0 ? -0.8 : 0.8);
                break;
            case SKY_LURE:
                f += 1.0;
                if (airCapable) y += 2.0;
                break;
            case SNIPER: f -= 5.0; break;
            case SUPPORT: f -= 0.5; break;
            case MEDIC: f -= 4.0; break;
            case FLANKER:
                f += 0.6;
                l += (i % 2 == 0 ? -4.5 : 4.5);
                break;
            case SCOUT: f += 8.0; break;
            default: break;
        }
        return new double[]{f, l, y};
    }

    /**
     * 集火：60% 战斗员压第一目标，其余按 1,2,3… 轮转。
     * 返回每个单位的目标 UUID。医疗/支援不拿刀时也参与轮转，但只会在近身时打。
     */
    private static Map<String, ArmyTarget> assignFocus(ArmySquad s, BattleView v,
                                                       double cx, double cz,
                                                       ArmyTarget primary) {
        List<ArmyTarget> sorted = new ArrayList<>(v.enemies);
        sorted.sort((a, b) -> Double.compare(b.score(cx, cz), a.score(cx, cz)));
        if (primary != null) {
            sorted.remove(primary);
            sorted.add(0, primary);
        }
        Map<String, ArmyTarget> out = new LinkedHashMap<>();
        if (sorted.isEmpty()) return out;
        List<String> fighters = new ArrayList<>();
        for (Map.Entry<String, ArmyUnitRole> e : s.roles.entrySet()) {
            if (e.getValue() == ArmyUnitRole.MEDIC) continue;
            fighters.add(e.getKey());
        }
        int primaryCount = Math.max(1, (int) Math.ceil(fighters.size() * FOCUS_PRIMARY_RATIO));
        for (int i = 0; i < fighters.size(); i++) {
            ArmyTarget t = sorted.get(i < primaryCount ? 0 : i % sorted.size());
            out.put(fighters.get(i), t);
            ArmyUnit u = v.unit(fighters.get(i));
            if (u != null) u.focus = t.label;
        }
        return out;
    }

    /**
     * 一个小队的出手：按角色优先级轮流上，最多 maxAttackers 人。
     * 近战走真实 attack（和 /fight 同一套：lookAt + attack + swing）；
     * 狙击在 6~16 格放真实箭实体，消耗背包里的箭。
     */
    private static int[] fightSquad(ArmySquad s, BattleView v, ArmyTarget nearest, double dist) {
        double cx = squadX(s, v), cz = squadZ(s, v);
        Map<String, ArmyTarget> focus = assignFocus(s, v, cx, cz, nearest);
        if (focus.isEmpty()) return new int[]{0, 0};

        ArmyUnitRole[] order = {
                ArmyUnitRole.VANGUARD, ArmyUnitRole.FLANKER,
                ArmyUnitRole.SHIELD_WALL, ArmyUnitRole.SKY_LURE,
                ArmyUnitRole.SNIPER, ArmyUnitRole.SUPPORT, ArmyUnitRole.SCOUT
        };
        int attacks = 0, bows = 0;
        for (ArmyUnitRole role : order) {
            if (attacks >= maxAttackers) break;
            for (String name : s.members) {
                if (attacks >= maxAttackers) break;
                if (s.roleOf(name) != role) continue;
                ArmyUnit u = v.unit(name);
                if (u == null || !u.alive) continue;
                ArmyTarget t = focus.get(name);
                if (t == null || t.hp <= 0) continue;
                double d = distanceTo(name, t);
                /*
                 * 空中转向必须在 18 格判定之前跑。
                 * 旧顺序是「d>18 直接 continue」，SKY_LURE 一冲过头就再也收不到
                 * skySteer，只能保持原航向一直飞到 y=-60；这就是上一轮坠机的直接原因。
                 */
                if (role == ArmyUnitRole.SKY_LURE) {
                    skySteer(name, t);
                    if (!t.air) continue; // 空中单位不追地面目标；返场由 skySteer 收翼
                }
                if (d > 18 && role != ArmyUnitRole.SNIPER) continue;

                if (role == ArmyUnitRole.SNIPER && d >= SNIPER_MIN && d <= SNIPER_MAX
                        && u.gear.bow && u.gear.arrows > 0) {
                    if (bowShot(name, t.uuid)) bows++;
                    attacks++;
                    sleepQuiet(250);
                    continue;
                }
                /*
                 * 空中诱敌不是只负责“拉仇恨”。展翼后如果背包里有弓，
                 * 必须在空中也放箭，否则整条制空链路只有地面狙击手在输出。
                 */
                if (role == ArmyUnitRole.SKY_LURE && t.air && d >= SNIPER_MIN && d <= 18.0
                        && u.gear.bow && u.gear.arrows > 0) {
                    if (bowShot(name, t.uuid)) bows++;
                    attacks++;
                    sleepQuiet(250);
                    continue;
                }
                if (d <= MELEE_RANGE) {
                    if (role == ArmyUnitRole.SHIELD_WALL) raiseShield(name);
                    String r = attackEntity(name, t.uuid, engageSeconds);
                    if (role == ArmyUnitRole.SHIELD_WALL) lowerShield(name);
                    // 只统计真正命中的刀；旧代码 miss 也计数，战报会虚高
                    if (r != null && r.startsWith("hit")) attacks++;
                    if (role == ArmyUnitRole.SKY_LURE) {
                        // 打带跑：打完向后退 3 格，把敌人往队形里带
                        EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
                        if (fp != null && nearest != null) {
                            double dx = fp.getX() - nearest.x, dz = fp.getZ() - nearest.z;
                            double len = Math.sqrt(dx * dx + dz * dz);
                            if (len > 0.01) {
                                moveTo(name, fp.getX() + dx / len * 3.0,
                                        fp.getY(), fp.getZ() + dz / len * 3.0, 1.0);
                            }
                        }
                    }
                }
            }
        }
        if (s.focus.isEmpty() && nearest != null) s.focus = nearest.label;
        return new int[]{attacks, bows};
    }

    /** 撤退：横列撤到锚点后方 12 格，盾墙留在最后 4 格断后，医疗在内侧。 */
    /** 打完就撤：从敌人反方向退 dist 格，避免被咬住。 */
    private static void backOff(ArmySquad s, BattleView v, ArmyTarget enemy, double dist) {
        if (enemy == null) return;
        for (String n : s.members) {
            ArmyUnit u = v.unit(n);
            if (u == null || !u.alive) continue;
            double dx = u.x - enemy.x, dz = u.z - enemy.z;
            double len = Math.sqrt(dx * dx + dz * dz);
            if (len < 0.1) { dx = 0; dz = 1; len = 1; }
            moveTo(n, u.x + dx / len * dist, u.y, u.z + dz / len * dist, 0.5);
        }
    }

    private static int retreatSquad(ArmySquad s, BattleView v, ArmyTarget enemy) {
        double cx = squadX(s, v), cz = squadZ(s, v);
        double dirX = 0, dirZ = 1;
        if (enemy != null) {
            double dx = enemy.x - cx, dz = enemy.z - cz;
            double len = Math.sqrt(dx * dx + dz * dz);
            if (len > 0.01) { dirX = dx / len; dirZ = dz / len; }
        }
        double rx = anchorX - dirX * 12, rz = anchorZ - dirZ * 12;
        int moved = 0;
        for (int i = 0; i < s.members.size(); i++) {
            String name = s.members.get(i);
            ArmyUnit u = v.unit(name);
            if (u == null || !u.alive) continue;
            ArmyUnitRole role = s.roleOf(name);
            double lat = (i - (s.members.size() - 1) / 2.0) * 1.6;
            double fwd = 0;
            if (role == ArmyUnitRole.SHIELD_WALL) fwd = 4.0;
            if (role == ArmyUnitRole.MEDIC) fwd = -2.0;
            double fx = rx + dirX * fwd - dirZ * lat;
            double fz = rz + dirZ * fwd + dirX * lat;
            if (moveTo(name, fx, anchorYExplicit ? anchorY : squadY(s, v), fz, 2.2)) moved++;
            if (role == ArmyUnitRole.SHIELD_WALL && enemy != null
                    && distanceTo(name, enemy) <= 4.5) {
                attackEntity(name, enemy.uuid, 1);
            }
        }
        s.state = "断后撤退";
        s.note = "撤向锚点后方 (" + (int) rx + "," + (int) rz + ")";
        supportActions(s, v);
        return moved;
    }

    /* ------------------------------ 物资（真实背包转移） ------------------------------ */

    private static int supportActions(ArmySquad s, BattleView v) {
        int done = 0;
        for (String name : s.members) {
            ArmyUnit u = v.unit(name);
            if (u == null || !u.alive) continue;
            ArmyUnitRole role = s.roleOf(name);
            if (u.hp < 14 && u.gear.food > 0 && eatOne(name)) {
                healOnServer(name, 3.0);
                u.note = "自食 +3";
                done++;
            }
            if (role == ArmyUnitRole.MEDIC) {
                ArmyUnit wounded = null;
                for (String m : s.members) {
                    ArmyUnit x = v.unit(m);
                    if (x == null || !x.alive || x == u) continue;
                    if (x.hp < 12 || x.hpRatio() < 0.6) { wounded = x; break; }
                }
                if (wounded != null) {
                    boolean ok = transferItem(name, wounded.name, "golden_apple", 1);
                    if (!ok) ok = transferItem(name, wounded.name, "bread", 1);
                    if (!ok) ok = transferItem(name, wounded.name, "cooked_beef", 1);
                    if (ok) {
                        healOnServer(wounded.name, 4.0);
                        wounded.note = "医疗补给 +4";
                        done++;
                    } else {
                        u.note = "缺药";
                    }
                }
            } else if (role == ArmyUnitRole.SUPPORT) {
                for (String m : s.members) {
                    ArmyUnit x = v.unit(m);
                    if (x == null || s.roleOf(m) != ArmyUnitRole.SNIPER) continue;
                    if (x.gear.arrows < 8) {
                        if (transferItem(name, m, "arrow", 16)) done++;
                    }
                }
            }
        }
        return done;
    }

    /** 自己吃一口：从背包扣 1 个食物，回 3 血（等价于吃掉一份面包/熟肉的回复量）。 */
    private static boolean eatOne(String name) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return false;
        final boolean[] ok = {false};
        CountDownLatch latch = new CountDownLatch(1);
        srv.execute(() -> {
            try {
                EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
                if (fp == null) return;
                var inv = fp.getInventory();
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    var st = inv.getItem(i);
                    if (st == null || st.isEmpty()) continue;
                    if (!ArmyUnit.Gear.isFood(pathOf(st))) continue;
                    st.shrink(1);
                    if (st.isEmpty()) inv.setItem(i, ItemStack.EMPTY);
                    ok[0] = true;
                    return;
                }
            } catch (Throwable t) {
                lastError = "进食失败：" + t;
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return ok[0];
    }

    /**
     * 从 from 背包真实扣 count 个 path，塞进 to 背包；数量不足返回 false。
     * 只在服务器线程改 Inventory，调用完再回工作线程。
     */
    private static boolean transferItem(String from, String to, String path, int count) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return false;
        final boolean[] ok = {false};
        CountDownLatch latch = new CountDownLatch(1);
        srv.execute(() -> {
            try {
                EntityPlayerMPFake a = AgentControl.INSTANCE.findFake(from);
                EntityPlayerMPFake b = AgentControl.INSTANCE.findFake(to);
                if (a == null || b == null) return;
                int have = 0;
                var inv = a.getInventory();
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    var st = inv.getItem(i);
                    if (st != null && !st.isEmpty() && path.equals(pathOf(st))) {
                        have += st.getCount();
                    }
                }
                if (have < count) return;
                int need = count;
                for (int i = 0; i < inv.getContainerSize() && need > 0; i++) {
                    var st = inv.getItem(i);
                    if (st == null || st.isEmpty() || !path.equals(pathOf(st))) continue;
                    int take = Math.min(need, st.getCount());
                    st.shrink(take);
                    if (st.isEmpty()) inv.setItem(i, net.minecraft.world.item.ItemStack.EMPTY);
                    need -= take;
                }
                var item = net.minecraft.core.registries.BuiltInRegistries.ITEM
                        .getValue(net.minecraft.resources.Identifier.parse("minecraft:" + path));
                b.getInventory().add(new ItemStack(item, count));
                ok[0] = true;
            } catch (Throwable t) {
                lastError = "物资转移失败：" + t;
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return ok[0];
    }

    private static void healOnServer(String name, double amount) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return;
        srv.execute(() -> {
            EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
            if (fp != null && fp.isAlive()) fp.heal((float) amount);
        });
    }

    /* ------------------------------ 真实攻击/弓射 ------------------------------ */

    /**
     * 近战：一次满蓄力攻击。旧实现每 tick 调 attack 后立刻 resetAttackStrengthTicker，
     * 攻击冷却永远是 0，实际伤害只有满伤的零头——这是 20 打 8 还死人的直接原因。
     * 现在每轮每人只打一次，靠 5 秒轮询自然蓄满，不再人为清零。
     */
    private static String attackEntity(String fakeName, String uuid, int seconds) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return null;
        EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(fakeName);
        if (fp == null || !fp.isAlive()) return null;
        final boolean[] hit = {false};
        CountDownLatch latch = new CountDownLatch(1);
        srv.execute(() -> {
            try {
                Entity e = findEntity(uuid);
                if (e == null || !e.isAlive()) return;
                if (fp.distanceToSqr(e) > MELEE_RANGE * MELEE_RANGE) return;
                if (!fp.hasLineOfSight(e)) return;
                fp.lookAt(EntityAnchorArgument.Anchor.EYES, e.getEyePosition());
                float before = e instanceof net.minecraft.world.entity.LivingEntity le ? le.getHealth() : 0f;
                fp.attack(e);
                fp.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                if (e instanceof net.minecraft.world.entity.LivingEntity le) {
                    RewardSystem.recordDamageDealt(fakeName, Math.max(0, before - le.getHealth()),
                            before > 0 && (le.isDeadOrDying() || le.getHealth() <= 0));
                }
                hit[0] = true;
            } catch (Throwable ignored) {
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return hit[0] ? "hit1" : "miss";
    }

    /** 弓射：生成真实 Arrow 实体，从假人眼睛位置射向目标眼睛；扣 1 支箭。 */
    private static boolean bowShot(String fakeName, String uuid) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return false;
        final boolean[] fired = {false};
        CountDownLatch latch = new CountDownLatch(1);
        srv.execute(() -> {
            try {
                EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(fakeName);
                if (fp == null || !fp.isAlive()) return;
                Entity target = findEntity(uuid);
                if (target == null || !target.isAlive()) return;
                ItemStack bow = findItemStack(fp, "bow");
                if (bow == null) bow = findItemStack(fp, "crossbow");
                if (bow == null) return;
                ItemStack arrowItem = findItemStack(fp, "arrow");
                if (arrowItem == null) return;
                float oldXRot = fp.getXRot(), oldYRot = fp.getYRot();
                fp.lookAt(EntityAnchorArgument.Anchor.EYES, target.getEyePosition());
                Vec3 from = fp.getEyePosition();
                Vec3 to = target.getEyePosition();
                double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
                double horiz = Math.sqrt(dx * dx + dz * dz);
                double speed = 2.2;
                double dyAdj = dy + horiz * 0.05; // 轻抬，补偿重力和高速飞行
                net.minecraft.world.entity.projectile.arrow.Arrow arrow =
                        new net.minecraft.world.entity.projectile.arrow.Arrow(
                                fp.level(), fp, bow.copy(), arrowItem.copy());
                arrow.setPos(from.x, from.y - 0.1, from.z);
                arrow.setOwner(fp);
                arrow.shoot(dx, dyAdj, dz, (float) speed, 0.0f);
                arrow.setBaseDamage(7.0);
                fp.level().addFreshEntity(arrow);
                /*
                 * 箭已按目标方向生成，立刻恢复射手的原视角。
                 * 否则 SKY_LURE 射完会保持“抬头 40°”的俯仰角，鞘翅持续爬升，
                 * 幻翼还在地平线，它已经飞到 160 格之外。
                 */
                fp.setXRot(oldXRot);
                fp.setYRot(oldYRot);
                arrowItem.shrink(1);
                fired[0] = true;
            } catch (Throwable t) {
                lastError = "弓射失败：" + t;
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return fired[0];
    }

    private static ItemStack findItemStack(ServerPlayer p, String path) {
        var inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var st = inv.getItem(i);
            if (st != null && !st.isEmpty() && path.equals(pathOf(st))) return st;
        }
        return null;
    }

    /**
     * 空中诱敌真起飞：正常起跳、展翼、放真实烟花助推。
     * 不使用 teleportTo——那一下会把“正常玩家”变成瞬移开挂。
     */
    /** /army/air?on=1|0   开关「假人自己起飞」。不给参数就只读状态。 */
    static String setAirAuto(String v) {
        return setAirAuto(v, null);
    }

    static String setAirAuto(String v, String reset) {
        if (v != null && !v.trim().isEmpty()) {
            String s = v.trim().toLowerCase(Locale.ROOT);
            airAuto = s.equals("1") || s.equals("true") || s.equals("on") || s.equals("yes");
        }
        if (reset != null && (reset.equals("1") || reset.equalsIgnoreCase("true"))) {
            airSorties = 0L;
            airKills = 0L;
            AIR_TARGET.clear();
        }
        return Json.obj("ok", "true", "airAuto", airAuto ? "true" : "false",
                "airSorties", Long.toString(airSorties),
                "airKills", Long.toString(airKills));
    }

    /** 目标已经消失/死亡才算击落；放过箭不算。 */
    private static void refreshAirKills() {
        for (Map.Entry<String, String> e : AIR_TARGET.entrySet()) {
            Entity old = findEntity(e.getValue());
            if (old == null || !old.isAlive()) {
                airKills++;
                AIR_TARGET.remove(e.getKey());
            }
        }
    }

    private static void skyLaunch(String name, ArmyTarget target) {
        /*
         * 默认不许假人自己起飞。
         * 「制空权」和四套空中战术都会把 SKY_LURE 拉进 skyLaunch，
         * 只要发过鞘翅和烟花，它们就会自己一节一节往上飞，
         * 外面看起来就是「一进场全飘走了」。要空战必须显式 /army/air?on=1。
         */
        if (!airAuto) return;
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return;
        /*
         * 先结账再判断目标：目标被打死后，下一轮 target 可能已经变成地面怪，
         * 旧写法在这里直接 return，refreshAirKills 永远不跑，kills 永远 0。
         */
        srv.execute(Army::refreshAirKills);
        if (target == null || !target.air) return;
        long now = System.currentTimeMillis();
        Long last = AIR_LAUNCH_AT.get(name);
        if (last != null && now - last < 1500L) return;
        srv.execute(() -> {
            EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
            if (fp == null || !fp.isAlive()) return;
            ItemStack elytra = findItemStack(fp, "elytra");
            if (elytra == null) return;
            if (!pathOf(fp.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST)).equals("elytra")) {
                fp.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, elytra.copyWithCount(1));
            }
            boolean wasFlying = fp.isFallFlying();
            if (!wasFlying) {
                // 正常玩家只能先跳起来再展翼；用原版跳跃，不是传送。
                if (fp.onGround()) {
                    fp.jumpFromGround();
                    fp.setOnGround(false); // 起跳后的下一 tick 本来就是离地状态
                }
                fp.startFallFlying();
                AIR_HOME.put(name, new double[]{fp.getX(), fp.getY(), fp.getZ()});
                airSorties++;
            }
            double[] home = AIR_HOME.get(name);
            if (home == null) {
                home = new double[]{fp.getX(), fp.getY(), fp.getZ()};
                AIR_HOME.put(name, home);
            }
            String prev = AIR_TARGET.get(name);
            if (prev == null || !prev.equals(target.uuid)) {
                Entity old = prev == null ? null : findEntity(prev);
                if (old == null || !old.isAlive()) {
                    if (prev != null) airKills++;
                    AIR_TARGET.put(name, target.uuid);
                }
            }
            double dxHome = fp.getX() - home[0], dzHome = fp.getZ() - home[2];
            double distHome = Math.sqrt(dxHome * dxHome + dzHome * dzHome);
            boolean far = distHome > AIR_LEASH;
            Vec3 vel = fp.getDeltaMovement();
            /*
             * 旧版每 3 秒无脑放一发烟花，鞘翅被一路顶到 y245、时速几十格，
             * 从幻翼身边穿过去都来不及射。这里只在「刚起飞 / 快失速 /
             * 高度不够」时补推，平飞阶段靠滑翔，才有机会在 6~18 格窗口开弓。
             */
            boolean slow = vel.length() < 0.55;
            boolean below = fp.getY() < target.y - 5.0 && vel.y < 0.25;
            boolean first = last == null;
            if (!first && !slow && !below) return;
            if (!fp.isFallFlying()) return;
            double tx = far ? home[0] : target.x;
            double ty = far ? home[1] + 2.0 : target.y;
            double tz = far ? home[2] : target.z;
            double dx = tx - fp.getX();
            double dz = tz - fp.getZ();
            double horiz = Math.sqrt(dx * dx + dz * dz);
            double dy = ty - fp.getY();
            fp.setYRot((float) Math.toDegrees(Math.atan2(-dx, dz)));
            /*
             * 起飞第一脚要「先拔高再平飞」。旧版直接朝 6 格外的幻翼以 -30° 斜冲，
             * 一发烟花就把人送到目标身后 30 格，6~18 格的射击窗口只有一两 tick。
             * 目标还在头顶时用 -70° 近垂直爬升，爬到同高再交给 skySteer 平飞瞄准。
             */
            boolean climbing = !wasFlying || fp.getY() < target.y - 6.0;
            double pitch = climbing && !far
                    ? -70.0
                    : -Math.toDegrees(Math.atan2(dy, Math.max(horiz, 0.001)));
            fp.setXRot((float) Math.max(-70.0, Math.min(20.0, pitch)));
            ItemStack fireworks = findItemStack(fp, "firework_rocket");
            if (!fp.isFallFlying() || fireworks == null || fireworks.isEmpty()) return;
            /*
             * 不再手搓 FireworkRocketEntity。
             * 原版「右键烟花」走的是 ItemStack.use -> FireworkRocketItem.use：
             * 它自己判断在不在滑翔、自己生成火箭、自己扣一个、自己给推力。
             * 手搓实体等于绕过右键，消耗和朝向都对不上，外行一眼就看出来不像玩家。
             * 所以这里只做一件事：把烟花塞到主手，按原版 use()，再把原手持物放回去。
             */
            ItemStack prevHand = fp.getMainHandItem().copy();
            fp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, fireworks.copyWithCount(1));
            boolean used = fp.getMainHandItem()
                    .use(fp.level(), fp, net.minecraft.world.InteractionHand.MAIN_HAND)
                    .consumesAction();
            fp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, prevHand);
            if (!used) return;      // 没展翼成功的话原版也不会放，这里同样不扣
            fireworks.shrink(1);
            AIR_LAUNCH_AT.put(name, now);
        });
    }

    /** 空中转向：正常玩家靠视线和烟花修正高度，不用传送。 */
    private static void skySteer(String name, ArmyTarget target) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return;
        srv.execute(() -> {
            EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
            if (fp == null || !fp.isAlive() || !fp.isFallFlying()) return;
            double[] home = AIR_HOME.get(name);
            if (home == null) return;
            double dxHome = fp.getX() - home[0], dzHome = fp.getZ() - home[2];
            double distHome = Math.sqrt(dxHome * dxHome + dzHome * dzHome);
            boolean returning = currentObjective != ArmyObjective.AIR_SUPREMACY
                    || target == null || !target.air || distHome > AIR_LEASH;
            double tx, ty, tz;
            if (returning) {
                tx = home[0]; ty = home[1] + 1.0; tz = home[2];
            } else {
                tx = target.x; ty = target.y; tz = target.z;
            }
            double dx = tx - fp.getX();
            double dz = tz - fp.getZ();
            double horiz = Math.sqrt(dx * dx + dz * dz);
            double dy = ty - fp.getY();
            long now = System.currentTimeMillis();
            /*
             * 返场不是滑翔机表演：A3 在 40 格外打死目标时只剩 11 格高度，
             * 只靠滑翔回不了原点，最后撞在 x1070 的墙上。这里按原版右键烟花
             * 补高度（仍然自己扣物品、自己走 use()），把返场变成玩家会做的做法。
             */
            if (returning && target == null && distHome > 16.0 && fp.getY() < home[1] + 30.0) {
                Long last = AIR_LAUNCH_AT.get(name);
                if (last == null || now - last >= 1500L) {
                    ItemStack fw = findItemStack(fp, "firework_rocket");
                    if (fw != null && !fw.isEmpty()) {
                        ItemStack prevHand = fp.getMainHandItem().copy();
                        fp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, fw.copyWithCount(1));
                        boolean used = fp.getMainHandItem()
                                .use(fp.level(), fp, net.minecraft.world.InteractionHand.MAIN_HAND)
                                .consumesAction();
                        fp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, prevHand);
                        if (used) {
                            fw.shrink(1);
                            AIR_LAUNCH_AT.put(name, now);
                        }
                    }
                }
            }
            fp.setYRot((float) Math.toDegrees(Math.atan2(-dx, dz)));
            double pitch = -Math.toDegrees(Math.atan2(dy, Math.max(horiz, 0.001)));
            fp.setXRot((float) Math.max(-35.0, Math.min(35.0, pitch)));
            /*
             * 返场：到原点附近且高度降到 10 格以内就收翼。
             * 不收翼会一直向前滑，A3 上一轮就是这样从 y245 滑到 y=-60。
             * 留 10 格余量是因为鞘翅没有刹车，硬等落到 2.5 格必然会冲过头。
             */
            if (returning && distHome <= 16.0 && fp.getY() <= home[1] + 10.0) {
                /*
                 * 收翼只改姿态，不会把鞘翅的 30 格/秒水平速度清零；上一轮在 x1037
                 * 收翼，靠惯性一直滑到 x1006。这里在收翼前把水平速度压到 15%，
                 * 让 A3 在原点上方近似垂直落下——仍然是游戏内速度修正，不是传送。
                 */
                Vec3 v = fp.getDeltaMovement();
                fp.setDeltaMovement(v.x * 0.15, Math.min(v.y, -0.05), v.z * 0.15);
                fp.stopFallFlying();
                /*
                 * 不在这里删 AIR_HOME：收翼点通常离原点还有 5~15 格，落地后还要走回去。
                 * HOME 留给 airReturnAll 的落地归位逻辑用；下一次 skyLaunch 会覆盖成新起飞点。
                 * AIR_TARGET 仍然要删，避免 refreshAirKills 对已死目标重复结账。
                 */
                AIR_TARGET.remove(name);
            }
        });
    }

    private static void raiseShield(String name) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return;
        srv.execute(() -> {
            EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
            if (fp == null) return;
            if (!fp.getOffhandItem().isEmpty()) {
                fp.startUsingItem(net.minecraft.world.InteractionHand.OFF_HAND);
            }
        });
    }

    private static void lowerShield(String name) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return;
        srv.execute(() -> {
            EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
            if (fp != null) fp.stopUsingItem();
        });
    }

    /* ------------------------------ 移动/装备 ------------------------------ */

    private static boolean moveTo(String name, double x, double y, double z, double minDist) {
        if (manualWalkActive(name)) return false;
        EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
        if (fp == null || !fp.isAlive()) return false;
        if (Math.sqrt(fp.distanceToSqr(x, y, z)) <= minDist) return false;
        String r = AgentControl.INSTANCE.walkTo(name,
                (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), 0, 20000);
        if (r == null) return true;
        String low = r.toLowerCase(Locale.ROOT).replace(" ", "");
        return !low.contains("\"ok\":\"false\"") && !low.contains("\"ok\":false");
    }

    /** 开局补装：只补缺口，不动已有装备；可在配置里关。 */
    private static void issueKits(BattleView v) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null) return;
        srv.execute(() -> {
            for (ArmyUnit u : v.units) {
                if (!u.alive) continue;
                EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(u.name);
                if (fp == null) continue;
                var inv = fp.getInventory();
                boolean hasSword = false, hasShield = false, hasFood = false, hasBow = false;
                boolean hasAxe = false, hasSpear = false;
                int arrows = 0;
                int bestSlot = -1, bestScore = -1;
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    var st = inv.getItem(i);
                    if (st == null || st.isEmpty()) continue;
                    String p = pathOf(st);
                    if (p.endsWith("_sword")) hasSword = true;
                    if (p.endsWith("_axe")) hasAxe = true;
                    if (p.endsWith("_spear")) hasSpear = true;
                    if (ArmyUnit.Gear.isWeapon(p)) {
                        int score = weaponScore(p);
                        if (score > bestScore) { bestScore = score; bestSlot = i; }
                    }
                    if (p.equals("shield")) hasShield = true;
                    if (p.equals("bow") || p.equals("crossbow")) hasBow = true;
                    if (p.equals("arrow") || p.endsWith("tipped_arrow")) arrows += st.getCount();
                    if (ArmyUnit.Gear.isFood(p)) hasFood = true;
                }
                if (!hasSword) {
                    inv.add(new ItemStack(net.minecraft.world.item.Items.IRON_SWORD, 1));
                    bestSlot = inv.getSelectedSlot();
                }
                if (!hasAxe) {
                    inv.add(new ItemStack(net.minecraft.world.item.Items.IRON_AXE, 1));
                }
                if (!hasSpear) {
                    inv.add(new ItemStack(net.minecraft.world.item.Items.IRON_SPEAR, 1));
                }
                if (!hasShield) {
                    inv.add(new ItemStack(net.minecraft.world.item.Items.SHIELD, 1));
                }
                if (!hasFood) {
                    inv.add(new ItemStack(net.minecraft.world.item.Items.BREAD, 8));
                }
                // 狙击位缺弓就发弓；箭按“背包实际数量”补，不能拿快照反复刷
                if (u.role == ArmyUnitRole.SNIPER && !hasBow) {
                    inv.add(new ItemStack(net.minecraft.world.item.Items.BOW, 1));
                }
                if ((hasBow || u.role == ArmyUnitRole.SNIPER) && arrows < 16) {
                    inv.add(new ItemStack(net.minecraft.world.item.Items.ARROW, 16 - arrows));
                }
                // 铁甲四件套：只补空位，不覆盖已有更好的甲
                if (fp.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).isEmpty()) {
                    fp.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,
                            new ItemStack(net.minecraft.world.item.Items.IRON_HELMET, 1));
                }
                if (fp.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).isEmpty()) {
                    fp.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,
                            new ItemStack(net.minecraft.world.item.Items.IRON_CHESTPLATE, 1));
                }
                if (fp.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.LEGS).isEmpty()) {
                    fp.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS,
                            new ItemStack(net.minecraft.world.item.Items.IRON_LEGGINGS, 1));
                }
                if (fp.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).isEmpty()) {
                    fp.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET,
                            new ItemStack(net.minecraft.world.item.Items.IRON_BOOTS, 1));
                }
                if (bestSlot >= 0 && bestSlot < 9) inv.setSelectedSlot(bestSlot);
                equipOffhandShield(fp);
            }
        });
    }

    private static int weaponScore(String p) {
        if (p.equals("mace")) return 20;
        if (p.equals("trident")) return 18;
        if (p.endsWith("netherite_spear")) return 17;
        if (p.endsWith("diamond_spear")) return 15;
        if (p.endsWith("_spear")) return 12;
        if (p.startsWith("netherite")) return 16;
        if (p.startsWith("diamond")) return 14;
        if (p.startsWith("iron")) return 10;
        if (p.startsWith("stone")) return 6;
        return 4;
    }

    private static void equipOffhandShield(ServerPlayer fp) {
        if (!fp.getOffhandItem().isEmpty()) return;
        var inv = fp.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var st = inv.getItem(i);
            if (st != null && !st.isEmpty() && pathOf(st).equals("shield")) {
                fp.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, st.copy());
                st.shrink(1);
                if (st.isEmpty()) inv.setItem(i, ItemStack.EMPTY);
                return;
            }
        }
    }

    /* ------------------------------ 查询/指令 ------------------------------ */

    static String statusJson() {
        BattleView v = lastView;
        StringBuilder tree = new StringBuilder("[");
        synchronized (LOCK) {
            for (int i = 0; i < feds.size(); i++) {
                if (i > 0) tree.append(',');
                tree.append(feds.get(i).json());
            }
        }
        tree.append(']');
        StringBuilder enemies = new StringBuilder("[");
        int shown = 0;
        for (ArmyTarget t : v.enemies) {
            if (shown >= 8) break;
            if (shown > 0) enemies.append(',');
            enemies.append(t.json());
            shown++;
        }
        enemies.append(']');
        return Json.obj(
                "ok", "true",
                "enabled", enabled ? "true" : "false",
                "mode", Json.q("军团 v2：8 角色 × 7 队形 × 23 战略，硬条令驱动"),
                "commander", Json.q(corpsModel.isEmpty() ? fedModel : corpsModel),
                "corpsPlan", Json.q(corpsPlan),
                "objective", Json.q(currentObjective.cn),
                "objectiveName", Json.q(currentObjective.name()),
                "objectiveReason", Json.q(objectiveReason),
                "objectiveMode", Json.q(objectiveMode),
                "engageTarget", Json.q(engageTarget == null ? "" : engageTarget),
                "anchor", Json.obj("x", Json.num(anchorX), "y", Json.num(anchorY), "z", Json.num(anchorZ)),
                "air", Json.obj("auto", airAuto ? "true" : "false",
                        "sorties", Long.toString(airSorties),
                        "kills", Long.toString(airKills),
                        "leash", Json.num(AIR_LEASH)),
                "enemies", enemies.toString(),
                "enemyCount", Integer.toString(v.enemies.size()),
                "aliveUnits", Integer.toString(v.aliveUnits),
                "hpRatio", Json.num(v.hpRatio),
                "cycle", Long.toString(cycles),
                "lastCounts", Json.obj("moved", Long.toString(lastMoveCount),
                        "attacks", Long.toString(lastAttackCount),
                        "bows", Long.toString(lastBowCount),
                        "supplies", Long.toString(lastSupplyCount)),
                "lastCountsAgeSec", lastCountsAt <= 0 ? "null"
                        : Long.toString(Math.max(0L, (System.currentTimeMillis() - lastCountsAt) / 1000L)),
                "lastCountsNote", Json.q("每战略轮刷新一次（intervals.strategy 秒），不是实时计数；0 只代表上一轮没动作"),
                "totals", Json.obj("moved", Long.toString(totalMoveCount),
                        "attacks", Long.toString(totalAttackCount),
                        "bows", Long.toString(totalBowCount),
                        "supplies", Long.toString(totalSupplyCount)),
                "totalsNote", Json.q("本局累计，不随轮次清零；要看「到底打没打过」读这个，别看 lastCounts"),
                "lastReport", Json.q(lastReport),
                "lastTickNote", Json.q(lastTickNote),
                "brain", Json.q(lastBrain),
                "lastError", Json.q(lastError),
                "intervals", Json.obj("tick", Integer.toString(tickSeconds),
                        "strategy", Integer.toString(strategySeconds),
                        "federation", Integer.toString(fedSeconds),
                        "squad", Integer.toString(squadSeconds)),
                "combat", Json.obj("engageRadius", Json.num(engageRadius),
                        "maxAttackers", Integer.toString(maxAttackers),
                        "engageSeconds", Integer.toString(engageSeconds),
                        "meleeRange", Json.num(MELEE_RANGE),
                        "focusPrimaryRatio", Json.num(FOCUS_PRIMARY_RATIO)),
                "tree", tree.toString());
    }

    /** 条令表：把写死在代码里的编制/队形/战术/威胁分原样吐出来。 */
    static String doctrineJson() {
        StringBuilder roles = new StringBuilder("[");
        ArmyUnitRole[] rs = ArmyUnitRole.values();
        for (int i = 0; i < rs.length; i++) {
            if (i > 0) roles.append(',');
            roles.append(Json.obj("name", Json.q(rs[i].name()), "cn", Json.q(rs[i].cn),
                    "duty", Json.q(rs[i].duty),
                    "forwardBias", Json.num(rs[i].forwardBias)));
        }
        roles.append(']');
        StringBuilder forms = new StringBuilder("[");
        ArmyFormation[] fs = ArmyFormation.values();
        for (int i = 0; i < fs.length; i++) {
            if (i > 0) forms.append(',');
            forms.append(Json.obj("name", Json.q(fs[i].name()), "cn", Json.q(fs[i].cn),
                    "desc", Json.q(fs[i].desc)));
        }
        forms.append(']');
        StringBuilder tactics = new StringBuilder("[");
        ArmyTactic[] ts = ArmyTactic.values();
        for (int i = 0; i < ts.length; i++) {
            if (i > 0) tactics.append(',');
            tactics.append(Json.obj("name", Json.q(ts[i].name()), "cn", Json.q(ts[i].cn),
                    "desc", Json.q(ts[i].desc)));
        }
        tactics.append(']');
        StringBuilder objs = new StringBuilder("[");
        ArmyObjective[] os = ArmyObjective.values();
        for (int i = 0; i < os.length; i++) {
            if (i > 0) objs.append(',');
            objs.append(Json.obj("name", Json.q(os[i].name()), "cn", Json.q(os[i].cn),
                    "desc", Json.q(os[i].desc)));
        }
        objs.append(']');
        StringBuilder strats = new StringBuilder("[");
        ArmyStratagem[] ss = ArmyStratagem.values();
        for (int i = 0; i < ss.length; i++) {
            if (i > 0) strats.append(',');
            strats.append(ss[i].json());
        }
        strats.append(']');
        return Json.obj("ok", "true",
                "roles", roles.toString(),
                "formations", forms.toString(),
                "tactics", tactics.toString(),
                "stratagems", strats.toString(),
                "objectives", objs.toString(),
                "rules", Json.obj(
                        "focusFormula", Json.q("威胁分 - 距离×2，降序"),
                        "focusPrimaryRatio", Json.num(FOCUS_PRIMARY_RATIO),
                        "formationCooldownMs", Json.num(FORMATION_SWITCH_COOLDOWN_MS),
                        "meleeRange", Json.num(MELEE_RANGE),
                        "sniperBand", Json.q(SNIPER_MIN + "-" + SNIPER_MAX),
                        "retreatHpRatio", Json.num(RETREAT_HP_RATIO),
                        "formationDecision", Json.q("空中→走廊；AOE→散开；包抄→合围；掩护→横列；奔袭→纵队；强压→箭头；默认楔形"),
                        "objectivePriority", Json.q("无敌人→据点；血<35%→脱离；有鞘翅且敌空→制空；高威胁≤4→斩首；敌多我1.7倍→运动战；否则正面歼灭"),
                        "stratagemPriority", Json.q("无敌人→据险而守；脱离/血<30%→退避三舍；AOE→树上开花；制空→调虎离山/以逸待劳；斩首→擒贼擒王；破袭→釜底抽薪；高威胁≤6→擒贼擒王；敌多1.7倍→混水摸鱼/退避三舍；单敌→关门捉贼；其余按职责声东击西/并敌一向/消耗战"),
                        "threatTable", Json.q("苦力怕82 监守者100 劫掠兽88 恶魂70 烈焰人65 凋灵骷髅62 末影人75 僵尸30 蜘蛛35 骷髅55 默认40")),
                "usage", Json.q("/army/order?objective=正面歼灭|斩首|制空权|据点防御|运动战|脱离回防|资源破袭|护航；"
                        + "/army/formation?name=<队名>&f=WEDGE|LINE|ARROWHEAD|CIRCLE|AIR_CORRIDOR|SCATTER|CONGA；"
                        + "/army/tactic?role=ASSAULT&name=PINCER；"
                        + "/army/stratagem?role=ASSAULT&name=AVOID_STRONG|AUTO"));
    }

    static String planNow() {
        if (!enabled) return Json.obj("ok", "false", "error", Json.q("军团 v2 没启用：先 /army/enable?on=true"));
        startWorker();
        lastStrategyAt = 0L;
        lastFedAt = 0L;
        lastSquadAt = 0L;
        return Json.obj("ok", "true", "note", Json.q("已触发一轮重新规划（战略/联邦/小队），结果稍后看 /army/status"));
    }

    static String order(String obj, String target, Double x, Double y, Double z) {
        if (obj != null && !obj.trim().isEmpty()) {
            if ("AUTO".equalsIgnoreCase(obj.trim())) {
                objectiveMode = "AUTO";
                autoObjective = true;
                modelObjective = null;
            } else {
                ArmyObjective o = ArmyObjective.parse(obj, null);
                if (o == null) {
                    return Json.obj("ok", "false", "error", Json.q("未知战略：" + obj
                            + "；可用 正面歼灭/斩首/制空权/据点防御/运动战/脱离回防/资源破袭/护航/AUTO"));
                }
                currentObjective = o;
                objectiveMode = "MANUAL";
                autoObjective = false;
                manualObjectiveWord = o.cn;
            }
        }
        engageTarget = (target == null || target.trim().isEmpty()) ? null : target.trim();
        if (x != null && !x.isNaN()) anchorX = x;
        if (y != null && !y.isNaN()) { anchorY = y; anchorYExplicit = true; }
        if (z != null && !z.isNaN()) anchorZ = z;
        lastStrategyAt = 0L;
        return Json.obj("ok", "true", "objective", Json.q(currentObjective.cn),
                "objectiveMode", Json.q(objectiveMode),
                "engageTarget", Json.q(engageTarget == null ? "" : engageTarget),
                "anchor", Json.obj("x", Json.num(anchorX), "y", Json.num(anchorY), "z", Json.num(anchorZ)));
    }

    /** 手动指定某个小队队形，立刻生效（用于验证 7 种几何）。 */
    static String forceFormation(String squadName, String f) {
        ArmyFormation form = null;
        if (f != null) {
            String t = f.trim().toUpperCase(Locale.ROOT);
            for (ArmyFormation x : ArmyFormation.values()) {
                if (x.name().equals(t) || x.cn.equals(f.trim())) form = x;
            }
        }
        if (form == null) return Json.obj("ok", "false",
                "error", Json.q("未知队形 " + f + "；可用 WEDGE/LINE/ARROWHEAD/CIRCLE/AIR_CORRIDOR/SCATTER/CONGA"));
        String target = squadName == null ? "" : squadName.trim();
        synchronized (LOCK) {
            for (ArmyFederation fed : feds) {
                for (ArmySquad s : fed.squads) {
                    if (target.isEmpty() || s.name.equalsIgnoreCase(target)
                            || fed.name.equalsIgnoreCase(target)) {
                        s.manualFormation = form;
                        s.formation = form;
                    }
                }
            }
        }
        lastFormationSwitchAt = System.currentTimeMillis();
        lastFormationKey = "";
        return Json.obj("ok", "true", "formation", Json.q(form.name()),
                "note", Json.q("已锁定队形；/army/formation?f=clear 解除"));
    }

    static String clearFormation() {
        synchronized (LOCK) {
            for (ArmyFederation fed : feds) {
                for (ArmySquad s : fed.squads) s.manualFormation = null;
            }
        }
        return Json.obj("ok", "true", "note", Json.q("已解除队形锁定，回到硬条令自动选"));
    }

    /** 手动指定某个联邦/职责的战术（仍受撤退硬规则压制）。 */
    static String forceTactic(String roleOrFed, String nameOrTactic) {
        ArmyTactic t = ArmyTactic.parse(nameOrTactic, null);
        if (t == null) return Json.obj("ok", "false",
                "error", Json.q("未知战术 " + nameOrTactic));
        String key = roleOrFed == null ? "" : roleOrFed.trim();
        int matched = 0;
        synchronized (LOCK) {
            for (ArmyFederation fed : feds) {
                if (key.isEmpty() || fed.role.name().equalsIgnoreCase(key)
                        || fed.role.cn.equals(key) || fed.name.equalsIgnoreCase(key)) {
                    fed.manualTactic = t;
                    fed.tactic = t;
                    matched++;
                }
            }
        }
        if (matched == 0) {
            return Json.obj("ok", "false", "matched", "0",
                    "error", Json.q("没有匹配的联邦/职责：" + key));
        }
        return Json.obj("ok", "true", "tactic", Json.q(t.name()), "tacticCn", Json.q(t.cn),
                "matched", Integer.toString(matched),
                "note", Json.q("/army/tactic?role=AUTO 解除"));
    }

    static String clearTactic() {
        synchronized (LOCK) {
            for (ArmyFederation fed : feds) fed.manualTactic = null;
        }
        return Json.obj("ok", "true", "note", Json.q("已解除战术锁定"));
    }

    /** 手动指定某个联邦/职责的战略（孙子/三十六计库；仍受撤退硬规则压制）。 */
    static String forceStratagem(String roleOrFed, String nameOrStratagem) {
        ArmyStratagem st = ArmyStratagem.parse(nameOrStratagem, null);
        if (st == null) return Json.obj("ok", "false",
                "error", Json.q("未知战略 " + nameOrStratagem));
        String key = roleOrFed == null ? "" : roleOrFed.trim();
        int matched = 0;
        synchronized (LOCK) {
            for (ArmyFederation fed : feds) {
                if (key.isEmpty() || fed.role.name().equalsIgnoreCase(key)
                        || fed.role.cn.equals(key) || fed.name.equalsIgnoreCase(key)) {
                    fed.manualStratagem = st;
                    fed.stratagem = st;
                    matched++;
                }
            }
        }
        return Json.obj("ok", matched > 0 ? "true" : "false", "stratagem", Json.q(st.name()),
                "stratagemCn", Json.q(st.cn), "source", Json.q(st.source),
                "matched", Integer.toString(matched),
                "note", Json.q(matched > 0 ? "/army/stratagem?name=AUTO 解除"
                        : "没有匹配的联邦/职责：" + key));
    }

    static String clearStratagem() {
        synchronized (LOCK) {
            for (ArmyFederation fed : feds) fed.manualStratagem = null;
        }
        return Json.obj("ok", "true", "note", Json.q("已解除战略锁定"));
    }

    static String report() {
        return Json.obj("ok", "true", "cycle", Long.toString(cycles),
                "objective", Json.q(currentObjective.cn),
                "reason", Json.q(objectiveReason),
                "enemyCount", Integer.toString(lastView.enemies.size()),
                "report", Json.q(lastReport),
                "lastError", Json.q(lastError));
    }

    /** 单兵排障：血量、装备、所在联邦/小队/角色，全部来自实时快照。 */
    static String unitInfo(String name) {
        if (name == null || name.trim().isEmpty()) {
            return Json.obj("ok", "false", "error", Json.q("缺少参数 name"));
        }
        BattleView v = sample();
        ArmyUnit u = v.unit(name.trim());
        if (u == null) {
            return Json.obj("ok", "false", "error", Json.q("快照里没有这个假人：" + name));
        }
        String fedName = "", squadName = "", unitRole = "";
        synchronized (LOCK) {
            for (ArmyFederation f : feds) {
                for (ArmySquad s : f.squads) {
                    if (s.members.contains(u.name)) {
                        fedName = f.name; squadName = s.name;
                        unitRole = s.roleOf(u.name).name();
                        break;
                    }
                }
                if (!fedName.isEmpty()) break;
            }
        }
        return Json.obj("ok", "true", "unit", u.json(),
                "federation", Json.q(fedName), "squad", Json.q(squadName),
                "unitRole", Json.q(unitRole));
    }

    /** 按职责权重发补给（现实里就是往背包里塞，之后由医疗/支援真实转移）。 */
    static String supply(String item, int count) {
        if (item == null || item.trim().isEmpty()) return Json.obj("ok", "false", "error", Json.q("缺少参数 item"));
        String path = item.trim();
        if (path.contains(":")) path = path.substring(path.indexOf(':') + 1);
        int total = clamp(count, 1, 64);
        List<ArmyFederation> snapshot;
        synchronized (LOCK) {
            snapshot = new ArrayList<>(feds);
        }
        if (snapshot.isEmpty()) return Json.obj("ok", "false", "error", Json.q("军团还没编成：先 /army/enable 并保证有假人"));
        long given = 0;
        for (ArmyFederation f : snapshot) {
            if (f.size() == 0) continue;
            int per = Math.max(1, (int) Math.round(total * f.share));
            for (ArmySquad s : f.squads) {
                for (String name : s.members) {
                    AgentControl.INSTANCE.giveFake(name, path, per);
                    given++;
                }
            }
        }
        return Json.obj("ok", "true", "item", Json.q(path),
                "members", Long.toString(given), "note", Json.q("已按联邦份额发到各人背包"));
    }

    /* ------------------------------ 小工具 ------------------------------ */

    private static double distanceTo(String name, ArmyTarget t) {
        EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
        if (fp == null) return 999;
        return Math.sqrt(fp.distanceToSqr(t.x, t.y, t.z));
    }

    private static Entity findEntity(String uuid) {
        MinecraftServer srv = AgentControl.INSTANCE.server();
        if (srv == null || uuid == null) return null;
        try {
            UUID id = UUID.fromString(uuid);
            for (ServerLevel l : srv.getAllLevels()) {
                Entity e = l.getEntity(id);
                if (e != null) return e;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String pathOf(ItemStack st) {
        if (st == null || st.isEmpty()) return "";
        try {
            return net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .getKey(st.getItem()).getPath();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String pathOfEntity(Entity e) {
        try {
            return net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                    .getKey(e.getType()).getPath();
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /** 怪物威胁分表（写死，来源参考稿 MobProfile.threatScore 的取值区间并按本包调参）。 */
    private static double threatOf(String path) {
        if (path == null) return 40;
        return switch (path) {
            case "warden" -> 100;
            case "ender_dragon", "wither" -> 100;
            case "ravager" -> 88;
            case "creeper" -> 82;
            case "piglin_brute", "zoglin" -> 78;
            case "enderman" -> 75;
            case "ghast", "elder_guardian" -> 70;
            case "blaze", "phantom" -> 65;
            case "wither_skeleton" -> 62;
            case "evoker", "illusioner", "shulker" -> 60;
            case "vindicator" -> 58;
            case "skeleton", "stray", "breeze" -> 55;
            case "hoglin", "guardian" -> 50;
            case "pillager", "bogged" -> 52;
            case "drowned", "zombified_piglin", "magma_cube" -> 40;
            case "spider" -> 35;
            case "husk" -> 32;
            case "zombie", "zombie_villager" -> 30;
            case "cave_spider" -> 30;
            case "slime", "endermite" -> 25;
            case "silverfish" -> 20;
            case "player" -> 80;
            default -> 40;
        };
    }

    private static void writeConfig(String key, String value) throws IOException {
        File f = new File("config/mcagent.properties");
        if (!f.exists()) return;
        List<String> lines = new ArrayList<>();
        boolean hit = false;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().startsWith(key + "=")) {
                    lines.add(key + "=" + value);
                    hit = true;
                } else {
                    lines.add(line);
                }
            }
        }
        if (!hit) lines.add(key + "=" + value);
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            for (int i = 0; i < lines.size(); i++) {
                w.write(lines.get(i));
                w.write("\n");
            }
        }
    }

    private static boolean bool(Properties p, String k, boolean dft) {
        String v = p.getProperty(k);
        return v == null ? dft : Boolean.parseBoolean(v.trim());
    }

    private static int intOf(Properties p, String k, int dft) {
        String v = p.getProperty(k);
        if (v == null) return dft;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return dft;
        }
    }

    private static double dblOf(Properties p, String k, double dft) {
        String v = p.getProperty(k);
        if (v == null) return dft;
        try {
            return Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            return dft;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double clampD(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
