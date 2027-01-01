package mcagent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 服务端（JSON-RPC 2.0 over HTTP）。
 *
 * <p>入口：POST http://127.0.0.1:25599/mcp 。支持 initialize / tools/list / tools/call / ping。
 * 每个工具最终翻译成本模组已有的 GET 路由，因此权限、边界、日志与直接调用完全一致。</p>
 */
final class McpServer {

    private McpServer() {
    }

    private static final String VERSION = "1.20.0";

    /* --------------------------- 工具表 --------------------------- */

    private static String p(String n, String t, String d) {
        return "\"" + n + "\":{\"type\":\"" + t + "\",\"description\":\"" + Json.esc(d) + "\"}";
    }

    private static String tool(String name, String desc, String props, String required) {
        return "{\"name\":\"" + name + "\",\"description\":\"" + Json.esc(desc)
                + "\",\"inputSchema\":{\"type\":\"object\",\"properties\":{" + props
                + "},\"required\":[" + required + "]}}";
    }

    private static final String TOOLS = "[" + String.join(",", new String[]{
            tool("mc_status", "服务器与模组状态：tick、端口、是否 ready。", "", ""),
            tool("mc_players", "列出当前所有假人及坐标、血量。", "", ""),
            tool("mc_spawn", "在指定坐标召唤一个 Carpet 假人。",
                    p("name", "string", "假人名，字母数字") + ","
                            + p("x", "number", "x 坐标") + ","
                            + p("y", "number", "y 坐标") + ","
                            + p("z", "number", "z 坐标"),
                    "\"name\""),
            tool("mc_kit", "给一个假人整套发装备（10 条命令一次执行）。",
                    p("target", "string", "假人名"), "\"target\""),
            tool("mc_fight", "让假人追击并攻击一个目标若干秒。",
                    p("name", "string", "假人名") + ","
                            + p("target", "string", "目标名或实体类型") + ","
                            + p("seconds", "number", "持续秒数 1..30"),
                    "\"name\",\"target\""),
            tool("mc_walk", "让假人寻路走到坐标（提交即返回，需轮询位置）。",
                    p("name", "string", "假人名") + ","
                            + p("x", "number", "x") + "," + p("y", "number", "y") + "," + p("z", "number", "z"),
                    "\"name\",\"x\",\"y\",\"z\""),
            tool("mc_sandbox", "在受限沙箱里跑一段分号分隔的计划，例：walk:1010,151,1033; wait:1; attack:SB4,3。",
                    p("name", "string", "假人名") + ","
                            + p("plan", "string", "分号分隔的步骤") + ","
                            + p("max", "number", "最大步数，默认 12"),
                    "\"name\",\"plan\""),
            tool("mc_lua", "在真 Lua 沙箱里跑脚本（LuaJ；os/io/luajava 不可用，有指令+时间预算）。script 与 file 二选一。",
                    p("name", "string", "假人名") + ","
                            + p("script", "string", "Lua 源码") + ","
                            + p("file", "string", "mc-agent/lua/ 下的脚本名") + ","
                            + p("ms", "number", "时间预算毫秒，默认 20000"),
                    "\"name\""),
            tool("mc_skills", "列出全部技能包名字与标题。", "", ""),
            tool("mc_skill", "取一个技能包全文（带步骤与验收标准）。",
                    p("name", "string", "技能包名，如 blaze_rods"), "\"name\""),
            tool("mc_api", "调用任意已有 GET 路由（高级用法，参数拼进 query）。",
                    p("path", "string", "路由，如 /scan") + ","
                            + p("query", "string", "query string，如 radius=8&name=Bot1"),
                    "\"path\""),
            tool("mc_workbench_guide", "模型工作台使用说明（写 Lua 代码前先读）。", "", ""),
            tool("mc_workbench_status", "模型工作台状态、脚本目录与运行中任务。", "", ""),
            tool("mc_workbench_files", "列出工作台 scripts/ 下的脚本文件。", "", ""),
            tool("mc_workbench_read", "读取工作台脚本内容。",
                    p("path", "string", "相对 scripts/ 的路径，如 main.lua"), "\"path\""),
            tool("mc_workbench_write", "保存/覆盖工作台脚本（旧版本自动备份）。",
                    p("path", "string", "相对 scripts/ 的路径，如 main.lua") + ","
                            + p("content", "string", "完整脚本内容") + ","
                            + p("append", "string", "true/false，是否追加"),
                    "\"path\",\"content\""),
            tool("mc_workbench_run", "运行工作台 Lua 脚本（path 或 source 二选一；可异步）。",
                    p("path", "string", "脚本路径，如 main.lua") + ","
                            + p("source", "string", "内联 Lua 源码（与 path 二选一）") + ","
                            + p("name", "string", "可选：绑定假人名") + ","
                            + p("args", "string", "可选：JSON 字符串参数表") + ","
                            + p("ms", "string", "时间预算毫秒，默认 20000，最大 120000") + ","
                            + p("async", "string", "true/false，异步运行"),
                    ""),
            tool("mc_workbench_job", "查看某次工作台运行结果与日志。",
                    p("id", "string", "jobId，如 wb-..."), "\"id\""),
            tool("mc_workbench_jobs", "查看最近工作台运行摘要。",
                    p("limit", "string", "返回条数 1..100，默认 20"), ""),
            tool("mc_reward_guide", "奖励/惩罚机制说明（权重、接口、脚本函数）。", "", ""),
            tool("mc_reward_start", "开始一个奖励回合（绑定假人；同假人旧回合自动结束）。",
                    p("name", "string", "假人名（可省略）") + ","
                            + p("goal", "string", "这一轮的目标描述") + ","
                            + p("x", "string", "目标点 x（可选）") + ","
                            + p("y", "string", "目标点 y（可选）") + ","
                            + p("z", "string", "目标点 z（可选）"), ""),
            tool("mc_reward_finish", "结束奖励回合并返回 reward 对象（score/sign/components）。",
                    p("id", "string", "roundId，如 rw-...") + ","
                            + p("success", "string", "true/false，本轮目标是否完成") + ","
                            + p("reason", "string", "原因说明（可选）"), "\"id\""),
            tool("mc_reward_status", "查看某回合当前/已保存的 reward。",
                    p("id", "string", "roundId，如 rw-..."), "\"id\""),
            tool("mc_reward_active", "列出进行中的奖励回合。", "", ""),
            tool("mc_reward_rounds", "查看最近历史奖励回合摘要。",
                    p("limit", "string", "返回条数 1..100，默认 20"), "")
    }) + "]";

