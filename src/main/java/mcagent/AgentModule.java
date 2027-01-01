/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 */

package mcagent;

import java.util.List;

/**
 * Agent 模块的统一生命周期。
 *
 * 目前只有 combat 会被主循环调用；tool / observer 先允许加载和做静态自测，
 * 后续接入能力注册表与事件总线时不需要再改模块协议。
 */
interface AgentModule {

    void load(ModuleContext ctx) throws Exception;

    /**
     * 战斗模块每 tick 返回一个动作计划。
     * 返回 null 表示“交回通用模板”，这是模板模块和脚本模块共用的回退语义。
     */
    default CombatCore.Action decideCombat(CombatCore.Ctx ctx,
                                           CombatBrain.PlayerState me,
                                           List<CombatBrain.EnemyState> enemies) throws Exception {
        return null;
    }

    default void tick(ModuleContext ctx) throws Exception {
    }

    default void unload() {
    }

    String statusJson();
}
