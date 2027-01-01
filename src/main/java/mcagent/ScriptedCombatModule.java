/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 脚本战斗模块：Lua 只返回“这一 tick 想做什么”，Java 负责校验、落地和回退。
 */

package mcagent;

import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;

import java.util.List;
import java.util.Locale;

/** kind=combat 的 Lua 模块。脚本协议见 docs/AGENT_MODULES.md。 */
final class ScriptedCombatModule implements AgentModule {

    private final ModuleDescriptor descriptor;
    private ModuleContext ctx;
    private LuaModuleRuntime rt;
    private long calls;
    private long errors;
    private long totalNanos;
    private String lastError = "";
    private boolean loaded;

    ScriptedCombatModule(ModuleDescriptor descriptor) {
        this.descriptor = descriptor;
    }

    @Override
    public synchronized void load(ModuleContext ctx) throws Exception {
        this.ctx = ctx;
        if (ctx != null && !ctx.can("combat.observe")) {
            throw new SecurityException("模块缺少 combat.observe 权限");
        }
        this.rt = LuaModuleRuntime.load(ctx.moduleDir.resolve(descriptor.entry), descriptor.id);
        if (!rt.hasFunction("decide")) {
            throw new IllegalArgumentException("战斗模块必须定义 decide(obs)");
        }
        if (rt.hasFunction("on_load")) {
            LuaTable meta = new LuaTable();
            meta.set("id", LuaValue.valueOf(descriptor.id));
            meta.set("name", LuaValue.valueOf(descriptor.name));
            meta.set("version", LuaValue.valueOf(descriptor.version));
            rt.call("on_load", meta);
        }
        loaded = true;
        lastError = "";
        ctx.audit("module.load", "kind=combat entry=" + descriptor.entry);
    }

    @Override
    public synchronized CombatCore.Action decideCombat(CombatCore.Ctx c,
                                                       CombatBrain.PlayerState me,
                                                       List<CombatBrain.EnemyState> enemies) throws Exception {
        if (!loaded || rt == null) throw new IllegalStateException("模块未加载");
        if (ctx != null && !ctx.can("combat.act")) {
            throw new SecurityException("模块缺少 combat.act 权限");
        }
        long t0 = System.nanoTime();
        calls++;
        try {
            LuaTable obs = observation(c, me, enemies);
            LuaValue r = rt.call("decide", obs);
            if (r == null || r.isnil()) return null;
            if (!r.istable()) throw new LuaError("decide 必须返回 table 或 nil");
            CombatCore.Action a = fromTable((LuaTable) r);
            totalNanos += Math.max(0L, System.nanoTime() - t0);
            return a;
        } catch (Throwable t) {
            errors++;
            lastError = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
            totalNanos += Math.max(0L, System.nanoTime() - t0);
            throw t instanceof Exception ? (Exception) t : new RuntimeException(t);
        }
    }

    @Override
    public synchronized String statusJson() {
        long avg = calls == 0 ? 0 : totalNanos / calls / 1000L;
        return Json.obj(
                "id", Json.q(descriptor.id),
                "name", Json.q(descriptor.name),
                "version", Json.q(descriptor.version),
                "kind", Json.q("combat"),
                "loaded", loaded ? "true" : "false",
                "calls", Long.toString(calls),
                "errors", Long.toString(errors),
                "avgMicros", Long.toString(avg),
                "lastError", Json.q(lastError));
    }

    @Override
    public synchronized void unload() {
        if (rt != null) rt.close();
        rt = null;
        loaded = false;
        if (ctx != null) ctx.audit("module.unload", "kind=combat");
    }

    /* ------------------------------------------------------------------ */
    /*  observation → Lua                                                  */
    /* ------------------------------------------------------------------ */

