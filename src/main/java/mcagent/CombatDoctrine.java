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
 * v12 的判断层之一：配置、世界感知、风格惯性、兵种、战术引擎、22 动作评分。
 *
 * 与参考实现的差别（都是把桩函数补成真逻辑）：
 *   - WorldState 由调用方（AgentControl）用真实世界读数填字段，这里只做合成与判定；
 *   - ConfigManager 真的读写 properties，支持热更新；
 *   - TacticEngine 用全 43 种战术，不是只有 6 种写死的回退。
 */
final class CombatDoctrine {

    private CombatDoctrine() {
    }

    static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    /* ==================================================================== */
    /*  1) 配置（默认值 → 文件 → 热更新）                                    */
    /* ==================================================================== */

    public static final class Config {
        public int maxTargetDistance = 30;
        public int eatHealthThreshold = 40;
        public int potionHealthThreshold = 30;
        public int retreatHealthThreshold = 25;
        public int emergencyHealthThreshold = 15;
        public double whiteHotRatio = 0.30;

        public int maxInventorySize = 36;

        public int styleSwitchCooldownTicks = 200;
        public double styleStabilityPerTick = 0.02;
        public double styleSwitchThreshold = 0.60;

        public int backpackCheckInterval = 10;
        public int healthCheckFailThreshold = 5;

        public int pathfinderStuckTicks = 100;
        public double pathfinderRandomTurnChance = 0.30;

        public long learningSaveIntervalMs = 60_000L;
        public double learningDecayRate = 0.999;
        public int learningShareRadius = 50;

        public int airborneThrottleTicks = 3;
        public int explosionThrottleTicks = 10;

        public int signalCooldownTicks = 20;
        public int signalMaxPerTick = 3;

        /** 默认禁止友伤；玩家显式授权后置 true。 */
        public boolean friendlyFire = false;
        public double friendlyFireSafeDistance = 3.0;
        public double blastSafetyRadius = 4.5;

        /** 默认 false：/manage?drop=true 也只丢垃圾，不碰"低价值物品"（钻石以上绝不自动丢）。 */
        public boolean lowValueDrop = false;

        /** 战局阶段权重与连招编排的开关（关掉即退回"每 tick 独立评分"的老行为，便于对照排障）。 */
        public boolean phaseGating = true;
        public boolean comboEnabled = true;

        private java.io.File file;

        public static Config defaults() {
            return new Config();
        }

        public Config attach(java.io.File f) {
            this.file = f;
            load();
            return this;
        }

        public void load() {
            if (file == null || !file.exists()) return;
            java.util.Properties p = new java.util.Properties();
            try (BufferedReader r = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (Throwable ignored) {
                return;
            }
            maxTargetDistance = i(p, "maxTargetDistance", maxTargetDistance);
            eatHealthThreshold = i(p, "eatHealthThreshold", eatHealthThreshold);
            potionHealthThreshold = i(p, "potionHealthThreshold", potionHealthThreshold);
            retreatHealthThreshold = i(p, "retreatHealthThreshold", retreatHealthThreshold);
            emergencyHealthThreshold = i(p, "emergencyHealthThreshold", emergencyHealthThreshold);
            whiteHotRatio = d(p, "whiteHotRatio", whiteHotRatio);
            styleSwitchCooldownTicks = i(p, "styleSwitchCooldownTicks", styleSwitchCooldownTicks);
            styleStabilityPerTick = d(p, "styleStabilityPerTick", styleStabilityPerTick);
            backpackCheckInterval = i(p, "backpackCheckInterval", backpackCheckInterval);
            pathfinderStuckTicks = i(p, "pathfinderStuckTicks", pathfinderStuckTicks);
            pathfinderRandomTurnChance = d(p, "pathfinderRandomTurnChance", pathfinderRandomTurnChance);
            learningSaveIntervalMs = i(p, "learningSaveIntervalMs", (int) learningSaveIntervalMs);
            airborneThrottleTicks = i(p, "airborneThrottleTicks", airborneThrottleTicks);
            explosionThrottleTicks = i(p, "explosionThrottleTicks", explosionThrottleTicks);
            signalCooldownTicks = i(p, "signalCooldownTicks", signalCooldownTicks);
            signalMaxPerTick = i(p, "signalMaxPerTick", signalMaxPerTick);
            friendlyFire = b(p, "friendlyFire", friendlyFire);
            friendlyFireSafeDistance = d(p, "friendlyFireSafeDistance", friendlyFireSafeDistance);
            blastSafetyRadius = d(p, "blastSafetyRadius", blastSafetyRadius);
            lowValueDrop = b(p, "lowValueDrop", lowValueDrop);
            phaseGating = b(p, "phaseGating", phaseGating);
            comboEnabled = b(p, "comboEnabled", comboEnabled);
        }

        public void save() {
            if (file == null) return;
            java.util.Properties p = new java.util.Properties();
            p.setProperty("maxTargetDistance", String.valueOf(maxTargetDistance));
            p.setProperty("eatHealthThreshold", String.valueOf(eatHealthThreshold));
            p.setProperty("potionHealthThreshold", String.valueOf(potionHealthThreshold));
            p.setProperty("retreatHealthThreshold", String.valueOf(retreatHealthThreshold));
            p.setProperty("emergencyHealthThreshold", String.valueOf(emergencyHealthThreshold));
            p.setProperty("whiteHotRatio", String.valueOf(whiteHotRatio));
            p.setProperty("styleSwitchCooldownTicks", String.valueOf(styleSwitchCooldownTicks));
            p.setProperty("styleStabilityPerTick", String.valueOf(styleStabilityPerTick));
            p.setProperty("backpackCheckInterval", String.valueOf(backpackCheckInterval));
            p.setProperty("pathfinderStuckTicks", String.valueOf(pathfinderStuckTicks));
            p.setProperty("pathfinderRandomTurnChance", String.valueOf(pathfinderRandomTurnChance));
            p.setProperty("learningSaveIntervalMs", String.valueOf(learningSaveIntervalMs));
            p.setProperty("airborneThrottleTicks", String.valueOf(airborneThrottleTicks));
            p.setProperty("explosionThrottleTicks", String.valueOf(explosionThrottleTicks));
            p.setProperty("signalCooldownTicks", String.valueOf(signalCooldownTicks));
            p.setProperty("signalMaxPerTick", String.valueOf(signalMaxPerTick));
            p.setProperty("friendlyFire", String.valueOf(friendlyFire));
            p.setProperty("friendlyFireSafeDistance", String.valueOf(friendlyFireSafeDistance));
            p.setProperty("blastSafetyRadius", String.valueOf(blastSafetyRadius));
            p.setProperty("lowValueDrop", String.valueOf(lowValueDrop));
            p.setProperty("phaseGating", String.valueOf(phaseGating));
            p.setProperty("comboEnabled", String.valueOf(comboEnabled));
            try (BufferedWriter w = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
                p.store(w, "mc-agent combat doctrine v12");
            } catch (Throwable ignored) {
            }
        }

        public void hotReload() {
            load();
        }

        private static int i(java.util.Properties p, String k, int def) {
            try { return Integer.parseInt(p.getProperty(k, String.valueOf(def)).trim()); }
            catch (Throwable t) { return def; }
        }

        private static double d(java.util.Properties p, String k, double def) {
            try { return Double.parseDouble(p.getProperty(k, String.valueOf(def)).trim()); }
            catch (Throwable t) { return def; }
        }

        private static boolean b(java.util.Properties p, String k, boolean def) {
            try { return Boolean.parseBoolean(p.getProperty(k, String.valueOf(def)).trim()); }
            catch (Throwable t) { return def; }
        }
    }

    /* ==================================================================== */
    /*  2) 世界状态（字段由 MC 侧填，判定在此）                               */
    /* ==================================================================== */

    public static final class WorldState {
        public double playerY;
        public double targetY;
        public boolean nearCover;
        public boolean inWater;
        public boolean nearWater;
        public boolean inWeb;
        public boolean nearLava;
        public boolean nearFire;
        public boolean raining;
        public boolean thundering;
        public boolean night;
        public boolean onFire;
        public boolean inNetherOrEnd;
        public int lightLevel = 15;
        public double friendlyDistance = 999;

