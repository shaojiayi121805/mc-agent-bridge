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

/** 小队里的单兵角色（参考稿 SquadRole 的 8 个，duty 原样保留）。 */
enum ArmyUnitRole {
    VANGUARD("先锋", "第一接敌，撕开口子", 1.8),
    SHIELD_WALL("盾墙", "前排举盾扛伤，保后排输出", 0.9),
    SKY_LURE("空中诱敌", "打带跑抬升，把敌人引进空中战场", 1.0),
    SNIPER("狙击手", "弓弩点名残血/高威胁", -5.0),
    SUPPORT("支援", "哪里吃紧补哪里", -0.5),
    MEDIC("医疗补给", "送食物/药，掩护补给线", -4.0),
    FLANKER("侧翼", "绕侧后包抄，与主力夹击", 0.6),
    SCOUT("斥候", "先行探路，报敌情与地形", 8.0);

    final String cn;
    final String duty;
    /** 相对队形格的前后偏置（正=朝敌，负=后撤）。 */
    final double forwardBias;

    ArmyUnitRole(String cn, String duty, double forwardBias) {
        this.cn = cn;
        this.duty = duty;
        this.forwardBias = forwardBias;
    }

    /** 参考稿 assignRoles 的写死编制表。 */
    static List<ArmyUnitRole> tableFor(int n) {
        List<ArmyUnitRole> out = new ArrayList<>();
        if (n <= 0) return out;
        if (n == 1) { out.add(VANGUARD); return out; }
        if (n == 2) { out.add(SHIELD_WALL); out.add(SKY_LURE); return out; }
        if (n == 3) { out.add(SHIELD_WALL); out.add(SKY_LURE); out.add(SNIPER); return out; }
        if (n == 4) {
            out.add(VANGUARD); out.add(SHIELD_WALL); out.add(SKY_LURE); out.add(SNIPER);
            return out;
        }
        ArmyUnitRole[] full = {
                VANGUARD, SHIELD_WALL, SKY_LURE, SNIPER,
                FLANKER, SUPPORT, MEDIC, SCOUT
        };
        for (int i = 0; i < n; i++) out.add(full[i % full.length]);
        return out;
    }

    private static int roleHolder(LinkedHashMap<String, ArmyUnitRole> map,
                                  List<String> names, ArmyUnitRole role) {
        for (int i = 0; i < names.size(); i++) {
            if (map.get(names.get(i)) == role) return i;
        }
        return -1;
    }

    /** 按装备做有限覆盖：有鞘翅→空中诱敌；有盾→盾墙；有弓→狙击（不拆掉核心位）。 */
    static LinkedHashMap<String, ArmyUnitRole> assign(List<String> names,
                                                     Map<String, ArmyUnit.Gear> gear) {
        LinkedHashMap<String, ArmyUnitRole> map = new LinkedHashMap<>();
        List<ArmyUnitRole> base = tableFor(names.size());
        for (int i = 0; i < names.size(); i++) map.put(names.get(i), base.get(i));
        if (names.size() < 3) return map;

        int elytra = -1, shield = -1, bow = -1;
        for (int i = 0; i < names.size(); i++) {
            ArmyUnit.Gear g = gear.get(names.get(i));
            if (g == null) continue;
            if (elytra < 0 && g.elytra) elytra = i;
            if (shield < 0 && g.shield) shield = i;
            if (bow < 0 && g.bow && g.arrows > 0) bow = i;
        }

        /*
         * 装备优先不能只在“该角色没人”时才生效，也不能用前一次换位前的旧下标。
         * 每次换位后重新找当前角色持有者，否则“先给鞘翅换 SKY_LURE、再用旧盾墙下标”
         * 会把刚换好的 SKY_LURE 又覆盖回 VANGUARD。
         */
        if (elytra >= 0) {
            String ely = names.get(elytra);
            if (map.get(ely) != ArmyUnitRole.SKY_LURE) {
                int sky = roleHolder(map, names, ArmyUnitRole.SKY_LURE);
                if (sky < 0) {
                    map.put(ely, ArmyUnitRole.SKY_LURE);
                } else {
                    ArmyUnitRole displaced = map.get(ely);
                    map.put(names.get(sky), displaced);
                    map.put(ely, ArmyUnitRole.SKY_LURE);
                }
            }
        }
        if (shield >= 0) {
            String sh = names.get(shield);
            if (map.get(sh) != ArmyUnitRole.SHIELD_WALL
                    && map.get(sh) != ArmyUnitRole.SKY_LURE) {
                int wall = roleHolder(map, names, ArmyUnitRole.SHIELD_WALL);
                if (wall < 0) {
                    map.put(sh, ArmyUnitRole.SHIELD_WALL);
                } else {
                    ArmyUnitRole displaced = map.get(sh);
                    map.put(names.get(wall), displaced);
                    map.put(sh, ArmyUnitRole.SHIELD_WALL);
                }
            }
        }
        if (bow >= 0) {
            String bw = names.get(bow);
            if (map.get(bw) != ArmyUnitRole.SNIPER
                    && map.get(bw) != ArmyUnitRole.SKY_LURE) {
                int sniper = roleHolder(map, names, ArmyUnitRole.SNIPER);
                if (sniper < 0) {
                    map.put(bw, ArmyUnitRole.SNIPER);
                } else {
                    ArmyUnitRole displaced = map.get(bw);
                    map.put(names.get(sniper), displaced);
                    map.put(bw, ArmyUnitRole.SNIPER);
                }
            }
        }
        return map;
    }
}