    private static LuaTable observation(CombatCore.Ctx c, CombatBrain.PlayerState me,
                                        List<CombatBrain.EnemyState> enemies) {
        LuaTable obs = new LuaTable();
        LuaTable mt = new LuaTable();
        mt.set("x", LuaValue.valueOf(me.x));
        mt.set("y", LuaValue.valueOf(me.y));
        mt.set("z", LuaValue.valueOf(me.z));
        mt.set("hp", LuaValue.valueOf(me.health));
        mt.set("max_hp", LuaValue.valueOf(me.maxHealth));
        mt.set("on_fire", LuaValue.valueOf(me.onFire));
        mt.set("in_water", LuaValue.valueOf(me.inWater));
        mt.set("airborne", LuaValue.valueOf(me.airborne));
        mt.set("shielding", LuaValue.valueOf(me.shielding));
        mt.set("main_hand", LuaValue.valueOf(me.mainHand == null ? "" : me.mainHand));
        mt.set("allies_near", LuaValue.valueOf(me.alliesNear));
        obs.set("me", mt);

        LuaTable ct = new LuaTable();
        ct.set("distance", LuaValue.valueOf(c.distance));
        ct.set("dy", LuaValue.valueOf(c.dy));
        ct.set("self_hp", LuaValue.valueOf(c.selfHp));
        ct.set("self_max_hp", LuaValue.valueOf(c.selfMaxHp));
        ct.set("target_hp", LuaValue.valueOf(c.targetHp));
        ct.set("target_max_hp", LuaValue.valueOf(c.targetMaxHp));
        ct.set("los", LuaValue.valueOf(c.los));
        ct.set("target_shield", LuaValue.valueOf(c.targetShield));
        ct.set("target_airborne", LuaValue.valueOf(c.targetAirborne));
        ct.set("self_airborne", LuaValue.valueOf(c.selfAirborne));
        ct.set("self_burning", LuaValue.valueOf(c.selfBurning));
        ct.set("self_in_lava", LuaValue.valueOf(c.selfInLava));
        ct.set("in_water", LuaValue.valueOf(c.inWater));
        ct.set("apple", LuaValue.valueOf(c.apple));
        ct.set("notch", LuaValue.valueOf(c.notch));
        ct.set("pearl", LuaValue.valueOf(c.pearl));
        ct.set("arrow", LuaValue.valueOf(c.arrow));
        ct.set("firework", LuaValue.valueOf(c.firework));
        ct.set("block", LuaValue.valueOf(c.block));
        ct.set("food", LuaValue.valueOf(c.food));
        ct.set("has_shield", LuaValue.valueOf(c.hasShield));
        ct.set("has_bow", LuaValue.valueOf(c.hasBow));
        ct.set("has_elytra", LuaValue.valueOf(c.hasElytra));
        ct.set("has_axe", LuaValue.valueOf(c.hasAxe));
        ct.set("melee_damage", LuaValue.valueOf(c.meleeDamage));
        ct.set("best_weapon_damage", LuaValue.valueOf(c.bestWeaponDamage));
        ct.set("tps", LuaValue.valueOf(c.tps));
        ct.set("tick", LuaValue.valueOf((double) c.tick));
        ct.set("target_weapon", LuaValue.valueOf(c.targetWeapon == null ? "" : c.targetWeapon));
        ct.set("style", LuaValue.valueOf(c.styleName == null ? "" : c.styleName));
        obs.set("ctx", ct);

        LuaTable et = new LuaTable();
        if (enemies != null) {
            int i = 1;
            for (CombatBrain.EnemyState e : enemies) {
                LuaTable row = new LuaTable();
                row.set("id", LuaValue.valueOf(e.id == null ? "" : e.id));
                row.set("type", LuaValue.valueOf(e.type == null ? "" : e.type));
                row.set("x", LuaValue.valueOf(e.x));
                row.set("y", LuaValue.valueOf(e.y));
                row.set("z", LuaValue.valueOf(e.z));
                row.set("hp", LuaValue.valueOf(e.health));
                row.set("max_hp", LuaValue.valueOf(e.maxHealth));
                row.set("ranged", LuaValue.valueOf(e.ranged));
                row.set("shielding", LuaValue.valueOf(e.shielding));
                row.set("airborne", LuaValue.valueOf(e.airborne));
                row.set("distance", LuaValue.valueOf(e.distanceTo(me)));
                et.set(i++, row);
            }
        }
        obs.set("enemies", et);
        obs.set("enemy_count", LuaValue.valueOf(enemies == null ? 0 : enemies.size()));
        return obs;
    }

    /* ------------------------------------------------------------------ */
    /*  Lua table → Action                                                 */
    /* ------------------------------------------------------------------ */

