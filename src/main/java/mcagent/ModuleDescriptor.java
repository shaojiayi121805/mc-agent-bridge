/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 模块清单：module.properties。故意不用 JSON，避免给极简 Json 类再加一层嵌套解析。
 */

package mcagent;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;

/** 一个磁盘模块的描述与静态校验。 */
final class ModuleDescriptor {

    static final int API_VERSION = 1;

    final Path dir;
    final String id;
    final String name;
    final String version;
    final int api;
    final String kind;
    final String entry;
    final String description;
    final Set<String> permissions;

    private ModuleDescriptor(Path dir, String id, String name, String version, int api,
                             String kind, String entry, String description, Set<String> permissions) {
        this.dir = dir;
        this.id = id;
        this.name = name;
        this.version = version;
        this.api = api;
        this.kind = kind;
        this.entry = entry;
        this.description = description;
        this.permissions = permissions;
    }

    static ModuleDescriptor builtin(String id, String name, String kind) {
        return new ModuleDescriptor(null, id, name, "1.0.0", API_VERSION, kind, "",
                "builtin", new LinkedHashSet<>());
    }

    static ModuleDescriptor load(Path dir) throws Exception {
        Path f = dir.resolve("module.properties");
        if (!Files.isRegularFile(f)) throw new IllegalArgumentException("缺少 module.properties");
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f);
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            p.load(reader);
        }
        String id = clean(p.getProperty("id"));
        String name = clean(p.getProperty("name", id));
        String version = clean(p.getProperty("version", "0.0.0"));
        String kind = clean(p.getProperty("kind", "combat")).toLowerCase(java.util.Locale.ROOT);
        String entry = clean(p.getProperty("entry", "main.lua"));
        String desc = clean(p.getProperty("description", ""));
        int api = parseInt(p.getProperty("api", "1"), 1);
        Set<String> perms = new LinkedHashSet<>();
        for (String s : clean(p.getProperty("permissions", "")).split(",")) {
            if (!s.isBlank()) perms.add(s.trim());
        }
        ModuleDescriptor d = new ModuleDescriptor(dir, id, name, version, api, kind, entry, desc, perms);
        d.validate();
        return d;
    }

    private void validate() {
        if (id == null || !id.matches("[a-z0-9][a-z0-9_.-]{2,63}")) {
            throw new IllegalArgumentException("id 必须是 3-64 位小写字母/数字/._-，且以字母数字开头");
        }
        if (api != API_VERSION) {
            throw new IllegalArgumentException("不支持的 api=" + api + "，当前只支持 " + API_VERSION);
        }
        if (!"combat".equals(kind) && !"tool".equals(kind) && !"observer".equals(kind)) {
            throw new IllegalArgumentException("kind 必须是 combat / tool / observer");
        }
        if (entry == null || entry.isBlank() || entry.contains("..")
                || entry.contains("/") || entry.contains("\\")) {
            throw new IllegalArgumentException("entry 只能是模块目录内的文件名");
        }
        Path src = dir.resolve(entry).normalize();
        if (!src.startsWith(dir.normalize())) {
            throw new IllegalArgumentException("entry 越界");
        }
        if (!Files.isRegularFile(src)) {
            throw new IllegalArgumentException("入口文件不存在: " + entry);
        }
        try {
            long size = Files.size(src);
            if (size > 256 * 1024L) {
                throw new IllegalArgumentException("入口文件超过 256 KiB");
            }
        } catch (Exception e) {
            if (e instanceof IllegalArgumentException) throw (IllegalArgumentException) e;
            throw new IllegalArgumentException("读不到入口文件: " + e.getMessage());
        }
    }

    String source() throws Exception {
        return Files.readString(dir.resolve(entry), StandardCharsets.UTF_8);
    }

    String toJson() {
        StringBuilder perms = new StringBuilder("[");
        boolean first = true;
        for (String s : permissions) {
            if (!first) perms.append(',');
            first = false;
            perms.append(Json.q(s));
        }
        perms.append(']');
        return Json.obj(
                "id", Json.q(id),
                "name", Json.q(name),
                "version", Json.q(version),
                "api", Integer.toString(api),
                "kind", Json.q(kind),
                "entry", Json.q(entry),
                "description", Json.q(description),
                "permissions", perms.toString(),
                "dir", Json.q(dir == null ? "" : dir.toAbsolutePath().toString()));
    }

    private static String clean(String s) {
        return s == null ? "" : s.trim();
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s == null ? "" : s.trim());
        } catch (Exception e) {
            return def;
        }
    }
}
