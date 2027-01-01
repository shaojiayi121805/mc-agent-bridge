package mcagent;

import carpet.patches.EntityPlayerMPFake;

import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.OneArgFunction;
import org.luaj.vm2.lib.TwoArgFunction;
import org.luaj.vm2.lib.VarArgFunction;
import org.luaj.vm2.lib.ZeroArgFunction;

/**
 * 暴露给 Lua 的 {@code mc} 表：所有动作都转调 {@link AgentControl} 已有的实现，
 * 不新开一套逻辑 —— 保证脚本能做的事和 HTTP/命令口完全一致。
 *
 * 约定：动作类函数返回 true/false（false 时把原因写进 ScriptLog），查询类返回
 * number / string / table。真正的失败（参数错、目标不存在）抛 {@link LuaError}，
 * 脚本可以用 pcall 接。
 */
final class LuaApi {

    private LuaApi() {}

    static LuaTable build(AgentControl c, String fake, ScriptLog log) {
        LuaTable t = new LuaTable();

        /* ---------------- 日志 ---------------- */
        t.set("log", new VarArgFunction() {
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

        t.set("sleep", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue v) {
                double s = Math.max(0.0, Math.min(60.0, v.checkdouble()));
                try { Thread.sleep((long) (s * 1000)); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                return LuaValue.NIL;
            }
        });

        /* ---------------- 查询 ---------------- */
        t.set("name", new ZeroArgFunction() {
            @Override
            public LuaValue call() { return LuaValue.valueOf(fake); }
        });

        t.set("pos", new ZeroArgFunction() {
            @Override
            public LuaValue call() {
                EntityPlayerMPFake fp = c.findFake(fake);
                if (fp == null) throw new LuaError("假人不在: " + fake);
                LuaTable p = new LuaTable();
                p.set("x", LuaValue.valueOf(fp.getX()));
                p.set("y", LuaValue.valueOf(fp.getY()));
                p.set("z", LuaValue.valueOf(fp.getZ()));
                return p;
            }
        });

        t.set("hp", new ZeroArgFunction() {
            @Override
            public LuaValue call() {
                EntityPlayerMPFake fp = c.findFake(fake);
                return fp == null ? LuaValue.valueOf(-1) : LuaValue.valueOf(fp.getHealth());
            }
        });

        t.set("count", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue item) {
                EntityPlayerMPFake fp = c.findFake(fake);
                if (fp == null) throw new LuaError("假人不在: " + fake);
                String id = item.checkjstring();
                var inv = fp.getInventory();
                int n = 0;
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    var st = inv.getItem(i);
                    if (st.isEmpty()) continue;
                    String key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
                    if (key.equals(id) || key.endsWith(":" + id)) n += st.getCount();
                }
                return LuaValue.valueOf(n);
            }
        });

        /* 附近活体：返回 { {name=,type=,dist=,hp=}, ... } */
        t.set("near", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue r) {
                EntityPlayerMPFake fp = c.findFake(fake);
                if (fp == null) throw new LuaError("假人不在: " + fake);
                double radius = Math.max(1.0, Math.min(64.0, r.optdouble(16.0)));
                LuaTable out = new LuaTable();
                int idx = 1;
                var list = fp.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        fp.getBoundingBox().inflate(radius), e -> e != fp && e.isAlive());
                for (var e : list) {
                    LuaTable row = new LuaTable();
                    row.set("name", LuaValue.valueOf(e.getName().getString()));
                    row.set("type", LuaValue.valueOf(
                            net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString()));
                    row.set("dist", LuaValue.valueOf(Math.sqrt(e.distanceToSqr(fp))));
                    row.set("hp", LuaValue.valueOf(e.getHealth()));
                    out.set(idx++, row);
                }
                return out;
            }
        });

        t.set("find", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue who) {
                String w = who.checkjstring();
                if (c.findFake(w) != null) return LuaValue.TRUE;
                EntityPlayerMPFake fp = c.findFake(fake);
                if (fp == null) return LuaValue.FALSE;
                var list = fp.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        fp.getBoundingBox().inflate(64.0), e -> e.isAlive());
                for (var e : list) {
                    if (e.getName().getString().equalsIgnoreCase(w)) return LuaValue.TRUE;
                }
                return LuaValue.FALSE;
            }
        });

        /* ---------------- 动作 ---------------- */
        t.set("walk", new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs a) {
                int x = a.arg(1).checkint();
                int y = a.arg(2).checkint();
                int z = a.arg(3).checkint();
                EntityPlayerMPFake fp0 = c.findFake(fake);
                if (fp0 == null) throw new LuaError("假人不在: " + fake);
                double d0 = Math.sqrt(fp0.distanceToSqr(x + 0.5, y, z + 0.5));
                String r = c.walkTo(fake, x, y, z, 120, 4000);
                if (!ok(r)) { log.add("walk(" + x + "," + y + "," + z + ") 提交失败: " + r); return LuaValue.FALSE; }
                /* 提交成功 ≠ 走到了：按起点距离算超时，逐 tick 核对真实坐标 */
                long budget = (long) Math.max(3000L, Math.min(30000L, d0 * 700L));
                long until = System.currentTimeMillis() + budget;
                double last = d0;
                EntityPlayerMPFake fp = fp0;
                while (System.currentTimeMillis() < until) {
                    fp = c.findFake(fake);
                    if (fp == null) break;
                    last = Math.sqrt(fp.distanceToSqr(x + 0.5, y, z + 0.5));
                    if (last <= 1.6) return LuaValue.TRUE;
                    try { Thread.sleep(100L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                }
                log.add(String.format(java.util.Locale.ROOT,
                        "walk(%d,%d,%d) 未到达：剩余 %.1f 格（%d ms 上限，起点 %.1f 格）",
                        x, y, z, last, budget, d0));
                return LuaValue.FALSE;
            }
        });

        t.set("attack", new TwoArgFunction() {
            @Override
            public LuaValue call(LuaValue target, LuaValue sec) {
                String r = c.attackTarget(fake, target.checkjstring(),
                        Math.max(1, Math.min(60, sec.optint(5))));
                if (!ok(r)) { log.add("attack(" + target + ") 失败: " + r); return LuaValue.FALSE; }
                double hits = num(r, "hits", 0);
                double dmg = num(r, "damage", 0);
                if (hits < 1 || dmg <= 0) {
                    log.add("attack(" + target + ") 没打中/没造成伤害: " + r);
                    return LuaValue.FALSE;
                }
                log.add(String.format(java.util.Locale.ROOT, "attack(%s) 命中 %.0f 次、伤害 %.1f", target, hits, dmg));
                return LuaValue.TRUE;
            }
        });

        t.set("follow", new TwoArgFunction() {
            @Override
            public LuaValue call(LuaValue target, LuaValue sec) {
                String who = target.checkjstring();
                double before = distTo(c, fake, who);
                String r = c.follow(fake, who, Math.max(1, Math.min(120, sec.optint(5))));
                if (!ok(r)) { log.add("follow(" + who + ") 失败: " + r); return LuaValue.FALSE; }
                double after = distTo(c, fake, who);
                if (after > 3.0 && after > before - 0.5) {
                    log.add(String.format(java.util.Locale.ROOT,
                            "follow(%s) 跟了但没靠近：%.1f -> %.1f 格", who, before, after));
                    return LuaValue.FALSE;
                }
                log.add(String.format(java.util.Locale.ROOT, "follow(%s) 距离 %.1f -> %.1f", who, before, after));
                return LuaValue.TRUE;
            }
        });

        t.set("wait", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue sec) {
                String r = c.waitFor(fake, Math.max(1, Math.min(120, sec.optint(1))));
                return ok(r) ? LuaValue.TRUE : LuaValue.FALSE;
            }
        });

        t.set("fish", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue sec) {
                String r = c.fish(fake, Math.max(5, Math.min(120, sec.optint(30))));
                if (!ok(r)) { log.add("fish 失败: " + r); return LuaValue.FALSE; }
                log.add("fish: 咬钩 " + (long) num(r, "bites", 0) + " 次，钓上 " + (long) num(r, "caught", 0) + " 条");
                return LuaValue.TRUE;
            }
        });

        t.set("use", new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs a) {
                String r = c.useAt(fake, a.arg(1).checkdouble(), a.arg(2).checkdouble(), a.arg(3).checkdouble());
                if (!ok(r)) { log.add("use 失败: " + r); return LuaValue.FALSE; }
                String verified = raw(r, "verified");
                if ("false".equals(verified)) {
                    log.add("use 右键了但方块状态没变（判定为无效交互）: " + r);
                    return LuaValue.FALSE;
                }
                if (verified == null || "null".equals(verified)) {
                    log.add("use 已执行，但该方块没有可读状态（效果无法验证）");
                }
                return LuaValue.TRUE;
            }
        });

        t.set("place", new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs a) {
                String block = a.arg(1).checkjstring();
                int x = a.arg(2).checkint(), y = a.arg(3).checkint(), z = a.arg(4).checkint();
                String r = c.placeBlock(fake, x, y, z, block);
                if (!ok(r)) { log.add("place 失败: " + r); return LuaValue.FALSE; }
                EntityPlayerMPFake fp = c.findFake(fake);
                if (fp == null) { log.add("place 后假人不见了"); return LuaValue.FALSE; }
                String actual = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                        .getKey(fp.level().getBlockState(new net.minecraft.core.BlockPos(x, y, z)).getBlock()).toString();
                if (!(actual.equals(block) || actual.endsWith(":" + block))) {
                    log.add("place 回读不符：期望 " + block + "，实际 " + actual);
                    return LuaValue.FALSE;
                }
                return LuaValue.TRUE;
            }
        });

        t.set("mine", new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs a) {
                /* AgentControl.mine 的 coords 是 "x,y,z"（逗号），不是空格 */
                String coords = a.arg(1).checkint() + "," + a.arg(2).checkint() + "," + a.arg(3).checkint();
                String r = c.mine(fake, coords, true);
                if (!ok(r)) { log.add("mine 失败: " + r); return LuaValue.FALSE; }
                double broke = num(r, "broke", 0);
                if (broke < 1) { log.add("mine(" + coords + ") 没有破坏任何方块: " + r); return LuaValue.FALSE; }
                return LuaValue.TRUE;
            }
        });

        t.set("equip", new TwoArgFunction() {
            @Override
            public LuaValue call(LuaValue item, LuaValue slot) {
                String it = item.checkjstring();
                String sl = slot.optjstring("hotbar1");
                String r = c.equipItem(fake, it, sl);
                if (!ok(r)) { log.add("equip 失败: " + r); return LuaValue.FALSE; }
                /* 只有快捷栏槽位能回读：确认手里真的是这件东西 */
                if (sl.startsWith("hotbar")) {
                    EntityPlayerMPFake fp = c.findFake(fake);
                    if (fp == null) { log.add("equip 后假人不见了"); return LuaValue.FALSE; }
                    var held = fp.getInventory().getSelectedItem();
                    if (held.isEmpty()) { log.add("equip 后主手为空"); return LuaValue.FALSE; }
                    String key = net.minecraft.core.registries.BuiltInRegistries.ITEM
                            .getKey(held.getItem()).toString();
                    if (!(key.equals(it) || key.endsWith(":" + it))) {
                        log.add("equip 回读不符：期望 " + it + "，主手 " + key);
                        return LuaValue.FALSE;
                    }
                }
                return LuaValue.TRUE;
            }
        });

        t.set("give", new TwoArgFunction() {
            @Override
            public LuaValue call(LuaValue item, LuaValue n) {
                String r = c.giveFake(fake, item.checkjstring(), Math.max(1, Math.min(64, n.optint(1))));
                if (!ok(r)) { log.add("give 失败: " + r); return LuaValue.FALSE; }
                return LuaValue.TRUE;
            }
        });

        /* 服务端命令（和 /cmd 同一个入口，仅给可信脚本用） */
        t.set("cmd", new OneArgFunction() {
            @Override
            public LuaValue call(LuaValue cmd) {
                String s = cmd.checkjstring();
                log.add("cmd: " + s);
                String r = c.runCommandAsServer(s);
                return LuaValue.valueOf(r == null ? "" : r);
            }
        });

        return t;
    }

    /** 现有接口统一回 {"ok":"true"...}，这里只看这个字段。 */
    private static boolean ok(String json) {
        return json != null && (json.contains("\"ok\":true") || json.contains("\"ok\":\"true\""));
    }

    /** 取 JSON 里某个键的原始值（字符串去掉引号），取不到返回 null。 */
    private static String raw(String json, String key) {
        if (json == null) return null;
        String k = "\"" + key + "\":";
        int i = json.indexOf(k);
        if (i < 0) return null;
        int j = i + k.length();
        while (j < json.length() && Character.isWhitespace(json.charAt(j))) j++;
        if (j >= json.length()) return null;
        char c = json.charAt(j);
        if (c == '"') {
            int e = json.indexOf('"', j + 1);
            return e < 0 ? null : json.substring(j + 1, e);
        }
        int e = j;
        while (e < json.length() && ",}]".indexOf(json.charAt(e)) < 0) e++;
        return json.substring(j, e).trim();
    }

    /** 取数字字段，缺省返回 def。 */
    private static double num(String json, String key, double def) {
        String v = raw(json, key);
        if (v == null) return def;
        try { return Double.parseDouble(v); } catch (NumberFormatException e) { return def; }
    }

    /** 假人到目标（假人或同名活体）的距离；找不到返回 -1。 */
    private static double distTo(AgentControl c, String fake, String who) {
        EntityPlayerMPFake self = c.findFake(fake);
        if (self == null) return -1;
        EntityPlayerMPFake t = c.findFake(who);
        if (t != null) return Math.sqrt(self.distanceToSqr(t));
        var list = self.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                self.getBoundingBox().inflate(64.0), e -> e.isAlive());
        for (var e : list) {
            if (e.getName().getString().equalsIgnoreCase(who)) return Math.sqrt(e.distanceToSqr(self));
        }
        return -1;
    }
}


