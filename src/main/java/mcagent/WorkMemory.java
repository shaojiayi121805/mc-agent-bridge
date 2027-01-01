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
 * 工作记忆：记住"东西在哪、盖到哪了"。
 *
 * 为什么需要：技术向存档里材料散落在几十上百个箱子里，
 * 每次重新找一遍既慢又容易出错。把发现过的容器和关键坐标记下来，
 * 下次直接查表。
 *
 * 落盘位置：<游戏目录>/mc-agent/memory.nbt
 * 格式：NBT（用游戏自带 NbtIo，不引第三方库）
 *
 * 线程安全：外部（HTTP 线程）读，服务器主线程写，所以整体加锁。
 */
final class WorkMemory {

    public static final class Chest {
        public int x, y, z;
        public String dim = "minecraft:overworld";
        /** 物品 id -> 数量 */
        public final Map<String, Integer> items = new LinkedHashMap<>();
        public long seenAt;

        public String key() {
            return dim + "@" + x + "," + y + "," + z;
        }
    }

    public static final class Marker {
        public int x, y, z;
        public String dim = "minecraft:overworld";
        public String kind = "misc";     /* chest / station / home / furnace / quarry ... */
        public String note = "";

        public String key() {
            return kind + ":" + dim + "@" + x + "," + y + "," + z;
        }
    }

    private final Object lock = new Object();
    private final Map<String, Chest> chests = new LinkedHashMap<>();
    private final Map<String, Marker> markers = new LinkedHashMap<>();
    private final Map<String, String> notes = new LinkedHashMap<>();
    private File file;

    /** 绑定落盘路径并载入 */
    public void bind(File gameDir) {
        synchronized (lock) {
            File dir = new File(gameDir, "mc-agent");
            if (!dir.exists()) dir.mkdirs();
            this.file = new File(dir, "memory.nbt");
            load();
        }
    }

    public File file() {
        return file;
    }

    /* ------------------------------- 容器 ------------------------------- */

    public void rememberChest(String dim, int x, int y, int z, Map<String, Integer> items) {
        synchronized (lock) {
            Chest c = new Chest();
            c.dim = dim;
            c.x = x; c.y = y; c.z = z;
            c.items.clear();
            c.items.putAll(items);
            c.seenAt = System.currentTimeMillis();
            chests.put(c.key(), c);
        }
    }

    public Chest chestAt(String dim, int x, int y, int z) {
        synchronized (lock) {
            return chests.get(dim + "@" + x + "," + y + "," + z);
        }
    }

    /**
     * 在所有记住的箱子里找某个物品，返回按"距离 from 最近"排好序的列表。
     * @param fromX/fromY/fromZ 参考点（通常是假人当前位置）
     */
    public List<Chest> findItem(String itemId, double fromX, double fromY, double fromZ, String dim) {
        List<Chest> hit = new ArrayList<>();
        /*
         * 【2026-12-02 修：短名永远查不到】
         * 索引里的键是完整 id（minecraft:diamond），旧实现直接 c.items.get(itemId)，
         * 于是 /find?item=diamond、/find?item=iron_ingot 全部 0 命中 —— 接口看着正常，
         * 实际只有写全 minecraft:xxx 才有效。现在先精确、再按子串兜底，
         * 与 /take、/dropout 的匹配口径一致。
         */
        String want = itemId == null ? "" : itemId.trim();
        String full = want.contains(":") ? want : "minecraft:" + want;
        synchronized (lock) {
            for (Chest c : chests.values()) {
                if (dim != null && !dim.isEmpty() && !c.dim.equals(dim)) continue;
                int n = 0;
                if (c.items.containsKey(full)) {
                    n = c.items.getOrDefault(full, 0);
                } else if (!want.isEmpty()) {
                    for (Map.Entry<String, Integer> e : c.items.entrySet()) {
                        if (e.getKey().contains(want)) { n += e.getValue(); }
                    }
                }
                if (n <= 0) continue;
                hit.add(c);
            }
        }
        hit.sort((a, b) -> Double.compare(
                dist2(a, fromX, fromY, fromZ), dist2(b, fromX, fromY, fromZ)));
        return hit;
    }

    private static double dist2(Chest c, double x, double y, double z) {
        double dx = c.x + 0.5 - x, dy = c.y + 0.5 - y, dz = c.z + 0.5 - z;
        return dx * dx + dy * dy + dz * dz;
    }

    public List<Chest> allChests() {
        synchronized (lock) {
            return new ArrayList<>(chests.values());
        }
    }

    public void forgetChest(String key) {
        synchronized (lock) {
            chests.remove(key);
        }
    }

    /* ------------------------------- 标记 ------------------------------- */

    public void mark(String kind, String dim, int x, int y, int z, String note) {
        synchronized (lock) {
            Marker m = new Marker();
            m.kind = kind; m.dim = dim; m.x = x; m.y = y; m.z = z;
            m.note = note == null ? "" : note;
            markers.put(m.key(), m);
        }
    }

    public List<Marker> markers(String kind) {
        List<Marker> out = new ArrayList<>();
        synchronized (lock) {
            for (Marker m : markers.values()) {
                if (kind == null || kind.isEmpty() || m.kind.equals(kind)) out.add(m);
            }
        }
        return out;
    }

    /* ------------------------------- 笔记 ------------------------------- */

    public void note(String key, String value) {
        synchronized (lock) {
            notes.put(key, value);
        }
    }

    public String note(String key) {
        synchronized (lock) {
            return notes.get(key);
        }
    }

    public Map<String, String> allNotes() {
        synchronized (lock) {
            return new LinkedHashMap<>(notes);
        }
    }

    public int chestCount() { synchronized (lock) { return chests.size(); } }
    public int markerCount() { synchronized (lock) { return markers.size(); } }

