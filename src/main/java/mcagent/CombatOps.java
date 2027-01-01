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
 * v12 的运维层：背包管理、性能限流、卡住检测、信号总线、HTTP 反馈环、
 * 学习引擎（敌人画像 + 自身训练，真落盘）、动态武器评估。
 *
 * 全部为纯 Java（只碰 java.io / java.nio），不引用任何 Minecraft 类，
 * 因此离线用例可以直接断言（含落盘 → 重载 → 数值一致）。
 */
final class CombatOps {

    private CombatOps() {
    }

    static String f2(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    static String f6(double v) {
        return String.format(java.util.Locale.ROOT, "%.4f", v);
    }

    /* ==================================================================== */
    /*  1) 背包管理                                                          */
    /* ==================================================================== */

    public static final class Backpack {
        private final CombatDoctrine.Config cfg;

        public Backpack(CombatDoctrine.Config cfg) {
            this.cfg = cfg;
        }

        /**
         * 返回按优先级排序的管理动作；战斗中的只保留紧急项。
         * 注意：DROP_* 仅在 allowDrop=true 时返回 —— 自动丢东西等于删用户物品，
         * 必须由玩家显式触发（/manage?drop=true），默认绝不做。
         */
        public List<String> actions(List<CombatData.ItemInfo> inv, boolean inCombat, boolean allowDrop) {
            List<String> out = new ArrayList<>();
            if (inv == null) return out;

            if (inCombat) {
                if (hasBrokenWeapon(inv)) out.add("EMERGENCY_SWAP_WEAPON");
                return out;
            }

            out.add("PICKUP");
            if (allowDrop && hasJunk(inv)) out.add("DROP_JUNK");
            if (needsWeaponUpgrade(inv)) out.add("SWAP_WEAPON");
            if (needsArmorUpgrade(inv)) out.add("SWAP_ARMOR");
            if (allowDrop && hasLowValue(inv) && cfg.lowValueDrop) out.add("DROP_LOW_VALUE");
            if (hasUnstacked(inv)) out.add("ORGANIZE_STACKS");
            if (hasDamagedArmor(inv)) out.add("REPAIR_ARMOR");
            return out;
        }

        public static int value(CombatData.ItemInfo it) {
            String id = it.id;
            switch (it.kind) {
                case WEAPON:
                    if (id.contains("netherite")) return 100;
                    if (id.contains("diamond")) return 80;
                    if (id.contains("iron")) return 60;
                    if (id.contains("golden") || id.contains("gold")) return 40;
                    if (id.contains("stone")) return 30;
                    return 20;
                case ARMOR:
                    if (id.contains("netherite")) return 100;
                    if (id.contains("diamond")) return 80;
                    if (id.contains("iron")) return 60;
                    if (id.contains("golden") || id.contains("gold")) return 30;
                    return 20;
                case FOOD:
                    if (id.contains("enchanted_golden_apple")) return 100;
                    if (id.contains("golden_apple")) return 90;
                    if (id.contains("apple")) return 50;
                    return 30;
                case POTION:
                    if (id.contains("healing")) return 80;
                    if (id.contains("strength")) return 70;
                    if (id.contains("speed")) return 60;
                    return 40;
                case EXPLOSIVE:
                    if (id.contains("crystal")) return 90;
                    if (id.contains("tnt")) return 60;
                    return 40;
                case MATERIAL:
                    if (id.contains("netherite")) return 100;
                    if (id.contains("diamond")) return 80;
                    if (id.contains("iron_ingot")) return 50;
                    return 20;
                case UTILITY:
                    if (id.contains("totem")) return 100;
                    if (id.contains("pearl")) return 60;
                    return 25;
                default:
                    return 5;
            }
        }

        public static boolean hasBrokenWeapon(List<CombatData.ItemInfo> inv) {
            for (CombatData.ItemInfo it : inv) {
                if (it.kind == CombatTypes.ItemKind.WEAPON && it.isBroken()) return true;
            }
            return false;
        }

        public static boolean hasJunk(List<CombatData.ItemInfo> inv) {
            for (CombatData.ItemInfo it : inv) if (it.kind == CombatTypes.ItemKind.JUNK) return true;
            return false;
        }

        public static boolean needsWeaponUpgrade(List<CombatData.ItemInfo> inv) {
            CombatData.WeaponStats best = CombatData.Catalog.bestMelee(inv);
            return best != null && best.totalMelee() >= 8;
        }

        public static boolean needsArmorUpgrade(List<CombatData.ItemInfo> inv) {
            int pieces = 0;
            for (CombatData.ItemInfo it : inv) {
                if (it.kind == CombatTypes.ItemKind.ARMOR && !it.id.contains("shield")) pieces++;
            }
            return pieces > 0 && pieces < 4;
        }

        public static boolean hasLowValue(List<CombatData.ItemInfo> inv) {
            for (CombatData.ItemInfo it : inv) if (value(it) < 10) return true;
            return false;
        }

        public static boolean hasUnstacked(List<CombatData.ItemInfo> inv) {
            for (CombatData.ItemInfo it : inv) {
                if (it.isStackable() && it.quantity > 1 && it.quantity < 64) return true;
            }
            return false;
        }

        public static boolean hasDamagedArmor(List<CombatData.ItemInfo> inv) {
            for (CombatData.ItemInfo it : inv) {
                if (it.kind == CombatTypes.ItemKind.ARMOR && it.isLowDurability()) return true;
            }
            return false;
        }

        /** 缺补给：食物 < 4 或药水 < 2。 */
        public static boolean lowSupplies(List<CombatData.ItemInfo> inv) {
            int food = 0, potion = 0;
            for (CombatData.ItemInfo it : inv) {
                if (it.kind == CombatTypes.ItemKind.FOOD) food += it.quantity;
                if (it.kind == CombatTypes.ItemKind.POTION) potion += it.quantity;
            }
            return food < 4 || potion < 2;
        }
    }

    /* ==================================================================== */
    /*  2) 性能限流（去重缓存 + 空中/爆炸节流）                              */
    /* ==================================================================== */

    public static final class Performance {
        private final CombatDoctrine.Config cfg;
        private final Map<String, long[]> cache = new LinkedHashMap<>();
        private long lastAirborne = Long.MIN_VALUE / 4;
        private long lastExplosion = Long.MIN_VALUE / 4;
        private int evictions;

        public Performance(CombatDoctrine.Config cfg) {
            this.cfg = cfg;
        }

        /** 同 key 在 ttl 内直接复用布尔结果（态势去重）。 */
        public boolean cached(String key, long nowMs, long ttlMs, java.util.function.BooleanSupplier supplier) {
            prune(nowMs);
            long[] row = cache.get(key);
            if (row != null && nowMs - row[0] < ttlMs) return row[1] == 1;
            boolean ok = supplier.getAsBoolean();
            cache.put(key, new long[]{nowMs, ok ? 1 : 0});
            return ok;
        }

        private void prune(long nowMs) {
            if (cache.size() <= 128) return;
            Iterator<Map.Entry<String, long[]>> it = cache.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, long[]> e = it.next();
                if (nowMs - e.getValue()[0] > 1000) {
                    it.remove();
                    evictions++;
                }
            }
        }

        public boolean canAirborne(long nowMs) {
            return nowMs - lastAirborne > cfg.airborneThrottleTicks * 50L;
        }

        public void markAirborne(long nowMs) {
            lastAirborne = nowMs;
        }

        public boolean canExplosion(long nowMs) {
            return nowMs - lastExplosion > cfg.explosionThrottleTicks * 50L;
        }

        public void markExplosion(long nowMs) {
            lastExplosion = nowMs;
        }

        public int cacheSize() { return cache.size(); }
        public int evictions() { return evictions; }
    }