        public boolean highGround;
        public double combatModifier = 1.0;
        public int hazardLevel;
        public final List<String> effects = new ArrayList<>();

        /** 合成修正项与危害评级。纯函数，便于离线断言。 */
        public void sense() {
            effects.clear();
            combatModifier = 1.0;
            hazardLevel = 0;

            highGround = playerY > targetY + 3.0;
            if (highGround) {
                combatModifier += 0.20;
                effects.add("HIGH_GROUND");
            }
            if (nearCover) {
                combatModifier += 0.10;
                effects.add("COVER");
            }
            if (inWater) {
                combatModifier -= 0.10;
                hazardLevel += 1;
                effects.add("IN_WATER");
            }
            if (inWeb) {
                combatModifier -= 0.20;
                hazardLevel += 1;
                effects.add("IN_WEB");
            }
            if (nearLava) {
                combatModifier -= 0.15;
                hazardLevel += 3;
                effects.add("NEAR_LAVA");
            }
            if (nearFire || onFire) {
                combatModifier -= 0.10;
                hazardLevel += 2;
                effects.add("FIRE");
            }
            if (raining) {
                combatModifier -= 0.10;
                effects.add("RAIN");
            }
            if (thundering) {
                combatModifier -= 0.15;
                hazardLevel += 1;
                effects.add("THUNDER");
            }
            if (night) {
                combatModifier -= 0.05;
                effects.add("NIGHT");
            }
            if (lightLevel < 7) {
                combatModifier -= 0.10;
                effects.add("DARK");
            }
            combatModifier = Math.max(0.4, Math.min(1.6, combatModifier));
        }

        public boolean suitableFor(CombatTypes.Weapon w) {
            if (w == null) return true;
            switch (w) {
                case BOW:
                case CROSSBOW:
                    return !raining;
                case TRIDENT:
                    return inWater || nearWater || raining;
                case END_CRYSTAL:
                    return !raining;
                case TNT:
                    return !nearLava;
                default:
                    return true;
            }
        }

        public CombatTypes.Weapon recommendedWeapon() {
            if (raining) return CombatTypes.Weapon.IRON_SWORD;
            if (highGround) return CombatTypes.Weapon.MACE;
            if (night) return CombatTypes.Weapon.IRON_SWORD;
            if (inWater) return CombatTypes.Weapon.TRIDENT;
            return CombatTypes.Weapon.BOW;
        }

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append("修正×").append(fmt(combatModifier)).append(" 危害").append(hazardLevel);
            if (!effects.isEmpty()) sb.append(' ').append(String.join("|", effects));
            return sb.toString();
        }
    }

    /* ==================================================================== */
    /*  3) 风格惯性                                                          */
    /* ==================================================================== */

    public static final class StyleManager {
        private final Config cfg;
        private final CombatData.StyleParams params;
        private CombatTypes.Style current;
        private double stability;
        private long lastSwitchTick = Long.MIN_VALUE / 4;
        private final List<CombatTypes.Style> history = new ArrayList<>();

        public StyleManager(Config cfg, CombatTypes.Style initial) {
            this.cfg = cfg;
            this.current = initial == null ? CombatTypes.Style.SURVIVOR : initial;
            this.params = new CombatData.StyleParams(this.current);
            history.add(this.current);
        }

        public CombatData.StyleParams params() { return params; }
        public CombatTypes.Style current() { return current; }
        public double stability() { return stability; }

        public void updateStability(boolean performingWell) {
            stability += performingWell ? cfg.styleStabilityPerTick : -cfg.styleStabilityPerTick * 2;
            stability = Math.max(0.0, Math.min(100.0, stability));
        }

        /**
         * 惯性切换：稳定性 ≥ 阈值（打顺了，允许"白热化直切"）或冷却已过，
         * 且新风格收益差 gain ≥ styleSwitchThreshold 才切。
         */
        public boolean trySwitchTo(CombatTypes.Style next, long nowTick, double gain) {
            if (next == null || next == current) return false;
            boolean hot = stability >= cfg.styleSwitchThreshold * 100.0 * 0.5;
            boolean cooled = nowTick - lastSwitchTick >= cfg.styleSwitchCooldownTicks;
            if (!hot && !cooled) return false;
            if (gain < cfg.styleSwitchThreshold) return false;
            forceSwitch(next, nowTick);
            return true;
        }

        public void forceSwitch(CombatTypes.Style next, long nowTick) {
            if (next == null) return;
            current = next;
            params.apply(next);
            stability = 0;
            lastSwitchTick = nowTick;
            history.add(next);
            while (history.size() > 20) history.remove(0);
        }

        public List<CombatTypes.Style> history() { return new ArrayList<>(history); }

        /**
         * 从存档恢复：不写切换历史、不占冷却（那是"上一局的事"），
         * 只把当前风格与累积稳定性搬过来。
         */
        public void restore(CombatTypes.Style st, double stab) {
            if (st == null) return;
            current = st;
            params.apply(st);
            stability = Math.max(0.0, Math.min(100.0, stab));
            lastSwitchTick = Long.MIN_VALUE / 4;
            if (history.isEmpty()) history.add(st);
        }
    }

    /* ==================================================================== */
    /*  4) 兵种                                                              */
    /* ==================================================================== */

    public static final class RoleManager {
        private CombatTypes.Role current;
        private final CombatData.RoleParams params;

        public RoleManager(CombatTypes.Role initial) {
            this.current = initial == null ? CombatTypes.Role.INFANTRY : initial;
            this.params = new CombatData.RoleParams(this.current);
        }

        public CombatData.RoleParams params() { return params; }
        public CombatTypes.Role current() { return current; }

        public void switchRole(CombatTypes.Role r) {
            if (r == null) return;
            current = r;
            params.apply(r);
        }

        /** 装备推断兵种：鞘翅 > 弓 > TNT > 箱子/潜影盒 > 盾 > 默认步兵。 */
        public static CombatTypes.Role detect(List<CombatData.ItemInfo> inv) {
            boolean elytra = false, bow = false, shield = false, tnt = false, chest = false;
            for (CombatData.ItemInfo it : inv) {
                String id = it.id;
                if (id.contains("elytra")) elytra = true;
                if (id.contains("bow") || id.contains("crossbow")) bow = true;
                if (id.contains("shield")) shield = true;
                if (id.contains("tnt")) tnt = true;
                if (id.contains("chest") || id.contains("shulker")) chest = true;
            }
            if (elytra) return CombatTypes.Role.AIRBORNE;
            if (bow) return CombatTypes.Role.ARCHER;
            if (tnt) return CombatTypes.Role.ENGINEER_UNIT;
            if (chest) return CombatTypes.Role.LOGISTICS;
            if (shield) return CombatTypes.Role.INFANTRY;
            return CombatTypes.Role.INFANTRY;
        }
    }

    /* ==================================================================== */
    /*  5) 战术引擎（局势评分 + 历史胜率 + 兵种偏好）                         */
    /* ==================================================================== */

    public static final class TacticEngine {
        private final Config cfg;
        private CombatTypes.Tactic current = CombatTypes.Tactic.HOLD_LINE;
        private CombatTypes.Tactic secondary = CombatTypes.Tactic.HOLD_LINE;
        private long lastSwitchMs = Long.MIN_VALUE / 4;
        private final Map<CombatTypes.Tactic, Integer> ok = new LinkedHashMap<>();
        private final Map<CombatTypes.Tactic, Integer> bad = new LinkedHashMap<>();
        private final Map<CombatTypes.Tactic, Double> score = new LinkedHashMap<>();
        private final Map<CombatTypes.Tactic, Double> lastFinal = new LinkedHashMap<>();
        /** 战局阶段：0 试探 / 1 消耗 / 2 总攻（由优势比与战斗时长推进，不单独对外设阈值）。 */
        private int phase = 1;
        /** 连招：本阶段"开局→中段→收尾"的战术序列（来自当前候选池，只加权重不强制）。 */
        private final java.util.List<CombatTypes.Tactic> combo = new java.util.ArrayList<>();
        private int comboStep = 0;
        private int comboBuildPhase = -1;
        private int comboStepTicks = 0;
        private boolean comboActive = true;
        /** 敌方情报：遭遇里的举盾/远程使用频率，用来抬高针对性战术。 */
        private int enemyShieldUse = 0;
        private int enemyRangedUse = 0;
        private int enemyEncounters = 0;
        private String enemyType = "";
        /** 当前风格：风格决定"这套打法习惯往哪偏"，只加小权重，不改变什么可选。 */
        private CombatTypes.Style styleBias;

