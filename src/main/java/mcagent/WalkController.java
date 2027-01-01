/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 * 实时行走控制器：从 Army.java 中抽出的普通寻路行走部分。
 */

package mcagent;

import carpet.patches.EntityPlayerMPFake;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

/**
 * 实时行走：不瞬移，按 A* 路径每 tick 给假人正常步速并跟随路径点。
 * 只负责行走，不包含任何战斗/军团决策。
 */
final class WalkController {

    private static final Map<String, WalkGoal> WALK_GOALS = new ConcurrentHashMap<>();
    private static final Map<String, Long> MANUAL_WALK = new ConcurrentHashMap<>();
    private static final Map<String, WalkStatus> WALK_STATUS = new ConcurrentHashMap<>();

    private WalkController() {
    }

    static void onServerTick(MinecraftServer srv) {
        if (srv == null) return;
        tickWalkGoals(srv);
    }

    static void markManualWalk(String name, long ttlMs) {
        if (name == null) return;
        MANUAL_WALK.put(name, System.currentTimeMillis() + Math.max(1000L, ttlMs));
    }

    static boolean manualWalkActive(String name) {
        if (name == null) return false;
        Long until = MANUAL_WALK.get(name);
        if (until == null) return false;
        if (System.currentTimeMillis() > until) {
            MANUAL_WALK.remove(name);
            return false;
        }
        return true;
    }

    static void clearManualWalk(String name) {
        if (name != null) MANUAL_WALK.remove(name);
    }

    private static final class WalkGoal {
        final double x, y, z;
        final long expire;
        final long startedAt;
        final int stepMs;
        java.util.List<BlockPos> path;
        int idx;
        double lastX, lastZ;
        long lastProgressAt;
        int stuck;
        int repaths;
        int nodesVisited;
        String pathReason = "";

        WalkGoal(double x, double y, double z, long expire, long startedAt, int stepMs) {
            this.x = x; this.y = y; this.z = z;
            this.expire = expire; this.startedAt = startedAt;
            this.stepMs = Math.max(0, stepMs);
        }
    }

    /** 一条行走任务的可查询状态。字段都是短字符串/数值，HTTP 线程直接读。 */
    static final class WalkStatus {
        final String name;
        volatile String state = "walking";
        volatile String reason = "";
        volatile double remaining = -1;
        volatile double tx, ty, tz;
        volatile long updatedAt = System.currentTimeMillis();
        volatile long startedAt = System.currentTimeMillis();
        volatile int pathNodes = 0;
        volatile int nodesVisited = 0;
        volatile int repaths = 0;

        WalkStatus(String name) { this.name = name; }

        String json() {
            return Json.obj("ok", "true", "name", Json.q(name),
                    "state", Json.q(state),
                    "arrived", "arrived".equals(state) ? "true" : "false",
                    "walking", "walking".equals(state) ? "true" : "false",
                    "reason", Json.q(reason),
                    "remaining", String.format(Locale.ROOT, "%.2f", remaining),
                    "target", Json.obj("x", String.valueOf(tx), "y", String.valueOf(ty),
                            "z", String.valueOf(tz)),
                    "pathNodes", String.valueOf(pathNodes),
                    "nodesVisited", String.valueOf(nodesVisited),
                    "repaths", String.valueOf(repaths),
                    "elapsedMs", String.valueOf(updatedAt - startedAt));
        }
    }

    static void submitWalk(String name, double x, double y, double z) {
        if (manualWalkActive(name)) return;
        submitWalkPath(name, x, y, z, null);
    }

    /**
     * 提交一条行走任务。
     * path 非 null 时按这条 A* 路径走；null 则在下一个服务器 tick 现算。
     */
    static void submitWalkPath(String name, double x, double y, double z,
                               java.util.List<BlockPos> path) {
        submitWalkPath(name, x, y, z, path, 0);
    }