    /* ==================================================================== */
    /*  3) 卡住检测                                                          */
    /* ==================================================================== */

    public static final class Pathfinder {
        private final CombatDoctrine.Config cfg;
        private double lx, ly, lz;
        private boolean started;
        private int stuckTicks;
        private boolean stuck;

        public Pathfinder(CombatDoctrine.Config cfg) {
            this.cfg = cfg;
        }

        /** 返回 true = 本次判定为"卡住"（连续 stuckTicks 次位移不足 0.1 格）。 */
        public boolean update(double x, double y, double z) {
            if (!started) {
                lx = x; ly = y; lz = z;
                started = true;
                return false;
            }
            double d2 = (x - lx) * (x - lx) + (y - ly) * (y - ly) + (z - lz) * (z - lz);
            if (d2 > 0.01) {
                stuckTicks = 0;
                stuck = false;
                lx = x; ly = y; lz = z;
                return false;
            }
            stuckTicks++;
            if (stuckTicks > cfg.pathfinderStuckTicks) {
                stuck = true;
                return true;
            }
            return false;
        }

        public boolean stuck() { return stuck; }
        public int stuckTicks() { return stuckTicks; }

        public void reset() {
            stuckTicks = 0;
            stuck = false;
            started = false;
        }

        public double randomTurn(Random rnd) {
            if (rnd.nextDouble() < cfg.pathfinderRandomTurnChance) {
                return (rnd.nextDouble() - 0.5) * Math.PI * 2;
            }
            return 0;
        }
    }

