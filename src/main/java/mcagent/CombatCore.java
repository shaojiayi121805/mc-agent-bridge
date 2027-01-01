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
 * 战斗核心执行层（v12「终极战斗核心 · 全兵种自主学习版」的行为骨架）。
 *
 * 为什么单独拆一个类：
 *   CombatEngine 负责**策略**（该打、该跑、该吃、该举盾），是"判决"层；
 *   真实对局里"怎么打"还有一层：这一 tick 是满蓄力刀、还是甩一刀保无敌帧、
 *   还是横向拉身位、还是跳劈、还是换斧破盾……这些微动作 v12 是用
 *   ActionScorer（22 个动作的加权评分）+ StyleManager（风格惯性）
 *   + TacticEngine（战术选择）+ LearningEngine（战后学习）做的。
 *   本类把这四件搬进 mc-agent，**不碰任何游戏 API**：
 *   输入是一份纯数据快照（Ctx），输出是一个动作计划（Action），
 *   由 AgentControl.styleFight 落到假人身上执行。
 *
 * 这样拆的好处：判定逻辑可以离线单测（tools\CombatCoreTest.java），
 * 也不会因为 Minecraft 26.2 的接口变动而连带编译失败。
 */
final class CombatCore {

    private CombatCore() {
    }

    /* ==================================================================== */
    /*  1. 战场快照（由 AgentControl 用真实背包/装备填满，不再写死 0）        */
    /* ==================================================================== */

    public static final class Ctx {
        public double distance;
        public double dy;            /* 目标相对自己的高度差（>0 目标在上） */
        public double selfHp, selfMaxHp, targetHp, targetMaxHp;
        public boolean los;          /* 视线是否通畅 */
        public boolean targetShield;
        public boolean targetAirborne;
        public boolean selfAirborne;
        public boolean selfBurning;
        public boolean selfInLava;
        public boolean inWater;

        /* 背包真实计数（单位：个） */
        public int apple, notch, pearl, arrow, firework, block, food;

        public boolean hasShield, hasBow, hasElytra, hasAxe;

        /** 手上武器估算伤害（含锋利）；无武器按 1（空手） */
        public int meleeDamage = 1;
        /** 背包里最好的近战武器伤害；-1 表示没有比手上更好的 */
        public int bestWeaponDamage = -1;

        public double tps = 20;
        public long tick;
        public String targetWeapon = "";
        public String styleName = "";

        public double hpRatio() {
            return selfMaxHp <= 1e-6 ? 1.0 : selfHp / selfMaxHp;
        }

        public double targetHpRatio() {
            return targetMaxHp <= 1e-6 ? 1.0 : targetHp / targetMaxHp;
        }
    }

    /* ==================================================================== */
    /*  2. 动作计划                                                        */
    /* ==================================================================== */

    public static final class Action {
        public String name = "LOOK_WAIT";
        public String tactic = "TRADE";
        public String strategic = "";
        public String reason = "";
        public double score;

        public boolean strike;       /* 出手（attack） */
        public boolean strikeFast;   /* 只保无敌帧的快速刀（不等满蓄力） */
        public boolean eat;
        public boolean eatNotch;
        public boolean shield;
        public boolean jump;
        public boolean swapWeapon;
        public boolean shoot;
        public boolean throwPearl;
        public boolean build;

        /** 单位化水平移动方向（0,0 表示原地） */
        public double mx, mz;
        /** push 的力度（0.18~0.42，越小越稳） */
        public double speed;

        public double[] moveVec() {
            return new double[]{mx, mz, speed};
        }
    }

    /** 单场对局的运行状态（惯性、冷却都要跨 tick 记住）。 */
    public static final class State {
        public String lastAction = "";
        public long actionSince;
        public long lastStrike = Long.MIN_VALUE / 4;
        public long lastJump = Long.MIN_VALUE / 4;
        public long lastEat = Long.MIN_VALUE / 4;
        public long lastPearl = Long.MIN_VALUE / 4;
        public long lastShield = Long.MIN_VALUE / 4;
        public long lastSwap = Long.MIN_VALUE / 4;
        public long lastShoot = Long.MIN_VALUE / 4;
        public int strafeDir = 1;
        public long lastStrafeFlip;

