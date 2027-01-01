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

/** 队形（参考稿 Formation 7 种）。slot 返回 {朝敌方向, 横向} 的局部坐标。 */
enum ArmyFormation {
    WEDGE("楔形", "先锋突前，两翼展开"),
    LINE("横列", "正面齐线推进"),
    ARROWHEAD("箭头", "一点突破"),
    CIRCLE("合围", "四面收紧"),
    AIR_CORRIDOR("空中走廊", "纵向空域编队，逐层掩护"),
    SCATTER("散开", "规避 AOE/爆炸"),
    CONGA("纵队", "狭窄地形单列跟进");

    final String cn;
    final String desc;

    ArmyFormation(String cn, String desc) {
        this.cn = cn;
        this.desc = desc;
    }

    /** 第 i 个人在 n 人队形里的局部格 {前, 横}。纯几何，不依赖世界。 */
    double[] slot(int i, int n) {
        int count = Math.max(1, n);
        switch (this) {
            case WEDGE: {
                if (i == 0) return new double[]{3.2, 0};
                int row = (i + 1) / 2;
                double side = (i % 2 == 1) ? -1 : 1;
                return new double[]{3.2 - row * 1.6, side * row * 1.5};
            }
            case LINE:
                return new double[]{1.6, (i - (count - 1) / 2.0) * 1.8};
            case ARROWHEAD: {
                if (i == 0) return new double[]{3.6, 0};
                double side = (i % 2 == 1) ? -1 : 1;
                int rank = (i + 1) / 2;
                return new double[]{3.6 - rank * 1.1, side * rank * 1.0};
            }
            case CIRCLE: {
                double a = 2 * Math.PI * i / count;
                return new double[]{Math.cos(a) * 3.4, Math.sin(a) * 3.4};
            }
            case AIR_CORRIDOR:
                return new double[]{i * 1.8, 0};
            case SCATTER: {
                double a = 2 * Math.PI * i / count + 0.35;
                double r = 4.5 + (i % 3) * 0.9;
                return new double[]{Math.cos(a) * r, Math.sin(a) * r};
            }
            case CONGA:
            default:
                return new double[]{-1.9 * i, (i % 2 == 0 ? 0.35 : -0.35)};
        }
    }

    /** 空中走廊才给高度层；没有鞘翅的人贴地。 */
    double heightOffset(int i, boolean airCapable) {
        if (this == AIR_CORRIDOR && airCapable) return 1.5 + (i % 3) * 3.0;
        return 0;
    }

    static ArmyFormation pick(ArmyTactic tactic, boolean aoeNear, boolean airCapable) {
        if (tactic == ArmyTactic.LURE_UPWARD || tactic == ArmyTactic.BAIT_AND_SWITCH) {
            return airCapable ? AIR_CORRIDOR : WEDGE;
        }
        if (tactic == ArmyTactic.VERTICAL_AMBUSH || tactic == ArmyTactic.HOLD_HIGH) {
            return airCapable ? AIR_CORRIDOR : LINE;
        }
        if (aoeNear) return SCATTER;
        switch (tactic) {
            case PINCER: return CIRCLE;
            case SCREEN_KITE: return LINE;
            case RUNNING_BATTLE: return CONGA;
            case FRONTLINE_PRESS: return ARROWHEAD;
            default: return WEDGE;
        }
    }
}
