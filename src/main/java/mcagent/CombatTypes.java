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
 * v12「终极战斗核心」的全部枚举（8 风格 / 6 兵种 / 24 武器 / 9 物品类别 /
 * 6 威胁等级 / 43 战术 / 11 信号 / 12 学习事件）。
 *
 * 设计原则同参考实现：不改原版机制，风格只改变"判断权重与节奏"。
 * 本文件只放枚举常量与查表，任何需要世界状态的逻辑都不在这里。
 */
final class CombatTypes {

    private CombatTypes() {
    }

    /* ==================================================================== */
    /*  1) 战斗风格（8 种，8 轴权重）                                        */
    /* ==================================================================== */

    public enum Style {
        BERSERKER("狂战士", 1.40, 0.85, 1.30, 0.90, 1.20, 0.70, 1.35, 0.75),
        GUARDIAN("守护者", 0.90, 1.30, 0.95, 1.00, 0.80, 1.25, 0.95, 0.85),
        SNIPER("狙击手", 0.80, 0.90, 0.70, 1.35, 0.75, 0.85, 1.20, 0.90),
        SKIRMISHER("游击者", 1.10, 0.95, 1.25, 1.00, 1.15, 0.90, 1.10, 0.95),
        COMMANDER("指挥官", 0.85, 0.90, 0.95, 0.90, 0.85, 0.80, 1.40, 1.45),
        ENGINEER("工程师", 0.90, 0.95, 1.00, 0.80, 1.00, 0.90, 1.30, 1.05),
        PLUNDERER("掠夺者", 1.15, 0.90, 1.05, 1.00, 1.00, 0.95, 1.25, 0.90),
        SURVIVOR("生存主义者", 0.75, 1.25, 1.00, 0.85, 0.70, 1.10, 1.15, 0.80);

        public final String cn;
        public final double aggressiveness;
        public final double defenseWeight;
        public final double distancePreference;
        public final double itemUsageWeight;
        public final double mobilityWeight;
        public final double blockFrequency;
        public final double pursuitWill;
        public final double signalFrequency;

        Style(String cn, double agg, double def, double dist, double item,
              double mob, double block, double pursuit, double signal) {
            this.cn = cn;
            this.aggressiveness = agg;
            this.defenseWeight = def;
            this.distancePreference = dist;
            this.itemUsageWeight = item;
            this.mobilityWeight = mob;
            this.blockFrequency = block;
            this.pursuitWill = pursuit;
            this.signalFrequency = signal;
        }

        /** 按接口里用的风格名解析（RAGE/FORT/CALC/... 也接受）。 */
        public static Style parse(String s) {
            if (s == null) return null;
            String u = s.trim().toUpperCase(java.util.Locale.ROOT);
            for (Style st : values()) {
                if (st.name().equals(u)) return st;
            }
            switch (u) {
                case "RAGE": return BERSERKER;
                case "FORT": case "FORTUNE": case "GUARD": return GUARDIAN;
                case "CALC": case "SNIPE": return SNIPER;
                case "GUER": case "HARASS": return SKIRMISHER;
                case "CMD": case "COMMAND": return COMMANDER;
                case "ENG": case "BUILD": return ENGINEER;
                case "LOOT": case "RAID": return PLUNDERER;
                case "SURVIVE": return SURVIVOR;
                default: return null;
            }
        }
    }

    /* ==================================================================== */
    /*  2) 兵种（6 种，与风格组成双维度）                                    */
    /* ==================================================================== */

    public enum Role {
        INFANTRY("步兵", "剑/斧/盾，前排抗线"),
        ARCHER("射手", "弓/弩/箭，远程压制"),
        AIRBORNE("空军", "鞘翅+烟花，高空打击"),
        ENGINEER_UNIT("工兵", "方块/TNT/水桶，地形控制"),
        LOGISTICS("后勤", "箱子/潜影盒/铁砧，物资保障"),
        COMMANDER_UNIT("指挥", "信号/标记，战场调度");

