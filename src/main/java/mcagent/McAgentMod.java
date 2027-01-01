/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * AI 辅助声明
 *   本文件由作者在 AI 辅助下完成（模型：豆包工作客户端内的 DeepSeek-V4.1 flash 1017、
 *   DeepSeek-V4.1 flash 1214，以及部分 DeepSeek Harness 内 DeepSeek 官方 API 的
 *   DeepSeek-V4.1 flash 1017）：结构拆分、战斗逻辑实现、调试与文档整理均有 AI 参与；
 *   作者对最终代码、行为与许可合规负责。
 *
 * 外部来源与致谢
 *   1. 设计参考：战斗系统的分层思路与部分战术/风格参数表，参考了「通义千问」生成的
 *      三份设计稿（CombatModule、CombatSupplement、终极战斗核心 v12.0），只参考设计，
 *      未复制其源码；三份稿子本身也未被拆入本工程。
 *   2. 平台与依赖：Minecraft / Fabric Loader / Fabric Carpet / Mixin / SLF4J。
 *      各依赖的许可与归属见同仓库根目录 NOTICE.md。
 *   3. litematic 文件格式：按 Litematica（Masa 项目）公开的格式说明自行实现解析，
 *      未复制其代码。
 *
 * 本草稿为单文件版：19 个类合并成一个 McAgentMod.java（2026-11-20 生成）。
 * 约定：只有 McAgentMod 是 public 顶层类（文件名必须与它一致），其余同为包内可见；
 * 原 mcagent.combat / mcagent.mixin 两个子包的类已并入 mcagent 包，
 * 因此 mcagent.mixins.json 的 package 与 mixin 名要相应改成 mcagent / ChatHookMixin。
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

/**
 * MC Agent Bridge —— Carpet 假人远程驱动扩展包
 *
 * 作用：
 *   1. 向 Carpet 注册扩展，在服务器(含单人存档的集成交互服)启动时开一个本地 HTTP 接口
 *   2. 通过该接口生成/驱动 Carpet 假人（假人 = 完整的 ServerPlayer，正常玩家能做的它都能做）
 *   3. 双向聊天：把你聊天框里发的消息送给外部程序，把外部程序的回复显示回聊天框
 *
 * 安全：只监听 127.0.0.1，外部网络无法访问。
 */
public class McAgentMod implements ModInitializer {

    public static final String MOD_ID = "mcagent";
    public static final Logger LOG = LoggerFactory.getLogger("mc-agent");

    @Override
    public void onInitialize() {
        LOG.info("[mc-agent] 初始化中 ... 版本 {}",
                FabricLoader.getInstance()
                        .getModContainer(MOD_ID)
                        .map(c -> c.getMetadata().getVersion().getFriendlyString())
                        .orElse("?"));

        /* 把扩展注册给 Carpet。Carpet 会在服务器启动/停止时回调我们。 */
        try {
            carpet.CarpetServer.manageExtension(new AgentExtension());
            LOG.info("[mc-agent] 已注册 Carpet 扩展");
            AgentControl.INSTANCE.console("§7[mc-agent]§r 扩展已加载，等待存档载入 ...");
        } catch (Throwable t) {
            LOG.error("[mc-agent] 注册 Carpet 扩展失败：Carpet 没装或版本不匹配", t);
        }
    }
}

