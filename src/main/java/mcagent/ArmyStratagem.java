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
 * 可执行战略库：孙子兵法 + 三十六计 + 近代战术。
 * 每条不是口号：都绑定一个战术、目标规则、队形、保持距离/撤退阈值/打完就撤/固守。
 */
enum ArmyStratagem {
    KNOW_ENEMY("知彼知己", "孙子·谋攻", "先算敌我强弱，按战场实时换目标与队形",
            ArmyTactic.SCREEN_KITE, ArmyTargetRule.PRINCIPAL, null, 0, 0, false, false),
    AVOID_STRONG("避实击虚", "孙子·虚实", "绕开高威胁，先打最弱/落单",
            ArmyTactic.PINCER, ArmyTargetRule.WEAKEST, ArmyFormation.CIRCLE, 0, 0, false, false),
    STRIKE_UNGUARDED("攻其无备", "孙子·虚实", "抓最近的未准备目标，打完就换位",
            ArmyTactic.RUNNING_BATTLE, ArmyTargetRule.NEAREST, ArmyFormation.CONGA, 0, 0, true, false),
    SPEED("兵贵神速", "孙子·九地", "不列阵，纵队高速接敌",
            ArmyTactic.RUNNING_BATTLE, ArmyTargetRule.NEAREST, ArmyFormation.CONGA, 0, 0, true, false),
    WAIT_ENEMY("以逸待劳", "孙子·军争", "卡住阵位，等敌人进圈再打",
            ArmyTactic.HOLD_HIGH, ArmyTargetRule.NEAREST, ArmyFormation.LINE, 10.0, 0, false, true),
    LEAVE_GAP("围师必阙", "孙子·军争", "合围留缺口，逼敌人从缺口逃",
            ArmyTactic.PINCER, ArmyTargetRule.PRINCIPAL, ArmyFormation.CIRCLE, 5.0, 0, false, false),
    DIVIDE("分合为变", "孙子·军争", "小队分开走，接触后再合拢",
            ArmyTactic.PINCER, ArmyTargetRule.WEAKEST, ArmyFormation.CIRCLE, 0, 0, false, false),
    CONCENTRATE("并敌一向", "孙子·九地", "全军团压一个点，不分散",
            ArmyTactic.FRONTLINE_PRESS, ArmyTargetRule.PRINCIPAL, ArmyFormation.ARROWHEAD, 3.5, 0, false, false),
    FEINT("声东击西", "三十六计", "正面佯攻，侧翼真打",
            ArmyTactic.PINCER, ArmyTargetRule.PRINCIPAL, ArmyFormation.CIRCLE, 4.5, 0, true, false),
    LURE_TIGER("调虎离山", "三十六计", "退一步引敌人追，再回头夹击",
            ArmyTactic.BAIT_AND_SWITCH, ArmyTargetRule.NEAREST, null, 12.0, 0, true, false),
    CATCH_KING("擒贼擒王", "三十六计", "绕过杂兵，直取最高威胁",
            ArmyTactic.PINCER, ArmyTargetRule.LEADER, ArmyFormation.CIRCLE, 0, 0, false, false),
    CUT_SUPPLY("釜底抽薪", "三十六计", "先打最孤立的目标，断其支援",
            ArmyTactic.PINCER, ArmyTargetRule.ISOLATED, null, 0, 0, false, false),
    FISH("混水摸鱼", "三十六计", "趁乱收残血",
            ArmyTactic.RUNNING_BATTLE, ArmyTargetRule.WEAKEST, ArmyFormation.CONGA, 0, 0, true, false),
    CLOSE_DOOR("关门捉贼", "三十六计", "贴身合围，不放跑",
            ArmyTactic.PINCER, ArmyTargetRule.PRINCIPAL, ArmyFormation.CIRCLE, 4.0, 0, false, false),
    HOST_GUEST("反客为主", "三十六计", "占住锚点，反打追击者",
            ArmyTactic.HOLD_HIGH, ArmyTargetRule.NEAREST, ArmyFormation.LINE, 8.0, 0, false, true),
    BLOOM("树上开花", "三十六计", "散开造势，先杀爆炸物/拉扯火力",
            ArmyTactic.SCREEN_KITE, ArmyTargetRule.AOE, ArmyFormation.SCATTER, 0, 0, false, false),
    BURN_BOATS("破釜沉舟", "项羽·史记", "不留退路，正面换血",
            ArmyTactic.FRONTLINE_PRESS, ArmyTargetRule.STRONGEST, ArmyFormation.ARROWHEAD, 2.0, 0, false, false),
    EMPTY_FORT("空城计", "三十六计", "示弱诱敌，敌人靠近再反打",
            ArmyTactic.BAIT_AND_SWITCH, ArmyTargetRule.NEAREST, null, 14.0, 0, true, false),
    SELF_WEAK("能而示之不能", "孙子·计", "假装撤退，引敌人分散",
            ArmyTactic.BAIT_AND_SWITCH, ArmyTargetRule.NEAREST, null, 12.0, 0, true, false),
    RETREAT("退避三舍", "左传·晋楚", "劣势先退，保存实力",
            ArmyTactic.SCREEN_KITE, ArmyTargetRule.NEAREST, ArmyFormation.LINE, 0, 0.45, true, false),
    ATTRITION("消耗战", "克劳塞维茨", "保持距离，磨掉敌人血量",
            ArmyTactic.SCREEN_KITE, ArmyTargetRule.PRINCIPAL, ArmyFormation.LINE, 10.0, 0, false, true),
    DECAPITATE("斩首行动", "现代战术", "斩首高威胁，不缠杂兵",
            ArmyTactic.PINCER, ArmyTargetRule.LEADER, ArmyFormation.CIRCLE, 0, 0, false, false),
    DEFEND("据险而守", "孙子·地形", "守锚点，等敌人撞线",
            ArmyTactic.HOLD_HIGH, ArmyTargetRule.NEAREST, ArmyFormation.LINE, 8.0, 0, false, true);