    /* ==================================================================== */
    /*  4) 信号总线                                                          */
    /* ==================================================================== */

    public interface SignalSink {
        void chat(CombatTypes.Signal type, String text);
    }

    public static final class SignalBus {
        private final CombatDoctrine.Config cfg;
        private SignalSink sink;
        private final List<String> recent = new ArrayList<>();
        private long lastMs;
        private int thisTick;
        private int suppressed;

        public SignalBus(CombatDoctrine.Config cfg) {
            this.cfg = cfg;
        }

        public void setSink(SignalSink sink) {
            this.sink = sink;
        }

        /** 冷却内最多 signalMaxPerTick 条；超出丢弃并计数。 */
        public boolean emit(CombatTypes.Signal type, long nowMs, String text) {
            /* 原实现把"冷却窗"和"每 tick 上限"用 && 串在一起，且 resetTick() 从不被调用
             * → thisTick 只增不减，跑一会儿之后每条信号都要等满冷却窗才放行。
             * 现按语义拆开：每 tick 上限只看 thisTick（由 CombatBrain 每 tick 清零），
             * 冷却窗只约束"会广播到聊天栏的信号"，避免刷屏。 */
            if (thisTick >= cfg.signalMaxPerTick) {
                suppressed++;
                return false;
            }
            if (type != null && type.broadcast()
                    && lastMs > 0 && nowMs - lastMs < cfg.signalCooldownTicks * 50L) {
                suppressed++;
                return false;
            }
            thisTick++;
            lastMs = nowMs;
            recent.add(type.name());
            while (recent.size() > 30) recent.remove(0);
            if (type.broadcast() && sink != null) {
                sink.chat(type, text == null ? type.msg : text);
            }
            return true;
        }

        public void resetTick() { thisTick = 0; }

        public int suppressed() { return suppressed; }

        public List<String> recent() { return new ArrayList<>(recent); }
    }

    /* ==================================================================== */
    /*  5) HTTP 网关 / 反馈环                                                */
    /* ==================================================================== */

    /** 请求计数与健康判定（对应参考实现的 HttpGateway）。 */
    public static final class HttpGateway {
        private final CombatDoctrine.Config cfg;
        private int requests;
        private int fails;
        private long lastRequestMs;

        public HttpGateway(CombatDoctrine.Config cfg) {
            this.cfg = cfg;
        }

        public void request(boolean ok) {
            requests++;
            if (!ok) fails++;
            lastRequestMs = System.currentTimeMillis();
        }

        public int requests() { return requests; }
        public int fails() { return fails; }
        public long lastRequestMs() { return lastRequestMs; }
        public boolean healthy() { return fails < cfg.healthCheckFailThreshold; }
    }

