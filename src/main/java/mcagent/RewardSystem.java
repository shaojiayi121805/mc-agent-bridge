/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 奖励/惩罚机制：把“这一轮到底有收益还是负收益”量化后返回给模型。
 * 指标来自服务器 tick 采样（血量/死亡/位移/目标距离）、攻击钩子（造成伤害/击杀）、
 * 以及脚本或调用方显式给的 manual reward / outcome。输出同时保留 components 明细，
 * 方便模型知道哪一项正、哪一项负，而不是只看到一个总分。
 */

package mcagent;

import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

final class RewardSystem {

    static final double W_DAMAGE_DEALT = 1.0;
    static final double W_DAMAGE_TAKEN = -1.5;
    static final double W_KILL = 4.0;
    static final double W_DEATH = -12.0;
    static final double W_GOAL_SUCCESS = 15.0;
    static final double W_GOAL_FAIL = -5.0;
    static final double W_PROGRESS_PER_BLOCK = 0.05;
    static final double W_PROGRESS_CAP = 10.0;
    static final double W_TIME_PER_SECOND = -0.01;
    static final double W_TIME_CAP = 30.0;
    static final double W_MANUAL_CAP = 50.0;

    private static final Object LOCK = new Object();
    private static final Map<String, Round> ACTIVE = new LinkedHashMap<>();
    private static final Map<String, String> RECENT_SNAPSHOTS = new LinkedHashMap<>();
    private static final AtomicLong SEQ = new AtomicLong();

    private static Path root;
    private static Path rewardsDir;

    private RewardSystem() {}

    static final class Round {
        final String id;
        final String name;
        final String goal;
        final long startedAt = System.currentTimeMillis();
        final Double goalX, goalY, goalZ;
        long finishedAt;
        boolean finished;

        double damageDealt;
        double damageTaken;
        double healing;
        int kills;
        int deaths;
        double distance;
        double manualReward;
        final List<String> manualNotes = new ArrayList<>();

        double lastHealth = -1;
        double lastX = Double.NaN;
        double lastZ = Double.NaN;
        boolean wasAlive = true;

        double startDist = -1;
        double bestDist = -1;

        Boolean outcome;
        String outcomeNote = "";

        Round(String id, String name, String goal, Double gx, Double gy, Double gz) {
            this.id = id;
            this.name = name == null || name.isBlank() ? null : name.trim();
            this.goal = goal == null ? "" : goal;
            this.goalX = gx;
            this.goalY = gy;
            this.goalZ = gz;
        }
    }

    /* ============================== 生命周期 ============================== */

    static void bind(Path gameDir) {
        if (gameDir == null) return;
        try {
            root = gameDir.resolve("mc-agent");
            rewardsDir = root.resolve("rewards");
            Files.createDirectories(rewardsDir);
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 奖励系统初始化失败", t);
        }
    }

    static void stop() {
        List<String> ids;
        synchronized (LOCK) {
            ids = new ArrayList<>(ACTIVE.keySet());
        }
        for (String id : ids) {
            finishInternal(id, null, "server_stop");
        }
    }

    /* ============================== 回合管理 ============================== */

    static String startInternal(String name, String goal, Double gx, Double gy, Double gz) {
        String cleanName = name == null || name.isBlank() ? null : name.trim();
        /* 同一个假人同时只保留一个活动回合：旧的自动结束，避免双份记分 */
        if (cleanName != null) {
            List<String> oldIds = new ArrayList<>();
            synchronized (LOCK) {
                for (Round r : ACTIVE.values()) {
                    if (!r.finished && cleanName.equals(r.name)) oldIds.add(r.id);
                }
            }
            for (String old : oldIds) finishInternal(old, null, "superseded");
        }
        String id = "rw-" + Long.toString(System.currentTimeMillis(), 36) + "-" + SEQ.incrementAndGet();
        Round r = new Round(id, cleanName, goal, gx, gy, gz);
        /* 初始位置/血量由下一次服务器 tick 采样初始化，避免在 HTTP 线程读实体状态 */
        synchronized (LOCK) {
            ACTIVE.put(id, r);
        }
        return id;
    }

    static String start(String name, String goal, Double gx, Double gy, Double gz) {
        String id = startInternal(name, goal, gx, gy, gz);
        return "{\"ok\":\"true\",\"roundId\":" + Json.q(id)
                + ",\"name\":" + (name == null || name.isBlank() ? "null" : Json.q(name.trim()))
                + ",\"goal\":" + Json.q(goal == null ? "" : goal)
                + ",\"note\":\"回合已开始；结束后调用 /reward/finish?id=...&success=true|false\"}";
    }

