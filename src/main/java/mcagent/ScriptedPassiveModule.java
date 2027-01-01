/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 非战斗脚本模块：先支持 on_tick，给后续 tool / observer 留统一生命周期。
 */

package mcagent;

import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;

import java.util.List;

final class ScriptedPassiveModule implements AgentModule {

    private final ModuleDescriptor descriptor;
    private ModuleContext ctx;
    private LuaModuleRuntime rt;
    private long ticks;
    private long errors;
    private String lastError = "";
    private boolean loaded;

    ScriptedPassiveModule(ModuleDescriptor descriptor) {
        this.descriptor = descriptor;
    }

    @Override
    public synchronized void load(ModuleContext ctx) throws Exception {
        this.ctx = ctx;
        this.rt = LuaModuleRuntime.load(ctx.moduleDir.resolve(descriptor.entry), descriptor.id);
        if (!rt.hasFunction("on_tick") && !rt.hasFunction("tick")) {
            throw new IllegalArgumentException("tool/observer 模块必须定义 on_tick(obs)");
        }
        loaded = true;
        ctx.audit("module.load", "kind=" + descriptor.kind + " entry=" + descriptor.entry);
    }

    @Override
    public synchronized void tick(ModuleContext c) throws Exception {
        if (!loaded || rt == null) return;
        ticks++;
        try {
            LuaTable obs = new LuaTable();
            obs.set("tick", LuaValue.valueOf((double) c.tick));
            obs.set("kind", LuaValue.valueOf(descriptor.kind));
            obs.set("id", LuaValue.valueOf(descriptor.id));
            if (rt.hasFunction("on_tick")) rt.call("on_tick", obs);
            else rt.call("tick", obs);
        } catch (Throwable t) {
            errors++;
            lastError = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
            throw t instanceof Exception ? (Exception) t : new RuntimeException(t);
        }
    }

    @Override
    public synchronized String statusJson() {
        return Json.obj(
                "id", Json.q(descriptor.id),
                "name", Json.q(descriptor.name),
                "version", Json.q(descriptor.version),
                "kind", Json.q(descriptor.kind),
                "loaded", loaded ? "true" : "false",
                "ticks", Long.toString(ticks),
                "errors", Long.toString(errors),
                "lastError", Json.q(lastError));
    }

    @Override
    public synchronized void unload() {
        if (rt != null) rt.close();
        rt = null;
        loaded = false;
        if (ctx != null) ctx.audit("module.unload", "kind=" + descriptor.kind);
    }
}