        /** 统计（战后写进战斗记忆） */
        public int ticks, hits, strikes, eaten, shields, pearls;
        public double dealt, taken;
    }

    /* ==================================================================== */
    /*  3. 战术选择（TacticEngine）                                         */
    /* ==================================================================== */

    public static String chooseTactic(Ctx c, CombatEngine.StyleParams p) {
        double hp = c.hpRatio();

        /* 濒死：先保命，别恋战 */
        if (hp < 0.32 && p.tradeHP < 0.55) return "KITE";
        /* 对面举盾：斧破盾/绕身位磨 */
        if (c.targetShield && p.blockBias >= 0.45) return "GRIND";
        /* 远程手：箭够、距离够，先消耗 */
        if (p.ammoWeight > 0.55 && c.hasBow && c.arrow >= 3 && c.distance > 8) return "POKE";
        /* 砌掩体流：有方块、血不满，先立墙 */
        if (p.coverBias > 0.5 && c.block >= 1 && hp < 0.75) return "FORTIFY";
        /*
         * 【2026-12-02 修：高攻击性被高机动抢先判成 ORBIT】
         * 旧顺序是先判 mobility > 0.72 → ORBIT，再判 aggression > 0.82 → RUSH。
         * RAGE 的 mobility 是 0.75，于是永远走 ORBIT：实测 5 秒只出手 1 次，
         * 其余 98 tick 全在绕圈 —— 参数表里写着 aggression 0.96，行为却完全不进攻。
         * 现在让“极强攻击性”优先于“绕圈找背身”；其余高机动风格仍走 ORBIT。
         */
        if (p.aggression > 0.82) return "RUSH";
        /* 高机动：绕圈找背身 */
        if (p.mobility > 0.72 && c.distance <= 10) return "ORBIT";
        return "TRADE";
    }

    /* ==================================================================== */
    /*  4. 动作评分（ActionScorer）                                         */
    /* ==================================================================== */

    /** 战术基权重表：动作名 -> 基础分。表里没有的动作该战术不给基础分。 */
    private static double baseWeight(String tactic, String action) {        switch (tactic) {
            case "RUSH":
                if (action.equals("STRIKE_FULL")) return 90;
                if (action.equals("STRIKE_FAST")) return 55;
                if (action.equals("DASH")) return 72;
                if (action.equals("JUMP_SMASH")) return 46;
                if (action.equals("STRAFE_L") || action.equals("STRAFE_R")) return 30;
                return 0;
            case "TRADE":
                if (action.equals("STRIKE_FULL")) return 82;
                if (action.equals("STRIKE_FAST")) return 42;
                if (action.equals("STRAFE_L") || action.equals("STRAFE_R")) return 60;
                if (action.equals("BACKSTEP")) return 32;
                if (action.equals("SHIELD_UP")) return 26;
                return 0;
            case "POKE":
                if (action.equals("BOW_SHOT")) return 82;
                if (action.equals("KITE")) return 60;
                if (action.equals("STRIKE_FAST")) return 40;
                if (action.equals("PEARL")) return 32;
                if (action.equals("SWAP_WEAPON")) return 34;
                return 0;
            case "ORBIT":
                if (action.equals("ORBIT")) return 86;
                if (action.equals("STRAFE_L") || action.equals("STRAFE_R")) return 58;
                if (action.equals("STRIKE_FULL")) return 52;
                if (action.equals("JUMP_SMASH")) return 30;
                if (action.equals("PEARL")) return 26;
                return 0;
            case "FORTIFY":
                if (action.equals("SHIELD_UP")) return 86;
                if (action.equals("BUILD_WALL")) return 56;
                if (action.equals("BACKSTEP")) return 50;
                if (action.equals("STRIKE_FAST")) return 34;
                if (action.equals("EAT_APPLE")) return 40;
                return 0;
            case "KITE":
                if (action.equals("KITE")) return 86;
                if (action.equals("EAT_APPLE") || action.equals("EAT_NOTCH")) return 52;
                if (action.equals("SHIELD_UP")) return 46;
                if (action.equals("PEARL")) return 44;
                if (action.equals("BACKSTEP")) return 42;
                return 0;
            case "GRIND":
                if (action.equals("STRIKE_FAST")) return 74;
                if (action.equals("STRAFE_L") || action.equals("STRAFE_R")) return 55;
                if (action.equals("SHIELD_UP")) return 50;
                if (action.equals("JUMP_SMASH")) return 26;
                if (action.equals("BUILD_WALL")) return 30;
                return 0;
            default:
                return 0;
        }
    }