        public TacticEngine(Config cfg) {
            this.cfg = cfg;
        }

        public int phase() {
            return phase;
        }

        public String phaseCn() {
            return phaseCnOf(phase);
        }

        public static String phaseCnOf(int p) {
            if (p <= 0) return "试探";
            if (p == 1) return "消耗";
            return "总攻";
        }

        /** 满血 20 点 = 1.0 个战力单位（MC 绝大多数生物/玩家都是 20 点满血）。 */
        public static final double HP_UNIT = 20.0;

        /**
         * 优势比：我方总血量 / 敌方总血量（按人数加权），无敌人时给 3.0 满值。
         *
         * 口径统一说明：两边都必须换算成"满血 20 点 = 1 个战力单位"再比，
         * 原来敌方写法是 `avgEnemyHp / 40.0` 而调用方给的是"比例×20"，最大也只有 20，
         * 于是分母恒被 floor 到 0.5、**敌人残血与否完全不影响优势比**，阶段永远判成总攻。
         */
        public static double advantage(int allyCount, int enemyCount, double allyRatio, double avgEnemyHp) {
            if (enemyCount <= 0) return 3.0;
            double mine = Math.max(0.0, allyRatio) * Math.max(1, allyCount);
            double theirs = Math.max(0.3, avgEnemyHp / HP_UNIT) * enemyCount;
            return mine / theirs;
        }

        /** 阶段判定：只有"明确占优"才喊总攻；久战而不占优反而退回试探（消耗不动就别硬拼）。 */
        public static int phase(int battleTicks, double adv) {
            /* 还没有接战记录（battleTicks<=0）时不凭空判"试探"，按消耗期中性处理，
             * 否则刚照面的一瞬间就把总攻类战术压掉，会让需要势均力敌条件的战术永远轮不到。 */
            if (battleTicks <= 0) return adv >= 1.7 ? 2 : 1;
            if (adv >= 1.7) return 2;
            if (battleTicks >= 240) return 0;
            if (battleTicks < 100 && adv < 1.15) return 0;
            return 1;
        }

        private static double battleTicksOf(Extras ex) {
            return ex == null ? 0 : Math.max(0, ex.battleTicks);
        }

        /** 阶段权重：试探期压住总攻类、鼓励骚扰；总攻期反之。 */
        public static double phaseMul(int phase, CombatTypes.Tactic t) {
            if (t == null) return 1.0;
            boolean push = AGGRESSIVE.contains(t);            boolean harass = HARASS.contains(t);
            if (phase <= 0) {
                if (push) return 0.72;
                if (harass) return 1.18;
                return 1.0;
            }
            if (phase >= 2) {
                if (push) return 1.22;
                if (harass) return 0.80;
                return 1.0;
            }
            return 1.0;
        }

        /** 需要压上全部筹码的战术。 */
        private static final java.util.Set<CombatTypes.Tactic> AGGRESSIVE = new java.util.LinkedHashSet<>(
                java.util.Arrays.asList(
                        CombatTypes.Tactic.FINAL_ASSAULT,
                        CombatTypes.Tactic.ATTACK_SIGNAL,
                        CombatTypes.Tactic.PINCER_ATTACK,
                        CombatTypes.Tactic.DEEP_STRIKE,
                        CombatTypes.Tactic.ENCIRCLE_SWEEP,
                        CombatTypes.Tactic.AMMUNITION_STORM,
                        CombatTypes.Tactic.INFANTRY_ARTILLERY,
                        CombatTypes.Tactic.AQUA_RUSH,
                        CombatTypes.Tactic.AIRSTRIKE));

        /** 低成本骚扰/侦察类战术。 */
        private static final java.util.Set<CombatTypes.Tactic> HARASS = new java.util.LinkedHashSet<>(
                java.util.Arrays.asList(
                        CombatTypes.Tactic.GUERRILLA_HARASS,
                        CombatTypes.Tactic.HIT_AND_RUN,
                        CombatTypes.Tactic.AMBUSH_WAIT,
                        CombatTypes.Tactic.SPECIAL_INFILTRATION,
                        CombatTypes.Tactic.PEARL_FLANK,
                        CombatTypes.Tactic.RECONNAISSANCE,
                        CombatTypes.Tactic.NIGHT_WATCH));

        public CombatTypes.Tactic current() { return current; }
        public CombatTypes.Tactic secondary() { return secondary; }

        /** 上一次 select 的最终候选分（诊断用：哪些战术进了池子却永远赢不了）。 */
        public Map<CombatTypes.Tactic, Double> lastScores() {
            return new LinkedHashMap<>(lastFinal);
        }
        public long lastSwitchMs() { return lastSwitchMs; }

        /** 局势附加条件（第二批战术用得上：地形/道具/敌装/战斗时长）。 */
        public static final class Extras {
            public boolean nearLava;
            public boolean nearWater;
            public boolean hasWeb;
            public boolean hasPearl;
            public boolean hasTotem;
            public boolean hasHeal;
            public boolean enemyShield;
            /** 友方最大血量（默认 20）。用于把"血量绝对值"换成比例，避免满血 20 也触发战地医院。 */
            public double maxAllyHp = 20.0;
            /** 最近敌人距离（默认 6，等于近战接敌距离）。 */
            public double distance = 6.0;
            public boolean hasRanged;
            public boolean hasExplosive;
            public boolean hasShovel;
            public boolean hasShield;
            public boolean nearFire;
            public boolean lowSupplies;
            public boolean hasJunk;
            public boolean enemyRanged;
            public boolean inWater;
            public boolean hasDamagedArmor;
            public int battleTicks;

            public static Extras none() { return new Extras(); }
        }

        /**
         * 局势 → 战术。候选池按局势生成，再叠加：
         *   + 历史胜率加权（0..20）
         *   + 兵种专精（同兵种 +8）
         *   + 优先级（1..26 微调）
         * 取最高分；同分时比原始分，再同分先入者胜（稳定，避免逐 tick 抖动）。
         */
        public CombatTypes.Tactic select(int allyCount, int enemyCount,
                                         double avgAllyHp, double avgEnemyHp,
                                         boolean highGround, boolean night, boolean raining,
                                         boolean surrounded, boolean lowAmmo, boolean needHeal,
                                         CombatTypes.Role role) {
            return select(allyCount, enemyCount, avgAllyHp, avgEnemyHp,
                    highGround, night, raining, surrounded, lowAmmo, needHeal, role, Extras.none());
        }

