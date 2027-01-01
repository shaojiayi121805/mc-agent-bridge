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

/** 联邦：一种职责，下辖若干小队，一个本地模型调战役部署。 */
final class ArmyFederation {
    final String name;
    final ArmyRole role;
    final List<ArmySquad> squads = new ArrayList<>();
    String model = "";
    volatile String plan = "待命";
    volatile ArmyTactic tactic = ArmyTactic.SCREEN_KITE;
    volatile ArmyTactic manualTactic = null;
    /** 联邦战略：孙子兵法/三十六计的可执行化条目。 */
    volatile ArmyStratagem stratagem = ArmyStratagem.KNOW_ENEMY;
    volatile ArmyStratagem manualStratagem = null;
    volatile String objectiveCn = "";
    volatile long lastPlanAt = 0L;
    volatile double share = 0;

    ArmyFederation(String name, ArmyRole role) {
        this.name = name;
        this.role = role;
        this.share = role.share;
    }

    int size() {
        int n = 0;
        for (ArmySquad s : squads) n += s.members.size();
        return n;
    }

    String json() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < squads.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(squads.get(i).json());
        }
        sb.append(']');
        return Json.obj(
                "name", Json.q(name),
                "role", Json.q(role.name()),
                "roleCn", Json.q(role.cn),
                "model", Json.q(model),
                "plan", Json.q(plan),
                "tactic", Json.q(tactic.name()),
                "tacticCn", Json.q(tactic.cn),
                "stratagem", Json.q(stratagem.name()),
                "stratagemCn", Json.q(stratagem.cn),
                "stratagemSource", Json.q(stratagem.source),
                "stratagemDesc", Json.q(stratagem.desc),
                "stratagemRule", Json.q(stratagem.targetRule.cn),
                "objective", Json.q(objectiveCn),
                "share", Json.num(share),
                "size", Integer.toString(size()),
                "squads", sb.toString());
    }
}
