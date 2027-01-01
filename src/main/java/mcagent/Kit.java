/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 * 本文件由 McAgentMod.java 单文件版拆分而来（2026-12-02）。
 */

package mcagent;

import carpet.CarpetExtension;
import carpet.patches.EntityPlayerMPFake;
import java.io.*;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.Files;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.Deque;
import java.util.function.*;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.Mixin;

final class Kit {

    /** 每 10 tick 补一次副手图腾：被消耗、被拖走、被换掉，最多半秒就回来。 */
    private static final int TOTEM_INTERVAL = 10;
    private static int tickCounter = 0;

    private Kit() {}

    static void onServerTick(MinecraftServer server) {
        ++tickCounter;
        try {
            /* 逃跑要每 tick 推，不能等 10 tick 的节流，否则被摩擦力吃掉 */
            if (Survival.on) Survival.tickFast(server);
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 逃跑推进失败：{}", t.toString());
        }
        if (tickCounter % TOTEM_INTERVAL != 0) return;
        /*
         * 【2026-12-01 修】这里原来是 lambda 里现读 tickCounter。server.execute 有可能晚一格才跑，
         * 读到的就成了 11、21、31……永远不是 20 的整数倍 —— 于是 Survival.tick() 里的
         * `tick % 20 != 0` 一次都进不去：吃、脱困、被围后撤三个反射全程 0 次，实测
         * 假人被打到 2 血、僵尸就在旁边，/survive 的 fled 仍是 0。现在把刻度在提交前固定下来。
         */
        final int nowTick = tickCounter;
        server.execute(() -> {
            try {
                /*
                 * 只给假人补图腾，绝不动真人。
                 * 原来对 @a 补：真人副手每 0.5 秒被塞一个图腾，被假人打到致命伤害时
                 * 图腾触发→血量回到 1 心→半秒后又补一个→再触发。表现就是「血量永远卡在
                 * 1 颗心、屏幕中央图腾动画反复播、怎么都死不掉」。真人要图腾就自己 /kit 领。
                 */
                List<EntityPlayerMPFake> list = AgentControl.INSTANCE.fakes();
                for (EntityPlayerMPFake fp : list) {
                    if (fp == null || !fp.isAlive()) continue;
                    String nm = fp.getGameProfile().name();
                    if (nm == null || nm.isEmpty()) continue;
                    AgentControl.INSTANCE.runCommandAsServer(
                            "execute as " + nm + " unless items entity @s weapon.offhand minecraft:totem_of_undying"
                                    + " run item replace entity @s weapon.offhand with minecraft:totem_of_undying");
                }
            } catch (Throwable t) {
                McAgentMod.LOG.warn("[mc-agent] 副手图腾补货失败：{}", t.toString());
            }
            try {
                if (tickCounter % (TOTEM_INTERVAL * 10) == 0) noPush(server);
            } catch (Throwable t) {
                McAgentMod.LOG.warn("[mc-agent] 碰撞组初始化失败：{}", t.toString());
            }
            /*
             * 生存反射：饿了自己吃、卡墙里自己拔出来、血少了被怪围就往后撤。
             * 对应 Numen 的 CoreReflexes / SurvivalDecisions / UnstuckChain / FleeChain。
             * 每 20 tick（1 秒）看一次，全部在服务器主线程里直接做，不再跳线程。
             */
            try {
                Survival.tick(server, nowTick);
            } catch (Throwable t) {
                McAgentMod.LOG.warn("[mc-agent] 生存反射失败：{}", t.toString());
            }
        });
    }