    /* ------------------------------- 落盘 ------------------------------- */

    public void save() {
        synchronized (lock) {
            if (file == null) return;
            try {
                CompoundTag root = new CompoundTag();

                ListTag cl = new ListTag();
                for (Chest c : chests.values()) {
                    CompoundTag t = new CompoundTag();
                    t.putString("dim", c.dim);
                    t.putInt("x", c.x); t.putInt("y", c.y); t.putInt("z", c.z);
                    t.putLong("seenAt", c.seenAt);
                    CompoundTag items = new CompoundTag();
                    for (Map.Entry<String, Integer> e : c.items.entrySet()) {
                        items.putInt(e.getKey(), e.getValue());
                    }
                    t.put("items", items);
                    cl.add(t);
                }
                root.put("chests", cl);

                ListTag ml = new ListTag();
                for (Marker m : markers.values()) {
                    CompoundTag t = new CompoundTag();
                    t.putString("kind", m.kind);
                    t.putString("dim", m.dim);
                    t.putInt("x", m.x); t.putInt("y", m.y); t.putInt("z", m.z);
                    t.putString("note", m.note);
                    ml.add(t);
                }
                root.put("markers", ml);

                CompoundTag nt = new CompoundTag();
                for (Map.Entry<String, String> e : notes.entrySet()) {
                    nt.putString(e.getKey(), e.getValue());
                }
                root.put("notes", nt);

                /* 【2026-11-28 修 P1-4：改成临时文件 + 原子替换 + 留一份 .bak】
                 * 原来直接 writeCompressed 覆盖原文件：写一半崩溃，唯一副本就废了。
                 * 现在先落 memory.nbt.tmp，旧文件复制成 memory.nbt.bak，
                 * 再用 ATOMIC_MOVE 换上去；不支持原子移动的文件系统退回普通替换。 */
                java.nio.file.Path target = file.toPath();
                java.nio.file.Path tmp = target.resolveSibling(file.getName() + ".tmp");
                NbtIo.writeCompressed(root, tmp);
                if (java.nio.file.Files.exists(target)) {
                    try {
                        java.nio.file.Files.copy(target,
                                target.resolveSibling(file.getName() + ".bak"),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } catch (Throwable ignored) {
                        /* 留 .bak 只是保险，失败不影响主流程 */
                    }
                }
                try {
                    java.nio.file.Files.move(tmp, target,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException am) {
                    java.nio.file.Files.move(tmp, target,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Throwable t) {
                McAgentMod.LOG.warn("[mc-agent] 记忆落盘失败", t);
            }
        }
    }

    private void load() {
        if (file == null || !file.exists()) return;
        try {
            CompoundTag root = NbtIo.readCompressed(file.toPath(), NbtAccounter.unlimitedHeap());

            ListTag cl = root.getListOrEmpty("chests");
            for (int i = 0; i < cl.size(); i++) {
                Optional<CompoundTag> ot = cl.getCompound(i);
                if (ot.isEmpty()) continue;
                CompoundTag t = ot.get();
                Chest c = new Chest();
                c.dim = t.getStringOr("dim", "minecraft:overworld");
                c.x = t.getInt("x").orElse(0);
                c.y = t.getInt("y").orElse(0);
                c.z = t.getInt("z").orElse(0);
                c.seenAt = t.getLong("seenAt").orElse(0L);
                CompoundTag items = t.getCompoundOrEmpty("items");
                for (String k : items.keySet()) {
                    items.getInt(k).ifPresent(n -> c.items.put(k, n));
                }
                chests.put(c.key(), c);
            }

            ListTag ml = root.getListOrEmpty("markers");
            for (int i = 0; i < ml.size(); i++) {
                Optional<CompoundTag> ot = ml.getCompound(i);
                if (ot.isEmpty()) continue;
                CompoundTag t = ot.get();
                Marker m = new Marker();
                m.kind = t.getStringOr("kind", "misc");
                m.dim = t.getStringOr("dim", "minecraft:overworld");
                m.x = t.getInt("x").orElse(0);
                m.y = t.getInt("y").orElse(0);
                m.z = t.getInt("z").orElse(0);
                m.note = t.getStringOr("note", "");
                markers.put(m.key(), m);
            }

            CompoundTag nt = root.getCompoundOrEmpty("notes");
            for (String k : nt.keySet()) {
                notes.put(k, nt.getStringOr(k, ""));
            }

            McAgentMod.LOG.info("[mc-agent] 记忆已载入：{} 个箱子 / {} 个标记 / {} 条笔记",
                    chests.size(), markers.size(), notes.size());
        } catch (Throwable t) {
            /* 【2026-11-28 修 P1-4：读坏了不能就地"从空开始"】
             * 原来的行为是记一行日志、集合保持空；下一次 save() 就会用空表
             * 覆盖掉唯一副本，记忆彻底不可恢复。
             * 现在先把坏文件改名成 memory.nbt.corrupt-<毫秒>，留档后再从空开始。 */
            try {
                if (file.exists()) {
                    java.nio.file.Files.move(file.toPath(),
                            file.toPath().resolveSibling(file.getName() + ".corrupt-" + System.currentTimeMillis()));
                }
            } catch (Throwable ignored) {
                /* 改名都失败就只能记日志了，至少不再静默覆盖 */
            }
            McAgentLogOnce.warn("[mc-agent] 记忆载入失败（坏文件已另存 .corrupt-*，从空开始）", t);
        }
    }

    /** 只报一次错的小工具，避免日志被刷屏 */
    static final class McAgentLogOnce {
        private static boolean warned = false;
        static void warn(String msg, Throwable t) {
            if (warned) return;
            warned = true;
            McAgentMod.LOG.warn(msg, t);
        }
    }
}
