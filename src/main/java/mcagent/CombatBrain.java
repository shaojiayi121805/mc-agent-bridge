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
 * v12 的编排层：把风格 / 兵种 / 战术 / 22 动作评分 / 多目标 / 学习 / 信号
 * 串成"每 tick 一次"的决策，产出**指令**（Directive）交给 MC 侧落地。
 *
 * 与参考实现的差别：参考的 CombatBrain 在 ATTACK 时用 `combatDamageDealt += 5`
 * 模拟伤害，这里完全不模拟 —— 伤害由游戏自己结算，本类只负责"该做什么"。
 * 唯一的本地记账是策略结果与学习样本。
 */
final class CombatBrain {

    /* ==================================================================== */
    /*  1) 输入 / 输出                                                       */
    /* ==================================================================== */

    public static final class PlayerState {
        public double x, y, z;
        public double health = 20, maxHealth = 20;
        public boolean onFire, inWater, airborne, shielding;
        public String mainHand = "";
        /** 12 格内的友军数量（原先恒 0，导致"总攻/钳形/合围"永远选不出来）。 */
        public int alliesNear;

        public PlayerState(double x, double y, double z, double health, double maxHealth) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.health = health;
            this.maxHealth = maxHealth;
        }
    }

    public static final class EnemyState {
        public final String id;
        public final String type;
        public double x, y, z;
        public double health, maxHealth;
        public boolean ranged, shielding, airborne;

        public EnemyState(String id, String type, double x, double y, double z,
                          double health, double maxHealth, boolean ranged,
                          boolean shielding, boolean airborne) {
            this.id = id;
            this.type = type == null ? "" : type;
            this.x = x;
            this.y = y;
            this.z = z;
            this.health = health;
            this.maxHealth = maxHealth;
            this.ranged = ranged;
            this.shielding = shielding;
            this.airborne = airborne;
        }

        public double distanceTo(PlayerState p) {
            double dx = x - p.x, dy = y - p.y, dz = z - p.z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
    }

    /** 一条指令：name + 目标 + 原因（人类可读）。 */
    public static final class Directive {
        public final String name;
        public final String target;
        public final String reason;

        public Directive(String name, String target, String reason) {
            this.name = name;
            this.target = target;
            this.reason = reason;
        }

        @Override
        public String toString() {
            return target == null || target.isEmpty() ? name : name + ":" + target;
        }
    }

    /* ==================================================================== */
    /*  2) 依赖与状态                                                        */
    /* ==================================================================== */

    public final CombatDoctrine.Config cfg;
    public final CombatDoctrine.WorldState world;
    public final CombatDoctrine.StyleManager styles;
    public final CombatDoctrine.RoleManager roles;
    public final CombatDoctrine.TacticEngine tactics;
    public final CombatDoctrine.ActionScorer scorer;
    public final CombatOps.Backpack backpack;
    public final CombatOps.Performance perf;
    public final CombatOps.Pathfinder pathfinder;
    public final CombatOps.SignalBus signals;
    public final CombatOps.HttpFeedback http;
    public final CombatData.BattleMemory memory = new CombatData.BattleMemory();
    public final CombatData.MultiTarget targets = new CombatData.MultiTarget();
    public final CombatOps.Learning learning;
    public final CombatOps.WeaponEvaluator weapons;
    private final File tacticsFile;

    private final Random rnd = new Random(20261120L);
    private final List<CombatData.ItemInfo> inv = new ArrayList<>();

    public CombatTypes.Role role;
    public CombatTypes.Tactic tactic = CombatTypes.Tactic.HOLD_LINE;
    public String focusTarget;
    public boolean inCombat;
    public long tick;
    public String lastDirective = "IDLE";

    private long combatStartMs;
    private long combatStartTick;
    private double combatDealt;
    private double combatTaken;
    private int lastBackpackTick;
    private File styleFile;
    /** 已经写过盘的风格，用来避免每 tick 重写文件。 */
    private CombatTypes.Style savedStyle;
    /** 上一 tick 的血量：用来判"这一 tick 是不是在挨打"。 */
    private double lastHealth = Double.MAX_VALUE;
    /** 上一 tick 敌我血量合计：用来判"这一 tick 是不是在打人"（<0 表示还没有对照）。 */
    private double lastEnemyHpSum = -1;
    /** 本场战斗实际用过的战术（连招每推进一步都会记），战后统一记账。 */
    private final java.util.LinkedHashSet<CombatTypes.Tactic> usedThisFight = new java.util.LinkedHashSet<>();
    /** 上一 tick 每个敌人的血量：敌人"从视野里消失且血量已经很少"才算一次击杀。 */
    private final Map<String, Double> lastEnemyHealth = new LinkedHashMap<>();
    private final Map<String, Integer> directiveCounts = new LinkedHashMap<>();

    public CombatBrain(File gameDir, CombatTypes.Style style, CombatDoctrine.Config cfg) {
        this.cfg = cfg == null ? new CombatDoctrine.Config() : cfg;
        this.world = new CombatDoctrine.WorldState();
        this.styles = new CombatDoctrine.StyleManager(this.cfg, style);
        this.roles = new CombatDoctrine.RoleManager(CombatTypes.Role.INFANTRY);
        this.role = CombatTypes.Role.INFANTRY;
        this.tactics = new CombatDoctrine.TacticEngine(this.cfg);
        this.tactics.setStyle(this.styles.current());
        this.scorer = new CombatDoctrine.ActionScorer(this.cfg, styles.params(), roles.params(), world);
        this.backpack = new CombatOps.Backpack(this.cfg);
        this.perf = new CombatOps.Performance(this.cfg);
        this.pathfinder = new CombatOps.Pathfinder(this.cfg);
        this.signals = new CombatOps.SignalBus(this.cfg);
        this.http = new CombatOps.HttpFeedback(this.cfg);
        File dir = gameDir == null ? null : new File(gameDir, "mc-agent/doctrine");
        this.learning = new CombatOps.Learning(this.cfg, dir);
        this.weapons = new CombatOps.WeaponEvaluator(this.learning);
        this.tacticsFile = dir == null ? null : new File(dir, "tactics.tsv");
        this.styleFile = dir == null ? null : new File(dir, "style.tsv");
        loadTacticsStats();
        loadStyle();
        syncEnemyIntel();
        this.learning.save();
        this.cfg.save();
    }

    /** 该换什么风格：血量危急→生存；被围且有人帮→指挥；对面远程多→狙击；其余不动。 */
    private CombatTypes.Style proposeStyle(PlayerState ps, List<EnemyState> enemies, boolean winning) {
        if (ps.maxHealth <= 0) return null;
        double pct = ps.health / ps.maxHealth;
        if (pct < 0.25) return CombatTypes.Style.SURVIVOR;
        if (enemies == null || enemies.isEmpty()) return null;
        int ranged = 0;
        for (EnemyState e : enemies) if (e.ranged) ranged++;
        if (enemies.size() >= 3 && ps.alliesNear >= 1) return CombatTypes.Style.COMMANDER;
        if (ranged >= 2 && pct > 0.5) return CombatTypes.Style.SNIPER;
        if (!winning && pct < 0.5) return CombatTypes.Style.GUARDIAN;
        if (winning && enemies.size() == 1 && pct > 0.7) return CombatTypes.Style.BERSERKER;
        return null;
    }

    /** 把学习里的最热敌人画像喂给战术引擎（举盾/远程频率 → 针对性战术加权）。 */
    private void syncEnemyIntel() {
        CombatData.EnemyProfile p = learning.hottestProfile();
        if (p == null) {
            tactics.observeEnemy("", 0, 0, 0);
            return;
        }
        tactics.observeEnemy(p.type, p.encounters, p.shieldUse, p.rangedEngagements);
    }

    /** 从 doctrine/tactics.tsv 继承战术胜率（文件不存在就静默跳过）。 */    private void loadTacticsStats() {
        if (tacticsFile == null || !tacticsFile.isFile()) return;
        try {
            for (String line : java.nio.file.Files.readAllLines(tacticsFile.toPath(),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                tactics.loadStatLine(line);
            }
        } catch (Exception ignored) {
            /* 读不动就按"没有历史"继续打，不阻断战斗 */
        }
    }

    /** 战术胜负落盘：TSV 三列，行数与 learnedCount 一致；写失败不影响本 tick 决策。 */
    /* ==================================================================== */
    /*  2b) 风格跨局持久化                                                    */
    /* ==================================================================== */

    /**
     * 风格是"打出来的习惯"，不该每次开游戏都回到开局那一个。
     * 落盘格式：style=NAME / stability=0.00；坏行整行丢弃，不猜。
     */
    private void loadStyle() {
        if (styleFile == null || !styleFile.isFile()) return;
        try {
            CombatTypes.Style st = null;
            double stab = 0.0;
            for (String raw : java.nio.file.Files.readAllLines(styleFile.toPath(),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if ("style".equals(k)) {
                    try {
                        st = CombatTypes.Style.valueOf(v);
                    } catch (IllegalArgumentException bad) {
                        st = null;
                    }
                } else if ("stability".equals(k)) {
                    try {
                        stab = Double.parseDouble(v);
                    } catch (NumberFormatException bad) {
                        stab = 0.0;
                    }
                }
            }
            if (st != null) styles.restore(st, stab);
        } catch (Exception ignored) {
            /* 读不出来就按开局风格跑，不算战斗故障 */
        }
    }

    private void saveStyle() {
        if (styleFile == null) return;
        if (styles.current() == savedStyle) return;
        try {
            File parent = styleFile.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            String text = "# 战斗风格习惯（跨局保留）\n"
                    + "style=" + styles.current().name() + "\n"
                    + "stability=" + CombatDoctrine.fmt(styles.stability()) + "\n";
            java.nio.file.Files.write(styleFile.toPath(),
                    text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            savedStyle = styles.current();
        } catch (Exception ignored) {
            /* 磁盘问题不升级成战斗问题 */
        }
    }

    private void saveTacticsStats() {
        if (tacticsFile == null) return;
        try {
            File parent = tacticsFile.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            StringBuilder sb = new StringBuilder();
            sb.append("# tactic\twin\tloss\n");
            for (String line : tactics.statLines()) sb.append(line).append('\n');
            java.nio.file.Files.write(tacticsFile.toPath(), sb.toString().getBytes(
                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            /* 磁盘问题不升级成战斗问题 */
        }
    }

    /* ==================================================================== */
    /*  3) 输入同步                                                          */
    /* ==================================================================== */

    public void setInventory(List<CombatData.ItemInfo> items) {
        inv.clear();
        if (items != null) inv.addAll(items);
        CombatTypes.Role detected = CombatDoctrine.RoleManager.detect(inv);
        if (detected != role) {
            role = detected;
            roles.switchRole(detected);
        }
    }

    public List<CombatData.ItemInfo> inventory() {
        return inv;
    }

    private double count(String idPart) {
        double n = 0;
        for (CombatData.ItemInfo it : inv) {
            if (it.id.contains(idPart)) n += it.quantity;
        }
        return n;
    }

    private boolean has(String idPart) {
        for (CombatData.ItemInfo it : inv) if (it.id.contains(idPart)) return true;
        return false;
    }

    /* ==================================================================== */
    /*  4) 主循环（每 tick 调一次）                                          */
    /* ==================================================================== */

    public List<Directive> tick(PlayerState ps, List<EnemyState> enemies) {
        tick++;
        long nowMs = System.currentTimeMillis();
        /* 每 tick 重置信号配额：否则 signalMaxPerTick 会变成"全局上限"，越跑越少 */
        signals.resetTick();
        List<Directive> out = new ArrayList<>(4);

        /* 4.1 世界感知（字段由调用方先填好，这里只做合成） */
        world.playerY = ps.y;
        world.onFire = ps.onFire;
        world.inWater = ps.inWater;
        world.sense();

        /* 4.2 卡住检测 */
        boolean stuck = pathfinder.update(ps.x, ps.y, ps.z);

        /* 4.3 多目标 */
        targets.clear();
        EnemyState nearest = null;
        double nearestDist = Double.MAX_VALUE;
        for (EnemyState e : enemies) {
            double d = e.distanceTo(ps);
            if (d < nearestDist) {
                nearestDist = d;
                nearest = e;
            }
            double threat = learning.enemyThreat(e.id);
            threat += (1 - safeRatio(e.health, e.maxHealth)) * 20;
            threat += Math.max(0, 30 - d) * 0.5;
            if (e.ranged) threat += 10;
            if (e.shielding) threat += 6;
            targets.add(new CombatData.MultiTarget.Target(
                    e.id, e.type, threat, d, e.ranged));
            learning.encounter(e.id, e.type);
            if (e.shielding) learning.pattern(e.id, "shield");
            if (e.ranged) learning.pattern(e.id, "ranged");
        }

        String newTarget = targets.highestId();
        /* 击杀判定：上一 tick 还在、这一 tick 消失、且消失时血已经很少 → 记一次击杀；
         * 血量还多的消失是"跑掉了/超出视距"，只当遭遇，不当击杀。 */
        for (java.util.Iterator<Map.Entry<String, Double>> it = lastEnemyHealth.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Double> e = it.next();
            boolean stillThere = false;
            for (EnemyState en : enemies) if (en.id.equals(e.getKey())) { stillThere = true; break; }
            if (stillThere) continue;
            it.remove();
            if (e.getValue() != null && e.getValue() <= 6.0) {
                learning.kill(e.getKey(), ps.mainHand, combatDealt);
                if (inCombat) signals.emit(CombatTypes.Signal.ENEMY_DEFEATED, nowMs, "击杀 " + e.getKey());
            }
        }
        lastEnemyHealth.clear();
        for (EnemyState en : enemies) lastEnemyHealth.put(en.id, en.health);

        if (newTarget != null && !newTarget.equals(focusTarget)) {
            focusTarget = newTarget;
            if (inCombat) signals.emit(CombatTypes.Signal.SWITCH_TARGET, nowMs, "切换目标 " + newTarget);
        }

        /* 4.4 战斗状态迁移（只记账，不模拟伤害） */
        boolean wasInCombat = inCombat;
        inCombat = !enemies.isEmpty();
        if (inCombat && !wasInCombat) {
            combatStartMs = nowMs;
            combatStartTick = tick;
            combatDealt = 0;
            combatTaken = 0;
            usedThisFight.clear();
        }
        if (!inCombat && wasInCombat) {
            double dur = Math.max(1.0, (nowMs - combatStartMs) / 1000.0);
            boolean win = ps.health > 0;
            memory.recordBattle(win, "multiple", ps.mainHand, combatDealt, combatTaken, dur);
            learning.battleResult(win, ps.mainHand, combatDealt);
            /* 只记最后一条战术，等于把一场仗的功劳全算给收尾那一步 ——
             * 实际用过的每一条都要记账，否则连招里的中段战术永远学不到"好用/不好用"。 */
            if (usedThisFight.isEmpty()) {
                tactics.recordResult(tactic, win);
            } else {
                for (CombatTypes.Tactic used : usedThisFight) tactics.recordResult(used, win);
            }
            saveTacticsStats();
            learning.strategy(tactic.name(), win);
            learning.save();
        }

        /* 4.4b 风格自适应：稳定性随"这一 tick 是否占优"演进，条件够强时才切风格。
         * 原实现里 updateStability / trySwitchTo 全工程无人调用 —— 风格永远是开局那个，
         * 参考实现里"越打越会换风格"的能力等于没接。
         *
         * "占优"不能只看自己血没掉：满血僵持、对面在掉血，也是打得好。
         * 所以按**交换比**判：这一 tick 打掉的血 ≥ 自己掉的血 就算占优；
         * 双方都没掉血（僵持）时退回"自己血有没有掉"。 */
        double enemyHpSum = 0;
        for (EnemyState e : enemies) enemyHpSum += Math.max(0, e.health);
        double dealtThisTick = lastEnemyHpSum < 0 ? 0 : Math.max(0, lastEnemyHpSum - enemyHpSum);
        double takenThisTick = Math.max(0, lastHealth - ps.health);
        boolean winning = dealtThisTick > 0 ? dealtThisTick >= takenThisTick : ps.health >= lastHealth;
        lastHealth = ps.health;
        lastEnemyHpSum = enemyHpSum;
        styles.updateStability(winning);
        CombatTypes.Style proposed = proposeStyle(ps, enemies, winning);
        if (proposed != null) {
            /* 危急时刻（残血）"换风格的收益"就是保命，给满收益；其余看这一 tick 是否占优 */
            double pct = ps.maxHealth > 0 ? ps.health / ps.maxHealth : 1.0;
            double gain = (pct < 0.25 || winning) ? 1.0 : 0.35;
            styles.trySwitchTo(proposed, tick, gain);
        }
        tactics.setStyle(styles.current());
        saveStyle();

        /* 4.5 背包管理（非战斗且到间隔） */
        if (!inCombat && tick - lastBackpackTick >= cfg.backpackCheckInterval) {
            lastBackpackTick = (int) tick;
            for (String a : backpack.actions(inv, false, false)) {
                out.add(new Directive("BACKPACK", a, "非战斗整理"));
            }
        }

        /* 4.6 战术选择（每次进入战斗或每 40 tick） */
        if (inCombat) {
            int allies = ps.alliesNear;
            double hp = ps.health;
            double avgEnemyHp = 0;
            for (CombatData.MultiTarget.Target t : targets.sorted()) avgEnemyHp += t.hpRatio;
            if (targets.count() > 0) avgEnemyHp = avgEnemyHp / targets.count() * 20;

            boolean surrounded = targets.count() >= 3
                    || targets.rangedCount() >= 2;
            boolean lowAmmo = count("arrow") < 3 && !has("bow");
            /* 阈值是"百分比"（30 = 30%），不是血量点数。
             * 原先写成 health < 30，而最大血量只有 20 → needHeal 恒 true、战地医院永远优先，
             * 这是准则层判据失真的根源之一。 */
            boolean needHeal = ps.health < ps.maxHealth * (cfg.potionHealthThreshold / 100.0);

            CombatDoctrine.TacticEngine.Extras ex = new CombatDoctrine.TacticEngine.Extras();
            ex.nearLava = world.nearLava;
            ex.nearWater = world.inWater || world.nearWater;
            ex.hasWeb = has("cobweb");
            ex.hasPearl = has("ender_pearl");
            ex.hasTotem = has("totem_of_undying");
            ex.hasHeal = has("golden_apple") || has("potion") || has("apple");
            ex.maxAllyHp = ps.maxHealth;
            ex.distance = nearestDist;
            ex.hasRanged = has("bow") || has("crossbow");
            ex.hasExplosive = has("tnt") || has("end_crystal") || has("respawn_anchor") || has("bed");
            ex.hasShovel = has("shovel");
            ex.hasShield = has("shield");
            ex.nearFire = world.nearFire;
            ex.inWater = ps.inWater;
            ex.lowSupplies = backpack.lowSupplies(inv);
            ex.hasJunk = CombatOps.Backpack.hasJunk(inv);
            ex.hasDamagedArmor = CombatOps.Backpack.hasDamagedArmor(inv);
            for (EnemyState e : enemies) if (e.ranged) ex.enemyRanged = true;
            for (EnemyState e : enemies) if (e.shielding) ex.enemyShield = true;
            ex.battleTicks = inCombat ? (int) (tick - combatStartTick) : 0;
            syncEnemyIntel();

            tactic = tactics.select(allies, targets.count(), hp, avgEnemyHp,
                    world.highGround, world.night, world.raining,
                    surrounded, lowAmmo, needHeal, role, ex);
            usedThisFight.add(tactic);
        }

        /* 4.7 评分（22 项）与指令 */
        if (inCombat) {
            syncScorer(ps, enemies, nearestDist);
            /* 节流：爆炸动作与起飞动作都必须隔一段冷却。
             * 原来 Performance 这个类整个没接线——explosionThrottleTicks / airborneThrottleTicks
             * 两个配置项都是死配置，理论上可以每 tick 丢一颗 TNT。这里把闸门真正装上：
             * 冷却期内直接把该类动作从候选里剔掉（让位给次优动作），而不是整条指令降级成 MICRO。 */
            boolean explosionReady = perf.canExplosion(nowMs);
            boolean airborneReady = perf.canAirborne(nowMs);
            List<CombatDoctrine.ActionScore> cands = scorer.all();
            if (!explosionReady || !airborneReady) {
                List<CombatDoctrine.ActionScore> kept = new ArrayList<>(cands.size());
                for (CombatDoctrine.ActionScore s : cands) {
                    String tag = mapSpecial(s.action);
                    if (tag != null && isExplosiveAction(tag) && !explosionReady) continue;
                    if ("GLIDE_DIVE".equals(tag) && !airborneReady) continue;
                    kept.add(s);
                }
                cands = kept;
            }
            CombatDoctrine.ActionScore top = scorer.select(cands);
            /* MICRO 必须**每 tick 都发**：执行层只从 MICRO 里读"当前该用哪种打法"（doctrineTactic）。
             * 原来只有"没有高分动作"时才发 MICRO，于是发特殊指令的那一 tick 执行层读到的还是上一 tick 的
             * 打法（甚至战后永久停在最后一种），特殊动作与打法可能互相打架。 */
            out.add(new Directive("MICRO", tactic.micro(),
                    (top != null && top.value >= 35
                            ? "评分" + CombatDoctrine.fmt(top.value) + " · " + top.action
                            : "无高分动作") + " · " + tactic.cn));
            if (top != null && top.value >= 35) {
                String name = mapSpecial(top.action);
                if (name != null) {
                    if (isExplosiveAction(name)) perf.markExplosion(nowMs);
                    if ("GLIDE_DIVE".equals(name)) perf.markAirborne(nowMs);
                    out.add(new Directive(name, focusTarget, "评分" + CombatDoctrine.fmt(top.value)
                            + " · " + tactic.cn + " · " + top.action));
                } else if ("PLACE_BLOCK".equals(top.action)) {
                    /* PLACE_BLOCK 在评分里是最常赢的那一项之一，但 mapSpecial 没有它 →
                     * 原来这一项分再高也不会真的砌墙。这里翻成执行层认识的 BUILD_WALL。 */
                    out.add(new Directive("MICRO", "BUILD_WALL",
                            "评分" + CombatDoctrine.fmt(top.value) + " · 需要掩体"));
                } else if ("SWAP_WEAPON".equals(top.action)) {
                    /* 同理：换武器评分赢了却没人执行 → 翻成 EQUIP 指令（只在真推荐得出时才发） */
                    String enemyId = learning.hottestEnemy();
                    CombatData.WeaponStats best = weapons.best(inv, enemyId == null ? "generic" : enemyId);
                    if (best != null && !best.type.itemId.isEmpty()) {
                        out.add(new Directive("EQUIP", best.type.itemId,
                                "评分" + CombatDoctrine.fmt(top.value) + " · 换武器"));
                    }
                }
            }

            /* 卡住：要求一次脱困位移 */
            if (stuck) {
                double turn = pathfinder.randomTurn(rnd);
                out.add(new Directive("UNSTUCK", CombatDoctrine.fmt(turn), "连续 " + pathfinder.stuckTicks() + " tick 未移动"));
                pathfinder.reset();
            }
        } else {
            /* 非战斗：探索/整备 */
            if (ps.health < ps.maxHealth * 0.5) out.add(new Directive("EAT", "GOLDEN_APPLE", "非战斗回血"));
            if (learning.self().battles > 0 || !learning.enemies().isEmpty()) {
                /* 按"最值得准备的敌人"真实画像选武器；没画像才退回自身历史最佳 */
                String enemyId = learning.hottestEnemy();
                String best = weapons.best(inv, enemyId == null ? "generic" : enemyId).type.itemId;
                if (enemyId != null && !best.equals(ps.mainHand)) {
                    out.add(new Directive("EQUIP", best,
                            "针对 " + enemyId + " · " + learning.counter(enemyId)));
                } else if (enemyId == null && !best.equals(ps.mainHand)) {
                    out.add(new Directive("EQUIP", best, "学会的最佳武器"));
                }
            }
            out.add(new Directive("EXPLORE", "", "非战斗巡航"));
        }

        /* 4.8 信号（每 20 tick） */
        if (tick % 20 == 0) {
            if (ps.health < ps.maxHealth * (cfg.emergencyHealthThreshold / 100.0)) {
                signals.emit(CombatTypes.Signal.LOW_HEALTH, nowMs, "血量危急 " + CombatDoctrine.fmt(ps.health));
            }
            if (backpack.lowSupplies(inv)) {
                signals.emit(CombatTypes.Signal.SUPPLY_NEEDED, nowMs, "补给不足");
            }
            if (targets.count() >= 3) {
                signals.emit(CombatTypes.Signal.DANGER_EXPLOSION, nowMs, "被 " + targets.count() + " 个目标围攻");
            }
        }

        /* 4.9 学习维护（每 100 tick + 每 60s 落盘） */
        if (tick % 100 == 0) {
            learning.decay();
            learning.periodic(nowMs);
        }

        /* 4.10 反馈环统计 */
        http.record(0, true);

        lastDirective = out.isEmpty() ? "IDLE" : out.get(0).name;
        for (Directive d : out) directiveCounts.merge(d.name, 1, Integer::sum);
        return out;
    }

    private static double safeRatio(double v, double max) {
        return max <= 1e-9 ? 1.0 : Math.max(0.0, Math.min(1.0, v / max));
    }

    private void syncScorer(PlayerState ps, List<EnemyState> enemies, double nearestDist) {
        scorer.playerHp = ps.health;
        scorer.playerMaxHp = ps.maxHealth;
        EnemyState t = null;
        for (EnemyState e : enemies) {
            if (focusTarget != null && e.id.equals(focusTarget)) t = e;
        }
        if (t == null && !enemies.isEmpty()) t = enemies.get(0);
        if (t != null) {
            scorer.targetHp = t.health;
            scorer.targetMaxHp = t.maxHealth;
            scorer.targetShielding = t.shielding;
        }
        scorer.distance = nearestDist;
        CombatTypes.ThreatLevel lvl = CombatTypes.ThreatLevel.of(targets.averageThreat());
        scorer.threat = lvl;
        scorer.groupTargets = targets.count();
        scorer.hasShield = has("shield");
        scorer.hasBow = has("bow") || has("crossbow");
        scorer.hasArrows = count("arrow") > 0;
        scorer.hasPearl = has("ender_pearl");
        scorer.hasWater = has("water_bucket");
        scorer.hasLava = has("lava_bucket");
        scorer.hasWeb = has("cobweb");
        scorer.hasCrystal = has("end_crystal");
        scorer.hasTnt = has("tnt");
        scorer.hasBed = has("_bed") || has("bed");
        scorer.hasTotem = has("totem_of_undying");
        scorer.hasPotion = has("potion");
        scorer.hasFood = has("apple") || has("bread") || has("cooked");
        scorer.hasRod = has("fishing_rod");
        scorer.hasTrident = has("trident");
        scorer.hasElytra = has("elytra");
        scorer.hasSnowball = has("snowball");
        scorer.usesAxe = ps.mainHand.contains("axe");
        scorer.hasAxe = has("axe");
        scorer.airborne = ps.airborne;
        scorer.hasBlock = has("cobblestone") || has("stone") || has("dirt")
                || has("planks") || has("obsidian") || has("deepslate");
        scorer.allies = ps.alliesNear;
        scorer.inNetherOrEnd = world.inNetherOrEnd;
    }

    /** 把评分动作名映射成可落地指令；返回 null 表示交给 CombatCore 微动作层。 */
    /** 这些动作一执行就要"炸"，必须过爆炸节流。 */
    private boolean isExplosiveAction(String name) {
        return "EXPLOSIVE".equals(name) || "PLACE_TNT".equals(name)
                || "PLACE_CRYSTAL".equals(name) || "BED_EXPLOSION".equals(name);
    }

    private String mapSpecial(String action) {
        switch (action) {
            case "EXPLOSIVE": return "EXPLOSIVE";
            case "PLACE_CRYSTAL": return "PLACE_CRYSTAL";
            case "BED_EXPLOSION": return "BED_EXPLOSION";
            case "PLACE_TNT": return "PLACE_TNT";
            case "FISHING_ROD": return "FISHING_ROD";
            case "ENDER_PEARL": return "ENDER_PEARL";
            case "WATER_BUCKET": return "WATER_BUCKET";
            case "LAVA_BUCKET": return "LAVA_BUCKET";
            case "PLACE_WEB": return "PLACE_WEB";
            case "SNOWBALL_INTERRUPT": return "SNOWBALL_INTERRUPT";
            case "GLIDE_DIVE": return "GLIDE_DIVE";
            case "TRIDENT_RUSH": return "TRIDENT_RUSH";
            case "TOTEM": return "TOTEM";
            case "POTION": return "POTION";
            case "SEND_SIGNAL": return "SEND_SIGNAL";
            default: return null;
        }
    }

    /* ==================================================================== */
    /*  5) 记账接口（由 MC 侧回填真实结果）                                  */
    /* ==================================================================== */

    public void noteDamageDealt(double dmg, String targetId) {
        combatDealt += Math.max(0, dmg);
        /* 原来这里调 learning.kill(...)：即"每一下伤害都算一次击杀"。
         * 执行层每 tick 都在回填伤害，于是 kills / weaponKills 被灌成天文数字，
         * counter() 直接判成"战法有效，继续"、威胁分虚高。伤害只记伤害，击杀只记击杀。 */
        if (dmg > 0) learning.damage(targetId, dmg);
    }

    public void noteDamageTaken(double dmg) {
        combatTaken += Math.max(0, dmg);
    }

    public void noteHit(boolean hit) {
        learning.hit("main", hit);
    }

    /* ==================================================================== */
    /*  6) 对外快照（给 /doctrine 用）                                       */
    /* ==================================================================== */

    public String doctrineJson() {
        Map<String, String> t = tactics.snapshot();
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"style\":\"").append(styles.current().name()).append("\",");
        sb.append("\"styleCn\":\"").append(styles.current().cn).append("\",");
        sb.append("\"stability\":").append(CombatDoctrine.fmt(styles.stability())).append(',');
        sb.append("\"stabilityHistory\":").append(styles.history().size()).append(',');
        sb.append("\"role\":\"").append(role.name()).append("\",");
        sb.append("\"roleCn\":\"").append(role.cn).append("\",");
        sb.append("\"tactic\":\"").append(t.get("tactic")).append("\",");
        sb.append("\"tacticCn\":\"").append(t.get("tacticCn")).append("\",");
        sb.append("\"tacticWinRate\":").append(t.get("tacticWinRate")).append(',');
        sb.append("\"micro\":\"").append(t.get("tacticMicro")).append("\",");
        sb.append("\"phase\":").append(t.get("phase") == null ? "1" : t.get("phase")).append(',');
        sb.append("\"phaseCn\":\"").append(t.get("phaseCn")).append("\",");
        sb.append("\"tacticLearned\":").append(t.get("tacticLearned") == null ? "0" : t.get("tacticLearned")).append(',');
        sb.append("\"combo\":\"").append(t.get("combo")).append("\",");
        sb.append("\"comboStep\":\"").append(t.get("comboStep")).append("\",");
        sb.append("\"enemyIntel\":\"").append(t.get("enemyIntel")).append("\",");
        /* 诊断位：第二候选 + 进池却赢不了的战术（lastScores 以前只写不读，等于白算） */
        CombatTypes.Tactic second = tactics.secondary();
        sb.append("\"tacticSecondary\":\"").append(second == null ? "" : second.name()).append("\",");
        java.util.Map<CombatTypes.Tactic, Double> scores = tactics.lastScores();
        java.util.List<java.util.Map.Entry<CombatTypes.Tactic, Double>> rank = new ArrayList<>(scores.entrySet());
        rank.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        StringBuilder top = new StringBuilder("[");
        for (int i = 0; i < rank.size() && i < 3; i++) {
            if (i > 0) top.append(',');
            top.append('"').append(rank.get(i).getKey().name()).append(":")
                    .append(CombatDoctrine.fmt(rank.get(i).getValue())).append('"');
        }
        sb.append("\"topScores\":").append(top).append("],");
        sb.append("\"world\":\"").append(world.describe()).append("\",");
        sb.append("\"inCombat\":").append(inCombat).append(',');
        sb.append("\"targets\":").append(targets.count()).append(',');
        sb.append("\"focus\":\"").append(focusTarget == null ? "" : focusTarget).append("\",");
        sb.append("\"memory\":").append(memoryJson()).append(',');
        sb.append("\"learning\":").append(learningJson()).append(',');
        sb.append("\"backpack\":").append(backpackJson()).append(',');
        sb.append("\"signals\":").append(signals.recent().size()).append(',');
        /* directiveCounts 以前只累加不输出 —— 指令分布是排查"只会一招"的唯一入口 */
        StringBuilder dirs = new StringBuilder("{");
        int dn = 0;
        for (java.util.Map.Entry<String, Integer> e : directiveCounts.entrySet()) {
            if (dn++ > 0) dirs.append(',');
            dirs.append('"').append(e.getKey()).append("\":").append(e.getValue());
        }
        sb.append("\"directives\":").append(dirs).append("},");
        sb.append("\"http\":").append(CombatDoctrine.fmt(http.successRate()));
        long nowMs2 = System.currentTimeMillis();
        sb.append(",\"explosiveReady\":").append(perf.canExplosion(nowMs2));
        sb.append(",\"airborneReady\":").append(perf.canAirborne(nowMs2));
        sb.append('}');
        return sb.toString();
    }

    private String memoryJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"battles\":").append(memory.battleCount()).append(',');
        sb.append("\"winRate\":").append(CombatDoctrine.fmt(memory.winRate())).append(',');
        sb.append("\"dps\":").append(CombatDoctrine.fmt(memory.averageDPS())).append(',');
        sb.append("\"avgDuration\":").append(CombatDoctrine.fmt(memory.averageDuration())).append(',');
        sb.append("\"avgTaken\":").append(CombatDoctrine.fmt(memory.averageTaken()));
        sb.append('}');
        return sb.toString();
    }

    private String learningJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"enemies\":").append(learning.enemies().size()).append(',');
        sb.append("\"winRate\":").append(CombatDoctrine.fmt(learning.winRate())).append(',');
        sb.append("\"bestWeapon\":\"").append(learning.bestWeapon()).append("\",");
        sb.append("\"topDeathCause\":\"").append(learning.topDeathCause()).append("\"");
        sb.append('}');
        return sb.toString();
    }

    private String backpackJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"items\":").append(inv.size()).append(',');
        sb.append("\"value\":").append(totalValue()).append(',');
        sb.append("\"suppliesLow\":").append(CombatOps.Backpack.lowSupplies(inv));
        sb.append('}');
        return sb.toString();
    }

    public int totalValue() {
        int v = 0;
        for (CombatData.ItemInfo it : inv) v += CombatOps.Backpack.value(it);
        return v;
    }

    public Map<String, Integer> directiveCounts() {
        return new LinkedHashMap<>(directiveCounts);
    }
}
