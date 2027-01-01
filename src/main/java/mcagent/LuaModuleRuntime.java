/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 模块专用 Lua 运行时：与 /lua 的动作沙箱分开。
 * 模块只拿到纯数据 observation，不允许 sleep、文件、网络、进程；每次调用有指令与墙钟双预算。
 */

package mcagent;

import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.lib.ZeroArgFunction;
import org.luaj.vm2.lib.jse.JsePlatform;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 一个模块脚本的加载与受限调用。 */
final class LuaModuleRuntime {

    private static final int INSN_STEP = 1000;
    private static final long MAX_INSNS = 2_000_000L;
    /* 单 tick 最多 50ms；超过就判超时并回退模板，别把服务器卡死 */
    private static final long MAX_MS = 50L;

    private final Globals g;
    private final LuaValue chunk;
    private final long[] deadline;
    private final long[] instructions;

    private LuaModuleRuntime(Globals g, LuaValue chunk, long[] deadline, long[] instructions) {
        this.g = g;
        this.chunk = chunk;
        this.deadline = deadline;
        this.instructions = instructions;
    }

    static LuaModuleRuntime load(Path file, String label) throws Exception {
        String source = Files.readString(file, StandardCharsets.UTF_8);
        if (source.length() > 256 * 1024) throw new IllegalArgumentException("脚本超过 256 KiB");

        Globals g = JsePlatform.debugGlobals();
        for (String k : new String[]{"os", "io", "package", "luajava", "require",
                "dofile", "loadfile", "load", "collectgarbage"}) {
            g.set(k, LuaValue.NIL);
        }

        final long[] d = new long[]{0L};
        final long[] n = new long[]{0L};
        g.set("__module_budget", new ZeroArgFunction() {
            @Override
            public LuaValue call() {
                n[0]++;
                if (n[0] * INSN_STEP > MAX_INSNS) {
                    throw new LuaError("模块指令预算超限");
                }
                if (System.currentTimeMillis() > d[0]) {
                    throw new LuaError("模块执行超时");
                }
                return LuaValue.NIL;
            }
        });
        g.load("debug.sethook(__module_budget, '', " + INSN_STEP + ")", "=budget").call();
        g.set("debug", LuaValue.NIL);
        g.set("__module_budget", LuaValue.NIL);

        d[0] = System.currentTimeMillis() + MAX_MS;
        n[0] = 0L;
        LuaValue chunk = g.load(source, "=" + (label == null ? "module" : label));
        chunk.call();
        return new LuaModuleRuntime(g, chunk, d, n);
    }

    LuaValue global(String name) {
        return g.get(name);
    }

    boolean hasFunction(String name) {
        return global(name).isfunction();
    }

    LuaValue call(String name, LuaValue arg) {
        LuaValue f = global(name);
        if (!f.isfunction()) throw new LuaError("脚本没有定义函数 " + name);
        deadline[0] = System.currentTimeMillis() + MAX_MS;
        instructions[0] = 0L;
        return f.call(arg);
    }

    LuaValue call0(String name) {
        LuaValue f = global(name);
        if (!f.isfunction()) throw new LuaError("脚本没有定义函数 " + name);
        deadline[0] = System.currentTimeMillis() + MAX_MS;
        instructions[0] = 0L;
        return f.call();
    }

    void close() {
        /* LuaJ 没有显式销毁；丢掉引用即可。 */
    }
}