    /**
     * 把**假人**放进一个 collisionRule=never 的队伍。
     * 不做这件事的话，假人贴身时会把真人往墙里挤：镜头卡进方块（整屏变黑）、
     * 另一个玩家的手持模型贴到镜头前（看起来就是「剑有半个屏幕那么大」）。
     * 只关实体互推，方块碰撞和友伤都不受影响。
     *
     * 【2026-11-30 修】以前是把「真人 + 假人」一起 join。collisionRule 是队伍级设置，
     * 只要假人在这个队里，它就已经不与任何人互推了 —— 真人根本不需要进队。
     * 把真人拉进来有两个实害：① 真人自己建的队伍被每 5 秒覆盖成 mcagent_nopush；
     * ② 真人对假人的互推被一起关掉，贴身时手感和判定都变了。
     * 现在只 join 假人。
     */
    private static void noPush(MinecraftServer server) {
        AgentControl.INSTANCE.runCommandAsServer("team add mcagent_nopush");
        AgentControl.INSTANCE.runCommandAsServer("team modify mcagent_nopush collisionRule never");
        AgentControl.INSTANCE.runCommandAsServer("team modify mcagent_nopush friendlyFire true");
        for (EntityPlayerMPFake fp : AgentControl.INSTANCE.fakes()) {
            if (fp == null) continue;
            String nm = fp.getGameProfile().name();
            if (nm == null || nm.isEmpty()) continue;
            AgentControl.INSTANCE.runCommandAsServer("team join mcagent_nopush " + nm);
        }
    }

    /* 附魔等级取本版本数据文件里的 max_level，不是拍脑袋写的数字。 */
    private static final String E_PROT =
            "protection:4,blast_protection:4,fire_protection:4,projectile_protection:4,thorns:3,unbreaking:3,mending:1";
    private static final String E_HELM = E_PROT + ",respiration:3,aqua_affinity:1";
    private static final String E_LEGS = E_PROT + ",swift_sneak:3";
    private static final String E_BOOTS = E_PROT + ",feather_falling:4,depth_strider:3,frost_walker:2,soul_speed:3";
    private static final String E_ELYTRA = "unbreaking:3,mending:1";
    /** 三级推进：一枚约 3 秒，比默认一级更像「正常玩家手里的烟花」。 */
    private static final String FIREWORK_LONG = "minecraft:firework_rocket[fireworks={flight_duration:3}]";
    private static final String E_SWORD =
            "sharpness:5,smite:5,bane_of_arthropods:5,sweeping_edge:3,fire_aspect:2,looting:3,knockback:2,unbreaking:3,mending:1";
    private static final String E_SPEAR =
            "sharpness:5,lunge:3,fire_aspect:2,looting:3,knockback:2,unbreaking:3,mending:1";

    private static String item(String id, String ench) {
        return "minecraft:" + id + (ench == null || ench.isEmpty() ? "" : "[enchantments={" + ench + "}]");
    }

