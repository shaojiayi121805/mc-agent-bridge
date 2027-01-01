/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 模型工作台与连接器（Workbench）：
 *   - 给外部模型一个受控的本地工作区（存档/mc-agent/workbench/scripts）
 *   - 允许模型“现场写 Lua 代码 -> 立即执行 -> 看日志/结果 -> 修改”
 *   - 通过 /workbench/* 暴露给 HTTP / MCP / 内置 agent
 *   - 复用 CapabilityRegistry 和 AgentApi 作为底层动作面，避免每个功能都写死成 Java 模块
 */

package mcagent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

final class ModelWorkbench {

    static final ModelWorkbench INSTANCE = new ModelWorkbench();

    static final int MAX_FILE_BYTES = 256 * 1024;
    private static final int MAX_JOBS_IN_MEMORY = 64;
    private static final Pattern SAFE_REL = Pattern.compile("[\\p{L}\\p{N}_\\-./]+");

    private final Object lock = new Object();
    private final AtomicLong seq = new AtomicLong();
    private final Map<String, Job> jobs = new LinkedHashMap<>();

    private volatile boolean initialized;
    private volatile Path root;
    private volatile Path scripts;
    private volatile Path logs;
    private volatile Path backups;
    private volatile ExecutorService pool;
    private volatile AgentControl control;

    private ModelWorkbench() {}

    static final class Job {
        final String id;
        final String label;
        final String fake;
        final String roundId;
        final long startedAt = System.currentTimeMillis();
        volatile String status = "queued";
        volatile long ms;
        volatile String resultJson;

        Job(String id, String label, String fake, String roundId) {
            this.id = id;
            this.label = label;
            this.fake = fake;
            this.roundId = roundId;
        }
    }

    /* ============================== 生命周期 ============================== */

