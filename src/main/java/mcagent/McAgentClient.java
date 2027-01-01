/*
 * mc-agent — 客户端设置界面（GUI）
 * 作者：一个不愿透露的初中生
 *
 * 本文件由 AI（Agent）辅助编写，经人工审校后收录。
 *
 * 只在客户端加载：由 mcagent.mixin.ClientTickMixin 调用，专服不会碰到这里的类。
 */

package mcagent;

import com.mojang.blaze3d.platform.Window;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * 客户端侧入口：监听 F9 打开设置界面；首次进世界且没填 key 时自动打开一次。
 */
public final class McAgentClient {

    private static boolean autoChecked = false;
    private static boolean keyWasDown = false;
    private static long lastOpenAt = 0L;

    private McAgentClient() {
    }

    /** 由 mixin 每 tick 调用（HEAD 注入，出错一律吞掉，绝不影响游戏）。 */
    public static void onTick(Minecraft mc) {
        if (mc == null) return;
        Window win = mc.getWindow();
        if (win == null) return;

        long now = System.currentTimeMillis();

        /* 首进世界：没填 key 就自动弹一次，别让新用户对着黑框猜 */
        if (mc.player != null && !autoChecked) {
            autoChecked = true;
            if (now - lastOpenAt > 1000L && readValue("brain.apiKey").isEmpty()) {
                open(mc);
                return;
            }
        }

        boolean down;
        try {
            down = GLFW.glfwGetKey(win.handle(), GLFW.GLFW_KEY_F9) == GLFW.GLFW_PRESS;
        } catch (Throwable t) {
            return;
        }
        if (down && !keyWasDown && now - lastOpenAt > 500L) {
            open(mc);
        }
        keyWasDown = down;
    }

    private static void open(Minecraft mc) {
        lastOpenAt = System.currentTimeMillis();
        try {
            mc.setScreenAndShow(new McAgentConfigScreen());
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 打开设置界面失败", t);
        }
    }

    /* ----------------------------- 配置读写 ----------------------------- */

    public static File configFile() {
        File dir = new File("config");
        return new File(dir, "mcagent.properties");
    }

    public static Properties load() {
        Properties p = new Properties();
        File f = configFile();
        if (f.isFile()) {
            try (Reader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (IOException e) {
                McAgentMod.LOG.warn("[mc-agent] 读取配置失败: " + e.getMessage());
            }
        }
        return p;
    }

    public static String readValue(String key) {
        String v = load().getProperty(key);
        return v == null ? "" : v.trim();
    }

    public static int readInt(String key, int def) {
        try {
            return Integer.parseInt(readValue(key));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static boolean readBool(String key, boolean def) {
        String v = readValue(key);
        return v.isEmpty() ? def : Boolean.parseBoolean(v);
    }

    /**
     * 按「保留注释、只改值」的方式写回 properties。
     * 新键追加在文件末尾，缺行自动补，不重排原有内容。
     */
    public static void save(Map<String, String> values) throws IOException {
        File f = configFile();
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();

        List<String> lines = new ArrayList<>();
        if (f.isFile()) {
            try (Reader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
                java.io.BufferedReader br = new java.io.BufferedReader(r);
                String line;
                while ((line = br.readLine()) != null) lines.add(line);
            }
        }

        Map<String, String> pending = new LinkedHashMap<>(values);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String k = trimmed.substring(0, eq).trim();
            if (pending.containsKey(k)) {
                lines.set(i, k + "=" + pending.remove(k));
            }
        }
        for (Map.Entry<String, String> e : pending.entrySet()) {
            lines.add(e.getKey() + "=" + e.getValue());
        }

        StringBuilder sb = new StringBuilder();
        for (String line : lines) sb.append(line).append('\n');
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(sb.toString());
        }
    }

    /** 存盘后调用：让 AgentControl 重新读一遍配置，不用重启游戏。 */
    public static void reloadAgent() {
        try {
            AgentControl.INSTANCE.reloadConfig();
        } catch (Throwable t) {
            McAgentMod.LOG.warn("[mc-agent] 重新加载配置失败", t);
        }
    }

    public static void notifyPlayer(Component msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) {
            mc.player.sendSystemMessage(msg);
        }
    }
}
