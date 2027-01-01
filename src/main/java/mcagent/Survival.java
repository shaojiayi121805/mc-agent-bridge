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

final class Survival {
    static volatile boolean on = true;
    static volatile int ate, unstuck, fled, mlg, breath;
    static volatile String last = "";
    /** 落地水待回收：{ServerLevel, BlockPos, uuid, 剩余tick} —— 落地后把水收回、桶还回去 */
    static final java.util.List<Object[]> WATER_BACK = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** 逃跑状态：uuid -> {方向X, 方向Z, 剩余tick}；每 tick 持续推进，靠一次推力会被摩擦力吃掉 */
    static final java.util.Map<java.util.UUID, double[]> FLEE = new java.util.concurrent.ConcurrentHashMap<>();
    /** 正在听命令（/fight、/brain 等）的假人：这段时间不许自作主张逃跑，否则"打到一半跑了" */
    static final java.util.Map<java.util.UUID, Long> SUPPRESS = new java.util.concurrent.ConcurrentHashMap<>();

    static void suppress(EntityPlayerMPFake fp, long ms) {
        if (fp != null) SUPPRESS.put(fp.getUUID(), System.currentTimeMillis() + ms);
    }

    /** 每 tick 调用（不受 20 tick 节流）：落地水、憋气、逃跑推进、水回收 */
    static void tickFast(MinecraftServer srv) {
        /* 1) 每 tick 的两件事：下落时放水缓冲、水下快没气时上浮 */
        if (on && srv != null) {
            for (var p0 : srv.getPlayerList().getPlayers()) {
                if (!(p0 instanceof EntityPlayerMPFake fp0) || !fp0.isAlive()) continue;
                try { mlg(fp0, false); } catch (Throwable ignored) { }
                try { breathe(fp0); } catch (Throwable ignored) { }
            }
        }
        /* 2) 落地水的回收：落地 40 tick 后把水收掉，水桶还给假人 */
        if (!WATER_BACK.isEmpty()) {
            /*
             * 【2026-12-01 修】这里原来用 WATER_BACK.iterator() 再 wi.remove()。
             * WATER_BACK 是 CopyOnWriteArrayList，它的迭代器不支持 remove —— 每 tick 都抛
             * UnsupportedOperationException，被外层 catch 吞掉，于是：
             *   水一直留在原地、水桶也不还，假人放一次水就永久少一个桶。
             * 现在改成 foreach 快照 + 列表自身 remove(Object)。
             */
            for (Object[] rec : WATER_BACK) {
                int life = ((Integer) rec[4]) + 1;
                rec[4] = life;
                int left = (Integer) rec[3];
                var p1 = srv.getPlayerList().getPlayer((java.util.UUID) rec[2]);
                /*
                 * 【2026-12-01 修】回收计时原来从"放水那一刻"开始算，人还在往下掉，2 秒后水就被收走，
                 * 结果它穿过水继续砸到更低处（实测 154 放水→148 收水→101 再放水）。
                 * 现在只在"落地或已在水里"之后才开始倒计时；另设 20 秒兜底，防止条目永远挂着。
                 */
                boolean landed = true;
                if (p1 instanceof EntityPlayerMPFake f0 && f0.isAlive()) {
                    var pos0 = (net.minecraft.core.BlockPos) rec[1];
                    double dx = f0.getX() - (pos0.getX() + 0.5);
                    double dz = f0.getZ() - (pos0.getZ() + 0.5);
                    double dy = f0.getY() - pos0.getY();
                    /* 只要人已经贴近这格水（水平 2.5 格内、垂直 2.5 格内）就算到位；
                     * 只认 onGround/isInWater 时，假人在水面上下一跳一跳就永远判不到"落地"，
                     * 水就会一直留在原地。 */
                    landed = (dx * dx + dz * dz) < 6.25 && Math.abs(dy) < 2.5
                            || f0.onGround() || f0.isInWater();
                }
                if (landed) left = left - 1;
                rec[3] = left;
                if (left > 0 && life < 200) continue;
                WATER_BACK.remove(rec);
                try {
                    var lvl0 = (net.minecraft.server.level.ServerLevel) rec[0];
                    var pos0 = (net.minecraft.core.BlockPos) rec[1];
                    if (lvl0.getBlockState(pos0).is(net.minecraft.world.level.block.Blocks.WATER)) {
                        /*
                         * 【2026-12-01 修·真因】Level.removeBlock 对流体是无效的：
                         * 它的实现是 setBlock(pos, getFluidState(pos).createLegacyBlock())，
                         * 水桶放下的水源格"移除"之后又被写回成水 —— 实测返回值 false，
                         * 之后状态仍是 Block{minecraft:water}[level=0]，所以水永远收不掉。
                         * 流体必须直接写空气。
                         */
                        boolean ok = lvl0.setBlock(pos0,
                                net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                        diag("收水 @" + pos0.getX() + "," + pos0.getY() + "," + pos0.getZ()
                                + " setBlock=" + ok + " 之后=" + lvl0.getBlockState(pos0));
                    } else {
                        diag("收水跳过 @" + pos0.getX() + "," + pos0.getY() + "," + pos0.getZ()
                                + " 现在是 " + lvl0.getBlockState(pos0));
                    }
                    if (p1 instanceof EntityPlayerMPFake fp1 && fp1.isAlive()) {
                        fp1.getInventory().placeItemBackInInventory(new net.minecraft.world.item.ItemStack(
                                net.minecraft.world.item.Items.WATER_BUCKET));
                    }
                } catch (Throwable t) {
                    McAgentMod.LOG.warn("[mc-agent] 落地水回收失败：{}", t.toString());
                }
            }
        }
        if (FLEE.isEmpty()) return;
        var it = FLEE.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            double[] st = e.getValue();
            st[2] -= 1.0;
            var p = srv.getPlayerList().getPlayer(e.getKey());
            if (st[2] <= 0 || !(p instanceof EntityPlayerMPFake fp) || !fp.isAlive()) { it.remove(); continue; }
            /* 前面是墙就左右转 45/90/135 度找路；三面都堵死就停，别顶着墙抖 */
            double ux = st[0], uz = st[1];
            if (!canStep(fp, ux, uz)) {
                boolean found = false;
                for (double a : new double[]{45, -45, 90, -90, 135, -135}) {
                    double r = Math.toRadians(a);
                    double nx = ux * Math.cos(r) - uz * Math.sin(r);
                    double nz = ux * Math.sin(r) + uz * Math.cos(r);
                    if (canStep(fp, nx, nz)) {
                        ux = nx; uz = nz; st[0] = nx; st[1] = nz; found = true;
                        break;
                    }
                }
                if (!found) { it.remove(); continue; }
            }
            fp.setDeltaMovement(ux * 0.30, fp.getDeltaMovement().y, uz * 0.30);
            fp.setSprinting(true);
            fp.hurtMarked = true;
        }
    }