    /* --------------------------- 入口 --------------------------- */

    static String handle(String body) {
        Object root;
        try {
            root = parse(body == null ? "" : body);
        } catch (Exception e) {
            return error(null, -32700, "JSON 解析失败：" + e.getMessage());
        }
        if (!(root instanceof Map)) return error(null, -32600, "请求必须是 JSON 对象");
        Map<?, ?> req = (Map<?, ?>) root;
        Object id = req.get("id");
        Object m = req.get("method");
        if (!(m instanceof String)) return error(id, -32600, "缺少 method");
        String method = (String) m;

        switch (method) {
            case "initialize":
                return ok(id, "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{\"tools\":{}},"
                        + "\"serverInfo\":{\"name\":\"mc-agent\",\"version\":\"" + VERSION + "\"}}");
            case "notifications/initialized":
            case "initialized":
                return "{}";
            case "ping":
                return ok(id, "{}");
            case "tools/list":
                return ok(id, "{\"tools\":" + TOOLS + "}");
            case "tools/call":
                return callTool(id, req);
            default:
                return error(id, -32601, "未知方法：" + method);
        }
    }

    private static String callTool(Object id, Map<?, ?> req) {
        Object paramsObj = req.get("params");
        if (!(paramsObj instanceof Map)) return error(id, -32602, "params 必须是对象");
        Map<?, ?> params = (Map<?, ?>) paramsObj;
        Object nm = params.get("name");
        if (!(nm instanceof String)) return error(id, -32602, "缺少工具名");
        String name = (String) nm;
        Map<String, String> args = new LinkedHashMap<>();
        Object a = params.get("arguments");
        if (a instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) a).entrySet()) {
                if (e.getValue() == null) continue;
                args.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }

        String path;
        Map<String, String> q = new LinkedHashMap<>();
        switch (name) {
            case "mc_status":
                path = "/status";
                break;
            case "mc_players":
                path = "/players";
                break;
            case "mc_spawn":
                path = "/spawn";
                copy(args, q, "name", "x", "y", "z");
                break;
            case "mc_kit":
                path = "/kit";
                copy(args, q, "target");
                break;
            case "mc_fight":
                path = "/fight";
                copy(args, q, "name", "target", "seconds");
                break;
            case "mc_walk":
                path = "/walk";
                copy(args, q, "name", "x", "y", "z");
                break;
            case "mc_sandbox":
                path = "/sandbox";
                copy(args, q, "name", "plan", "max");
                break;
            case "mc_lua":
                path = "/lua";
                copy(args, q, "name", "script", "file", "ms");
                break;
            case "mc_skills":
                path = "/skills";
                break;
            case "mc_skill":
                path = "/skill";
                copy(args, q, "name");
                break;
            case "mc_api":
                path = args.getOrDefault("path", "");
                if (!path.startsWith("/")) path = "/" + path;
                String extra = args.get("query");
                if (extra != null && !extra.isEmpty()) {
                    for (String kv : extra.split("&")) {
                        if (kv.isEmpty()) continue;
                        int eq = kv.indexOf('=');
                        if (eq < 0) q.put(kv, "");
                        else q.put(kv.substring(0, eq), kv.substring(eq + 1));
                    }
                }
                break;
            case "mc_workbench_guide":
                path = "/workbench/guide";
                break;
            case "mc_workbench_status":
                path = "/workbench/status";
                break;
            case "mc_workbench_files":
                path = "/workbench/files";
                break;
            case "mc_workbench_read":
                path = "/workbench/file";
                copy(args, q, "path");
                break;
            case "mc_workbench_write":
                path = "/workbench/save";
                copy(args, q, "path", "content", "append");
                break;
            case "mc_workbench_run":
                path = "/workbench/run";
                copy(args, q, "path", "source", "name", "fake", "args", "ms", "async", "reward");
                break;
            case "mc_workbench_job":
                path = "/workbench/job";
                copy(args, q, "id");
                break;
            case "mc_workbench_jobs":
                path = "/workbench/jobs";
                copy(args, q, "limit");
                break;
            case "mc_reward_guide":
                path = "/reward/guide";
                break;
            case "mc_reward_start":
                path = "/reward/start";
                copy(args, q, "name", "fake", "goal", "x", "y", "z", "goalX", "goalY", "goalZ");
                break;
            case "mc_reward_finish":
                path = "/reward/finish";
                copy(args, q, "id", "success", "reason", "note");
                break;
            case "mc_reward_status":
                path = "/reward/status";
                copy(args, q, "id");
                break;
            case "mc_reward_active":
                path = "/reward/active";
                break;
            case "mc_reward_rounds":
                path = "/reward/rounds";
                copy(args, q, "limit");
                break;
            default:
                return error(id, -32602, "未知工具：" + name);
        }

        String text = AgentApi.dispatch("GET", path, q, null);
        String result = "{\"content\":[{\"type\":\"text\",\"text\":" + Json.q(text)
                + "}],\"isError\":false}";
        return ok(id, result);
    }

    private static void copy(Map<String, String> from, Map<String, String> to, String... keys) {
        for (String k : keys) {
            String v = from.get(k);
            if (v != null) to.put(k, v);
        }
    }

    private static String ok(Object id, String resultJson) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idJson(id) + ",\"result\":" + resultJson + "}";
    }

    private static String error(Object id, int code, String msg) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idJson(id)
                + ",\"error\":{\"code\":" + code + ",\"message\":" + Json.q(msg) + "}}";
    }

    private static String idJson(Object id) {
        if (id == null) return "null";
        if (id instanceof String) return Json.q((String) id);
        if (id instanceof Number) {
            double d = ((Number) id).doubleValue();
            return d == Math.floor(d) && !Double.isInfinite(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
        return Json.q(String.valueOf(id));
    }

    /* --------------------------- 迷你 JSON 解析 --------------------------- */

    static Object parse(String s) {
        Parser p = new Parser(s);
        Object v = p.value();
        p.ws();
        if (p.i < s.length()) throw new IllegalArgumentException("位置 " + p.i + " 有多余字符");
        return v;
    }

    private static final class Parser {
        private final String s;
        private int i;

        Parser(String s) {
            this.s = s;
        }

        void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        Object value() {
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("意外结尾");
            char c = s.charAt(i);
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (c == 't') { literal("true"); return Boolean.TRUE; }
            if (c == 'f') { literal("false"); return Boolean.FALSE; }
            if (c == 'n') { literal("null"); return null; }
            return number();
        }

        void literal(String lit) {
            if (!s.startsWith(lit, i)) throw new IllegalArgumentException("位置 " + i + " 期望 " + lit);
            i += lit.length();
        }

        Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++;
            ws();
            if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
            while (true) {
                ws();
                String k = string();
                ws();
                if (i >= s.length() || s.charAt(i) != ':') throw new IllegalArgumentException("位置 " + i + " 缺少冒号");
                i++;
                m.put(k, value());
                ws();
                if (i >= s.length()) throw new IllegalArgumentException("对象未闭合");
                char c = s.charAt(i++);
                if (c == '}') return m;
                if (c != ',') throw new IllegalArgumentException("位置 " + (i - 1) + " 期望 , 或 }");
            }
        }

        List<Object> array() {
            List<Object> l = new ArrayList<>();
            i++;
            ws();
            if (i < s.length() && s.charAt(i) == ']') { i++; return l; }
            while (true) {
                l.add(value());
                ws();
                if (i >= s.length()) throw new IllegalArgumentException("数组未闭合");
                char c = s.charAt(i++);
                if (c == ']') return l;
                if (c != ',') throw new IllegalArgumentException("位置 " + (i - 1) + " 期望 , 或 ]");
            }
        }

        String string() {
            if (s.charAt(i) != '"') throw new IllegalArgumentException("位置 " + i + " 期望字符串");
            i++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw new IllegalArgumentException("字符串未闭合");
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c != '\\') { sb.append(c); continue; }
                if (i >= s.length()) throw new IllegalArgumentException("转义未完成");
                char e = s.charAt(i++);
                switch (e) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw new IllegalArgumentException("\\u 不完整");
                        sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                        break;
                    default:
                        throw new IllegalArgumentException("未知转义 \\" + e);
                }
            }
        }

        Double number() {
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (start == i) throw new IllegalArgumentException("位置 " + i + " 不是合法值");
            return Double.valueOf(s.substring(start, i));
        }
    }
}

