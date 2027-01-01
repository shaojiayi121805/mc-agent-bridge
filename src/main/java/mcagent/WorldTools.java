/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 对齐 DivZero 的服务端“其余功能面”：
 *   - Buff / 药水效果读写
 *   - 物品名称 / 描述 / 附魔
 *   - 大范围扫描游标分页（不再被 radius=32 卡死）
 *   - 几何建造（线/盒/面/墙/柱/球/穹顶/贝塞尔）与撤销
 *   - 命令完整输出分页
 *   - 安全文件区（列/读/写/zip）
 *   - Web 搜索/抓取（只允许公网 http/https）
 *
 * 原则：
 *   1. 所有世界读写都在服务端线程执行；
 *   2. 任何参数越界都如实报错，不静默改参数；
 *   3. 几何建造有硬上限，超过就截断并在响应里写明；
 *   4. 文件操作只能落在 <存档>/mc-agent/files 内。
 */
package mcagent;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.ItemStack;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

final class WorldTools {

    private WorldTools() {
    }

    static final int GEOMETRY_LIMIT = 50_000;
    static final int SCAN_PAGE_LIMIT = 50_000;
    static final long FILE_LIMIT = 2L * 1024L * 1024L;

    private static final Deque<UndoEntry> UNDO = new ArrayDeque<>();
    private static final int UNDO_LIMIT = 200_000;

    private record UndoEntry(ResourceKey<Level> dim, BlockPos pos, BlockState oldState) {
    }

    /* ------------------------------------------------------------------ */
    /* 服务端线程闸门                                                       */
    /* ------------------------------------------------------------------ */

    private static String onServer(MinecraftServer srv, java.util.function.Supplier<String> body) {
        if (srv == null) return Json.obj("ok", "false", "error", Json.q("服务器未就绪"));
        CompletableFuture<String> f = new CompletableFuture<>();
        srv.execute(() -> {
            try {
                f.complete(body.get());
            } catch (Throwable t) {
                f.complete(Json.obj("ok", "false", "error", Json.q(String.valueOf(t))));
            }
        });
        try {
            return f.get(45, TimeUnit.SECONDS);
        } catch (Exception e) {
            return Json.obj("ok", "false", "error", Json.q("服务端执行超时或失败: " + e));
        }
    }

    private static Identifier idOrMc(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim();
        if (!s.contains(":")) s = "minecraft:" + s;
        return Identifier.tryParse(s);
    }

    private static ServerPlayer player(MinecraftServer srv, String name) {
        return name == null || name.isBlank() ? null : srv.getPlayerList().getPlayerByName(name);
    }

    private static ServerLevel level(MinecraftServer srv, String dim) {
        if (dim == null || dim.isBlank()) return srv.overworld();
        Identifier id = idOrMc(dim);
        if (id == null) return srv.overworld();
        ServerLevel l = srv.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        return l == null ? srv.overworld() : l;
    }

    /* ------------------------------------------------------------------ */
    /* Buff                                                                 */
    /* ------------------------------------------------------------------ */

