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

/** 单个游戏内角色（从服务器线程采样出来的只读快照）。 */
final class ArmyUnit {
    final String name;
    ArmyUnitRole role = ArmyUnitRole.SUPPORT;
    double hp = 20, maxHp = 20;
    double x, y, z;
    boolean alive = true;
    Gear gear = new Gear();
    String focus = "";
    String note = "";

    ArmyUnit(String name) {
        this.name = name;
    }

    double hpRatio() {
        return maxHp <= 0 ? 0 : hp / maxHp;
    }

    String json() {
        return Json.obj(
                "name", Json.q(name),
                "role", Json.q(role.name()),
                "roleCn", Json.q(role.cn),
                "duty", Json.q(role.duty),
                "hp", Json.num(hp),
                "maxHp", Json.num(maxHp),
                "x", Json.num(x), "y", Json.num(y), "z", Json.num(z),
                "alive", alive ? "true" : "false",
                "focus", Json.q(focus),
                "note", Json.q(note),
                "gear", gear.json());
    }

    /** 背包读数（只统计，不动东西）。 */
    static final class Gear {
        boolean sword, shield, bow, elytra;
        int arrows, food, golden, blocks, fireworks;
        int weaponSlot = -1;
        int bowSlot = -1;
        String weaponPath = "";

        String json() {
            return Json.obj("sword", sword ? "true" : "false",
                    "shield", shield ? "true" : "false",
                    "bow", bow ? "true" : "false",
                    "arrows", Integer.toString(arrows),
                    "food", Integer.toString(food),
                    "golden", Integer.toString(golden),
                    "blocks", Integer.toString(blocks),
                    "elytra", elytra ? "true" : "false",
                    "fireworks", Integer.toString(fireworks),
                    "weaponPath", Json.q(weaponPath));
        }

        static Gear of(ServerPlayer p) {
            Gear g = new Gear();
            if (p == null) return g;
            var inv = p.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                var st = inv.getItem(i);
                if (st == null || st.isEmpty()) continue;
                String path = pathOf(st);
                int n = st.getCount();
                if (isWeapon(path)) {
                    g.sword = true;
                    if (g.weaponSlot < 0 && i < 9) {
                        g.weaponSlot = i;
                        g.weaponPath = path;
                    }
                }
                if (path.equals("shield")) g.shield = true;
                if (path.equals("bow") || path.equals("crossbow")) {
                    g.bow = true;
                    if (g.bowSlot < 0 && i < 9) g.bowSlot = i;
                }
                if (path.equals("arrow") || path.equals("spectral_arrow")
                        || path.endsWith("tipped_arrow")) {
                    g.arrows += n;
                }
                if (isFood(path)) {
                    g.food += n;
                    if (path.equals("golden_apple") || path.equals("enchanted_golden_apple")) {
                        g.golden += n;
                    }
                }
                if (isBlock(path)) g.blocks += n;
                if (path.equals("elytra")) g.elytra = true;
                if (path.equals("firework_rocket")) g.fireworks += n;
            }
            return g;
        }

        static boolean isWeapon(String p) {
            return p.endsWith("_sword") || p.endsWith("_axe")
                    || p.endsWith("_spear") || p.equals("mace") || p.equals("trident");
        }

        static boolean isFood(String p) {
            return p.equals("bread") || p.startsWith("cooked_")
                    || p.equals("golden_apple") || p.equals("enchanted_golden_apple")
                    || p.equals("apple") || p.equals("carrot")
                    || p.equals("baked_potato");
        }

        static boolean isBlock(String p) {
            return p.equals("cobblestone") || p.equals("dirt")
                    || p.equals("stone") || p.endsWith("_planks");
        }

        static String pathOf(ItemStack st) {
            if (st == null || st.isEmpty()) return "";
            try {
                return net.minecraft.core.registries.BuiltInRegistries.ITEM
                        .getKey(st.getItem()).getPath();
            } catch (Throwable t) {
                return "";
            }
        }
    }
}
