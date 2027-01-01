/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 模块注册表：发现、校验、启用、选择、热重载、回退、审计。
 * 设计原则：脚本模块失败绝不能带走通用模板；连续失败自动摘除。
 */

package mcagent;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

final class ModuleRegistry {

    static final ModuleRegistry INSTANCE = new ModuleRegistry();

    private static final String TEMPLATE_ID = "template.combat";

    private final Map<String, Loaded> modules = new LinkedHashMap<>();
    private final Map<String, String> broken = new LinkedHashMap<>();
    private Path root;
    private AgentControl control;
    private net.minecraft.server.MinecraftServer server;
    private String activeCombat = TEMPLATE_ID;
    private long tick;
    private boolean initialized;

    private ModuleRegistry() {}

    static final class Loaded {
        final ModuleDescriptor descriptor;
        final AgentModule module;
        final ModuleContext ctx;
        boolean enabled;
        int failures;
        String lastError = "";
        long loadedAt = System.currentTimeMillis();

        Loaded(ModuleDescriptor descriptor, AgentModule module, ModuleContext ctx) {
            this.descriptor = descriptor;
            this.module = module;
            this.ctx = ctx;
        }

        String id() {
            return descriptor.id;
        }
    }

    /* ------------------------------------------------------------------ */
    /*  lifecycle                                                          */
    /* ------------------------------------------------------------------ */