        public CombatTypes.Tactic select(int allyCount, int enemyCount,
                                         double avgAllyHp, double avgEnemyHp,
                                         boolean highGround, boolean night, boolean raining,
                                         boolean surrounded, boolean lowAmmo, boolean needHeal,
                                         CombatTypes.Role role, Extras ex) {
            score.clear();
            lastFinal.clear();
            if (ex == null) ex = Extras.none();
            add(CombatTypes.Tactic.HOLD_LINE, 50);
            add(CombatTypes.Tactic.KEEP_DISTANCE, 45);
            add(CombatTypes.Tactic.RECONNAISSANCE, 40);
            add(CombatTypes.Tactic.FORTIFY, 40);
            add(CombatTypes.Tactic.SUPPLY_LINE, 35);
            add(CombatTypes.Tactic.FOCUS_FIRE, 35);

            /* ---- 每条战术都必须有真实触发条件：没有条件的就是死战术 ---- */

            /* 步兵线：HOLD_LINE 只负责"势均力敌、无任何特殊条件"的常规接敌 */
            if (enemyCount >= 1 && allyCount == enemyCount && !surrounded
                    && avgAllyHp >= 12 && ex.distance <= 6
                    && !ex.nearLava && !ex.enemyShield && !ex.hasWeb && !ex.inWater && !ex.nearWater) {
                add(CombatTypes.Tactic.HOLD_LINE, 92);
            }
            if (avgEnemyHp < 12 && allyCount > enemyCount) {   /* <60% 血：对面已经被磨残 */
                add(CombatTypes.Tactic.FOCUS_FIRE, 92);
            }
            if (avgEnemyHp < 12 && allyCount <= enemyCount && ex.distance >= 8) {
                add(CombatTypes.Tactic.FLANK_ATTACK, 92);
            }
            if (allyCount >= 2 && enemyCount >= 1 && avgAllyHp < 15 && !surrounded) {
                add(CombatTypes.Tactic.PROTECT_ALLY, 88);
            }

            /* 射手线（按距离分：远=精准，中=压制，近=保持距离） */
            if (ex.hasRanged && enemyCount == 1 && ex.distance >= 10) {
                add(CombatTypes.Tactic.PRECISION_SHOT, 88);
            }
            if (ex.hasRanged && enemyCount >= 2 && enemyCount <= 2 && ex.distance >= 6) {
                add(CombatTypes.Tactic.SUPPRESSIVE_FIRE, 88);
            }
            if (ex.distance >= 8) {
                add(CombatTypes.Tactic.KEEP_DISTANCE, 84);
            }
            if (highGround && ex.hasRanged) {
                add(CombatTypes.Tactic.TOWER_SUPPRESS, 88);
            }

            /* 空军线 */
            if (role == CombatTypes.Role.AIRBORNE) {
                if (highGround && enemyCount >= 2 && !ex.enemyRanged) add(CombatTypes.Tactic.AIRSTRIKE, 90);
                if (ex.enemyRanged) add(CombatTypes.Tactic.AIR_COVER, 88);
                if (ex.lowSupplies && !lowAmmo && !needHeal) add(CombatTypes.Tactic.AIRDROP_SUPPLY, 88);
                if (surrounded) add(CombatTypes.Tactic.EMERGENCY_EVAC, 92);
            }
            if (role == CombatTypes.Role.AIRBORNE && enemyCount >= 2 && !surrounded && ex.enemyRanged) {
                add(CombatTypes.Tactic.LURE_AIR, 90);
            }
            if (night && enemyCount >= 2) add(CombatTypes.Tactic.NIGHT_RAID, 86);
            if (night && role == CombatTypes.Role.LOGISTICS && ex.distance >= 10) add(CombatTypes.Tactic.NIGHT_WATCH, 92);
            if (highGround && enemyCount <= 1) add(CombatTypes.Tactic.DIVE_BOMB, 88);

            /* 工兵线 */
            if (role == CombatTypes.Role.ENGINEER_UNIT && allyCount >= 1
                    && enemyCount >= 2 && !surrounded && ex.distance <= 6
                    && !ex.hasExplosive && allyCount >= enemyCount
                    && !ex.nearWater && !ex.hasWeb) {
                add(CombatTypes.Tactic.ENGINEER_FORT_INFANTRY_DEFEND, 100);
            }
            if (ex.hasShovel && enemyCount >= 2 && !ex.hasExplosive && !highGround) {
                add(CombatTypes.Tactic.PITFALL, 90);
            }
            if (ex.nearWater && !ex.inWater && enemyCount >= 1) {
                add(CombatTypes.Tactic.BRIDGE_BUILD, 96);
            }
            if (ex.inWater) add(CombatTypes.Tactic.AQUA_RUSH, 88);
            if (ex.nearFire) add(CombatTypes.Tactic.FIRE_FIGHT, 88);
            if (surrounded && ex.hasExplosive) add(CombatTypes.Tactic.BLAST_RETREAT, 90);
            if (ex.hasExplosive && enemyCount >= 2 && !surrounded && ex.distance <= 6) {
                add(CombatTypes.Tactic.TNT_AMBUSH, 90);
            }

            /* 后勤线 */
            double allyRatio = ex.maxAllyHp > 0 ? avgAllyHp / ex.maxAllyHp : 1.0;
            if (needHeal && allyRatio < 0.45 && !ex.lowSupplies && enemyCount >= 1) {
                add(CombatTypes.Tactic.FIELD_HOSPITAL, 92);
                if (enemyCount > allyCount) add(CombatTypes.Tactic.RETREAT_ROUTE, 90);
            }
            if (needHeal && allyRatio < 0.45 && ex.lowSupplies && allyCount >= enemyCount) {
                add(CombatTypes.Tactic.EMERGENCY_KIT, 92);
            }
            if (ex.lowSupplies && enemyCount == 0) add(CombatTypes.Tactic.SUPPLY_LINE, 96);
            if (lowAmmo) {
                add(CombatTypes.Tactic.SUPPLY_REQUEST, 88);
                add(CombatTypes.Tactic.LOOT_RECOVERY, 75);
            }
            if (enemyCount == 0 && ex.hasDamagedArmor && !lowAmmo && !ex.lowSupplies) {
                add(CombatTypes.Tactic.REPAIR_STATION, 88);
            }
            if (enemyCount == 0 && ex.hasJunk && !ex.hasDamagedArmor
                    && !ex.lowSupplies && !lowAmmo && ex.distance < 20) {
                add(CombatTypes.Tactic.LOOT_RECOVERY, 88);
            }
            if (role == CombatTypes.Role.LOGISTICS && allyCount >= 1 && avgAllyHp < 15
                    && !needHeal && ex.lowSupplies && !lowAmmo && ex.distance >= 10) {
                add(CombatTypes.Tactic.LOGISTICS_ESCORT, 96);
            }

            /* 指挥线 */
            if (surrounded && ex.hasExplosive && enemyCount >= 1) {
                add(CombatTypes.Tactic.SCORCHED_EARTH, 95);
            }
            if (surrounded && enemyCount >= 1 && role != CombatTypes.Role.AIRBORNE) {
                add(CombatTypes.Tactic.RETREAT_ORDER, 98);
            }
            if (allyCount >= enemyCount + 2 && enemyCount >= 2 && avgEnemyHp < 12) {
                add(CombatTypes.Tactic.ATTACK_SIGNAL, 96);
            }
            if (allyCount > enemyCount && enemyCount == 1) add(CombatTypes.Tactic.FINAL_ASSAULT, 92);
            if (allyCount > enemyCount && enemyCount >= 2 && allyCount <= enemyCount + 1
                    && !surrounded) {
                add(CombatTypes.Tactic.PINCER_ATTACK, 92);
            }
            if (allyCount >= enemyCount + 3 && enemyCount == 1 && ex.distance >= 14) {
                add(CombatTypes.Tactic.DEEP_STRIKE, 98);
            }
            if (enemyCount == allyCount + 1 && allyRatio >= 0.45
                    && role != CombatTypes.Role.AIRBORNE && avgEnemyHp >= 16) {
                add(CombatTypes.Tactic.DEFENSE_COUNTER, 90);
            }
            if (enemyCount > allyCount && allyRatio >= 0.45
                    && role != CombatTypes.Role.AIRBORNE && avgEnemyHp < 16) {
                add(CombatTypes.Tactic.HIT_AND_RUN, 90);
            }
            if (enemyCount > allyCount && night && !surrounded && !highGround && avgEnemyHp < 16 && ex.distance <= 6 && !ex.enemyShield) {
                add(CombatTypes.Tactic.SPECIAL_INFILTRATION, 96);
            }
            if (enemyCount >= allyCount + 2 && avgEnemyHp >= 16 && enemyCount >= 3 && !night) {
                add(CombatTypes.Tactic.GUERRILLA_HARASS, 94);
            }

            /* 联合兵种 */
            if (raining) add(CombatTypes.Tactic.FORTIFY, 85);
            if (night) add(CombatTypes.Tactic.FORTIFY, 70);
            if (highGround && enemyCount >= 2 && enemyCount >= allyCount && ex.distance >= 10 && !ex.hasWeb && !surrounded && !ex.hasPearl
                    && role != CombatTypes.Role.AIRBORNE) {
                add(CombatTypes.Tactic.SIEGE_AMBUSH, 94);
            }
            if (allyCount >= 2 && highGround && role != CombatTypes.Role.AIRBORNE) {
                add(CombatTypes.Tactic.AIR_GROUND_INTEGRATION, 90);
            }
            if (allyCount >= 2 && ex.hasExplosive && ex.distance >= 8) {
                add(CombatTypes.Tactic.INFANTRY_ARTILLERY, 96);
            }
            if (avgEnemyHp < 12 && ex.hasRanged && enemyCount >= 3) {
                add(CombatTypes.Tactic.AMMUNITION_STORM, 90);
            }
            if (avgEnemyHp >= 18 && enemyCount >= 3 && lowAmmo) {
                add(CombatTypes.Tactic.SUPPLY_DENIAL, 90);
            }
            if (enemyCount == 0 && ex.distance >= 20) add(CombatTypes.Tactic.RECONNAISSANCE, 90);

            /* 第二批：道具/地形/敌装 */
            if (ex.enemyShield && ex.hasShield) add(CombatTypes.Tactic.SHIELD_WALL_ADVANCE, 90);
            if (ex.enemyShield && !ex.hasShield) add(CombatTypes.Tactic.ROD_DISARM, 88);
            if (ex.hasWeb && enemyCount >= 2) add(CombatTypes.Tactic.WEB_TRAP, 86);
            if (ex.nearLava && enemyCount >= 1) add(CombatTypes.Tactic.LAVA_FUNNEL, 90);
            if (ex.hasPearl && !surrounded && ex.distance >= 10) add(CombatTypes.Tactic.PEARL_FLANK, 86);
            if (ex.hasTotem && allyRatio < 0.30 && !ex.hasHeal) {
                add(CombatTypes.Tactic.TOTEM_LAST_STAND, 96);
            }
            if (night && !surrounded && ex.distance >= 10 && enemyCount == 1) {
                add(CombatTypes.Tactic.AMBUSH_WAIT, 84);
            }
            if (allyCount == enemyCount + 2) add(CombatTypes.Tactic.ENCIRCLE_SWEEP, 92);
            if (ex.battleTicks > 0 && ex.battleTicks % 400 == 0) {
                add(CombatTypes.Tactic.DEFENSE_COUNTER, 84);
                add(CombatTypes.Tactic.FOCUS_FIRE, 80);
            }

            CombatTypes.Tactic best = null;
            CombatTypes.Tactic second = null;
            double bestScore = -1;
            double bestRaw = -1;
            double secondScore = -1;
            /* 战局阶段：0 试探 / 1 消耗 / 2 总攻。阶段决定"现在该不该压上全部筹码"，
             * 避免开局两三个人就喊总攻、也避免大优还缩着打游击。 */
            double adv = advantage(allyCount, enemyCount, allyRatio, avgEnemyHp);
            /* 无人可打（搜索/补给/整备）时不谈阶段，一律中性，避免把侦察类压下去。 */
            phase = enemyCount <= 0 ? 1 : phase((int) battleTicksOf(ex), adv);
            /* 阶段一变就重排连招；同阶段内按 tick 推进，条件失效（该战术不再可用）也立刻换步。 */
            if (comboBuildPhase != phase || combo.isEmpty()) rebuildCombo();
            /* 有战术已经给出很强的局势信号（原始分 ≥90）时，连招让路：不要用编排去压过明确条件。 */
            double maxRaw = 0;
            for (Double v : score.values()) if (v > maxRaw) maxRaw = v;
            comboActive = maxRaw < 90;
            for (Map.Entry<CombatTypes.Tactic, Double> e : score.entrySet()) {
                CombatTypes.Tactic t = e.getKey();
                double raw = e.getValue() * ((cfg == null || cfg.phaseGating) ? phaseMul(phase, t) : 1.0)
                        + comboBonus(t) + intelBonus(t);
                double v = raw;
                v += winRate(t) * 20.0;
                if (role != null && t.role == role) v += 8.0;
                v += Math.min(26, t.priority) * 0.6;
                /* 直接比原始分：不再钳到 100。钳制会让"局势更强"的战术互相抹平成分数并列，
                 * 并列时只能靠遍历顺序取胜 → 一半战术永远轮不到（实测 24 个）。 */
                double clamped = v;
                lastFinal.put(t, clamped);
                /* 先比钳制后的分；同分时比原始分（否则高局势分会被 100 的上限抹平） */
                if (clamped > bestScore + 1e-9
                        || (Math.abs(clamped - bestScore) < 1e-9 && v > bestRaw)) {
                    if (best != null) {
                        second = best;
                        secondScore = bestScore;
                    }
                    bestScore = clamped;
                    bestRaw = v;
                    best = t;
                } else if (clamped > secondScore + 1e-9) {
                    secondScore = clamped;
                    second = t;
                }
            }
            secondary = second;
            /* 连招推进：这一步打满 COMBO_STEP_TICKS 或它已不在候选池里，就进下一步；
             * 走到尾则回到第一步（同阶段内循环，下一次阶段切换时整体重排）。 */
            if (!combo.isEmpty()) {
                comboStepTicks++;
                boolean gone = !combo.isEmpty() && !score.containsKey(combo.get(comboStep));
                if (gone || comboStepTicks >= COMBO_STEP_TICKS) {
                    comboStep = (comboStep + 1) % combo.size();
                    comboStepTicks = 0;
                }
            }
            if (best != null && best != current) {
                current = best;
                lastSwitchMs = System.currentTimeMillis();
            }
            return current == null ? CombatTypes.Tactic.HOLD_LINE : current;
        }

