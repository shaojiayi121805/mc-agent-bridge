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
 * v12 的数据层：武器属性 / 风格与兵种权重 / 物品信息 / 敌人画像 /
 * 自身训练数据 / 战斗记忆 / 多目标表 / 武器目录 / 伤害模型。
 *
 * 全部为纯数据与纯函数，不读写文件、不引用任何 Minecraft 类，
 * 因此可以直接被离线用例断言（tools\CombatCoreTest.java）。
 */
final class CombatData {

    private CombatData() {
    }

    /* ==================================================================== */
    /*  1) 武器属性                                                          */
    /* ==================================================================== */

    public static final class WeaponStats {
        public final CombatTypes.Weapon type;
        public final int baseMelee;
        public final int baseFall;
        public final double attackSpeed;
        public final int range;
        public final int enchantBonus;
        public final boolean breakShield;
        public final boolean knockback;
        public final boolean pierce;

        public WeaponStats(CombatTypes.Weapon type, int enchant, boolean breakShield,
                           boolean knockback, boolean pierce) {
            this.type = type;
            this.baseMelee = type.meleeDamage;
            this.baseFall = type.fallDamage;
            this.attackSpeed = type.attackSpeed;
            this.range = type.range;
            this.enchantBonus = Math.max(0, enchant);
            this.breakShield = breakShield || type.canBreakShield();
            this.knockback = knockback;
            this.pierce = pierce;
        }

        public int totalMelee() {
            return baseMelee + enchantBonus;
        }

        public int totalFall() {
            return baseFall + enchantBonus;
        }

        public double effectiveSpeed() {
            return attackSpeed * (1.0 + enchantBonus * 0.05);
        }

        public boolean isRanged() { return type.isRanged(); }
        public boolean isMelee() { return type.isMelee(); }
        public boolean isExplosive() { return type.isExplosive(); }
        public boolean isUtility() { return type.isUtility(); }
        public boolean isFallDamageWeapon() { return type.isFallDamageWeapon(); }
    }

    /* ==================================================================== */
    /*  2) 风格 / 兵种权重                                                   */
    /* ==================================================================== */

    public static final class StyleParams {
        public CombatTypes.Style style;
        public double aggressiveness;
        public double defenseWeight;
        public double distancePreference;
        public double itemUsage;
        public double mobility;
        public double blockFrequency;
        public double pursuitWill;
        public double signalFrequency;

        public StyleParams(CombatTypes.Style style) {
            apply(style);
        }

        public final void apply(CombatTypes.Style s) {
            this.style = s;
            this.aggressiveness = s.aggressiveness;
            this.defenseWeight = s.defenseWeight;
            this.distancePreference = s.distancePreference;
            this.itemUsage = s.itemUsageWeight;
            this.mobility = s.mobilityWeight;
            this.blockFrequency = s.blockFrequency;
            this.pursuitWill = s.pursuitWill;
            this.signalFrequency = s.signalFrequency;
        }
    }

    public static final class RoleParams {
        public CombatTypes.Role role;
        public double meleePriority;
        public double rangedPriority;
        public double utilityPriority;
        public double explosivePriority;
        public double supportPriority;
        public double mobilityPriority;

        public RoleParams(CombatTypes.Role role) {
            apply(role);
        }

        public final void apply(CombatTypes.Role r) {
            this.role = r;
            switch (r) {
                case INFANTRY:
                    meleePriority = 1.5; rangedPriority = 0.5; utilityPriority = 0.8;
                    explosivePriority = 0.3; supportPriority = 1.2; mobilityPriority = 0.7;
                    break;
                case ARCHER:
                    meleePriority = 0.5; rangedPriority = 1.5; utilityPriority = 0.6;
                    explosivePriority = 0.2; supportPriority = 0.7; mobilityPriority = 1.0;
                    break;
                case AIRBORNE:
                    meleePriority = 0.6; rangedPriority = 0.8; utilityPriority = 1.2;
                    explosivePriority = 1.3; supportPriority = 0.9; mobilityPriority = 1.5;
                    break;
                case ENGINEER_UNIT:
                    meleePriority = 0.4; rangedPriority = 0.3; utilityPriority = 1.5;
                    explosivePriority = 1.4; supportPriority = 0.6; mobilityPriority = 0.5;
                    break;
                case LOGISTICS:
                    meleePriority = 0.3; rangedPriority = 0.2; utilityPriority = 0.5;
                    explosivePriority = 0.1; supportPriority = 1.5; mobilityPriority = 0.4;
                    break;
                case COMMANDER_UNIT:
                    meleePriority = 0.6; rangedPriority = 0.7; utilityPriority = 0.8;
                    explosivePriority = 0.5; supportPriority = 1.3; mobilityPriority = 0.8;
                    break;
                default:
                    meleePriority = 1.0; rangedPriority = 1.0; utilityPriority = 1.0;
                    explosivePriority = 1.0; supportPriority = 1.0; mobilityPriority = 1.0;
            }
        }
    }

