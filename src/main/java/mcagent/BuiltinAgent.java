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
 * 内置 agent 回路：把「脑子」从模组外面搬进模组里面。
 *
 * ── 以前的链路（需要外部 harness）────────────────────────────
 *   游戏聊天 → 模组收件箱 → 外部 agent（DeepSeek Harness 插件）
 *            → 轮询 /chat/inbox → agent 里想 → 调 HTTP 路由 → /chat/send 回话
 * 模组只是「手」，脑子在模组外面，所以必须另装一套 harness 才能玩。
 *
 * ── 现在的链路（只需要一个 key）──────────────────────────────
 *   游戏聊天 → 收件箱 →（本线程）调云端模型 → 解析 JSON 指令
 *            → 本地执行（路由 / 命令）→ 结果喂回模型 → 回聊天框
 *
 * 协议刻意**不用**各家模型的 function calling，而是要求模型输出一个 JSON
 * 对象。原因：function calling 的 schema 表达各家兼容端点支持程度不一，
 * 而 JSON 输出在所有 OpenAI 兼容端点上都成立，且解析失败时能退回整段文本。
 *
 *   {"thought":"...","action":"tool","tool":"route","args":{"path":"/status"}}
 *   {"thought":"...","action":"tool","tool":"command","args":{"command":"give Bot1 stone 3"}}
 *   {"thought":"...","action":"final","text":"已经放好了"}
 */
final class BuiltinAgent {

    private BuiltinAgent() {
    }

    private static volatile boolean running = false;
    private static volatile Thread thread;
    private static volatile long busySince = 0L;
    private static volatile int lastSteps = 0;
    private static volatile String lastTrace = "";
    private static volatile String lastError = "";
    private static volatile String lastUser = "";
    private static volatile String lastReply = "";

    /** 跨消息保留的对话栈（每项 {role, content}），只存最终问答，不存工具往返。 */
    private static final ArrayDeque<String[]> history = new ArrayDeque<>();
    private static final int HISTORY_MAX = 8;

    /** 内部执行工具时禁止回踏的路由：会递归/长时间阻塞，让 agent 自己调必然卡死。 */
    private static final Set<String> BLOCKED_ROUTES = new HashSet<>(Arrays.asList(
            "/agentask", "/agent", "/brainask", "/brain", "/selftest",
            "/cmd", "/fight", "/stylefight", "/learn", "/brain"));

    static boolean running() {
        return running;
    }

    static boolean busy() {
        return busySince > 0;
    }

    static int lastSteps() {
        return lastSteps;
    }

    static String lastTrace() {
        return lastTrace;
    }

    static String lastError() {
        return lastError;
    }

    static String lastUser() {
        return lastUser;
    }

    static String lastReply() {
        return lastReply;
    }

    static int historySize() {
        synchronized (history) {
            return history.size();
        }
    }

