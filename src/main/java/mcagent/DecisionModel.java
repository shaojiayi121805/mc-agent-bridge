package mcagent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 纯 Java 学生模型（线性 pairwise ranker）运行时。
 *
 * <p>职责只有两件：把 54 维特征点乘成 22 个残差、把残差加性叠回规则分。
 * 一切"该不该做这个动作"的硬约束由 {@link CombatDoctrine.ActionScorer} 的 mask 判定，
 * 本类<b>无权推翻 mask</b>；权重缺失、版本不符、特征越界一律退回纯规则。
 *
 * <p>线程安全：加载后只读，可多线程调用；统计字段用 volatile，只作诊断。
 *
 * <p><b>未验证</b>：本文件在编写环境里没有 javac，未编译、未实机运行。
 * 首次编译请重点看 {@link MiniJson} 与 {@link #load(Path)} 的字段名是否与
 * model/weights.json 完全一致。
 */
public final class DecisionModel {

    /** 与 model/weights.json 的 schemaVersion 严格一致，不符即停用。 */
    public static final String SCHEMA = "mc-student-linear-1";

    /** 残差换到规则分尺度的系数：教师分是 0..100，学生输出是 0..1。 */
    private static final double RESIDUAL_SCALE = 40.0;

    /** 单条状态里允许出现的越界特征比例上限，超过就整条退回规则。 */
    private static final double OUT_OF_RANGE_RATIO = 0.25;

    /** z 分数的绝对值上限，超过视为"训练时没见过这种状态"。 */
    private static final double Z_LIMIT = 8.0;

    private final List<String> featureNames;
    private final double[] mean;
    private final double[] std;
    private final double[] invStd;
    private final double[][] weights;   // [action][feature]
    private final double[] bias;        // [action]
    private final String[] actions;
    private final double alpha;
    private final double fallbackThreshold;

    private volatile boolean disabled;
    private volatile String disabledReason = "";
    private volatile long calls;
    private volatile long fallbacks;
    private volatile double lastNanos;

    private DecisionModel(List<String> featureNames, double[] mean, double[] std,
                          double[][] weights, double[] bias, String[] actions,
                          double alpha, double fallbackThreshold) {
        this.featureNames = featureNames;
        this.mean = mean;
        this.std = std;
        this.invStd = new double[std.length];
        for (int i = 0; i < std.length; i++) {
            this.invStd[i] = std[i] == 0.0 ? 1.0 : 1.0 / std[i];
        }
        this.weights = weights;
        this.bias = bias;
        this.actions = actions;
        this.alpha = alpha;
        this.fallbackThreshold = fallbackThreshold;
    }

    // ------------------------------------------------------------------
    // 加载
    // ------------------------------------------------------------------

    /** 读不到 / 版本不符 / 结构不对，都返回一个 disabled 实例，绝不抛异常打断 mod 启动。 */
    public static DecisionModel loadOrDisabled(Path file) {
        try {
            return load(file);
        } catch (Exception e) {
            DecisionModel dm = empty();
            dm.disabled = true;
            dm.disabledReason = e.getClass().getSimpleName() + ": " + e.getMessage();
            return dm;
        }
    }

    private static DecisionModel empty() {
        return new DecisionModel(List.of(), new double[0], new double[0],
                new double[0][], new double[0], new String[0], 0.3, 0.35);
    }

    @SuppressWarnings("unchecked")
    public static DecisionModel load(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        Object root = MiniJson.parse(text);
        if (!(root instanceof Map)) {
            throw new IOException("weights.json 根节点不是对象");
        }
        Map<String, Object> doc = (Map<String, Object>) root;

        String schema = String.valueOf(doc.get("schemaVersion"));
        if (!SCHEMA.equals(schema)) {
            throw new IOException("schemaVersion 不符：文件=" + schema + " 期望=" + SCHEMA);
        }

        List<String> names = new ArrayList<>();
        for (Object o : (List<Object>) doc.get("featureNames")) {
            names.add(String.valueOf(o));
        }

        Map<String, Object> norm = (Map<String, Object>) doc.get("normalization");
        double[] mean = toArray((List<Object>) norm.get("mean"));
        double[] std = toArray((List<Object>) norm.get("std"));
        if (mean.length != names.size() || std.length != names.size()) {
            throw new IOException("归一化长度与特征数不一致");
        }

        Map<String, Object> perAction = (Map<String, Object>) doc.get("perAction");
        int n = perAction.size();
        double[][] w = new double[n][];
        double[] b = new double[n];
        String[] acts = new String[n];
        int k = 0;
        for (Map.Entry<String, Object> e : perAction.entrySet()) {
            Map<String, Object> node = (Map<String, Object>) e.getValue();
            acts[k] = e.getKey();
            b[k] = num(node.get("bias"));
            w[k] = toArray((List<Object>) node.get("weights"));
            if (w[k].length != names.size()) {
                throw new IOException("动作 " + e.getKey() + " 的权重长度与特征数不一致");
            }
            k++;
        }
        if (n != 22) {
            throw new IOException("动作数不符：" + n);
        }

        double alpha = 0.3;
        double threshold = 0.35;
        Object fb = doc.get("fallback");
        if (fb instanceof Map) {
            Map<String, Object> f = (Map<String, Object>) fb;
            if (f.get("alpha") != null) {
                alpha = num(f.get("alpha"));
            }
            if (f.get("fallbackThreshold") != null) {
                threshold = num(f.get("fallbackThreshold"));
            }
        }
        return new DecisionModel(names, mean, std, w, b, acts, alpha, threshold);
    }

    // ------------------------------------------------------------------
    // 推理
    // ------------------------------------------------------------------

    /**
     * 当前状态是否允许用模型（未被停用，且条数对得上）。
     */
    public boolean usable(int featureCount) {
        return !disabled && featureCount == featureNames.size();
    }

    public boolean isDisabled() {
        return disabled;
    }

    public String disabledReason() {
        return disabledReason;
    }

    /**
     * 加性残差融合，返回选中动作在 {@code actionsIn} 里的下标。
     *
     * @param features  54 维原始特征，顺序必须与 weights.json 的 featureNames 一致
     * @param ruleScores 规则分（0..100 同尺度）
     * @param masked     被硬约束封掉的动作，true 表示不可选
     * @param actionsIn  动作名，顺序需与 weights.json 的 perAction 一致
     */
    public Choice choose(double[] features, double[] ruleScores, boolean[] masked, String[] actionsIn) {
        calls++;
        if (!usable(features.length) || ruleScores.length != actionsIn.length || masked.length != actionsIn.length) {
            fallbacks++;
            return new Choice(-1, null, false, "形状不符或模型已停用：" + disabledReason);
        }

        long t0 = System.nanoTime();
        double[] z = new double[features.length];
        int outOfRange = 0;
        for (int i = 0; i < features.length; i++) {
            double zi = (features[i] - mean[i]) * invStd[i];
            if (!Double.isFinite(zi) || Math.abs(zi) > Z_LIMIT) {
                outOfRange++;
            }
            if (zi > Z_LIMIT) {
                zi = Z_LIMIT;
            } else if (zi < -Z_LIMIT) {
                zi = -Z_LIMIT;
            }
            z[i] = zi;
        }

        int allowed = 0;
        double residualSum = 0.0;
        double[] residual = new double[actionsIn.length];
        for (int a = 0; a < actionsIn.length; a++) {
            double acc = bias[a];
            double[] wa = weights[a];
            for (int i = 0; i < z.length; i++) {
                acc += wa[i] * z[i];
            }
            residual[a] = acc;
            if (!masked[a]) {
                allowed++;
                residualSum += acc;
            }
        }

        // 越界太多 = 训练分布外，不硬套，整条退回规则
        if (outOfRange > features.length * OUT_OF_RANGE_RATIO) {
            fallbacks++;
            lastNanos = System.nanoTime() - t0;
            return new Choice(-1, null, false,
                    String.format(Locale.ROOT, "特征越界 %d/%d 超阈值", outOfRange, features.length));
        }
        if (allowed == 0) {
            fallbacks++;
            return new Choice(-1, null, false, "无可选动作");
        }

        double residualMean = residualSum / allowed;
        double[] finalScore = new double[actionsIn.length];
        for (int a = 0; a < actionsIn.length; a++) {
            if (masked[a]) {
                finalScore[a] = Double.NEGATIVE_INFINITY;
            } else {
                finalScore[a] = ruleScores[a] + alpha * RESIDUAL_SCALE * (residual[a] - residualMean);
            }
        }

        int best = -1;
        for (int a = 0; a < actionsIn.length; a++) {
            if (masked[a]) {
                continue;
            }
            if (best < 0 || finalScore[a] > finalScore[best]) {
                best = a;
            }
        }

        lastNanos = System.nanoTime() - t0;

        // 模型与规则分歧过大，且模型没把握 -> 交回规则（保留可解释性）
        int ruleBest = -1;
        for (int a = 0; a < actionsIn.length; a++) {
            if (masked[a]) {
                continue;
            }
            if (ruleBest < 0 || ruleScores[a] > ruleScores[ruleBest]) {
                ruleBest = a;
            }
        }
        if (best != ruleBest && alpha * Math.abs(residual[best] - residualMean) < fallbackThreshold * 0.1) {
            fallbacks++;
            return new Choice(ruleBest, finalScore, false, "残差过小，采纳规则选择");
        }
        return new Choice(best, finalScore, true, "模型+规则融合");
    }

    public String stats() {
        return String.format(Locale.ROOT,
                "calls=%d fallbacks=%d disabled=%s lastUs=%.1f params=%d",
                calls, fallbacks, disabled, lastNanos / 1000.0,
                actions.length * (featureNames.size() + 1));
    }

    public List<String> featureNames() {
        return featureNames;
    }

    /** 融合结果。index<0 表示"别用我，走纯规则"。 */
    public static final class Choice {
        public final int index;
        public final double[] finalScores;
        public final boolean usedModel;
        public final String reason;

        Choice(int index, double[] finalScores, boolean usedModel, String reason) {
            this.index = index;
            this.finalScores = finalScores;
            this.usedModel = usedModel;
            this.reason = reason;
        }
    }

    // ------------------------------------------------------------------
    private static double num(Object o) {
        if (o instanceof Number nn) {
            return nn.doubleValue();
        }
        return Double.parseDouble(String.valueOf(o));
    }

    private static double[] toArray(List<Object> list) {
        double[] out = new double[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = num(list.get(i));
        }
        return out;
    }

    /**
     * 极简 JSON 解析器：只支持 weights.json 用到的子集，避免给单文件构建引入依赖。
     * 不支持注释、不支持尾逗号 —— 解析失败即停用模型，不猜。
     */
    static final class MiniJson {
        private final String s;
        private int i;

        private MiniJson(String s) {
            this.s = s;
        }

        static Object parse(String text) throws IOException {
            MiniJson p = new MiniJson(text);
            p.ws();
            Object v = p.value();
            p.ws();
            if (p.i < p.s.length()) {
                throw new IOException("JSON 尾部有多余内容 @" + p.i);
            }
            return v;
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        private Object value() throws IOException {
            if (i >= s.length()) {
                throw new IOException("JSON 意外结束");
            }
            char c = s.charAt(i);
            switch (c) {
                case '{':
                    return object();
                case '[':
                    return array();
                case '"':
                    return string();
                case 't':
                    expect("true");
                    return Boolean.TRUE;
                case 'f':
                    expect("false");
                    return Boolean.FALSE;
                case 'n':
                    expect("null");
                    return null;
                default:
                    return number();
            }
        }

        private void expect(String lit) throws IOException {
            if (!s.startsWith(lit, i)) {
                throw new IOException("期望 " + lit + " @" + i);
            }
            i += lit.length();
        }

        private Map<String, Object> object() throws IOException {
            Map<String, Object> m = new LinkedHashMap<>();
            i++; // {
            ws();
            if (s.charAt(i) == '}') {
                i++;
                return m;
            }
            while (true) {
                ws();
                String k = string();
                ws();
                if (s.charAt(i) != ':') {
                    throw new IOException("期望 : @" + i);
                }
                i++;
                ws();
                m.put(k, value());
                ws();
                char c = s.charAt(i++);
                if (c == '}') {
                    return m;
                }
                if (c != ',') {
                    throw new IOException("期望 , 或 } @" + i);
                }
            }
        }

        private List<Object> array() throws IOException {
            List<Object> out = new ArrayList<>();
            i++; // [
            ws();
            if (s.charAt(i) == ']') {
                i++;
                return out;
            }
            while (true) {
                ws();
                out.add(value());
                ws();
                char c = s.charAt(i++);
                if (c == ']') {
                    return out;
                }
                if (c != ',') {
                    throw new IOException("期望 , 或 ] @" + i);
                }
            }
        }

        private String string() throws IOException {
            if (s.charAt(i) != '"') {
                throw new IOException("期望字符串 @" + i);
            }
            i++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> throw new IOException("非法转义 \\" + e);
                    }
                } else {
                    sb.append(c);
                }
            }
        }

        private Double number() throws IOException {
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
                i++;
            }
            if (start == i) {
                throw new IOException("非法字符 " + s.charAt(i) + " @" + i);
            }
            return Double.parseDouble(s.substring(start, i));
        }
    }
}
