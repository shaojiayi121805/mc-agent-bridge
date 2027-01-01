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
 * 极简 JSON 序列化 + 字段提取。
 * 不引 Gson，保持模组零第三方依赖。
 */
final class Json {

    private Json() {
    }

    /* ----------------------------- 序列化 ----------------------------- */

    public static String esc(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    public static String q(String s) {
        return s == null ? "null" : "\"" + esc(s) + "\"";
    }

    public static String num(double d) {
        /*
         * 【2026-10-16 修】NaN / Infinity 以前会落到下面的 %.3f 分支，
         * 输出字面的 "NaN" / "Infinity" —— **不是合法 JSON**，
         * 客户端解析器会整包报错（连 ok 字段都读不到）。
         *
         * 可达路径：/spawn 的 x/y/z 完全没有数值校验（x=NaN → 响应里出现 NaN）；
         * /tp 只查 Double.isNaN 不查无穷（x=1e999 → Infinity 通过校验）。
         *
         * JSON 没有 NaN/Infinity 字面量，合法写法是 null。
         */
        if (Double.isNaN(d) || Double.isInfinite(d)) return "null";
        if (d == Math.rint(d)) {
            return Long.toString((long) d);
        }
        return String.format(java.util.Locale.ROOT, "%.3f", d);
    }

    public static String obj(Object... kv) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (i > 0) sb.append(',');
            sb.append(q(String.valueOf(kv[i]))).append(':').append(kv[i + 1]);
        }
        return sb.append('}').toString();
    }

    public static String arr(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(items.get(i));
        }
        return sb.append(']').toString();
    }

    /* ----------------------------- 反序列化 ---------------------------- */

    /**
     * 从 JSON 文本里提取顶层字符串/数字字段。
     * 足够应付 {"command":"..."} 这类简单请求体。
     */
    public static String field(String json, String key) {
        if (json == null) return null;
        String needle = "\"" + key + "\"";
        /* 【2026-11-28 修 P1-8】原来的 `indexOf("\"key\"")` 会命中**字符串值内部**
         * 的同名片段：消息正文里只要出现 "text"，取到的就是正文里的那个 key。
         * 现在要求命中点不在字符串内部，且后面紧跟冒号，才算键。 */
        int searchFrom = 0;
        int i;
        while (true) {
            int at = json.indexOf(needle, searchFrom);
            if (at < 0) return null;
            searchFrom = at + 1;
            if (insideString(json, at)) continue;
            int j = at + needle.length();
            while (j < json.length() && (json.charAt(j) == ' ' || json.charAt(j) == '\t')) j++;
            if (j >= json.length() || json.charAt(j) != ':') continue;
            i = j + 1;
            break;
        }
        while (i < json.length() && (json.charAt(i) == ' ' || json.charAt(i) == ':' || json.charAt(i) == '\t')) i++;
        if (i >= json.length()) return null;
        if (json.charAt(i) == '"') {
            StringBuilder sb = new StringBuilder();
            i++;
            while (i < json.length()) {
                char c = json.charAt(i);
                if (c == '\\' && i + 1 < json.length()) {
                    char n = json.charAt(++i);
                    switch (n) {
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'u':
                            if (i + 4 < json.length()) {
                                try {
                                    sb.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                                    i += 4;
                                } catch (NumberFormatException ignored) {
                                }
                            }
                            break;
                        default: sb.append(n);
                    }
                } else if (c == '"') {
                    break;
                } else {
                    sb.append(c);
                }
                i++;
            }
            return sb.toString();
        }
        int start = i;
        while (i < json.length() && "-+.eE0123456789truefalsn".indexOf(json.charAt(i)) >= 0) i++;
        return json.substring(start, i).trim();
    }

    /** pos 是否落在某个 JSON 字符串字面量内部（按未转义的双引号计）。 */
    private static boolean insideString(String s, int pos) {
        boolean in = false;
        for (int i = 0; i < pos && i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') { i++; continue; }
            if (c == '"') in = !in;
        }
        return in;
    }

    /** 解析整数，失败返回默认值 */
    public static int intField(String json, String key, int def) {
        String v = field(json, key);
        if (v == null) return def;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static double doubleField(String json, String key, double def) {
        String v = field(json, key);
        if (v == null) return def;
        try {
            return Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static boolean boolField(String json, String key, boolean def) {
        String v = field(json, key);
        if (v == null) return def;
        return v.equalsIgnoreCase("true") || v.equals("1");
    }

    /** 逗号分隔的整数列表，例："1,2,3" */
    public static int[] intList(String s) {
        if (s == null || s.trim().isEmpty()) return new int[0];
        String[] parts = s.split(",");
        List<Integer> out = new ArrayList<>();
        for (String p : parts) {
            try {
                out.add(Integer.parseInt(p.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }
}