    final String cn;
    final String source;
    final String desc;
    final ArmyTactic tactic;
    final ArmyTargetRule targetRule;
    final ArmyFormation formation;
    /** >0 时，推进到距敌这么多格就停；0=按队形默认 4.5 格。 */
    final double standoff;
    /** >0 时，队伍平均血量低于它先脱离。 */
    final double retreatHp;
    final boolean hitAndRun;
    final boolean holdGround;

    ArmyStratagem(String cn, String source, String desc, ArmyTactic tactic,
                  ArmyTargetRule targetRule, ArmyFormation formation,
                  double standoff, double retreatHp, boolean hitAndRun, boolean holdGround) {
        this.cn = cn;
        this.source = source;
        this.desc = desc;
        this.tactic = tactic;
        this.targetRule = targetRule;
        this.formation = formation;
        this.standoff = standoff;
        this.retreatHp = retreatHp;
        this.hitAndRun = hitAndRun;
        this.holdGround = holdGround;
    }

    static ArmyStratagem parse(String s, ArmyStratagem dft) {
        if (s == null) return dft;
        String t = s.trim().toUpperCase(Locale.ROOT);
        for (ArmyStratagem x : values()) {
            if (x.name().equals(t) || x.cn.equals(s.trim())) return x;
        }
        return dft;
    }