        public final String cn;
        public final String desc;

        Role(String cn, String desc) {
            this.cn = cn;
            this.desc = desc;
        }

        public static Role parse(String s) {
            if (s == null) return null;
            String u = s.trim().toUpperCase(java.util.Locale.ROOT);
            for (Role r : values()) if (r.name().equals(u)) return r;
            switch (u) {
                case "INF": return INFANTRY;
                case "ARC": case "BOW": return ARCHER;
                case "AIR": return AIRBORNE;
                case "ENG": return ENGINEER_UNIT;
                case "LOG": return LOGISTICS;
                case "CMD": return COMMANDER_UNIT;
                default: return null;
            }
        }
    }

    /* ==================================================================== */
    /*  3) 武器目录（基础伤害 / 攻击速度 / 射程）                            */
    /* ==================================================================== */

    public enum Weapon {
        WOOD_SWORD("木剑", "wooden_sword", 4, 0, 0.6, 0),
        STONE_SWORD("石剑", "stone_sword", 5, 0, 0.6, 0),
        IRON_SWORD("铁剑", "iron_sword", 6, 0, 0.6, 0),
        GOLD_SWORD("金剑", "golden_sword", 4, 0, 0.6, 0),
        DIAMOND_SWORD("钻石剑", "diamond_sword", 7, 0, 0.6, 0),
        NETHERITE_SWORD("下界合金剑", "netherite_sword", 8, 0, 0.6, 0),
        WOOD_AXE("木斧", "wooden_axe", 7, 0, 1.0, 0),
        STONE_AXE("石斧", "stone_axe", 8, 0, 1.0, 0),
        IRON_AXE("铁斧", "iron_axe", 9, 0, 1.0, 0),
        GOLD_AXE("金斧", "golden_axe", 7, 0, 1.0, 0),
        DIAMOND_AXE("钻石斧", "diamond_axe", 9, 0, 1.0, 0),
        NETHERITE_AXE("下界合金斧", "netherite_axe", 10, 0, 1.0, 0),
        BOW("弓", "bow", 0, 0, 0.5, 20),
        CROSSBOW("弩", "crossbow", 0, 0, 0.5, 15),
        TRIDENT("三叉戟", "trident", 8, 0, 0.7, 18),
        MACE("重锤", "mace", 0, 12, 0.8, 0),
        SPECTRAL_ARROW("光灵箭", "spectral_arrow", 0, 0, 0, 20),
        SNOWBALL("雪球", "snowball", 0, 0, 0, 5),
        EGG("鸡蛋", "egg", 0, 0, 0, 5),
        FISHING_ROD("鱼竿", "fishing_rod", 0, 0, 0, 8),
        END_CRYSTAL("末地水晶", "end_crystal", 0, 0, 0, 3),
        ANCHOR_CHARGE("重生锚充能", "respawn_anchor", 0, 0, 0, 3),
        BED("床炸", "bed", 0, 0, 0, 3),
        TNT("TNT", "tnt", 0, 0, 0, 5);

        public final String cn;
        public final String itemId;
        public final int meleeDamage;
        public final int fallDamage;
        public final double attackSpeed;
        public final int range;

        Weapon(String cn, String itemId, int melee, int fall, double speed, int range) {
            this.cn = cn;
            this.itemId = itemId;
            this.meleeDamage = melee;
            this.fallDamage = fall;
            this.attackSpeed = speed;
            this.range = range;
        }

        public boolean isRanged() {
            return range > 0 && meleeDamage == 0;
        }

        public boolean isMelee() {
            return meleeDamage > 0;
        }

        public boolean isExplosive() {
            return this == END_CRYSTAL || this == ANCHOR_CHARGE || this == BED || this == TNT;
        }

        public boolean isUtility() {
            return this == FISHING_ROD || this == TRIDENT || this == SNOWBALL || this == EGG;
        }

        public boolean isFallDamageWeapon() {
            return this == MACE;
        }