        private void add(CombatTypes.Tactic t, double v) {
            Double old = score.get(t);
            if (old == null || v > old) score.put(t, v);
        }

        /* ---- 连招：把"选一条战术"升级成"本阶段按顺序打三步" ---- */

        /** 每步持续 tick，默认 80（约 4 秒）。 */
        public static final int COMBO_STEP_TICKS = 80;

        /** 重建连招：从当前候选中挑三步，顺序按"试探→消耗→收尾"的语义排。 */
        private void rebuildCombo() {
            combo.clear();
            comboStep = 0;
            comboStepTicks = 0;
            comboBuildPhase = phase;
            if (cfg != null && !cfg.comboEnabled) return;
            /* 先给"本风格偏好的战术"留一个开场位：风格只影响连招怎样编排，
             * 不动基础分 —— 否则平分场景会被+4压偏，实测饿死 6 条战术。 */
            if (styleBias != null) {
                int injected = 0;
                for (CombatTypes.Tactic t : styleSet(styleBias)) {
                    if (injected >= 2) break;
                    if (!score.containsKey(t) || combo.contains(t)) continue;
                    combo.add(t);
                    injected++;
                }
            }
            if (phase <= 0) {
                pickFor(combo, HARASS);
                pickFor(combo, java.util.Arrays.asList(CombatTypes.Tactic.KEEP_DISTANCE,
                        CombatTypes.Tactic.PROTECT_ALLY));
            } else if (phase >= 2) {
                pickFor(combo, AGGRESSIVE);
                pickFor(combo, java.util.Arrays.asList(CombatTypes.Tactic.FOCUS_FIRE,
                        CombatTypes.Tactic.SHIELD_WALL_ADVANCE, CombatTypes.Tactic.PROTECT_ALLY));
            } else {
                pickFor(combo, java.util.Arrays.asList(CombatTypes.Tactic.DEFENSE_COUNTER,
                        CombatTypes.Tactic.SHIELD_WALL_ADVANCE, CombatTypes.Tactic.HOLD_LINE,
                        CombatTypes.Tactic.DEFENSE_COUNTER, CombatTypes.Tactic.FOCUS_FIRE));
            }
        }

        /** 把候选池里真实可用的战术按给定优先级顺序补进连招，最多 3 步、不重复。 */
        private void pickFor(java.util.List<CombatTypes.Tactic> into, java.util.Collection<CombatTypes.Tactic> prefer) {
            for (CombatTypes.Tactic t : prefer) {
                if (into.size() >= 3) return;
                if (into.contains(t)) continue;
                if (!score.containsKey(t)) continue;
                into.add(t);
            }
        }

