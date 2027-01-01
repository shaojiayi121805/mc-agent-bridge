/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 */

package mcagent;

/** 通用模板模块：不替代现有 CombatCore/CombatBrain，只声明“这条线永远可用”。 */
final class TemplateCombatModule implements AgentModule {

    private ModuleContext ctx;

    @Override
    public void load(ModuleContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public CombatCore.Action decideCombat(CombatCore.Ctx c, CombatBrain.PlayerState me,
                                          java.util.List<CombatBrain.EnemyState> enemies) {
        return null; /* null = 使用现有模板 */
    }

    @Override
    public String statusJson() {
        return Json.obj(
                "id", Json.q("template.combat"),
                "kind", Json.q("combat"),
                "mode", Json.q("template"),
                "loaded", "true",
                "note", Json.q("现有 CombatCore/CombatBrain 通用模板；脚本模块失败时回退到这里"));
    }
}
