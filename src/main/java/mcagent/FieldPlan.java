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
 * 战场工事/后勤动作的"能不能做、做什么、做几格"决策层。
 *
 * <p>为什么单独一个类：{@link CombatTypes.Tactic#micro()} 把 56 个战术名压成 7 个微战术，
 * 于是"架桥过河""灭火救援""战地医院""弹药输送线""维修站""空投补给""夜哨轮换"这些
 * 名字虽然有评分、能选中，但执行层拿到的只是 FORTIFY/TRADE，等于有名字没动作。
 * 本类给每个战术名一条**具体、可判定、可离线测试**的工事动作，且不 import 任何
 * 游戏类，便于 {@code tools/FieldPlanTest} 直接跑。</p>
 *
 * <p>判定原则：只做"有材料、有意义、不会自伤"的动作；材料不足就明确返回 NONE 并给原因，
 * 不返回"看起来做了"的空动作。</p>
 */
final class FieldPlan {

    private FieldPlan() {
    }

    /** 具体工事动作。 */
    public enum Kind {
        NONE("无"),
        BRIDGE("架桥"),
        FIRE_FIGHT("灭火"),
        REPAIR("修装备"),
        HOSPITAL("战地医院"),
        SUPPLY_LINE("弹药输送线"),
        AIRDROP("空投补给"),
        NIGHT_WATCH("夜哨"),
        TOWER("抢占制高"),
        AIRSTRIKE("空中投弹"),
        WALL("砌墙"),
        PITFALL("挖坑"),
        CUT_SUPPLY("断敌补给"),
        AMBUSH("伏击待机"),
        SCORCHED("焦土"),
        DENY_WATER("水域封锁");

        public final String cn;

        Kind(String cn) {
            this.cn = cn;
        }
    }

    /** 现场条件（由执行层从真实世界读数填进来）。 */
    public static final class Situation {
        /** 与目标水平距离。 */
        public double distance;
        /** 自己是否在空中（鞘翅/跳跃中）。 */
        public boolean airborne;
        public boolean onGround;
        /** 目标是否在下方或同高（空投/投弹需要）。 */
        public boolean targetBelow;
        /** 是否夜晚。 */
        public boolean night;
        /** 自身周围 6 格内是否有火方块。 */
        public boolean nearFire;
        /** 箭 < 8 或食物 < 2。 */
        public boolean lowSupplies;
        /** 背包里可放置方块数。 */
        public int blocks;
        /** 是否有水桶。 */
        public boolean hasWater;
        /** 是否有铁砧（方块或物品）。 */
        public boolean hasAnvil;
        /** 是否有耐久未满的装备。 */
        public boolean damagedGear;
        /** 金苹果数量。 */
        public int goldenApples;
        /** 箭数量。 */
        public int arrows;
        /** 火把数量。 */
        public int torches;
        /** TNT 数量。 */
        public int tnt;
        /** 玩家是否授权了爆炸类动作。 */
        public boolean explosionAllowed;
        /** 自身周围 8 格内是否有敌方容器（箱子/漏斗/木桶）。 */
        public boolean nearEnemyContainer;
        /** 与队友的距离（>0 表示有队友在附近）。 */
        public double allyDistance;
        /** 目标脚下是否有可挖的支撑方块（挖坑用）。 */
        public boolean targetStandingOnSolid;
        /** 目标是否在水中/水上（架桥用）。 */
        public boolean targetOverWater;
        /** 自身 HP 百分比 0..1。 */
        public double selfHpPct;
        /** 目标是否处于可被围困的封闭地形。 */
        public boolean narrowGround;
    }

    /** 判定结果。 */
    public static final class Plan {
        public final Kind kind;
        /** 重复次数（格数/个数），0 表示单次。 */
        public int repeat;
        /** 主要消耗物品 id（可为 null）。 */
        public String itemId;
        /** 为什么这么做 / 为什么不做。 */
        public String note;

        Plan(Kind kind, int repeat, String itemId, String note) {
            this.kind = kind;
            this.repeat = repeat;
            this.itemId = itemId;
            this.note = note;
        }

        public boolean ok() {
            return kind != Kind.NONE;
        }

        public static Plan none(String why) {
            return new Plan(Kind.NONE, 0, null, why);
        }

        @Override
        public String toString() {
            return kind.name() + (repeat > 0 ? "x" + repeat : "") + "(" + note + ")";
        }
    }

    /**
     * 战术名 → 工事动作。返回 null 表示这个战术本来就由 7 个微战术负责（机动/交换比），
     * 不需要工事层插手。
     */
    public static Kind kindOf(String tacticName) {
        if (tacticName == null) return null;
        switch (tacticName) {
            case "BRIDGE_BUILD":
                return Kind.BRIDGE;
            case "FIRE_FIGHT":
                return Kind.FIRE_FIGHT;
            case "REPAIR_STATION":
                return Kind.REPAIR;
            case "FIELD_HOSPITAL":
                return Kind.HOSPITAL;
            case "SUPPLY_LINE":
                return Kind.SUPPLY_LINE;
            case "AIRDROP_SUPPLY":
                return Kind.AIRDROP;
            case "NIGHT_WATCH":
                return Kind.NIGHT_WATCH;
            case "TOWER_SUPPRESS":
                return Kind.TOWER;
            case "AIRSTRIKE":
            case "DIVE_BOMB":
            case "NIGHT_RAID":
                return Kind.AIRSTRIKE;
            case "FORTIFY":
            case "HOLD_LINE":
            case "ENGINEER_FORT_INFANTRY_DEFEND":
            case "DEFENSE_COUNTER":
            case "SHIELD_WALL_ADVANCE":
                return Kind.WALL;
            case "PITFALL":
                return Kind.PITFALL;
            case "SUPPLY_DENIAL":
                return Kind.CUT_SUPPLY;
            case "AMBUSH_WAIT":
                return Kind.AMBUSH;
            case "SCORCHED_EARTH":
            case "BLAST_RETREAT":
                return Kind.SCORCHED;
            case "AQUA_RUSH":
                return Kind.DENY_WATER;
            default:
                return null;
        }
    }

    /** 给定战术名 + 现场条件，产出可执行计划（或带原因的 NONE）。 */
    public static Plan choose(String tacticName, Situation s) {
        Kind k = kindOf(tacticName);
        if (k == null) return Plan.none("该战术由微战术层负责");
        if (s == null) return Plan.none("缺少现场条件");
        switch (k) {
            case BRIDGE: {
                if (s.blocks < 3) return Plan.none("方块不足 3 个");
                int need = s.distance > 8 ? 3 : 2;
                return new Plan(Kind.BRIDGE, need, null,
                        s.targetOverWater ? "目标隔水，铺 " + need + " 格过河" : "目标有落差，铺 " + need + " 格垫脚");
            }
            case FIRE_FIGHT: {
                if (!s.nearFire) return Plan.none("周围没火");
                if (!s.hasWater && s.blocks < 1) return Plan.none("没有水桶也没有方块");
                return new Plan(Kind.FIRE_FIGHT, s.hasWater ? 0 : 1,
                        s.hasWater ? "water_bucket" : null,
                        s.hasWater ? "用水桶浇灭" : "用方块压灭");
            }
            case REPAIR: {
                if (!s.damagedGear) return Plan.none("没有需要修的装备");
                if (!s.hasAnvil) return Plan.none("没有铁砧");
                return new Plan(Kind.REPAIR, 0, "anvil", "按铁砧规则合并同类装备修复耐久");
            }
            case HOSPITAL: {
                if (s.goldenApples < 1) return Plan.none("没有金苹果");
                if (s.allyDistance <= 0) return Plan.none("附近没队友");
                return new Plan(Kind.HOSPITAL, 1, "golden_apple", "给队友投金苹果 + 立营火当救护点");
            }
            case SUPPLY_LINE: {
                if (!s.lowSupplies) return Plan.none("补给还够");
                if (s.arrows < 1 && s.goldenApples < 1) return Plan.none("没有可送的物资");
                return new Plan(Kind.SUPPLY_LINE, 1, null, "放箱子并把箭/食物存进去");
            }
            case AIRDROP: {
                if (!s.airborne) return Plan.none("不在空中");
                if (!s.targetBelow) return Plan.none("目标不在下方");
                if (s.arrows < 1 && s.goldenApples < 1) return Plan.none("没有可投的物资");
                return new Plan(Kind.AIRDROP, 1, null, "从空中把物资投到地面");
            }
            case NIGHT_WATCH: {
                if (!s.night) return Plan.none("不是夜晚");
                if (s.torches < 2) return Plan.none("火把不足 2 个");
                return new Plan(Kind.NIGHT_WATCH, 2, "torch", "四周插火把并盯住敌人方向");
            }
            case TOWER: {
                if (s.blocks < 3) return Plan.none("方块不足 3 个");
                return new Plan(Kind.TOWER, 3, null, "垫 3 格抢制高");
            }
            case AIRSTRIKE: {
                if (!s.explosionAllowed) return Plan.none("未授权爆炸");
                if (s.tnt < 1) return Plan.none("没有 TNT");
                if (!s.airborne) return Plan.none("不在空中（空袭要求空中）");
                if (!s.targetBelow) return Plan.none("目标不在下方");
                if (s.allyDistance > 0 && s.allyDistance < 6) return Plan.none("队友离弹着点太近");
                return new Plan(Kind.AIRSTRIKE, 1, "tnt", "空中投放 TNT 到目标点");
            }
            case WALL: {
                if (s.blocks < 2) return Plan.none("方块不足 2 个");
                return new Plan(Kind.WALL, 2, null, "身前砌 2 格掩体");
            }
            case PITFALL: {
                if (!s.targetStandingOnSolid) return Plan.none("目标脚下没有可挖方块");
                if (s.distance > 5) return Plan.none("距离太远，挖了也没用");
                if (s.selfHpPct < 0.3) return Plan.none("自己血太少，先保命");
                return new Plan(Kind.PITFALL, 1, null, "挖掉目标脚下方块让其掉落");
            }
            case CUT_SUPPLY: {
                if (!s.nearEnemyContainer) return Plan.none("附近没有敌方容器");
                return new Plan(Kind.CUT_SUPPLY, 1, null, "拆掉最近的敌方箱子");
            }
            case AMBUSH: {
                if (s.distance < 4) return Plan.none("已经贴脸，伏击没意义");
                return new Plan(Kind.AMBUSH, 0, null, "蹲下不动，等目标进圈");
            }
            case SCORCHED: {
                if (!s.explosionAllowed) return Plan.none("未授权破坏");
                if (s.blocks < 1 && s.tnt < 1) return Plan.none("没有可破坏手段");
                return new Plan(Kind.SCORCHED, 1, s.tnt > 0 ? "tnt" : null, "撤退时破坏身后的落脚点");
            }
            case DENY_WATER: {
                if (!s.hasWater) return Plan.none("没有水桶");
                if (!s.targetOverWater) return Plan.none("目标不在水域");
                return new Plan(Kind.DENY_WATER, 0, "water_bucket", "在水面布流，拖慢目标");
            }
            default:
                return Plan.none("未定义");
        }
    }
}