        public boolean canBreakShield() {
            return name().endsWith("_AXE");
        }

        /** 物品 id → 武器（按后缀优先，避免 "crossbow" 命中 "bow"）。 */
        public static Weapon fromItemId(String id) {
            if (id == null) return null;
            String s = id.toLowerCase(java.util.Locale.ROOT);
            if (s.contains(":")) s = s.substring(s.indexOf(':') + 1);
            if (s.contains("netherite_sword")) return NETHERITE_SWORD;
            if (s.contains("diamond_sword")) return DIAMOND_SWORD;
            if (s.contains("iron_sword")) return IRON_SWORD;
            if (s.contains("golden_sword") || s.contains("gold_sword")) return GOLD_SWORD;
            if (s.contains("stone_sword")) return STONE_SWORD;
            if (s.contains("wooden_sword") || s.contains("wood_sword")) return WOOD_SWORD;
            if (s.contains("netherite_axe")) return NETHERITE_AXE;
            if (s.contains("diamond_axe")) return DIAMOND_AXE;
            if (s.contains("iron_axe")) return IRON_AXE;
            if (s.contains("golden_axe") || s.contains("gold_axe")) return GOLD_AXE;
            if (s.contains("stone_axe")) return STONE_AXE;
            if (s.contains("wooden_axe") || s.contains("wood_axe")) return WOOD_AXE;
            if (s.contains("crossbow")) return CROSSBOW;
            if (s.contains("bow")) return BOW;
            if (s.contains("trident")) return TRIDENT;
            if (s.contains("mace")) return MACE;
            if (s.contains("spectral_arrow")) return SPECTRAL_ARROW;
            if (s.contains("snowball")) return SNOWBALL;
            if (s.contains("egg")) return EGG;
            if (s.contains("fishing_rod")) return FISHING_ROD;
            if (s.contains("end_crystal")) return END_CRYSTAL;
            if (s.contains("respawn_anchor")) return ANCHOR_CHARGE;
            if (s.contains("tnt")) return TNT;
            if (s.contains("bed")) return BED;
            return null;
        }
    }

    /* ==================================================================== */
    /*  4) 物品类别 / 威胁等级                                               */
    /* ==================================================================== */

    public enum ItemKind {
        WEAPON, ARMOR, FOOD, POTION, BOW_ARROW, EXPLOSIVE, UTILITY, MATERIAL, JUNK
    }

    public enum ThreatLevel {
        NONE(0), LOW(1), MEDIUM(2), HIGH(3), CRITICAL(4), MAX(5);

        public final int level;

        ThreatLevel(int level) {
            this.level = level;
        }

        public static ThreatLevel of(double score) {
            if (score >= 90) return MAX;
            if (score >= 65) return CRITICAL;
            if (score >= 45) return HIGH;
            if (score >= 25) return MEDIUM;
            if (score >= 10) return LOW;
            return NONE;
        }
    }

    /* ==================================================================== */
    /*  5) 战术（43 种；含参考实现漏定义却直接引用的弹药倾泻）                */
    /* ==================================================================== */