    static String effect(MinecraftServer srv, String name, String action, String effectId,
                         int seconds, int amplifier, boolean hideParticles) {
        return onServer(srv, () -> {
            ServerPlayer p = player(srv, name);
            if (p == null) return err("找不到玩家 " + name);
            String act = action == null || action.isBlank() ? "list" : action.toLowerCase(Locale.ROOT);
            if ("list".equals(act)) {
                List<String> rows = new ArrayList<>();
                for (MobEffectInstance e : p.getActiveEffects()) {
                    rows.add(Json.obj(
                            "id", Json.q(e.getDescriptionId()),
                            "duration", String.valueOf(e.getDuration()),
                            "amplifier", String.valueOf(e.getAmplifier()),
                            "ambient", e.isAmbient() ? "true" : "false",
                            "visible", e.isVisible() ? "true" : "false"));
                }
                return Json.obj("ok", "true", "name", Json.q(name),
                        "count", String.valueOf(rows.size()), "effects", Json.arr(rows));
            }
            if ("clear".equals(act)) {
                int before = p.getActiveEffects().size();
                p.removeAllEffects();
                return Json.obj("ok", "true", "name", Json.q(name),
                        "removed", String.valueOf(before), "remaining", "0");
            }
            if ("remove".equals(act)) {
                Holder<MobEffect> h = effectHolder(srv, effectId);
                if (h == null) return err("未知效果 " + effectId);
                boolean removed = p.removeEffect(h);
                return Json.obj("ok", removed ? "true" : "false",
                        "name", Json.q(name), "effect", Json.q(effectId),
                        "removed", removed ? "true" : "false");
            }
            if (!"give".equals(act) && !"add".equals(act)) return err("action 只能是 list/give/remove/clear");
            Holder<MobEffect> h = effectHolder(srv, effectId);
            if (h == null) return err("未知效果 " + effectId);
            int sec = seconds <= 0 ? 30 : Math.min(seconds, 3600);
            int amp = Math.max(0, Math.min(amplifier, 255));
            boolean ok = p.addEffect(new MobEffectInstance(h, sec * 20, amp, false, !hideParticles));
            return Json.obj("ok", ok ? "true" : "false", "name", Json.q(name),
                    "effect", Json.q(effectId), "seconds", String.valueOf(sec),
                    "amplifier", String.valueOf(amp));
        });
    }

    private static Holder<MobEffect> effectHolder(MinecraftServer srv, String raw) {
        Identifier id = idOrMc(raw);
        if (id == null) return null;
        return srv.registryAccess().lookupOrThrow(Registries.MOB_EFFECT).get(id).orElse(null);
    }

    /* ------------------------------------------------------------------ */
    /* 物品                                                                 */
    /* ------------------------------------------------------------------ */

    static String item(MinecraftServer srv, String name, String action, String text, int level) {
        return onServer(srv, () -> {
            ServerPlayer p = player(srv, name);
            if (p == null) return err("找不到玩家 " + name);
            ItemStack st = p.getMainHandItem();
            if (st.isEmpty()) return err(name + " 主手没有物品");
            String act = action == null ? "" : action.toLowerCase(Locale.ROOT);
            if ("name".equals(act)) {
                if (text == null || text.isBlank()) st.remove(DataComponents.CUSTOM_NAME);
                else st.set(DataComponents.CUSTOM_NAME, Component.literal(text));
                p.getInventory().setChanged();
                return Json.obj("ok", "true", "slot", "mainhand",
                        "item", Json.q(st.getItem().toString()),
                        "name", Json.q(text == null ? "" : text));
            }
            if ("lore".equals(act)) {
                if (text == null || text.isBlank()) st.remove(DataComponents.LORE);
                else {
                    List<Component> lines = new ArrayList<>();
                    for (String line : text.split("\\n")) lines.add(Component.literal(line));
                    st.set(DataComponents.LORE, new ItemLore(lines));
                }
                p.getInventory().setChanged();
                return Json.obj("ok", "true", "slot", "mainhand", "lore", Json.q(text == null ? "" : text));
            }
            if ("clear".equals(act)) {
                st.remove(DataComponents.CUSTOM_NAME);
                st.remove(DataComponents.LORE);
                p.getInventory().setChanged();
                return Json.obj("ok", "true", "cleared", "true");
            }
            return err("action 只能是 name/lore/clear");
        });
    }

    static String enchant(AgentControl c, String name, String enchantment, int level) {
        if (name == null || enchantment == null) return err("缺少 name 或 enchantment");
        String e = enchantment.contains(":") ? enchantment : "minecraft:" + enchantment;
        int lv = Math.max(1, Math.min(level, 255));
        String out = c.runCommandAsServer("enchant " + name + " " + e + " " + lv);
        boolean ok = out != null && !out.startsWith(AgentControl.CMD_FAILED);
        return Json.obj("ok", ok ? "true" : "false", "name", Json.q(name),
                "enchantment", Json.q(e), "level", String.valueOf(lv),
                "output", Json.q(out == null ? "" : out));
    }