    /* ==================================================================== */
    /*  3) 物品信息                                                          */
    /* ==================================================================== */

    public static final class ItemInfo {
        public final String id;
        public final CombatTypes.ItemKind kind;
        public final int quantity;
        public final int durability;
        public final int enchantLevel;
        public final int value;
        public final int slot;

        public ItemInfo(String id, CombatTypes.ItemKind kind, int qty, int dur, int enchant, int value) {
            this(id, kind, qty, dur, enchant, value, -1);
        }

        public ItemInfo(String id, CombatTypes.ItemKind kind, int qty, int dur, int enchant, int value, int slot) {
            this.id = id == null ? "unknown" : id;
            this.kind = kind == null ? CombatTypes.ItemKind.MATERIAL : kind;
            this.quantity = Math.max(0, qty);
            this.durability = dur;
            this.enchantLevel = Math.max(0, enchant);
            this.value = value;
            this.slot = slot;
        }

        public boolean isLowDurability() {
            return durability > 0 && durability < 20;
        }

        public boolean isBroken() {
            return durability == 0 && kind == CombatTypes.ItemKind.WEAPON;
        }

        public boolean isStackable() {
            return quantity > 1 || kind == CombatTypes.ItemKind.JUNK;
        }
    }

    /* ==================================================================== */
    /*  4) 敌人画像                                                          */
    /* ==================================================================== */

    public static final class EnemyProfile {
        public final String id;
        public final String type;
        public int encounters;
        public int kills;
        public int deaths;
        public double avgDealt;
        public double avgTaken;
        public double avgDuration;
        public int shieldUse;
        public int potionUse;
        public int retreatCount;
        public int rangedEngagements;
        public long lastEncounterMs;
        /** 上一次衰减的时间：衰减只能"每 7 天一次"，否则每 tick 调都在乘一遍衰减率，几秒内画像就被抹平。 */
        public long lastDecayMs;
        public final Map<String, Integer> patterns = new LinkedHashMap<>();

        public EnemyProfile(String id, String type) {
            this.id = id;
            this.type = type == null ? "" : type;
        }

        public void recordEncounter() {
            encounters++;
            lastEncounterMs = System.currentTimeMillis();
        }

        public void recordKill() { kills++; }

        public void recordDeath() { deaths++; }

        public void recordDealt(double dmg) {
            avgDealt = encounters > 0 ? (avgDealt * (encounters - 1) + dmg) / encounters : dmg;
        }

        public void recordTaken(double dmg) {
            avgTaken = encounters > 0 ? (avgTaken * (encounters - 1) + dmg) / encounters : dmg;
        }

        public void recordDuration(double sec) {
            avgDuration = encounters > 0 ? (avgDuration * (encounters - 1) + sec) / encounters : sec;
        }

        public void recordPattern(String p) {
            if (p == null || p.isEmpty()) return;
            patterns.merge(p, 1, Integer::sum);
        }

        public String topPattern() {
            String best = "none";
            int bestN = 0;
            for (Map.Entry<String, Integer> e : patterns.entrySet()) {
                if (e.getValue() > bestN) {
                    bestN = e.getValue();
                    best = e.getKey();
                }
            }
            return best;
        }

        public double threatScore() {
            return kills * 2.0 + avgDealt * 0.5 + encounters * 0.3;
        }
    }

    /* ==================================================================== */
    /*  5) 自身训练数据                                                      */
    /* ==================================================================== */

