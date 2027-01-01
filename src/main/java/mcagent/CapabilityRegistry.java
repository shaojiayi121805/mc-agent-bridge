/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 类型化能力注册表：把“模型拼 URL”收敛成“名字 + 参数表 + 校验”。
 * 底层仍然复用 AgentApi.dispatch，保证和 HTTP 口是同一套实现。
 */

package mcagent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class CapabilityRegistry {

    static final CapabilityRegistry INSTANCE = new CapabilityRegistry();

    static final class Cap {
        final String name;
        final String description;
        final String schema;
        final String permission;
        final String route;
        final Set<String> required;
        final Set<String> allowed;

        Cap(String name, String description, String schema, String permission, String route,
            Set<String> required, Set<String> allowed) {
            this.name = name;
            this.description = description;
            this.schema = schema;
            this.permission = permission;
            this.route = route;
            this.required = required;
            this.allowed = allowed;
        }
    }

    private final Map<String, Cap> caps = new LinkedHashMap<>();

    private CapabilityRegistry() {
        add("status", "模组/服务器/模型状态", "{}", "read", "/status", Set.of(), Set.of());
        add("players", "在线玩家与假人", "{}", "read", "/players", Set.of(), Set.of());
        add("spawn", "生成假人", "{\"name\":\"string\",\"x\":\"number?\",\"y\":\"number?\",\"z\":\"number?\"}",
                "control", "/spawn", Set.of("name"), Set.of("name", "x", "y", "z", "yaw", "pitch", "near"));
        add("remove", "移除假人", "{\"name\":\"string\"}", "control", "/remove",
                Set.of("name"), Set.of("name"));
        add("walk", "让假人走到坐标", "{\"name\":\"string\",\"x\":\"number\",\"y\":\"number\",\"z\":\"number\"}",
                "control", "/walk", Set.of("name", "x", "y", "z"), Set.of("name", "x", "y", "z"));
        add("attack", "让假人攻击目标", "{\"name\":\"string\",\"target\":\"string\"}", "control", "/hit",
                Set.of("name", "target"), Set.of("name", "target"));
        add("look", "让假人面向目标", "{\"name\":\"string\",\"target\":\"string\"}", "control", "/face",
                Set.of("name", "target"), Set.of("name", "target"));
        add("place", "在坐标放方块", "{\"name\":\"string\",\"x\":\"number\",\"y\":\"number\",\"z\":\"number\",\"block\":\"string\"}",
                "control", "/place", Set.of("name", "block"), Set.of("name", "x", "y", "z", "block", "near"));
        add("mine", "挖掘指定坐标", "{\"name\":\"string\",\"coords\":\"x,y,z\"}", "control", "/mine",
                Set.of("name", "coords"), Set.of("name", "coords", "collect"));
        add("give", "给假人物品", "{\"name\":\"string\",\"item\":\"string\",\"count\":\"number?\"}", "control", "/give",
                Set.of("name", "item"), Set.of("name", "item", "count"));
        add("equip", "装备/切换手持", "{\"name\":\"string\",\"item\":\"string\",\"target\":\"slot?\"}", "control", "/equip",
                Set.of("name", "item"), Set.of("name", "item", "target"));
        add("scan", "方块扫描", "{\"x\":\"number?\",\"y\":\"number?\",\"z\":\"number?\",\"radius\":\"number?\",\"max\":\"number?\"}",
                "read", "/scan", Set.of(), Set.of("x", "y", "z", "radius", "max", "only", "dim"));
        add("near", "附近实体", "{\"name\":\"string\",\"r\":\"number?\",\"kind\":\"string?\"}", "read", "/near",
                Set.of("name"), Set.of("name", "r", "kind"));
        add("chat", "以玩家/假人身份发聊天", "{\"text\":\"string\",\"as\":\"string?\"}", "control", "/chat/send",
                Set.of("text"), Set.of("text", "as"));
        add("command", "以服务端权限执行命令", "{\"c\":\"string\"}", "dangerous", "/cmd",
                Set.of("c"), Set.of("c"));
        add("module_list", "列出 Agent 模块", "{}", "module", "module:list", Set.of(), Set.of());
        add("module_get", "查看单个模块", "{\"id\":\"string\"}", "module", "module:get",
                Set.of("id"), Set.of("id"));
        add("module_save", "保存/覆盖 Lua 模块", "{\"id\":\"string\",\"name\":\"string?\",\"version\":\"string?\",\"kind\":\"combat|tool|observer?\",\"source\":\"string\"}",
                "module", "module:save", Set.of("id", "source"),
                Set.of("id", "name", "version", "kind", "source", "description"));
        add("module_enable", "启用/停用模块", "{\"id\":\"string\",\"enabled\":\"true|false\"}", "module", "module:enable",
                Set.of("id", "enabled"), Set.of("id", "enabled"));
        add("module_select", "选择战斗模块", "{\"id\":\"string\"}", "module", "module:select",
                Set.of("id"), Set.of("id"));
        add("module_test", "用固定 fixture 自测模块", "{\"id\":\"string\"}", "module", "module:test",
                Set.of("id"), Set.of("id"));
        add("module_selftest", "模块运行时自检", "{}", "module", "module:selftest", Set.of(), Set.of());

        /* 模型工作台：现场写 Lua -> 运行 -> 读日志；优先于旧的硬编码战斗模块 */
        add("workbench_status", "工作台状态（目录/脚本数/运行中任务）", "{}", "read", "/workbench/status",
                Set.of(), Set.of());
        add("workbench_guide", "模型工作台使用说明（写代码前先读）", "{}", "read", "/workbench/guide",
                Set.of(), Set.of());
        add("workbench_files", "列出工作台脚本", "{}", "read", "/workbench/files",
                Set.of(), Set.of());
        add("workbench_read", "读取工作台脚本", "{\"path\":\"string\"}", "read", "/workbench/file",
                Set.of("path"), Set.of("path"));
        add("workbench_write", "保存/覆盖工作台脚本（自动备份旧版本）",
                "{\"path\":\"string\",\"content\":\"string\",\"append\":\"bool?\"}", "control", "/workbench/save",
                Set.of("path", "content"), Set.of("path", "content", "append"));
        add("workbench_run", "运行工作台 Lua（现场写代码适配；默认附带 reward 计分）",
                "{\"path\":\"string?\",\"source\":\"string?\",\"name\":\"string?\",\"args\":\"json?\",\"ms\":\"number?\",\"async\":\"bool?\",\"reward\":\"bool?\"}",
                "control", "/workbench/run", Set.of(),
                Set.of("path", "source", "name", "fake", "args", "ms", "async", "reward"));
        add("workbench_jobs", "查看最近工作台运行记录", "{\"limit\":\"number?\"}", "read", "/workbench/jobs",
                Set.of(), Set.of("limit"));
        add("workbench_job", "查看某次工作台运行结果与日志", "{\"id\":\"string\"}", "read", "/workbench/job",
                Set.of("id"), Set.of("id"));

        /* 奖励/惩罚：每轮任务输出 score / sign / components，正负收益一目了然 */
        add("reward_guide", "奖励/惩罚机制说明（权重、接口、脚本函数）", "{}", "read", "/reward/guide",
                Set.of(), Set.of());
        add("reward_start", "开始一个奖励回合（绑定假人；同假人旧回合自动结束）",
                "{\"name\":\"string?\",\"goal\":\"string?\",\"x\":\"number?\",\"y\":\"number?\",\"z\":\"number?\"}",
                "control", "/reward/start", Set.of(),
                Set.of("name", "fake", "goal", "x", "y", "z", "goalX", "goalY", "goalZ"));
        add("reward_finish", "结束奖励回合并返回 reward 对象（score/sign/components）",
                "{\"id\":\"string\",\"success\":\"bool?\",\"reason\":\"string?\"}",
                "control", "/reward/finish", Set.of("id"), Set.of("id", "success", "reason", "note"));
        add("reward_status", "查看某回合当前/已保存的 reward", "{\"id\":\"string\"}", "read", "/reward/status",
                Set.of("id"), Set.of("id"));
        add("reward_active", "列出进行中的奖励回合", "{}", "read", "/reward/active",
                Set.of(), Set.of());
        add("reward_rounds", "查看最近历史奖励回合摘要", "{\"limit\":\"number?\"}", "read", "/reward/rounds",
                Set.of(), Set.of("limit"));

        add("effect", "读/给/清药水效果", "{\"name\":\"string\",\"action\":\"list|give|remove|clear?\",\"effect\":\"string?\",\"seconds\":\"number?\",\"amplifier\":\"number?\"}",
                "control", "/effect", Set.of("name"), Set.of("name", "action", "effect", "seconds", "amplifier", "hideParticles"));
        add("item_edit", "改主手物品名称/描述", "{\"name\":\"string\",\"action\":\"name|lore|clear\",\"text\":\"string?\"}",
                "control", "/item", Set.of("name", "action"), Set.of("name", "action", "text"));
        add("enchant", "给主手物品附魔", "{\"name\":\"string\",\"enchantment\":\"string\",\"level\":\"number?\"}",
                "control", "/enchant", Set.of("name", "enchantment"), Set.of("name", "enchantment", "level"));
        add("summon", "原生生成实体（含 NBT）", "{\"entity\":\"string\",\"x\":\"number?\",\"y\":\"number?\",\"z\":\"number?\",\"nbt\":\"string?\",\"at\":\"string?\"}",
                "control", "/summon", Set.of("entity"), Set.of("entity", "x", "y", "z", "nbt", "at"));
        add("cmd_page", "完整命令输出分页", "{\"c\":\"string\",\"page\":\"number?\",\"size\":\"number?\"}",
                "dangerous", "/cmd/page", Set.of("c"), Set.of("c", "page", "size"));
        add("scan_volume", "大范围游标分页扫描", "{\"from\":\"x,y,z\",\"to\":\"x,y,z\",\"cursor\":\"number?\",\"max\":\"number?\",\"only\":\"string?\",\"dim\":\"string?\"}",
                "read", "/scanvolume", Set.of("from", "to"), Set.of("from", "to", "cursor", "max", "only", "dim"));
        add("geometry", "几何建造", "{\"shape\":\"string\",\"from\":\"x,y,z\",\"to\":\"x,y,z\",\"block\":\"string?\",\"hollow\":\"bool?\",\"radius\":\"number?\",\"segments\":\"number?\",\"control\":\"x,y,z?\"}",
                "control", "/geom", Set.of("from", "to"),
                Set.of("shape", "from", "to", "block", "hollow", "radius", "segments", "control", "dim"));
        add("geometry_undo", "撤销几何建造", "{\"steps\":\"number?\"}", "control", "/geom/undo",
                Set.of(), Set.of("steps"));
        add("schem_import", "导入 Sponge .schem 并放置", "{\"name\":\"string\",\"x\":\"number?\",\"y\":\"number?\",\"z\":\"number?\",\"max\":\"number?\",\"replace\":\"bool?\"}",
                "control", "/schemimport", Set.of("name"), Set.of("name", "x", "y", "z", "max", "replace", "dim"));
        add("file_list", "列安全文件区", "{\"path\":\"string?\",\"max\":\"number?\"}", "read", "/file/list",
                Set.of(), Set.of("path", "max"));
        add("file_read", "读安全文件区", "{\"path\":\"string\",\"max\":\"number?\"}", "read", "/file/read",
                Set.of("path"), Set.of("path", "max"));
        add("file_write", "写安全文件区", "{\"path\":\"string\",\"text\":\"string\",\"append\":\"bool?\"}", "control", "/file/write",
                Set.of("path", "text"), Set.of("path", "text", "append"));
        add("file_zip", "打包安全文件区", "{\"path\":\"string?\",\"out\":\"string?\"}", "control", "/file/zip",
                Set.of(), Set.of("path", "out"));
        add("web_search", "公网搜索", "{\"q\":\"string\",\"max\":\"number?\"}", "read", "/web",
                Set.of("q"), Set.of("q", "max"));
        add("web_fetch", "抓取公网网页正文", "{\"url\":\"string\",\"max\":\"number?\"}", "read", "/web/fetch",
                Set.of("url"), Set.of("url", "max"));
    }

    private void add(String name, String desc, String schema, String permission, String route,
                     Set<String> required, Set<String> allowed) {
        caps.put(name, new Cap(name, desc, schema, permission, route, required, allowed));
    }

    String listJson() {
        StringBuilder arr = new StringBuilder("[");
        boolean first = true;
        for (Cap c : caps.values()) {
            if (!first) arr.append(',');
            first = false;
            arr.append(capJson(c));
        }
        arr.append(']');
        return "{\"ok\":\"true\",\"count\":" + caps.size() + ",\"capabilities\":" + arr + "}";
    }

    String getJson(String name) {
        Cap c = caps.get(name);
        return c == null ? err("未知能力: " + name) : "{\"ok\":\"true\",\"capability\":" + capJson(c) + "}";
    }

    String call(String name, Map<String, String> args) {
        Cap c = caps.get(name);
        if (c == null) return err("未知能力: " + name + "（先用 /capabilities 看清单）");
        Map<String, String> a = args == null ? Map.of() : args;
        for (String r : c.required) {
            if (!a.containsKey(r) || a.get(r) == null || a.get(r).isBlank()) {
                return err("能力 " + name + " 缺少参数: " + r);
            }
        }
        for (String k : a.keySet()) {
            if (!c.allowed.contains(k)) {
                return err("能力 " + name + " 不接受参数: " + k);
            }
        }
        if (c.route.startsWith("module:")) {
            String op = c.route.substring("module:".length());
            return switch (op) {
                case "list" -> ModuleRegistry.INSTANCE.listJson();
                case "get" -> ModuleRegistry.INSTANCE.getJson(a.get("id"));
                case "save" -> ModuleRegistry.INSTANCE.save(a.get("id"), a.get("name"), a.get("version"),
                        a.get("kind"), a.get("source"), a.get("description"));
                case "enable" -> ModuleRegistry.INSTANCE.enable(a.get("id"),
                        "true".equalsIgnoreCase(a.get("enabled")) || "1".equals(a.get("enabled")));
                case "select" -> ModuleRegistry.INSTANCE.selectCombat(a.get("id"));
                case "test" -> ModuleRegistry.INSTANCE.test(a.get("id"));
                case "selftest" -> ModuleRegistry.INSTANCE.selftest();
                default -> err("未实现的模块能力: " + op);
            };
        }
        Map<String, String> q = new LinkedHashMap<>(a);
        return AgentApi.dispatch("GET", c.route, q, "");
    }

    private static String capJson(Cap c) {
        return "{"
                + "\"name\":" + Json.q(c.name)
                + ",\"description\":" + Json.q(c.description)
                + ",\"schema\":" + Json.q(c.schema)
                + ",\"permission\":" + Json.q(c.permission)
                + ",\"route\":" + Json.q(c.route)
                + ",\"required\":" + arr(c.required)
                + ",\"allowed\":" + arr(c.allowed)
                + "}";
    }

    private static String arr(Set<String> set) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String s : set) {
            if (!first) sb.append(',');
            first = false;
            sb.append(Json.q(s));
        }
        return sb.append(']').toString();
    }

    private static String err(String msg) {
        return "{\"ok\":\"false\",\"error\":" + Json.q(msg) + "}";
    }
}