    public static final class HttpFeedback {
        private final CombatDoctrine.Config cfg;
        private int okCount;
        private int failCount;      /* 健康检查窗口内的失败数 */
        private int totalFails;     /* 累计失败数，用于降频判定 */
        private long totalLatency;
        private boolean throttled;
        private int healthChecks;

        public HttpFeedback(CombatDoctrine.Config cfg) {
            this.cfg = cfg;
        }

        public void record(long latencyMs, boolean ok) {
            if (ok) {
                okCount++;
                totalLatency += Math.max(0, latencyMs);
            } else {
                failCount++;
                totalFails++;
            }
            if (failCount >= cfg.healthCheckFailThreshold) {
                healthChecks++;
                failCount = 0;
            }
            /* 降频按"最近 20 次"的滑动窗口判：原来用累计成功率，一旦早期失败攒多了，
             * 就算后面全成功也永远回不到 50% 以上——而 throttled 又会让我们少发请求，
             * 少发就更难攒成功，形成死锁。 */
            window.addLast(ok);
            while (window.size() > WINDOW) window.removeFirst();
            if (window.size() >= MIN_SAMPLES) {
                int good = 0;
                for (Boolean b : window) if (b) good++;
                throttled = (double) good / window.size() < 0.5;
            } else {
                throttled = false;
            }
        }

        /** 滑动窗口长度：判定"现在是不是该降频"只最近 20 次说了算。 */
        public static final int WINDOW = 20;
        /** 最少要攒够这么多次才谈降频，避免两三次抖动就限速。 */
        public static final int MIN_SAMPLES = 6;
        private final java.util.ArrayDeque<Boolean> window = new java.util.ArrayDeque<>();

        /** 窗口内成功率（排障用）。 */
        public double windowRate() {
            if (window.isEmpty()) return 1.0;
            int good = 0;
            for (Boolean b : window) if (b) good++;
            return (double) good / window.size();
        }

        public double successRate() {
            int total = okCount + totalFails;
            return total > 0 ? (double) okCount / total : 1.0;
        }

        public boolean throttled() { return throttled; }

        public long averageLatency() {
            return okCount > 0 ? totalLatency / okCount : 0;
        }

        public int healthChecks() { return healthChecks; }
    }

    /* ==================================================================== */
    /*  6) 学习引擎（真落盘）                                                */
    /* ==================================================================== */

    public static final class Learning {
        private final CombatDoctrine.Config cfg;
        private final File dir;
        private final Map<String, CombatData.EnemyProfile> enemies = new LinkedHashMap<>();
        private final CombatData.SelfTraining self = new CombatData.SelfTraining();
        private long lastSaveMs;

        public Learning(CombatDoctrine.Config cfg, File dir) {
            this.cfg = cfg;
            this.dir = dir;
            if (dir != null && !dir.exists()) {
                try {
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                } catch (Throwable ignored) {
                }
            }
            load();
        }

        public CombatData.SelfTraining self() { return self; }

        public Map<String, CombatData.EnemyProfile> enemies() {
            return new LinkedHashMap<>(enemies);
        }

        /** 同一敌人的"遭遇"最多每秒记一次：CombatBrain 每 tick 都会调，不节流就把 tick 数当遭遇数。 */
        private static final long ENCOUNTER_DEDUPE_MS = 1000L;
        private final Map<String, Long> lastEncounterMs = new LinkedHashMap<>();
        private final Map<String, Long> lastPatternMs = new LinkedHashMap<>();

        public void encounter(String id, String type) {
            encounter(id, type, System.currentTimeMillis());
        }

        public void encounter(String id, String type, long nowMs) {
            Long last = lastEncounterMs.get(id);
            if (last != null && nowMs - last < ENCOUNTER_DEDUPE_MS) return;
            lastEncounterMs.put(id, nowMs);
            CombatData.EnemyProfile p = enemies.computeIfAbsent(id,
                    k -> new CombatData.EnemyProfile(k, type));
            p.recordEncounter();
        }

        /** 该敌人当前遭遇次数（供用例与快照核对）。 */
        public int encountersOf(String id) {
            CombatData.EnemyProfile p = enemies.get(id);
            return p == null ? 0 : p.encounters;
        }

