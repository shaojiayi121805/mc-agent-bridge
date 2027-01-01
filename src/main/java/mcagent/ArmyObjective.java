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

/** 军团战略目标（参考稿 8 个）。 */
enum ArmyObjective {
    AIR_SUPREMACY("制空权", "把敌人引向空中战场歼灭——假人优势最大化"),
    FRONTLINE_ANNIHILATION("正面歼灭", "空中不可行→拉到正面战场压上"),
    ASSASSINATE("斩首", "绕开杂兵，直取最高威胁"),
    DEFEND_POINT("据点防御", "卡航点/基地死守，不放敌入内"),
    RUNNING_BATTLE("运动战", "逐个击破，全程保持机动"),
    DISENGAGE_HOME("脱离回防", "打不赢就跑，活着才有输出"),
    RESOURCE_RAID("资源破袭", "断敌补给，砸箱子墙"),
    ESCORT("护航", "护送目标到航点");

    final String cn;
    final String desc;

    ArmyObjective(String cn, String desc) {
        this.cn = cn;
        this.desc = desc;
    }

    static ArmyObjective parse(String s, ArmyObjective dft) {
        if (s == null) return dft;
        String t = s.trim().toUpperCase(Locale.ROOT);
        for (ArmyObjective o : values()) {
            if (o.name().equals(t) || o.cn.equals(s.trim())) return o;
        }
        return dft;
    }

    /**
     * 写死的战略优先级（从生存到进攻，越靠前越优先）：
     * 无敌人→据点；残血/劣势→脱离；有鞘翅且敌在空中→制空；单点高威胁→斩首；
     * 敌众我寡→运动战；其余→正面歼灭。
     */
    static ArmyObjective decide(BattleView v) {
        if (v.enemies.isEmpty()) return DEFEND_POINT;
        if (v.aliveUnits <= 0) return DISENGAGE_HOME;
        if (v.hpRatio < 0.35) return DISENGAGE_HOME;
        // 平均血量会被满血幸存者拉高；人数已经打空时也必须脱离
        if (v.aliveUnits <= 2 && v.enemies.size() >= 3) return DISENGAGE_HOME;
        if (v.elytraCount > 0 && v.airThreat) return AIR_SUPREMACY;
        if (v.topThreat >= 85 && v.enemies.size() <= 4) return ASSASSINATE;
        if (v.aliveUnits * 1.7 < v.enemies.size()) return RUNNING_BATTLE;
        return FRONTLINE_ANNIHILATION;
    }
}