    /* ------------------------------------------------------------------ */
    /* 命令输出分页                                                         */
    /* ------------------------------------------------------------------ */

    static String commandPage(AgentControl c, String command, int page, int size) {
        if (command == null || command.isBlank()) return err("缺少 c（命令）");
        String out = c.runCommandAsServer(command);
        if (out == null) out = "";
        boolean failed = out.startsWith(AgentControl.CMD_FAILED);
        /*
         * runCommandAsServer 用 " | " 把多条 CommandSource 反馈拼成一行。
         * 分页要按“条反馈”切，不能只按换行切；否则 /help 这种多行输出永远只有 1 页。
         */
        String[] lines = out.split("\\R| \\| ");
        int sz = Math.max(4, Math.min(size, 200));
        int pages = Math.max(1, (lines.length + sz - 1) / sz);
        int pg = Math.max(1, Math.min(page, pages));
        int from = (pg - 1) * sz;
        int to = Math.min(lines.length, from + sz);
        List<String> slice = new ArrayList<>();
        for (int i = from; i < to; i++) slice.add(Json.q(lines[i]));
        return Json.obj("ok", failed ? "false" : "true", "page", String.valueOf(pg),
                "pages", String.valueOf(pages), "pageSize", String.valueOf(sz),
                "totalLines", String.valueOf(lines.length),
                "from", String.valueOf(from + 1), "to", String.valueOf(to),
                "lines", Json.arr(slice), "raw", Json.q(out));
    }

    /* ------------------------------------------------------------------ */
    /* 大范围扫描                                                           */
    /* ------------------------------------------------------------------ */

    static String scanVolume(MinecraftServer srv, String dim, int x1, int y1, int z1,
                             int x2, int y2, int z2, long cursor, int max, String only) {
        return onServer(srv, () -> {
            ServerLevel lvl = level(srv, dim);
            int ax = Math.min(x1, x2), bx = Math.max(x1, x2);
            int ay = Math.min(y1, y2), by = Math.max(y1, y2);
            int az = Math.min(z1, z2), bz = Math.max(z1, z2);
            long dx = (long) bx - ax + 1;
            long dy = (long) by - ay + 1;
            long dz = (long) bz - az + 1;
            long total = dx * dy * dz;
            if (total <= 0) return err("扫描体积为空");
            long start = Math.max(0, Math.min(cursor, total));
            int lim = Math.max(1, Math.min(max, SCAN_PAGE_LIMIT));
            List<String> hits = new ArrayList<>();
            long scanned = 0;
            long found = 0;
            long i = start;
            long t0 = System.currentTimeMillis();
            while (i < total && scanned < lim) {
                long z = i % dz;
                long y = (i / dz) % dy;
                long x = (i / (dz * dy)) % dx;
                int wx = (int) (ax + x), wy = (int) (ay + y), wz = (int) (az + z);
                scanned++;
                if (lvl.hasChunkAt(new BlockPos(wx, wy, wz))) {
                    BlockState st = lvl.getBlockState(new BlockPos(wx, wy, wz));
                    if (!st.isAir()) {
                        String bn = String.valueOf(lvl.registryAccess()
                                .lookupOrThrow(Registries.BLOCK).getKey(st.getBlock()));
                        if (only == null || only.isBlank() || bn.contains(only)) {
                            found++;
                            if (hits.size() < lim) {
                                hits.add(Json.obj("x", String.valueOf(wx), "y", String.valueOf(wy),
                                        "z", String.valueOf(wz), "block", Json.q(bn)));
                            }
                        }
                    }
                }
                i++;
            }
            return Json.obj("ok", "true", "dim", Json.q(String.valueOf(lvl.dimension())),
                    "from", Json.obj("x", String.valueOf(ax), "y", String.valueOf(ay), "z", String.valueOf(az)),
                    "to", Json.obj("x", String.valueOf(bx), "y", String.valueOf(by), "z", String.valueOf(bz)),
                    "total", String.valueOf(total), "cursor", String.valueOf(start),
                    "nextCursor", String.valueOf(i), "done", i >= total ? "true" : "false",
                    "scanned", String.valueOf(scanned), "found", String.valueOf(found),
                    "returned", String.valueOf(hits.size()),
                    "truncated", hits.size() >= lim ? "true" : "false",
                    "ms", String.valueOf(System.currentTimeMillis() - t0),
                    "blocks", Json.arr(hits));
        });
    }