        /** 直接拿画像对象（只读用途：排障/用例核对衰减与频率）。 */
        public CombatData.EnemyProfile profile(String id) {
            return enemies.get(id);
        }

        /** 只记"这一下打掉了多少血"，不记击杀——以前把每一 tick 的伤害都当击杀记，kills 被灌成天文数字。 */
        public void damage(String id, double dmg) {
            CombatData.EnemyProfile p = enemies.get(id);
            if (p == null || dmg <= 0) return;
            p.recordDealt(dmg);
        }

        public void kill(String id, String weapon, double dmg) {
            CombatData.EnemyProfile p = enemies.get(id);
            if (p != null) {
                p.recordKill();
                p.recordDealt(dmg);
            }
            self.recordWeaponKill(weapon, dmg);
            self.recordWeaponHit(weapon, true);
        }

        public void death(String id, String cause) {
            CombatData.EnemyProfile p = enemies.get(id);
            if (p != null) p.recordDeath();
            self.recordDeathCause(cause);
            self.recordBattle(false);
        }

        public void battleResult(boolean win, String weapon, double dmg) {
            self.recordBattle(win);
            /* 这里原来调 recordWeaponKill：一场仗打完就凭空多记"一次击杀"，还把整场伤害
             * 混进"每次击杀平均伤害"里除以击杀数。击杀由 kill() 逐条记，这里只累计伤害。 */
            if (weapon != null) self.recordWeaponDamage(weapon, dmg);
        }

        public void hit(String weapon, boolean hit) {
            self.recordWeaponHit(weapon, hit);
        }

        public void pattern(String id, String pattern) {
            pattern(id, pattern, System.currentTimeMillis());
        }

        public void pattern(String id, String pattern, long nowMs) {
            String key = id + "|" + pattern;
            Long last = lastPatternMs.get(key);
            if (last != null && nowMs - last < ENCOUNTER_DEDUPE_MS) return;
            lastPatternMs.put(key, nowMs);
            CombatData.EnemyProfile p = enemies.get(id);
            if (p != null) p.recordPattern(pattern);
        }

        public void strategy(String name, boolean ok) {
            self.recordStrategy(name, ok);
        }

        public double enemyThreat(String id) {
            CombatData.EnemyProfile p = enemies.get(id);
            return p == null ? 0.0 : p.threatScore();
        }

        /**
         * 最"值得准备"的敌人：先看威胁分，再看遭遇次数。
         * 用于非战斗时按真实对手画像选武器（而不是笼统的 generic）。
         */
        public String hottestEnemy() {
            String best = null;
            double bestScore = -1;
            for (CombatData.EnemyProfile p : enemies.values()) {
                double s = p.threatScore() + p.encounters * 0.5;
                if (s > bestScore) {
                    bestScore = s;
                    best = p.id;
                }
            }
            return best;
        }

        /** 与 hottestEnemy 同口径，但直接给画像对象（战术引擎要读举盾/远程频率）。 */
        public CombatData.EnemyProfile hottestProfile() {
            CombatData.EnemyProfile best = null;
            double bestScore = -1;
            for (CombatData.EnemyProfile p : enemies.values()) {
                double s = p.threatScore() + p.encounters * 0.5;
                if (s > bestScore) {
                    bestScore = s;
                    best = p;
                }
            }
            return best;
        }

        public String counter(String id) {
            CombatData.EnemyProfile p = enemies.get(id);
            if (p == null) return "none";
            String top = p.topPattern();
            if (top.contains("shield")) return "use_axe";
            if (top.contains("ranged")) return "close_distance";
            if (top.contains("potion")) return "intercept";
            if (top.contains("retreat")) return "pursue";
            if (top.contains("ally_call")) return "focus_alone";
            if (p.kills > p.deaths * 2) return "maintain_strategy";
            if (p.deaths > p.kills * 2) return "change_strategy";
            return "default";
        }

        public String bestWeapon() { return self.bestWeapon(); }
        public String topDeathCause() { return self.topDeathCause(); }
        public double winRate() { return self.winRate(); }