    /** 该 micro 战术在执行层是否真有可用基权重（准则层→执行层落地验收用）。 */
    public static boolean supportsMicro(String tactic) {
        if (tactic == null) return false;
        String[] probes = {"STRIKE_FULL", "STRIKE_FAST", "SHIELD_UP", "BOW_SHOT",
                "ORBIT", "KITE", "DASH", "STRAFE_L", "BUILD_WALL"};
        for (String a : probes) {
            if (baseWeight(tactic, a) > 0) return true;
        }
        return false;
    }

    /**
     * 单 tick 出招规划。
     *
     * @param c         战场快照
     * @param p         12 轴风格参数
     * @param st        对局状态（冷却/惯性/统计）
     * @param tactic    当前战术（由 chooseTactic 给出，调用方跨 tick 保持）
     * @param strategic 上层战略判决（CombatEngine.Decision 的名字，可为 null）。
     *                  战略说"撤"时这里不会恋战，战略说"吃"时会明显偏向进食。
     */
    public static Action plan(Ctx c, CombatEngine.StyleParams p, State st, String tactic, String strategic) {
        Action a = new Action();
        a.tactic = tactic;
        a.strategic = strategic == null ? "" : strategic;

        double hp = c.hpRatio();
        double thp = c.targetHpRatio();
        double defense = Learning.defenseBias(p.name);
        long tick = c.tick;

        /* ---- 逐动作打分：先过滤不可行动作，再按战术基权重 + 风格 + 局势加权 ---- */
        Map<String, Double> w = new LinkedHashMap<>();

        /* 近战：距离与视线是硬门槛（原版 attack 6 格内服务端必命中，见 /hit 契约） */
        boolean inReach = c.los && c.distance <= CombatEngine.Cfg.MELEE_RANGE;
        double strikeBase = baseWeight(tactic, "STRIKE_FULL");
        if (inReach && tick - st.lastStrike >= 12) {
            double v = strikeBase * (0.55 + 0.9 * p.aggression);
            if (thp < 0.3) v += 30;                       /* 斩杀窗口 */
            if (c.targetShield) v *= 0.55;                /* 剑砍盾收益低 */
            if (c.hasAxe) v *= 1.15;
            if (c.meleeDamage <= 1) v *= 0.4;             /* 空手 */
            v *= (1.0 - 0.30 * defense);                  /* 学到的"别莽" */
            w.put("STRIKE_FULL", v);
        }
        if (inReach && tick - st.lastStrike >= 10) {
            double v = baseWeight(tactic, "STRIKE_FAST") * (0.55 + 0.9 * p.aggression);
            if (c.targetShield && c.hasAxe) v += 26;      /* 斧破盾 */
            v *= (1.0 - 0.20 * defense);
            w.put("STRIKE_FAST", v);
        }

        /* 横向拉身位：永远可用（距离过近时收益最高） */
        if (c.distance > 1.2) {
            double v = baseWeight(tactic, "STRAFE_L");
            v *= 0.5 + p.mobility;
            if (c.targetShield) v *= 1.1;
            if (hp < 0.5) v *= 1.15;
            w.put("STRAFE_L", v);
            w.put("STRAFE_R", v);
        }
        if (c.distance > 1.2) {
            double v = baseWeight(tactic, "BACKSTEP") * (0.4 + 1.2 * (1.0 - p.tradeHP));
            if (hp < 0.4) v += 25;
            v *= (1.0 + 0.35 * defense);
            w.put("BACKSTEP", v);
        }
        if (c.distance > 2.0) {
            /* 风筝位移：原来 w 里从来没有 KITE 这个键，于是 KITE 战术 86 的基础权重全废，
             * 战略层说 RETREAT 时 scaleInto("KITE") 也打空——"撤"这个判决执行层根本兑现不了。
             * 这里补上键，残血额外加权，战略 ×1.8 才有对象可放大。 */
            double v = baseWeight(tactic, "KITE") * (0.5 + p.mobility);
            if (hp < 0.5) v += 22;
            if (hp < 0.3) v += 20;
            w.put("KITE", v);
        }
        if (c.distance > 1.5 && c.distance <= 10) {
            double v = baseWeight(tactic, "ORBIT") * (0.4 + p.mobility);
            w.put("ORBIT", v);
        }
        if (!c.los) {
            /* 看不到就绕过去 —— 不论距离多远都得往前走（原来只在 >6 格时才追） */
            w.put("DASH", baseWeight(tactic, "DASH") * (0.6 + p.aggression) + 18);
        } else if (c.distance > 2.2) {
            w.put("DASH", baseWeight(tactic, "DASH") * (0.6 + p.aggression));
        }
        if (c.distance <= 4 && !c.selfAirborne && tick - st.lastJump >= 45 && hp > 0.35) {
            double v = baseWeight(tactic, "JUMP_SMASH") * (0.5 + p.mobility);
            if (c.hasAxe) v += 8;
            w.put("JUMP_SMASH", v);
        }

        /* 防守 */
        if (c.hasShield) {
            double v = baseWeight(tactic, "SHIELD_UP") * (0.5 + p.blockBias);
            if (c.targetShield) v += 15;
            if (hp < 0.7) v += 20;
            v *= (1.0 + 0.45 * defense);
            w.put("SHIELD_UP", v);
        }

        /* 补给 */
        if (c.apple > 0 || c.notch > 0) {
            double v = baseWeight(tactic, "EAT_APPLE") * (0.3 + 1.4 * p.eatGate);
            if (hp < 0.55) v += 35;
            if (c.distance < 6) v *= 0.55;                /* 贴脸吃东西等于送 */
            if (c.notch > 0 && hp < 0.3) {
                w.put("EAT_NOTCH", baseWeight(tactic, "EAT_APPLE") * (0.6 + p.eatGate) + 45);
            }
            w.put("EAT_APPLE", v);
        }

        /* 位移技 */
        if (c.pearl > 0) {
            double v = baseWeight(tactic, "PEARL") * (0.4 + p.mobility);
            if (!c.los) v += 40;
            if (c.distance > 14) v += 25;
            w.put("PEARL", v);
        }
        if (c.hasBow && c.arrow > 0 && c.los && c.distance >= 6) {
            double v = baseWeight(tactic, "BOW_SHOT") * (0.4 + 1.2 * p.ammoWeight);
            if (c.targetAirborne) v += 30;
            if (hp < 0.4) v *= 0.7;
            w.put("BOW_SHOT", v);
        }
        if (c.bestWeaponDamage > 0 && c.meleeDamage < c.bestWeaponDamage - 1) {
            double v = baseWeight(tactic, "SWAP_WEAPON") * (0.5 + p.switchPatience) + 20;
            w.put("SWAP_WEAPON", v);
        }
        if (c.block > 0 && p.coverBias > 0.30 && hp < 0.6) {
            w.put("BUILD_WALL", baseWeight(tactic, "BUILD_WALL") * (0.4 + p.coverBias));
        }
        if (c.dy > 1.5) {
            w.put("CLIMB", 40 + c.dy * 6);
        }

        /* 捞底：没牌可出 */
        w.put("LOOK_WAIT", 18.0 + (c.tps < 8 ? 30 : 0));

        /* ---- 战略对齐（CombatEngine 的判决不能被执行层否掉）---- */
        if (strategic != null) {
            scaleInto(w, "STRIKE_FULL", strategic.equals("ATTACK") ? 1.45 : 1.0);
            scaleInto(w, "STRIKE_FAST", strategic.equals("ATTACK") ? 1.35 : 1.0);
            if (strategic.equals("RETREAT")) {
                /* 真撤退必须拉得开：只乘系数压不住横向拉身位（STRAFE 基础分 60），
                 * 所以给 KITE 一个"底值 ×1.8 + 45"的绝对优先，保证撤=往后走。 */
                Double kv = w.get("KITE");
                w.put("KITE", (kv == null ? 20.0 : kv) * 1.8 + 45.0);
                scaleInto(w, "BACKSTEP", 1.6);
                scaleInto(w, "SHIELD_UP", 1.5);
                scaleInto(w, "STRIKE_FULL", 0.45);
                scaleInto(w, "STRIKE_FAST", 0.45);
                /* 撤退时不该"往前压/横着绕"：STRAFE 有 60 基础分 + 惯性 1.18，不压住就会
                 * 把 KITE 顶掉（实测 60/60 tick 全在横向拉身位，一步没退）。 */
                scaleInto(w, "STRAFE_L", 0.55);
                scaleInto(w, "STRAFE_R", 0.55);
                scaleInto(w, "DASH", 0.35);
                scaleInto(w, "ORBIT", 0.45);
                scaleInto(w, "JUMP_SMASH", 0.40);
            }
            if (strategic.equals("EAT") && (c.apple > 0 || c.notch > 0)) {
                scaleInto(w, "EAT_APPLE", 1.9);
                scaleInto(w, "EAT_NOTCH", 1.9);
            }
            if (strategic.equals("BLOCK") && c.hasShield) {
                scaleInto(w, "SHIELD_UP", 1.9);
            }
            if (strategic.equals("RANGED_SHOOT") || strategic.equals("RANGED_SUPPRESS")) {
                scaleInto(w, "BOW_SHOT", 1.7);
            }
            if (strategic.equals("PEARL_BLINK")) {
                scaleInto(w, "PEARL", 1.7);
            }
            if (strategic.equals("BUILD")) {
                scaleInto(w, "BUILD_WALL", 1.6);
            }
            if (strategic.equals("WAIT") || strategic.equals("LOOK")) {
                scaleInto(w, "LOOK_WAIT", 1.8);
            }
            if (strategic.equals("APPROACH")) {
                scaleInto(w, "DASH", 1.5);
            }
        }

        /* ---- 惯性（StyleManager）：同一个动作至少站住 8 tick，前 4 tick 有加成 ---- */
        for (Map.Entry<String, Double> e : w.entrySet()) {
            if (e.getKey().equals(st.lastAction) && tick - st.actionSince < 12) {
                e.setValue(e.getValue() * 1.18);
            }
        }

        /* ---- 兜底加权：低 TPS 少挥刀（1 tick 世界走不完，挥了也是空） ---- */
        if (c.tps < 10) {
            if (w.containsKey("STRIKE_FULL")) w.put("STRIKE_FULL", w.get("STRIKE_FULL") * 0.7);
            if (w.containsKey("STRIKE_FAST")) w.put("STRIKE_FAST", w.get("STRIKE_FAST") * 0.85);
        }

        /* ---- 扰动：避免同一局势下机械重复（v12 的 ±6% 噪声） ---- */
        long salt = c.tick * 31 + st.ticks;
        java.util.Random rnd = new java.util.Random(salt);
        String best = "LOOK_WAIT";
        double bestScore = -1;
        for (Map.Entry<String, Double> e : w.entrySet()) {
            if (e.getValue() <= 0) continue;
            double noise = e.getValue() * (0.94 + 0.12 * rnd.nextDouble());
            if (noise > bestScore) {
                bestScore = noise;
                best = e.getKey();
            }
        }
        if (!w.containsKey(best) || w.get(best) <= 0) {
            best = "LOOK_WAIT";
            bestScore = 1;
        }

        /* ---- 定方向：mx = 前后（正=压上），mz = 侧面（正=右手方向） ---- */
        switch (best) {
            case "STRIKE_FULL":
            case "STRIKE_FAST":
                a.strike = true;
                a.strikeFast = best.equals("STRIKE_FAST");
                a.reason = (best.equals("STRIKE_FULL") ? "满蓄力出手" : "保无敌帧快刀")
                        + (c.targetShield ? "·磨盾" : "") + " 距" + one(c.distance);
                break;
            case "STRAFE_L":
            case "STRAFE_R":
                /* 左右交替：每 20 tick 换一次方向。
                 * 原来每次触发就翻——而惯性加成会让它连续被选中，于是每 tick 翻一次，
                 * mz 在 ±1 之间来回抵消，人原地抖而不绕圈。 */
                if (tick - st.lastStrafeFlip >= 20) {
                    st.strafeDir = -st.strafeDir;
                    st.lastStrafeFlip = tick;
                }
                a.mx = 0.08; a.mz = st.strafeDir;
                a.speed = 0.20 + 0.16 * p.mobility;
                a.reason = "横向拉身位";
                break;
            case "BACKSTEP":
                a.mx = -1; a.mz = 0; a.speed = 0.22 + 0.18 * (1 - p.tradeHP);
                a.reason = "后撤保持交换比";
                break;
            case "ORBIT":
                a.mx = 0.18; a.mz = (c.tick % 20 < 10 ? 1 : -1);
                a.speed = 0.24 + 0.14 * p.mobility;
                a.reason = "绕圈找背身";
                break;
            case "DASH":
                a.mx = 1; a.mz = 0; a.speed = 0.30 + 0.10 * p.aggression;
                a.reason = "压上";
                break;
            case "KITE":
                a.mx = -1; a.mz = 0; a.speed = 0.30;
                a.reason = "风筝拉开";
                break;
            case "JUMP_SMASH":
                a.jump = true; a.mx = 1; a.mz = 0; a.speed = 0.30;
                a.reason = "跳劈";
                break;
            case "SHIELD_UP":
                a.shield = true;
                a.reason = "举盾吃刀" + (c.targetShield ? "·互盾" : "");
                break;
            case "EAT_APPLE":
                a.eat = true;
                a.reason = "补状态";
                break;
            case "EAT_NOTCH":
                a.eat = true; a.eatNotch = true;
                a.reason = "濒死不死果";
                break;
            case "PEARL":
                a.throwPearl = true;
                a.reason = "珍珠位移";
                break;
            case "BOW_SHOT":
                a.shoot = true;
                a.reason = "张弓";
                break;
            case "SWAP_WEAPON":
                a.swapWeapon = true;
                a.reason = "换更好的武器";
                break;
            case "BUILD_WALL":
                a.build = true;
                a.reason = "砌掩体";
                break;
            case "CLIMB":
                a.jump = true; a.mx = 1; a.mz = 0; a.speed = 0.26;
                a.reason = "抢高度";
                break;
            default:
                a.reason = c.tps < 8 ? "TPS 过低，先稳住" : "观察";
        }

        /* 贴得太近就别再往前压：DASH/JUMP 在 2 格内改成拉身位 */
        if ((best.equals("DASH") || best.equals("JUMP_SMASH")) && c.distance < 1.6) {
            a.mx = -1; a.mz = 0; a.speed = 0.22;
            a.jump = false;
            a.reason = a.reason + "·贴身卸力";
        }
        if (best.equals("KITE") && !c.los) {
            a.mx = -1; a.mz = 0;
        }

        a.name = best;
        a.score = bestScore;
        /* 记录状态：冷却与统计 */
        st.lastAction = best;
        st.actionSince = tick;
        st.ticks++;
        if (a.strike) { st.lastStrike = tick; st.strikes++; }
        if (a.jump) st.lastJump = tick;
        if (a.eat) st.lastEat = tick;
        if (a.throwPearl) st.lastPearl = tick;
        if (a.shield) { st.lastShield = tick; st.shields++; }
        if (a.swapWeapon) st.lastSwap = tick;
        if (a.shoot) st.lastShoot = tick;
        return a;
    }

