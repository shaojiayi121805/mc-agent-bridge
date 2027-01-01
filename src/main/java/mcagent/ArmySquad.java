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

/** 小队：3~5 人，一个本地模型调战术；v2 里它自己会站位/集火。 */
final class ArmySquad {
    final String name;
    final ArmyRole role;
    final List<String> members = new ArrayList<>();
    final LinkedHashMap<String, ArmyUnitRole> roles = new LinkedHashMap<>();
    String model = "";
    /** 由本地模型/上级给出的姿态词，只作参考，不再决定生死。 */
    volatile String stance = "待命";
    volatile ArmyFormation formation = ArmyFormation.WEDGE;
    volatile ArmyFormation manualFormation = null;
    volatile ArmyTactic tactic = ArmyTactic.SCREEN_KITE;
    volatile String state = "待命";
    volatile String focus = "";
    volatile double ax, ay, az;
    /** 所属联邦的前压层（后勤 -8 / 主力 0 / 突击 +6 / 推进 +12）。 */
    volatile int fedForward = 0;
    /** 合围时左右镜像：同联邦的两个队，一个往左包，一个往右包，才是真夹击。 */
    int mirror = 1;
    volatile long lastActAt = 0L;
    volatile long formationChangedAt = 0L;
    volatile String note = "";

    ArmySquad(String name, ArmyRole role) {
        this.name = name;
        this.role = role;
    }

    ArmyUnitRole roleOf(String member) {
        return roles.getOrDefault(member, ArmyUnitRole.SUPPORT);
    }

    int countRole(ArmyUnitRole r) {
        int n = 0;
        for (ArmyUnitRole x : roles.values()) if (x == r) n++;
        return n;
    }

    int fighters() {
        int n = 0;
        for (ArmyUnitRole r : roles.values()) {
            if (r != ArmyUnitRole.MEDIC && r != ArmyUnitRole.SUPPORT) n++;
        }
        return n;
    }

    String rolesJson() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, ArmyUnitRole> e : roles.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(Json.q(e.getKey())).append(':').append(Json.q(e.getValue().name()));
        }
        sb.append('}');
        return sb.toString();
    }

    String json() {
        StringBuilder roster = new StringBuilder("[");
        for (int i = 0; i < members.size(); i++) {
            if (i > 0) roster.append(',');
            String m = members.get(i);
            ArmyUnitRole r = roleOf(m);
            roster.append(Json.obj("name", Json.q(m), "role", Json.q(r.name()),
                    "roleCn", Json.q(r.cn)));
        }
        roster.append(']');
        return Json.obj(
                "name", Json.q(name),
                "role", Json.q(role.name()),
                "roleCn", Json.q(role.cn),
                "members", Json.q(String.join(",", members)),
                "size", Integer.toString(members.size()),
                "model", Json.q(model),
                "stance", Json.q(stance),
                "formation", Json.q(formation.name()),
                "formationCn", Json.q(formation.cn),
                "tactic", Json.q(tactic.name()),
                "tacticCn", Json.q(tactic.cn),
                "state", Json.q(state),
                "focus", Json.q(focus),
                "note", Json.q(note),
                "anchor", Json.obj("x", Json.num(ax), "y", Json.num(ay), "z", Json.num(az)),
                "roster", roster.toString(),
                "roles", rolesJson());
    }
}