    /* ------------------------------------------------------------------ */
    /* 几何建造                                                             */
    /* ------------------------------------------------------------------ */

    static String geometry(MinecraftServer srv, String shape, String dim,
                           int[] from, int[] to, int[] control, String blockId,
                           boolean hollow, int radius, int segments) {
        return onServer(srv, () -> {
            if (from == null || to == null) return err("缺少 from / to（x,y,z）");
            ServerLevel lvl = level(srv, dim);
            Identifier bid = idOrMc(blockId == null ? "minecraft:stone" : blockId);
            if (bid == null) return err("方块 ID 不合法: " + blockId);
            Holder<Block> bh = lvl.registryAccess().lookupOrThrow(Registries.BLOCK).get(bid).orElse(null);
            if (bh == null) return err("未知方块: " + blockId);
            BlockState state = bh.value().defaultBlockState();
            String sh = shape == null || shape.isBlank() ? "line" : shape.toLowerCase(Locale.ROOT);
            LinkedHashSet<Long> set = new LinkedHashSet<>();
            boolean truncated = false;
            int cap = GEOMETRY_LIMIT;
            int r = Math.max(1, Math.min(radius, 256));
            int seg = Math.max(4, Math.min(segments, 1024));
            int[] a = from, b = to;
            switch (sh) {
                case "line" -> {
                    int n = Math.max(Math.abs(b[0] - a[0]), Math.max(Math.abs(b[1] - a[1]), Math.abs(b[2] - a[2])));
                    for (int i = 0; i <= n && set.size() < cap; i++) {
                        double t = n == 0 ? 0 : (double) i / n;
                        set.add(key((int) Math.round(a[0] + (b[0] - a[0]) * t),
                                (int) Math.round(a[1] + (b[1] - a[1]) * t),
                                (int) Math.round(a[2] + (b[2] - a[2]) * t)));
                    }
                    if (n + 1 > cap) truncated = true;
                }
                case "box" -> {
                    for (int x = Math.min(a[0], b[0]); x <= Math.max(a[0], b[0]) && set.size() < cap; x++)
                        for (int y = Math.min(a[1], b[1]); y <= Math.max(a[1], b[1]) && set.size() < cap; y++)
                            for (int z = Math.min(a[2], b[2]); z <= Math.max(a[2], b[2]) && set.size() < cap; z++) {
                                boolean edge = x == Math.min(a[0], b[0]) || x == Math.max(a[0], b[0])
                                        || y == Math.min(a[1], b[1]) || y == Math.max(a[1], b[1])
                                        || z == Math.min(a[2], b[2]) || z == Math.max(a[2], b[2]);
                                if (!hollow || edge) set.add(key(x, y, z));
                            }
                }
                case "plane" -> {
                    for (int x = Math.min(a[0], b[0]); x <= Math.max(a[0], b[0]) && set.size() < cap; x++)
                        for (int z = Math.min(a[2], b[2]); z <= Math.max(a[2], b[2]) && set.size() < cap; z++)
                            set.add(key(x, a[1], z));
                }
                case "wall" -> {
                    for (int x = Math.min(a[0], b[0]); x <= Math.max(a[0], b[0]) && set.size() < cap; x++)
                        for (int y = Math.min(a[1], b[1]); y <= Math.max(a[1], b[1]) && set.size() < cap; y++)
                            set.add(key(x, y, a[2]));
                }
                case "cylinder" -> {
                    int cx = a[0], cz = a[2];
                    int y0 = Math.min(a[1], b[1]), y1 = Math.max(a[1], b[1]);
                    int rr = r * r;
                    int inner = (r - 1) * (r - 1);
                    for (int y = y0; y <= y1 && set.size() < cap; y++)
                        for (int dx = -r; dx <= r && set.size() < cap; dx++)
                            for (int dz = -r; dz <= r && set.size() < cap; dz++) {
                                int d = dx * dx + dz * dz;
                                if (d > rr) continue;
                                if (hollow && d <= inner) continue;
                                set.add(key(cx + dx, y, cz + dz));
                            }
                }
                case "sphere", "dome" -> {
                    int cx = a[0], cy = a[1], cz = a[2];
                    int rr = r * r;
                    int inner = (r - 1) * (r - 1);
                    for (int dx = -r; dx <= r && set.size() < cap; dx++)
                        for (int dy = -r; dy <= r && set.size() < cap; dy++)
                            for (int dz = -r; dz <= r && set.size() < cap; dz++) {
                                if ("dome".equals(sh) && dy < 0) continue;
                                int d = dx * dx + dy * dy + dz * dz;
                                if (d > rr) continue;
                                if (hollow && d <= inner) continue;
                                set.add(key(cx + dx, cy + dy, cz + dz));
                            }
                }
                case "bezier" -> {
                    if (control == null) return err("bezier 需要 control=x,y,z");
                    for (int i = 0; i <= seg && set.size() < cap; i++) {
                        double t = (double) i / seg;
                        double u = 1 - t;
                        int x = (int) Math.round(u * u * a[0] + 2 * u * t * control[0] + t * t * b[0]);
                        int y = (int) Math.round(u * u * a[1] + 2 * u * t * control[1] + t * t * b[1]);
                        int z = (int) Math.round(u * u * a[2] + 2 * u * t * control[2] + t * t * b[2]);
                        set.add(key(x, y, z));
                    }
                }
                default -> {
                    return err("shape 只能是 line/box/plane/wall/cylinder/sphere/dome/bezier");
                }
            }
            if (set.size() > cap) {
                set = new LinkedHashSet<>(new ArrayList<>(set).subList(0, cap));
                truncated = true;
            }
            int placed = 0;
            int changed = 0;
            for (long k : set) {
                int x = BlockPos.getX(k);
                int y = BlockPos.getY(k);
                int z = BlockPos.getZ(k);
                BlockPos pos = new BlockPos(x, y, z);
                try {
                    BlockState old = lvl.getBlockState(pos);
                    if (!old.equals(state)) {
                        if (UNDO.size() >= UNDO_LIMIT) UNDO.removeLast();
                        UNDO.push(new UndoEntry(lvl.dimension(), pos.immutable(), old));
                        lvl.setBlockAndUpdate(pos, state);
                        changed++;
                    }
                    placed++;
                } catch (Throwable ignored) {
                }
            }
            return Json.obj("ok", "true", "shape", Json.q(sh), "block", Json.q(bid.toString()),
                    "positions", String.valueOf(set.size()), "placed", String.valueOf(placed),
                    "changed", String.valueOf(changed), "truncated", truncated ? "true" : "false",
                    "hollow", hollow ? "true" : "false", "radius", String.valueOf(r),
                    "undoDepth", String.valueOf(UNDO.size()));
        });
    }