    public static final class SelfTraining {
        public final Map<String, Integer> weaponKills = new LinkedHashMap<>();
        public final Map<String, Integer> weaponHits = new LinkedHashMap<>();
        public final Map<String, Double> weaponDamage = new LinkedHashMap<>();
        /** 该武器累计打出的总伤害（不除击杀数）。原来全靠"每击杀平均"代替，一场 100 点的仗
         *  被并进一次击杀里，平均伤害直接翻十倍。 */
        public final Map<String, Double> weaponTotalDamage = new LinkedHashMap<>();
        public final Map<String, Double> weaponAccuracy = new LinkedHashMap<>();
        public final Map<String, Integer> deathCauses = new LinkedHashMap<>();
        public final Map<String, Integer> strategyOk = new LinkedHashMap<>();
        public final Map<String, Integer> strategyBad = new LinkedHashMap<>();
        public int battles;
        public int wins;
        public int losses;
        public long lastUpdateMs = System.currentTimeMillis();

        public void recordWeaponKill(String weapon, double dmg) {
            if (weapon == null || weapon.isEmpty()) return;
            int n = weaponKills.merge(weapon, 1, Integer::sum);
            double prev = weaponDamage.getOrDefault(weapon, 0.0);
            weaponDamage.put(weapon, (prev * (n - 1) + dmg) / n);
        }

        /** 累计伤害（不做平均），用于战后总账。 */
        public void recordWeaponDamage(String weapon, double dmg) {
            if (weapon == null || weapon.isEmpty()) return;
            weaponTotalDamage.merge(weapon, Math.max(0.0, dmg), Double::sum);
        }

        public void recordWeaponHit(String weapon, boolean hit) {            if (weapon == null || weapon.isEmpty()) return;
            int n = weaponHits.merge(weapon, 1, Integer::sum);
            double prev = weaponAccuracy.getOrDefault(weapon, 0.0);
            weaponAccuracy.put(weapon, (prev * (n - 1) + (hit ? 1.0 : 0.0)) / n);
        }

        public void recordDeathCause(String cause) {
            if (cause == null || cause.isEmpty()) return;
            deathCauses.merge(cause, 1, Integer::sum);
        }

        public void recordStrategy(String strategy, boolean ok) {
            if (strategy == null || strategy.isEmpty()) return;
            if (ok) strategyOk.merge(strategy, 1, Integer::sum);
            else strategyBad.merge(strategy, 1, Integer::sum);
        }

        public void recordBattle(boolean win) {
            battles++;
            if (win) wins++;
            else losses++;
            lastUpdateMs = System.currentTimeMillis();
        }

        public double winRate() {
            return battles > 0 ? (double) wins / battles : 0.0;
        }

        public String bestWeapon() {
            String best = "none";
            int bestN = 0;
            for (Map.Entry<String, Integer> e : weaponKills.entrySet()) {
                if (e.getValue() > bestN) {
                    bestN = e.getValue();
                    best = e.getKey();
                }
            }
            return best;
        }

        public String topDeathCause() {
            String best = "none";
            int bestN = 0;
            for (Map.Entry<String, Integer> e : deathCauses.entrySet()) {
                if (e.getValue() > bestN) {
                    bestN = e.getValue();
                    best = e.getKey();
                }
            }
            return best;
        }
    }

    /* ==================================================================== */
    /*  6) 战斗记忆                                                          */
    /* ==================================================================== */

    public static final class BattleMemory {
        public static final class Record {
            public final boolean won;
            public final String enemyType;
            public final String weapon;
            public final double dealt;
            public final double taken;
            public final double durationSec;
            public final long whenMs;

            public Record(boolean won, String enemy, String weapon,
                          double dealt, double taken, double dur) {
                this.won = won;
                this.enemyType = enemy;
                this.weapon = weapon;
                this.dealt = dealt;
                this.taken = taken;
                this.durationSec = dur;
                this.whenMs = System.currentTimeMillis();
            }
        }

        private final List<Record> history = new ArrayList<>();
        private int battles;
        private int wins;
        private int losses;

        public void recordBattle(boolean win, String enemyType, String weapon,
                                 double dealt, double taken, double durationSec) {
            history.add(new Record(win, enemyType, weapon, dealt, taken, durationSec));
            battles++;
            if (win) wins++;
            else losses++;
        }

        public int battleCount() { return battles; }
        public int winCount() { return wins; }
        public int lossCount() { return losses; }

        public double winRate() {
            return battles > 0 ? (double) wins / battles : 0.0;
        }

        public double averageDPS() {
            double dmg = 0, dur = 0;
            for (Record r : history) {
                dmg += r.dealt;
                dur += r.durationSec;
            }
            return dur > 0 ? dmg / dur : 0.0;
        }

        public double averageDuration() {
            if (history.isEmpty()) return 0.0;
            double sum = 0;
            for (Record r : history) sum += r.durationSec;
            return sum / history.size();
        }

