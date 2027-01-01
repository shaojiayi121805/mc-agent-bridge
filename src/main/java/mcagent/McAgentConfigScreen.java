/*
 * mc-agent — 客户端设置界面（GUI 画面）
 * 作者：一个不愿透露的初中生
 *
 * 本文件由 AI（Agent）辅助编写，经人工审校后收录。
 *
 * 设计原则：只用原版控件（EditBox / Button），不自绘贴图，跟着版本走不折腾。
 */

package mcagent;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * F9 打开：填 key、改接口地址与模型、调档位/步数/回显、开关分层军团。
 * 保存即生效，不用重启。
 */
public final class McAgentConfigScreen extends Screen {

    /* 档位与可选项：写死成几档，避免用户手打出不存在的值 */
    private static final String[] TIERS = {"eco", "standard", "pro", "custom"};
    private static final int[] TOKENS = {900, 1200, 2000, 3000, 4000};
    private static final int[] STEPS = {3, 4, 6, 8, 12};

    private static final int LABEL = 0xFF9AA0A6;
    private static final int TITLE = 0xFFFFFFFF;

    private EditBox keyBox;
    private EditBox baseBox;
    private EditBox modelBox;
    private EditBox prefixBox;
    private Button tierBtn;
    private Button tokenBtn;
    private Button stepBtn;
    private Button echoBtn;
    private Button armyBtn;

    private int tierIdx;
    private int tokenIdx;
    private int stepIdx;
    private boolean echo;
    private boolean armyOn;

    public McAgentConfigScreen() {
        super(Component.literal("MC Agent 设置"));
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int x = cx - 120;
        int w = 240;

        /*
         * 【2026-11-28 修：GUI 缩放 3 时下半屏按钮点不到】
         * 原来坐标写死在 y=52..312。1280×720 窗口 + GUI Scale 3 → 虚拟高度只有 240，
         * y=284 的军团开关、y=312 的保存/取消全在屏幕外，用户根本按不到"保存"。
         * 现在按 this.height 动态起排，最少 240 高也能全放下（行距 24）。
         */
        int top = Math.max(22, Math.min(46, this.height / 2 - 100));
        int row = top;
        int step = 24;

        String apiKey = McAgentClient.readValue("brain.apiKey");
        String baseUrl = McAgentClient.readValue("brain.baseUrl");
        String model = McAgentClient.readValue("brain.apiModel");
        String prefix = McAgentClient.readValue("chat.prefix");
        String tier = McAgentClient.readValue("brain.tier");
        int maxTokens = McAgentClient.readInt("agent.maxTokens", 900);
        int maxSteps = McAgentClient.readInt("agent.maxSteps", 6);
        this.echo = McAgentClient.readBool("chat.echo", true);
        this.armyOn = Army.isEnabled();

        this.tierIdx = Math.max(0, indexOf(TIERS, tier));
        this.tokenIdx = nearest(TOKENS, maxTokens);
        this.stepIdx = nearest(STEPS, maxSteps);

        this.keyBox = new EditBox(this.font, x, row, w, 20, Component.literal("API 密钥"));
        this.keyBox.setMaxLength(200);
        this.keyBox.setValue(apiKey);
        this.keyBox.setHint(Component.literal("sk-... 留空 = 用本机 Ollama"));
        this.addRenderableWidget(this.keyBox);

        row += step;
        this.baseBox = new EditBox(this.font, x, row, w, 20, Component.literal("接口地址"));
        this.baseBox.setMaxLength(200);
        this.baseBox.setValue(baseUrl);
        this.baseBox.setHint(Component.literal("baseUrl：默认 https://api.deepseek.com/v1"));
        this.addRenderableWidget(this.baseBox);

        row += step;
        this.modelBox = new EditBox(this.font, x, row, w, 20, Component.literal("模型名"));
        this.modelBox.setMaxLength(120);
        this.modelBox.setValue(model);
        this.modelBox.setHint(Component.literal("apiModel：默认 deepseek-chat"));
        this.addRenderableWidget(this.modelBox);

        row += step;
        this.prefixBox = new EditBox(this.font, x, row, 60, 20, Component.literal("聊天前缀"));
        this.prefixBox.setMaxLength(4);
        this.prefixBox.setValue(prefix.isEmpty() ? "<<" : prefix);
        this.addRenderableWidget(this.prefixBox);

        /* 档位循环按钮：点一下换一个，标签跟着变 */
        this.tierBtn = Button.builder(Component.literal(tierLabel()),
                b -> { this.tierIdx = (this.tierIdx + 1) % TIERS.length; b.setMessage(Component.literal(tierLabel())); })
                .bounds(x + 70, row, 170, 20).build();
        this.addRenderableWidget(this.tierBtn);

        row += step;
        this.stepBtn = Button.builder(Component.literal(stepLabel()),
                b -> { this.stepIdx = (this.stepIdx + 1) % STEPS.length; b.setMessage(Component.literal(stepLabel())); })
                .bounds(x, row, 115, 20).build();
        this.addRenderableWidget(this.stepBtn);

        this.tokenBtn = Button.builder(Component.literal(tokenLabel()),
                b -> { this.tokenIdx = (this.tokenIdx + 1) % TOKENS.length; b.setMessage(Component.literal(tokenLabel())); })
                .bounds(x + 125, row, 115, 20).build();
        this.addRenderableWidget(this.tokenBtn);

        row += step;
        this.echoBtn = Button.builder(Component.literal(echoLabel()),
                b -> { this.echo = !this.echo; b.setMessage(Component.literal(echoLabel())); })
                .bounds(x, row, 115, 20).build();
        this.addRenderableWidget(this.echoBtn);

        /* 分层军团开关：灵感流功能，默认关；开了才会起后台循环、调联邦/小队模型 */
        this.armyBtn = Button.builder(Component.literal(armyLabel()), b -> {
            this.armyOn = !this.armyOn;
            Army.setEnabled(this.armyOn);
            b.setMessage(Component.literal(armyLabel()));
        }).bounds(x + 125, row, 115, 20).build();
        this.addRenderableWidget(this.armyBtn);

        /* 预设：一键把地址/模型填好，省得背 URL；三个并排，窄屏也放得下 */
        row += step;
        this.addRenderableWidget(Button.builder(Component.literal("DeepSeek"),
                b -> preset("https://api.deepseek.com/v1", "deepseek-chat")).bounds(x, row, 76, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("魔搭"),
                b -> preset("https://api-inference.modelscope.cn/v1", "deepseek-ai/DeepSeek-V4.1-Flash-1017"))
                .bounds(x + 82, row, 76, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Ollama"),
                b -> preset("http://127.0.0.1:11434/api/chat", "qwen3:4B")).bounds(x + 164, row, 76, 20).build());

        row += step;
        this.addRenderableWidget(Button.builder(Component.literal("保存并关闭"), b -> this.save())
                .bounds(x, row, 115, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("取消"), b -> this.onClose())
                .bounds(x + 125, row, 115, 20).build());

        this.hintY = row + 24;
    }