    private static CombatCore.Action fromTable(LuaTable t) {
        /* 支持两种返回：
         *   1) { action="ATTACK", ... }
         *   2) { {action="APPROACH"}, {action="ATTACK"} }
         */
        if (t.length() > 0 && t.get(1).istable()) {
            CombatCore.Action merged = new CombatCore.Action();
            merged.name = "SCRIPT";
            merged.tactic = "SCRIPT";
            merged.strategic = "SCRIPT";
            for (int i = 1; i <= t.length(); i++) {
                apply(merged, (LuaTable) t.get(i));
            }
            normalize(merged);
            return merged;
        }
        CombatCore.Action a = new CombatCore.Action();
        a.name = "SCRIPT";
        a.tactic = "SCRIPT";
        a.strategic = "SCRIPT";
        apply(a, t);
        normalize(a);
        if ("TEMPLATE".equalsIgnoreCase(a.name)) return null;
        return a;
    }

    private static void apply(CombatCore.Action a, LuaTable t) {
        String action = t.get("action").optjstring("").trim().toUpperCase(Locale.ROOT);
        if (action.isEmpty()) action = t.get("name").optjstring("").trim().toUpperCase(Locale.ROOT);
        if (!action.isEmpty()) {
            a.name = action;
            switch (action) {
                case "ATTACK":
                case "STRIKE":
                    a.strike = true;
                    break;
                case "STRIKE_FAST":
                case "TAP":
                    a.strike = true;
                    a.strikeFast = true;
                    break;
                case "RETREAT":
                case "BACKSTEP":
                    a.mx = -1;
                    a.speed = 0.32;
                    break;
                case "APPROACH":
                case "RUSH":
                    a.mx = 1;
                    a.speed = 0.30;
                    break;
                case "STRAFE_LEFT":
                case "STRAFE_L":
                    a.mz = -1;
                    a.speed = 0.28;
                    break;
                case "STRAFE_RIGHT":
                case "STRAFE_R":
                    a.mz = 1;
                    a.speed = 0.28;
                    break;
                case "ORBIT":
                    a.mz = 1;
                    a.speed = 0.28;
                    break;
                case "KITE":
                    a.mx = -1;
                    a.mz = 0.6;
                    a.speed = 0.30;
                    break;
                case "SHIELD":
                case "SHIELD_UP":
                    a.shield = true;
                    break;
                case "EAT":
                case "EAT_APPLE":
                    a.eat = true;
                    break;
                case "EAT_NOTCH":
                    a.eat = true;
                    a.eatNotch = true;
                    break;
                case "BOW":
                case "SHOOT":
                    a.shoot = true;
                    break;
                case "JUMP":
                case "JUMP_SMASH":
                    a.jump = true;
                    break;
                case "PEARL":
                    a.throwPearl = true;
                    break;
                case "BUILD":
                case "BUILD_WALL":
                    a.build = true;
                    break;
                case "SWAP":
                case "SWAP_WEAPON":
                    a.swapWeapon = true;
                    break;
                case "HOLD":
                case "LOOK_WAIT":
                    a.speed = 0;
                    break;
                case "TEMPLATE":
                    break;
                default:
                    throw new LuaError("未知动作: " + action);
            }
        }

        a.strike = t.get("strike").optboolean(a.strike);
        a.strikeFast = t.get("strike_fast").optboolean(a.strikeFast);
        a.eat = t.get("eat").optboolean(a.eat);
        a.eatNotch = t.get("eat_notch").optboolean(a.eatNotch);
        a.shield = t.get("shield").optboolean(a.shield);
        a.jump = t.get("jump").optboolean(a.jump);
        a.swapWeapon = t.get("swap").optboolean(a.swapWeapon);
        a.shoot = t.get("shoot").optboolean(a.shoot);
        a.throwPearl = t.get("pearl").optboolean(a.throwPearl);
        a.build = t.get("build").optboolean(a.build);
        if (t.get("mx").isnumber()) a.mx = t.get("mx").todouble();
        if (t.get("mz").isnumber()) a.mz = t.get("mz").todouble();
        if (t.get("speed").isnumber()) a.speed = t.get("speed").todouble();
        String reason = t.get("reason").optjstring("");
        if (!reason.isEmpty()) a.reason = reason;
        if (a.eatNotch) a.eat = true;
    }

    private static void normalize(CombatCore.Action a) {
        a.mx = clamp(a.mx, -1, 1);
        a.mz = clamp(a.mz, -1, 1);
        a.speed = clamp(a.speed, 0, 0.50);
        if ((a.mx != 0 || a.mz != 0) && a.speed <= 0) a.speed = 0.28;
        if (a.reason == null) a.reason = "";
        if (a.name == null || a.name.isEmpty()) a.name = "SCRIPT";
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