    static void submitWalkPath(String name, double x, double y, double z,
                               java.util.List<BlockPos> path, int stepMs) {
        long now = System.currentTimeMillis();
        WalkGoal g = new WalkGoal(x, y, z, now + 60000L, now, stepMs);
        g.path = path;
        WALK_GOALS.put(name, g);
        WalkStatus st = new WalkStatus(name);
        st.tx = x; st.ty = y; st.tz = z;
        st.pathNodes = path == null ? 0 : path.size();
        WALK_STATUS.put(name, st);
    }

    /** /walk/status 用；没有记录时返回 idle。 */
    static String walkStatusJson(String name) {
        WalkStatus st = WALK_STATUS.get(name);
        if (st == null) {
            return Json.obj("ok", "true", "name", Json.q(name), "state", Json.q("idle"),
                    "arrived", "false", "walking", "false", "reason", Json.q("没有行走记录"));
        }
        return st.json();
    }

    /** /walk 同步等待后的结论：ok 只在真的到达时为 true。 */
    static String walkResultJson(String name) {
        WalkStatus st = WALK_STATUS.get(name);
        if (st == null) {
            return Json.obj("ok", "false", "name", Json.q(name), "state", Json.q("idle"),
                    "arrived", "false", "reason", Json.q("没有行走记录"));
        }
        boolean arrived = "arrived".equals(st.state);
        return Json.obj("ok", arrived ? "true" : "false",
                "name", Json.q(name),
                "state", Json.q(st.state),
                "arrived", arrived ? "true" : "false",
                "walking", "walking".equals(st.state) ? "true" : "false",
                "reason", Json.q(st.reason),
                "remaining", String.format(Locale.ROOT, "%.2f", st.remaining),
                "pathNodes", String.valueOf(st.pathNodes),
                "elapsedMs", String.valueOf(System.currentTimeMillis() - st.startedAt));
    }

    /** /walk 同步等待超时：把“还在走”这件事写清楚，别让调用方以为到了。 */
    static void noteWalkWaitTimeout(String name, long waitMs) {
        WalkStatus st = WALK_STATUS.get(name);
        if (st != null && "walking".equals(st.state)) {
            st.reason = "等待 " + waitMs + " ms 仍未到达，任务仍在走（可继续查 /walk/status）";
            st.updatedAt = System.currentTimeMillis();
        }
    }

    private static void finishWalk(String name, WalkGoal g, String state, String reason) {
        WALK_GOALS.remove(name);
        MANUAL_WALK.remove(name);
        WalkStatus st = WALK_STATUS.get(name);
        if (st != null) {
            st.state = state;
            st.reason = reason == null ? "" : reason;
            st.updatedAt = System.currentTimeMillis();
            st.nodesVisited = g.nodesVisited;
            st.repaths = g.repaths;
            if (st.remaining < 0) st.remaining = 0;
        }
    }