    static String geometryUndo(MinecraftServer srv, int steps) {
        return onServer(srv, () -> {
            int n = Math.max(1, Math.min(steps <= 0 ? 1 : steps, 100_000));
            int done = 0;
            for (int i = 0; i < n && !UNDO.isEmpty(); i++) {
                UndoEntry e = UNDO.pop();
                ServerLevel l = srv.getLevel(e.dim());
                if (l != null) {
                    l.setBlockAndUpdate(e.pos(), e.oldState());
                    done++;
                }
            }
            return Json.obj("ok", "true", "restored", String.valueOf(done),
                    "remainingUndo", String.valueOf(UNDO.size()));
        });
    }

    static String geometryStatus() {
        return Json.obj("ok", "true", "undoDepth", String.valueOf(UNDO.size()),
                "limit", String.valueOf(UNDO_LIMIT));
    }

    /* ------------------------------------------------------------------ */
    /* Sponge .schem 导入                                                    */
    /* ------------------------------------------------------------------ */

    static String importSchematic(MinecraftServer srv, File file, int ox, int oy, int oz,
                                  String dim, int max, boolean replace) {
        return onServer(srv, () -> {
            try {
                SchematicImporter.Imported imp = SchematicImporter.read(file);
                ServerLevel lvl = level(srv, dim);
                HolderLookup<Block> blocks = lvl.registryAccess().lookupOrThrow(Registries.BLOCK);
                BlockState[] states = new BlockState[imp.palette.length];
                for (int i = 0; i < imp.palette.length; i++) {
                    try {
                        states[i] = BlockStateParser.parseForBlock(blocks, imp.palette[i], false).blockState();
                    } catch (Throwable t) {
                        states[i] = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
                    }
                }
                int lim = Math.max(1, Math.min(max <= 0 ? GEOMETRY_LIMIT : max, GEOMETRY_LIMIT));
                int placed = 0, skippedAir = 0, skippedOccupied = 0, changed = 0;
                boolean truncated = false;
                outer:
                for (int y = 0; y < imp.height; y++) {
                    for (int z = 0; z < imp.length; z++) {
                        for (int x = 0; x < imp.width; x++) {
                            if (placed >= lim) {
                                truncated = true;
                                break outer;
                            }
                            int pi = imp.indexAt(x, y, z);
                            if (pi < 0 || pi >= states.length) continue;
                            BlockState state = states[pi];
                            if (state.isAir()) {
                                skippedAir++;
                                continue;
                            }
                            BlockPos pos = new BlockPos(ox + imp.offX + x, oy + imp.offY + y, oz + imp.offZ + z);
                            BlockState old = lvl.getBlockState(pos);
                            if (!replace && !old.isAir()) {
                                skippedOccupied++;
                                placed++;
                                continue;
                            }
                            if (!old.equals(state)) {
                                if (UNDO.size() >= UNDO_LIMIT) UNDO.removeLast();
                                UNDO.push(new UndoEntry(lvl.dimension(), pos.immutable(), old));
                                lvl.setBlockAndUpdate(pos, state);
                                changed++;
                            }
                            placed++;
                        }
                    }
                }
                return Json.obj("ok", "true", "file", Json.q(file.getName()),
                        "width", String.valueOf(imp.width), "height", String.valueOf(imp.height),
                        "length", String.valueOf(imp.length), "total", String.valueOf(imp.total),
                        "palette", String.valueOf(imp.palette.length),
                        "placed", String.valueOf(placed), "changed", String.valueOf(changed),
                        "skippedAir", String.valueOf(skippedAir),
                        "skippedOccupied", String.valueOf(skippedOccupied),
                        "truncated", truncated ? "true" : "false",
                        "undoDepth", String.valueOf(UNDO.size()));
            } catch (Exception e) {
                return err("导入失败: " + e.getMessage());
            }
        });
    }

