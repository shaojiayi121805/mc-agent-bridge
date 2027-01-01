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

final class Brain {
    /** 默认指向本机 Ollama；可用系统属性或 config/mcagent.properties 的 brain.url 覆盖。 */
    private static volatile String url =
            System.getProperty("mcagent.brain.url", "http://127.0.0.1:11434/api/chat");
    /**
     * 推理后端：
     *   ollama  —— 本机 Ollama 的 /api/chat（默认，零配置可用）
     *   openai  —— 任何 OpenAI 兼容的 /chat/completions（填一个 API key 即可）
     *   auto    —— 填了 apiKey 就走 openai，否则走 ollama
     */
    private static volatile String provider = "auto";
    private static volatile String apiKey = "";
    private static volatile String apiBase = "https://api.deepseek.com/v1";
    private static volatile String apiModel = "deepseek-chat";
    /**
     * 模型档位（给用户自己选的）：
     *   eco      省钱模式：便宜模型，回答短，适合"放个方块"这种小事
     *   standard 默认：常规对话模型
     *   pro      会想模式：推理模型，一次消息多花几倍钱和时间，但更会规划
     *   custom   完全按 brain.apiModel 来，不映射
     *
     * 只有 baseUrl 指向 DeepSeek 时 eco/pro 才有内置映射（chat / reasoner）；
     * 换别的厂商就自己写 brain.apiModel，档位不生效（会打一行日志提醒）。
     */
    private static volatile String tier = "standard";
    private static volatile boolean loggedFallback = false;
    /**
     * 可选：System One 决策模型（如 tev1 / nimble）。
     * 非空时，askAction 走 /v1/systemone，直接返回 choice，而不是让聊天模型写 JSON。
     */
    private static volatile String decisionModel = "";
    /**
     * 最近一次模型调用的失败原因（HTTP 状态码/响应体/异常）。
     * 用 ThreadLocal 是因为军团 tick 和 /brainask 可能并发调用，不能互相覆盖。
     */
    private static final ThreadLocal<String> LAST_ERROR = ThreadLocal.withInitial(() -> "");

    /** 给 /brainask、/selftest 用的可读失败原因；成功时为空串。 */
    public static String lastError() {
        return LAST_ERROR.get();
    }

    private static void fail(String message) {
        LAST_ERROR.set(message == null ? "" : message);
    }
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            /*
             * 强制 HTTP/1.1。【2026-11-22 实测】默认的 HTTP/2 对托管端点（魔搭）会
             * 卡住不返回：同一 URL、同一请求体，PowerShell(HTTP/1.1) 几秒出结果，
             * 而 Java 这边 180 秒仍未结束。别改回默认值。
             */
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private Brain() {
    }

    /** 覆盖推理服务地址（供配置加载时调用；传 null/空串则忽略）。 */
    public static void setUrl(String u) {
        if (u == null || u.trim().isEmpty()) return;
        url = u.trim();
    }

    public static String url() {
        return url;
    }

    /** 配置决策模型；空串表示关闭，回到普通聊天模型。 */
    public static void setDecisionModel(String m) {
        decisionModel = (m == null) ? "" : m.trim();
    }

    public static String decisionModel() {
        return decisionModel;
    }

    public static boolean hasDecisionModel() {
        return !decisionModel.isEmpty();
    }

