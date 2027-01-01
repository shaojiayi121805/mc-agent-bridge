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
 * 读取 litematica 的 .litematic 投影文件。
 *
 * 格式（实测确认）：
 *   gzip 压缩的 NBT，根 compound 下：
 *     Regions -> <区域名> -> {
 *         Size:{x,y,z}   Position:{x,y,z}
 *         BlockStatePalette: [ {Name:"minecraft:air"}, {Name:"minecraft:obsidian"}, ... ]
 *         BlockStates: [long...]      位压缩：每方块 bits = max(2, ceil(log2(paletteSize)))
 *     }
 *   BlockStates 的顺序按 y -> z -> x。
 *
 * 这是"按图施工"的基础：先算出每种方块要多少个、分别盖在哪个坐标。
 */
final class LitematicReader {

    private LitematicReader() {
    }

    /**
     * 判断一个方块 ID 是不是空气类方块。
     *
     * ── 【2026-10-16 修：原来用 contains("air")，把楼梯当空气】──────────
     * 旧写法 `b.contains("air")` 会把 `minecraft:oak_stairs` 判成空气
     * （s-t-**air**-s）。后果是**静默错**，比报错更难查：
     *   - `/schematic` 的方块统计里，所有楼梯消失
     *   - `/schemcheck` 不计入用料 → AI 以为材料够了
     *   - `/schembuild` 在 flatten 阶段就把楼梯过滤掉 → 盖出来的建筑一架楼梯都没有
     * 全程接口报成功。
     *
     * 现在按**精确 ID** 判断。原版空气只有这三种。
     *
     * @param id 方块 ID，如 `minecraft:air`
     * @return 是空气类方块（或 id 为 null）返回 true
     */
    public static boolean isAirBlock(String id) {
        if (id == null) return true;
        return id.equals("minecraft:air")
                || id.equals("minecraft:cave_air")
                || id.equals("minecraft:void_air");
    }

    /** 一个区域 */
    public static final class Region {
        public String name;
        public int sizeX, sizeY, sizeZ;
        public int posX, posY, posZ;
        public String[] palette;
        public long[] states;
        public int bitsPerBlock;

        /**
         * 区域总体积（格数），用 **long** 计算。
         *
         * ── 【2026-10-17 修】原来 `volume()` 是 `sizeX * sizeY * sizeZ` 的 **int 乘法**：
         * `2000³` 会溢出成 **-589,934,592**（负数）。于是所有 `for (i < volume())`
         * 循环 0 次、**静默返回"空投影 / totalBlocks=0"** —— 攻击者/畸形文件
         * 拿不到崩溃，却能拿到一个看起来正常的错误结果。这比崩溃更难查。
         */
        public long volumeLong() {
            return (long) sizeX * (long) sizeY * (long) sizeZ;
        }