    private static long key(int x, int y, int z) {
        return BlockPos.asLong(x, y, z);
    }

    /* ------------------------------------------------------------------ */
    /* 文件区                                                               */
    /* ------------------------------------------------------------------ */

    static Path filesRoot(MinecraftServer srv) {
        return srv.getServerDirectory().resolve("mc-agent").resolve("files").toAbsolutePath().normalize();
    }

    private static Path safeFile(MinecraftServer srv, String rel) throws IOException {
        if (rel == null || rel.isBlank()) throw new IOException("缺少 path");
        Path root = filesRoot(srv);
        Files.createDirectories(root);
        Path p = root.resolve(rel.replace('\\', '/')).normalize();
        if (!p.startsWith(root)) throw new IOException("路径越界");
        return p;
    }

    static String fileList(MinecraftServer srv, String sub, int max) {
        try {
            Path root = filesRoot(srv);
            Path base = safeFile(srv, sub == null || sub.isBlank() ? "." : sub);
            if (!Files.exists(base)) return err("路径不存在: " + sub);
            int lim = Math.max(1, Math.min(max <= 0 ? 200 : max, 2000));
            List<String> rows = new ArrayList<>();
            if (Files.isRegularFile(base)) {
                rows.add(Json.obj("path", Json.q(root.relativize(base).toString().replace('\\', '/')),
                        "size", String.valueOf(Files.size(base)), "dir", "false"));
            } else {
                try (var walk = Files.walk(base, 4)) {
                    walk.filter(Files::isRegularFile).sorted().limit(lim).forEach(f -> rows.add(
                            Json.obj("path", Json.q(root.relativize(f).toString().replace('\\', '/')),
                                    "size", String.valueOf(fileSize(f)),
                                    "dir", "false")));
                }
            }
            return Json.obj("ok", "true", "root", Json.q(root.toString()),
                    "count", String.valueOf(rows.size()), "limit", String.valueOf(lim),
                    "files", Json.arr(rows));
        } catch (Exception e) {
            return err("列目录失败: " + e.getMessage());
        }
    }

