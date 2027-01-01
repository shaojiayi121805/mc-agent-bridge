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
 * F9 打开：填云端 API Key、改聊天前缀/步数/回显。
 * 只保留一个云端大模型 API；接口地址与模型名仍可在 config/mcagent.properties 里改。
 * 保存即生效，不用重启。
 */
public final class McAgentConfigScreen extends Screen {

    private static final int[] TOKENS = {900, 1200, 2000, 3000, 4000};
    private static final int[] STEPS = {3, 4, 6, 8, 12};

    private static final int LABEL = 0xFF9AA0A6;
    private static final int TITLE = 0xFFFFFFFF;

    private EditBox keyBox;
    private EditBox prefixBox;
    private Button tokenBtn;
    private Button stepBtn;
    private Button echoBtn;

    private int tokenIdx;
    private int stepIdx;
    private boolean echo;

    public McAgentConfigScreen() {
        super(Component.literal("MC Agent 设置"));
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int x = cx - 120;
        int w = 240;

        int top = Math.max(22, Math.min(46, this.height / 2 - 80));
        int row = top;
        int step = 24;

        String apiKey = McAgentClient.readValue("brain.apiKey");
        String prefix = McAgentClient.readValue("chat.prefix");
        int maxTokens = McAgentClient.readInt("agent.maxTokens", 900);
        int maxSteps = McAgentClient.readInt("agent.maxSteps", 6);
        this.echo = McAgentClient.readBool("chat.echo", true);

        this.tokenIdx = nearest(TOKENS, maxTokens);
        this.stepIdx = nearest(STEPS, maxSteps);

        this.keyBox = new EditBox(this.font, x, row, w, 20, Component.literal("云端 API Key"));
        this.keyBox.setMaxLength(200);
        this.keyBox.setValue(apiKey);
        this.keyBox.setHint(Component.literal("sk-... 只填一个云端大模型的 API Key"));
        this.addRenderableWidget(this.keyBox);

        row += step;
        this.prefixBox = new EditBox(this.font, x, row, 60, 20, Component.literal("聊天前缀"));
        this.prefixBox.setMaxLength(4);
        this.prefixBox.setValue(prefix.isEmpty() ? "<<" : prefix);
        this.addRenderableWidget(this.prefixBox);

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
                .bounds(x, row, 240, 20).build();
        this.addRenderableWidget(this.echoBtn);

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
        super.extractRenderState(g, mouseX, mouseY, partialTick);

        int cx = this.width / 2;
        int x = cx - 120;
        int titleY = Math.max(6, hintY - 168);

        g.centeredText(this.font, "MC Agent 设置", cx, titleY, TITLE);
        g.text(this.font, "F9 打开 · 保存即生效 · 云端接口/模型可在配置文件中改", x, hintY, LABEL);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void save() {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("brain.apiKey", this.keyBox.getValue().trim());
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

    private String stepLabel() {
        return "最多步数：" + STEPS[this.stepIdx];
    }

    private String tokenLabel() {
        return "输出上限：" + TOKENS[this.tokenIdx];
    }

    private String echoLabel() {
        return "聊天回显：" + (this.echo ? "开" : "关");
    }

    private static int nearest(int[] arr, int v) {
        int best = 0;
        for (int i = 0; i < arr.length; i++) {
            if (Math.abs(arr[i] - v) < Math.abs(arr[best] - v)) best = i;
        }
        return best;
    }
}
