package mcagent;

import java.util.ArrayList;
import java.util.List;

/**
 * Lua 脚本的运行日志：脚本里 mc.log(...) 写进来的行，以及引擎自己记的告警。
 *
 * 只保留最近 {@link #MAX} 行，避免脚本死循环刷 log 把内存吃满；每行截到 500 字符，
 * 因为最终要塞进 HTTP JSON 回包。
 */
final class ScriptLog {

    static final int MAX = 200;
    private static final int MAX_LINE = 500;

    private final List<String> lines = new ArrayList<>();

    void add(String line) {
        if (line == null) return;
        String s = line.length() > MAX_LINE ? line.substring(0, MAX_LINE) + "…" : line;
        synchronized (lines) {
            lines.add(s);
            while (lines.size() > MAX) lines.remove(0);
        }
    }

    List<String> snapshot() {
        synchronized (lines) {
            return new ArrayList<>(lines);
        }
    }

    /** 渲染成 JSON 字符串数组（调用方保证在 JSON 对象里用）。 */
    String toJsonArray() {
        StringBuilder sb = new StringBuilder("[");
        List<String> snap = snapshot();
        for (int i = 0; i < snap.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(Json.q(snap.get(i)));
        }
        return sb.append(']').toString();
    }
}