    private static boolean canStep(EntityPlayerMPFake fp, double ux, double uz) {
        return fp.level().noCollision(fp, fp.getBoundingBox().move(ux * 0.6, 0, uz * 0.6));
    }

    static void tick(MinecraftServer srv, int tick) {
        if (!on || srv == null) return;
        if (tick % 20 != 0) return;
        java.util.List<EntityPlayerMPFake> list = AgentControl.INSTANCE.fakes();
        for (EntityPlayerMPFake fp : list) {
            if (fp == null || !fp.isAlive()) continue;
            try { eatIfHungry(fp); } catch (Throwable ignored) { }
            try { unstick(fp); } catch (Throwable ignored) { }
            try { fleeIfSwarmed(fp); } catch (Throwable ignored) { }
        }
    }

    /**
     * 落地缓冲（MLG）：下落中、脚下 5 格内有地面、背包里有水桶时，在地面上放一格水。
     * 对应 Numen 的 MLG 反射。force=true 时忽略"正在下落"的判断，供 /mlg 手动验证。
     */
    static synchronized void diag(String s) {
        try {
            java.nio.file.Files.writeString(java.nio.file.Paths.get("mcagent-mlg.log"),
                    java.time.LocalTime.now() + " " + s + System.lineSeparator(),
                    java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Throwable ignored) { }
    }

    private static boolean mlg(EntityPlayerMPFake fp, boolean force) {
        if (!force) {
            var v0 = fp.getDeltaMovement();
            if (v0.y > -0.55 || fp.onGround() || fp.isInWater() || fp.isInLava()) return false;
        }
        var lvl = (net.minecraft.server.level.ServerLevel) fp.level();
        var base = fp.blockPosition();
        net.minecraft.core.BlockPos ground = null;
        for (int i = 1; i <= 8; i++) {
            var p = base.below(i);
            if (!lvl.getBlockState(p).isAir()) { ground = p; break; }
        }
        if (ground == null) return false;
        double gap = fp.getY() - (ground.getY() + 1);
        if (gap > 5.0 || gap < 0.5) return false;
        var waterPos = ground.above();
        if (!lvl.getBlockState(waterPos).isAir()) return false;
        /*
         * 【2026-12-01 修】实测一次落地会在 50ms 内连放两格水（y=151、y=152 各一桶）：
         * 第一格水刚放好，人还在水里之外下落，下一 tick 又满足条件。同一格附近 3 格内
         * 已有未回收的水就不再放，省水桶也免得叠一柱水。
         */
        for (Object[] rec : WATER_BACK) {
            if (!fp.getUUID().equals(rec[2])) continue;
            var p0 = (net.minecraft.core.BlockPos) rec[1];
            if (Math.abs(p0.getX() - waterPos.getX()) <= 2
                    && Math.abs(p0.getZ() - waterPos.getZ()) <= 2
                    && Math.abs(p0.getY() - waterPos.getY()) <= 2
                    && ((Integer) rec[4]) < 60) return false;
        }
        var inv = fp.getInventory();
        int slot = -1;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var s = inv.getItem(i);
            if (s != null && !s.isEmpty() && s.is(net.minecraft.world.item.Items.WATER_BUCKET)) { slot = i; break; }
        }
        if (slot < 0) return false;
        inv.getItem(slot).shrink(1);
        lvl.setBlockAndUpdate(waterPos, net.minecraft.world.level.block.Blocks.WATER.defaultBlockState());
        WATER_BACK.add(new Object[]{lvl, waterPos, fp.getUUID(), 20, 0});
        mlg++;
        last = "mlg:" + fp.getGameProfile().name() + " @" + waterPos.getY();
        diag("放水 " + fp.getGameProfile().name() + " @" + waterPos.getX() + "," + waterPos.getY() + ","
                + waterPos.getZ() + " force=" + force + " vy=" + fp.getDeltaMovement().y
                + " 待回收=" + WATER_BACK.size());
        return true;
    }