        /** 连招当前这一步的加权（不强制覆盖，避免把别的战术饿死）。 */
        private double comboBonus(CombatTypes.Tactic t) {
            if (cfg != null && !cfg.comboEnabled) return 0;
            if (!comboActive || combo.isEmpty()) return 0;
            if (t == combo.get(comboStep)) return 7.0;
            if (comboStep + 1 < combo.size() && t == combo.get(comboStep + 1)) return 3.0;
            return 0;
        }

        /** 敌方情报加权：对手爱举盾就抬缴械/盾墙，爱远程就抬贴脸与压制。 */
        private double intelBonus(CombatTypes.Tactic t) {
            if (enemyEncounters <= 0) return 0;
            double s = 0;
            if (enemyShieldUse >= 2 && enemyShieldUse * 2 >= enemyEncounters) {
                if (t == CombatTypes.Tactic.ROD_DISARM || t == CombatTypes.Tactic.SHIELD_WALL_ADVANCE
                        || t == CombatTypes.Tactic.FIRE_FIGHT) s += 6.0;
            }
            if (enemyRangedUse >= 2 && enemyRangedUse * 2 >= enemyEncounters) {
                if (t == CombatTypes.Tactic.KEEP_DISTANCE || t == CombatTypes.Tactic.PRECISION_SHOT
                        || t == CombatTypes.Tactic.SUPPRESSIVE_FIRE || t == CombatTypes.Tactic.PEARL_FLANK
                        || t == CombatTypes.Tactic.DEEP_STRIKE) s += 6.0;
            }
            return s;
        }

        /**
         * 风格偏好集：风格不再动基础分（实测 +4 会饿死 6 条战术），
         * 只用来决定"连招从哪一步开场"，以及对外展示这套打法习惯。
         */
        private java.util.List<CombatTypes.Tactic> styleSet(CombatTypes.Style st) {
            if (st == null) return java.util.Collections.emptyList();
            switch (st) {
                case BERSERKER:
                    return java.util.Arrays.asList(CombatTypes.Tactic.FINAL_ASSAULT, CombatTypes.Tactic.DEEP_STRIKE,
                            CombatTypes.Tactic.DIVE_BOMB, CombatTypes.Tactic.FLANK_ATTACK,
                            CombatTypes.Tactic.ENCIRCLE_SWEEP, CombatTypes.Tactic.SHIELD_WALL_ADVANCE);
                case GUARDIAN:
                    return java.util.Arrays.asList(CombatTypes.Tactic.HOLD_LINE, CombatTypes.Tactic.FORTIFY,
                            CombatTypes.Tactic.DEFENSE_COUNTER, CombatTypes.Tactic.PROTECT_ALLY,
                            CombatTypes.Tactic.ENGINEER_FORT_INFANTRY_DEFEND, CombatTypes.Tactic.SHIELD_WALL_ADVANCE);
                case SNIPER:
                    return java.util.Arrays.asList(CombatTypes.Tactic.KEEP_DISTANCE, CombatTypes.Tactic.PRECISION_SHOT,
                            CombatTypes.Tactic.TOWER_SUPPRESS, CombatTypes.Tactic.SUPPRESSIVE_FIRE,
                            CombatTypes.Tactic.AMBUSH_WAIT);
                case SKIRMISHER:
                    return java.util.Arrays.asList(CombatTypes.Tactic.GUERRILLA_HARASS, CombatTypes.Tactic.HIT_AND_RUN,
                            CombatTypes.Tactic.PEARL_FLANK, CombatTypes.Tactic.AQUA_RUSH,
                            CombatTypes.Tactic.AMBUSH_WAIT);
                case COMMANDER:
                    return java.util.Arrays.asList(CombatTypes.Tactic.FOCUS_FIRE, CombatTypes.Tactic.ATTACK_SIGNAL,
                            CombatTypes.Tactic.PINCER_ATTACK, CombatTypes.Tactic.INFANTRY_ARTILLERY,
                            CombatTypes.Tactic.AIR_GROUND_INTEGRATION);
                case ENGINEER:
                    return java.util.Arrays.asList(CombatTypes.Tactic.FORTIFY, CombatTypes.Tactic.PITFALL,
                            CombatTypes.Tactic.LAVA_FUNNEL, CombatTypes.Tactic.WEB_TRAP,
                            CombatTypes.Tactic.TNT_AMBUSH, CombatTypes.Tactic.BRIDGE_BUILD);
                case PLUNDERER:
                    return java.util.Arrays.asList(CombatTypes.Tactic.LOOT_RECOVERY, CombatTypes.Tactic.SUPPLY_DENIAL,
                            CombatTypes.Tactic.NIGHT_RAID, CombatTypes.Tactic.SPECIAL_INFILTRATION);
                case SURVIVOR:
                    return java.util.Arrays.asList(CombatTypes.Tactic.EMERGENCY_EVAC, CombatTypes.Tactic.RETREAT_ORDER,
                            CombatTypes.Tactic.RETREAT_ROUTE, CombatTypes.Tactic.TOTEM_LAST_STAND,
                            CombatTypes.Tactic.SCORCHED_EARTH, CombatTypes.Tactic.FIELD_HOSPITAL);
                default:
                    return java.util.Collections.emptyList();
            }
        }

        /** 由 CombatBrain 在风格切换后调用；null = 取消偏向。 */
        public void setStyle(CombatTypes.Style s) {
            this.styleBias = s;
        }

        public CombatTypes.Style styleBias() {
            return styleBias;
        }

        /** 当前风格偏好的战术清单（只读，供快照与自检）。 */
        public java.util.List<CombatTypes.Tactic> stylePreferred() {
            return new java.util.ArrayList<>(styleSet(styleBias));
        }

        /** 敌方情报输入（由 CombatBrain 从 learning.hottestEnemy() 喂入，跨会话有效）。 */        public void observeEnemy(String type, int encounters, int shieldUse, int rangedUse) {
            this.enemyType = type == null ? "" : type;
            this.enemyEncounters = Math.max(0, encounters);
            this.enemyShieldUse = Math.max(0, shieldUse);
            this.enemyRangedUse = Math.max(0, rangedUse);
        }

        public String comboDescribe() {
            if (combo.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < combo.size(); i++) {
                if (i > 0) sb.append(" -> ");
                sb.append(combo.get(i).name());
                if (i == comboStep) sb.append("*");
            }
            return sb.toString();
        }

        public int comboStep() {
            return comboStep;
        }

        public java.util.List<CombatTypes.Tactic> comboPlan() {
            return new java.util.ArrayList<>(combo);
        }

        public void recordResult(CombatTypes.Tactic t, boolean success) {
            if (t == null) return;
            if (success) ok.merge(t, 1, Integer::sum);
            else bad.merge(t, 1, Integer::sum);
        }

        /* ---- 战术胜率持久化：跨会话继承"哪条战术好用"，别每次重启从 0.5 重新学 ---- */

        /** 导出为 TSV 行：`战术名\t胜\t负`，只导出有记录的行。 */
        public java.util.List<String> statLines() {
            java.util.List<String> out = new java.util.ArrayList<>();
            java.util.LinkedHashSet<CombatTypes.Tactic> all = new java.util.LinkedHashSet<>();
            all.addAll(ok.keySet());
            all.addAll(bad.keySet());
            for (CombatTypes.Tactic t : all) {
                int a = ok.getOrDefault(t, 0);
                int b = bad.getOrDefault(t, 0);
                out.add(t.name() + "\t" + a + "\t" + b);
            }
            return out;
        }

        /** 读回一行；格式不对、战术名不认识、计数为负都直接丢弃（坏数据不能污染策略）。 */
        public boolean loadStatLine(String line) {
            if (line == null) return false;
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) return false;
            String[] p = s.split("\t");
            if (p.length < 3) return false;
            CombatTypes.Tactic t;
            try {
                t = CombatTypes.Tactic.valueOf(p[0].trim());
            } catch (RuntimeException e) {
                return false;
            }
            int a;
            int b;
            try {
                a = Integer.parseInt(p[1].trim());
                b = Integer.parseInt(p[2].trim());
            } catch (RuntimeException e) {
                return false;
            }
            if (a < 0 || b < 0) return false;
            if (a == 0 && b == 0) return false;
            ok.put(t, a);
            bad.put(t, b);
            return true;
        }

