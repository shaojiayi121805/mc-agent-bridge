package mcagent;

import carpet.patches.EntityPlayerMPFake;

import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.lib.ZeroArgFunction;
import org.luaj.vm2.lib.jse.JsePlatform;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * 真 Lua 沙箱（LuaJ 3.0.1）。
 *
 * 设计取舍：
 *   - 只装载 base/table/string/math 这些纯计算库；os/io/package/luajava/require/
 *     dofile/loadfile 全部抹掉，脚本碰不到文件系统和进程。
 *   - 用 DebugLib 的 sethook 装一个每 2000 条指令触发一次的预算函数，同时卡
 *     墙钟时间和指令总数，死循环跑不飞。
 *   - 装完 hook 立刻把 debug 表和预算函数本身也从全局抹掉，脚本没法 sethook("") 关掉它。
 *   - 动作全部走 {@link LuaApi} → AgentControl，和 HTTP 口是同一套实现。
 *
 * 这个类只负责"跑"；参数校验、假人存在性在 AgentControl.lua() 里做。
 */
final class LuaSandbox {

    /** 单次脚本最长执行时间上限（毫秒），防止调用方传个离谱的值。 */
    static final int MAX_MS = 120_000;
    /** 默认预算。 */
    static final int DEFAULT_MS = 20_000;
    /** 指令预算：每 2000 条指令记一次，超过这个数就中止。 */
    private static final int INSN_STEP = 2000;
    private static final long MAX_INSNS = 20_000_000L;
    /** 脚本源码长度上限。 */
    static final int MAX_SCRIPT = 64 * 1024;

    private LuaSandbox() {}

    static String run(AgentControl c, String fake, String script, String label, int ms) {
        long t0 = System.currentTimeMillis();
        int budgetMs = Math.max(500, Math.min(MAX_MS, ms));
        ScriptLog log = new ScriptLog();
        long deadline = t0 + budgetMs;

        Globals g = JsePlatform.debugGlobals();

        /* 1) 拆掉所有能碰系统的东西 */
        for (String k : new String[]{"os", "io", "package", "luajava", "require",
                "dofile", "loadfile", "load", "collectgarbage"}) {
            g.set(k, LuaValue.NIL);
        }

        /* 2) 指令 + 时间双预算 */
        final long[] ticks = new long[]{0L};
        g.set("__budget", new ZeroArgFunction() {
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
            g.load("debug.sethook(__budget, '', " + INSN_STEP + ")", "=budget").call();
        } catch (Throwable t) {
            err = "安装预算钩子失败: " + t;
        }
        /* 钩子已装好，把开关收走 */
        g.set("debug", LuaValue.NIL);
        g.set("__budget", LuaValue.NIL);

        /* 3) 挂 mc 表 */
        if (err == null) {
            try {
                g.set("mc", LuaApi.build(c, fake, log));
            } catch (Throwable t) {
                err = "构建 mc API 失败: " + t;
            }
        }

        /* 4) 跑 */
        if (err == null) {
            try {
                LuaValue chunk = g.load(script, "=" + label);
                LuaValue r = chunk.call();
                if (!r.isnil()) {
                    returned = r.tojstring();
                }
            } catch (LuaError e) {
                err = e.getMessage();
            } catch (Throwable t) {
                err = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }

        long cost = System.currentTimeMillis() - t0;
        List<String> lines = log.snapshot();

        /* 5) 落盘留痕（脚本 + 结果），失败不影响返回 */
        try {
            appendAudit(c, fake, label, script, err, returned, cost, lines);
        } catch (Throwable ignored) {
        }

        StringBuilder sb = new StringBuilder();
        sb.append('{')
          .append("\"ok\":").append(err == null ? "\"true\"" : "\"false\"")
          .append(",\"fake\":").append(Json.q(fake))
          .append(",\"label\":").append(Json.q(label))
          .append(",\"ms\":").append(cost)
          .append(",\"instructions\":").append(ticks[0] * INSN_STEP)
          .append(",\"returned\":").append(returned == null ? "null" : Json.q(returned))
          .append(",\"error\":").append(err == null ? "null" : Json.q(err))
          .append(",\"logs\":").append(log.toJsonArray())
          .append('}');
        return sb.toString();
    }

    private static void appendAudit(AgentControl c, String fake, String label, String script,
                                    String err, String returned, long cost, List<String> lines) throws Exception {
        EntityPlayerMPFake fp = c.findFake(fake);
        if (fp == null) return;
        var srv = ((net.minecraft.server.level.ServerLevel) fp.level()).getServer();
        Path dir = srv.getServerDirectory().resolve("mc-agent");
        Files.createDirectories(dir);
        StringBuilder sb = new StringBuilder();
        sb.append("==== ").append(java.time.Instant.now()).append(" fake=").append(fake)
          .append(" label=").append(label).append(" ms=").append(cost)
          .append(" ok=").append(err == null).append('\n');
        sb.append("--- script ---\n").append(script).append('\n');
        if (!lines.isEmpty()) {
            sb.append("--- logs ---\n");
            for (String l : lines) sb.append(l).append('\n');
        }
        if (returned != null) sb.append("--- returned ---\n").append(returned).append('\n');
        if (err != null) sb.append("--- error ---\n").append(err).append('\n');
        Files.writeString(dir.resolve("lua.log"), sb.toString(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}