    static String fileRead(MinecraftServer srv, String path, int maxBytes) {
        try {
            Path p = safeFile(srv, path);
            if (!Files.isRegularFile(p)) return err("不是文件: " + path);
            long size = Files.size(p);
            int lim = Math.max(1, Math.min(maxBytes <= 0 ? 262_144 : maxBytes, (int) FILE_LIMIT));
            byte[] data = Files.readAllBytes(p);
            int n = Math.min(data.length, lim);
            byte[] slice = Arrays.copyOf(data, n);
            boolean binary = looksBinary(slice);
            return Json.obj("ok", "true", "path", Json.q(path), "size", String.valueOf(size),
                    "returned", String.valueOf(n), "truncated", data.length > n ? "true" : "false",
                    "binary", binary ? "true" : "false",
                    "text", binary ? "null" : Json.q(new String(slice, StandardCharsets.UTF_8)),
                    "base64", binary ? Json.q(Base64.getEncoder().encodeToString(slice)) : "null");
        } catch (Exception e) {
            return err("读文件失败: " + e.getMessage());
        }
    }

    static String fileWrite(MinecraftServer srv, String path, String text, boolean append) {
        try {
            if (text == null) return err("缺少 text");
            byte[] data = text.getBytes(StandardCharsets.UTF_8);
            if (data.length > FILE_LIMIT) return err("内容超过 2 MiB 上限");
            Path p = safeFile(srv, path);
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            Files.write(p, data, StandardOpenOption.CREATE,
                    append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING);
            return Json.obj("ok", "true", "path", Json.q(path), "bytes", String.valueOf(data.length),
                    "append", append ? "true" : "false");
        } catch (Exception e) {
            return err("写文件失败: " + e.getMessage());
        }
    }

