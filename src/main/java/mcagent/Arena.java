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
 * 标准竞技场：50×50 地板 + 四边 4 格高围栏。
 *
 * 两条硬规矩，都是踩出来的：
 *   1. 每条命令都显式 `execute in minecraft:overworld run`。
 *      上一轮裸写 fill，方块落到了别的维度上下文里，人站上去直接穿地板。
 *   2. 建完必须回读校验（if block），不看校验就等于没建。
 */
final class Arena {

    private Arena() {}

    static String build(int cx, int cz, int y, int size) {
        /*
         * 【2026-12-02 修：非法 size 被静默改成 50】
         * 旧写法 `if (size < 10 || size > 120) size = 50;`：调用 /arena?size=8，
         * 返回里 size=50、真的铺了 50×50，调用方却以为建的是 8×8。
         * 现在非法尺寸直接如实报错，不替调用方改参数。
         */
        if (size < 10 || size > 120) {
            return Json.obj("ok", "false",
                    "error", Json.q("size 必须在 10..120 之间，收到 " + size),
                    "size", String.valueOf(size));
        }
        int half = size / 2;
        int x0 = cx - half, x1 = cx + half - 1;
        int z0 = cz - half, z1 = cz + half - 1;
        int wx0 = x0 - 1, wx1 = x1 + 1, wz0 = z0 - 1, wz1 = z1 + 1;
        final String P = "execute in minecraft:overworld run ";
        List<String> cmds = new ArrayList<>();
        cmds.add(P + "fill " + wx0 + " " + y + " " + wz0 + " " + wx1 + " " + y + " " + wz1 + " minecraft:polished_deepslate");
        for (int yy = y + 1; yy <= y + 12; yy += 4) {
            int top = Math.min(yy + 3, y + 12);
            cmds.add(P + "fill " + wx0 + " " + yy + " " + wz0 + " " + wx1 + " " + top + " " + wz1 + " minecraft:air");
        }
        int wy = y + 1, wy2 = y + 4;
        cmds.add(P + "fill " + wx0 + " " + wy + " " + wz0 + " " + wx1 + " " + wy2 + " " + wz0 + " minecraft:polished_blackstone_brick_wall");
        cmds.add(P + "fill " + wx0 + " " + wy + " " + wz1 + " " + wx1 + " " + wy2 + " " + wz1 + " minecraft:polished_blackstone_brick_wall");
        cmds.add(P + "fill " + wx0 + " " + wy + " " + wz0 + " " + wx0 + " " + wy2 + " " + wz1 + " minecraft:polished_blackstone_brick_wall");
        cmds.add(P + "fill " + wx1 + " " + wy + " " + wz0 + " " + wx1 + " " + wy2 + " " + wz1 + " minecraft:polished_blackstone_brick_wall");
        cmds.add(P + "setworldspawn " + cx + " " + (y + 1) + " " + cz);

        List<String> detail = new ArrayList<>();
        int failed = 0;
        for (String cmd : cmds) {
            String r = AgentControl.INSTANCE.runCommandAsServer(cmd);
            boolean bad = r == null || r.startsWith(AgentControl.CMD_FAILED);
            /* fill 到已经是目标方块时原版会说「没有方块被填充」，那不算失败 */
            if (bad && r != null && r.contains("没有方块被填充")) bad = false;
            if (bad) {
                failed++;
                detail.add(Json.q("✗ " + cmd + " → " + (r == null ? "服务端未就绪" : r)));
            }
        }

        List<String> checks = new ArrayList<>();
        /* 校验不能用 `run`：`execute ... run if block` 不是合法命令，会一律报参数错。 */
        final String PC = "execute in minecraft:overworld ";
        String[][] probes = {
                {PC + "if block " + x0 + " " + y + " " + z0 + " minecraft:polished_deepslate", "地板"},
                {PC + "if block " + wx0 + " " + wy2 + " " + wz0 + " minecraft:polished_blackstone_brick_wall", "西墙"},
                {PC + "if block " + wx1 + " " + wy2 + " " + wz1 + " minecraft:polished_blackstone_brick_wall", "东墙"},
                {PC + "if block " + wx0 + " " + wy2 + " " + wz1 + " minecraft:polished_blackstone_brick_wall", "南墙"},
                {PC + "if block " + wx1 + " " + wy2 + " " + wz0 + " minecraft:polished_blackstone_brick_wall", "北墙"},
        };
        int checkFail = 0;
        for (String[] pr : probes) {
            String r = AgentControl.INSTANCE.runCommandAsServer(pr[0]);
            boolean ok = r != null && !r.startsWith(AgentControl.CMD_FAILED);
            if (!ok) checkFail++;
            checks.add(Json.q((ok ? "✓ " : "✗ ") + pr[1]));
        }

        return Json.obj("ok", (failed == 0 && checkFail == 0) ? "true" : "false",
                "center", Json.q(cx + " " + y + " " + cz),
                "size", String.valueOf(size),
                "floor", Json.q("x " + x0 + ".." + x1 + " / z " + z0 + ".." + z1),
                "wallHeight", "4",
                "wallBlocks", String.valueOf(cmds.size() - 1),
                "failedCmds", String.valueOf(failed),
                "checksFailed", String.valueOf(checkFail),
                "detail", Json.arr(detail),
                "checks", Json.arr(checks));
    }
}
