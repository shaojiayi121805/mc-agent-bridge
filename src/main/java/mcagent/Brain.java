/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 * 本文件由 McAgentMod.java 单文件版拆分而来（2026-12-02）。
 */

package mcagent;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * 云端大模型接入：只保留一个 OpenAI 兼容的 /chat/completions 端点。
 * 配置项为 brain.apiKey / brain.baseUrl / brain.apiModel（默认 DeepSeek）。
 */
final class Brain {

    private static volatile String apiKey = "";
    private static volatile String apiBase = "https://api.deepseek.com/v1";
    private static volatile String apiModel = "deepseek-chat";
    private static volatile boolean loggedFailure = false;

    /**
     * 最近一次模型调用的失败原因（HTTP 状态码/响应体/异常）。
     * 用 ThreadLocal 是因为内置 agent 与 /brainask 可能并发调用，不能互相覆盖。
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
             * 强制 HTTP/1.1。托管端点（如魔搭）用默认 HTTP/2 可能卡住不返回；
             * 同一请求换 HTTP/1.1 几秒就出结果。
             */
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private Brain() {
    }

    /** 配置云端 API：空值不覆盖默认。 */
    public static void configure(String key, String base, String model) {
        if (key != null) apiKey = key.trim();
        if (base != null && !base.trim().isEmpty()) apiBase = base.trim();
        if (model != null && !model.trim().isEmpty()) apiModel = model.trim();
        loggedFailure = false;
    }

    public static boolean hasApiKey() {
        return !apiKey.isEmpty();
    }

    public static String maskedKey() {
        if (apiKey.isEmpty()) return "(未设置)";
        int n = apiKey.length();
        if (n <= 8) return "****";
        return apiKey.substring(0, 4) + "****" + apiKey.substring(n - 4);
    }

    public static String apiBase() {
        return apiBase;
    }

    public static String model() {
        return apiModel;
    }

    public static String providerName() {
        return "cloud";
    }

    private static String endpoint() {
        String base = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
        return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
    }

    private static String chooseModel(String requested) {
        if (requested != null && !requested.trim().isEmpty()) return requested.trim();
        return apiModel;
    }

    private static boolean isReasoner(String model) {
        return model != null && model.toLowerCase(Locale.ROOT).contains("reasoner");
    }

    private static int scaleTokens(int tokens, String model) {
        int v = Math.max(16, tokens);
        return isReasoner(model) ? v * 2 : v;
    }

    /** 单轮请求：返回模型输出正文，失败返回 null 并把原因写入 lastError()。 */
    public static String askRaw(String model, String system, String user, int maxTokens, int timeoutSec) {
        fail("");
        if (apiKey.isEmpty()) {
            fail("未配置 brain.apiKey（请按 F9 在设置界面填写云端 API Key）");
            return null;
        }
        String m = chooseModel(model);
        String body = "{"
                + "\"model\":\"" + esc(m) + "\","
                + "\"stream\":false,"
                + (isReasoner(m) ? "" : "\"temperature\":0.7,")
                + "\"max_tokens\":" + scaleTokens(maxTokens, m) + ","
                + "\"messages\":["
                + "{\"role\":\"system\",\"content\":\"" + esc(system) + "\"},"
                + "{\"role\":\"user\",\"content\":\"" + esc(user) + "\"}"
                + "]}";
        String ep = endpoint();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(ep))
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
                McAgentMod.LOG.warn("[mc-agent] 云端模型返回 {}（{}），检查 baseUrl / 模型名 / 余额", err, ep);
                return null;
            }
            return extractCloudText(resp.body());
        } catch (Throwable t) {
            fail("请求异常: " + t);
            if (!loggedFailure) {
                loggedFailure = true;
                McAgentMod.LOG.warn("[mc-agent] 云端模型请求失败：{}（endpoint={}）", t.toString(), ep);
            }
            return null;
        }
    }

    /**
     * 多轮对话（内置 agent 回路专用）：messages 每项 {role, content}，返回模型输出原文。
     */
    public static String chat(String model, List<String[]> messages, int maxTokens, int timeoutSec) {
        fail("");
        if (apiKey.isEmpty()) {
            fail("未配置 brain.apiKey（请按 F9 在设置界面填写云端 API Key）");
            return null;
        }
        StringBuilder msgs = new StringBuilder();
        for (int i = 0; i < messages.size(); i++) {
            if (i > 0) msgs.append(',');
            String[] m = messages.get(i);
            msgs.append("{\"role\":\"").append(esc(m[0]))
                    .append("\",\"content\":\"").append(esc(m[1])).append("\"}");
        }
        String m = chooseModel(model);
        int mt = scaleTokens(maxTokens, m);
        String ep = endpoint();
        String body = "{\"model\":\"" + esc(m) + "\",\"stream\":false,"
                + (isReasoner(m) ? "" : "\"temperature\":0.6,")
                + "\"max_tokens\":" + mt
                + ",\"messages\":[" + msgs + "]}";
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(ep))
                    .timeout(Duration.ofSeconds(Math.max(timeoutSec, 20)))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            HttpResponse<String> resp = CLIENT.send(b.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            /*
             * 免费/低价端点常按 RPM 限流（实测魔搭 429）：一次 agent 回合要好几步，
             * 连着打很容易撞上。429 就退避重试，别把 429 当成“模型没说话”报给玩家。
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
                McAgentMod.LOG.warn("[mc-agent] agent 模型返回 {}（{}）", err, ep);
                return null;
            }
            String out = extractCloudText(resp.body());
            /*
             * 推理模型的思维链也算 max_tokens。额度给少了的表现不是报错，而是
             * HTTP 200 + content 为空；尽量从思维链末尾捞出带 action 的 JSON。
             */
            if ((out == null || out.trim().isEmpty()) && resp.body().contains("reasoning_content")) {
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

    /**
     * 云端响应的统一取文本入口：兼容 SSE 分片、message/delta 混用与多个 content 字段。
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
        String best = longestContent(body);
        if (!best.isEmpty()) return best;
        return extractOpenAiContent(body);
    }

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

    private static String preview(String s, int n) {
        if (s == null) return "null";
        String cut = s.length() <= n ? s : s.substring(0, n) + "…";
        return cut + "（共 " + s.length() + " 字符）";
    }

    private static String finishReasonOf(String json) {
        int i = json.indexOf("\"finish_reason\"");
        if (i < 0) return "?";
        int q1 = json.indexOf('"', i + 15);
        if (q1 < 0) return "?";
        String v = decodeFromQuote(json, q1);
        return v == null ? "?" : v;
    }

    private static String extractOpenAiReasoning(String json) {
        int i = json.indexOf("\"reasoning_content\"");
        if (i < 0) return null;
        int q1 = json.indexOf('"', i + 19);
        if (q1 < 0) return null;
        return decodeFromQuote(json, q1);
    }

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
