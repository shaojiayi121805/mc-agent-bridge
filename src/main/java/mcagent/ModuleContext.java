/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 */

package mcagent;

import java.nio.file.Path;

/** 模块能看到的宿主上下文。刻意只暴露必要引用，不把 AgentControl 的所有能力直接塞给脚本。 */
final class ModuleContext {

    final AgentControl control;
    final net.minecraft.server.MinecraftServer server;
    final Path moduleDir;
    final ModuleDescriptor descriptor;
    final Path auditRoot;
    long tick;

    ModuleContext(AgentControl control, net.minecraft.server.MinecraftServer server,
                  Path moduleDir, ModuleDescriptor descriptor, Path auditRoot) {
        this.control = control;
        this.server = server;
        this.moduleDir = moduleDir;
        this.descriptor = descriptor;
        this.auditRoot = auditRoot;
    }

    boolean can(String permission) {
        return permission == null || permission.isBlank() || descriptor.permissions.contains(permission);
    }

    void audit(String event, String detail) {
        ModuleAudit.log(auditRoot, event, descriptor.id, detail);
    }
}
