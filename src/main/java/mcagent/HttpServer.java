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
 * 极简 HTTP 服务器（纯 socket，不用 com.sun.net.httpserver，
 * 这样在任何 JRE 裁剪环境下都不会缺模块）。
 *
 * 只监听 127.0.0.1，外部无法访问。
 */
final class HttpServer {

    public interface Handler {
        /** 返回 JSON 文本 */
        String handle(String method, String path, Map<String, String> query, String body);
    }

    private final String host;
    private final int port;
    private final Handler handler;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService pool;

    public HttpServer(String host, int port, Handler handler) {
        this.host = host;
        this.port = port;
        this.handler = handler;
    }

    public int port() {
        return port;
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(InetAddress.getByName(host), port), 16);
        /*
         * 线程数从 4 提到 8。
         *
         * 为什么：/stylefight、/fight、/brain 都是**长时间占着一个工作线程**的接口
         * （单次最长 60 秒，每 tick 还要等主线程返回）。固定 4 个线程时，
         * 两个假人同时打 30 秒，/status、/scan 就会被挤在后面排队 —— 表现为
         * "接口卡住不返回"，但服务器其实很健康。8 个线程足够几个人并行 + 留出探活位。
         */
        pool = Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "mcagent-http");
            t.setDaemon(true);
            return t;
        });
        acceptThread = new Thread(this::acceptLoop, "mcagent-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        if (pool != null) {
            pool.shutdownNow();
            try {
                pool.awaitTermination(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            try {
                Socket s = serverSocket.accept();
                try {
                    pool.submit(() -> serve(s));
                } catch (java.util.concurrent.RejectedExecutionException ree) {
                    /* 线程池已关闭：连接不能晾着，关掉就好；accept 循环本身必须活着 */
                    try { s.close(); } catch (IOException ignored) { }
                    if (!serverSocket.isClosed()) {
                        McAgentMod.LOG.warn("[mcagent] 连接派发被拒（线程池已关闭），连接已丢弃");
                    }
                }
            } catch (IOException e) {
                if (serverSocket.isClosed()) return;
                /* 单次 accept 失败不该带走整个监听线程：记一行、歇一下、继续 */
                McAgentMod.LOG.warn("[mcagent] accept 失败，20ms 后重试: " + e);
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
        }
    }

    /* ------------------------------ 单个连接 ------------------------------ */

    /**
     * 按【字节】读一行（到 \n 为止，\r 丢弃）。
     *
     * ── 为什么不用 BufferedReader ────────────────────────────────────
     * 2026-10-17 修 D4 时发现：请求头可以用字符流读，但**请求体不能**。
     * Content-Length 是**字节数**，而 Reader.read(char[]) 返回的是**字符数**；
     * 只要 body 里有一个多字节字符（中文/emoji），字符数就恒小于字节数，
     * 递减的 remaining 永远归不了零 —— 于是阻塞满 8 秒 SoTimeout、
     * 异常被吞、连接被直接关闭，客户端拿到"一个字节的响应都没有"。
     *
     * 而且 BufferedReader 还有第二个陷阱：它会把 body 的字节**预读进自己的
     * 字符缓冲区**。所以"头用字符流、体用字节流"这种混合写法照样是错的。
     * 结论：头和体统一按字节读，字符解码只发生在拿到完整 body 之后。
     */
    /** 单行请求行/请求头的最大字节数。防"永不换行的超长 URL"把内存吃光。 */
    private static final int MAX_LINE_BYTES = 8192;

    /** 请求体上限。**超限明确报错**，不再静默截断（见读取处的说明）。 */
    private static final int MAX_BODY_BYTES = 1024 * 1024;

    /**
     * 【2026-11-28 修 P0-2 配套】判断 Host 头是不是本机回环地址。
     *
     * 接受：127.0.0.1、localhost、::1（都允许带端口，IPv6 用 [] 包起来）。
     * 拒绝：其余一切，包括缺失。缺 Host 的请求只可能来自手搓 socket，
     * 正常的 HTTP/1.1 客户端一定会带这个头。
     *
     * 为什么必须校验 Host：DNS rebinding 攻击者让自己的域名解析到
     * 127.0.0.1，页面发出的请求在浏览器看来是"同源"的，
     * Sec-Fetch-Site 会是 same-origin，只有 Host 头能暴露它。
     */
    private static boolean isLoopbackHost(String raw) {
        if (raw == null) return false;
        String h = raw.trim();
        if (h.isEmpty()) return false;
        String name;
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            if (end < 0) return false;
            name = h.substring(1, end);
        } else {
            int first = h.indexOf(':');
            int last = h.lastIndexOf(':');
            name = (first >= 0 && first == last) ? h.substring(0, last) : h;
        }
        return name.equalsIgnoreCase("127.0.0.1")
                || name.equalsIgnoreCase("localhost")
                || name.equalsIgnoreCase("::1");
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c == '\r') continue;
            /*
             * 【2026-10-17 修：单行长度上限】
             * 原来这里是无界的 ByteArrayOutputStream，而 `sock.setSoTimeout(8000)`
             * 只约束"读阻塞"、不约束"总字节数" —— 匀速喂一条永不换行的请求行，
             * 就能把游戏堆吃光。body 早就有 1 MB 上限，**请求行/头却一直没有**。
             */
            if (buf.size() >= MAX_LINE_BYTES) {
                throw new IOException("请求行或请求头过长（超过 " + MAX_LINE_BYTES + " 字节）");
            }
            buf.write(c);
        }
        if (c < 0 && buf.size() == 0) return null;
        /* HTTP 头是 ASCII/Latin-1：按 1 字节 1 字符解，信息不丢 */
        return buf.toString(StandardCharsets.ISO_8859_1);
    }

    /** 写一个 JSON 响应。连接已断时抛 IOException，由调用方兜底。 */
    /** 只认本机回环来源：面板自己的页面（127.0.0.1 / localhost / [::1]）。 */
    private static boolean isLocalOrigin(String origin) {
        String o = origin.trim().toLowerCase(java.util.Locale.ROOT);
        return o.startsWith("http://127.0.0.1:") || o.startsWith("http://localhost:") || o.startsWith("http://[::1]:");
    }

    private static void writeJson(Socket sock, String json) throws IOException {
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        OutputStream out = sock.getOutputStream();
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 200 OK\r\n");
        String ct = json.startsWith("<!DOCTYPE html>") ? "text/html; charset=utf-8" : "application/json; charset=utf-8";
        head.append("Content-Type: ").append(ct).append("\r\n");
        head.append("Content-Length: ").append(payload.length).append("\r\n");
        head.append("Mcp-Session-Id: mcagent\r\n");
        head.append("Connection: close\r\n");
        /*
         * 【2026-10-17 修：去掉 Access-Control-Allow-Origin: *】
         * 加了它，**任何网页**都能跨域读取本接口的响应（例如用 /scan 偷看玩家坐标）。
         * 配合"接口无鉴权 + 任何 HTTP 方法都通"，等于把控制面板暴露给浏览器。
         * 本接口是给本机程序（curl / PowerShell / 脚本）用的，**不需要 CORS**。
         */
        head.append("\r\n");
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }

    private void serve(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(8000);
            boolean responded = false;

            /*
             * ⚠️ 这个【内层】try/catch 是本方法的关键，不是冗余：
             *
             * try-with-resources 会在【进入外层 catch 之前】就关闭 socket
             * （JLS 14.20.3.2：资源关闭先于 catch 执行）。所以"异常路径也要回一个
             * JSON"必须放在**连接还开着**的时候做 —— 也就是这里。
             *
             * 2026-10-17 实测踩过这个坑：把 writeJson 写在外层 catch 里，
             * 它拿到的永远是一个**已关闭**的 socket，抛出的异常被吞掉，
             * 客户端依旧收到【空响应】—— 兜底形同虚设。
             * （tools\HttpServerTest 第 7 项"读取超时"精确复现了它。）
             */
            try {
                InputStream in = sock.getInputStream();

                String reqLine = readLine(in);
                if (reqLine == null || reqLine.isEmpty()) return;

                String[] parts = reqLine.split(" ");
                if (parts.length < 2) {
                    writeJson(sock, Json.obj("ok", "false", "error", Json.q("请求行无法解析: " + reqLine)));
                    responded = true;
                    return;
                }
                String method = parts[0].toUpperCase();
                String target = parts[1];

                int contentLength = 0;
                String originHeader = null;
                String secFetchSite = null;
                String hostHeader = null;
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        String k = line.substring(0, colon).trim();
                        String v = line.substring(colon + 1).trim();
                        if (k.equalsIgnoreCase("Content-Length")) {
                            try {
                                contentLength = Integer.parseInt(v);
                            } catch (NumberFormatException ignored) {
                            }
                        } else if (k.equalsIgnoreCase("Origin")) {
                            originHeader = v;
                        } else if (k.equalsIgnoreCase("Sec-Fetch-Site")) {
                            secFetchSite = v;
                        } else if (k.equalsIgnoreCase("Host")) {
                            hostHeader = v;
                        }
                    }
                }
                /*
                 * 【2026-10-17 修：超限不能静默截断】
                 *
                 * 原来这里是 `if (contentLength > 1MB) contentLength = 1MB;` ——
                 * 先把声明值钳小，再拿钳后的值去比较"短读"，于是
                 * 声明 1048577 字节的请求会读满 1048576 字节、
                 * `raw.length < contentLength` **永远不成立** →
                 * 静默丢掉尾部 1 字节，还回 `ok:true`。
                 * 这与 D4 原缺陷同属"静默把坏数据当正常数据"。
                 *
                 * 现在**超限直接明确报错**，不再截断。
                 */
                /* 【2026-11-28 修 P1-9】负数 Content-Length 直接拒：
                 * 原来 -5 会被当成"没有 body"继续往下走，语义完全错位。 */
                if (contentLength < 0) {
                    writeJson(sock, Json.obj("ok", "false", "error", Json.q(
                            "Content-Length 不能为负：" + contentLength)));
                    responded = true;
                    return;
                }
                if (contentLength > MAX_BODY_BYTES) {
                    writeJson(sock, Json.obj("ok", "false", "error", Json.q(
                            "请求体过大：声明 " + contentLength + " 字节，上限 " + MAX_BODY_BYTES + " 字节")));
                    responded = true;
                    return;
                }

                /*
                 * 【2026-10-17 修：拒绝浏览器发起的跨域请求（CSRF 面）】
                 *
                 * 浏览器对**简单 GET 不发预检**，所以任何网页都能让用户"顺手"
                 * 触发 /demolish、/cmd、/build —— 本机接口对浏览器本来没有防护。
                 *
                 * 注意：这一段（只看 Origin）**单独并不成立**，理由见下面
                 * 2026-11-28 的 P0-2 说明；现在保留它只是多一层纵深防御。
                 */
                if (originHeader != null && !isLocalOrigin(originHeader)) {
                    writeJson(sock, Json.obj("ok", "false", "error", Json.q(
                            "拒绝来自浏览器的跨域请求（Origin=" + originHeader + "）。"
                                    + "只放行控制面板自身的同源页面与本机程序直连。")));
                    responded = true;
                    return;
                }

                /*
                 * 【2026-11-28 修 P0-2：光靠 Origin 挡不住 <img> 型 GET】
                 *
                 * 原判据「带 Origin 就拒绝」只对 CORS 请求成立。`<img src>`、
                 * `<script src>`、`<link>`、顶层导航发起的 GET **都不带 Origin**。
                 * 而本接口所有动作都是 GET、也没有任何 token，所以用户在本机
                 * 打开任意恶意页面，页面塞一张
                 *   <img src="http://127.0.0.1:25599/demolish?name=Bot1">
                 * 就能让游戏执行 /cmd、/demolish、/tp —— 返回值读不到，
                 * 但副作用已经发生。
                 *
                 * 换成两条由浏览器强制携带、网页本身无法伪造的判据：
                 *
                 *  1) Sec-Fetch-Site：Chrome/Edge/Firefox 对每个请求都会带。
                 *     跨站是 cross-site，跨端口同站是 same-site；
                 *     只有「地址栏直输 / 书签 / 本机程序」是 none，
                 *     「同源页面自己发」是 same-origin。
                 *     所以只放行 none / same-origin，其余一律拒绝。
                 *     非浏览器客户端（curl / Invoke-RestMethod / Java HttpClient）
                 *     不带这个头，行为不受影响。
                 *
                 *  2) Host 必须是回环地址。这条专门防 DNS rebinding：
                 *     攻击者把 evil.com 解析到 127.0.0.1，页面发的是"同源"请求，
                 *     Sec-Fetch-Site 会是 same-origin，第 1 条拦不住；
                 *     但 Host 头是 evil.com，在这一条上被挡掉。
                 */
                if (secFetchSite != null) {
                    String site = secFetchSite.trim();
                    if (!site.equalsIgnoreCase("none") && !site.equalsIgnoreCase("same-origin")) {
                        writeJson(sock, Json.obj("ok", "false", "error", Json.q(
                                "拒绝浏览器跨站请求（Sec-Fetch-Site=" + site + "）。"
                                        + "本接口只接受同源页面或本机程序直连。")));
                        responded = true;
                        return;
                    }
                }
                if (!isLoopbackHost(hostHeader)) {
                    writeJson(sock, Json.obj("ok", "false", "error", Json.q(
                            "拒绝 Host 不是回环地址的请求（Host="
                                    + (hostHeader == null ? "(缺失)" : hostHeader) + "）。"
                                    + "这条挡的是 DNS rebinding：外部域名解析到 127.0.0.1 再来驱动本机接口。")));
                    responded = true;
                    return;
                }

                /* 【2026-10-17 修 D4】按字节收满 contentLength，再整体 UTF-8 解码。 */
                String body = "";
                if (contentLength > 0) {
                    byte[] raw = in.readNBytes(contentLength);
                    /*
                     * ── 短读必须判成错误 ────────────────────────────────────
                     * readNBytes() 在【对端提前断连】时**不抛异常**，它只把已经读到的
                     * 字节返回。若不检查长度就拿去解码，得到的是一串乱码而不是一个明确的
                     * 错误 —— 与 D4 原 bug（字符数对不上字节数）同属
                     * "静默地把错误数据当成正常数据往下传"。
                     */
                    if (raw.length < contentLength) {
                        writeJson(sock, Json.obj("ok", "false", "error", Json.q(
                                "请求体不完整：Content-Length=" + contentLength
                                        + "，实际只收到 " + raw.length + " 字节")));
                        responded = true;
                        return;
                    }
                    /*
                     * 严格 UTF-8 解码：非法字节序列直接报错。
                     * 默认的 `new String(raw, UTF_8)` 会把非法序列换成 U+FFFD 替换字符，
                     * 于是调用方拿到一个"看着正常"的乱码字符串 —— 又一处静默失败。
                     */
                    try {
                        body = StandardCharsets.UTF_8.newDecoder()
                                .onMalformedInput(CodingErrorAction.REPORT)
                                .onUnmappableCharacter(CodingErrorAction.REPORT)
                                .decode(ByteBuffer.wrap(raw))
                                .toString();
                    } catch (CharacterCodingException cce) {
                        writeJson(sock, Json.obj("ok", "false", "error", Json.q(
                                "请求体不是合法的 UTF-8：" + cce)));
                        responded = true;
                        return;
                    }
                }

                /* 解析路径与查询串 */
                String path = target;
                Map<String, String> query = new LinkedHashMap<>();
                int qm = target.indexOf('?');
                if (qm >= 0) {
                    path = target.substring(0, qm);
                    for (String kv : target.substring(qm + 1).split("&")) {
                        if (kv.isEmpty()) continue;
                        int eq = kv.indexOf('=');
                        String k = eq < 0 ? kv : kv.substring(0, eq);
                        String v = eq < 0 ? "" : kv.substring(eq + 1);
                        try {
                            query.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
                        } catch (Exception ignored) {
                            query.put(k, v);
                        }
                    }
                }

                String json;
                try {
                    json = handler.handle(method, path, query, body);
                } catch (Throwable t) {
                    json = Json.obj("ok", "false", "error", Json.q(String.valueOf(t)));
                }
                if (json == null) json = "{}";

                writeJson(sock, json);
                responded = true;
            } catch (Throwable t) {
                /*
                 * 【2026-10-17 修 D4：异常路径也必须回一个 JSON】
                 *
                 * 原来这里（外层）是空的 —— 连接被静默关闭，客户端拿到
                 * "Empty reply from server"（一个字节都没有），
                 * 于是无法区分"接口没起来" / "命令失败" / "服务端出错了"。
                 * 这个静默失败曾把一次普通的 body 解析问题伪装成"游戏没进存档"。
                 *
                 * 单次请求失败依然不影响服务（这是本方法的原意），
                 * 但**必须让调用方看见错误**。
                 */
                if (!responded) {
                    try {
                        writeJson(sock, Json.obj("ok", "false",
                                "error", Json.q("请求处理失败: " + t)));
                    } catch (Throwable ignored) {
                        /* 连接确实断了，回不了就算了 */
                    }
                }
                /*
                 * 日志放在响应之后，并单独包 try：
                 * 日志系统自己出问题（类加载失败、slf4j 无绑定）不能把响应路径一起带走。
                 */
                try {
                    McAgentMod.LOG.warn("[mcagent] HTTP 请求处理失败: " + t);
                } catch (Throwable ignored) {
                    /* 日志不可用不影响服务 */
                }
            }
        } catch (Throwable ignored) {
            /* 连关闭 socket 都失败：无事可做，单次请求不影响服务 */
        }
    }
}
