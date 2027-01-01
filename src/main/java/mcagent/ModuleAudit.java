/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * Agent 模块审计：只追加、不改写；不记录密钥、不记录完整聊天正文。
 */

package mcagent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/** 模块生命周期的追加式审计日志。写失败不影响主流程。 */
final class ModuleAudit {

    private ModuleAudit() {}

    static void log(Path root, String event, String id, String detail) {
        if (root == null) return;
        try {
            Files.createDirectories(root);
            String safeDetail = detail == null ? "" : detail;
            if (safeDetail.length() > 1000) safeDetail = safeDetail.substring(0, 1000) + "...";
            String line = "{\"ts\":" + Json.q(Instant.now().toString())
                    + ",\"event\":" + Json.q(event == null ? "" : event)
                    + ",\"id\":" + Json.q(id == null ? "" : id)
                    + ",\"detail\":" + Json.q(safeDetail)
                    + "}\n";
            Files.writeString(root.resolve("audit.jsonl"), line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Throwable ignored) {
            /* 审计失败不能反过来阻断游戏 */
        }
    }
}