    public enum Tactic {
        HOLD_LINE("坚守战线", Role.INFANTRY, 1),
        FLANK_ATTACK("侧翼包抄", Role.INFANTRY, 2),
        PROTECT_ALLY("保护队友", Role.INFANTRY, 3),
        KEEP_DISTANCE("保持距离", Role.ARCHER, 1),
        SUPPRESSIVE_FIRE("火力压制", Role.ARCHER, 2),
        PRECISION_SHOT("精准射击", Role.ARCHER, 3),
        AIRSTRIKE("空袭", Role.AIRBORNE, 1),
        DIVE_BOMB("俯冲轰炸", Role.AIRBORNE, 2),
        AIR_COVER("空中掩护", Role.AIRBORNE, 3),
        AIRDROP_SUPPLY("空投补给", Role.AIRBORNE, 4),
        RECONNAISSANCE("侦察巡航", Role.AIRBORNE, 5),
        LURE_AIR("诱敌升空", Role.AIRBORNE, 6),
        NIGHT_RAID("夜间突袭", Role.AIRBORNE, 7),
        EMERGENCY_EVAC("紧急撤离", Role.AIRBORNE, 8),
        FORTIFY("筑垒防守", Role.ENGINEER_UNIT, 1),
        PITFALL("挖坑困敌", Role.ENGINEER_UNIT, 2),
        BRIDGE_BUILD("架桥过河", Role.ENGINEER_UNIT, 3),
        FIRE_FIGHT("灭火救援", Role.ENGINEER_UNIT, 4),
        BLAST_RETREAT("断后拆路", Role.ENGINEER_UNIT, 5),
        TNT_AMBUSH("TNT 伏击", Role.ENGINEER_UNIT, 6),
        FIELD_HOSPITAL("战地医院", Role.LOGISTICS, 1),
        SUPPLY_LINE("弹药输送线", Role.LOGISTICS, 2),
        REPAIR_STATION("装备维修站", Role.LOGISTICS, 3),
        LOOT_RECOVERY("物资回收队", Role.LOGISTICS, 4),
        EMERGENCY_KIT("应急补给包", Role.LOGISTICS, 5),
        RETREAT_ROUTE("撤退路线保障", Role.LOGISTICS, 6),
        FOCUS_FIRE("集火标记", Role.COMMANDER_UNIT, 1),
        RETREAT_ORDER("撤退信号", Role.COMMANDER_UNIT, 2),
        SUPPLY_REQUEST("补给请求", Role.COMMANDER_UNIT, 3),
        ATTACK_SIGNAL("总攻信号", Role.COMMANDER_UNIT, 4),
        INFANTRY_ARTILLERY("步炮协同", null, 1),
        AIR_GROUND_INTEGRATION("空地一体", null, 2),
        ENGINEER_FORT_INFANTRY_DEFEND("工兵筑垒+步兵防守", null, 3),
        LOGISTICS_ESCORT("后勤护航", null, 4),
        PINCER_ATTACK("钳形攻势", null, 5),
        DEEP_STRIKE("纵深突击", null, 6),
        GUERRILLA_HARASS("游击骚扰", null, 7),
        SIEGE_AMBUSH("围点打援", null, 8),
        SCORCHED_EARTH("焦土撤退", null, 9),
        FINAL_ASSAULT("总攻", null, 10),
        DEFENSE_COUNTER("防守反击", null, 11),
        SPECIAL_INFILTRATION("特种渗透", null, 12),
        AMMUNITION_STORM("弹药倾泻", null, 13),

        /* ---- 第二批（2026-11-20 扩充，14→26）--------------------------------
         * 扩充原则：每一条都必须能落到**真实可执行的物品/地形条件**上，
         * 不做"听起来很猛但没有任何触发条件"的空战术。
         * ---------------------------------------------------------------- */
        SHIELD_WALL_ADVANCE("盾墙推进", Role.INFANTRY, 14),
        TOWER_SUPPRESS("制高点压制", Role.ARCHER, 15),
        LAVA_FUNNEL("岩浆引流", Role.ENGINEER_UNIT, 16),
        WEB_TRAP("蛛网陷阱", Role.ENGINEER_UNIT, 17),
        NIGHT_WATCH("夜哨轮换", Role.LOGISTICS, 18),
        PEARL_FLANK("珍珠绕后", null, 19),
        ROD_DISARM("鱼竿缴械", null, 20),
        TOTEM_LAST_STAND("图腾背水", null, 21),
        HIT_AND_RUN("打了就跑", null, 22),
        AMBUSH_WAIT("伏击待机", null, 23),
        ENCIRCLE_SWEEP("合围清扫", null, 24),
        AQUA_RUSH("水域突袭", null, 25),
        SUPPLY_DENIAL("断敌补给", null, 26);

