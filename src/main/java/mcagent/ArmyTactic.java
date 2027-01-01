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

/** 战术方针（参考稿 8 个）。 */
enum ArmyTactic {
    LURE_UPWARD("向上诱敌", "打一下就往上走，让敌人追进空中战场"),
    HOLD_HIGH("高处固守", "占领高空平台，俯射压制"),
    VERTICAL_AMBUSH("垂直伏击", "高空蓄势，俯冲打完立刻拔升"),
    PINCER("侧翼包抄", "分兵两翼合拢，正面试压"),
    SCREEN_KITE("掩护风筝", "盾墙顶住，后排拉扯输出"),
    BAIT_AND_SWITCH("诱换", "假撤诱敌追入空中平台再反打"),
    FRONTLINE_PRESS("正面强压", "全线压上换血"),
    RUNNING_BATTLE("奔袭", "打完就走，全程高速机动");

    final String cn;
    final String desc;

    ArmyTactic(String cn, String desc) {
        this.cn = cn;
        this.desc = desc;
    }

    static ArmyTactic parse(String s, ArmyTactic dft) {
        if (s == null) return dft;
        String t = s.trim().toUpperCase(Locale.ROOT);
        for (ArmyTactic x : values()) {
            if (x.name().equals(t) || x.cn.equals(s.trim())) return x;
        }
        return dft;
    }

    /** 联邦职责 × 军团战略 → 战术。写死，模型只能在空闲时提建议。 */
    static ArmyTactic decide(ArmyRole role, ArmyObjective obj, BattleView v) {
        if (obj == ArmyObjective.DISENGAGE_HOME) return SCREEN_KITE;
        if (obj == ArmyObjective.AIR_SUPREMACY) {
            switch (role) {
                case ASSAULT: return LURE_UPWARD;
                case MAIN: return HOLD_HIGH;
                case SPEARHEAD: return VERTICAL_AMBUSH;
                default: return SCREEN_KITE;
            }
        }
        if (obj == ArmyObjective.ASSASSINATE) {
            return role == ArmyRole.ASSAULT || role == ArmyRole.SPEARHEAD
                    ? PINCER : SCREEN_KITE;
        }
        if (obj == ArmyObjective.RUNNING_BATTLE) {
            return role == ArmyRole.ASSAULT || role == ArmyRole.SPEARHEAD
                    ? RUNNING_BATTLE : SCREEN_KITE;
        }
        if (obj == ArmyObjective.RESOURCE_RAID) {
            return role == ArmyRole.ASSAULT ? PINCER
                    : role == ArmyRole.SPEARHEAD ? FRONTLINE_PRESS : SCREEN_KITE;
        }
        if (obj == ArmyObjective.ESCORT || obj == ArmyObjective.DEFEND_POINT) {
            return role == ArmyRole.ASSAULT ? PINCER
                    : role == ArmyRole.SPEARHEAD ? FRONTLINE_PRESS : SCREEN_KITE;
        }
        if (v.aoeNear) return SCREEN_KITE;
        switch (role) {
            case ASSAULT: return PINCER;
            case SPEARHEAD: return FRONTLINE_PRESS;
            default: return SCREEN_KITE;
        }
    }
}
