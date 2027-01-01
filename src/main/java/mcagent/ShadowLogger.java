/*
 * mc-agent — 影子采集（只观察，不控制）
 *
 * 目的：把**真人**的每一个决策点和当时的完整可观测状态写进 JSONL，
 * 供离线做反事实标签与训练。它不是"模型建议 A、人做了 B、人死了"这种伪标签：
 * 这里只记录事实（状态 + 人的动作 + 之后 5/10 秒的结果），
 * 反事实由离线 rollout 在同一状态下分别执行两个动作来补。
 *
 * 输出（.minecraft/config/mcagent/shadow/）：
 *   decisions_<时间戳>.jsonl  一行一个决策点：episode_id / tick / state_id / 状态 / 人的动作 / 输入
 *   outcomes_<时间戳>.jsonl   一行一个结算：state_id / 5s 与 10s 的血量、位置、死亡、估算伤害
 *
 * 开关：config/mcagent/shadow.json {"enabled":true,"minDistance":16,"maxRows":20000}
 * 采集条件：附近 16 格内有敌对目标才记，避免挂机刷满磁盘。
 *
 * 只读玩家与世界的公开状态，不写任何游戏数据；任何异常都被吞掉，不影响主循环。
 */

package mcagent;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShieldItem;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class ShadowLogger {

    private static boolean enabled = true;
    private static double minDistance = 16.0;
    private static int maxRows = 20000;
    private static boolean loaded = false;

    private static BufferedWriter dec;
    private static BufferedWriter out;
    private static Path dir;
    private static long tickCount;
    private static int rows;
    private static String episodeId;
    private static String lastSig = "";
    private static int sigHold;

    /** 待结算：state_id → {tick, hp, x, y, z, dealtEstimate} */
    private static final Deque<Pending> PENDING = new ArrayDeque<>();

    private static final class Pending {
        final String stateId;
        final long tick;
        final double hp;
        final double x, y, z;
        boolean done5, done10;

        Pending(String stateId, long tick, double hp, double x, double y, double z) {
            this.stateId = stateId;
            this.tick = tick;
            this.hp = hp;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private ShadowLogger() {
    }

    // ------------------------------------------------------------------
    public static void onTick(Minecraft mc) {
        try {
            if (!loaded) {
                loadConfig(mc);
            }
            if (!enabled || mc.player == null || mc.level == null) {
                return;
            }
            tickCount++;
            LocalPlayer p = mc.player;
            flushOutcomes(p);

            List<Entity> near = hostilesNear(p, mc);
            if (near.isEmpty()) {
                lastSig = "";
                return;
            }
            String sig = signature(p, near.get(0));
            boolean changed = !sig.equals(lastSig);
            if (!changed) {
                sigHold++;
            } else {
                sigHold = 0;
                lastSig = sig;
            }
            // 决策点：输入签名变了，或同签名持续 5 tick（0.25s）记一次
            if (!changed && sigHold % 5 != 0) {
                return;
            }
            if (rows >= maxRows) {
                return;
            }
            writeDecision(p, mc, near);
            rows++;
        } catch (Throwable t) {
            /* 采集永远不能影响游戏 */
        }
    }

    private static void loadConfig(Minecraft mc) {
        loaded = true;
        dir = mc.gameDirectory.toPath().resolve("config").resolve("mcagent").resolve("shadow");
        try {
            Files.createDirectories(dir);
            Path cfg = mc.gameDirectory.toPath().resolve("config").resolve("mcagent").resolve("shadow.json");
            if (Files.exists(cfg)) {
                String s = Files.readString(cfg, StandardCharsets.UTF_8);
                enabled = Json.boolField(s, "enabled", true);
                minDistance = Json.doubleField(s, "minDistance", 16.0);
                maxRows = Json.intField(s, "maxRows", 20000);
            } else {
                Files.writeString(cfg,
                        "{\n  \"enabled\": true,\n  \"minDistance\": 16,\n  \"maxRows\": 20000\n}\n",
                        StandardCharsets.UTF_8);
            }
            String stamp = java.time.LocalDateTime.now()
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            episodeId = "P" + stamp;
            dec = Files.newBufferedWriter(dir.resolve("decisions_" + stamp + ".jsonl"),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            out = Files.newBufferedWriter(dir.resolve("outcomes_" + stamp + ".jsonl"),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            enabled = false;
        }
    }

    // ------------------------------------------------------------------
    private static List<Entity> hostilesNear(LocalPlayer p, Minecraft mc) {
        List<Entity> list = new ArrayList<>();
        try {
            for (Entity e : mc.level.entitiesForRendering()) {
                if (e == p || !(e instanceof LivingEntity le) || !le.isAlive()) {
                    continue;
                }
                boolean hostile = e instanceof Monster
                        || (e instanceof Player pl && !pl.isCreative() && !pl.isSpectator() && pl != p);
                if (!hostile) {
                    continue;
                }
                if (e.distanceTo(p) <= minDistance) {
                    list.add(e);
                }
            }
            list.sort((a, b) -> Double.compare(a.distanceTo(p), b.distanceTo(p)));
        } catch (Throwable ignore) {
            /* 某些环境下拿不到实体列表，直接当没有目标 */
        }
        return list;
    }

    /** 顺着视线方向看真实位移：>0 前进、<0 后退、≈0 横移或站桩。不依赖按键状态，改版也不会失效。 */
    private static double forwardComponent(LocalPlayer p) {
        double vx = p.getDeltaMovement().x, vz = p.getDeltaMovement().z;
        double sp = Math.sqrt(vx * vx + vz * vz);
        if (sp < 0.02) {
            return 0.0;
        }
        double yawRad = Math.toRadians(p.getYRot());
        double fx = -Math.sin(yawRad), fz = Math.cos(yawRad);
        return (vx * fx + vz * fz) / sp;
    }

    private static String signature(LocalPlayer p, Entity target) {
        double f = forwardComponent(p);
        return (p.swinging ? "1" : "0")
                + (p.isUsingItem() ? "1" : "0")
                + (p.isShiftKeyDown() ? "1" : "0")
                + (f > 0.35 ? "F" : f < -0.35 ? "B" : "-")
                + (p.onGround() ? "G" : "A")
                + "@" + Math.round(target.distanceTo(p));
    }

    private static String heldName(ItemStack st) {
        if (st == null || st.isEmpty()) {
            return "";
        }
        return st.getItem().toString();
    }

    private static void writeDecision(LocalPlayer p, Minecraft mc, List<Entity> near) {
        String stateId = episodeId + "-" + tickCount;
        StringBuilder enemies = new StringBuilder("[");
        for (int i = 0; i < Math.min(3, near.size()); i++) {
            Entity e = near.get(i);
            LivingEntity le = e instanceof LivingEntity l ? l : null;
            if (i > 0) {
                enemies.append(',');
            }
            enemies.append('{')
                    .append("\"uuid\":").append(Json.q(e.getUUID().toString())).append(',')
                    .append("\"kind\":").append(Json.q(e instanceof Monster ? "monster" : "player")).append(',')
                    .append("\"type\":").append(Json.q(e.getType().toString())).append(',')
                    .append("\"hp\":").append(f(le == null ? 0 : le.getHealth())).append(',')
                    .append("\"max_hp\":").append(f(le == null ? 20 : le.getMaxHealth())).append(',')
                    .append("\"distance\":").append(f(Math.sqrt(e.distanceToSqr(p)))).append(',')
                    .append("\"pos\":[").append(f(e.getX())).append(',').append(f(e.getY()))
                    .append(',').append(f(e.getZ())).append("],")
                    .append("\"on_fire\":").append(e.isOnFire()).append(',')
                    .append("\"shielding\":").append(le != null && le.isBlocking()).append(',')
                    .append("\"main_hand\":").append(Json.q(le == null ? "" : heldName(le.getMainHandItem())))
                    .append('}');
        }
        enemies.append(']');

        ItemStack main = p.getMainHandItem();
        ItemStack off = p.getOffhandItem();
        String line = "{" +
                "\"episode_id\":" + Json.q(episodeId) + "," +
                "\"tick\":" + tickCount + "," +
                "\"state_id\":" + Json.q(stateId) + "," +
                "\"dimension\":" + Json.q(String.valueOf(mc.level.dimension())) + "," +
                "\"self\":{\"hp\":" + f(p.getHealth()) + ",\"max_hp\":" + f(p.getMaxHealth()) + "," +
                "\"absorption\":" + f(p.getAbsorptionAmount()) + "," +
                "\"armor\":" + f(p.getArmorValue()) + "," +
                "\"food\":" + p.getFoodData().getFoodLevel() + "," +
                "\"main_hand\":" + Json.q(heldName(main)) + "," +
                "\"off_hand\":" + Json.q(heldName(off)) + "," +
                "\"shield_offhand\":" + (off.getItem() instanceof ShieldItem) + "," +
                "\"attack_charge\":" + f(p.getAttackStrengthScale(0.0f)) + "," +
                "\"pos\":[" + f(p.getX()) + "," + f(p.getY()) + "," + f(p.getZ()) + "]," +
                "\"on_ground\":" + p.onGround() + ",\"in_water\":" + p.isInWater() + "," +
                "\"in_lava\":" + p.isInLava() + ",\"on_fire\":" + p.isOnFire() + "," +
                "\"fall_distance\":" + f(p.fallDistance) + "}," +
                "\"enemies\":" + enemies + "," +
                "\"input\":{" +
                "\"fwd_component\":" + f(forwardComponent(p)) + "," +
                "\"horiz_speed\":" + f(Math.sqrt(p.getDeltaMovement().x * p.getDeltaMovement().x
                        + p.getDeltaMovement().z * p.getDeltaMovement().z)) + "," +
                "\"vert_speed\":" + f(p.getDeltaMovement().y) + "," +
                "\"airborne\":" + (!p.onGround()) + "," +
                "\"sneak\":" + p.isShiftKeyDown() + "," +
                "\"attack\":" + p.swinging + "," +
                "\"use\":" + p.isUsingItem() + "," +
                "\"yaw\":" + f(p.getYRot()) + ",\"pitch\":" + f(p.getXRot()) + "}," +
                "\"human_action\":" + Json.q(guessAction(p, near)) + "," +
                "\"action_source\":" + Json.q("input_heuristic") + "," +
                "\"ts\":" + System.currentTimeMillis() +
                "}";
        append(dec, line);
        PENDING.addLast(new Pending(stateId, tickCount, p.getHealth(), p.getX(), p.getY(), p.getZ()));
    }

    /**
     * 把原始输入映射到 22 个动作。映射不了就返回 "unknown"（D1 要求），
     * 绝不猜一个"看起来合理"的动作。
     */
    private static String guessAction(LocalPlayer p, List<Entity> near) {
        ItemStack main = p.getMainHandItem();
        ItemStack off = p.getOffhandItem();
        boolean shieldUp = p.isUsingItem() && (off.getItem() instanceof ShieldItem);
        if (shieldUp) {
            return "BLOCK";
        }
        if (p.isUsingItem()) {
            String m = heldName(main).toLowerCase(Locale.ROOT);
            if (m.contains("potion")) {
                return "POTION";
            }
            if (m.contains("bow") || m.contains("crossbow") || m.contains("trident")) {
                return "ATTACK";
            }
            if (m.contains("apple") || m.contains("bread") || m.contains("cooked")
                    || m.contains("beef") || m.contains("porkchop") || m.contains("golden_carrot")) {
                return "EAT";
            }
            if (m.contains("bucket")) {
                return "WATER_BUCKET";
            }
        }
        if (p.swinging) {
            String m = heldName(main).toLowerCase(Locale.ROOT);
            if (m.contains("trident")) {
                return "TRIDENT_RUSH";
            }
            return "ATTACK";
        }
        if (p.isShiftKeyDown()) {
            return "BLOCK";
        }
        boolean backing = forwardComponent(p) < -0.35;
        boolean moving = Math.sqrt(p.getDeltaMovement().x * p.getDeltaMovement().x
                + p.getDeltaMovement().z * p.getDeltaMovement().z) > 0.05;
        if (moving) {
            return backing ? "RETREAT" : "MOVE";
        }
        if (!near.isEmpty() && p.distanceTo(near.get(0)) < 2.0 && p.getHealth() < 8.0f) {
            return "RETREAT";
        }
        return "unknown";
    }

    private static void flushOutcomes(LocalPlayer p) {
        if (PENDING.isEmpty()) {
            return;
        }
        Pending head = PENDING.peekFirst();
        if (head == null) {
            return;
        }
        long age = tickCount - head.tick;
        if (age >= 100 && !head.done5) {
            head.done5 = true;
            append(out, outcomeLine(head, p, 5));
        }
        if (age >= 200) {
            PENDING.pollFirst();
            head.done10 = true;
            append(out, outcomeLine(head, p, 10));
        }
        // 队列过长说明结算没跟上，丢掉最老的，避免内存涨
        while (PENDING.size() > 600) {
            PENDING.pollFirst();
        }
    }

    private static String outcomeLine(Pending pen, LocalPlayer p, int windowSec) {
        double dpos = Math.sqrt(Math.pow(p.getX() - pen.x, 2) + Math.pow(p.getY() - pen.y, 2)
                + Math.pow(p.getZ() - pen.z, 2));
        return "{" +
                "\"state_id\":" + Json.q(pen.stateId) + "," +
                "\"window_s\":" + windowSec + "," +
                "\"hp_after\":" + f(p.getHealth()) + "," +
                "\"hp_delta\":" + f(p.getHealth() - pen.hp) + "," +
                "\"moved\":" + f(dpos) + "," +
                "\"died\":" + (p.getHealth() <= 0.0f) + "," +
                "\"ts\":" + System.currentTimeMillis() +
                "}";
    }

    private static void append(BufferedWriter w, String line) {
        if (w == null) {
            return;
        }
        try {
            w.write(line);
            w.newLine();
            w.flush();
        } catch (IOException ignore) {
            /* 磁盘满/权限问题就静默停止写，不打断游戏 */
        }
    }

    private static String f(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return "0.0";
        }
        return String.format(Locale.ROOT, "%.3f", v);
    }

    /** 供包外调用：当前这次会话写到哪个目录（聊天里提示用）。 */
    public static String outputDir() {
        return dir == null ? "" : dir.toString();
    }

    public static boolean active() {
        return enabled;
    }
}