    /**
     * 普通行走：不调用 teleportTo，沿 A* 路径每 tick 按正常步速给水平速度并转向路径点。
     * 到了报 arrived；无路、卡住、超时都写进 WalkStatus，调用方可以问 /walk/status。
     */
    private static void tickWalkGoals(MinecraftServer srv) {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, WalkGoal> en : WALK_GOALS.entrySet()) {
            String name = en.getKey();
            WalkGoal g = en.getValue();
            EntityPlayerMPFake fp = AgentControl.INSTANCE.findFake(name);
            WalkStatus st = WALK_STATUS.get(name);
            if (fp == null || !fp.isAlive()) {
                finishWalk(name, g, "failed", "假人不在或已死亡");
                continue;
            }
            if (now > g.expire) {
                finishWalk(name, g, "timeout", "超过 60 秒未到达");
                fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                continue;
            }
            double fdx = g.x - fp.getX(), fdz = g.z - fp.getZ();
            double finalDist = Math.sqrt(fdx * fdx + fdz * fdz);
            if (finalDist <= 1.2 && Math.abs(g.y - fp.getY()) <= 1.5) {
                finishWalk(name, g, "arrived", "已到达目标");
                fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                continue;
            }
            if (g.path == null) {
                PathFinder.Result pr = PathFinder.findDetailed(fp.level(),
                        BlockPos.containing(fp.getX(), fp.getY(), fp.getZ()),
                        new BlockPos((int) Math.floor(g.x), (int) Math.floor(g.y), (int) Math.floor(g.z)),
                        8000);
                g.path = pr.path;
                g.idx = 0;
                g.nodesVisited = pr.nodesVisited;
                g.pathReason = pr.reason;
                g.lastX = fp.getX(); g.lastZ = fp.getZ(); g.lastProgressAt = now;
                if (st != null) {
                    st.pathNodes = g.path.size();
                    st.nodesVisited = pr.nodesVisited;
                    st.repaths = g.repaths;
                }
                if ("already_there".equals(pr.reason)) {
                    finishWalk(name, g, "arrived", "已在目标位置");
                    fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                    continue;
                }
                if (g.path.isEmpty()) {
                    String why = pr.truncated
                            ? "A* 在 8000 个节点内找不到可行路径（node_limit）"
                            : "A* 找不到可行路径（" + pr.reason + "，访问 " + pr.nodesVisited + " 节点）";
                    finishWalk(name, g, "failed", why);
                    fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                    continue;
                }
            }
            if (g.idx > g.path.size()) g.idx = 0;
            while (g.idx < g.path.size()) {
                BlockPos wp0 = g.path.get(g.idx);
                double wdx = wp0.getX() + 0.5 - fp.getX();
                double wdz = wp0.getZ() + 0.5 - fp.getZ();
                double wh = Math.sqrt(wdx * wdx + wdz * wdz);
                if (wh <= 0.8 && Math.abs(wp0.getY() - fp.getY()) <= 1.2) { g.idx++; continue; }
                break;
            }
            BlockPos wp = g.idx < g.path.size() ? g.path.get(g.idx) : null;
            double tx = wp != null ? wp.getX() + 0.5 : g.x;
            double tz = wp != null ? wp.getZ() + 0.5 : g.z;
            double dx = tx - fp.getX(), dz = tz - fp.getZ();
            double horiz = Math.sqrt(dx * dx + dz * dz);
            double waypointHoriz = horiz;
            float walkYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            fp.setSprinting(false);
            fp.setYRot(walkYaw);
            fp.setYBodyRot(walkYaw);
            fp.setYHeadRot(walkYaw);
            boolean stepUp = wp != null && wp.getY() > fp.getY() + 0.45 && waypointHoriz <= 1.8;
            boolean blocked = fp.horizontalCollision && wp != null
                    && wp.getY() >= fp.getY() - 0.1 && waypointHoriz <= 2.4;
            if (fp.onGround() && (stepUp || blocked)) {
                fp.jumpFromGround();
            }
            double speed = g.stepMs <= 0 ? 0.215
                    : Math.max(0.03, 0.215 * 50.0 / g.stepMs);
            fp.setDeltaMovement(dx / Math.max(horiz, 0.001) * speed,
                    fp.getDeltaMovement().y, dz / Math.max(horiz, 0.001) * speed);

            if (st != null) {
                st.remaining = finalDist;
                st.updatedAt = now;
                st.repaths = g.repaths;
                st.nodesVisited = g.nodesVisited;
            }
            if (now - g.lastProgressAt >= 1000L) {
                double moved = Math.hypot(fp.getX() - g.lastX, fp.getZ() - g.lastZ);
                if (moved < 0.15) {
                    g.stuck++;
                    if (g.stuck >= 2) {
                        if (g.repaths < 3) {
                            g.repaths++;
                            g.stuck = 0;
                            g.path = null;
                            g.idx = 0;
                            if (st != null) st.reason = "被挡住，重算路径（第 " + g.repaths + " 次）";
                        } else {
                            finishWalk(name, g, "failed",
                                    "连续卡住未前进（已重算 " + g.repaths + " 次，原因 "
                                            + (g.pathReason == null ? "" : g.pathReason) + "）");
                            fp.setDeltaMovement(0.0, fp.getDeltaMovement().y, 0.0);
                            continue;
                        }
                    }
                } else {
                    g.stuck = 0;
                }
                g.lastX = fp.getX(); g.lastZ = fp.getZ(); g.lastProgressAt = now;
            }
        }
    }
}