    /**
     * 写死的战略选择顺序。先保命，再抓关键目标，再按兵力差换游击/消耗；
     * 最后才按联邦职责分工。模型只能在空闲期提建议，选不了这里。
     */
    static ArmyStratagem decide(ArmyRole role, ArmyObjective obj, BattleView v) {
        if (v.enemies.isEmpty()) return DEFEND;
        if (obj == ArmyObjective.DISENGAGE_HOME) return RETREAT;
        if (v.hpRatio < 0.30) return RETREAT;
        if (v.aoeNear) return BLOOM; // 散开，别被一锅端
        if (obj == ArmyObjective.AIR_SUPREMACY && v.elytraCount > 0) {
            return role == ArmyRole.ASSAULT ? LURE_TIGER : WAIT_ENEMY;
        }
        if (obj == ArmyObjective.ASSASSINATE) return CATCH_KING;
        if (obj == ArmyObjective.RESOURCE_RAID) return CUT_SUPPLY;
        if (obj == ArmyObjective.DEFEND_POINT) return DEFEND;
        if (obj == ArmyObjective.ESCORT) return HOST_GUEST;
        if (v.topThreat >= 85 && v.enemies.size() <= 6) {
            return role == ArmyRole.ASSAULT ? DECAPITATE : CATCH_KING;
        }
        double nearest = 999;
        ArmyTarget n = v.nearest(v.anchorX, v.anchorZ);
        if (n != null) nearest = n.dist(v.anchorX, v.anchorZ);
        if (v.enemies.size() >= 5 && v.hpRatio < 0.50 && role == ArmyRole.MAIN) return EMPTY_FORT;
        if (v.aliveUnits * 1.7 < v.enemies.size()) {
            return role == ArmyRole.ASSAULT || role == ArmyRole.SPEARHEAD ? FISH : RETREAT;
        }
        if (v.hpRatio < 0.45 && (role == ArmyRole.ASSAULT || role == ArmyRole.SPEARHEAD)) {
            return BURN_BOATS;
        }
        if (v.enemies.size() == 1) return CLOSE_DOOR;
        if (v.enemies.size() == 2 && role == ArmyRole.MAIN) return LEAVE_GAP;
        if (nearest > 26) {
            switch (role) {
                case ASSAULT: return SPEED;
                case SPEARHEAD: return SPEED;
                case MAIN: return WAIT_ENEMY;
                default: return HOST_GUEST;
            }
        }
        if (v.topThreat >= 70) {
            switch (role) {
                case ASSAULT: return AVOID_STRONG;
                case SPEARHEAD: return CONCENTRATE;
                case MAIN: return ATTRITION;
                default: return SELF_WEAK;
            }
        }
        if (v.enemies.size() >= 6) {
            switch (role) {
                case ASSAULT: return DIVIDE;
                case SPEARHEAD: return CONCENTRATE;
                case MAIN: return ATTRITION;
                default: return SELF_WEAK;
            }
        }
        switch (role) {
            case ASSAULT: return FEINT;
            case SPEARHEAD: return STRIKE_UNGUARDED;
            case MAIN: return ATTRITION;
            default: return HOST_GUEST;
        }
    }

    /** 按目标规则从当前战场挑人；找不到就退回主目标/最近。 */
    ArmyTarget pick(BattleView v, double cx, double cz, ArmyTarget principal) {
        if (v.enemies.isEmpty()) return null;
        ArmyTarget best = null;
        switch (targetRule) {
            case NEAREST:
                return v.nearest(cx, cz);
            case PRINCIPAL:
                return principal != null ? principal : v.nearest(cx, cz);
            case WEAKEST:
                for (ArmyTarget t : v.enemies) {
                    if (best == null || t.hp < best.hp
                            || (t.hp == best.hp && t.dist(cx, cz) < best.dist(cx, cz))) best = t;
                }
                return best;
            case STRONGEST:
                for (ArmyTarget t : v.enemies) {
                    if (best == null || t.hp > best.hp
                            || (t.hp == best.hp && t.threat > best.threat)) best = t;
                }
                return best;
            case LEADER:
                for (ArmyTarget t : v.enemies) {
                    if (best == null || t.threat > best.threat) best = t;
                }
                return best;
            case AOE:
                for (ArmyTarget t : v.enemies) if (t.aoe) return t;
                return principal != null ? principal : v.nearest(cx, cz);
            case ISOLATED:
                double bestGap = -Double.MAX_VALUE;
                for (ArmyTarget t : v.enemies) {
                    double gap = Double.MAX_VALUE;
                    for (ArmyTarget o : v.enemies) {
                        if (o == t) continue;
                        gap = Math.min(gap, o.dist(t.x, t.z));
                    }
                    if (gap > bestGap) { bestGap = gap; best = t; }
                }
                return best != null ? best : (principal != null ? principal : v.nearest(cx, cz));
            default:
                return principal != null ? principal : v.nearest(cx, cz);
        }
    }

    String json() {
        return Json.obj("name", Json.q(name()), "cn", Json.q(cn),
                "source", Json.q(source), "desc", Json.q(desc),
                "tactic", Json.q(tactic.name()), "targetRule", Json.q(targetRule.name()),
                "targetRuleCn", Json.q(targetRule.cn),
                "formation", Json.q(formation == null ? "AUTO" : formation.name()),
                "standoff", Json.num(standoff), "retreatHp", Json.num(retreatHp),
                "hitAndRun", hitAndRun ? "true" : "false",
                "holdGround", holdGround ? "true" : "false");
    }
}