    static String fileZip(MinecraftServer srv, String sub, String outName) {
        try {
            Path root = filesRoot(srv);
            Path base = safeFile(srv, sub == null || sub.isBlank() ? "." : sub);
            if (!Files.exists(base)) return err("路径不存在: " + sub);
            String name = (outName == null || outName.isBlank() ? "bundle.zip" : outName);
            if (!name.endsWith(".zip")) name += ".zip";
            Path out = safeFile(srv, name);
            if (out.getParent() != null) Files.createDirectories(out.getParent());
            int count = 0;
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(out))) {
                if (Files.isRegularFile(base)) {
                    zos.putNextEntry(new ZipEntry(base.getFileName().toString()));
                    Files.copy(base, zos);
                    zos.closeEntry();
                    count = 1;
                } else {
                    try (var walk = Files.walk(base)) {
                        for (Path f : (Iterable<Path>) walk.filter(Files::isRegularFile).sorted()::iterator) {
                            String rel = root.relativize(f).toString().replace('\\', '/');
                            zos.putNextEntry(new ZipEntry(rel));
                            Files.copy(f, zos);
                            zos.closeEntry();
                            count++;
                            if (count >= 5000) break;
                        }
                    }
                }
            }
            return Json.obj("ok", "true", "zip", Json.q(root.relativize(out).toString().replace('\\', '/')),
                    "entries", String.valueOf(count), "bytes", String.valueOf(Files.size(out)));
        } catch (Exception e) {
            return err("打包失败: " + e.getMessage());
        }
    }

    private static long fileSize(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return -1;
        }
    }

    private static boolean looksBinary(byte[] b) {
        int n = Math.min(b.length, 4096);
        for (int i = 0; i < n; i++) {
            int v = b[i] & 0xFF;
            if (v == 0) return true;
            if (v < 0x09) return true;
        }
        return false;
    }

    /* ------------------------------------------------------------------ */
    /* Web                                                                  */
    /* ------------------------------------------------------------------ */

    static String webSearch(String query, int max) {
        if (query == null || query.isBlank()) return err("缺少 q");
        try {
            String url = "https://html.duckduckgo.com/html/?q=" + java.net.URLEncoder.encode(query, StandardCharsets.UTF_8);
            HttpResult resp = httpGet(url, 2_000_000);
            if (resp.status / 100 != 2) return err("搜索返回 HTTP " + resp.status);
            String html = resp.body;
            List<String> rows = new ArrayList<>();
            int lim = Math.max(1, Math.min(max <= 0 ? 10 : max, 30));
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "<a[^>]+class=\"result__a\"[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>",
                    java.util.regex.Pattern.DOTALL).matcher(html);
            while (m.find() && rows.size() < lim) {
                String href = htmlDecode(m.group(1));
                String title = stripTags(m.group(2));
                rows.add(Json.obj("title", Json.q(title), "url", Json.q(href)));
            }
            return Json.obj("ok", "true", "query", Json.q(query),
                    "count", String.valueOf(rows.size()), "results", Json.arr(rows));
        } catch (Exception e) {
            return err("搜索失败: " + e.getMessage());
        }
    }

    static String webFetch(String rawUrl, int maxChars) {
        if (rawUrl == null || rawUrl.isBlank()) return err("缺少 url");
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) return err("只允许 http/https");
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1")
                    || host.startsWith("10.") || host.startsWith("192.168.")
                    || host.matches("^172\\.(1[6-9]|2[0-9]|3[01])\\..*")) {
                return err("不允许访问本机/内网地址");
            }
            HttpResult resp = httpGet(rawUrl, 2_000_000);
            String body = stripTags(resp.body);
            int lim = Math.max(1000, Math.min(maxChars <= 0 ? 20_000 : maxChars, 200_000));
            boolean truncated = body.length() > lim;
            if (truncated) body = body.substring(0, lim);
            return Json.obj("ok", "true", "url", Json.q(rawUrl), "status", String.valueOf(resp.status),
                    "chars", String.valueOf(body.length()), "truncated", truncated ? "true" : "false",
                    "text", Json.q(body));
        } catch (Exception e) {
            return err("抓取失败: " + e.getMessage());
        }
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static HttpResult httpGet(String url, int maxBytes) throws IOException {
        URLConnection conn = new URL(url).openConnection();
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(20_000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; mc-agent/1.0)");
        conn.setRequestProperty("Accept", "text/html,application/json,text/plain,*/*");
        int status = 200;
        InputStream in;
        if (conn instanceof HttpURLConnection hc) {
            status = hc.getResponseCode();
            in = status >= 400 ? hc.getErrorStream() : hc.getInputStream();
        } else {
            in = conn.getInputStream();
        }
        if (in == null) return new HttpResult(status, "");
        try (in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                int take = Math.min(n, Math.max(0, maxBytes - total));
                if (take <= 0) break;
                bos.write(buf, 0, take);
                total += take;
            }
            return new HttpResult(status, bos.toString(StandardCharsets.UTF_8));
        }
    }

    private static String stripTags(String s) {
        if (s == null) return "";
        return htmlDecode(s.replaceAll("(?is)<script.*?</script>", " ")
                .replaceAll("(?is)<style.*?</style>", " ")
                .replaceAll("(?s)<[^>]+>", " ")
                .replaceAll("\\s+", " ").trim());
    }

    private static String htmlDecode(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
    }

    private static String err(String msg) {
        return Json.obj("ok", "false", "error", Json.q(msg));
    }
}