        public final String cn;
        public final Role role;
        public final int priority;

        Tactic(String cn, Role role, int priority) {
            this.cn = cn;
            this.role = role;
            this.priority = priority;
        }

        public boolean isRoleSpecific() {
            return role != null;
        }

        /**
         * 战术 → 执行层微战术（CombatCore 只认 7 种）。
         * 映射原则：以机动/交换比/远程/筑垒四条真实收益为准。
         */
        public String micro() {
            switch (this) {
                case HOLD_LINE: case PROTECT_ALLY: case FORTIFY:
                case ENGINEER_FORT_INFANTRY_DEFEND: case DEFENSE_COUNTER:
                case BRIDGE_BUILD: case FIRE_FIGHT: case REPAIR_STATION:
                case LAVA_FUNNEL: case WEB_TRAP: case NIGHT_WATCH:
                    return "FORTIFY";
                case FLANK_ATTACK: case PINCER_ATTACK: case DEEP_STRIKE:
                case GUERRILLA_HARASS: case SPECIAL_INFILTRATION: case LURE_AIR:
                case PEARL_FLANK: case ENCIRCLE_SWEEP:
                    return "ORBIT";
                case KEEP_DISTANCE: case SUPPRESSIVE_FIRE: case PRECISION_SHOT:
                case AMMUNITION_STORM: case AIR_COVER: case RECONNAISSANCE:
                case TOWER_SUPPRESS:
                    return "POKE";
                case AIRSTRIKE: case DIVE_BOMB: case NIGHT_RAID: case FINAL_ASSAULT:
                case TNT_AMBUSH: case SIEGE_AMBUSH: case ATTACK_SIGNAL:
                case TOTEM_LAST_STAND: case AQUA_RUSH:
                    return "RUSH";
                case EMERGENCY_EVAC: case RETREAT_ORDER: case SCORCHED_EARTH:
                case BLAST_RETREAT: case RETREAT_ROUTE: case HIT_AND_RUN:
                    return "KITE";
                case FOCUS_FIRE: case INFANTRY_ARTILLERY: case AIR_GROUND_INTEGRATION:
                case SUPPLY_DENIAL:
                    return "GRIND";
                case SHIELD_WALL_ADVANCE: case ROD_DISARM: case AMBUSH_WAIT:
                    return "TRADE";
                default:
                    return "TRADE";
            }
        }
    }

    /* ==================================================================== */
    /*  6) 信号 / 学习事件                                                   */
    /* ==================================================================== */

    public enum Signal {
        FOCUS_FIRE("集火目标"),
        RETREAT("撤退"),
        SUPPLY_NEEDED("需要补给"),
        DANGER_EXPLOSION("爆炸预警"),
        ENEMY_SPAWN("敌人出现"),
        ALLY_DOWN("队友倒下"),
        ENEMY_DEFEATED("敌人已击败"),
        LOW_HEALTH("血量危急"),
        AMMO_LOW("弹药不足"),
        SWITCH_TARGET("切换目标"),
        ATTACK_NOW("现在进攻");

        public final String msg;

        Signal(String msg) {
            this.msg = msg;
        }

        /** 只有关键信号才进聊天框，避免刷屏。 */
        public boolean broadcast() {
            switch (this) {
                case FOCUS_FIRE: case RETREAT: case DANGER_EXPLOSION:
                case ALLY_DOWN: case ENEMY_DEFEATED: case LOW_HEALTH:
                case ATTACK_NOW:
                    return true;
                default:
                    return false;
            }
        }
    }

    public enum LearningEvent {
        WEAPON_KILL, WEAPON_DEATH, WEAPON_HIT, ENEMY_PATTERN,
        STRATEGY_SUCCESS, STRATEGY_FAILURE, DEATH_CAUSE, WEAPON_EXPERIENCE,
        ALLY_SAVE, CRITICAL_HIT, ESCAPE_SUCCESS, CRITICAL_FAILURE
    }
}