        /**
         * 7 天未接触才衰减，而且**每次衰减后要打点**——
         * 原实现只判"距离上次遭遇 ≥7 天"，而本方法每 100 tick（约 5 秒）被调一次，
         * 于是只要对手 7 天没露面，画像会每 5 秒被乘一次衰减率，几十秒内被抹成 1 次遭遇。
         */
        public void decay() {
            long now = System.currentTimeMillis();
            long day = 86_400_000L;
            for (CombatData.EnemyProfile p : enemies.values()) {
                if (p.lastEncounterMs <= 0) continue;
                long anchor = Math.max(p.lastEncounterMs, p.lastDecayMs);
                if ((now - anchor) / day < 7) continue;
                p.encounters = Math.max(1, (int) Math.round(p.encounters * cfg.learningDecayRate));
                p.kills = Math.max(0, p.kills / 2);
                p.deaths = Math.max(0, p.deaths / 2);
                p.lastDecayMs = now;
            }
        }

        /** 供用例核对衰减节奏（不让测试去改系统时钟）。 */
        public void decay(long nowMs) {
            long day = 86_400_000L;
            for (CombatData.EnemyProfile p : enemies.values()) {
                if (p.lastEncounterMs <= 0) continue;
                long anchor = Math.max(p.lastEncounterMs, p.lastDecayMs);
                if ((nowMs - anchor) / day < 7) continue;
                p.encounters = Math.max(1, (int) Math.round(p.encounters * cfg.learningDecayRate));
                p.kills = Math.max(0, p.kills / 2);
                p.deaths = Math.max(0, p.deaths / 2);
                p.lastDecayMs = nowMs;
            }
        }

        public void periodic(long nowMs) {
            if (nowMs - lastSaveMs > cfg.learningSaveIntervalMs) save();
        }

        /* ---- 落盘：TSV，一行一条，便于人工核对 ---- */

        public synchronized void save() {
            if (dir == null) return;
            try {
                StringBuilder sb = new StringBuilder();
                sb.append("# enemyId\tencounters\tkills\tdeaths\tavgDealt\tavgTaken\tlastMs\ttopPattern\tlastDecayMs\n");
                for (CombatData.EnemyProfile p : enemies.values()) {
                    sb.append(clean(p.id)).append('\t')
                            .append(p.encounters).append('\t')
                            .append(p.kills).append('\t')
                            .append(p.deaths).append('\t')
                            .append(f6(p.avgDealt)).append('\t')
                            .append(f6(p.avgTaken)).append('\t')
                            .append(p.lastEncounterMs).append('\t')
                            .append(clean(p.topPattern())).append('\t').append(p.lastDecayMs).append('\n');
                }
                Files.write(new File(dir, "enemies.tsv").toPath(),
                        sb.toString().getBytes(StandardCharsets.UTF_8));

                StringBuilder s2 = new StringBuilder();
                s2.append("# battles\twins\tlosses\n");
                s2.append(self.battles).append('\t').append(self.wins).append('\t')
                        .append(self.losses).append('\n');
                s2.append("# weapon\tkills\thits\tdamage\taccuracy\ttotalDamage\n");
                for (String w : self.weaponKills.keySet()) {
                    s2.append(clean(w)).append('\t')
                            .append(self.weaponKills.getOrDefault(w, 0)).append('\t')
                            .append(self.weaponHits.getOrDefault(w, 0)).append('\t')
                            .append(f6(self.weaponDamage.getOrDefault(w, 0.0))).append('\t')
                            .append(f6(self.weaponAccuracy.getOrDefault(w, 0.0))).append('\t')
                            .append(f6(self.weaponTotalDamage.getOrDefault(w, 0.0))).append('\n');
                }
                Files.write(new File(dir, "self.tsv").toPath(),
                        s2.toString().getBytes(StandardCharsets.UTF_8));
                lastSaveMs = System.currentTimeMillis();
            } catch (Throwable ignored) {
            }
        }

