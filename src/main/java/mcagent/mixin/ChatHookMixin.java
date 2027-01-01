/*
 * mc-agent — Minecraft 智能体桥接模组
 * 作者：一个不愿透露的初中生
 *
 * 本文件由 AI（Agent）辅助编写，经人工审校后收录。
 * 详见 NOTICE.md §1.1。
 */

package mcagent.mixin;

import java.lang.reflect.Method;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 聊天拦截：把玩家在聊天框里发的消息转交给 AgentControl。
 *
 * 行为：
 *   - 消息以配置的前缀开头（默认 <<）  -> 拦下，不进入游戏公共聊天，转给外部程序
 *   - 其他消息                      -> 放行，正常进入游戏聊天
 *
 * 这样你正常聊天不受影响，只有叫 AI 的时候才走外部通道。
 *
 * 注意：前缀不要用 '/' 开头。Minecraft 的 ChatScreen.handleChatInput 会把
 * '/' 开头的输入 sendCommand() 掉（走 ServerboundChatCommandPacket），
 * 本 Mixin 挂在聊天包上，收不到。
 *
 * 为什么放在独立子包 mcagent.mixin：
 * mixins.json 的 package 覆盖区内的类会被 Mixin 视为 mixin 类，
 * 普通类一旦落在同一包内就无法被直接加载
 * （IllegalClassLoadError: ... cannot be referenced directly）。
 *
 * 为什么用反射访问 AgentControl：
 * AgentControl 是包私有类型，跨包不能直接引用；这里通过反射拿到
 * 单例与两个 public 方法，避免为了跨包把内部实现类改成 public。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ChatHookMixin {

    private static Object   mcagent$control;
    private static Method   mcagent$chatPrefix;
    private static Method   mcagent$onPlayerChat;
    private static boolean  mcagent$reflectionFailed;

    private static void mcagent$initReflection() {
        if (mcagent$control != null || mcagent$reflectionFailed) return;
        try {
            Class<?> cls = Class.forName("mcagent.AgentControl");
            /*
             * 【2026-11-28 修 P0-1：必须 setAccessible(true)】
             *
             * AgentControl 是**包私有**类（final class，前面没有 public），
             * 而本类在 mcagent.mixin 包里。Java 反射的访问检查看的是
             * **成员所属的那个类**：INSTANCE 自身虽是 public static final，
             * 但所属类包私有，跨包 get()/invoke() 会直接抛
             *   IllegalAccessException: ... cannot access a member of class
             *   mcagent.AgentControl with modifiers "public static final"
             *
             * 原来的写法没有 setAccessible，异常被 catch 吞掉、
             * reflectionFailed 置真，之后每次聊天 control==null 直接 return，
             * 表现为"游戏里打 << 没有任何反应"。
             *
             * 模组跑在未命名模块（classpath）上，未命名模块默认对反射开放，
             * 因此 setAccessible(true) 在 JDK 17/21/25 上都能成立。
             */
            java.lang.reflect.Field inst = cls.getField("INSTANCE");
            inst.setAccessible(true);
            mcagent$control = inst.get(null);

            Method prefix = cls.getMethod("chatPrefix");
            prefix.setAccessible(true);
            mcagent$chatPrefix = prefix;

            Method hook = cls.getMethod("onPlayerChat", String.class, String.class);
            hook.setAccessible(true);
            mcagent$onPlayerChat = hook;
        } catch (Throwable t) {
            mcagent$reflectionFailed = true;
            mcagent.McAgentMod.LOG.warn("[mc-agent] 反射通道不可用: " + t);
        }
    }

    /* Mixin 会在编译期把这个方法体注入目标类，因此这里的 this 其实就是目标实例 */
    private ServerGamePacketListenerImpl mcagent$self() {
        return (ServerGamePacketListenerImpl) (Object) this;
    }

    /* require = 0：万一分级失败，只让聊天功能失效，绝不崩游戏 */
    @Inject(method = "handleChat", at = @At("HEAD"), cancellable = true, require = 0)
    private void mcagent$onChat(ServerboundChatPacket packet, CallbackInfo ci) {
        try {
            mcagent$initReflection();
            if (mcagent$control == null) return;

            String raw = packet.message();
            if (raw == null || raw.isEmpty()) return;

            /*
             * 去掉尾部空白再比，这样 '<<' 和 '<< ' 都能触发：
             * 用户打 '<<你好' 和 '<< 你好' 都认。
             */
            String key = ((String) mcagent$chatPrefix.invoke(mcagent$control)).trim();
            if (key.isEmpty()) return;

            if (raw.startsWith(key)) {
                String text = raw.substring(key.length()).trim();
                ServerPlayer p = mcagent$self().getPlayer();
                String sender = p != null ? p.getGameProfile().name() : "?";
                mcagent$onPlayerChat.invoke(mcagent$control, sender, text);
                ci.cancel();
            }
        } catch (Throwable t) {
            /* 拦截逻辑绝不能影响正常游戏 */
            mcagent.McAgentMod.LOG.warn("[mc-agent] 聊天拦截异常: " + t);
        }
    }
}