    synchronized void start(net.minecraft.server.MinecraftServer srv, AgentControl c) {
        try {
            this.control = c;
            Path dir = srv.getServerDirectory().resolve("mc-agent").resolve("workbench").normalize();
            this.root = dir;
            this.scripts = dir.resolve("scripts");
            this.logs = dir.resolve("logs");
            this.backups = dir.resolve(".backup");
            Files.createDirectories(scripts);
            Files.createDirectories(logs);
            this.pool = Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "mcagent-workbench");
                t.setDaemon(true);
                return t;
            });
            this.initialized = true;
            ModuleAudit.log(root, "workbench.start", "workbench", "scripts=" + scripts);
            McAgentMod.LOG.info("[mc-agent] 模型工作台已就绪：{}", scripts);
        } catch (Throwable t) {
            this.initialized = false;
            McAgentMod.LOG.warn("[mc-agent] 模型工作台初始化失败", t);
        }
    }

    synchronized void stop() {
        initialized = false;
        ExecutorService p = pool;
        pool = null;
        if (p != null) {
            p.shutdownNow();
            try {
                p.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (lock) {
            jobs.clear();
        }
        control = null;
    }

    boolean isInitialized() {
        return initialized;
    }

    /* ============================== HTTP 入口 ============================== */

    String handle(String method, String path, Map<String, String> q, String body) {
        String p = path == null ? "/workbench" : path;
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        Map<String, Object> bm = parseBody(body);
        try {
            if (p.equals("/workbench") || p.equals("/workbench/status")) {
                return statusJson();
            }
            if (p.equals("/workbench/guide")) {
                return guideJson();
            }
            if (p.equals("/workbench/files")) {
                return filesJson();
            }
            if (p.equals("/workbench/file")) {
                if ("POST".equalsIgnoreCase(method)) {
                    return saveFile(strParam(q, bm, "path"), strParam(q, bm, "content"),
                            boolParam(q, bm, "append", false));
                }
                return readFile(strParam(q, bm, "path"));
            }
            if (p.equals("/workbench/save")) {
                return saveFile(strParam(q, bm, "path"), strParam(q, bm, "content"),
                        boolParam(q, bm, "append", false));
            }
            if (p.equals("/workbench/run")) {
                String name = strParam(q, bm, "name");
                if (name == null) name = strParam(q, bm, "fake");
                Object args = q.containsKey("args") ? q.get("args") : bm.get("args");
                return runRequest(strParam(q, bm, "path"), strParam(q, bm, "source"),
                        name, args, intParam(q, bm, "ms", WorkbenchRuntime.DEFAULT_MS),
                        boolParam(q, bm, "async", false), boolParam(q, bm, "reward", true));
            }
            if (p.equals("/workbench/jobs")) {
                return jobsJson(intParam(q, bm, "limit", 20));
            }
            if (p.equals("/workbench/job")) {
                return jobJson(strParam(q, bm, "id"));
            }
        } catch (Throwable t) {
            return err("工作台处理失败: " + t);
        }
        return err("未知工作台路由: " + p + "（先看 /workbench/guide）");
    }

    /* ============================== 状态 / 说明 ============================== */

    private String statusJson() {
        if (!initialized || root == null) {
            return "{\"ok\":\"false\",\"initialized\":false,\"error\":\"工作台尚未初始化（尚未进入存档）\"}";
        }
        int scriptCount = listScriptFiles().size();
        int running = 0;
        synchronized (lock) {
            for (Job j : jobs.values()) {
                if ("queued".equals(j.status) || "running".equals(j.status)) running++;
            }
        }
        return "{"
                + "\"ok\":\"true\""
                + ",\"initialized\":true"
                + ",\"mode\":\"workbench\""
                + ",\"apiVersion\":\"workbench-1\""
                + ",\"serverReady\":" + (control != null)
                + ",\"root\":" + Json.q(root.toString())
                + ",\"scripts\":" + Json.q(scripts.toString())
                + ",\"scriptCount\":" + scriptCount
                + ",\"runningJobs\":" + running
                + ",\"recentJobs\":" + jobs.size()
                + ",\"maxFileBytes\":" + MAX_FILE_BYTES
                + ",\"maxScriptChars\":" + WorkbenchRuntime.MAX_SCRIPT
                + ",\"endpoints\":[\"/workbench/status\",\"/workbench/guide\",\"/workbench/files\","
                + "\"/workbench/file\",\"/workbench/save\",\"/workbench/run\",\"/workbench/jobs\",\"/workbench/job\"]"
                + "}";
    }

    private String guideJson() {
        return "{\"ok\":\"true\",\"apiVersion\":\"workbench-1\",\"guide\":" + Json.q(GUIDE) + "}";
    }

    private static final String GUIDE = """
            # Minecraft 模型工作台 / 连接器（workbench-1）

            你的角色：在 Minecraft 模组里“现场写代码适配”的模型。
            不要在聊天里空想动作；可以先用工具看状态，再写 Lua 脚本，立即运行，看日志后迭代。
            旧的 combat/army 硬编码模块仍保留作兼容，但新的任务适配优先在工作台写 Lua。

            ## 工作区
            - 工作台根目录：<存档>/mc-agent/workbench/
            - 脚本目录：scripts/（只能是相对路径，例如 main.lua 或 tasks/build.lua）
            - 允许的脚本后缀：.lua / .json / .md / .txt；单文件上限 256 KB；运行源码上限 64 KB
            - 保存覆盖已有脚本时，旧版本会自动备份到根目录的 .backup/
            - 每次运行日志写入 logs/<jobId>.json，并在 runs.jsonl 追加一条摘要

            ## HTTP 接口（默认 127.0.0.1:25599）
            GET  /workbench/status
                 返回工作台是否就绪、脚本数量、运行中任务等。
            GET  /workbench/guide
                 本说明（模型写代码前先读这个）。
            GET  /workbench/files
                 列出 scripts/ 下文件。
            GET  /workbench/file?path=main.lua
                 读取一个脚本。
            POST /workbench/save   JSON: {"path":"main.lua","content":"..."}
                 或 GET /workbench/save?path=main.lua&content=...
                 或 POST /workbench/file  保存脚本（旧版本自动备份）。
            POST /workbench/run    JSON:
                 {"path":"main.lua","name":"Bot1","args":{"target":"Zombie"},"ms":20000,"async":false}
                 也可以用 {"source":"mc.log('hi')"} 直接运行内联代码；name/fake 可省略。
                 async=true 立即返回 jobId，之后用 /workbench/job?id=... 查结果。
                 默认 reward=true：每次运行自动开一个奖励回合，结果里附带 reward 对象（score/sign/components）。
                 传 reward=false 可关闭本轮计分。
            GET  /workbench/job?id=<jobId>
                 查看某次运行的完整结果与日志。
            GET  /workbench/jobs?limit=20
                 最近运行摘要。
            GET  /capabilities
                 所有可用宿主能力的清单（名字、参数、权限、对应路由）。

            ## Lua 脚本契约
            脚本在受限沙箱中运行：没有 io / os / package / require / luajava / loadfile。
            可用全局：mc（宿主桥）、标准字符串/表/数学库、pcall 等基础 Lua 库。
            每次运行默认 20 秒、最长 120 秒；指令预算 2000 万步；mc.log 保留最近 200 行。

            mc.log(...)              写运行日志（会出现在结果的 logs 数组）
            mc.sleep(秒)             等待；不能超过本次运行时间预算（最多 60 秒/次）
            mc.arg("key")            读取本次 args 里的字段；mc.args 是整张参数表
            mc.fake                  本次传入的假人名字（没有则为 nil）
            mc.call("cap", {...})    调用类型化能力（推荐）；返回解析后的 Lua 表
            mc.cap("cap", {...})     mc.call 的别名
            mc.get("/route", {...})  调用 GET 路由；返回解析后的 Lua 表
            mc.route("/route", {...}) mc.get 的别名
            mc.cmd("命令")           以服务端权限执行 Minecraft 命令，返回输出字符串
            mc.reward(delta, "原因") 给本轮奖励/惩罚追加手调分（±50 上限），返回是否成功
            mc.outcome(true|false, "原因") 标记本轮目标是否完成（完成 +15 / 失败 -5）

            奖励/惩罚（每轮都能看到正收益还是负收益）：
            - /workbench/run 默认自动开回合，结果里的 reward 形如
              {"score":12.5,"sign":"positive|negative|neutral","positive":true,"goalSuccess":true,
               "components":{"damageDealt":...,"damageTaken":...,"kills":...,"deaths":...,
               "goal":...,"progress":...,"time":...,"manual":...},"metrics":{...},"summary":"..."}
            - 正数=有收益，负数=负收益；看 components 判断下一步该改什么。
            - 也可以显式管理回合：/reward/start?name=Bot1&goal=...、/reward/finish?id=...&success=true|false、
              /reward/status?id=...、/reward/active、/reward/rounds、/reward/guide。
            - 回合文件保存在 <存档>/mc-agent/rewards/<id>.json，索引追加到 mc-agent/rewards.jsonl。

            注意：
            - mc.call / mc.get 的返回值来自 JSON 解析；JSON 里的 "true"/"false" 是字符串。
              判断成功可写 if tostring(res.ok) == "true" then ... end。
            - mc.call / mc.get 不能重入 /workbench、/agent、/brain、/lua 等工作台/agent 路由。
            - 传入 name 后，除了通用 mc.*，还能用旧的假人快捷函数：
              mc.pos() / mc.hp() / mc.near(r) / mc.walk(x,y,z) / mc.attack(target,秒) /
              mc.follow(target,秒) / mc.wait(秒) / mc.fish(秒) / mc.use(物品,秒) /
              mc.place(x,y,z,方块,秒) / mc.mine(coords,collect) / mc.equip(物品,槽位) / mc.give(物品,数量)
            - 动作实际在主线程执行，脚本在后台线程等待；耗时动作要留足 ms 预算，长任务用 async=true。

            ## 常用能力（完整清单见 GET /capabilities）
            status / players / spawn / remove / walk / attack / look / place / mine / give / equip /
            scan / scan_volume / near / chat / command / cmd_page / effect / item_edit / enchant /
            summon / geometry / geometry_undo / schem_import / file_list / file_read / file_write /
            web_search / web_fetch ...（每项都有 schema，可先查 /capabilities）

            ## 示例 1：查看并操作指定假人
            ```lua
            local name = mc.arg("name") or mc.fake
            mc.log("target fake:", tostring(name))
            local players = mc.call("players", {})
            mc.log("players ok:", tostring(players.ok))
            if name then
              local pos = mc.call("status", {})
              mc.log("status ok:", tostring(pos.ok))
              local near = mc.get("/near", {name = name, r = 8})
              mc.log("near ok:", tostring(near.ok))
            end
            return "done"
            ```

            ## 示例 2：写一个打怪脚本并异步运行
            1) 保存脚本：
               POST /workbench/save
               {"path":"combat_adapt.lua","content":"local name = mc.fake\\nwhile true do\\n  local near = mc.get('/near', {name=name, r=16, kind='hostile'})\\n  if near.ok == 'true' and near.entities and #near.entities > 0 then\\n    local e = near.entities[1]\\n    mc.call('look', {name=name, target=e.name or e.id})\\n    mc.call('attack', {name=name, target=e.name or e.id})\\n  end\\n  mc.sleep(0.5)\\nend"}
            2) 异步运行：
               POST /workbench/run
               {"path":"combat_adapt.lua","name":"Bot1","ms":60000,"async":true}
            3) 轮询结果：
               GET /workbench/job?id=<jobId>

            ## 运行结果的形状
            {"ok":"true|false","jobId":"...","label":"...","fake":"...|null","ms":123,
             "instructions":12345,"returned":"...|null","error":"...|null","logs":["..."]}
            """;

    /* ============================== 文件操作 ============================== */

    private String filesJson() {
        if (!initialized || scripts == null) return err("工作台尚未初始化");
        List<Path> files = listScriptFiles();
        StringBuilder arr = new StringBuilder("[");
        boolean first = true;
        for (Path p : files) {
            if (!first) arr.append(',');
            first = false;
            String rel = scripts.relativize(p).toString().replace('\\', '/');
            long size = 0;
            String mtime = "";
            try {
                size = Files.size(p);
                mtime = Files.getLastModifiedTime(p).toInstant().toString();
            } catch (IOException ignored) {
            }
            arr.append("{\"path\":").append(Json.q(rel))
                    .append(",\"size\":").append(size)
                    .append(",\"modified\":").append(Json.q(mtime))
                    .append('}');
        }
        arr.append(']');
        return "{\"ok\":\"true\",\"root\":" + Json.q(scripts.toString())
                + ",\"count\":" + files.size() + ",\"files\":" + arr + "}";
    }

    private List<Path> listScriptFiles() {
        List<Path> out = new ArrayList<>();
        if (scripts == null || !Files.isDirectory(scripts)) return out;
        try (var stream = Files.walk(scripts, 3)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> allowedExt(p.getFileName().toString()))
                    .limit(200)
                    .forEach(out::add);
        } catch (Throwable ignored) {
        }
        out.sort(Comparator.comparing(p -> scripts.relativize(p).toString()));
        return out;
    }

    private String readFile(String rel) {
        if (!initialized) return err("工作台尚未初始化");
        Path p = resolveScript(rel);
        if (p == null) return err("非法脚本路径: " + rel);
        if (!Files.isRegularFile(p)) return err("脚本不存在: " + rel);
        try {
            long size = Files.size(p);
            if (size > MAX_FILE_BYTES) return err("脚本超过 " + MAX_FILE_BYTES + " 字节");
            String content = Files.readString(p, StandardCharsets.UTF_8);
            return "{\"ok\":\"true\",\"path\":" + Json.q(normalizeRel(rel))
                    + ",\"size\":" + size
                    + ",\"content\":" + Json.q(content) + "}";
        } catch (IOException e) {
            return err("读取失败: " + e.getMessage());
        }
    }

    private String saveFile(String rel, String content, boolean append) {
        if (!initialized) return err("工作台尚未初始化");
        Path p = resolveScript(rel);
        if (p == null) return err("非法脚本路径: " + rel);
        if (content == null) return err("缺少 content 参数");
        try {
            String toWrite = content;
            if (append && Files.isRegularFile(p)) {
                String old = Files.readString(p, StandardCharsets.UTF_8);
                toWrite = old + content;
            }
            long bytes = toWrite.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_FILE_BYTES) return err("脚本超过 " + MAX_FILE_BYTES + " 字节（当前 " + bytes + "）");
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            String backupRel = null;
            if (Files.isRegularFile(p)) {
                Files.createDirectories(backups);
                String safe = normalizeRel(rel).replace('/', '_');
                Path bk = backups.resolve(System.currentTimeMillis() + "-" + safe + ".bak");
                Files.copy(p, bk);
                backupRel = ".backup/" + bk.getFileName();
            }
            Files.writeString(p, toWrite, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            ModuleAudit.log(root, "workbench.save", normalizeRel(rel),
                    "bytes=" + bytes + (backupRel == null ? "" : " backup=" + backupRel));
            return "{\"ok\":\"true\",\"path\":" + Json.q(normalizeRel(rel))
                    + ",\"size\":" + bytes
                    + ",\"backup\":" + (backupRel == null ? "null" : Json.q(backupRel)) + "}";
        } catch (IOException e) {
            return err("保存失败: " + e.getMessage());
        }
    }

    private Path resolveScript(String rel) {
        if (rel == null || scripts == null) return null;
        String s = rel.trim().replace('\\', '/');
        while (s.startsWith("./")) s = s.substring(2);
        if (s.isEmpty() || s.length() > 160) return null;
        if (s.startsWith("/") || s.contains("..") || s.contains("//")) return null;
        if (!allowedExt(s) || !SAFE_REL.matcher(s).matches()) return null;
        try {
            Path p = scripts.resolve(s).normalize();
            if (!p.startsWith(scripts.normalize())) return null;
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean allowedExt(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".lua") || lower.endsWith(".json")
                || lower.endsWith(".md") || lower.endsWith(".txt");
    }

    private static String normalizeRel(String rel) {
        String s = rel == null ? "" : rel.trim().replace('\\', '/');
        while (s.startsWith("./")) s = s.substring(2);
        return s;
    }

    /* ============================== 运行 ============================== */

    private String runRequest(String rel, String source, String fake, Object argsObj,
                              int ms, boolean async, boolean rewardEnabled) {
        if (!initialized || control == null) return err("工作台尚未初始化或服务器未就绪");
        String code;
        String label;
        if (rel != null && !rel.isBlank()) {
            Path p = resolveScript(rel);
            if (p == null) return err("非法脚本路径: " + rel);
            if (!Files.isRegularFile(p)) return err("脚本不存在: " + rel);
            if (!rel.toLowerCase(Locale.ROOT).endsWith(".lua")) {
                return err("只能运行 .lua 脚本: " + rel);
            }
            try {
                if (Files.size(p) > WorkbenchRuntime.MAX_SCRIPT) {
                    return err("脚本超过 " + WorkbenchRuntime.MAX_SCRIPT + " 字符上限");
                }
                code = Files.readString(p, StandardCharsets.UTF_8);
            } catch (IOException e) {
                return err("读取脚本失败: " + e.getMessage());
            }
            label = normalizeRel(rel);
        } else if (source != null) {
            code = source;
            label = "inline";
        } else {
            return err("需要 path（脚本路径）或 source（内联代码）");
        }
        if (code == null || code.isBlank()) return err("脚本内容为空");
        if (code.length() > WorkbenchRuntime.MAX_SCRIPT) {
            return err("脚本超过 " + WorkbenchRuntime.MAX_SCRIPT + " 字符上限");
        }
        int budget = ms <= 0 ? WorkbenchRuntime.DEFAULT_MS
                : Math.max(500, Math.min(WorkbenchRuntime.MAX_MS, ms));
        String jobId = "wb-" + Long.toString(System.currentTimeMillis(), 36) + "-" + seq.incrementAndGet();
        String fakeName = fake == null || fake.isBlank() ? null : fake.trim();
        String roundId = rewardEnabled
                ? RewardSystem.startInternal(fakeName, "workbench:" + label, null, null, null) : null;
        Job job = new Job(jobId, label, fakeName, roundId);
        synchronized (lock) {
            jobs.put(jobId, job);
            while (jobs.size() > MAX_JOBS_IN_MEMORY) {
                String first = jobs.keySet().iterator().next();
                Job old = jobs.get(first);
                if (old != null && ("queued".equals(old.status) || "running".equals(old.status))) break;
                jobs.remove(first);
            }
        }
        if (async) {
            ExecutorService p = pool;
            if (p == null) return err("工作台线程池不可用");
            final String fcode = code;
            final String flabel = label;
            final String ffake = fakeName;
            final Object fargs = argsObj;
            final int fbudget = budget;
            try {
                p.submit(() -> runJob(job, fcode, flabel, ffake, fargs, fbudget));
            } catch (Throwable t) {
                job.status = "failed";
                job.resultJson = err("提交任务失败: " + t);
                if (job.roundId != null) RewardSystem.finishInternal(job.roundId, null, "submit_failed");
                return job.resultJson;
            }
            return "{\"ok\":\"true\",\"jobId\":" + Json.q(jobId)
                    + ",\"status\":\"queued\",\"label\":" + Json.q(label)
                    + ",\"fake\":" + (fakeName == null ? "null" : Json.q(fakeName))
                    + ",\"async\":true}";
        }
        runJob(job, code, label, fakeName, argsObj, budget);
        return job.resultJson == null ? err("任务未产生结果") : job.resultJson;
    }

    private void runJob(Job job, String code, String label, String fake, Object argsObj, int budget) {
        job.status = "running";
        String result = WorkbenchRuntime.run(control, fake, code, label, budget, argsObj, job.id, job.roundId);
        if (job.roundId != null) {
            String rewardSnap = RewardSystem.finishInternal(job.roundId, null, null);
            if (rewardSnap != null) result = injectReward(result, rewardSnap);
        }
        job.ms = System.currentTimeMillis() - job.startedAt;
        job.resultJson = result;
        job.status = result.contains("\"ok\":\"true\"") ? "done" : "failed";
        persistJob(job);
    }

    private static String injectReward(String result, String rewardSnap) {
        if (result == null) return "{\"reward\":" + rewardSnap + "}";
        String t = result.trim();
        if (t.endsWith("}")) {
            return t.substring(0, t.length() - 1) + ",\"reward\":" + rewardSnap + "}";
        }
        return t;
    }

    private void persistJob(Job job) {
        Path rootDir = root;
        if (rootDir == null) return;
        try {
            if (logs != null) {
                Files.createDirectories(logs);
                Files.writeString(logs.resolve(job.id + ".json"), job.resultJson, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            }
            String line = "{\"id\":" + Json.q(job.id)
                    + ",\"label\":" + Json.q(job.label)
                    + ",\"fake\":" + (job.fake == null ? "null" : Json.q(job.fake))
                    + ",\"status\":" + Json.q(job.status)
                    + ",\"startedAt\":" + Json.q(Instant.ofEpochMilli(job.startedAt).toString())
                    + ",\"ms\":" + job.ms
                    + ",\"createdAt\":" + job.startedAt + "}\n";
            Files.writeString(rootDir.resolve("runs.jsonl"), line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            ModuleAudit.log(rootDir, "workbench.run", job.id,
                    "label=" + job.label + " fake=" + job.fake + " status=" + job.status + " ms=" + job.ms);
        } catch (Throwable ignored) {
        }
    }

    private String jobsJson(int limit) {
        if (!initialized || root == null) return err("工作台尚未初始化");
        int n = Math.max(1, Math.min(100, limit <= 0 ? 20 : limit));
        List<String> lines = new ArrayList<>();
        Path rf = root.resolve("runs.jsonl");
        if (Files.isRegularFile(rf)) {
            try {
                for (String line : Files.readAllLines(rf, StandardCharsets.UTF_8)) {
                    if (!line.isBlank()) lines.add(line);
                }
            } catch (IOException ignored) {
            }
        }
        int from = Math.max(0, lines.size() - n);
        List<String> picked = new ArrayList<>();
        for (int i = lines.size() - 1; i >= from; i--) picked.add(lines.get(i));
        return "{\"ok\":\"true\",\"count\":" + picked.size()
                + ",\"jobs\":[" + String.join(",", picked) + "]}";
    }

    private String jobJson(String id) {
        if (!initialized) return err("工作台尚未初始化");
        if (id == null || !id.matches("[A-Za-z0-9_\\-]{3,64}")) return err("非法任务 id");
        Job mem;
        synchronized (lock) {
            mem = jobs.get(id);
        }
        if (mem != null) {
            return "{\"ok\":\"true\",\"jobId\":" + Json.q(id)
                    + ",\"status\":" + Json.q(mem.status)
                    + ",\"label\":" + Json.q(mem.label)
                    + ",\"fake\":" + (mem.fake == null ? "null" : Json.q(mem.fake))
                    + ",\"ms\":" + mem.ms
                    + ",\"result\":" + (mem.resultJson == null ? "null" : mem.resultJson) + "}";
        }
        Path lf = logs == null ? null : logs.resolve(id + ".json");
        if (lf != null && Files.isRegularFile(lf)) {
            try {
                String result = Files.readString(lf, StandardCharsets.UTF_8);
                return "{\"ok\":\"true\",\"jobId\":" + Json.q(id)
                        + ",\"status\":\"done\",\"result\":" + result + "}";
            } catch (IOException ignored) {
            }
        }
        return err("找不到任务: " + id);
    }

    /* ============================== 参数 / JSON 工具 ============================== */

    private static Map<String, Object> parseBody(String body) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (body == null || body.isBlank()) return out;
        String t = body.trim();
        if (!t.startsWith("{")) return out;
        try {
            Object o = McpServer.parse(t);
            if (o instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getKey() != null) out.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String strParam(Map<String, String> q, Map<String, Object> body, String key) {
        if (q != null && q.containsKey(key)) return q.get(key);
        Object v = body == null ? null : body.get(key);
        if (v == null) return null;
        if (v instanceof String s) return s;
        return String.valueOf(v);
    }

    private static int intParam(Map<String, String> q, Map<String, Object> body, String key, int def) {
        String s = strParam(q, body, key);
        if (s == null || s.isBlank()) return def;
        try {
            return (int) Double.parseDouble(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static boolean boolParam(Map<String, String> q, Map<String, Object> body, String key, boolean def) {
        String s = strParam(q, body, key);
        if (s == null || s.isBlank()) return def;
        return "true".equalsIgnoreCase(s.trim()) || "1".equals(s.trim()) || "yes".equalsIgnoreCase(s.trim());
    }

    private static String err(String msg) {
        return "{\"ok\":\"false\",\"error\":" + Json.q(msg) + "}";
    }
}