        public synchronized void load() {
            if (dir == null) return;
            File f = new File(dir, "enemies.tsv");
            if (f.exists()) {
                try {
                    for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                        if (line.isEmpty() || line.startsWith("#")) continue;
                        String[] c = line.split("\t");
                        if (c.length < 7) continue;
                        CombatData.EnemyProfile p = new CombatData.EnemyProfile(c[0], "");
                        p.encounters = i(c[1], 0);
                        p.kills = i(c[2], 0);
                        p.deaths = i(c[3], 0);
                        p.avgDealt = d(c[4], 0);
                        p.avgTaken = d(c[5], 0);
                        p.lastEncounterMs = l(c[6], 0);
                        if (c.length > 7 && !c[7].isEmpty() && !"none".equals(c[7])) {
                            p.patterns.put(c[7], 1);
                        }
                        if (c.length > 8) p.lastDecayMs = l(c[8], 0);
                        enemies.put(p.id, p);
                    }
                } catch (Throwable ignored) {
                }
            }
            File f2 = new File(dir, "self.tsv");
            if (f2.exists()) {
                try {
                    boolean weapons = false;
                    for (String line : Files.readAllLines(f2.toPath(), StandardCharsets.UTF_8)) {
                        if (line.startsWith("# weapon")) { weapons = true; continue; }
                        if (line.isEmpty() || line.startsWith("#")) continue;
                        String[] c = line.split("\t");
                        if (!weapons) {
                            if (c.length < 3) continue;
                            self.battles = i(c[0], 0);
                            self.wins = i(c[1], 0);
                            self.losses = i(c[2], 0);
                        } else {
                            if (c.length < 5) continue;
                            int kills = i(c[1], 0);
                            if (kills > 0) self.weaponKills.put(c[0], kills);
                            int hits = i(c[2], 0);
                            if (hits > 0) self.weaponHits.put(c[0], hits);
                            self.weaponDamage.put(c[0], d(c[3], 0));
                            self.weaponAccuracy.put(c[0], d(c[4], 0));
                            if (c.length > 5) self.weaponTotalDamage.put(c[0], d(c[5], 0));
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        private static String clean(String s) {
            return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
        }

        private static int i(String s, int def) {
            try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return def; }
        }

        private static long l(String s, long def) {
            try { return Long.parseLong(s.trim()); } catch (Throwable t) { return def; }
        }

        private static double d(String s, double def) {
            try { return Double.parseDouble(s.trim()); } catch (Throwable t) { return def; }
        }
    }

    /* ==================================================================== */
    /*  7) 动态武器评估                                                      */
    /* ==================================================================== */

    public static final class WeaponEvaluator {
        private final Learning learning;

        public WeaponEvaluator(Learning learning) {
            this.learning = learning;
        }

        public CombatData.WeaponStats best(List<CombatData.ItemInfo> inv, String enemyId) {
            CombatData.WeaponStats best = null;
            double bestScore = -1;
            for (CombatData.ItemInfo it : inv) {
                CombatData.WeaponStats st = CombatData.Catalog.statsOfItem(it);
                if (st == null || it.isBroken()) continue;
                double s = score(st, it, enemyId);
                if (s > bestScore) {
                    bestScore = s;
                    best = st;
                }
            }
            return best != null ? best : CombatData.Catalog.stats(CombatTypes.Weapon.IRON_SWORD);
        }

        /** 武器评分：伤害×2 + 射程×0.5 + 附魔×3 + 敌人对策加成。 */
        public double score(CombatData.WeaponStats st, CombatData.ItemInfo it, String enemyId) {
            double s = st.totalMelee() * 2.0 + st.range * 0.5 + it.enchantLevel * 3.0;
            String counter = learning == null ? "none" : learning.counter(enemyId);
            if (counter.equals("use_axe") && st.breakShield) s += 20;
            if (counter.equals("close_distance") && st.isMelee()) s += 15;
            if (counter.equals("maintain_strategy")) s += 10;
            if (counter.equals("pursue") && st.isRanged()) s -= 5;
            return s;
        }
    }
}