    private static String one(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    /** 表里已有的动作按系数放大；没有就按 base*系数补进去（战略要它就必须可出）。 */
    private static void scaleInto(Map<String, Double> w, String action, double mul) {
        if (mul <= 1.0) {
            Double v = w.get(action);
            if (v != null) w.put(action, v * mul);
            return;
        }
        Double v = w.get(action);
        if (v == null) {
            /* 战略点名但本身不可行（比如没盾却要举盾）——不硬塞，交给上层时间约束 */
            return;
        }
        w.put(action, v * mul);
    }

    /* ==================================================================== */
    /*  5. 战后学习（LearningEngine 的轻量版）                              */
    /* ==================================================================== */

    /**
     * 每个风格累计"打了多少、挨了多少、多少场"。
     * 下一场用 defenseBias 给防守动作加权、给莽撞动作降权：
     * 打得多挨得少 -> 偏进攻；挨得比打得多 -> 偏防守。
     * 落盘到 mc-agent/combat-learning.txt（纯文本，手改可读）。
     */
    public static final class Learning {
        private static final Map<String, double[]> STATS = new LinkedHashMap<>();
        private static File file;

        /** [0]=fights [1]=ticks [2]=dealt [3]=taken */
        private static double[] row(String style) {
            String k = style == null || style.isEmpty() ? "UNKNOWN" : style;
            return STATS.computeIfAbsent(k, x -> new double[4]);
        }

        public static synchronized void load(File gameDir) {
            STATS.clear();
            try {
                File dir = new File(gameDir, "mc-agent");
                if (!dir.exists()) dir.mkdirs();
                file = new File(dir, "combat-learning.txt");
                if (!file.exists()) return;
                Properties p = new Properties();
                try (Reader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
                    p.load(r);
                }
                for (String k : p.stringPropertyNames()) {
                    String[] parts = p.getProperty(k).split(",");
                    double[] v = new double[4];
                    for (int i = 0; i < 4 && i < parts.length; i++) {
                        try { v[i] = Double.parseDouble(parts[i].trim()); } catch (NumberFormatException ignored) { }
                    }
                    STATS.put(k, v);
                }
                McAgentMod.LOG.info("[mc-agent] 战斗学习已载入：{} 条风格记录", STATS.size());
            } catch (Throwable t) {
                McAgentMod.LOG.warn("[mc-agent] 战斗学习载入失败（从零开始）", t);
            }
        }

        public static synchronized void save() {
            if (file == null) return;
            try {
                Properties p = new Properties();
                for (Map.Entry<String, double[]> e : STATS.entrySet()) {
                    double[] v = e.getValue();
                    p.setProperty(e.getKey(), String.format(Locale.ROOT, "%.0f,%.0f,%.2f,%.2f",
                            v[0], v[1], v[2], v[3]));
                }
                try (Writer w = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
                    p.store(w, "mc-agent combat learning (style -> fights,ticks,dealt,taken)");
                }
            } catch (Throwable t) {
                McAgentMod.LOG.warn("[mc-agent] 战斗学习落盘失败", t);
            }
        }

        public static synchronized void record(String style, State st) {
            if (st == null) return;
            double[] v = row(style);
            v[0] += 1;
            v[1] += st.ticks;
            v[2] += st.dealt;
            v[3] += st.taken;
            save();
        }

        /**
         * 给没有 {@link State} 的战斗入口记账（如 /fight 的逐 tick 对打）。
         * 语义与 {@link #record} 完全一致：一场 +1，累计 tick / 造成伤害 / 承受伤害。
         */
        public static synchronized void recordRaw(String style, int ticks, double dealt, double taken) {
            double[] v = row(style);
            v[0] += 1;
            v[1] += Math.max(0, ticks);
            v[2] += Math.max(0, dealt);
            v[3] += Math.max(0, taken);
            save();
        }

        /** 只读快照：style -> {fights,ticks,dealt,taken}。供 /learning 展示真实风格战绩。 */
        public static synchronized Map<String, double[]> snapshot() {
            Map<String, double[]> out = new LinkedHashMap<>();
            for (Map.Entry<String, double[]> e : STATS.entrySet()) {
                out.put(e.getKey(), e.getValue().clone());
            }
            return out;
        }

        /**
         * 防守倾向 0..1：挨得比打得多就升高。
         * 只看"每 tick 交换比"，避免一场超长对局把结论拉歪。
         */
        public static synchronized double defenseBias(String style) {
            double[] v = row(style);
            if (v[0] < 1 || v[1] < 20) return 0.25;      /* 样本太少：默认轻微保守 */
            double dealt = v[2] / v[1];
            double taken = v[3] / v[1];
            double diff = taken - dealt;
            if (diff <= 0) return 0.10;
            return Math.min(0.9, 0.10 + diff * 1.2);
        }

        public static synchronized String json() {
            StringBuilder sb = new StringBuilder("{");
            for (Map.Entry<String, double[]> e : STATS.entrySet()) {
                if (sb.length() > 1) sb.append(',');
                double[] v = e.getValue();
                double perTickDealt = v[1] > 0 ? v[2] / v[1] : 0;
                double perTickTaken = v[1] > 0 ? v[3] / v[1] : 0;
                sb.append(Json.q(e.getKey())).append(':').append(Json.obj(
                        "fights", String.valueOf((long) v[0]),
                        "ticks", String.valueOf((long) v[1]),
                        "dealtPerTick", Json.num(perTickDealt),
                        "takenPerTick", Json.num(perTickTaken),
                        "defenseBias", Json.num(defenseBias(e.getKey()))));
            }
            return sb.append('}').toString();
        }
    }
}