        public double averageTaken() {
            if (history.isEmpty()) return 0.0;
            double sum = 0;
            for (Record r : history) sum += r.taken;
            return sum / history.size();
        }

        /** 最近 n 场（越近越靠后）。 */
        public List<Record> recent(int n) {
            int size = Math.min(Math.max(0, n), history.size());
            return new ArrayList<>(history.subList(history.size() - size, history.size()));
        }

        public List<Record> all() {
            return Collections.unmodifiableList(history);
        }

        public void clear() { history.clear(); battles = wins = losses = 0; }
    }

    /* ==================================================================== */
    /*  7) 多目标                                                            */
    /* ==================================================================== */

    public static final class MultiTarget {
        public static final class Target {
            public final String id;
            public final String type;
            public double threat;
            public double distance;
            public final boolean ranged;
            public double hpRatio = 1.0;

            public Target(String id, String type, double threat, double distance, boolean ranged) {
                this.id = id;
                this.type = type == null ? "" : type;
                this.threat = threat;
                this.distance = distance;
                this.ranged = ranged;
            }
        }

        private final List<Target> targets = new ArrayList<>();

        public void clear() { targets.clear(); }

        public void add(Target t) { targets.add(t); }

        public boolean remove(String id) { return targets.removeIf(t -> t.id.equals(id)); }

        /**
         * 该打谁：不再只看威胁值。威胁高但满血的敌人先放着，
         * "快死的 + 近的 + 不是远程风筝我的"更该先解决。
         * priority = threat + (1-hpRatio)*0.6 + (ranged?0:0.2) - distance*0.02
         */
        public double priority(Target t) {
            if (t == null) return -1;
            double hp = t.hpRatio <= 0 ? 0 : Math.min(1, t.hpRatio);
            return t.threat + (1 - hp) * 0.6 + (t.ranged ? 0 : 0.2) - t.distance * 0.02;
        }

        public Target highest() {
            Target best = null;
            double bestScore = Double.NEGATIVE_INFINITY;
            for (Target t : targets) {
                double s = priority(t);
                if (s > bestScore) {
                    bestScore = s;
                    best = t;
                }
            }
            return best;
        }

        public String highestId() {
            Target t = highest();
            return t == null ? null : t.id;
        }

        public List<Target> sorted() {
            List<Target> copy = new ArrayList<>(targets);
            copy.sort((a, b) -> Double.compare(priority(b), priority(a)));
            return copy;
        }

        public int count() { return targets.size(); }

        public int rangedCount() {
            int n = 0;
            for (Target t : targets) if (t.ranged) n++;
            return n;
        }

        public boolean hasAoe(int minCount) { return targets.size() >= minCount; }

        /** 聚合半径内目标数与到中心距离，用于爆炸/群伤判定。 */
        public int within(double radius, double cx, double cy, double cz,
                          double[] xs, double[] ys, double[] zs) {
            int n = 0;
            for (int i = 0; i < targets.size() && i < xs.length; i++) {
                double dx = xs[i] - cx, dy = ys[i] - cy, dz = zs[i] - cz;
                if (dx * dx + dy * dy + dz * dz <= radius * radius) n++;
            }
            return n;
        }

        public double averageThreat() {
            if (targets.isEmpty()) return 0.0;
            double sum = 0;
            for (Target t : targets) sum += t.threat;
            return sum / targets.size();
        }
    }

    /* ==================================================================== */
    /*  8) 武器目录                                                          */
    /* ==================================================================== */

    public static final class Catalog {
        private static final Map<CombatTypes.Weapon, WeaponStats> TABLE = new HashMap<>();

        static {
            init();
        }

        private Catalog() {
        }

        private static void init() {
            for (CombatTypes.Weapon w : CombatTypes.Weapon.values()) {
                int enchant = 0;
                boolean knock = false;
                boolean pierce = false;
                switch (w) {
                    case DIAMOND_SWORD: enchant = 1; knock = true; break;
                    case NETHERITE_SWORD: enchant = 2; knock = true; break;
                    case IRON_AXE: case GOLD_AXE: enchant = 1; break;
                    case DIAMOND_AXE: enchant = 2; break;
                    case NETHERITE_AXE: enchant = 3; knock = true; break;
                    case TRIDENT: enchant = 1; knock = true; pierce = true; break;
                    case MACE: knock = true; break;
                    default: break;
                }
                TABLE.put(w, new WeaponStats(w, enchant, w.canBreakShield(), knock, pierce));
            }
        }