    static String finishInternal(String id, Boolean success, String note) {
        if (id == null || id.isBlank()) return null;
        Round r;
        synchronized (LOCK) {
            r = ACTIVE.remove(id);
        }
        if (r == null) return null;
        synchronized (r) {
            if (r.finished) return snapshotJson(r);
            if (success != null) r.outcome = success;
            if (note != null && !note.isBlank()) {
                r.outcomeNote = r.outcomeNote.isEmpty() ? note : r.outcomeNote + "; " + note;
            }
            r.finishedAt = System.currentTimeMillis();
            r.finished = true;
            String snap = snapshotJson(r);
            persist(r, snap);
            synchronized (LOCK) {
                RECENT_SNAPSHOTS.put(r.id, snap);
                while (RECENT_SNAPSHOTS.size() > 64) {
                    String first = RECENT_SNAPSHOTS.keySet().iterator().next();
                    RECENT_SNAPSHOTS.remove(first);
                }
            }
            return snap;
        }
    }

    static String finish(String id, Boolean success, String note) {
        String snap = finishInternal(id, success, note);
        if (snap == null) return err("找不到进行中的回合: " + id);
        return "{\"ok\":\"true\",\"reward\":" + snap + "}";
    }

    static String status(String id) {
        if (id == null || id.isBlank()) return err("缺少 id");
        synchronized (LOCK) {
            Round r = ACTIVE.get(id);
            if (r != null) {
                synchronized (r) {
                    return "{\"ok\":\"true\",\"active\":true,\"reward\":" + snapshotJson(r) + "}";
                }
            }
            String snap = RECENT_SNAPSHOTS.get(id);
            if (snap != null) return "{\"ok\":\"true\",\"active\":false,\"reward\":" + snap + "}";
        }
        if (rewardsDir != null && id.matches("[A-Za-z0-9_\\-]{3,64}")) {
            Path f = rewardsDir.resolve(id + ".json");
            if (Files.isRegularFile(f)) {
                try {
                    return "{\"ok\":\"true\",\"active\":false,\"reward\":"
                            + Files.readString(f, StandardCharsets.UTF_8) + "}";
                } catch (IOException ignored) {
                }
            }
        }
        return err("找不到回合: " + id);
    }

    static String activeJson() {
        List<String> list = new ArrayList<>();
        synchronized (LOCK) {
            for (Round r : ACTIVE.values()) {
                synchronized (r) {
                    list.add(snapshotJson(r));
                }
            }
        }
        return "{\"ok\":\"true\",\"count\":" + list.size() + ",\"rounds\":[" + String.join(",", list) + "]}";
    }

    static String roundsJson(int limit) {
        int n = Math.max(1, Math.min(100, limit <= 0 ? 20 : limit));
        List<String> lines = new ArrayList<>();
        if (root != null) {
            Path rf = root.resolve("rewards.jsonl");
            if (Files.isRegularFile(rf)) {
                try {
                    for (String line : Files.readAllLines(rf, StandardCharsets.UTF_8)) {
                        if (!line.isBlank()) lines.add(line);
                    }
                } catch (IOException ignored) {
                }
            }
        }
        int from = Math.max(0, lines.size() - n);
        List<String> picked = new ArrayList<>();
        for (int i = lines.size() - 1; i >= from; i--) picked.add(lines.get(i));
        return "{\"ok\":\"true\",\"count\":" + picked.size()
                + ",\"rounds\":[" + String.join(",", picked) + "]}";
    }

    /* ============================== 事件采样 / 钩子 ============================== */

