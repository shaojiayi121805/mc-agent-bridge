/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 模型工作台 Lua 运行时：模型现场写代码，代码通过 mc.* 调用宿主能力。
 * 与 /lua 的旧沙箱分离：工作台支持通用能力桥（mc.call / mc.get）、可选假人上下文、
 * 参数表与异步任务包装，但不开放文件/网络/进程访问。
 */

package mcagent;

import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.OneArgFunction;
import org.luaj.vm2.lib.VarArgFunction;
import org.luaj.vm2.lib.ZeroArgFunction;
import org.luaj.vm2.lib.jse.JsePlatform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class WorkbenchRuntime {

    private WorkbenchRuntime() {}

    static final int MAX_SCRIPT = 64 * 1024;
    static final int MAX_MS = 120_000;
    static final int DEFAULT_MS = 20_000;

    private static final int INSN_STEP = 2000;
    private static final long MAX_INSNS = 20_000_000L;

    /** 脚本里不能回调的宿主路由：防止递归进入 agent / workbench 本身。 */
    private static final Set<String> BLOCKED_ROUTES = Set.of(
            "/workbench", "/agent", "/agentask", "/brain", "/brainask",
            "/selftest", "/lua", "/sandbox");

    static String run(AgentControl c, String fakeOpt, String script, String label,
                      int ms, Object argsObj, String jobId) {
        return run(c, fakeOpt, script, label, ms, argsObj, jobId, null);
    }

    static String run(AgentControl c, String fakeOpt, String script, String label,
                      int ms, Object argsObj, String jobId, String rewardRoundId) {
        long t0 = System.currentTimeMillis();
        int budgetMs = ms <= 0 ? DEFAULT_MS : Math.max(500, Math.min(MAX_MS, ms));
        String fake = fakeOpt == null || fakeOpt.isBlank() ? null : fakeOpt.trim();
        String safeLabel = label == null || label.isBlank() ? "inline" : label;
        if (fake != null && c.findFake(fake) == null) {
            return errorJson(jobId, safeLabel, fake, "没有假人 " + fake, t0);
        }
        if (script == null || script.trim().isEmpty()) {
            return errorJson(jobId, safeLabel, fake, "脚本是空的", t0);
        }
        if (script.length() > MAX_SCRIPT) {
            return errorJson(jobId, safeLabel, fake,
                    "脚本 " + script.length() + " 字符，超过上限 " + MAX_SCRIPT, t0);
        }

        ScriptLog log = new ScriptLog();
        long deadline = t0 + budgetMs;
        Globals g = JsePlatform.debugGlobals();

        for (String k : new String[]{"os", "io", "package", "luajava", "require",
                "dofile", "loadfile", "load", "collectgarbage"}) {
            g.set(k, LuaValue.NIL);
        }

        final long[] ticks = new long[]{0L};
        g.set("__wb_budget", new ZeroArgFunction() {
            @Override
            public LuaValue call() {
                ticks[0]++;
                if (ticks[0] * INSN_STEP > MAX_INSNS) {
                    throw new LuaError("指令预算超限（" + MAX_INSNS + " 条）");
                }
                if (System.currentTimeMillis() > deadline) {
                    throw new LuaError("执行超时（" + budgetMs + " ms）");
                }
                return LuaValue.NIL;
            }
        });

        String err = null;
        String returned = null;
        try {
            g.load("debug.sethook(__wb_budget, '', " + INSN_STEP + ")", "=budget").call();
        } catch (Throwable t) {
            err = "安装预算钩子失败: " + t;
        }
        g.set("debug", LuaValue.NIL);
        g.set("__wb_budget", LuaValue.NIL);

        LuaTable argsTable = argsToLua(argsObj);

        if (err == null) {
            try {
                LuaTable mc = fake != null ? LuaApi.build(c, fake, log) : new LuaTable();
                attach(mc, c, log, deadline, argsTable, fake, rewardRoundId);
                g.set("mc", mc);
            } catch (Throwable t) {
                err = "构建 mc API 失败: " + t;
            }
        }

        if (err == null) {
            try {
                LuaValue chunk = g.load(script, "=" + safeLabel);
                LuaValue r = chunk.call();
                if (!r.isnil()) returned = r.tojstring();
            } catch (LuaError e) {
                err = e.getMessage();
            } catch (Throwable t) {
                err = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }

        long cost = System.currentTimeMillis() - t0;
        List<String> lines = log.snapshot();
        StringBuilder sb = new StringBuilder();
        sb.append('{')
                .append("\"ok\":").append(err == null ? "\"true\"" : "\"false\"")
                .append(",\"jobId\":").append(Json.q(jobId))
                .append(",\"label\":").append(Json.q(safeLabel))
                .append(",\"fake\":").append(fake == null ? "null" : Json.q(fake))
                .append(",\"ms\":").append(cost)
                .append(",\"instructions\":").append(ticks[0] * INSN_STEP)
                .append(",\"returned\":").append(returned == null ? "null" : Json.q(returned))
                .append(",\"error\":").append(err == null ? "null" : Json.q(err))
                .append(",\"logs\":").append(log.toJsonArray())
                .append('}');
        return sb.toString();
    }

    private static String errorJson(String jobId, String label, String fake, String error, long t0) {
        return "{\"ok\":\"false\",\"jobId\":" + Json.q(jobId)
                + ",\"label\":" + Json.q(label)
                + ",\"fake\":" + (fake == null ? "null" : Json.q(fake))
                + ",\"ms\":" + (System.currentTimeMillis() - t0)
                + ",\"returned\":null,\"error\":" + Json.q(error) + ",\"logs\":[]}";
    }

    private static void attach(LuaTable mc, AgentControl c, ScriptLog log, long deadline,
                               LuaTable argsTable, String fake, String rewardRoundId) {
        mc.set("log", new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs a) {
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i <= a.narg(); i++) {
                    if (i > 1) sb.append('\t');
                    sb.append(a.arg(i).tojstring());
                }
                log.add(sb.toString());
                return LuaValue.NIL;
            }
        });

        mc.set("sleep", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue v) {
                double s = Math.max(0.0, Math.min(60.0, v.checkdouble()));
                long ms = (long) (s * 1000);
                if (System.currentTimeMillis() + ms > deadline) {
                    throw new LuaError("sleep 超出本次运行时间预算");
                }
                try {
                    Thread.sleep(ms);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new LuaError("sleep 被中断");
                }
                return LuaValue.NIL;
            }
        });

        mc.set("fake", fake == null ? LuaValue.NIL : LuaValue.valueOf(fake));
        mc.set("args", argsTable);
        mc.set("arg", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue v) {
                return argsTable.get(v.checkjstring());
            }
        });

        /* 通用能力桥：直接复用 CapabilityRegistry，保证与 HTTP / MCP 同一套校验。 */
        VarArgFunction call = new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs a) {
                String name = a.arg(1).checkjstring().trim();
                if (name.startsWith("workbench_")) {
                    throw new LuaError("工作台脚本内不能递归调用能力: " + name);
                }
                LuaTable at = a.arg(2).istable() ? a.arg(2).checktable() : new LuaTable();
                Map<String, String> args = luaToMap(at);
                String res = CapabilityRegistry.INSTANCE.call(name, args);
                return jsonToLua(res);
            }
        };
        mc.set("call", call);
        mc.set("cap", call);

        /* 通用路由桥：能用 GET 查的只读/控制路由都可以调，但禁止重入工作台。 */
        VarArgFunction get = new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs a) {
                String path = a.arg(1).checkjstring().trim();
                if (!path.startsWith("/")) path = "/" + path;
                for (String blocked : BLOCKED_ROUTES) {
                    if (path.equals(blocked) || path.startsWith(blocked + "/")) {
                        throw new LuaError("工作台脚本不能调用路由: " + path);
                    }
                }
                LuaTable qt = a.arg(2).istable() ? a.arg(2).checktable() : new LuaTable();
                Map<String, String> q = luaToMap(qt);
                String res = AgentApi.dispatch("GET", path, q, null);
                return jsonToLua(res);
            }
        };
        mc.set("get", get);
        mc.set("route", get);

        mc.set("cmd", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue cmd) {
                String s = cmd.checkjstring();
                log.add("cmd: " + s);
                String r = c.runCommandAsServer(s);
                return LuaValue.valueOf(r == null ? "" : r);
            }
        });

        /* 本轮奖励/惩罚：mc.reward(delta, note?) 追加手调分，mc.outcome(ok, note?) 标记目标成败 */
        mc.set("reward", new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs a) {
                if (rewardRoundId == null) return LuaValue.FALSE;
                double delta = a.arg(1).checkdouble();
                String note = a.narg() >= 2 && !a.arg(2).isnil() ? a.arg(2).tojstring() : "";
                boolean ok = RewardSystem.addManual(rewardRoundId, delta, note);
                log.add("reward " + (ok ? "ok" : "miss") + ": " + delta + (note.isEmpty() ? "" : " (" + note + ")"));
                return LuaValue.valueOf(ok);
            }
        });
        mc.set("outcome", new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs a) {
                if (rewardRoundId == null) return LuaValue.FALSE;
                boolean ok = a.arg(1).checkboolean();
                String note = a.narg() >= 2 && !a.arg(2).isnil() ? a.arg(2).tojstring() : "";
                boolean set = RewardSystem.setOutcome(rewardRoundId, ok, note);
                log.add("outcome " + (set ? "ok" : "miss") + ": " + ok + (note.isEmpty() ? "" : " (" + note + ")"));
                return LuaValue.valueOf(set);
            }
        });
    }

    private static Map<String, String> luaToMap(LuaTable t) {
        Map<String, String> out = new LinkedHashMap<>();
        if (t == null) return out;
        LuaValue k = LuaValue.NIL;
        while (true) {
            Varargs n = t.next(k);
            k = n.arg1();
            if (k.isnil()) break;
            LuaValue v = n.arg(2);
            if (v.isnil()) continue;
            String value;
            if (v.isboolean()) value = v.toboolean() ? "true" : "false";
            else value = v.tojstring();
            out.put(k.tojstring(), value);
        }
        return out;
    }

    static LuaTable argsToLua(Object argsObj) {
        Object parsed = argsObj;
        if (argsObj instanceof String s) {
            String t = s.trim();
            if (t.startsWith("{") || t.startsWith("[")) {
                try {
                    parsed = McpServer.parse(t);
                } catch (Throwable ignored) {
                    parsed = s;
                }
            } else if (!t.isEmpty()) {
                Map<String, Object> wrap = new LinkedHashMap<>();
                wrap.put("value", s);
                parsed = wrap;
            }
        }
        LuaValue v = jsonToLua(parsed);
        return v.istable() ? v.checktable() : new LuaTable();
    }

    static LuaValue jsonToLua(Object o) {
        if (o == null) return LuaValue.NIL;
        if (o instanceof Boolean b) return LuaValue.valueOf(b);
        if (o instanceof Number n) return LuaValue.valueOf(n.doubleValue());
        if (o instanceof String s) return LuaValue.valueOf(s);
        if (o instanceof Map<?, ?> m) {
            LuaTable t = new LuaTable();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    t.set(String.valueOf(e.getKey()), jsonToLua(e.getValue()));
                }
            }
            return t;
        }
        if (o instanceof List<?> l) {
            LuaTable t = new LuaTable();
            int i = 1;
            for (Object item : l) t.set(i++, jsonToLua(item));
            return t;
        }
        return LuaValue.valueOf(String.valueOf(o));
    }

    private static LuaValue jsonToLua(String json) {
        if (json == null) return LuaValue.NIL;
        try {
            return jsonToLua(McpServer.parse(json));
        } catch (Throwable ignored) {
            return LuaValue.valueOf(json);
        }
    }
}