    /** 一次性给全套；重复调用只是重新覆盖，不会叠加。 */
    static String equip(String target) {
        if (target == null || target.trim().isEmpty()) {
            return Json.obj("ok", "false", "error", Json.q("缺少参数 target（玩家或假人名）"));
        }
        String n = target.trim();
        /*
         * 【2026-11-30 修】目标不存在时，以前照样把 10 条命令全跑一遍，
         * 每条都回"未找到玩家"，最后给一个 applied=1/failed=9 的难看结果。
         * 现在先查人在不在，不在就直接说清楚。
         */
        if (AgentControl.INSTANCE != null && !AgentControl.INSTANCE.hasPlayer(n)) {
            /* 刚生成的假人可能还差一两 tick 才进玩家列表，先等 1 秒再判死 */
            long t0 = System.currentTimeMillis();
            while (!AgentControl.INSTANCE.hasPlayer(n) && System.currentTimeMillis() - t0 < 1000L) {
                try { Thread.sleep(50L); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (AgentControl.INSTANCE != null && !AgentControl.INSTANCE.hasPlayer(n)) {
            return Json.obj("ok", "false", "error", Json.q("没有这个玩家或假人：" + n),
                    "target", Json.q(n), "applied", "0", "failed", "0");
        }
        List<String> cmds = new ArrayList<>();
        /*
         * 顺序有讲究：先 give、后 item replace。
         * 反过来的话，最后 give 进背包的下界合金胸甲会被 Carpet 假人自动穿到胸口，
         * 把刚穿上的鞘翅顶掉——上一轮就是这样丢掉鞘翅的。
         * 所以现在不再给备用胸甲，且护甲放在最后穿。
         */
        /*
         * 背包全清再按精确数量发。
         * 上一版按物品名清（clear <n> minecraft:firework_rocket 0），26.2 的 item 参数
         * 是「组件完全匹配」语义：带 [fireworks={...}] 的烟花、带附魔的矛都不匹配裸 id，
         * clear 报成功但一个没删；实测连调两次 /kit 变成 384 枚烟花、两把矛、32 个苹果。
         * 所以改成清空整个背包（不带物品参数），这一步一定有效，后续数量才是准的。
         */
        cmds.add("clear " + n);
        cmds.add("give " + n + " " + item("netherite_spear", E_SPEAR) + " 1");
        cmds.add("give " + n + " " + FIREWORK_LONG + " 192");
        cmds.add("give " + n + " minecraft:enchanted_golden_apple 16");
        cmds.add("item replace entity " + n + " weapon.mainhand with " + item("netherite_sword", E_SWORD));
        cmds.add("item replace entity " + n + " armor.head with " + item("netherite_helmet", E_HELM));
        /*
         * 胸甲槽就是「会不会飞」的物理前提。空战关闭时给下界合金胸甲而不是鞘翅：
         * 身上没有翅膀，任何一条决策路径都不可能把它变成滑翔——比在决策层加判断更硬。
         * 要空战先 /army/air?on=1，再重发一次 /kit 就会换成鞘翅。
         */
        cmds.add(Army.airAutoOn()
                ? "item replace entity " + n + " armor.chest with " + item("elytra", E_ELYTRA)
                : "item replace entity " + n + " armor.chest with " + item("netherite_chestplate", E_PROT));
        cmds.add("item replace entity " + n + " armor.legs with " + item("netherite_leggings", E_LEGS));
        cmds.add("item replace entity " + n + " armor.feet with " + item("netherite_boots", E_BOOTS));
        cmds.add("item replace entity " + n + " weapon.offhand with minecraft:totem_of_undying");

        List<String> results = new ArrayList<>();
        int failed = 0;
        int applied = 0;
        /*
         * 【2026-11-30 修 P0：整包一次跳转】
         * 以前每条命令各走一次 runCommandAsServer，等于每条都排一次队、各等 10 秒。
         * 服务器稍一卡顿，中间的命令就超时返回 null，接口照样往下走 ——
         * 实测第一次 /kit 用了 20 秒，头盔、胸甲两条回"服务端未就绪"，
         * 假人只有三条护甲，接口还回 ok:false，看起来像"发装备坏了"。
         * 现在整包一次 call()，中途不会再被单条超时切断。
         */
        List<String> outs = AgentControl.INSTANCE.runCommandsBatch(cmds, 30000);
        if (outs == null || outs.size() != cmds.size()) {
            return Json.obj("ok", "false",
                    "error", Json.q("批量装备超时（30 秒内没跑完）—— 服务器卡住了，先看 /status 再重试"),
                    "target", Json.q(n),
                    "applied", "0",
                    "failed", String.valueOf(cmds.size()));
        }
        for (int i = 0; i < cmds.size(); i++) {
            String cmd = cmds.get(i);
            String r = outs.get(i);
            boolean bad = r == null || r.startsWith(AgentControl.CMD_FAILED);
            /*
             * 【2026-11-30 修】第 0 条是 `clear <人>`。背包本来就是空的时候，
             * 原版会走 sendFailure（"没有找到任何物品"），acceptsFailure 探针因此
             * 把它标成失败 —— 结果是一个全新的假人第一次 /kit 也回 ok:false、
             * applied=9 failed=3，看起来像"发装备失败了"，其实装备全发出去了。
             * 清空是"幂等的前置动作"，没东西可清不算失败。
             */
            boolean isClear = cmd.startsWith("clear ");
            if (bad && isClear) {
                results.add(Json.q("· " + cmd + "（本来就空，跳过）"));
                continue;
            }
            if (bad) failed++;
            else applied++;
            results.add(Json.q((bad ? "✗ " : "✓ ") + cmd + (bad ? "  → " + (r == null ? "服务端未就绪" : r) : "")));
        }
        return Json.obj("ok", failed == 0 ? "true" : "false",
                "target", Json.q(n),
                "applied", String.valueOf(applied),
                "failed", String.valueOf(failed),
                "skipped", String.valueOf(cmds.size() - applied - failed),
                "totemLock", "true",
                "detail", Json.arr(results));
    }
}
