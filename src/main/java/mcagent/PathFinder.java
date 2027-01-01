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
 * 简易三维 A* 寻路器（给假人用）。
 *
 * 为什么自己不写导航不行：Carpet 的假人只有"朝当前朝向直线走"，
 * 没有任何寻路。要让它自己走到矿洞、爬坡、绕开岩浆，必须有一份
 * 可通行的路径。
 *
 * 通行动作（每步一格）：
 *   走   : 目标格自身可站 + 上方两格空 + 落地不危险
 *   上爬 : 比当前高一格（等同于跳）
 *   下落 : 比当前低 1~3 格（利用重力）
 *
 * **注意：每一动都必然伴随一次水平移动**（水平方向取自 8 个方向，没有 (0,0)），
 * 没有"原地升降"这个动作。启发式的推导依赖这一点。
 *
 * 不挖方块（保守）。需要穿墙时由上层先挖开再重新寻路。
 */
final class PathFinder {

    /** 危险方块（踩上去会受伤/掉下去，一律避开） */
    private static boolean dangerous(BlockState s) {
        String n = String.valueOf(s.getBlock());
        return n.contains("lava") || n.contains("fire") || n.contains("magma")
                || n.contains("cactus") || n.contains("sweet_berry")
                || n.contains("powder_snow") || n.contains("campfire");
    }

    /** 能踩在上面？ */
    private static boolean standable(BlockState s) {
        return !s.isAir() && s.getFluidState().isEmpty() && !dangerous(s);
    }

    /** 可以穿过（不阻挡身体） */
    private static boolean passable(BlockState s) {
        return s.isAir() || !s.getFluidState().isEmpty();
    }

    /**
     * 判断站在 (x,y,z) 是否安全可行。
     * 需要：脚下实心、身体两格可穿、脚下不危险。
     */
    public static boolean canStand(ServerLevel lvl, int x, int y, int z) {
        BlockState below = lvl.getBlockState(new BlockPos(x, y - 1, z));
        if (!standable(below)) return false;
        /*
         * 【2026-12-02 修：把水面当成可走的地面】
         * 旧判据只要求“脚下实心 + 身体两格可穿”，而 passable() 把水也算“可穿”。
         * 于是海底平地全部算可站：A* 会规划一条穿洋路线，假人一路游过去，
         * 到岸时 y 还差 1 格，/walk 却报 arrived —— 从调用方看就是“走过去了”，
         * 实际是泡在水里。现在脚格/头格只要有流体就判不可站，绕水或如实报无路。
         */
        BlockState feet = lvl.getBlockState(new BlockPos(x, y, z));
        BlockState head = lvl.getBlockState(new BlockPos(x, y + 1, z));
        if (!feet.getFluidState().isEmpty() || !head.getFluidState().isEmpty()) return false;
        if (!passable(feet)) return false;
        if (!passable(head)) return false;
        return true;
    }