    synchronized void reload(net.minecraft.server.MinecraftServer srv, AgentControl c) {
        if (srv == null) return;
        unloadAll();
        this.server = srv;
        this.control = c;
        this.root = srv.getServerDirectory().resolve("mc-agent/modules");
        this.tick = 0;
        try {
            Files.createDirectories(root);
            Files.createDirectories(root.resolve(".backup"));
        } catch (Exception e) {
            McAgentMod.LOG.warn("[mc-agent] 模块目录创建失败: " + e);
        }
        loadState();

        /* 通用模板永远在，永远可用，不能被脚本替换掉 */
        ModuleDescriptor t = ModuleDescriptor.builtin(TEMPLATE_ID, "通用战斗模板", "combat");
        ModuleContext tc = new ModuleContext(c, srv, null, t, root);
        TemplateCombatModule tm = new TemplateCombatModule();
        try {
            tm.load(tc);
            Loaded tl = new Loaded(t, tm, tc);
            tl.enabled = true;
            modules.put(TEMPLATE_ID, tl);
        } catch (Exception e) {
            McAgentMod.LOG.warn("[mc-agent] 通用模板加载失败: " + e);
        }

        /* 发现磁盘模块；坏模块保留在 broken 列表里，不静默消失 */
        List<Path> dirs = new ArrayList<>();
        try (var stream = Files.list(root)) {
            stream.filter(Files::isDirectory)
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        return !n.startsWith(".") && !n.equals("node_modules");
                    })
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .forEach(dirs::add);
        } catch (Exception e) {
            McAgentMod.LOG.warn("[mc-agent] 模块目录扫描失败: " + e);
        }

        for (Path dir : dirs) {
            String dirId = dir.getFileName().toString();
            try {
                ModuleDescriptor d = ModuleDescriptor.load(dir);
                if (!d.id.equals(dirId)) {
                    throw new IllegalArgumentException("目录名 " + dirId + " 与清单 id " + d.id + " 不一致");
                }
                AgentModule m = createModule(d);
                ModuleContext mc = new ModuleContext(c, srv, dir, d, root);
                m.load(mc);
                Loaded l = new Loaded(d, m, mc);
                l.enabled = "true".equalsIgnoreCase(stateGet("enabled." + d.id, "false"));
                modules.put(d.id, l);
                ModuleAudit.log(root, "module.discover", d.id, "kind=" + d.kind + " version=" + d.version);
            } catch (Throwable e) {
                broken.put(dirId, e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()));
                ModuleAudit.log(root, "module.broken", dirId, broken.get(dirId));
                McAgentMod.LOG.warn("[mc-agent] 模块 {} 加载失败: {}", dirId, e.toString());
            }
        }

        /* 选中的战斗模块不存在 / 未启用 / 不是 combat → 回退模板 */
        Loaded active = modules.get(activeCombat);
        if (active == null || !active.enabled || !"combat".equals(active.descriptor.kind)) {
            activeCombat = TEMPLATE_ID;
        }
        initialized = true;
        ModuleAudit.log(root, "registry.reload", "", "modules=" + modules.size() + " broken=" + broken.size()
                + " active=" + activeCombat);
        McAgentMod.LOG.info("[mc-agent] 模块注册表就绪：{} 个可用，{} 个坏模块，战斗模块={}",
                modules.size(), broken.size(), activeCombat);
    }

    private AgentModule createModule(ModuleDescriptor d) {
        if ("combat".equals(d.kind)) return new ScriptedCombatModule(d);
        return new ScriptedPassiveModule(d);
    }

    synchronized void stop() {
        unloadAll();
        initialized = false;
        server = null;
        control = null;
    }

    private void unloadAll() {
        for (Loaded l : modules.values()) {
            try {
                l.module.unload();
            } catch (Throwable ignored) {
            }
        }
        modules.clear();
        broken.clear();
    }

    /* ------------------------------------------------------------------ */
    /*  tick / combat                                                      */
    /* ------------------------------------------------------------------ */

    synchronized void onServerTick(net.minecraft.server.MinecraftServer srv) {
        if (!initialized || srv == null) return;
        tick++;
        for (Loaded l : modules.values()) {
            if (l.id().equals(TEMPLATE_ID) || !l.enabled) continue;
            if ("combat".equals(l.descriptor.kind)) continue;
            if (tick % 20 != 0) continue; /* 非战斗模块 1 秒一次，避免拖 tick */
            l.ctx.tick = tick;
            try {
                l.module.tick(l.ctx);
                l.failures = 0;
            } catch (Throwable e) {
                l.failures++;
                l.lastError = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
                if (l.failures >= 3) {
                    l.enabled = false;
                    ModuleAudit.log(root, "module.auto_disable", l.id(), "连续失败 3 次: " + l.lastError);
                }
            }
        }
    }

    /**
     * 返回 null 表示“走通用模板”；脚本异常也返回 null，并累计失败。
     */
    CombatCore.Action combatAction(CombatCore.Ctx ctx, CombatBrain.PlayerState me,
                                   List<CombatBrain.EnemyState> enemies) {
        synchronized (this) {
            Loaded l = modules.get(activeCombat);
            if (l == null || !l.enabled || !"combat".equals(l.descriptor.kind)
                    || TEMPLATE_ID.equals(l.id())) return null;
            try {
                CombatCore.Action a = l.module.decideCombat(ctx, me, enemies);
                l.failures = 0;
                return a;
            } catch (Throwable e) {
                l.failures++;
                l.lastError = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
                ModuleAudit.log(root, "module.decide_error", l.id(), l.lastError);
                if (l.failures >= 3) {
                    l.enabled = false;
                    activeCombat = TEMPLATE_ID;
                    persistState();
                    ModuleAudit.log(root, "module.auto_disable", l.id(), "连续失败 3 次，回退模板");
                }
                return null;
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /*  public operations (HTTP / capability)                              */
    /* ------------------------------------------------------------------ */

    synchronized String listJson() {
        StringBuilder arr = new StringBuilder("[");
        boolean first = true;
        for (Loaded l : modules.values()) {
            if (!first) arr.append(',');
            first = false;
            arr.append(moduleJson(l));
        }
        arr.append(']');
        return Json.obj(
                "ok", "true",
                "root", Json.q(root == null ? "" : root.toAbsolutePath().toString()),
                "activeCombat", Json.q(activeCombat),
                "count", Integer.toString(modules.size()),
                "modules", arr.toString(),
                "broken", brokenJson());
    }

    synchronized String getJson(String id) {
        if (id == null || id.isBlank()) return err("缺少 id");
        Loaded l = modules.get(id);
        if (l != null) return "{\"ok\":\"true\",\"module\":" + moduleJson(l) + "}";
        if (broken.containsKey(id)) {
            return "{\"ok\":\"false\",\"error\":" + Json.q(broken.get(id)) + ",\"id\":" + Json.q(id) + "}";
        }
        return err("模块不存在: " + id);
    }

    synchronized String enable(String id, boolean enabled) {
        if (TEMPLATE_ID.equals(id)) return err("通用模板不能禁用");
        Loaded l = modules.get(id);
        if (l == null) return err("模块不存在: " + id);
        l.enabled = enabled;
        if (!enabled && id.equals(activeCombat)) activeCombat = TEMPLATE_ID;
        statePut("enabled." + id, Boolean.toString(enabled));
        persistState();
        ModuleAudit.log(root, enabled ? "module.enable" : "module.disable", id, "");
        return "{\"ok\":\"true\",\"id\":" + Json.q(id) + ",\"enabled\":\"" + enabled + "\"}";
    }

    synchronized String selectCombat(String id) {
        if (id == null || id.isBlank()) return err("缺少 id");
        if (TEMPLATE_ID.equals(id)) {
            activeCombat = TEMPLATE_ID;
            statePut("combat.active", TEMPLATE_ID);
            persistState();
            return "{\"ok\":\"true\",\"activeCombat\":\"" + TEMPLATE_ID + "\"}";
        }
        Loaded l = modules.get(id);
        if (l == null) return err("模块不存在: " + id);
        if (!"combat".equals(l.descriptor.kind)) return err("不是 combat 模块: " + id);
        if (!l.enabled) return err("模块未启用: " + id);
        activeCombat = id;
        statePut("combat.active", id);
        persistState();
        ModuleAudit.log(root, "combat.select", id, "version=" + l.descriptor.version);
        return "{\"ok\":\"true\",\"activeCombat\":" + Json.q(id) + "}";
    }

    /**
     * 保存/覆盖一个模块。先写 staging，加载校验通过后再替换正式目录；
     * 旧版本移到 .backup，不直接删除。
     */
    synchronized String save(String id, String name, String version, String kind,
                             String source, String description) {
        if (root == null) return err("模块目录未初始化（先进入世界）");
        String safeId = id == null ? "" : id.trim();
        if (!safeId.matches("[a-z0-9][a-z0-9_.-]{2,63}")) {
            return err("id 必须是 3-64 位小写字母/数字/._-，且以字母数字开头");
        }
        String safeKind = kind == null || kind.isBlank() ? "combat" : kind.trim().toLowerCase();
        if (!"combat".equals(safeKind) && !"tool".equals(safeKind) && !"observer".equals(safeKind)) {
            return err("kind 必须是 combat / tool / observer");
        }
        if (source == null || source.isBlank()) return err("source 不能为空");
        if (source.length() > 256 * 1024) return err("source 超过 256 KiB");
        String safeName = name == null || name.isBlank() ? safeId : name.trim();
        String safeVer = version == null || version.isBlank() ? "0.1.0" : version.trim();
        String safeDesc = description == null ? "" : description.trim();
        safeName = safeName.replace('\n', ' ').replace('\r', ' ');
        safeVer = safeVer.replace('\n', ' ').replace('\r', ' ');
        safeDesc = safeDesc.replace('\n', ' ').replace('\r', ' ');

        Path staging = root.resolve(".staging-" + safeId + "-" + System.nanoTime());
        Path target = root.resolve(safeId);
        try {
            Files.createDirectories(staging);
            String manifest = "id=" + safeId + "\n"
                    + "name=" + safeName + "\n"
                    + "version=" + safeVer + "\n"
                    + "api=" + ModuleDescriptor.API_VERSION + "\n"
                    + "kind=" + safeKind + "\n"
                    + "entry=main.lua\n"
                    + "permissions=combat.observe,combat.act\n"
                    + "description=" + safeDesc.replace("\n", " ") + "\n";
            Files.writeString(staging.resolve("module.properties"), manifest, StandardCharsets.UTF_8);
            Files.writeString(staging.resolve("main.lua"), source, StandardCharsets.UTF_8);

            /* 先在 staging 内完成清单与脚本校验，坏模块不落正式目录 */
            ModuleDescriptor d = ModuleDescriptor.load(staging);
            if (!d.id.equals(safeId)) throw new IllegalArgumentException("清单 id 不一致");
            AgentModule m = createModule(d);
            ModuleContext mc = new ModuleContext(control, server, staging, d, root);
            m.load(mc);
            m.unload();

            Path backup = null;
            if (Files.exists(target)) {
                backup = root.resolve(".backup").resolve(safeId + "-" + Instant.now().toEpochMilli());
                Files.createDirectories(backup.getParent());
                Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);
                ModuleAudit.log(root, "module.backup", safeId, backup.getFileName().toString());
            }
            try {
                Files.move(staging, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (Throwable moveError) {
                /* 替换失败就把旧版本放回去，别把用户模块弄丢 */
                if (backup != null && Files.exists(backup) && !Files.exists(target)) {
                    Files.move(backup, target, StandardCopyOption.REPLACE_EXISTING);
                }
                throw moveError;
            }
            ModuleAudit.log(root, "module.save", safeId, "kind=" + safeKind + " version=" + safeVer);
            reload(server, control);
            return "{\"ok\":\"true\",\"id\":" + Json.q(safeId) + ",\"saved\":\"true\",\"activeCombat\":"
                    + Json.q(activeCombat) + "}";
        } catch (Throwable e) {
            try {
                deleteTree(staging);
            } catch (Throwable ignored) {
            }
            ModuleAudit.log(root, "module.save_failed", safeId, e.getClass().getSimpleName() + ": " + e.getMessage());
            return err("保存失败: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    synchronized String test(String id) {
        if (id == null || id.isBlank()) return err("缺少 id");
        Loaded l = modules.get(id);
        if (l == null) return err("模块不存在或未通过加载: " + id);
        if (!"combat".equals(l.descriptor.kind)) {
            return "{\"ok\":\"true\",\"id\":" + Json.q(id) + ",\"kind\":" + Json.q(l.descriptor.kind)
                    + ",\"note\":\"非战斗模块只验证了加载\",\"status\":" + l.module.statusJson() + "}";
        }
        try {
            CombatCore.Ctx ctx = new CombatCore.Ctx();
            ctx.distance = 3.0;
            ctx.dy = 0;
            ctx.selfHp = 20;
            ctx.selfMaxHp = 20;
            ctx.targetHp = 20;
            ctx.targetMaxHp = 20;
            ctx.los = true;
            ctx.hasShield = true;
            ctx.hasBow = true;
            ctx.arrow = 16;
            ctx.block = 16;
            ctx.tps = 20;
            ctx.tick = 1;
            CombatBrain.PlayerState me = new CombatBrain.PlayerState(0, 64, 0, 20, 20);
            me.mainHand = "minecraft:netherite_sword";
            List<CombatBrain.EnemyState> enemies = new ArrayList<>();
            enemies.add(new CombatBrain.EnemyState("fixture", "player", 3, 64, 0, 20, 20,
                    false, false, false));
            CombatCore.Action a = l.module.decideCombat(ctx, me, enemies);
            return "{\"ok\":\"true\",\"id\":" + Json.q(id) + ",\"fixture\":\"near_full\",\"action\":"
                    + actionJson(a) + ",\"status\":" + l.module.statusJson() + "}";
        } catch (Throwable e) {
            return err("模块自测失败: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    synchronized String selftest() {
        return ModuleSelfTest.run(this);
    }

    synchronized String statusJson() {
        return Json.obj(
                "ok", "true",
                "initialized", Boolean.toString(initialized),
                "root", Json.q(root == null ? "" : root.toAbsolutePath().toString()),
                "activeCombat", Json.q(activeCombat),
                "count", Integer.toString(modules.size()),
                "broken", Integer.toString(broken.size()),
                "tick", Long.toString(tick));
    }

    /* ------------------------------------------------------------------ */
    /*  helpers                                                            */
    /* ------------------------------------------------------------------ */

    private String moduleJson(Loaded l) {
        return "{"
                + "\"descriptor\":" + l.descriptor.toJson()
                + ",\"enabled\":\"" + l.enabled + "\""
                + ",\"active\":" + (l.id().equals(activeCombat) ? "\"true\"" : "\"false\"")
                + ",\"lastError\":" + Json.q(l.lastError)
                + ",\"status\":" + l.module.statusJson()
                + "}";
    }

    private String brokenJson() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : broken.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(Json.q(e.getKey())).append(':').append(Json.q(e.getValue()));
        }
        return sb.append('}').toString();
    }

    static String actionJson(CombatCore.Action a) {
        if (a == null) return "null";
        return "{"
                + "\"name\":" + Json.q(a.name)
                + ",\"strike\":\"" + a.strike + "\""
                + ",\"strikeFast\":\"" + a.strikeFast + "\""
                + ",\"eat\":\"" + a.eat + "\""
                + ",\"eatNotch\":\"" + a.eatNotch + "\""
                + ",\"shield\":\"" + a.shield + "\""
                + ",\"jump\":\"" + a.jump + "\""
                + ",\"swapWeapon\":\"" + a.swapWeapon + "\""
                + ",\"shoot\":\"" + a.shoot + "\""
                + ",\"throwPearl\":\"" + a.throwPearl + "\""
                + ",\"build\":\"" + a.build + "\""
                + ",\"mx\":" + Json.num(a.mx)
                + ",\"mz\":" + Json.num(a.mz)
                + ",\"speed\":" + Json.num(a.speed)
                + ",\"reason\":" + Json.q(a.reason)
                + "}";
    }

    private static String err(String msg) {
        return "{\"ok\":\"false\",\"error\":" + Json.q(msg) + "}";
    }

    private void loadState() {
        state.clear();
        if (root == null) return;
        Path f = root.resolve("state.properties");
        if (!Files.isRegularFile(f)) return;
        try (InputStream in = Files.newInputStream(f)) {
            Properties p = new Properties();
            p.load(in);
            for (String k : p.stringPropertyNames()) state.put(k, p.getProperty(k));
            activeCombat = stateGet("combat.active", TEMPLATE_ID);
        } catch (Exception e) {
            McAgentMod.LOG.warn("[mc-agent] 模块状态读取失败: " + e);
        }
    }

    private void persistState() {
        if (root == null) return;
        try {
            Files.createDirectories(root);
            Path tmp = root.resolve("state.properties.tmp");
            Path f = root.resolve("state.properties");
            Properties p = new Properties();
            for (Map.Entry<String, String> e : state.entrySet()) p.setProperty(e.getKey(), e.getValue());
            p.setProperty("combat.active", activeCombat);
            try (OutputStream out = Files.newOutputStream(tmp)) {
                p.store(out, "mc-agent module state; append-only backup is in .backup/");
            }
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            McAgentMod.LOG.warn("[mc-agent] 模块状态保存失败: " + e);
        }
    }

    private String stateGet(String key, String def) {
        String v = state.get(key);
        return v == null ? def : v;
    }

    private void statePut(String key, String value) {
        state.put(key, value);
    }

    private final Map<String, String> state = new LinkedHashMap<>();

    private static void deleteTree(Path p) throws Exception {
        if (p == null || !Files.exists(p)) return;
        try (var stream = Files.walk(p)) {
            stream.sorted(Comparator.reverseOrder()).forEach(x -> {
                try {
                    Files.deleteIfExists(x);
                } catch (Exception ignored) {
                }
            });
        }
    }
}