    /**
     * 憋气：一直泡在水下就自己上浮。
     * 【2026-12-01 修】原来只看 getAirSupply()<=140，实测假人在水柱里泡了 12 秒
     * breath 仍是 0、hp 也没掉 —— 假人的 airSupply 不会像真人那样稳定递减。
     * 现在改成"连续水下 100 tick（5 秒）就上浮"，不再依赖气值。
     */
    static final java.util.Map<java.util.UUID, Integer> SUBMERGED = new java.util.concurrent.ConcurrentHashMap<>();
    static final java.util.Map<java.util.UUID, Long> SURFACED_AT = new java.util.concurrent.ConcurrentHashMap<>();
    static final java.util.Set<java.util.UUID> BREATH_DONE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void breathe(EntityPlayerMPFake fp) {
        java.util.UUID id = fp.getUUID();
        boolean under = fp.isUnderWater();
        Long lastAt = SURFACED_AT.get(id);
        boolean recent = lastAt != null && System.currentTimeMillis() - lastAt < 5000L;
        /*
         * 【2026-12-01 修】出水那一格 isUnderWater 立刻变 false，原来第一行就 return，
         * 于是"刚浮上来"只在那一刻有效，下一 tick 就被重力拽回去，5 秒后再浮一次——
         * 实测 y 在 159~161.7 之间来回，像在水里蹦。
         * 现在：出水后 5 秒内仍然托管，贴着水面托住不沉。
         */
        if (!under) {
            if (!recent) { SUBMERGED.remove(id); BREATH_DONE.remove(id); return; }
        } else {
            int t = SUBMERGED.merge(id, 1, Integer::sum);
            if (t < 100 && fp.getAirSupply() > 140 && !recent) return;
            /*
             * 【2026-12-01 修】以前等 ny 抬到 target 才算"出水"记账，可假人眼睛一露出水面
             * isUnderWater 就变 false，脚底永远够不到 target+0.15 —— 计数一次都不会加，
             * 而且出水即撒手，重力把人拽回去，5 秒后再浮一次。现在"开始上浮"即记账。
             */
            if (BREATH_DONE.add(id)) {
                breath++;
                last = "breathe:" + fp.getGameProfile().name() + " 水下 " + (t / 20) + " 秒，上浮";
                diag("开始上浮 " + fp.getGameProfile().name() + " 水下tick=" + t);
            }
        }
        /* 找这一柱水的顶面：人在水面附近时常已半身出水，所以往上往下都看一眼 */
        var lvl = (net.minecraft.server.level.ServerLevel) fp.level();
        var base = fp.blockPosition();
        int top = Integer.MIN_VALUE;
        for (int i = 3; i >= -6; i--) {
            var p = base.offset(0, i, 0);
            if (lvl.getBlockState(p).is(net.minecraft.world.level.block.Blocks.WATER)) {
                top = Math.max(top, p.getY());
            }
        }
        if (top == Integer.MIN_VALUE) {
            if (!under) return;                 /* 已经彻底出水，没水可托 */
            top = base.getY() - 1;
        }
        double target = top + 0.15;              /* 脚底略高于水面 */
        double ny = Math.min(fp.getY() + 0.35, Math.max(fp.getY(), target));
        fp.setPos(fp.getX(), ny, fp.getZ());
        fp.hurtMarked = true;
        /* 每 tick 续上托管时间：出水那一格起就靠它把假人按在水面上，不然重力立刻把人拽回去 */
        SURFACED_AT.put(id, System.currentTimeMillis());
    }