    /** 目标格的 8 邻域（含对角与上下 1 格）是否全部不可站——用于 A* 前的快速无路判定。 */
    private static boolean isolated(ServerLevel lvl, BlockPos p) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    if (canStand(lvl, p.getX() + dx, p.getY() + dy, p.getZ() + dz)) return false;
                }
            }
        }
        return true;
    }

    /** 邻近危险方块的数量（用于给贴着火/岩浆走的路径加惩罚）。 */
    private static int nearHazard(ServerLevel lvl, int x, int y, int z) {
        int n = 0;
        int[][] d = {{1,0},{-1,0},{0,1},{0,-1}};
        for (int[] h : d) {
            if (dangerous(lvl.getBlockState(new BlockPos(x + h[0], y - 1, z + h[1])))) n++;
            if (dangerous(lvl.getBlockState(new BlockPos(x + h[0], y, z + h[1])))) n++;
            if (dangerous(lvl.getBlockState(new BlockPos(x + h[0], y + 1, z + h[1])))) n++;
        }
        if (dangerous(lvl.getBlockState(new BlockPos(x, y - 1, z)))) n++;
        return n;
    }

    /** 单次寻路的诊断结果：路径、访问节点数、是否撞到节点上限、失败原因。 */
    static final class Result {
        final List<BlockPos> path;
        final int nodesVisited;
        final boolean truncated;
        final String reason;

        Result(List<BlockPos> path, int nodesVisited, boolean truncated, String reason) {
            this.path = path == null ? new ArrayList<>() : path;
            this.nodesVisited = nodesVisited;
            this.truncated = truncated;
            this.reason = reason == null ? "" : reason;
        }

        boolean ok() {
            return !path.isEmpty();
        }
    }

    /** 旧调用签名：只返回路径，保持兼容。 */
    public static List<BlockPos> find(ServerLevel lvl, BlockPos from, BlockPos to, int maxNodes) {
        return findDetailed(lvl, from, to, maxNodes).path;
    }

    /* --------------------------- 代价模型 --------------------------- */

    /** 代价模型已抽到 PathCost（纯逻辑、无 Minecraft 依赖），供离线单测共用同一套公式 */
    public static final double UP_EXTRA_COST = PathCost.UP_EXTRA_COST;
    public static final double MIN_STEP_COST = PathCost.MIN_STEP_COST;

    /**
     * 单步代价。
     *
     * 抽成 public static 是为了让离线实验台（`tools\PathFinderTest.java`）
     * 与实现**用同一套模型**去验证启发式的可采纳性 —— 否则实验台里
     * 复制一份代价公式，两边一旦漂移，"验证通过"就没有意义了。
     *
     * @param diagonal 是否对角移动（代价 1.414 而非 1.0）
     * @param dy       垂直位移（+1 = 上爬，0 = 平走，负数 = 下落，最多 -3）
     */
    public static double stepCost(boolean diagonal, int dy) {
        return PathCost.stepCost(diagonal, dy);
    }

    /**
     * 启发函数。**必须可采纳**（任何情况下都不高估真实剩余代价），
     * 否则 A* 不再保证最优，会给出偏长路径、或在 maxNodes 用完时误报"找不到路"。
     *
     * ── 【2026-10-17 修 U6】────────────────────────────────────────────
     * 原来写的是 `Math.max(dx, dz) + dy * 1.2`。两个问题：
     *
     * 1. 对"目标在下方"是**高估**：下落 1 格只花 0.94、下落 3 格合计 0.82
     *    （每格约 0.273）——**下落比水平走还便宜**，用 1.2/格 估垂直距离必然高估。
     * 2. 即便改成分方向的 `max(dx,dz) + dy*1.8`，**仍然高估**：
     *    因为水平位移和上升可以发生在**同一步**（对角上爬 = 1.414 + 0.8 = 2.214），
     *    而 `max(dx,dz) + dy*1.8` 把那一格的水平代价算了两遍
     *    （dx=dz=dy=1 时它给 1 + 1.8 = 2.8 > 真实 2.214）。
     *
     * 正确的下界（每一步都必然水平移动一格，没有原地升降）：
     *   - 水平：至少 max(dx,dz) 步；每步代价的下限是下落 3 格那种 0.82
     *           → 贡献 ≥ max(dx,dz) × 0.82
     *   - 上升：净上升 dy 格至少需要 dy 次上爬动作，每次**附加** +0.8
     *           → 贡献 ≥ dy × 0.8（只加附加部分，水平那部分已计入上一行，不重复算）
     *   - 目标在下方：下落只会让真实代价更小，这里取 0 仍是不高估的下界
     *
     * 验证方式不是"看代码觉得对"，而是 `tools\PathFinderTest.java`：
     * 用 Dijkstra 在纯逻辑网格上求出**真实最短路**，逐点比较 h ≤ dist。
     */
    public static double heuristic(BlockPos a, BlockPos b) {
        int dx = Math.abs(a.getX() - b.getX());
        int dz = Math.abs(a.getZ() - b.getZ());
        int dy = b.getY() - a.getY();   /* >0 = 目标在上方 */
        return PathCost.heuristic(dx, dz, dy);
    }

    /** 开放表里的一项：位置 + **入队时就固化**的 f 值 */
    private record Node(BlockPos pos, double f) {
    }

    /**
     * 对角线穿角检查：两条正交相邻柱，在身体从 cur.y 移动到 ny 时扫过的
     * **全部高度层**都必须可穿。
     *
     * 为什么不能只查 cur.y / cur.y+1：dy 最大到 -3，那两层与下降后的身体区间
     * 不重叠，等于放行"斜穿实心角"。详见调用处的说明。
     */
    private static boolean cornerClear(ServerLevel lvl, BlockPos cur, int dx, int dz, int ny) {
        int yLo = Math.min(cur.getY(), ny);
        int yHi = Math.max(cur.getY(), ny) + 1;   /* +1：身体占两格高 */
        for (int y = yLo; y <= yHi; y++) {
            int d = y - cur.getY();
            if (!passable(lvl.getBlockState(cur.offset(dx, d, 0)))) return false;
            if (!passable(lvl.getBlockState(cur.offset(0, d, dz)))) return false;
        }
        return true;
    }

    /** 供 PathSmoothing 校验一步直连是否安全：目标可站 + 对角穿角全高度检查 */
    private static boolean segmentSafe(ServerLevel lvl, int x0, int y0, int z0,
                                       int x1, int y1, int z1) {
        if (!canStand(lvl, x1, y1, z1)) return false;
        int dx = Integer.compare(x1, x0), dz = Integer.compare(z1, z0);
        if (dx != 0 && dz != 0 && !cornerClear(lvl, new BlockPos(x0, y0, z0), dx, dz, y1)) return false;
        return true;
    }

    /** 从 (x,y,z) 往下找第一个能站的地面高度，返回 -999 表示找不到 */
    public static int groundBelow(ServerLevel lvl, int x, int y, int z, int minY) {
        for (int yy = y; yy >= minY; yy--) {
            if (canStand(lvl, x, yy, z)) return yy;
            /* 遇到实心就停：说明上方就是可站面 */
            BlockState s = lvl.getBlockState(new BlockPos(x, yy, z));
            if (!passable(s) && standable(s)) {
                if (canStand(lvl, x, yy + 1, z)) return yy + 1;
            }
        }
        return -999;
    }

    /**
     * 寻路。
     *
     * @param maxNodes 搜索节点上限（防止卡死）
     * @return 从起点（不含）到终点的坐标序列；找不到返回空表
     */
    public static Result findDetailed(ServerLevel lvl, BlockPos from, BlockPos to, int maxNodes) {
        List<BlockPos> empty = new ArrayList<>();
        int minY = lvl.getMinY() + 1;
        int maxY = lvl.getMaxY() - 2;

        /* 起点必须可站；不行就先找地面 */
        BlockPos start = from;
        if (!canStand(lvl, start.getX(), start.getY(), start.getZ())) {
            int gy = groundBelow(lvl, start.getX(), start.getY(), start.getZ(), minY);
            if (gy == -999) return new Result(empty, 0, false, "start_no_ground");
            start = new BlockPos(start.getX(), gy, start.getZ());
        }
        /* 终点同理 */
        BlockPos goal = to;
        if (!canStand(lvl, goal.getX(), goal.getY(), goal.getZ())) {
            int gy = groundBelow(lvl, goal.getX(), goal.getY(), goal.getZ(), minY);
            if (gy == -999) return new Result(empty, 0, false, "goal_no_ground");
            goal = new BlockPos(goal.getX(), gy, goal.getZ());
        }

        /*
         * 【2026-12-02】密封盒/孤立格快速失败：
         * 目标邻域没有一个可站时，A* 再展开两万个节点也到不了。
         */
        if (isolated(lvl, goal)) return new Result(empty, 0, false, "goal_isolated");
        if (start.equals(goal)) return new Result(empty, 0, false, "already_there");

        final BlockPos goalF = goal;
        Map<BlockPos, BlockPos> cameFrom = new HashMap<>();
        Map<BlockPos, Double> gScore = new HashMap<>();
        Set<BlockPos> closed = new HashSet<>();
        /* 单次寻路内的可站缓存：同一点会被父节点反复查询，缓存能明显减少方块状态读取 */
        Map<BlockPos, Boolean> standCache = new HashMap<>();

        /*
         * ── 【2026-10-17 修 U6：f 值必须在**入队时**固化】──────────────────
         * 原来的比较器每次比较都去重读 `gScore`：
         *     Comparator.comparingDouble(p -> gScore.getOrDefault(p, 1e9) + heuristic(...))
         * 而节点入队之后 `gScore` 还会被改小（找到更优路径时）——
         * 这等于**在堆内部改变了元素的排序键**，堆不变式被破坏，
         * `poll()` 返回的可能并不是当前最小的节点。A* 因此不再可靠。
         *
         * 现在把 f 值算好存进不可变的 Node。gScore 变小就再入队一个新 Node，
         * 出队时用"陈旧项判定"跳过被取代的旧项。
         *
         * 另外 `closed` 原来只进不出：节点一旦被处理，之后即使发现更优路径
         * 也不再接纳，偏差无法纠正。现在允许**重开**（closed.remove）。
         */
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));

        gScore.put(start, 0.0);
        open.add(new Node(start, heuristic(start, goalF)));
        int nodes = 0;

        /* 8 个水平方向（没有 (0,0)：每一动都必须水平移动一格） */
        final int[][] H = { {1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1} };

        while (!open.isEmpty() && nodes < maxNodes) {
            Node node = open.poll();
            BlockPos cur = node.pos();

            /* 陈旧项：这个位置在本次入队之后又找到了更小的 g，或已被处理过 → 作废 */
            double g = gScore.getOrDefault(cur, 1e9);
            if (node.f() > g + heuristic(cur, goalF) + 1e-9) continue;
            if (closed.contains(cur)) continue;
            closed.add(cur);
            nodes++;

            if (cur.equals(goalF)) {
                /* 回溯成含起点的完整路径，再做保守拉直；返回仍不含起点 */
                List<BlockPos> full = new ArrayList<>();
                full.add(start);
                BlockPos p = cur;
                while (p != null && !p.equals(start)) {
                    full.add(p);
                    p = cameFrom.get(p);
                }
                Collections.reverse(full.subList(1, full.size()));
                List<BlockPos> smoothed = PathSmoothing.smooth(full,
                        (x0, y0, z0, x1, y1, z1) -> segmentSafe(lvl, x0, y0, z0, x1, y1, z1), 8);
                return new Result(new ArrayList<>(smoothed.subList(1, smoothed.size())), nodes, false, "ok");
            }

            double curG = g;

            for (int[] h : H) {
                int dx = h[0], dz = h[1];
                boolean diagonal = dx != 0 && dz != 0;

                for (int dy = 1; dy >= -3; dy--) {
                    int nx = cur.getX() + dx, ny = cur.getY() + dy, nz = cur.getZ() + dz;
                    if (ny < minY || ny > maxY) continue;
                    BlockPos np = new BlockPos(nx, ny, nz);
                    boolean stand = standCache.computeIfAbsent(np, k -> canStand(lvl, nx, ny, nz));
                    if (!stand) continue;

                    /*
                     * 【2026-10-18 修：穿角检查必须覆盖身体实际扫过的高度区间】
                     * 原来这段检查写在 dy 循环**外面**，只测 cur.y 与 cur.y+1 两层。
                     * 而 dy 可以到 -3 —— 斜着下降 3 格时，身体扫过的下面两层
                     * **一格都没检查**，于是"斜穿实心角"被判成可走。
                     * 独立实验台实测：132 例可达地形里 52 例给出的代价低于
                     * 按真实扫过区间严格判定的最优值（最大差 0.74），即在走这些捷径。
                     * 现在按 [min(cur.y,ny), max(cur.y,ny)+1] 逐层检查两条正交柱。
                     */
                    if (diagonal && !cornerClear(lvl, cur, dx, dz, ny)) continue;

                    double ng = curG + stepCost(diagonal, dy) + nearHazard(lvl, nx, ny, nz) * 0.75;

                    if (ng < gScore.getOrDefault(np, 1e9)) {
                        gScore.put(np, ng);
                        cameFrom.put(np, cur);
                        /* 允许重开：更优的路径可以重新处理这个位置 */
                        closed.remove(np);
                        open.add(new Node(np, ng + heuristic(np, goalF)));
                    }
                }
            }
        }
        if (nodes >= maxNodes && !open.isEmpty()) {
            return new Result(empty, nodes, true, "node_limit");
        }
        return new Result(empty, nodes, false, "no_path");
    }
}