    /** 服务器每 tick 调用：采样活动回合的血量/死亡/位移/目标距离。 */
    static void onServerTick(MinecraftServer srv) {
        List<Round> list;
        synchronized (LOCK) {
            if (ACTIVE.isEmpty()) return;
            list = new ArrayList<>(ACTIVE.values());
        }
        for (Round r : list) {
            if (r.name == null || r.finished) continue;
            try {
                var fp = AgentControl.INSTANCE.findFake(r.name);
                if (fp == null) continue;
                synchronized (r) {
                    if (r.finished) continue;
                    double h = fp.getHealth();
                    if (r.lastHealth >= 0) {
                        if (h < r.lastHealth - 1e-4) r.damageTaken += r.lastHealth - h;
                        else if (h > r.lastHealth + 1e-4) r.healing += h - r.lastHealth;
                    }
                    r.lastHealth = h;
                    boolean alive = fp.isAlive();
                    if (r.wasAlive && !alive) r.deaths++;
                    r.wasAlive = alive;
                    double x = fp.getX(), z = fp.getZ();
                    if (Double.isFinite(r.lastX) && Double.isFinite(r.lastZ)) {
                        double d = Math.hypot(x - r.lastX, z - r.lastZ);
                        if (d < 16.0) r.distance += d;  // 大跳按传送处理，不计入步行距离
                    }
                    r.lastX = x;
                    r.lastZ = z;
                    if (r.goalX != null && r.goalY != null && r.goalZ != null) {
                        double d = Math.sqrt(Math.pow(x - r.goalX, 2)
                                + Math.pow(fp.getY() - r.goalY, 2) + Math.pow(z - r.goalZ, 2));
                        if (r.startDist < 0) r.startDist = d;
                        if (r.bestDist < 0 || d < r.bestDist) r.bestDist = d;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 攻击钩子：记录某个假人本轮造成的伤害与击杀。 */
    static void recordDamageDealt(String attackerName, double amount, boolean killed) {
        if (attackerName == null || attackerName.isBlank()) return;
        double dealt = Math.max(0.0, amount);
        if (dealt <= 0.0 && !killed) return;
        List<Round> list;
        synchronized (LOCK) {
            if (ACTIVE.isEmpty()) return;
            list = new ArrayList<>(ACTIVE.values());
        }
        for (Round r : list) {
            if (!attackerName.equals(r.name) || r.finished) continue;
            synchronized (r) {
                if (r.finished) continue;
                r.damageDealt += dealt;
                if (killed) r.kills++;
            }
        }
    }

    static boolean addManual(String id, double delta, String note) {
        if (id == null) return false;
        synchronized (LOCK) {
            Round r = ACTIVE.get(id);
            if (r == null) return false;
            synchronized (r) {
                if (r.finished) return false;
                r.manualReward += Math.max(-W_MANUAL_CAP, Math.min(W_MANUAL_CAP, delta));
                if (note != null && !note.isBlank()) r.manualNotes.add(note.trim());
            }
            return true;
        }
    }

    static boolean setOutcome(String id, Boolean success, String note) {
        if (id == null) return false;
        synchronized (LOCK) {
            Round r = ACTIVE.get(id);
            if (r == null) return false;
            synchronized (r) {
                if (r.finished) return false;
                r.outcome = success;
                if (note != null && !note.isBlank()) r.outcomeNote = note.trim();
            }
            return true;
        }
    }

    /* ============================== 计分 / 序列化 ============================== */

    static String snapshotJson(Round r) {
        synchronized (r) {
            long end = r.finished ? r.finishedAt : System.currentTimeMillis();
            double seconds = Math.max(0.0, (end - r.startedAt) / 1000.0);
            double progressBlocks = 0;
            if (r.startDist > 0 && r.bestDist >= 0) {
                progressBlocks = Math.max(0.0, r.startDist - r.bestDist);
            } else if (r.goalX == null && r.name != null) {
                progressBlocks = 0;
            }

            double cDamageDealt = r.damageDealt * W_DAMAGE_DEALT;
            double cDamageTaken = r.damageTaken * W_DAMAGE_TAKEN;
            double cKills = r.kills * W_KILL;
            double cDeaths = r.deaths * W_DEATH;
            double cGoal = Boolean.TRUE.equals(r.outcome) ? W_GOAL_SUCCESS
                    : Boolean.FALSE.equals(r.outcome) ? W_GOAL_FAIL : 0.0;
            double cProgress = Math.min(W_PROGRESS_CAP, progressBlocks * W_PROGRESS_PER_BLOCK);
            double cTime = -Math.min(W_TIME_CAP, seconds * -W_TIME_PER_SECOND);
            double cManual = Math.max(-W_MANUAL_CAP, Math.min(W_MANUAL_CAP, r.manualReward));
            double score = cDamageDealt + cDamageTaken + cKills + cDeaths + cGoal
                    + cProgress + cTime + cManual;
            score = Math.round(score * 1000.0) / 1000.0;
            String sign = score > 0.05 ? "positive" : score < -0.05 ? "negative" : "neutral";
            boolean positive = score > 0.05;
            boolean negative = score < -0.05;

            String goalJson = r.outcome == null ? "null" : r.outcome.toString();
            String summary = String.format(Locale.ROOT,
                    "本轮%s %+.2f：伤害%+.2f 受伤%+.2f 击杀%+.2f 死亡%+.2f 目标%+.2f 进度%+.2f 时间%+.2f 手调%+.2f%s",
                    positive ? "有收益" : negative ? "负收益" : "持平", score,
                    cDamageDealt, cDamageTaken, cKills, cDeaths, cGoal, cProgress, cTime, cManual,
                    r.outcomeNote == null || r.outcomeNote.isEmpty() ? "" : "（" + r.outcomeNote + "）");

            StringBuilder sb = new StringBuilder();
            sb.append('{')
                    .append("\"roundId\":").append(Json.q(r.id))
                    .append(",\"name\":").append(r.name == null ? "null" : Json.q(r.name))
                    .append(",\"goal\":").append(Json.q(r.goal))
                    .append(",\"startedAt\":").append(Json.q(Instant.ofEpochMilli(r.startedAt).toString()))
                    .append(",\"finishedAt\":").append(r.finished ? Json.q(Instant.ofEpochMilli(r.finishedAt).toString()) : "null")
                    .append(",\"durationMs\":").append(end - r.startedAt)
                    .append(",\"active\":").append(!r.finished)
                    .append(",\"score\":").append(Json.num(score))
                    .append(",\"sign\":").append(Json.q(sign))
                    .append(",\"positive\":").append(positive)
                    .append(",\"negative\":").append(negative)
                    .append(",\"goalSuccess\":").append(goalJson)
                    .append(",\"outcomeNote\":").append(Json.q(r.outcomeNote == null ? "" : r.outcomeNote))
                    .append(",\"components\":{")
                    .append("\"damageDealt\":").append(Json.num(cDamageDealt))
                    .append(",\"damageTaken\":").append(Json.num(cDamageTaken))
                    .append(",\"kills\":").append(Json.num(cKills))
                    .append(",\"deaths\":").append(Json.num(cDeaths))
                    .append(",\"goal\":").append(Json.num(cGoal))
                    .append(",\"progress\":").append(Json.num(cProgress))
                    .append(",\"time\":").append(Json.num(cTime))
                    .append(",\"manual\":").append(Json.num(cManual))
                    .append('}')
                    .append(",\"metrics\":{")
                    .append("\"damageDealt\":").append(Json.num(r.damageDealt))
                    .append(",\"damageTaken\":").append(Json.num(r.damageTaken))
                    .append(",\"healing\":").append(Json.num(r.healing))
                    .append(",\"kills\":").append(r.kills)
                    .append(",\"deaths\":").append(r.deaths)
                    .append(",\"distance\":").append(Json.num(r.distance))
                    .append(",\"progressBlocks\":").append(Json.num(progressBlocks))
                    .append(",\"seconds\":").append(Json.num(seconds))
                    .append(",\"manualReward\":").append(Json.num(r.manualReward))
                    .append(",\"manualNotes\":[");
            for (int i = 0; i < r.manualNotes.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(Json.q(r.manualNotes.get(i)));
            }
            sb.append("]},\"summary\":").append(Json.q(summary)).append('}');
            return sb.toString();
        }
    }

    private static void persist(Round r, String snap) {
        if (root == null || rewardsDir == null) return;
        try {
            Files.createDirectories(rewardsDir);
            Files.writeString(rewardsDir.resolve(r.id + ".json"), snap, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            String summary = "{\"roundId\":" + Json.q(r.id)
                    + ",\"name\":" + (r.name == null ? "null" : Json.q(r.name))
                    + ",\"goal\":" + Json.q(r.goal)
                    + ",\"score\":" + Json.num(parseScore(snap))
                    + ",\"sign\":" + Json.q(parseField(snap, "sign"))
                    + ",\"goalSuccess\":" + (r.outcome == null ? "null" : r.outcome.toString())
                    + ",\"startedAt\":" + Json.q(Instant.ofEpochMilli(r.startedAt).toString())
                    + ",\"finishedAt\":" + Json.q(Instant.ofEpochMilli(r.finishedAt).toString())
                    + ",\"durationMs\":" + (r.finishedAt - r.startedAt) + "}\n";
            Files.writeString(root.resolve("rewards.jsonl"), summary, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            ModuleAudit.log(root, "reward.finish", r.id,
                    "score=" + parseScore(snap) + " sign=" + parseField(snap, "sign"));
        } catch (Throwable ignored) {
        }
    }

    private static double parseScore(String snap) {
        try {
            Object o = McpServer.parse(snap);
            if (o instanceof Map<?, ?> m && m.get("score") instanceof Number n) return n.doubleValue();
        } catch (Throwable ignored) {
        }
        return 0.0;
    }

    private static String parseField(String snap, String key) {
        try {
            Object o = McpServer.parse(snap);
            if (o instanceof Map<?, ?> m && m.get(key) != null) return String.valueOf(m.get(key));
        } catch (Throwable ignored) {
        }
        return "";
    }

    /* ============================== HTTP 入口 ============================== */

    static String handle(String method, String path, Map<String, String> q, String body) {
        String p = path == null ? "/reward" : path;
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        Map<String, Object> bm = parseBody(body);
        if (p.equals("/reward") || p.equals("/reward/guide")) return guideJson();
        if (p.equals("/reward/start")) {
            String name = strParam(q, bm, "name");
            if (name == null) name = strParam(q, bm, "fake");
            Double gx = numParam(q, bm, "x", "goalX");
            Double gy = numParam(q, bm, "y", "goalY");
            Double gz = numParam(q, bm, "z", "goalZ");
            return start(name, strParam(q, bm, "goal"), gx, gy, gz);
        }
        if (p.equals("/reward/finish")) {
            String id = strParam(q, bm, "id");
            String successStr = strParam(q, bm, "success");
            Boolean success = null;
            if (successStr != null && !successStr.isBlank()) {
                success = "true".equalsIgnoreCase(successStr.trim())
                        || "1".equals(successStr.trim()) || "yes".equalsIgnoreCase(successStr.trim());
            }
            return finish(id, success, strParam(q, bm, "reason") != null
                    ? strParam(q, bm, "reason") : strParam(q, bm, "note"));
        }
        if (p.equals("/reward/status")) return status(strParam(q, bm, "id"));
        if (p.equals("/reward/active")) return activeJson();
        if (p.equals("/reward/rounds")) {
            int lim = 20;
            String ls = strParam(q, bm, "limit");
            if (ls != null) {
                try { lim = Integer.parseInt(ls.trim()); } catch (Throwable ignored) {}
            }
            return roundsJson(lim);
        }
        return err("未知奖励路由: " + p + "（支持 /reward/start|finish|status|active|rounds）");
    }

    private static String guideJson() {
        String guide = """
                # 奖励 / 惩罚机制（reward）
                每一轮任务/工作台脚本都会给出结构化的 reward 对象：
                  {"score": 12.5, "sign": "positive|negative|neutral", "positive": true,
                   "goalSuccess": true|false|null, "components": {...}, "metrics": {...}, "summary": "..."}
                正数=这一轮有收益，负数=有负收益；components 里能看到是哪一项贡献的（伤害/受伤/击杀/死亡/目标/进度/时间/手动）。
                推荐流程：
                  1) /reward/start?name=Bot1&goal=打完这一波
                  2) 执行动作或工作台脚本（脚本内可用 mc.reward(delta, "原因") 追加手调分，
                     mc.outcome(true|false, "原因") 标记目标是否完成）
                  3) /reward/finish?id=rw-...&success=true|false
                  4) 读取返回的 reward.score / reward.sign，下一轮据此调整策略
                工作台 /workbench/run 默认会自动包一层回合，并在返回结果里附带 reward 对象。
                权重：造成伤害 +1/HP，受到伤害 -1.5/HP，击杀 +4，死亡 -12，目标完成 +15 / 失败 -5，
                时间 -0.01/秒，朝目标进度 +0.05/格（上限 10），手动奖励 ±50 上限。
                """;
        return "{\"ok\":\"true\",\"guide\":" + Json.q(guide) + "}";
    }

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

    private static Double numParam(Map<String, String> q, Map<String, Object> body, String k1, String k2) {
        String s = strParam(q, body, k1);
        if (s == null) s = strParam(q, body, k2);
        if (s == null || s.isBlank()) return null;
        try {
            double d = Double.parseDouble(s.trim());
            return Double.isFinite(d) ? d : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String err(String msg) {
        return "{\"ok\":\"false\",\"error\":" + Json.q(msg) + "}";
    }
}