        public static WeaponStats stats(CombatTypes.Weapon w) {
            return TABLE.get(w);
        }

        public static WeaponStats statsOfItem(ItemInfo item) {
            if (item == null) return null;
            CombatTypes.Weapon w = CombatTypes.Weapon.fromItemId(item.id);
            if (w == null) return null;
            WeaponStats base = TABLE.get(w);
            if (base == null) return null;
            if (item.enchantLevel == base.enchantBonus) return base;
            return new WeaponStats(w, item.enchantLevel, w.canBreakShield(),
                    base.knockback, base.pierce);
        }

        public static WeaponStats bestMelee(List<ItemInfo> inv) {
            WeaponStats best = null;
            for (ItemInfo it : inv) {
                WeaponStats st = statsOfItem(it);
                if (st != null && st.isMelee() && !it.isBroken()) {
                    if (best == null || st.totalMelee() > best.totalMelee()) best = st;
                }
            }
            return best;
        }

        public static WeaponStats bestRanged(List<ItemInfo> inv) {
            WeaponStats best = null;
            for (ItemInfo it : inv) {
                WeaponStats st = statsOfItem(it);
                if (st != null && st.isRanged()) {
                    if (best == null || st.range > best.range) best = st;
                }
            }
            return best;
        }

        public static WeaponStats bestExplosive(List<ItemInfo> inv) {
            for (ItemInfo it : inv) {
                if (it.kind == CombatTypes.ItemKind.EXPLOSIVE && it.quantity > 0) {
                    return statsOfItem(it);
                }
            }
            return null;
        }
    }

    /* ==================================================================== */
    /*  9) 伤害模型                                                          */
    /* ==================================================================== */

    public static final class Damage {
        private Damage() {
        }

        /** 近战：暴击 +1.5x，>3 格按 0.1/格衰减，风格攻击性再乘一次。 */
        public static double melee(WeaponStats w, boolean crit, CombatTypes.Style style, double distance) {
            double base = w.totalMelee();
            double mul = 1.0;
            if (crit) mul += 0.50;
            if (distance > 3) mul -= (distance - 3) * 0.10;
            if (style != null) mul *= style.aggressiveness;
            return Math.max(1.0, base * Math.max(0.25, mul));
        }

        /** 远程：距离每格 -2%，爆头 +50%。 */
        public static double ranged(WeaponStats w, double distance, boolean headshot) {
            double base = w != null && w.range > 0 ? 6.0 : 4.0;
            double mul = 1.0 - distance * 0.02;
            if (headshot) mul += 0.50;
            return Math.max(1.0, base * Math.max(0.2, mul));
        }

        public static double explosive(double base, double contactRate) {
            return base * clamp01(contactRate);
        }

        /** 重锤：下落距离 6/格 + 附魔。 */
        public static double maceFall(double fallDistance, int enchant) {
            return Math.max(0.0, fallDistance * 6.0 + enchant);
        }

        public static int fishingRodStunTicks() { return 10; }

        public static double snowballKnockback() { return 0.8; }

        public static int enderPearlDamage() { return 5; }

        public static double tridentRush(double speed) { return 8.0 + speed * 2.0; }

        /* 爆炸基准按原版：困难模式取实测上限，普通取保守值。 */
        public static double crystal(double contactRate, boolean hard) {
            return explosive(hard ? 127.5 : 6.0, contactRate);
        }

        public static double anchor(double contactRate, boolean hard) {
            return explosive(hard ? 106.5 : 5.0, contactRate);
        }

        public static double bed(double contactRate, boolean hard) {
            return explosive(hard ? 50.0 : 5.0, contactRate);
        }

        public static double tnt(double contactRate, boolean hard) {
            return explosive(hard ? 40.0 : 4.0, contactRate);
        }

        /**
         * 友伤自检：以爆心为圆心，自己与队友是否在杀伤半径内。
         * 返回 true 表示"可以炸"。
         */
        public static boolean blastSafe(double blastRadius, double selfDist,
                                        double nearestAllyDist, boolean allowFriendlyFire) {
            if (!allowFriendlyFire && nearestAllyDist < blastRadius) return false;
            return selfDist > blastRadius * 0.75;
        }

        private static double clamp01(double v) {
            return Math.max(0.0, Math.min(1.0, v));
        }
    }
}