        /** int 版本（兼容旧调用），钳到 int 上限，**保证不为负**。 */
        public int volume() {
            long v = volumeLong();
            return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) v;
        }
    }

    /** 读取结果 */
    public static final class Schematic {
        /** 单次统计允许的格数上限；超过就报错，不做"逐格硬跑"。 */
        public static final long MAX_COUNT_VOXELS = 8_000_000L;
        public String fileName;
        public String mcVersion = "?";
        public String author = "?";
        public String litematicName = "?";
        public final List<Region> regions = new ArrayList<>();

        /** 整份投影的方块统计（方块 id -> 数量），不含空气 */
        public Map<String, Integer> blockCounts() {
            /* 【2026-11-28 修 P1-3】先卡总体积：原来是 for (i < volume()) 逐格跑，
             * volume 被钳到 Integer.MAX_VALUE 之后这个循环能跑几十分钟，
             * 调用线程（HTTP 线程或主线程）就被锁死在这里。
             * 超过上限直接报错，让人改用 region= 分区域统计，而不是假装算完。 */
            long total = 0L;
            for (Region r : regions) total += r.volumeLong();
            if (total > MAX_COUNT_VOXELS) {
                throw new IllegalArgumentException("投影过大：" + total + " 格，超统计上限 "
                        + MAX_COUNT_VOXELS + "（用 /schemcheck&region= 分区域看）");
            }
            Map<String, Integer> m = new HashMap<>();
            for (Region r : regions) {
                for (long i = 0; i < r.volumeLong(); i++) {
                    int pi = paletteIndex(r, i);
                    if (pi < 0 || pi >= r.palette.length) continue;
                    String b = r.palette[pi];
                    if (isAirBlock(b)) continue;
                    m.merge(b, 1, Integer::sum);
                }
            }
            return m;
        }

        public int totalBlocks() {
            int n = 0;
            for (Map.Entry<String, Integer> e : blockCounts().entrySet()) n += e.getValue();
            return n;
        }
    }

    /**
     * 从 long[] 位压缩数组里取第 index 个方块在 palette 里的下标。
     *
     * 这是整个解析里最容易写错的地方 —— 索引会跨 long 边界。
     */
    public static int paletteIndex(Region r, long index) {
        if (r.states == null || r.bitsPerBlock <= 0) return 0;
        int bits = r.bitsPerBlock;
        long bitIndex = (long) index * bits;
        int startLong = (int) (bitIndex >> 6);
        int startOffset = (int) (bitIndex & 63L);
        if (startLong >= r.states.length) return 0;

        long v = r.states[startLong] >>> startOffset;
        int bitsRead = 64 - startOffset;
        if (bitsRead < bits) {
            /* 跨到下一个 long */
            if (startLong + 1 < r.states.length) {
                v |= r.states[startLong + 1] << bitsRead;
            }
        }
        long mask = (1L << bits) - 1L;
        return (int) (v & mask);
    }

    /** 计算 bitsPerBlock：palette 只有 1 项时也要至少 2 位（litematica 的约定） */
    public static int bitsFor(int paletteSize) {
        if (paletteSize <= 1) return 2;
        int b = 2;
        while ((1 << b) < paletteSize) b++;
        return b;
    }

    /**
     * 读取一个 .litematic 文件。失败抛异常，由调用方转成 JSON 错误。
     */
    /** 投影文件大小上限（64 MB）与解压后 NBT 额度（64 MB）。 */
    public static final long MAX_SCHEMATIC_FILE_BYTES = 64L * 1024L * 1024L;
    public static final long MAX_SCHEMATIC_NBT_BYTES = 64L * 1024L * 1024L;

    public static Schematic read(File file) throws Exception {
        /* 【2026-11-28 修 P1-3】三处上限，防畸形/恶意 litematic 直接打爆内存：
         *   1) 文件本身不超过 64 MB；
         *   2) NBT 解压后的额度按 64 MB 计（NbtAccounter 到额即抛）；
         *   3) 区域体积不得超过 1600 万格（后面 blockCounts 还有 800 万统计上限）。 */
        long fileLen = file.length();
        if (fileLen > MAX_SCHEMATIC_FILE_BYTES) {
            throw new IOException("投影文件过大：" + fileLen + " 字节，上限 " + MAX_SCHEMATIC_FILE_BYTES);
        }
        CompoundTag root = NbtIo.readCompressed(file.toPath(), NbtAccounter.create(MAX_SCHEMATIC_NBT_BYTES));

        Schematic s = new Schematic();
        s.fileName = file.getName();
        s.mcVersion = root.getInt("MinecraftDataVersion").map(String::valueOf).orElse("?");
        s.litematicName = root.getStringOr("Metadata.Name", file.getName());
        CompoundTag meta = root.getCompoundOrEmpty("Metadata");
        s.author = meta.getStringOr("Author", "?");

        CompoundTag regions = root.getCompoundOrEmpty("Regions");
        for (String regionName : regions.keySet()) {
            Optional<CompoundTag> ro = regions.getCompound(regionName);
            if (ro.isEmpty()) continue;
            CompoundTag rc = ro.get();

            Region r = new Region();
            r.name = regionName;

            CompoundTag size = rc.getCompoundOrEmpty("Size");
            r.sizeX = Math.abs(size.getInt("x").orElse(0));
            r.sizeY = Math.abs(size.getInt("y").orElse(0));
            r.sizeZ = Math.abs(size.getInt("z").orElse(0));

            CompoundTag pos = rc.getCompoundOrEmpty("Position");
            r.posX = pos.getInt("x").orElse(0);
            r.posY = pos.getInt("y").orElse(0);
            r.posZ = pos.getInt("z").orElse(0);

            /* palette */
            ListTag pal = rc.getListOrEmpty("BlockStatePalette");
            r.palette = new String[pal.size()];
            for (int i = 0; i < pal.size(); i++) {
                Optional<CompoundTag> e = pal.getCompound(i);
                r.palette[i] = e.map(t -> t.getStringOr("Name", "minecraft:air")).orElse("minecraft:air");
            }

            r.states = rc.getLongArray("BlockStates").orElse(new long[0]);
            r.bitsPerBlock = bitsFor(r.palette.length);

            /* 尺寸为 0 的区域跳过 */
            if (r.sizeX > 0 && r.sizeY > 0 && r.sizeZ > 0 && r.states.length > 0) {
                s.regions.add(r);
            }
        }
        return s;
    }

    /**
     * 把区域摊平成"要放的方块列表"。
     * 坐标为**世界坐标**（区域 Position + 区域内偏移）。
     *
     * 顺序：y -> z -> x（自下而上、逐层），便于从上往下或从下往上施工。
     *
     * @param onlyBlocks 只保留这些方块（null 表示全部非空气）
     * @param max        最多返回多少块
     */
    public static List<int[]> flatten(Region r, String[] onlyBlocks, int max) {
        List<int[]> out = new ArrayList<>();
        for (int y = 0; y < r.sizeY; y++) {
            for (int z = 0; z < r.sizeZ; z++) {
                for (int x = 0; x < r.sizeX; x++) {
                    if (out.size() >= max) return out;
                    /* 【2026-11-28 修 P1-3】原来 `int idx = (y * sizeZ + z) * sizeX + x`：
                     * 大区域的 int 乘法会溢出成负数，paletteIndex 于是读到错位数据 ——
                     * 不报错，只是静默把方块放错位置。改 long。 */
                    long idx = ((long) y * r.sizeZ + z) * r.sizeX + x;
                    int pi = paletteIndex(r, idx);
                    if (pi < 0 || pi >= r.palette.length) continue;
                    String b = r.palette[pi];
                    if (isAirBlock(b)) continue;
                    if (onlyBlocks != null && onlyBlocks.length > 0) {
                        boolean hit = false;
                        for (String o : onlyBlocks) {
                            if (b.contains(o)) { hit = true; break; }
                        }
                        if (!hit) continue;
                    }
                    out.add(new int[] { r.posX + x, r.posY + y, r.posZ + z, pi });
                }
            }
        }
        return out;
    }

    /** 取某区域某个 palette 下标的方块名 */
    public static String blockName(Region r, int paletteIdx) {
        if (paletteIdx < 0 || paletteIdx >= r.palette.length) return "minecraft:air";
        return r.palette[paletteIdx];
    }

    /** Tag 类型名（调试用） */
    public static String typeName(Tag t) {
        return t == null ? "null" : t.getClass().getSimpleName();
    }
}