    private int hintY = 220;

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        /* 【2026-11-28 修：一帧模糊两次必崩】
         * MC 26.2 的 Screen.extractRenderState 自己会做背景 + 模糊；
         * 这里再手动调一次 this.extractBackground(...)，同一帧就模糊两次，直接抛
         *   IllegalStateException: Can only blur once per frame
         * 表现是首进世界自动弹设置界面时整屏渲染报错、界面打不开。
         * 现在背景与控件交给 super，本类只补文字标签。 */
        super.extractRenderState(g, mouseX, mouseY, partialTick);

        int cx = this.width / 2;
        int x = cx - 120;
        int titleY = Math.max(6, hintY - 216);

        g.centeredText(this.font, "MC Agent 设置", cx, titleY, TITLE);
        g.text(this.font, "F9 打开 · 保存即生效 · 留空 key 走本机 Ollama", x, hintY, LABEL);
    }

    @Override
    public boolean isPauseScreen() {
        /* 联机时也不要暂停世界，让人能边看边改 */
        return false;
    }

    private void save() {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("brain.apiKey", this.keyBox.getValue().trim());
        v.put("brain.baseUrl", this.baseBox.getValue().trim());
        v.put("brain.apiModel", this.modelBox.getValue().trim());
        v.put("brain.tier", TIERS[this.tierIdx]);
        v.put("agent.maxSteps", String.valueOf(STEPS[this.stepIdx]));
        v.put("agent.maxTokens", String.valueOf(TOKENS[this.tokenIdx]));
        v.put("chat.echo", String.valueOf(this.echo));
        String prefix = this.prefixBox.getValue().trim();
        v.put("chat.prefix", prefix.isEmpty() ? "<<" : prefix);

        try {
            McAgentClient.save(v);
            McAgentClient.reloadAgent();
            McAgentClient.notifyPlayer(Component.literal("§a[mc-agent]§r 设置已保存并生效"));
        } catch (Throwable t) {
            McAgentClient.notifyPlayer(Component.literal("§c[mc-agent]§r 保存失败：" + t.getMessage()));
            McAgentMod.LOG.warn("[mc-agent] 保存设置失败", t);
            return;
        }
        this.onClose();
    }

    private void preset(String baseUrl, String model) {
        this.baseBox.setValue(baseUrl);
        this.modelBox.setValue(model);
        if (!baseUrl.contains("127.0.0.1")) {
            this.tierIdx = 1;
            this.tierBtn.setMessage(Component.literal(tierLabel()));
        }
    }

    private String tierLabel() {
        return "档位：" + TIERS[this.tierIdx];
    }

    private String stepLabel() {
        return "最多步数：" + STEPS[this.stepIdx];
    }

    private String tokenLabel() {
        return "输出上限：" + TOKENS[this.tokenIdx];
    }

    private String echoLabel() {
        return "聊天回显：" + (this.echo ? "开" : "关");
    }

    private String armyLabel() {
        return "军团：" + (this.armyOn ? "开" : "关");
    }

    private static int indexOf(String[] arr, String v) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i].equalsIgnoreCase(v)) return i;
        }
        return 1;
    }

    private static int nearest(int[] arr, int v) {
        int best = 0;
        for (int i = 0; i < arr.length; i++) {
            if (Math.abs(arr[i] - v) < Math.abs(arr[best] - v)) best = i;
        }
        return best;
    }
}