    static synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(BuiltinAgent::loop, "mcagent-agent");
        thread.setDaemon(true);
        thread.start();
        McAgentMod.LOG.info("[mc-agent] 内置 agent 已启动（最多 {} 步/条，历史 {} 条）",
                AgentControl.INSTANCE.agentMaxSteps(), HISTORY_MAX);
    }

    static synchronized void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private static void loop() {
        while (running) {
            List<String> raw;
            try {
                raw = AgentControl.INSTANCE.drainInbox(3000);
            } catch (Throwable t) {
                McAgentMod.LOG.warn("[mc-agent] agent 取件箱失败：{}", t.toString());
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            if (raw == null || raw.isEmpty()) continue;
            for (String one : raw) {
                if (!running) return;
                String text = Json.field(one, "text");
                String from = Json.field(one, "from");
                if (text == null || text.trim().isEmpty()) continue;
                try {
                    runTurn(from, text);
                } catch (Throwable t) {
                    lastError = "处理消息失败：" + t;
                    McAgentMod.LOG.warn("[mc-agent] agent 处理失败", t);
                    AgentControl.INSTANCE.sendChatToGame("（处理失败）" + t, "AI");
                }
            }
        }
    }

    /** 同步跑一轮，返回最终回复（供 /agentask 与测试使用）。 */
    static String ask(String from, String text) {
        runTurn(from, text);
        return lastReply == null ? "" : lastReply;
    }

    /**
     * 【2026-11-28 修 P1-5】单飞锁：聊天回路线程与 /agentask（HTTP 线程）共用
     * 同一份 lastReply / history / lastError。原来没有互斥，两个入口同时进来会
     * 互相覆盖——/agentask 可能拿到另一轮的回答，历史也会交错。
     * 这里用带超时的 tryLock：第二个进入者要么等一会儿，要么直接拿到"正忙"，
     * 不再和第一轮抢状态。
     */
    private static final java.util.concurrent.locks.ReentrantLock TURN_LOCK =
            new java.util.concurrent.locks.ReentrantLock();

    private static void runTurn(String from, String text) {
        boolean locked;
        try {
            locked = TURN_LOCK.tryLock(30L, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            lastError = "interrupted";
            lastReply = "（上一轮还没结束，本次已取消）";
            return;
        }
        if (!locked) {
            lastError = "busy";
            lastReply = "（agent 正忙，等上一轮结束再试）";
            McAgentMod.LOG.warn("[mc-agent] 已有一轮在跑，拒绝并发进入：{}", text);
            return;
        }
        try {
            runTurnLocked(from, text);
        } finally {
            TURN_LOCK.unlock();
        }
    }

    private static void runTurnLocked(String from, String text) {
        busySince = System.currentTimeMillis();
        lastUser = text;
        lastError = "";
        lastSteps = 0;
        int steps = 0;
        String finalText = null;
        StringBuilder trace = new StringBuilder();
        try {
            int maxSteps = Math.max(1, Math.min(12, AgentControl.INSTANCE.agentMaxSteps()));
            List<String[]> msgs = new ArrayList<>();
            msgs.add(new String[]{"system", SYSTEM_PROMPT});
            synchronized (history) {
                for (String[] h : history) msgs.add(h);
            }
            msgs.add(new String[]{"user",
                    (from == null || from.isEmpty() ? "玩家" : from) + "：" + text});

            for (int step = 0; step < maxSteps; step++) {
                steps = step + 1;
                String raw = Brain.chat(AgentControl.INSTANCE.brainModel(), msgs, AgentControl.INSTANCE.agentMaxTokens(), 45);
                if (raw == null) {
                    lastError = "模型无返回（检查 key / baseUrl / 余额 / 网络）";
                    break;
                }
                msgs.add(new String[]{"assistant", raw});
                String body = stripFence(raw);
                /*
                 * 注意：这里不能用 Json.field 取 tool/action。
                 * Json.field 是按「"key"」这个字面串搜索的，而 action 的**值**恰好
                 * 也叫 tool（{"action":"tool","tool":"command"}），会先命中值那一处，
                 * 取出一段错位的内容（实测拿到空串，工具被判成"缺少 tool 字段"）。
                 * parseArgs 是按键位扫描的，不会把值当键。
                 */
                Map<String, String> args = parseArgs(body);
                if (lower(args.get("action")) == null) {
                    /* 实测：带思考链的模型有时不用 JSON，改用 DSML 标签发工具调用：
                       <...>< invoke name="tool">< parameter name="action">tool</ parameter> ... */
                    Map<String, String> d = parseDsml(raw);
                    if (d != null) {
                        McAgentMod.LOG.info("[mc-agent] 认出 DSML 工具调用，已转成标准动作");
                        args = d;
                    }
                }
                String action = lower(args.get("action"));
                if (action == null || "final".equals(action) || "answer".equals(action)
                        || "done".equals(action)) {
                    String finalText2 = args.get("text");
                    finalText = (finalText2 == null || finalText2.trim().isEmpty())
                            ? raw.trim() : finalText2;
                    break;
                }
                String tool = args.get("tool");
                String target = args.containsKey("path") ? args.get("path") : args.get("command");
                String result = execTool(tool, args);
                trace.append('[').append(step + 1).append("] ")
                        .append(tool == null ? "(未指明工具)" : tool).append(' ')
                        .append(target == null ? "(无目标)" : target)
                        .append(" -> ").append(clip(result, 200)).append('\n');
                msgs.add(new String[]{"user", "工具返回：" + clip(result, 900)});
            }
            if (finalText == null) {
                if (lastError.isEmpty()) {
                    lastError = "达到最大步数 " + steps + " 仍未给最终答复";
                }
                finalText = "（没做完）" + lastError;
            }
            lastSteps = steps;
            lastTrace = trace.toString();
            lastReply = cleanChat(finalText);
            remember(text, lastReply);
            AgentControl.INSTANCE.sendChatToGame(lastReply, "AI");
        } catch (Throwable t) {
            lastError = "内部异常：" + t;
            lastSteps = steps;
            lastTrace = trace.toString();
            McAgentMod.LOG.warn("[mc-agent] agent 回合失败", t);
            AgentControl.INSTANCE.sendChatToGame("（内部异常）" + t, "AI");
        } finally {
            busySince = 0L;
        }
    }

    /** 从 DSML 标签里取某个 parameter 的文本值。 */
    private static String dsmlParam(String raw, String name) {
        String needle = "name=\"" + name + "\"";
        int i = raw.indexOf(needle);
        if (i < 0) return null;
        int gt = raw.indexOf('>', i + needle.length());
        if (gt < 0) return null;
        int lt = raw.indexOf('<', gt + 1);
        String v = (lt < 0) ? raw.substring(gt + 1) : raw.substring(gt + 1, lt);
        v = v.trim();
        return v.isEmpty() ? null : v;
    }

    /** 把 DSML 工具调用转成标准 action 映射；不是 DSML 就返回 null。 */
    private static Map<String, String> parseDsml(String raw) {
        if (raw == null) return null;
        String act = dsmlParam(raw, "action");
        if (act == null) return null;
        Map<String, String> m = new HashMap<>();
        m.put("action", act);
        String tool = dsmlParam(raw, "tool");
        if (tool != null) m.put("tool", tool);
        String a = dsmlParam(raw, "args");
        if (a != null) {
            Map<String, String> inner = parseArgs(a);
            if (inner != null) {
                for (Map.Entry<String, String> e : inner.entrySet()) {
                    if (!m.containsKey(e.getKey())) m.put(e.getKey(), e.getValue());
                }
            }
        }
        return m;
    }

    /** 聊天行只允许单行：去掉 DSML 残渣与换行，避免刷屏。 */
    private static String cleanChat(String text) {
        if (text == null) return "";
        String t = text.replace("\r", " ");
        // 整块 DSML / 标签残留直接删掉
        if (t.contains("<") && t.contains("DSML")) {
            t = t.replaceAll("(?s)<.*?>", " ");
        }
        t = t.replace("\n", " ").replaceAll("  +", " ").trim();
        return t;
    }

    private static void remember(String user, String reply) {        synchronized (history) {
            history.addLast(new String[]{"user", "玩家：" + user});
            history.addLast(new String[]{"assistant", reply});
            while (history.size() > HISTORY_MAX) history.removeFirst();
        }
    }

    /** 执行一个工具，返回给模型看的 JSON 文本。 */
    private static String execTool(String tool, Map<String, String> args) {
        String t = lower(tool);
        if (t == null || t.isEmpty()) {
            return toolErr("缺少 tool 字段（应为 route 或 command）");
        }
        if ("command".equals(t) || "cmd".equals(t)) {
            String cmd = args.get("command");
            if (cmd == null) cmd = args.get("c");
            if (cmd == null || cmd.trim().isEmpty()) return toolErr("command 工具需要 command 参数");
            cmd = cmd.trim();
            if (cmd.startsWith("/")) cmd = cmd.substring(1);
            String out = AgentControl.INSTANCE.runCommandAsServer(cmd);
            if (out == null) return toolErr("命令没有执行（服务器未就绪？）");
            boolean bad = out.startsWith(AgentControl.CMD_FAILED);
            return Json.obj("ok", bad ? "false" : "true",
                    "command", Json.q(cmd),
                    "result", Json.q(out.isEmpty() ? "(无输出)" : out));
        }
        if ("capability".equals(t) || "cap".equals(t)) {
            String cap = args.get("capability");
            if (cap == null) cap = args.get("cap");
            if (cap == null || cap.trim().isEmpty()) {
                return toolErr("capability 工具需要 capability 参数，例如 {\"capability\":\"walk\",\"name\":\"Bot1\",\"x\":1,\"y\":64,\"z\":1}");
            }
            Map<String, String> a = new LinkedHashMap<>(args);
            a.remove("tool");
            a.remove("action");
            a.remove("thought");
            a.remove("reason");
            a.remove("capability");
            a.remove("cap");
            return CapabilityRegistry.INSTANCE.call(cap.trim(), a);
        }
        if ("route".equals(t) || "http".equals(t) || "api".equals(t)) {
            String path = args.get("path");
            if (path == null) path = args.get("route");
            if (path == null) path = args.get("url");
            if (path == null || path.trim().isEmpty()) {
                return toolErr("route 工具需要 path，例如 {\"path\":\"/status\"}");
            }
            path = path.trim();
            /* 允许模型把 base 也写进 path 里 */
            int at = path.indexOf("127.0.0.1");
            if (at >= 0) {
                int slash = path.indexOf('/', at);
                path = slash >= 0 ? path.substring(slash) : "/";
            }
            int qm = path.indexOf('?');
            Map<String, String> q = new LinkedHashMap<>();
            if (qm >= 0) {
                String qs = path.substring(qm + 1);
                path = path.substring(0, qm);
                for (String kv : qs.split("&")) {
                    if (kv.isEmpty()) continue;
                    int eq = kv.indexOf('=');
                    if (eq > 0) {
                        /* 【2026-11-28 修 P1-9】URLDecoder 把 '+' 当空格解；
                         * 投影名/路径里的 '+' 是有意义字符，先转义再解。 */
                        q.put(unescape(URLDecoder.decode(kv.substring(0, eq).replace("+", "%2B"), StandardCharsets.UTF_8)),
                                unescape(URLDecoder.decode(kv.substring(eq + 1).replace("+", "%2B"), StandardCharsets.UTF_8)));
                    }
                }
            }
            if (!path.startsWith("/")) path = "/" + path;
            if (BLOCKED_ROUTES.contains(path)) {
                return toolErr("路由 " + path + " 不能由内置 agent 自己调用（会递归或长时间阻塞）");
            }
            for (Map.Entry<String, String> e : args.entrySet()) {
                String k = e.getKey();
                if ("path".equals(k) || "route".equals(k) || "url".equals(k)
                        || "tool".equals(k) || "thought".equals(k) || "action".equals(k)
                        || "reason".equals(k)) {
                    continue;
                }
                q.putIfAbsent(k, e.getValue());
            }
            /* 收件箱类接口不能阻塞，否则 agent 自锁 */
            if ("/chat/inbox".equals(path)) q.put("wait", "0");
            String res = AgentApi.dispatch("GET", path, q, null);
            return res == null ? toolErr("路由没有返回内容：" + path) : res;
        }
        return toolErr("未知工具：" + tool + "（可用 capability / route / command）");
    }

    private static String toolErr(String msg) {
        return Json.obj("ok", "false", "error", Json.q(msg));
    }

    /* --------------------------- 文本/JSON 小工具 --------------------------- */

    private static String lower(String s) {
        return s == null ? null : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').trim();
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }

    /** 去掉 ``` 围栏，并只保留最外层的那一对大括号。 */
    private static String stripFence(String s) {
        String t = s.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            if (nl > 0) t = t.substring(nl + 1);
            int end = t.lastIndexOf("```");
            if (end >= 0) t = t.substring(0, end);
        }
        t = t.trim();
        int b = t.indexOf('{');
        int e = t.lastIndexOf('}');
        if (b >= 0 && e > b) t = t.substring(b, e + 1);
        return t.trim();
    }

    /**
     * 从模型输出里抓「键 → 字符串值」，嵌套一层的对象（args / query）会被扁平并入。
     * 只求够用：模型给的参数都是扁平的字符串，就够驱动路由了。
     */
    private static Map<String, String> parseArgs(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null) return out;
        int i = 0;
        int n = json.length();
        while (i < n) {
            int kq = json.indexOf('"', i);
            if (kq < 0) break;
            int ke = endOfString(json, kq);
            if (ke < 0) break;
            String key = unescape(json.substring(kq + 1, ke - 1));
            int colon = json.indexOf(':', ke);
            if (colon < 0) break;
            int v = colon + 1;
            while (v < n && Character.isWhitespace(json.charAt(v))) v++;
            if (v >= n) break;
            char c = json.charAt(v);
            if (c == '"') {
                int ve = endOfString(json, v);
                if (ve < 0) break;
                if (!out.containsKey(key)) out.put(key, unescape(json.substring(v + 1, ve - 1)));
                i = ve;
            } else if (c == '{') {
                int close = matchBrace(json, v);
                if (close < 0) break;
                for (Map.Entry<String, String> e : parseArgs(json.substring(v, close + 1)).entrySet()) {
                    if (!out.containsKey(e.getKey())) out.put(e.getKey(), e.getValue());
                }
                i = close + 1;
            } else {
                int e2 = v;
                while (e2 < n && json.charAt(e2) != ',' && json.charAt(e2) != '}'
                        && json.charAt(e2) != ']') {
                    e2++;
                }
                if (!out.containsKey(key)) out.put(key, json.substring(v, e2).trim());
                i = e2;
            }
        }
        return out;
    }

    /** 返回开引号 q 之后、收尾引号的下一位；找不到返回 -1。 */
    private static int endOfString(String s, int q) {
        for (int p = q + 1; p < s.length(); p++) {
            char c = s.charAt(p);
            if (c == '\\') {
                p++;
                continue;
            }
            if (c == '"') return p + 1;
        }
        return -1;
    }

    private static int matchBrace(String s, int open) {
        int depth = 0;
        boolean inStr = false;
        for (int p = open; p < s.length(); p++) {
            char c = s.charAt(p);
            if (inStr) {
                if (c == '\\') p++;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') inStr = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return p;
            }
        }
        return -1;
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int p = 0; p < s.length(); p++) {
            char c = s.charAt(p);
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (p + 1 >= s.length()) break;
            char n = s.charAt(++p);
            switch (n) {
                case 'n': sb.append('\n'); break;
                case 't': sb.append('\t'); break;
                case 'r': sb.append('\r'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case '"': sb.append('"'); break;
                case '\\': sb.append('\\'); break;
                case '/': sb.append('/'); break;
                case 'u':
                    if (p + 4 < s.length()) {
                        try {
                            sb.append((char) Integer.parseInt(s.substring(p + 1, p + 5), 16));
                            p += 4;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    break;
                default: sb.append(n);
            }
        }
        return sb.toString();
    }

    /** 系统提示：告诉模型它是谁、能做什么、输出什么格式。 */
    private static final String SYSTEM_PROMPT = """
            你是 Minecraft 里的一名 AI 助手，通过 Carpet 假人真实操作这个世界。
            玩家在聊天框里叫你做事，你必须用工具真的去做，不能口述假装完成。

            【你能做的五件事】
            1) 调一条类型化能力（推荐，参数会被校验）：
               {"thought":"先看状态","action":"tool","tool":"capability","args":{"capability":"status"}}
               带参数：{"thought":"挖掉脚下","action":"tool","tool":"capability","args":{"capability":"mine","name":"Bot1","coords":"10,64,10"}}
               能力清单：GET /capabilities
            2) 调一条 mod 控制路由（能力没覆盖时用）：
               {"thought":"先看状态","action":"tool","tool":"route","args":{"path":"/status"}}
            3) 执行一条 Minecraft 命令（命令方块权限）：
               {"thought":"给它石头","action":"tool","tool":"command","args":{"command":"give Bot1 minecraft:stone 3"}}
            4) 现场写 Lua 代码适配（推荐给复杂任务/战斗/建造逻辑，这是工作台的核心）：
               先读说明：{"action":"tool","tool":"capability","args":{"capability":"workbench_guide"}}
               写脚本：{"action":"tool","tool":"capability","args":{"capability":"workbench_write","path":"combat_adapt.lua","content":"mc.log('ready')\\nreturn 'ok'"}}
               运行：{"action":"tool","tool":"capability","args":{"capability":"workbench_run","path":"combat_adapt.lua","name":"Bot1"}}
               查结果：{"action":"tool","tool":"capability","args":{"capability":"workbench_job","id":"wb-..."}}
               工作台脚本里可用 mc.call("能力名", {...}) 调任意能力，用 mc.get("/路由", {...}) 查状态，
               用 mc.log(...) 写日志；旧 combat 模块只作兼容保留，优先用工作台脚本适配。
               每轮结果自带 reward：正数=有收益，负数=负收益；看 reward.score / reward.sign / reward.components
               判断这一轮赚了还是亏了，并据此调整下一步。脚本里可用 mc.reward(delta,"原因") 手调分、
               mc.outcome(true|false,"原因") 标记目标成败；也可显式调 reward_start / reward_finish / reward_status 能力。
            5) 兼容旧版 Lua 战斗模块（只在明确需要时使用）：
               保存：{"action":"tool","tool":"capability","args":{"capability":"module_save","id":"combat.mybot","name":"我的打法","kind":"combat","source":"function decide(obs)\\n  return { action = \\"ATTACK\\", target = obs.enemies[1].id }\\nend"}}
               启用：{"action":"tool","tool":"capability","args":{"capability":"module_enable","id":"combat.mybot","enabled":"true"}}
               选用：{"action":"tool","tool":"capability","args":{"capability":"module_select","id":"combat.mybot"}}
               自测：{"action":"tool","tool":"capability","args":{"capability":"module_test","id":"combat.mybot"}}
               协议：GET /module?id=template.combat 或读 docs/AGENT_MODULES.md；obs 里有 me/ctx/enemies，动作有 ATTACK/APPROACH/RETREAT/SHIELD/EAT/BOW 等。
               模块只返回动作计划，不直接改世界；抛错/超时/连续失败 3 次会自动回退 template.combat，所以先自测再选用。
            做完了就回答玩家：
               {"thought":"已放好","action":"final","text":"钻石块已经放在你脚下了"}

            每次只输出一个 JSON 对象，不要解释、不要代码围栏、不要多个对象。

            【如果你有思考链】把思考压到 1～2 句、只够决定下一步做什么，然后立刻输出那个 JSON。
            想太久会被输出上限截断，结果是正文变空、你什么都做不成。不要复述任务、不要自我检查、
            不要推演与当前这一步无关的事。

            【常用路由】
            /status                                模组与假人状态
            /players                               当前假人列表
            /spawn?name=Bot1                       生成假人 Bot1
            /remove?name=Bot1                      移除假人
            /action?name=Bot1&do=follow&target=Steve   跟随玩家
            /action?name=Bot1&do=stop              停下
            /walk?name=Bot1&coords=x,y,z           走过去（不超过 32 格）
            /tpto?name=Bot1&coords=x,y,z           瞬移
            /lookat?name=Bot1&target=Steve         看向玩家
            /scan?x=x&y=y&z=z&r=16                 读周围方块（这是你的眼睛）
            /mine?name=Bot1&coords=x,y,z           挖掉一个方块
            /place?name=Bot1&block=minecraft:stone&x=1&y=2&z=3   放一个方块
            /place?name=Bot1&block=minecraft:stone&near=Tester    放到某人脚下（推荐）
            /cmd?c=list                            执行任意服务器命令（不带斜杠）
            /inv?name=Bot1                         看背包
            /give?name=Bot1&item=minecraft:diamond&count=3    给物品
            /hit?name=Bot1&target=Zombie           打一下
            /fight?name=Bot1&target=Zombie         打到底
            /near?name=Bot1&r=16                   周围实体
            /craft?name=Bot1&item=...              合成
            /chat/send?text=...                    往聊天框发一句话
            /workbench/guide                       模型工作台说明（写 Lua 前先读）
            /workbench/status                      工作台状态
            /workbench/save?path=main.lua&content=...  保存工作台脚本
            /workbench/run?path=main.lua&name=Bot1 运行工作台脚本
            /workbench/job?id=wb-...               查看工作台运行结果
            /reward/guide                          奖励/惩罚机制说明
            /reward/start?name=Bot1&goal=...       开始一轮奖励记账
            /reward/finish?id=rw-...&success=true  结束回合并拿到正/负收益
            /reward/status?id=rw-...               查看某回合当前收益
            /reward/rounds?limit=20                最近历史回合摘要

            【规则】
            1. 先看再做：位置不明就先 /status 或 /scan，不许猜坐标。
            2. 坐标写具体数字，不写「旁边」「附近」。
            3. 工具返回 ok=false 时读 error、改参数重试，同一步最多两次。
            4. 超过 32 格用 /tpto，不要用 /walk 硬走。
            5. 一条消息最多 6 步，做完立刻 final，回复口语化、一句话说清结果。
            6. 做不到就说做不到，绝不编造执行结果。
            """;
}