    /**
     * 退出存档/关闭客户端时，让 Ollama 立刻把这个模型踢出显存。
     * 只处理 Ollama 原生 /api/chat；云端 OpenAI 端点没有这个动作，直接跳过。
     */
    public static void unloadLocalModel(String model) {
        if (model == null || model.trim().isEmpty() || useOpenAi()) return;
        String ep = url;
        if (ep == null || !ep.contains("/api/chat")) return;
        String gen = ep.substring(0, ep.indexOf("/api/chat")) + "/api/generate";
        String body = "{\"model\":\"" + esc(model.trim()) + "\",\"keep_alive\":0}";
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(gen).openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(1500);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (java.io.OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
            conn.getResponseCode();
        } catch (Throwable ignored) {
            // 卸载失败不影响关服；下一次启动仍可按正常流程加载
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 配置云端 API（provider/apiKey/baseUrl/model）。空值不覆盖默认。 */
    public static void configure(String prov, String key, String base, String model) {
        if (prov != null && !prov.trim().isEmpty()) provider = prov.trim();
        if (key != null) apiKey = key.trim();
        if (base != null && !base.trim().isEmpty()) apiBase = base.trim();
        if (model != null && !model.trim().isEmpty()) apiModel = model.trim();
    }

    /** 实际生效的后端名字，用于日志与 /status。 */
    public static String providerName() {
        return useOpenAi() ? "openai" : "ollama";
    }

    public static boolean useOpenAi() {
        if ("ollama".equalsIgnoreCase(provider)) return false;
        if ("openai".equalsIgnoreCase(provider) || "api".equalsIgnoreCase(provider)) return true;
        return !apiKey.isEmpty();
    }

    /** 密钥打码：只留前后各 4 位，避免日志泄漏。 */
    public static String maskedKey() {
        if (apiKey.isEmpty()) return "(未设置)";
        int n = apiKey.length();
        if (n <= 8) return "****";
        return apiKey.substring(0, 4) + "****" + apiKey.substring(n - 4);
    }

    /* ---------------------------- 模型档位 ---------------------------- */

    /** 设置档位。合法值：eco / standard / pro / custom（含常见别名），非法值忽略。 */
    public static void setTier(String t) {
        if (t == null) return;
        String v = t.trim().toLowerCase(Locale.ROOT);
        if (v.isEmpty()) return;
        if ("eco".equals(v) || "lite".equals(v) || "cheap".equals(v) || "small".equals(v)) {
            tier = "eco";
        } else if ("pro".equals(v) || "reasoner".equals(v) || "smart".equals(v) || "max".equals(v)) {
            tier = "pro";
        } else if ("custom".equals(v) || "manual".equals(v) || "self".equals(v)) {
            tier = "custom";
        } else if ("standard".equals(v) || "default".equals(v) || "auto".equals(v)) {
            tier = "standard";
        }
    }

    public static String tier() {
        return tier;
    }

    /**
     * 当前档位实际会发给端点的模型名。
     *
     * 映射只在 baseUrl 是 DeepSeek 时成立 —— 别的厂商没有 eco/pro 的对应物，
     * 硬映射过去只会 404。那就退回 brain.apiModel，让用户自己写。
     */
    public static String tierModel() {
        if (!isDeepSeek() || "custom".equals(tier)) return apiModel;
        if ("eco".equals(tier)) return "deepseek-chat";
        if ("pro".equals(tier)) return "deepseek-reasoner";
        return apiModel;
    }

    /** 推理模型不接受 temperature，且 max_tokens 要留给思维链。 */
    public static boolean reasonerActive() {
        return tierModel().toLowerCase(Locale.ROOT).contains("reasoner");
    }

    /** 推理模型的思维链也占 max_tokens，所以给它留一倍余量。 */
    private static int scaleTokens(int t) {
        int v = Math.max(16, t);
        return (reasonerActive() || !isDeepSeek()) ? v * 2 : v;
    }

    private static boolean isDeepSeek() {
        return apiBase != null && apiBase.toLowerCase(Locale.ROOT).contains("deepseek");
    }

    /** 档位说明（给 /tier 与启动日志用）。 */
    public static String tierNote() {
        if (!isDeepSeek()) {
            return "当前 baseUrl 不是 DeepSeek，档位不生效，模型由 brain.apiModel 决定";
        }
        if ("eco".equals(tier)) return "省钱模式：走 deepseek-chat，回答短";
        if ("pro".equals(tier)) return "会想模式：走 deepseek-reasoner，更会规划但更贵更慢";
        if ("custom".equals(tier)) return "自定义：完全按 brain.apiModel";
        return "标准模式：按 brain.apiModel（默认 deepseek-chat）";
    }

    public static String apiBase() {
        return apiBase;
    }

    /** Returns the raw JSON string the model produced, or null on failure. */
    public static String askRaw(String model, String system, String user, int maxTokens, int timeoutSec) {
        fail("");
        if (useOpenAi()) {
            return askOpenAi(model, system, user, maxTokens, timeoutSec);
        }
        String body = "{"
                + "\"model\":\"" + esc(model) + "\","
                + "\"stream\":false,"
                + "\"think\":false,"
                + "\"format\":\"json\","
                + "\"options\":{\"num_predict\":" + maxTokens + ",\"temperature\":0.7},"
                + "\"messages\":["
                + "{\"role\":\"system\",\"content\":\"" + esc(system) + "\"},"
                + "{\"role\":\"user\",\"content\":\"" + esc(user) + "\"}"
                + "]}";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSec))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                String err = "HTTP " + resp.statusCode() + " " + preview(resp.body(), 400);
                fail(err);
                McAgentMod.LOG.warn("[mc-agent] 本地模型返回 {}（{}）", err, url);
                return null;
            }
            return extractContent(resp.body());
        } catch (Throwable t) {
            fail("请求异常: " + t);
            return null;
        }
    }

    /**
     * OpenAI 兼容后端（DeepSeek / Moonshot / 智谱 / 硅基流动 / OpenAI 等）。
     * 只要填了 apiKey 就走这里，不用装本地模型。
     */
    private static String askOpenAi(String model, String system, String user, int maxTokens, int timeoutSec) {
        String m = tierModel();
        if (model != null && !model.trim().isEmpty() && !model.contains(":")) {
            m = model.trim();
        }
        String body = "{"
                + "\"model\":\"" + esc(m) + "\","
                + "\"stream\":false,"
                + (reasonerActive() ? "" : "\"temperature\":0.7,")
                + "\"max_tokens\":" + scaleTokens(maxTokens) + ","
                + "\"messages\":["
                + "{\"role\":\"system\",\"content\":\"" + esc(system) + "\"},"
                + "{\"role\":\"user\",\"content\":\"" + esc(user) + "\"}"
                + "]}";
        String base = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
        String endpoint = base.endsWith("/chat/completions") ? base : base + "/chat/completions";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(Math.max(timeoutSec, 20)))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                String err = "HTTP " + resp.statusCode() + " " + preview(resp.body(), 400);
                fail(err);
                McAgentMod.LOG.warn("[mc-agent] 云端模型返回 {}（{}），检查 baseUrl / 模型名 / 余额",
                        err, endpoint);
                return null;
            }
            return extractCloudText(resp.body());
        } catch (Throwable t) {
            fail("请求异常: " + t);
            if (!loggedFallback) {
                loggedFallback = true;
                McAgentMod.LOG.warn("[mc-agent] 云端模型请求失败：{}（endpoint={}）", t.toString(), endpoint);
            }
            return null;
        }
    }

    /**
     * 多轮对话（内置 agent 回路专用）：messages 每项 {role, content}，返回模型输出原文。
     *
     * 与 askRaw 的差别是保留整段对话栈 —— agent 回路必须把「工具执行结果」
     * 当成 role=user 的消息喂回去，单轮 system+user 的接口做不到这一点。
     * 两个后端都支持 messages 数组，所以这里只拼一份栈、分两处发。
     */
    public static String chat(String model, List<String[]> messages, int maxTokens, int timeoutSec) {
        fail("");
        StringBuilder msgs = new StringBuilder();
        for (int i = 0; i < messages.size(); i++) {
            if (i > 0) msgs.append(',');
            String[] m = messages.get(i);
            msgs.append("{\"role\":\"").append(esc(m[0]))
                    .append("\",\"content\":\"").append(esc(m[1])).append("\"}");
        }
        int mt = scaleTokens(maxTokens);
        boolean cloud = useOpenAi();
        try {
            String endpoint;
            String body;
            if (cloud) {
                String m = tierModel();
                if (model != null && !model.trim().isEmpty() && !model.contains(":")) m = model.trim();
                body = "{\"model\":\"" + esc(m) + "\",\"stream\":false,"
                        + (reasonerActive() ? "" : "\"temperature\":0.6,")
                        + "\"max_tokens\":" + mt
                        + ",\"messages\":[" + msgs + "]}";
                String base = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
                endpoint = base.endsWith("/chat/completions") ? base : base + "/chat/completions";
            } else {
                endpoint = url;
                body = "{\"model\":\"" + esc(model == null ? "" : model) + "\",\"stream\":false,"
                        + "\"think\":false,"
                        + "\"options\":{\"num_predict\":" + mt + ",\"temperature\":0.6},"
                        + "\"messages\":[" + msgs + "]}";
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(Math.max(timeoutSec, 20)))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (cloud) b.header("Authorization", "Bearer " + apiKey);
            HttpResponse<String> resp = CLIENT.send(b.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            /*
             * 免费/低价端点常按 RPM 限流（实测魔搭 429）：一次 agent 回合要好几步，
             * 连着打很容易撞上。429 就退避重试，别把 429 当成"模型没说话"报给玩家。
             */
            for (int attempt = 1; attempt <= 3 && resp.statusCode() == 429; attempt++) {
                McAgentMod.LOG.warn("[mc-agent] 端点限流 429，第 {} 次退避重试（{}s）", attempt, attempt * 4);
                try {
                    Thread.sleep(4000L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                resp = CLIENT.send(b.build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            }
            if (resp.statusCode() != 200) {
                String err = "HTTP " + resp.statusCode() + " " + preview(resp.body(), 400);
                fail(err);
                McAgentMod.LOG.warn("[mc-agent] agent 模型返回 {}（{}）", err, endpoint);
                return null;
            }
            String out = cloud ? extractCloudText(resp.body()) : extractContent(resp.body());
            /*
             * 推理模型（带 reasoning_content）的思维链也算 max_tokens。
             * 额度给少了的表现不是报错，而是 HTTP 200 + content 为空 —— 这里必须
             * 把这件事说出来，否则 agent 会拿一条空消息去"回答"玩家。
             */
            if (cloud && (out == null || out.trim().isEmpty())
                    && resp.body().contains("reasoning_content")) {
                /*
                 * 先别急着报错：推理模型常把"结论"写在思维链最后一句，
                 * 而 content 被 max_tokens 截成空串（实测 Qwen3.5-27B / V4.1-Flash
                 * 都这样）。能从思维链里捞到带 action 的 JSON 就直接用。
                 */
                String rsn = extractOpenAiReasoning(resp.body());
                String salvaged = salvageActionJson(rsn);
                if (salvaged != null) {
                    McAgentMod.LOG.info("[mc-agent] 正文为空，已从思维链末尾捞出动作 JSON（{} 字符）", salvaged.length());
                    return salvaged;
                }
                McAgentMod.LOG.warn("[mc-agent] 模型只输出了思维链、正文为空（max_tokens={}，思维链 {} 字符，finish_reason={}，body={}）",
                        mt, rsn == null ? -1 : rsn.length(), finishReasonOf(resp.body()), preview(resp.body(), 4000));
                return "{\"action\":\"final\",\"text\":\"（模型这次只回了思考过程，正文被 max_tokens 截断。"
                        + "把 agent.maxTokens 调到 1200 以上，或换一个非推理模型）\"}";
            }
            return out;
        } catch (Throwable t) {
            fail("请求异常: " + t);
            McAgentMod.LOG.warn("[mc-agent] agent 模型请求失败：{}", t.toString());
            return null;
        }
    }

    /** Convenience: ask for one action word out of the allowed set. */
    public static String askAction(String model, String user, String[] allowed, int timeoutSec) {
        /*
         * 配了决策模型（Ollama /v1/systemone）时，优先走“选项概率”而不是让聊天模型写 JSON。
         * 失败时不回退聊天模型，避免把“决策模型没答”伪装成“普通模型答了”。
         */
        if (hasDecisionModel()) {
            Decision d = askDecision(decisionModel, user, allowed, timeoutSec);
            return d == null ? null : d.action;
        }
        StringBuilder sb = new StringBuilder("Reply ONLY compact JSON like {\"action\":\"X\",\"reason\":\"<=8 words\"} where X is one of: ");
        for (int i = 0; i < allowed.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(allowed[i]);
        }
        String raw = askRaw(model, sb.toString() + ". Never invent other values.", user, 60, timeoutSec);
        if (raw == null) return null;
        String act = field(raw, "action");
        if (act == null) return null;
        act = act.trim().toUpperCase();
        for (String a : allowed) {
            if (a.equalsIgnoreCase(act)) return a;
            // model sometimes wraps in quotes or says "ACTION: DIVE"
            if (act.contains(a.toUpperCase())) return a;
        }
        return null;
    }

    /** System One 决策结果：动作、置信度、各选项概率（原始 JSON 串）。 */
    public static final class Decision {
        public final String action;
        public final double confidence;
        public final String probabilities;
        public final long ms;

        Decision(String action, double confidence, String probabilities, long ms) {
            this.action = action;
            this.confidence = confidence;
            this.probabilities = probabilities;
            this.ms = ms;
        }
    }

    /**
     * 调用 Ollama 的 Jev/System One 决策接口。
     * 这不是聊天：模型在给定的 5 个动作里选一个，并返回每个动作的概率。
     */
    public static Decision askDecision(String model, String state, String[] allowed, int timeoutSec) {
        fail("");
        long t0 = System.currentTimeMillis();
        String endpoint = url.endsWith("/api/chat")
                ? url.substring(0, url.length() - "/api/chat".length()) + "/v1/systemone"
                : "http://127.0.0.1:11434/v1/systemone";
        StringBuilder criteria = new StringBuilder("{");
        for (int i = 0; i < allowed.length; i++) {
            if (i > 0) criteria.append(',');
            String a = allowed[i].toUpperCase();
            String desc;
            switch (a) {
                case "ATTACK": desc = "Swing the melee weapon now; only useful when the enemy is within melee range (distance <= 4.5) and line of sight is clear."; break;
                case "APPROACH": desc = "Move toward the enemy; use when the enemy is farther than melee range or line of sight is blocked."; break;
                case "RETREAT": desc = "Move away and disengage; use when own HP is low (<= 6) or the fight is clearly unfavorable."; break;
                case "CLIMB": desc = "Gain height by jumping or pillaring up; use when the enemy is above you or height matters."; break;
                case "LOOK": desc = "Hold position and observe; use only when there is no actionable target."; break;
                default: desc = "Choose this only if it is clearly the best action.";
            }
            criteria.append('"').append(esc(a)).append("\":\"").append(esc(desc)).append('"');
        }
        criteria.append('}');
        String body = "{\"model\":\"" + esc(model) + "\",\"state\":\"" + esc(state == null ? "" : state)
                + "\",\"questions\":{\"action\":{\"type\":\"choice\","
                + "\"instructions\":\"Pick the single best combat action for the next 2 seconds.\","
                + "\"criteria\":" + criteria + "}},\"keep_alive\":\"5m\"}";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(Math.max(10, timeoutSec)))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                String err = "HTTP " + resp.statusCode() + " " + preview(resp.body(), 400);
                fail(err);
                McAgentMod.LOG.warn("[mc-agent] 决策模型返回 {}（{}）", err, endpoint);
                return null;
            }
            String json = resp.body();
            String choice = field(json, "choice");
            if (choice == null) {
                fail("决策模型没有返回 choice: " + preview(json, 300));
                return null;
            }
            choice = choice.trim().toUpperCase(Locale.ROOT);
            boolean valid = false;
            for (String a : allowed) if (a.equalsIgnoreCase(choice)) { valid = true; break; }
            if (!valid) {
                fail("决策模型返回了未允许的动作: " + choice);
                return null;
            }
            double confidence = 0.0;
            java.util.regex.Matcher cm = java.util.regex.Pattern
                    .compile("\"confidence\"\\s*:\\s*([0-9.]+)").matcher(json);
            if (cm.find()) {
                try { confidence = Double.parseDouble(cm.group(1)); } catch (NumberFormatException ignored) { }
            }
            String probs = "{}";
            int pi = json.indexOf("\"probabilities\"");
            if (pi >= 0) {
                int lb = json.indexOf('{', pi);
                int rb = json.indexOf('}', lb);
                if (lb >= 0 && rb > lb) probs = json.substring(lb, rb + 1);
            }
            return new Decision(choice, confidence, probs, System.currentTimeMillis() - t0);
        } catch (Throwable t) {
            fail("请求异常: " + t);
            return null;
        }
    }

    /**
     * 只问一个「撤退/继续」小战术。输入被压成 hp / 距离 / 敌方武器三四个字段，
     * 不把整段战场文本丢给小模型；实测 0.8B 在二元题上比五选一稳定得多。
     */
    public static Decision askMicroRetreat(String model, String state, int timeoutSec) {
        fail("");
        long t0 = System.currentTimeMillis();
        String endpoint = url.endsWith("/api/chat")
                ? url.substring(0, url.length() - "/api/chat".length()) + "/v1/systemone"
                : "http://127.0.0.1:11434/v1/systemone";
        String compact = compactCombatState(state);
        String body = "{\"model\":\"" + esc(model) + "\",\"state\":\"" + esc(compact)
                + "\",\"questions\":{\"retreat\":{\"type\":\"choice\","
                + "\"instructions\":\"Pick the one micro-tactic that fits this state.\","
                + "\"criteria\":{"
                + "\"RETREAT\":\"Own HP is low (6 or less) or the fight is clearly unfavorable.\","
                + "\"CONTINUE\":\"Own HP is healthy enough to keep fighting under the main plan.\""
                + "}}},\"keep_alive\":\"5m\"}";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(Math.max(10, timeoutSec)))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                fail("微决策 HTTP " + resp.statusCode() + " " + preview(resp.body(), 300));
                return null;
            }
            String json = resp.body();
            String choice = field(json, "choice");
            if (choice == null) {
                fail("微决策没有返回 choice: " + preview(json, 300));
                return null;
            }
            choice = choice.trim().toUpperCase(Locale.ROOT);
            if (!"RETREAT".equals(choice) && !"CONTINUE".equals(choice)) {
                fail("微决策返回了未知选项: " + choice);
                return null;
            }
            double confidence = 0.0;
            java.util.regex.Matcher cm = java.util.regex.Pattern
                    .compile("\"confidence\"\\s*:\\s*([0-9.]+)").matcher(json);
            if (cm.find()) {
                try { confidence = Double.parseDouble(cm.group(1)); } catch (NumberFormatException ignored) { }
            }
            String probs = "{}";
            int pi = json.indexOf("\"probabilities\"");
            if (pi >= 0) {
                int lb = json.indexOf('{', pi);
                int rb = json.indexOf('}', lb);
                if (lb >= 0 && rb > lb) probs = json.substring(lb, rb + 1);
            }
            return new Decision(choice, confidence, probs, System.currentTimeMillis() - t0);
        } catch (Throwable t) {
            fail("微决策请求异常: " + t);
            return null;
        }
    }

    /** 从完整的战场文本里抽出小模型需要的最小字段。 */
    private static String compactCombatState(String state) {
        if (state == null) return "";
        int bar = state.indexOf('|');
        String mine = bar >= 0 ? state.substring(0, bar) : state;
        String enemy = bar >= 0 ? state.substring(bar + 1) : "";
        return "you_hp=" + numText(mine, "hp=")
                + " enemy_hp=" + numText(enemy, "hp=")
                + " distance=" + numText(state, "distance=")
                + " enemy_weapon=" + wordText(state, "enemyMainHand=");
    }

    private static String numText(String s, String key) {
        if (s == null) return "?";
        int i = s.indexOf(key);
        if (i < 0) return "?";
        int p = i + key.length();
        int q = p;
        while (q < s.length()) {
            char c = s.charAt(q);
            if ((c >= '0' && c <= '9') || c == '.' || c == '-') q++;
            else break;
        }
        return q > p ? s.substring(p, q) : "?";
    }

    private static String wordText(String s, String key) {
        if (s == null) return "?";
        int i = s.indexOf(key);
        if (i < 0) return "?";
        int p = i + key.length();
        int q = p;
        while (q < s.length()) {
            char c = s.charAt(q);
            if (c == ' ' || c == '|' || c == '\n' || c == '\r') break;
            q++;
        }
        return q > p ? s.substring(p, q) : "?";
    }

    /**
     * 规则兜底：小模型只推翻「撤退」这一个决定，其余动作仍按可解释规则走。
     * 返回 null 表示这段文本不像战斗态势，调用方应回到原来的模型链路。
     */
    public static String ruleAction(String state) {
        if (state == null || !state.contains("you: hp=") || !state.contains("distance=")) return null;
        String hpText = numText(state, "hp=");
        String dText = numText(state, "distance=");
        if ("?".equals(hpText) || "?".equals(dText)) return null;
        double hp, d, dy;
        try {
            hp = Double.parseDouble(hpText);
            d = Double.parseDouble(dText);
            String dyText = numText(state, "dy=");
            dy = "?".equals(dyText) ? 0.0 : Double.parseDouble(dyText);
        } catch (NumberFormatException e) {
            return null;
        }
        boolean los = !state.contains("lineOfSight=false");
        if (hp <= 6.0) return "RETREAT";
        if (!los || d > 4.5) return "APPROACH";
        if (dy > 3.0) return "CLIMB";
        return "ATTACK";
    }

    /* ---------- tiny JSON helpers (no dependency on the project Json class) ---------- */

    private static String extractContent(String json) {
        int i = json.indexOf("\"content\"");
        if (i < 0) return null;
        int q1 = json.indexOf('"', i + 9);
        if (q1 < 0) return null;
        return decodeFromQuote(json, q1);
    }

    /** OpenAI 兼容响应：优先在 choices[0].message.content 里取。 */
    /**
     * 云端响应的统一取文本入口。
     *
     * 【2026-11-22 实测】有的托管端点即使请求里写了 `stream: false`，也会返回
     * SSE 分片（`data: {...}` 一行一片，片里是 `choices[0].delta` 而不是 `message`）。
     * 只读第一片的话，`content` 恰好是空串 —— 表现为「模型什么都没说」，其实是没拼完。
     * 所以这里先判断是不是 SSE，是就把所有分片的 content 拼起来。
     */
    private static String extractCloudText(String body) {
        if (body == null) return null;
        if (body.contains("data:") && body.contains("\"delta\"")) {
            StringBuilder out = new StringBuilder();
            for (String line : body.split("\n")) {
                String t = line.trim();
                if (!t.startsWith("data:")) continue;
                String d = t.substring(5).trim();
                if (d.isEmpty() || d.startsWith("[DONE")) continue;
                String c = extractOpenAiContent(d);
                if (c != null && !c.isEmpty()) out.append(c);
            }
            if (out.length() > 0) return out.toString();
        }
        /*
         * 还有一种更怪的形式：端点把分片原样序列化回来 —— 一个 JSON 里
         * choices[0].delta（而不是 message），甚至多个分片首尾相接。
         * 这时把所有 delta.content 依次拼起来就是完整正文。
         */
        /*
         * 魔搭这类网关会把 message 和 delta 一起塞回来：delta.content 是空串，
         * 真正的正文在 message.content。所以不能取“第一个 content”，
         * 要在整个 body 里找出最长的那个 content 值。
         */
        String best = longestContent(body);
        if (!best.isEmpty()) return best;
        return extractOpenAiContent(body);
    }

    /** 在 body 里扫所有 "content":"..."，返回最长的那个（空串忽略）。 */
    private static String longestContent(String body) {
        String best = "";
        int from = 0;
        while (true) {
            int i = body.indexOf("\"content\"", from);
            if (i < 0) break;
            int colon = body.indexOf(':', i + 9);
            if (colon < 0) break;
            int q = body.indexOf('"', colon + 1);
            if (q < 0) break;
            String v = decodeFromQuote(body, q);
            if (v != null && v.length() > best.length()) best = v;
            from = i + 9;
        }
        return best;
    }

    private static String extractOpenAiContent(String json) {
        int ch = json.indexOf("\"choices\"");
        int i = ch >= 0 ? json.indexOf("\"content\"", ch) : -1;
        if (i < 0) i = json.indexOf("\"content\"");
        if (i < 0) return null;
        int q1 = json.indexOf('"', i + 9);
        if (q1 < 0) return null;
        return decodeFromQuote(json, q1);
    }

    /** 日志用：截断一段文本，附带总长度。 */
    private static String preview(String s, int n) {
        if (s == null) return "null";
        String cut = s.length() <= n ? s : s.substring(0, n) + "…";
        return cut + "（共 " + s.length() + " 字符）";
    }

    /**
     * 取 finish_reason（"length" 表示被 max_tokens 截断，"stop" 表示模型自己想完了）。
     * 只用于日志诊断，取不到就返回 "?"。
     */
    private static String finishReasonOf(String json) {
        int i = json.indexOf("\"finish_reason\"");
        if (i < 0) return "?";
        int q1 = json.indexOf('"', i + 15);
        if (q1 < 0) return "?";
        String v = decodeFromQuote(json, q1);
        return v == null ? "?" : v;
    }

    /**
     * 取出 reasoning_content（推理模型的思维链）。找不到返回 null。
     * 与 extractOpenAiContent 同法：按字面 key 定位后从引号处解码。
     */
    private static String extractOpenAiReasoning(String json) {
        int i = json.indexOf("\"reasoning_content\"");
        if (i < 0) return null;
        int q1 = json.indexOf('"', i + 19);
        if (q1 < 0) return null;
        return decodeFromQuote(json, q1);
    }

    /**
     * 从一段自由文本里捞「最后一个带 action 的 JSON 对象」。
     *
     * 为什么要捞：推理模型常把结论写在思维链末尾（"最终我决定输出 {...}"），
     * 而 content 被 max_tokens 截空。直接把整段思维链丢掉太浪费，
     * 这里做一次括号配对的切片，成功就当成模型输出用。
     */
    private static String salvageActionJson(String text) {
        if (text == null) return null;
        int a = text.lastIndexOf("\"action\"");
        if (a < 0) return null;
        int s = text.lastIndexOf('{', a);
        if (s < 0) return null;
        int depth = 0;
        boolean inStr = false, esc = false;
        for (int p = s; p < text.length(); p++) {
            char c = text.charAt(p);
            if (inStr) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
            } else {
                if (c == '"') inStr = true;
                else if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) return text.substring(s, p + 1);
                }
            }
        }
        return null;
    }

    /** 从某个开引号位置起解出 JSON 字符串（处理常见的转义序列）。 */
    private static String decodeFromQuote(String json, int q1) {
        StringBuilder out = new StringBuilder();
        for (int p = q1 + 1; p < json.length(); p++) {
            char ch = json.charAt(p);
            if (ch == '\\') {
                if (p + 1 >= json.length()) break;
                char n = json.charAt(++p);
                switch (n) {
                    case 'n': out.append('\n'); break;
                    case 't': out.append('\t'); break;
                    case 'r': out.append('\r'); break;
                    case 'u':
                        if (p + 4 < json.length()) {
                            try {
                                out.append((char) Integer.parseInt(json.substring(p + 1, p + 5), 16));
                                p += 4;
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        break;
                    default: out.append(n);
                }
            } else if (ch == '"') {
                break;
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    private static String field(String json, String name) {
        int i = json.indexOf("\"" + name + "\"");
        if (i < 0) return null;
        int c = json.indexOf(':', i);
        if (c < 0) return null;
        int q1 = json.indexOf('"', c);
        if (q1 < 0) return null;
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) return null;
        return json.substring(q1 + 1, q2);
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(' ');
                    else sb.append(c);
            }
        }
        return sb.toString();
    }
}