        /** 已学过结果的战术条数（验收用）。 */
        public int learnedCount() {
            java.util.LinkedHashSet<CombatTypes.Tactic> all = new java.util.LinkedHashSet<>();
            all.addAll(ok.keySet());
            all.addAll(bad.keySet());
            return all.size();
        }

        public double winRate(CombatTypes.Tactic t) {
            int a = ok.getOrDefault(t, 0);
            int b = bad.getOrDefault(t, 0);
            return (a + b) > 0 ? (double) a / (a + b) : 0.5;
        }

        public Map<String, String> snapshot() {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("tactic", current.name());
            m.put("tacticCn", current.cn);
            m.put("tacticWinRate", fmt(winRate(current)));
            m.put("tacticMicro", current.micro());
            m.put("phase", Integer.toString(phase));
            m.put("phaseCn", phaseCnOf(phase));
            m.put("tacticLearned", Integer.toString(learnedCount()));
            m.put("combo", comboDescribe());
            m.put("comboStep", Integer.toString(comboStep + 1) + "/" + combo.size());
            m.put("enemyIntel", enemyEncounters <= 0 ? "无"
                    : (enemyType + " 遭遇" + enemyEncounters + " 举盾" + enemyShieldUse + " 远程" + enemyRangedUse));
            if (secondary != null) {
                m.put("tacticSecondary", secondary.name());
                m.put("tacticSecondaryCn", secondary.cn);
                m.put("tacticSecondaryMicro", secondary.micro());
            }
            return m;
        }
    }

    /* ==================================================================== */
    /*  6) 22 动作评分                                                       */
    /* ==================================================================== */

    public static final class ActionScore {
        public final String action;
        public final double value;

        public ActionScore(String action, double value) {
            this.action = action;
            this.value = value;
        }
    }

    public static final class ActionScorer {
        public final Config cfg;
        public final CombatData.StyleParams style;
        public final CombatData.RoleParams role;
        public final WorldState world;

        public double playerHp = 20;
        public double playerMaxHp = 20;
        public double targetHp = 20;
        public double targetMaxHp = 20;
        public double distance = 5;
        public CombatTypes.ThreatLevel threat = CombatTypes.ThreatLevel.LOW;
        public int allies = 0;
        public int groupTargets = 1;
        public boolean hasShield, hasBow, hasArrows, hasPearl, hasWater, hasLava,
                hasWeb, hasCrystal, hasTnt, hasBed, hasTotem, hasPotion, hasFood,
                hasRod, hasTrident, hasElytra, hasSnowball, usesAxe, hasAxe, hasBlock;
        public boolean airborne;
        public boolean inNetherOrEnd;
        public boolean targetShielding;

        public ActionScorer(Config cfg, CombatData.StyleParams style,
                            CombatData.RoleParams role, WorldState world) {
            this.cfg = cfg;
            this.style = style;
            this.role = role;
            this.world = world;
        }

        private double hp() {
            return Math.max(0, playerHp);
        }

        /** 血量百分比（0..100）。配置里的 eat/potion/retreat/emergency 阈值都是百分比口径。 */
        private double hpPct() {
            return playerMaxHp > 0 ? Math.max(0, playerHp) / playerMaxHp * 100.0 : 100.0;
        }

        /** 目标血量百分比（0..100）。判"能斩杀"必须用它，不能拿目标绝对血量比自己的血量。 */
        private double targetHpPct() {
            return targetMaxHp > 0 ? Math.max(0, targetHp) / targetMaxHp * 100.0 : 100.0;
        }

        private boolean hot() {
            return playerMaxHp > 0 && playerHp < cfg.whiteHotRatio * playerMaxHp;
        }

        public double attack() {
            double v = 50 * style.aggressiveness * role.meleePriority;
            /* 血量口径一律用百分比：原来写 hp() < 10 / < 20 是"血量点数"，
             * 与配置里的百分比阈值（30=30% 血）混着用，满血 20 时判断会失真 */
            if (hpPct() < 25) v -= 20;
            else if (hpPct() < 50) v -= 10;
            if (hot()) v += 40;
            /* 斩杀窗口：目标是"残血"（按目标自己的最大血量算百分比），不是"比我 30% 血还少" */
            if (targetHp > 0 && targetHpPct() < 30) v += 20;
            if (targetShielding && !usesAxe) v *= 0.7;
            if (targetShielding && usesAxe) v += 25;
            if (distance > 3) v -= (distance - 3) * 8;
            v *= (1.0 + 0.15 * world.combatModifier);
            return Math.max(0, v);
        }

        public double block() {
            if (!hasShield) return 0;
            double v = 30 * style.blockFrequency * style.defenseWeight;
            if (threat == CombatTypes.ThreatLevel.HIGH || threat == CombatTypes.ThreatLevel.CRITICAL) v += 30;
            /* 这里原来写 hp() < 10 / hp() < 20：满血 20 点时"< 20"几乎恒真，举盾加成常年白送。
             * 与 attack() 一样统一成百分比口径。 */
            if (hpPct() < 50) v += 15;
            if (hpPct() < 25) v += 25;
            return v;
        }

        public double eat() {
            if (!hasFood) return 0;
            double v = 20 * style.itemUsage;
            if (hpPct() < cfg.emergencyHealthThreshold) v += 50;
            if (hpPct() < cfg.potionHealthThreshold) v += 30;
            if (hot()) v -= 20;
            if (style.style == CombatTypes.Style.SURVIVOR) v += 15;
            if (distance < 4) v *= 0.7;            /* 贴脸吃东西等于送 */
            return Math.max(0, v);
        }

        public double potion() {
            if (!hasPotion) return 0;
            double v = 25 * style.itemUsage;
            if (hpPct() < cfg.potionHealthThreshold) v += 40;
            if (hpPct() < cfg.emergencyHealthThreshold) v += 30;
            if (hasTotem) v -= 10;
            return Math.max(0, v);
        }

        public double totem() {
            if (!hasTotem) return 0;
            /* 图腾是保命道具：血量还健康时拿着它只是占副手，不该高分 */
            double v = 40 * style.itemUsage;
            if (hpPct() < cfg.emergencyHealthThreshold) v += 50;
            else if (hpPct() >= cfg.potionHealthThreshold) v *= 0.25;
            return v;
        }

        public double retreat() {
            double v = 10 * (2.0 - style.aggressiveness);
            if (hpPct() < cfg.retreatHealthThreshold) v += 40;
            if (hpPct() < cfg.emergencyHealthThreshold) v += 60;
            if (hot()) v -= 30;
            if (style.style == CombatTypes.Style.BERSERKER) v -= 20;
            if (style.style == CombatTypes.Style.SURVIVOR) v += 20;
            if (world.hazardLevel >= 3) v += 25;
            return Math.max(0, v);
        }

        public double move() {
            double v = 30 * style.mobility;
            if (threat == CombatTypes.ThreatLevel.MEDIUM) v += 10;
            if (threat == CombatTypes.ThreatLevel.HIGH) v += 20;
            if (world.inWeb) v += 25;
            return v;
        }

        public double swapWeapon() {
            /* 换武器得先"有得换"：背包里既没有斧也没有弓，换武器只是空挥 */
            if (!hasAxe && !hasBow) return 0;
            double v = 15 * role.meleePriority;
            if (distance > 6 && hasBow) v += 20;
            if (targetShielding && hasAxe) v += 15;
            return v;
        }

        public double explosive() {
            if (!(hasCrystal || hasTnt || hasBed)) return 0;
            double v = 20 * role.explosivePriority;
            if (cfg.friendlyFire) v -= 10;
            if (groupTargets >= 2) v += 25;
            if (world.suitableFor(CombatTypes.Weapon.END_CRYSTAL)) v += 10;
            v *= 1.0 + 0.1 * world.hazardLevel;
            /* 爆炸半径 4~6 格：目标在 12 格外时丢炸药只是炸空气，还白耗一颗 */
            if (distance > 12) v *= 0.3;
            if (world.friendlyDistance < cfg.friendlyFireSafeDistance) v -= 20;
            return Math.max(0, v);
        }

        public double fishingRod() {
            if (!hasRod) return 0;
            double v = 25 * role.utilityPriority;
            if (distance < 10) v += 15;
            if (targetHp > 0 && targetHpPct() < 50) v += 10;
            return v;
        }

        public double enderPearl() {
            if (!hasPearl) return 0;
            double v = 20 * style.mobility;
            if (distance > 15) v += 15;
            if (hpPct() < cfg.retreatHealthThreshold) v += 20;
            return v;
        }

        public double waterBucket() {
            if (!hasWater) return 0;
            /* 水桶只在"真有事"时才用：身上着火 / 踩蛛网 / 岩浆旁 / 需要自上而下泼 */
            boolean hazard = world.onFire || world.inWeb || world.nearLava || world.nearFire;
            if (!hazard && !world.highGround) return 0;
            double v = 15 * role.utilityPriority;
            if (world.onFire || world.inWeb) v += 25;
            if (world.highGround) v += 20;
            if (world.nearLava) v += 25;
            if (world.friendlyDistance < cfg.friendlyFireSafeDistance) v -= 20;
            return Math.max(0, v);
        }

        public double lavaBucket() {
            if (!hasLava) return 0;
            /* 身上没防火、又在水里或下雨时泼岩浆，先烧的是自己：直接归零 */
            if (world.inWater || world.raining) return 0;
            double v = 20 * role.explosivePriority;
            if (distance < 5) v += 15;
            if (targetHp > 0 && targetHp < 10) v += 20;
            if (world.friendlyDistance < cfg.friendlyFireSafeDistance) v -= 30;
            if (world.nearWater) v -= 10;    /* 紧邻水面，岩浆会立刻被浇成黑曜石 */
            return Math.max(0, v);
        }

        public double placeBlock() {
            /* 没有方块就谈不上砌墙：原实现无条件给 10 分，等于"空手也能砌墙" */
            if (!hasBlock) return 0;
            double v = 10 * role.utilityPriority;
            if (role.role == CombatTypes.Role.ENGINEER_UNIT) v += 30;
            if (!world.nearCover && distance <= 8) v += 20;
            if (playerMaxHp > 0 && hp() < playerMaxHp * 0.6) v += 10;
            if (world.nearLava) v -= 20;      /* 岩浆边砌墙等于给自己挖坑 */
            /* 贴脸砌墙没有意义（挡不住也躲不进），水里砌墙效率打折——几何层面的最小判断 */
            if (distance < 2) v *= 0.3;
            if (world.inWater) v -= 15;
            return Math.max(0, v);
        }

        public double sendSignal() {
            double v = 15 * style.signalFrequency;
            if (style.style == CombatTypes.Style.COMMANDER) v += 30;
            if (allies > 0) v += 10;
            return v;
        }

        public double placeCrystal() {
            if (!hasCrystal || !world.suitableFor(CombatTypes.Weapon.END_CRYSTAL)) return 0;
            double v = 30 * role.explosivePriority;
            if (cfg.friendlyFire) v -= 15;
            if (distance < 5) v += 20;
            if (world.nearCover) v += 15;
            if (groupTargets >= 2) v += 20;
            return Math.max(0, v);
        }

        public double bedExplosion() {
            if (!hasBed) return 0;
            /* 床炸只在能炸的地方炸：主世界放床只会"睡一觉"，原实现却照样给 25*priority 分 */
            if (!inNetherOrEnd) return 0;
            double v = 25 * role.explosivePriority;
            if (cfg.friendlyFire) v -= 15;
            v += 30;
            /* 床的爆炸半径约 5 格：远了炸不到 */
            if (distance > 10) v *= 0.3;
            if (world.friendlyDistance < cfg.friendlyFireSafeDistance) v -= 20;
            return Math.max(0, v);
        }

        public double placeTnt() {
            if (!hasTnt) return 0;
            double v = 20 * role.explosivePriority;
            if (cfg.friendlyFire) v -= 10;
            if (distance < 6) v += 15;
            if (groupTargets >= 2) v += 20;
            if (world.nearLava) v -= 25;
            if (world.friendlyDistance < cfg.friendlyFireSafeDistance) v -= 40;  /* 队友在爆心内：不点 */
            return Math.max(0, v);
        }

        public double glideDive() {
            if (!hasElytra) return 0;
            double v = 25 * role.mobilityPriority;
            if (role.role == CombatTypes.Role.AIRBORNE) v += 30;
            if (world.highGround) v += 20;
            if (!airborne && !world.highGround) v *= 0.4;   /* 没起飞也没高度：俯冲没意义 */
            return v;
        }

        public double tridentRush() {
            if (!hasTrident) return 0;
            boolean wet = world.nearWater || world.inWater || world.raining;
            double v = 25 * role.utilityPriority;
            /* 三叉戟的冲刺（激流）只在水中/雨天成立：干地上举三叉戟冲不起来，只能普通投掷 */
            if (wet) v += 30;
            else v *= 0.25;
            if (role.role == CombatTypes.Role.AIRBORNE) v += 15;
            return v;
        }

        public double snowballInterrupt() {
            if (!hasSnowball) return 0;
            double v = 15 * role.utilityPriority;
            if (threat == CombatTypes.ThreatLevel.HIGH) v += 15;
            if (distance > 12) v -= 20;
            return Math.max(0, v);
        }

        public double placeWeb() {
            if (!hasWeb) return 0;
            /* 蛛网遇火立刻烧光，放在火边等于白扔 */
            if (world.nearFire || world.onFire) return 0;
            double v = 15 * role.utilityPriority;
            if (world.inWeb) v -= 20;
            if (distance < 6) v += 10;
            if (distance < 2) v *= 0.3;    /* 贴脚放网先把自己粘住 */
            return Math.max(0, v);
        }

        /** 全部 22 项评分（顺序与参考实现一致，便于逐项对表）。 */
        public List<ActionScore> all() {
            List<ActionScore> list = new ArrayList<>(22);
            list.add(new ActionScore("ATTACK", attack()));
            list.add(new ActionScore("BLOCK", block()));
            list.add(new ActionScore("EAT", eat()));
            list.add(new ActionScore("POTION", potion()));
            list.add(new ActionScore("RETREAT", retreat()));
            list.add(new ActionScore("MOVE", move()));
            list.add(new ActionScore("SWAP_WEAPON", swapWeapon()));
            list.add(new ActionScore("EXPLOSIVE", explosive()));
            list.add(new ActionScore("FISHING_ROD", fishingRod()));
            list.add(new ActionScore("ENDER_PEARL", enderPearl()));
            list.add(new ActionScore("WATER_BUCKET", waterBucket()));
            list.add(new ActionScore("LAVA_BUCKET", lavaBucket()));
            list.add(new ActionScore("PLACE_BLOCK", placeBlock()));
            list.add(new ActionScore("SEND_SIGNAL", sendSignal()));
            list.add(new ActionScore("PLACE_CRYSTAL", placeCrystal()));
            list.add(new ActionScore("BED_EXPLOSION", bedExplosion()));
            list.add(new ActionScore("PLACE_TNT", placeTnt()));
            list.add(new ActionScore("GLIDE_DIVE", glideDive()));
            list.add(new ActionScore("TRIDENT_RUSH", tridentRush()));
            list.add(new ActionScore("SNOWBALL_INTERRUPT", snowballInterrupt()));
            list.add(new ActionScore("PLACE_WEB", placeWeb()));
            list.add(new ActionScore("TOTEM", totem()));
            return list;
        }

        /** 选最高分；同分按声明顺序取第一个（可复现）。 */
        public ActionScore select(List<ActionScore> scores) {
            ActionScore best = null;
            for (ActionScore s : scores) {
                if (best == null || s.value > best.value) best = s;
            }
            return best;
        }

        public String selectAction() {
            ActionScore s = select(all());
            return s == null ? "IDLE" : s.action;
        }
    }
}