    /** 供 /mlg?name= 手动调用：只做一次，并把判断依据原样回给调用方 */
    static String forceMlg(EntityPlayerMPFake fp) {
        if (fp == null) return Json.obj("ok", "false", "error", Json.q("没有这个假人"));
        boolean ok = mlg(fp, true);
        return Json.obj("ok", ok ? "true" : "false",
                "name", Json.q(fp.getGameProfile().name()),
                "onGround", fp.onGround() ? "true" : "false",
                "vy", String.format(java.util.Locale.ROOT, "%.3f", fp.getDeltaMovement().y),
                "y", Json.num(fp.getY()),
                "note", Json.q(ok ? "已放水（40 tick 后自动收回并退还水桶）"
                        : "没放水：离地面超过 5 格 / 脚下不是空气 / 背包里没有水桶"));
    }

    private static void eatIfHungry(EntityPlayerMPFake fp) {
        var food = fp.getFoodData();
        if (food.getFoodLevel() > 18) return;
        var inv = fp.getInventory();
        int slot = -1, best = -1;
        net.minecraft.world.food.FoodProperties props = null;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var s = inv.getItem(i);
            if (s == null || s.isEmpty()) continue;
            var p = s.get(net.minecraft.core.component.DataComponents.FOOD);
            if (p == null) continue;
            if (p.nutrition() > best) { best = p.nutrition(); slot = i; props = p; }
        }
        if (slot < 0 || props == null) return;
        var stack = inv.getItem(slot);
        food.setFoodLevel(Math.min(20, food.getFoodLevel() + props.nutrition()));
        food.setSaturation(Math.min(food.getFoodLevel(), food.getSaturationLevel() + props.saturation()));
        stack.shrink(1);
        ate++;
        last = "eat:" + fp.getGameProfile().name();
    }

    private static void unstick(EntityPlayerMPFake fp) {
        if (!fp.isInWall()) return;
        var lvl = fp.level();
        for (int dy = 1; dy <= 4; dy++) {
            double ny = fp.getY() + dy;
            if (lvl.noCollision(fp, fp.getBoundingBox().move(0, dy, 0))) {
                fp.teleportTo(fp.getX(), ny, fp.getZ());
                unstuck++;
                last = "unstick:" + fp.getGameProfile().name() + " +" + dy;
                return;
            }
        }
    }

    private static void fleeIfSwarmed(EntityPlayerMPFake fp) {
        Long until = SUPPRESS.get(fp.getUUID());
        if (until != null && System.currentTimeMillis() < until) { FLEE.remove(fp.getUUID()); return; }
        double[] running = FLEE.get(fp.getUUID());
        /*
         * 【2026-12-01 修】假人回血很快（实测 1 秒 ~1 点），血刚过 8 就执行 FLEE.remove，
         * 60 tick 的撤退只跑了 1 秒就停，人还站在僵尸面前。现在只要撤退还没跑完就不撒手。
         */
        if (fp.getHealth() > 8.0f) {
            if (running == null || running[2] <= 0) return;
        }
        var lvl = (net.minecraft.server.level.ServerLevel) fp.level();
        var mobs = lvl.getEntitiesOfClass(net.minecraft.world.entity.monster.Monster.class,
                fp.getBoundingBox().inflate(10.0));
        if (mobs.isEmpty()) { FLEE.remove(fp.getUUID()); return; }
        double dx = 0, dz = 0;
        for (var m : mobs) {
            dx += fp.getX() - m.getX();
            dz += fp.getZ() - m.getZ();
        }
        double d = Math.sqrt(dx * dx + dz * dz);
        if (d < 1e-4) { dx = 1; dz = 0; d = 1; }
        double[] prev = running;
        if (prev == null || prev[2] <= 0) {
            fled++;
            last = "flee:" + fp.getGameProfile().name() + " →" + String.format("%.1f,%.1f", dx / d, dz / d);
        }
        /* 60 tick 的持续逃跑；每 tick 在 tickFast 里推进，松手就停 */
        FLEE.put(fp.getUUID(), new double[]{dx / d, dz / d, 60.0});
    }

    static String json() {
        /* 补 ok：/survive 以前返回裸对象，和其余所有接口的 {ok:...} 约定不一致。 */
        return Json.obj("ok", "true",
                "on", on ? "true" : "false",
                "ate", String.valueOf(ate),
                "unstuck", String.valueOf(unstuck),
                "fled", String.valueOf(fled),
                "mlg", String.valueOf(mlg),
                "breath", String.valueOf(breath),
                "last", Json.q(last),
                "note", Json.q("每秒：饥饿≤18自动吃、卡墙里向上脱困、血≤8且 10 格内有怪则后撤；"
                        + "每 tick：下落自动放水缓冲（MLG）、水下没气上浮"));
    }
}
