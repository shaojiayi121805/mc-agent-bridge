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
 * v4.0 — 全兵种·八性格·十二轴·四十战术·十机动·七队形·双模裁决。
 *
 * <p>融合 CombadModule v4 (6843行) 与 终极战斗核心 v12 (3339行) 的全部功能，
 * 并额外增加附魔判定、环境感知、友伤保护、大模型战略裁决接口。</p>
 *
 * <p>所有判定均为确定性查表，不依赖模型即兴。仅在军团作战(≥3人)时，
 * 通过 {@link #strategicPrompt} 生成态势文本供外部大模型裁决，裁决结果
 * 通过 {@link #applyStrategicCommand} 映射为各性格的具体执行分支。</p>
 */
final class CombatEngine {

    private CombatEngine() {}

    // ========================================================================
    //  0. 全局常量
    // ========================================================================

    public static final class Cfg {
        public static final long HTTP_TIMEOUT_MS = 8000L;
        /** 普通玩家近战够得着的距离；旧值 6.0 会打出超距攻击，看起来像挂。 */
        public static final double MELEE_RANGE = 3.0;
        public static final double INTERACT_RANGE = 4.5;
        public static final int NEAR_RADIUS_MAX = 16;
        public static final int FIGHT_SECONDS_MAX = 30;
        public static final int MAX_CONSECUTIVE_FAIL = 2;
        public static final int INVINCIBILITY_TICKS = 10;
        public static final int ATK_GAP_DEFAULT_TICKS = 11;
        public static final int EAT_DURATION_TICKS = 32;
        public static final int HEARTBEAT_TICKS = 80;
        public static final int LOCK_TICKS = 2400;
        public static final int STRATEGIC_INTERVAL_BEATS = 300;
        public static final int LEGION_MIN_ALLIES = 3;
        public static final long ZERO_DAMAGE_COOLDOWN_MS = 800L;
        public static final long WHITE_HOT_WINDOW_MS = 5000L;
        public static final double WHITE_HOT_RATE = 6.0;
        public static final int ATTRITION_START_SEC = 25;
        public static final int ATTRITION_COUNTDOWN_SEC = 20;
        public static final double SCORE_DECAY = 0.94;
        public static final int DEMOLISH_MAX_DEFAULT = 50000;
        public static final int DEMOLISH_VOXEL_LIMIT = 2_000_000;
        public static final double TPS_DEFAULT = 20.0;
        public static final int AERIAL_Y_MIN = 100;
        public static final double SKY_CLEARANCE_MIN = 0.45;
        public static final int AERIAL_FIREWORK_MIN = 8;
        public static final boolean NORMAL_FOOD_AS_TOP_TIER = true;
        /** 学习/战斗记忆日志的子目录（相对游戏工作目录，跨机器可移植）。
         *  需要别的位置时用启动参数 -Dmcagent.logDir=<绝对路径> 覆盖即可，代码里不再写死任何盘符。 */
        public static final String LOG_SUBDIR = "mc-agent/logs";
        private static String logDirCache;

        /** 建目录（失败不抛，交给后面的写入自己退化）。 */
        private static void ensureDir(File d) {
            try {
                if (d != null && !d.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    d.mkdirs();
                }
            } catch (Throwable ignored) {
            }
        }

        /** 解析日志目录：优先系统属性，其次游戏目录下的 LOG_SUBDIR；首次调用时建目录。
         *  两个分支都会 mkdirs —— 否则 -Dmcagent.logDir 指到一个还不存在的目录时，
         *  Files.write 会静默失败，看起来"日志功能消失"。 */
        public static synchronized String logDir() {
            String override = System.getProperty("mcagent.logDir");
            if (override != null && !override.trim().isEmpty()) {
                String o = override.trim();
                ensureDir(new File(o));
                return o.endsWith(File.separator) ? o : o + File.separator;
            }
            if (logDirCache == null) {
                File d = new File(LOG_SUBDIR);
                ensureDir(d);
                logDirCache = d.getPath() + File.separator;
            }
            return logDirCache;
        }
        private Cfg() {}
    }

    // ========================================================================
    //  1. 枚举（武器·兵种·战术·威胁·食物·域·机动·信号·学习）
    // ========================================================================

    /** 武器类型（24种，含近战/远程/爆炸/功能）。 */
    public enum WeaponType {
        WOOD_SWORD("木剑",4,0,0.6,0,false),
        STONE_SWORD("石剑",5,0,0.6,0,false),
        IRON_SWORD("铁剑",6,0,0.6,0,false),
        GOLD_SWORD("金剑",7,0,0.6,0,false),
        DIAMOND_SWORD("钻石剑",8,0,0.6,0,false),
        NETHERITE_SWORD("下界合金剑",9,0,0.6,0,false),
        WOOD_AXE("木斧",7,0,1.0,0,true),
        STONE_AXE("石斧",8,0,1.0,0,true),
        IRON_AXE("铁斧",9,0,1.0,0,true),
        GOLD_AXE("金斧",10,0,1.0,0,true),
        DIAMOND_AXE("钻石斧",11,0,1.0,0,true),
        NETHERITE_AXE("下界合金斧",12,0,1.0,0,true),
        BOW("弓",0,0,0.5,20,false),
        CROSSBOW("弩",0,0,0.5,15,false),
        TRIDENT("三叉戟",8,0,0.7,18,false),
        MACE("重锤",0,12,0.8,0,false),
        SPECTRAL_ARROW("光灵箭",0,0,0,20,false),
        SNOWBALL("雪球",0,0,0,5,false),
        EGG("鸡蛋",0,0,0,5,false),
        FISHING_ROD("鱼竿",0,0,0,8,false),
        END_CRYSTAL("末地水晶",0,0,0,3,false),
        RESPAWN_ANCHOR("重生锚",0,0,0,3,false),
        BED_BOMB("床炸",0,0,0,3,false),
        TNT_BLOCK("TNT",0,0,0,5,false);
        private final String name; private final int baseMelee, baseFall;
        private final double attackSpeed; private final int range; private final boolean shieldBreak;
        WeaponType(String n,int m,int f,double s,int r,boolean sb){name=n;baseMelee=m;baseFall=f;attackSpeed=s;range=r;shieldBreak=sb;}
        public String cnName(){return name;}
        public int baseMeleeDamage(){return baseMelee;}
        public int baseFallDamage(){return baseFall;}
        public double attackSpeed(){return attackSpeed;}
        public int range(){return range;}
        public boolean breaksShield(){return shieldBreak;}
        public boolean isRanged(){return range>0&&baseMelee==0;}
        public boolean isMelee(){return baseMelee>0;}
        public boolean isExplosive(){return this==END_CRYSTAL||this==RESPAWN_ANCHOR||this==BED_BOMB||this==TNT_BLOCK;}
        public boolean isUtility(){return this==FISHING_ROD||this==SNOWBALL||this==EGG;}
        public boolean isFallDamageWeapon(){return this==MACE;}
    }

    /** 物品大类。 */
    public enum ItemCategory { WEAPON, ARMOR, FOOD, POTION, AMMO, EXPLOSIVE, UTILITY, MATERIAL, JUNK }

    /** 兵种。 */
    public enum Role {
        INFANTRY("步兵","剑/斧/盾,前排抗线",3),
        ARCHER("射手","弓/弩/箭,远程压制",3),
        AIRBORNE("空军","鞘翅+烟花,高空打击",8),
        ENGINEER("工兵","方块/TNT/水桶,地形控制",6),
        LOGISTICS("后勤","箱子/潜影盒,物资保障",6),
        COMMANDER("指挥","信号/标记,战场调度",4);
        private final String name,desc; private final int tacticPool;
        Role(String n,String d,int t){name=n;desc=d;tacticPool=t;}
        public String cnName(){return name;}
        public String description(){return desc;}
        public int tacticPoolSize(){return tacticPool;}
    }

    /** 性格8种（双维度：风格+兵种）。 */
    public enum StyleId {
        RAGE("暴怒","贴脸硬砍，先冲再说",
                0.96,0.75,0.05,0.05,0.95,0.45,0.35,0.75,0.15,0.15,0.65,0.35),
        FORT("磐石","举盾死扛，耗到你没招",
                0.15,0.10,0.95,0.95,0.85,0.85,0.55,0.25,0.85,0.80,0.35,0.75),
        CALC("精算","抠交换比，亏了就跑",
                0.70,1.00,0.15,0.10,0.90,0.10,0.40,0.35,0.25,0.65,0.45,0.45),
        SHAD("鬼影","打一枪换一地",
                0.55,0.25,0.35,0.15,0.35,0.55,0.65,0.95,0.45,0.75,0.85,0.55),
        GAMB("豪赌","要么一刀秒你要么自己送",
                0.90,0.85,0.10,0.10,0.88,0.15,0.45,0.55,0.20,0.30,0.55,0.30),
        WALL("铁壁","就地砌掩体",
                0.35,0.30,0.55,0.70,0.55,0.70,0.70,0.60,0.80,0.85,0.75,0.70),
        WOLF("游狼","远近切换，见招拆招",
                0.45,0.35,0.45,0.55,0.55,0.60,0.95,0.85,0.70,0.95,0.90,0.65),
        BERS("疯狗","完全无视保命，从头冲到尾",
                0.98,0.95,0.02,0.02,0.99,0.10,0.20,0.65,0.05,0.05,0.55,0.10);
        private final String cn,desc;
        public final StyleParams params;
        StyleId(String cn,String desc,
                double ag,double th,double bb,double cb,double eg,double dp,
                double aw,double mb,double sp,double ab,double aa,double tc){
            this.cn=cn;this.desc=desc;
            this.params=new StyleParams(cn,desc,ag,th,bb,cb,eg,dp,aw,mb,sp,ab,aa,tc);
        }
        public String cnName(){return cn;}
        public String description(){return desc;}
        public static StyleId fromString(String s){
            if(s==null||s.isEmpty())return null;
            try{return valueOf(s.trim().toUpperCase(Locale.ROOT));}catch(IllegalArgumentException e){}
            for(StyleId si:values())if(si.cn.equals(s.trim()))return si;
            return null;
        }
        public static StyleId random(long tickCount){
            int r=(int)(tickCount%100);
            int[] w={16,14,12,10,12,10,14,12}; StyleId[] v=values();
            int total=0; for(int x:w)total+=x;
            int cum=0; for(int i=0;i<v.length;i++){cum+=(int)Math.round((double)w[i]/total*100);if(r<cum)return v[i];}
            return RAGE;
        }
    }

    /** 12轴性格参数。 */
    public static class StyleParams {
        public final String name,desc;
        public final double aggression,tradeHP,blockBias,coverBias;
        public final double eatGate,desperation,ammoWeight,mobility;
        public final double switchPatience,attritionBias,airAffinity,teamCoop;
        public StyleParams(String n,String d,double ag,double th,double bb,double cb,
                           double eg,double dp,double aw,double mb,double sp,
                           double ab,double aa,double tc){
            name=n;desc=d;
            aggression=clamp(ag);tradeHP=clamp(th);blockBias=clamp(bb);coverBias=clamp(cb);
            eatGate=clamp(eg);desperation=clamp(dp);ammoWeight=clamp(aw);mobility=clamp(mb);
            switchPatience=clamp(sp);attritionBias=clamp(ab);airAffinity=clamp(aa);teamCoop=clamp(tc);
        }
        private static double clamp(double v){if(Double.isNaN(v))return 0.5;return Math.max(0,Math.min(1,v));}
    }

    /** 战术类型（40+种，按兵种+混合）。 */
    public enum TacticType {
        HOLD_LINE("坚守战线",Role.INFANTRY,1),
        FLANK_ATTACK("侧翼包抄",Role.INFANTRY,2),
        PROTECT_ALLY("保护队友",Role.INFANTRY,3),
        KEEP_DISTANCE("保持距离",Role.ARCHER,1),
        SUPPRESSIVE_FIRE("火力压制",Role.ARCHER,2),
        PRECISION_SHOT("精准射击",Role.ARCHER,3),
        AIRSTRIKE("空袭",Role.AIRBORNE,1),
        DIVE_BOMB("俯冲轰炸",Role.AIRBORNE,2),
        AIR_COVER("空中掩护",Role.AIRBORNE,3),
        AIRDROP_SUPPLY("空投补给",Role.AIRBORNE,4),
        RECONNAISSANCE("侦察巡航",Role.AIRBORNE,5),
        LURE_AIR("诱敌升空",Role.AIRBORNE,6),
        NIGHT_RAID("夜间突袭",Role.AIRBORNE,7),
        EMERGENCY_EVAC("紧急撤离",Role.AIRBORNE,8),
        FORTIFY("筑垒防守",Role.ENGINEER,1),
        PITFALL("挖坑困敌",Role.ENGINEER,2),
        BRIDGE_BUILD("架桥过河",Role.ENGINEER,3),
        FIRE_FIGHT("灭火救援",Role.ENGINEER,4),
        BLAST_RETREAT("断后拆路",Role.ENGINEER,5),
        TNT_AMBUSH("TNT伏击",Role.ENGINEER,6),
        FIELD_HOSPITAL("战地医院",Role.LOGISTICS,1),
        SUPPLY_LINE("弹药输送线",Role.LOGISTICS,2),
        REPAIR_STATION("装备维修站",Role.LOGISTICS,3),
        LOOT_RECOVERY("物资回收队",Role.LOGISTICS,4),
        EMERGENCY_KIT("应急补给包",Role.LOGISTICS,5),
        RETREAT_ROUTE("撤退路线保障",Role.LOGISTICS,6),
        FOCUS_FIRE("集火标记",Role.COMMANDER,1),
        RETREAT_ORDER("撤退信号",Role.COMMANDER,2),
        SUPPLY_REQUEST("补给请求",Role.COMMANDER,3),
        ATTACK_SIGNAL("总攻信号",Role.COMMANDER,4),
        INFANTRY_ARTILLERY("步炮协同",null,1),
        AIR_GROUND("空地一体",null,2),
        ENG_FORT_INF_DEF("工兵筑垒+步兵防守",null,3),
        LOGISTICS_ESCORT("后勤护航",null,4),
        PINCER_ATTACK("钳形攻势",null,5),
        DEEP_STRIKE("纵深突击",null,6),
        GUERRILLA_HARASS("游击骚扰",null,7),
        SIEGE("围点打援",null,8),
        SCORCHED_EARTH("焦土撤退",null,9),
        FINAL_ASSAULT("总攻",null,10),
        DEFENSE_COUNTER("防守反击",null,11),
        SPECIAL_INFILTRATION("特种渗透",null,12);
        private final String name; private final Role role; private final int priority;
        TacticType(String n,Role r,int p){name=n;role=r;priority=p;}
        public String cnName(){return name;}
        public Role role(){return role;}
        public int priority(){return priority;}
    }

    /** 战场信号11种。 */
    public enum SignalType {
        FOCUS_FIRE("集火目标"),RETREAT("撤退"),SUPPLY_NEEDED("需要补给"),
        DANGER_EXPLOSION("爆炸预警"),ENEMY_SPAWN("敌人出现"),ALLY_DOWN("队友倒下"),
        ENEMY_DEFEATED("敌人已击败"),LOW_HEALTH("血量危急"),AMMO_LOW("弹药不足"),
        ATTACK_NOW("总攻"),AIR_RALLY("空中集结");
        private final String msg;
        SignalType(String m){msg=m;}
        public String chatMsg(){return "<<legion "+msg;}
    }

    /** 学习事件8种。 */
    public enum LearningEvent {
        WEAPON_KILL,WEAPON_DEATH,WEAPON_HIT,ENEMY_PATTERN,
        STRATEGY_SUCCESS,STRATEGY_FAILURE,DEATH_CAUSE,CRITICAL_HIT
    }

    /** 威胁等级。 */
    public enum ThreatLevel { NONE(0),LOW(1),MEDIUM(2),HIGH(3),CRITICAL(4),MAX(5);
        final int lv; ThreatLevel(int l){lv=l;}
        public int level(){return lv;}
    }

    /** 战斗阶段。 */
    public enum CombatPhase {
        IDLE,APPROACH,ENGAGE,TRADE,DISENGAGE,HEAL,FLEE,ATTRITION,WHITE_HOT,LURING,AIRBORNE,REGROUP
    }

    /** 动作类型。 */
    public enum ActionType {
        ATTACK,APPROACH,RETREAT,CLIMB,LOOK,BLOCK,EAT,RELOAD,WAIT,
        SWITCH_MODE,MANEUVER,STRIDE,LURE,FLANK,REGROUP,BUILD,DEMOLISH,
        RANGED_SHOOT,RANGED_SUPPRESS,EXPLOSIVE_ATTACK,UTILITY_THROW,PEARL_BLINK
    }

    /** 战场域6型。 */
    public enum BattlefieldDomain {
        PLAINS,FOREST,CAVE,MOUNTAIN,WATER,AERIAL;
        public static BattlefieldDomain detect(double y,double pctAir,double pctWater,
                                                double pctLeaves,boolean hasCeiling){
            if(y>Cfg.AERIAL_Y_MIN && pctAir>=0.8) return AERIAL;
            if(pctWater>=0.2) return WATER;
            if(hasCeiling && y<50) return CAVE;
            if(pctLeaves>=0.3) return FOREST;
            return PLAINS;
        }
    }

    /** 战略指令16种。 */
    public enum StrategicCommand {
        FOCUS_FIRE,FLANK_LEFT,FLANK_RIGHT,PINCER,RETREAT,FORMATION,
        LURE_AIR,AIRSTRIKE,DEFENSIVE_LINE,ALL_OUT_ASSAULT,
        HOLD_POSITION,RESUPPLY,DEEP_STRIKE,
        GUERRILLA_HARASS,DIVIDE_AND_CONQUER,SCORCHED_EARTH;
        public static StrategicCommand fromString(String s){
            if(s==null)return null;
            try{return valueOf(s.trim().toUpperCase(Locale.ROOT));}catch(IllegalArgumentException e){return null;}
        }
    }

    /** 队形7种。 */
    public enum Formation {
        LINE("横队","一字排开间距3",3,0),
        COLUMN("纵队","一字直列前后2",0,2),
        WEDGE("楔形","尖兵在前两翼45°",4,4),
        CIRCLE("圆阵","半径6环形",6,6),
        DIAMOND("菱形","指挥居中四角兵种",4,4),
        ECHELON_LEFT("左梯队","左前右后错位4",6,3),
        ECHELON_RIGHT("右梯队","右前左后",3,6);
        private final String name,desc; private final int offsetX,offsetZ;
        Formation(String n,String d,int ox,int oz){name=n;desc=d;offsetX=ox;offsetZ=oz;}
        public String cnName(){return name;}
        public int offsetX(){return offsetX;}
        public int offsetZ(){return offsetZ;}
    }

    /** 快速机动10种。 */
    public enum RapidMove {
        ELYTRA_DASH(2600L),FIREWORK_BOOST(1800L),PEARL_BLINK(1200L),SCAFFOLD_LEAP(1400L),
        DROP_ATTACK(2000L),WALL_SCALE(1500L),HIT_AND_RUN(1000L),REVERSE_KITE(1200L),
        GAP_CLOSE_BURST(1600L),ASCEND_POP(1300L);
        private final long cooldownMs;
        RapidMove(long c){cooldownMs=c;}
        public long cooldownMs(){return cooldownMs;}
    }

    /** 基础机动10种。 */
    public enum Maneuver {
        DASH_CLOSE(1500L),STRAFE_LEFT(900L),STRAFE_RIGHT(900L),BACKSTEP(1100L),
        JUMP_SMASH(2000L),ORBIT(1600L),TAKE_HIGH(1800L),ELYTRA_BOOST(3000L),
        BREAK_LINE(2200L),STAND(300L);
        private final long minIntervalMs;
        Maneuver(long m){minIntervalMs=m;}
        public long minIntervalMs(){return minIntervalMs;}
    }

    /** 走位模式14种。 */
    public enum StridePattern {
        STRAIGHT,CIRCLE,SERPENTINE,CROSS_STEP,WALL_HUG,JUMP_HOP,SPIRAL_UP,
        DIVE_STRIKE,LURE_UPWARD,REVERSE_KITE,SCAFFOLD_BOUNCE,CLIFF_DROP,
        V_ZIGZAG,AIR_RALLY
    }

    /** 食物稀有度。 */
    public enum FoodRarity {
        TOP(0,10.0),HIGH(1,6.0),NORMAL(2,3.0),LOW(3,1.5),JUNK(4,0.2);
        private final int rank; private final double weight;
        FoodRarity(int r,double w){rank=r;weight=w;}
        public int rank(){return rank;}
        public double weight(){return weight;}
        public static FoodRarity ofItem(String itemId){
            if(itemId==null)return NORMAL;
            String id=itemId.trim().toLowerCase(Locale.ROOT).replace("minecraft:","");
            switch(id){
                case "enchanted_golden_apple":case "golden_apple":return TOP;
                case "golden_carrot":return HIGH;
                case "cooked_beef":case "cooked_porkchop":case "cooked_mutton":
                case "cooked_salmon":case "cooked_cod":case "cooked_chicken":
                case "bread":case "pumpkin_pie":case "mushroom_stew":case "cake":
                    return Cfg.NORMAL_FOOD_AS_TOP_TIER?TOP:NORMAL;
                case "apple":case "carrot":case "baked_potato":case "beetroot":
                case "sweet_berries":case "glow_berries":case "dried_kelp":case "cookie":return LOW;
                case "rotten_flesh":case "spider_eye":case "poisonous_potato":case "pufferfish":return JUNK;
                default:return NORMAL;
            }
        }
    }

    /** 弹药种类。 */
    public enum AmmoType {
        ARROW("arrow",64),FIREWORK("firework_rocket",128),FIRE_CHARGE("fire_charge",32),
        SNOWBALL_AMMO("snowball",16),EGG_AMMO("egg",16),ENDER_PEARL("ender_pearl",16),
        TNT_AMMO("tnt",64),TRIDENT_AMMO("trident",1);
        private final String itemId; private final int desired;
        AmmoType(String i,int d){itemId=i;desired=d;}
        public String itemId(){return itemId;}
        public int desired(){return desired;}
    }

    // ========================================================================
    //  2. 数据结构（武器属性·食物判决·弹药判决·战斗判决·敌人画像·战场态势·军团对象）
    // ========================================================================

    /** 武器属性（含附魔修正）。 */
    public static class WeaponStats {
        public final WeaponType type;
        public int enchantSharpness,enchantPower,enchantFire,enchantKnockback,enchantPierce;
        public int enchantUnbreaking,enchantMending,enchantLoyalty,enchantRiptide;
        public boolean hasFlame,hasPunch,hasInfinity,hasMultishot,hasQuickCharge,hasChanneling;
        public double durabilityRatio;
        public WeaponStats(WeaponType t){this.type=t;this.durabilityRatio=0.0;}
        public int totalMeleeDamage(){return type.baseMeleeDamage()+enchantSharpness;}
        public double totalBowDamage(){return (1.0+0.25*enchantPower);}
        public int maxDamage(int baseMax){return (int)(baseMax*(1.0+0.1*enchantUnbreaking));}
        public boolean fragile(){return durabilityRatio>0.85;}
        public String verdict(){return type.cnName()+(fragile()?"[脆]":"")+(enchantSharpness>0?"+S"+enchantSharpness:"");}
    }

    /** 战场态势快照。 */
    public static class BattleSnapshot {
        public String selfName,targetName;
        public double selfHp,selfMaxHp,targetHp,targetMaxHp;
        public double distance,dy,selfY,targetY;
        public boolean losClear,targetAirborne,targetShield,targetHealing;
        public int apple,totem,notch,arrow,firework,block,pearl,bowCount;
        public boolean flightOk,archeryOk,blockOk;
        public double tps; public long tickCount;
        public boolean night,rain,cave,water,hazard,aerial;
        public int alliesCount,enemiesCount;
        public String targetWeapon;
        public BattlefieldDomain domain;
        public String[] ownedWeapons;
    }

    /** 战斗判决。 */
    public static class CombatVerdict {
        public ActionType action=ActionType.WAIT;
        public String reason="";
        public WeaponStats weapon;
        public int strikeSeconds=0;
        public boolean shouldStrike=false;
        public boolean shouldEat=false;
        public FoodRarity eatWhat=null;
        public RapidMove rapidMove=null;
        public Maneuver maneuver=null;
        public StridePattern stride=null;
        public boolean isBerserk=false;
        public double aggressionBoost=0;
        public StrategicCommand strategicCmd=null;
    }

    /** 进食判决。 */
    public static class FoodVerdict {
        public boolean allowEat=false;
        public String reason="";
        public FoodRarity what=null;
        public boolean fightToDeath=false;
        public double supplyScore=0;
    }

    /** 弹药判决。 */
    public static class AmmoVerdict {
        public boolean lowAmmo=false;
        public AmmoType which=null;
        public String action="none";
    }

    /** 敌人画像。 */
    public static class EnemyProfile {
        public String name;
        public String commonWeapon="sword";
        public String style="melee";
        public double retreatHp=5;
        public String counter="none";
    }

    /** 军团成员对象。 */
    public static class LegionMember {
        public String name;
        public StyleId style; public Role role;
        public double hp, maxHp, x, y, z;
        public boolean alive;
        public int apple, totem, arrow, firework, block;
    }

    /** 军团对象。 */
    public static class Legion {
        public List<LegionMember> members=new ArrayList<>();
        public Formation formation=Formation.LINE;
        public String focusTarget=null;
        public StrategicCommand lastCommand=null;
        public long lastCommandTick=0;
    }

    // ========================================================================
    //  3. 核心判定器（WeaponJudge·FoodJudge·AmmoJudge·CombatJudge）
    // ========================================================================

    /** 武器选择引擎。 */
    public static final class WeaponJudge {
        public static WeaponStats choose(List<String> owned, BattleSnapshot ctx, StyleParams p, boolean whiteHot){
            WeaponStats best=null; double bestScore=-1;
            for(String w:owned){
                WeaponType wt=parseType(w);
                if(wt==null)continue;
                WeaponStats ws=new WeaponStats(wt);
                double score=0;
                if(ws.type.isMelee()) score=p.aggression*ws.type.baseMeleeDamage()*ws.type.attackSpeed();
                else if(ws.type.isRanged()) score=p.ammoWeight*(ws.type.range()/20.0)*5;
                else if(ws.type.isExplosive()) score=p.tradeHP*8;
                else if(ws.type.isUtility()) score=p.mobility*3;
                if(whiteHot&&ws.type.isMelee())score*=1.3;
                if(score>bestScore){bestScore=score;best=ws;}
            }
            if(best==null){best=new WeaponStats(WeaponType.GOLD_SWORD);}
            return best;
        }
        private static WeaponType parseType(String s){
            if(s==null)return null;
            String id=s.toLowerCase(Locale.ROOT).replace("minecraft:","");
            for(WeaponType w:WeaponType.values()){
                if(w.name().toLowerCase(Locale.ROOT).contains(id)||id.contains(w.name().toLowerCase(Locale.ROOT)))
                    return w;
            }
            return null;
        }
    }

    /** 进食三层判定引擎。 */
    public static final class FoodJudge {
        public static FoodVerdict decide(BattleSnapshot ctx, StyleParams p){
            FoodVerdict v=new FoodVerdict();
            /* selfMaxHp 可能是 0（/combat 是纯参数接口，外面传什么都能进来）—— 除零会产出 Infinity，
             * 于是 hpR<0.22 这类判断全部失真。这里按"满血"兜底。 */
            double hpR=ctx.selfMaxHp<=0?1.0:ctx.selfHp/ctx.selfMaxHp;
            double eatThreshold=p.eatGate<0.4?0.55:(p.eatGate<0.6?0.6:(p.eatGate<0.8?0.7:0.8));
            double totalW=ctx.apple*10.0+(ctx.notch>0?10:0);
            v.supplyScore=totalW;
            if(hpR<0.22&&p.desperation<0.2){v.fightToDeath=true;v.allowEat=false;v.reason="择命:拼";return v;}
            if(hpR<0.18){v.allowEat=ctx.notch>0||ctx.apple>0;v.what=ctx.notch>0?FoodRarity.TOP:(ctx.apple>0?FoodRarity.TOP:null);
                v.reason=ctx.notch>0?"择命:入口不死果":"择命:入口金苹果";return v;}
            if(hpR<eatThreshold){
                if(ctx.distance>=10){v.allowEat=true;v.what=ctx.apple>0?FoodRarity.TOP:FoodRarity.NORMAL;
                    v.reason="安全拍进食";return v;}
                if(p.aggression>0.7||p.tradeHP>0.7){v.fightToDeath=true;v.reason="择命:拼";return v;}
                v.allowEat=false;v.reason="不安全,先拉距";return v;
            }
            v.allowEat=totalW>20;v.what=FoodRarity.NORMAL;v.reason="长线维护";
            return v;
        }
    }

    /** 弹药判定引擎。 */
    public static final class AmmoJudge {
        public static AmmoVerdict decide(BattleSnapshot ctx, StyleParams p){
            AmmoVerdict v=new AmmoVerdict();
            if(p.ammoWeight<0.3)return v;
            if(ctx.arrow<=4&&ctx.archeryOk){v.lowAmmo=true;v.which=AmmoType.ARROW;v.action="switch_melee";}
            if(ctx.firework<=3&&ctx.flightOk){v.lowAmmo=true;v.which=AmmoType.FIREWORK;v.action="land";}
            if(ctx.block<=8&&ctx.blockOk){v.lowAmmo=true;v.action="switch_no_block";}
            return v;
        }
    }

    // ========================================================================
    //  4. 核心战斗决策引擎（融合v4 CombatJudge + MomentActions + LureDirector）
    // ========================================================================

    /** 主战斗判定入口。 */
    public static CombatVerdict evaluate(BattleSnapshot ctx, StyleParams p){
        CombatVerdict d=new CombatVerdict();
        if(ctx.targetName==null||ctx.targetName.isEmpty()){d.reason="无目标";return d;}
        if(ctx.targetHp<=0){d.action=ActionType.WAIT;d.reason="目标已死";return d;}
        if(ctx.selfHp<=0){d.action=ActionType.WAIT;d.reason="我已死亡";return d;}
        if(ctx.tps<5.0){d.action=ActionType.WAIT;d.reason="TPS过低";return d;}

        double hpR=ctx.selfMaxHp<=0?1.0:ctx.selfHp/ctx.selfMaxHp;
        double tHpR=ctx.targetMaxHp<=0?1.0:ctx.targetHp/ctx.targetMaxHp;

        // OC-1 濒死暴起
        double despThresh=p.desperation<0.15?0.12:(p.desperation<0.4?0.18:(p.desperation<0.7?0.22:0.28));
        if(hpR<despThresh){
            if(ctx.notch>0){d.action=ActionType.EAT;d.reason="OC-1:入口不死果";d.isBerserk=true;return d;}
            if(ctx.totem>0){d.action=ActionType.ATTACK;d.shouldStrike=true;d.strikeSeconds=5;d.isBerserk=true;d.reason="OC-1:暴起";return d;}
            if(ctx.distance<=Cfg.MELEE_RANGE&&ctx.losClear){d.action=ActionType.ATTACK;d.shouldStrike=true;d.isBerserk=true;d.reason="OC-1:绝命拼";return d;}
            d.action=ActionType.RETREAT;d.reason="OC-1:无保命装撤离";return d;
        }

        // 进食判定
        FoodVerdict fv=FoodJudge.decide(ctx,p);
        if(fv.allowEat&&ctx.distance>=10){
            d.action=ActionType.EAT;d.reason="进食:"+fv.reason;d.shouldEat=true;return d;
        }
        if(fv.fightToDeath){
            d.action=ActionType.ATTACK;d.shouldStrike=true;d.strikeSeconds=3;d.isBerserk=true;
            d.reason="择命拼";return d;
        }

        // 弹药判定
        AmmoVerdict av=AmmoJudge.decide(ctx,p);
        if(av.lowAmmo&&av.action.equals("switch_melee")){
            if(ctx.distance<=Cfg.MELEE_RANGE){d.action=ActionType.ATTACK;d.shouldStrike=true;d.reason="弹尽切换近战";return d;}
            d.action=ActionType.APPROACH;d.reason="弹尽逼近";return d;
        }

        // 距离判定
        if(ctx.distance>30){
            if(p.airAffinity>0.6&&ctx.flightOk&&ctx.firework>=2){d.action=ActionType.APPROACH;d.rapidMove=RapidMove.ELYTRA_DASH;d.reason="远距鞘翅追击";return d;}
            if(p.mobility>0.5&&ctx.pearl>0){d.action=ActionType.PEARL_BLINK;d.reason="珍珠位移";return d;}
            d.action=ActionType.APPROACH;d.reason="远距步行";return d;
        }
        if(ctx.distance>12){
            if(p.ammoWeight>0.5&&ctx.archeryOk&&ctx.arrow>=2){d.action=ActionType.RANGED_SHOOT;d.reason="中距弓射";return d;}
            if(p.mobility>0.6&&ctx.pearl>0){d.action=ActionType.PEARL_BLINK;d.reason="珍珠逼近";return d;}
            d.action=ActionType.APPROACH;d.reason="中距逼近";return d;
        }
        if(ctx.distance>Cfg.MELEE_RANGE){
            if(p.ammoWeight>0.7&&ctx.archeryOk&&ctx.arrow>=1){d.action=ActionType.RANGED_SUPPRESS;d.reason="压制射击";return d;}
            if(p.aggression>0.5){d.action=ActionType.APPROACH;d.reason="逼近";return d;}
            if(p.coverBias>0.5&&ctx.block>=2){d.action=ActionType.BUILD;d.reason="筑墙";return d;}
            d.action=ActionType.APPROACH;d.reason="逼近";return d;
        }

        // ≤6格近战
        if(!ctx.losClear){
            if(p.mobility>0.6&&ctx.pearl>0){d.action=ActionType.PEARL_BLINK;d.reason="穿墙珍珠";return d;}
            if(p.coverBias>0.5&&ctx.block>=1){d.action=ActionType.DEMOLISH;d.reason="拆遮挡";return d;}
            d.action=ActionType.APPROACH;d.reason="绕行";return d;
        }

        // LOS通
        if(ctx.targetAirborne){
            if(p.airAffinity>0.5&&ctx.flightOk&&ctx.firework>=1){d.action=ActionType.APPROACH;d.rapidMove=RapidMove.ELYTRA_DASH;d.reason="空中追击";return d;}
            if(p.ammoWeight>0.3&&ctx.archeryOk){d.action=ActionType.RANGED_SHOOT;d.reason="对空射";return d;}
            d.action=ActionType.LOOK;d.reason="等落地";return d;
        }
        if(ctx.targetShield&&p.blockBias>0.5){d.action=ActionType.BLOCK;d.reason="互盾";return d;}
        /* 主动举盾（2026-11-18）：高盾倾向风格（FORT/WALL）不必等对面先举盾。
         * 自己掉血到 70% 以下且对面未进斩杀线时转为盾姿耗血；满血照常出手，避免零伤死锁。 */
        if(p.blockBias>0.5&&hpR<0.7&&tHpR>=0.25){d.action=ActionType.BLOCK;d.reason="磐石蓄势";return d;}
        if(tHpR<0.25&&p.aggression>0.5){
            if(ctx.apple>=4&&hpR>0.6){d.action=ActionType.EAT;d.reason="斩杀前吃苹果";return d;}
            d.action=ActionType.ATTACK;d.shouldStrike=true;d.strikeSeconds=3;d.reason="斩杀";return d;
        }

        d.action=ActionType.ATTACK;d.shouldStrike=true;d.strikeSeconds=(int)Math.round(2+p.aggression*8);
        d.reason="近战出手";
        return d;
    }

    // ========================================================================
    //  5. 机动选择器（MobilityController + RapidManeuverEngine + StridePlanner）
    // ========================================================================

    /** 基础机动选择。 */
    public static Maneuver chooseManeuver(StyleParams p, BattleSnapshot ctx, boolean whiteHot, boolean attrition){
        double mob=p.mobility;
        if(mob<0.15)return Maneuver.STAND;
        double dist=ctx.distance; double hpR=ctx.selfHp/ctx.selfMaxHp;
        if(ctx.targetAirborne&&dist>8)return mob>0.6?Maneuver.ELYTRA_BOOST:Maneuver.TAKE_HIGH;
        if(hpR<0.35&&p.tradeHP<0.6)return Maneuver.BREAK_LINE;
        if(dist<2.5){if(whiteHot&&mob>0.6)return Maneuver.JUMP_SMASH;return ThreadLocalRandom.current().nextBoolean()?Maneuver.STRAFE_LEFT:Maneuver.STRAFE_RIGHT;}
        if(dist<Cfg.MELEE_RANGE){if(attrition&&mob>0.7)return Maneuver.ORBIT;return p.aggression>0.6?Maneuver.DASH_CLOSE:Maneuver.BACKSTEP;}
        return p.aggression>0.5?Maneuver.DASH_CLOSE:Maneuver.TAKE_HIGH;
    }

    /** 快速机动选择。 */
    public static RapidMove chooseRapidMove(StyleParams p, BattleSnapshot ctx, boolean whiteHot){
        if(p.mobility<0.2)return null;
        if(ctx.flightOk&&(ctx.aerial||ctx.distance>20))return RapidMove.ELYTRA_DASH;
        double hpR=ctx.selfHp/ctx.selfMaxHp;
        if(hpR<0.35&&p.tradeHP<0.5)return RapidMove.REVERSE_KITE;
        if(ctx.distance>Cfg.MELEE_RANGE&&p.aggression>0.55)return whiteHot?RapidMove.GAP_CLOSE_BURST:RapidMove.SCAFFOLD_LEAP;
        if(ctx.distance<2.0&&p.tradeHP<0.5)return RapidMove.HIT_AND_RUN;
        return RapidMove.PEARL_BLINK;
    }

    // ========================================================================
    //  6. 军团协同（LegionCommander: 队形·集火·包抄·掩护撤退·空中走廊）
    // ========================================================================

    /** 威胁分计算。 */
    public static double threatScore(LegionMember target, double distance){
        return (Math.min(distance,16)/16.0)*0.4+((20-target.hp)/20.0)*0.3+0.3;
    }

    /** 选最高威胁目标。 */
    public static LegionMember selectFocus(Legion legion, List<LegionMember> enemies){
        if(enemies==null||enemies.isEmpty())return null;
        LegionMember best=null; double bestScore=-1;
        for(LegionMember e:enemies){
            if(!e.alive)continue;
            double d=999; for(LegionMember m:legion.members){double dx=m.x-e.x;double dz=m.z-e.z;d=Math.min(d,Math.sqrt(dx*dx+dz*dz));}
            double sc=threatScore(e,d);
            if(sc>bestScore){bestScore=sc;best=e;}
        }
        return best;
    }

    /** 队形位置计算。 */
    public static double[] formationOffset(Formation f, int index, int total){
        switch(f){
            case LINE: return new double[]{index*3-total*1.5,0};
            case COLUMN: return new double[]{0,index*2};
            case WEDGE: return new double[]{(index%2==0?1:-1)*index*2,(total-index)*2};
            case CIRCLE:{double angle=2*Math.PI*index/total;return new double[]{Math.cos(angle)*6,Math.sin(angle)*6};}
            case DIAMOND:{return new double[]{(index%2==0?1:-1)*4,(index<total/2?1:-1)*4};}
            default: return new double[]{index*3-total*1.5,0};
        }
    }

    /** 战略指令→性格响应映射。 */
    public static ActionType strategicResponse(StrategicCommand cmd, StyleParams p, BattleSnapshot ctx){
        if(cmd==null)return ActionType.ATTACK;
        switch(cmd){
            case FOCUS_FIRE: return p.aggression>0.7?ActionType.ATTACK:(p.blockBias>0.5?ActionType.BLOCK:ActionType.APPROACH);
            case RETREAT: return p.aggression>0.7?ActionType.RETREAT:(p.mobility>0.6?ActionType.CLIMB:ActionType.RETREAT);
            case ALL_OUT_ASSAULT: return ActionType.ATTACK;
            case HOLD_POSITION: return p.blockBias>0.5?ActionType.BLOCK:ActionType.WAIT;
            case FLANK_LEFT:case FLANK_RIGHT:case PINCER: return p.mobility>0.5?ActionType.FLANK:ActionType.APPROACH;
            case AIRSTRIKE: return p.airAffinity>0.5?ActionType.ATTACK:ActionType.RANGED_SHOOT;
            case LURE_AIR: return p.airAffinity>0.5?ActionType.LURE:ActionType.WAIT;
            case FORMATION: return ActionType.REGROUP;
            case RESUPPLY: return ActionType.RELOAD;
            default: return ActionType.ATTACK;
        }
    }

    /** 生成军团作战的大模型态势文本。 */
    public static String strategicPrompt(Legion legion, List<LegionMember> enemies, BattlefieldDomain domain, long tick){
        StringBuilder sb=new StringBuilder();
        sb.append("===BATTLEFIELD STATUS @tick=").append(tick).append("===\n");
        sb.append("ALLIES(").append(legion.members.size()).append("):\n");
        for(LegionMember m:legion.members){
            sb.append("  ").append(m.name).append(": hp=").append(String.format(Locale.ROOT,"%.1f",m.hp))
              .append("/").append(String.format(Locale.ROOT,"%.1f",m.maxHp))
              .append(" y=").append(String.format(Locale.ROOT,"%.0f",m.y))
              .append(" style=").append(m.style.cnName()).append(" role=").append(m.role.cnName())
              .append(" inv=[apple:").append(m.apple).append(",totem:").append(m.totem)
              .append(",arrow:").append(m.arrow).append(",fw:").append(m.firework)
              .append(",block:").append(m.block).append("]\n");
        }
        if(enemies!=null&&!enemies.isEmpty()){sb.append("ENEMIES(").append(enemies.size()).append("):\n");
            for(LegionMember e:enemies){sb.append("  ").append(e.name).append(": hp=").append(String.format(Locale.ROOT,"%.1f",e.hp)).append("\n");}}
        sb.append("ENV: domain=").append(domain).append("\n");
        sb.append("CURRENT_FORMATION: ").append(legion.formation.cnName()).append("\n");
        sb.append("FOCUS_TARGET: ").append(legion.focusTarget==null?"none":legion.focusTarget).append("\n");
        sb.append("AVAILABLE_COMMANDS: FOCUS_FIRE,FLANK_LEFT,FLANK_RIGHT,PINCER,RETREAT,"+
                "FORMATION,ALL_OUT_ASSAULT,HOLD_POSITION,RESUPPLY,DEEP_STRIKE,GUERRILLA_HARASS,"+
                "DIVIDE_AND_CONQUER,SCORCHED_EARTH,AIRSTRIKE,LURE_AIR\n");
        sb.append("RETURN ONLY ONE COMMAND FROM THE LIST ABOVE.");
        return sb.toString();
    }

    /** 解析大模型返回的战略指令文本。 */
    public static StrategicCommand parseStrategicResponse(String response){
        if(response==null||response.isEmpty())return null;
        String r=response.trim().toUpperCase(Locale.ROOT);
        for(StrategicCommand sc:StrategicCommand.values()){if(r.contains(sc.name()))return sc;}
        return null;
    }

    // ========================================================================
    //  7. 学习与战斗记忆（LearningEngine·BattleMemory）
    // ========================================================================

    /** 记录学习事件（追加到日志文件）。 */
    public static void logLearning(LearningEvent event, String detail){
        try{
            String fn=Cfg.logDir()+LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))+"_学习.log";
            String line=LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))+","+event.name()+","+detail+"\n";
            Files.write(Paths.get(fn),line.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.APPEND);
        }catch(IOException ignored){}
    }

    /** 战斗记忆一行（CSV）。 */
    public static String battleMemoryLine(String style, String target, long ticks, double totalDamage,
                                          double damageTaken, String weapon, int hits, String result){
        return LocalDate.now()+","+style+","+target+","+ticks+","+
               String.format(Locale.ROOT,"%.1f",totalDamage)+","+
               String.format(Locale.ROOT,"%.1f",damageTaken)+","+weapon+","+hits+","+result;
    }

    /** 追加战斗记忆到日志。 */
    public static void appendBattleMemory(String line){
        try{
            String fn=Cfg.logDir()+LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))+"_战斗记忆.log";
            Files.write(Paths.get(fn),(line+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.APPEND);
        }catch(IOException ignored){}
    }

    // ========================================================================
    //  8. 辅助方法（性格查询·权重表·工具）
    // ========================================================================

    /** 列出全部8性格的JSON。 */
    public static String allStylesJson(){
        StringBuilder sb=new StringBuilder("[");
        boolean first=true;
        for(StyleId s:StyleId.values()){
            if(!first)sb.append(',');
            sb.append("{\"id\":\"").append(s.name()).append("\",\"name\":\"").append(s.cnName())
              .append("\",\"desc\":\"").append(s.description()).append("\",\"params\":{")
              .append("\"aggression\":").append(fmt(s.params.aggression))
              .append(",\"tradeHP\":").append(fmt(s.params.tradeHP))
              .append(",\"blockBias\":").append(fmt(s.params.blockBias))
              .append(",\"coverBias\":").append(fmt(s.params.coverBias))
              .append(",\"eatGate\":").append(fmt(s.params.eatGate))
              .append(",\"desperation\":").append(fmt(s.params.desperation))
              .append(",\"ammoWeight\":").append(fmt(s.params.ammoWeight))
              .append(",\"mobility\":").append(fmt(s.params.mobility))
              .append(",\"switchPatience\":").append(fmt(s.params.switchPatience))
              .append(",\"attritionBias\":").append(fmt(s.params.attritionBias))
              .append(",\"airAffinity\":").append(fmt(s.params.airAffinity))
              .append(",\"teamCoop\":").append(fmt(s.params.teamCoop)).append("}}");
            first=false;
        }
        sb.append(']');
        return sb.toString();
    }

    /** 格式化为保留2位小数的JSON数字。 */
    public static String fmt(double v){return String.format(Locale.ROOT,"%.2f",v);}

    /** 从查询参数解码布尔值。 */
    public static boolean parseBool(String val,String def){return "1".equals(val!=null?val:def);}

    // ========================================================================
    //  /decide 接口用的简化门面（AgentApi 期望的名字）
    // ========================================================================

    /** 简化决策名：与 ActionType 一一对应，供接口直接输出。 */
    public enum Decision {
        ATTACK,APPROACH,RETREAT,CLIMB,LOOK,BLOCK,EAT,RELOAD,WAIT,
        SWITCH_MODE,MANEUVER,STRIDE,LURE,FLANK,REGROUP,BUILD,DEMOLISH,
        RANGED_SHOOT,RANGED_SUPPRESS,EXPLOSIVE_ATTACK,UTILITY_THROW,PEARL_BLINK
    }

    /** 按风格名取参数；名字无效返回 null（调用方再抽签）。 */
    public static StyleParams styleFromParam(String style){
        StyleId id=StyleId.fromString(style);
        return id==null?null:id.params;
    }

    /** 按 tick 物理抽签取一套风格参数。 */
    public static StyleParams randomStyle(long tickCount){
        return StyleId.random(tickCount).params;
    }

    /** 一次完整判决，简化成 Decision。 */
    public static Decision decide(BattleSnapshot ctx,StyleParams p){
        CombatVerdict v=evaluate(ctx,p);
        if(v==null||v.action==null)return Decision.WAIT;
        try{return Decision.valueOf(v.action.name());}
        catch(IllegalArgumentException e){return Decision.WAIT;}
    }
}
