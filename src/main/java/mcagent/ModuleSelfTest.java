/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 */

package mcagent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** 模块运行时的离线自检；不依赖游戏世界，不写正式模块目录。 */
final class ModuleSelfTest {

    private ModuleSelfTest() {}

    static String run(ModuleRegistry registry) {
        List<String> results = new ArrayList<>();
        boolean all = true;
        Path tmp = null;
        try {
            tmp = Files.createTempDirectory("mcagent-module-selftest-");
            String manifest = "id=selftest.combat\n"
                    + "name=Selftest Combat\n"
                    + "version=0.1.0\n"
                    + "api=1\n"
                    + "kind=combat\n"
                    + "entry=main.lua\n"
                    + "permissions=combat.observe,combat.act\n";
            String script = """
                    function decide(obs)
                      local hp = obs.me.hp / obs.me.max_hp
                      if hp < 0.5 then
                        return { action = "RETREAT", reason = "low hp" }
                      end
                      return { action = "ATTACK", target = obs.enemies[1].id, reason = "in range" }
                    end
                    """;
            Files.writeString(tmp.resolve("module.properties"), manifest, StandardCharsets.UTF_8);
            Files.writeString(tmp.resolve("main.lua"), script, StandardCharsets.UTF_8);

            ModuleDescriptor d = ModuleDescriptor.load(tmp);
            ScriptedCombatModule m = new ScriptedCombatModule(d);
            m.load(new ModuleContext(null, null, tmp, d, tmp));

            CombatCore.Ctx low = baseCtx();
            low.selfHp = 4;
            CombatBrain.PlayerState lowMe = new CombatBrain.PlayerState(0, 64, 0, 4, 20);
            CombatCore.Action a1 = m.decideCombat(low, lowMe, oneEnemy());
            boolean retreat = a1 != null && a1.mx < 0;
            all &= retreat;
            results.add(test("low_hp_retreat", retreat, a1 == null ? "null" : a1.name + " mx=" + a1.mx));

            CombatCore.Ctx full = baseCtx();
            CombatBrain.PlayerState fullMe = new CombatBrain.PlayerState(0, 64, 0, 20, 20);
            CombatCore.Action a2 = m.decideCombat(full, fullMe, oneEnemy());
            boolean attack = a2 != null && a2.strike;
            all &= attack;
            results.add(test("full_hp_attack", attack, a2 == null ? "null" : a2.name + " strike=" + a2.strike));

            /* 坏脚本必须被拒绝，不能“加载成功但每 tick 空转” */
            Files.writeString(tmp.resolve("main.lua"), "function decide(obs) this is not lua end",
                    StandardCharsets.UTF_8);
            boolean rejected;
            String badDetail;
            try {
                ModuleDescriptor badD = ModuleDescriptor.load(tmp);
                ScriptedCombatModule bad = new ScriptedCombatModule(badD);
                bad.load(new ModuleContext(null, null, tmp, badD, tmp));
                rejected = false;
                badDetail = "坏脚本被接受了";
            } catch (Throwable e) {
                rejected = true;
                badDetail = e.getClass().getSimpleName();
            }
            all &= rejected;
            results.add(test("bad_script_rejected", rejected, badDetail));
        } catch (Throwable e) {
            all = false;
            results.add(test("harness", false, e.getClass().getSimpleName() + ": " + e.getMessage()));
        } finally {
            if (tmp != null) {
                try (var s = Files.walk(tmp)) {
                    s.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                        }
                    });
                } catch (Exception ignored) {
                }
            }
        }

        boolean capRejected = CapabilityRegistry.INSTANCE.call("walk", Map.of()).contains("\"ok\":\"false\"");
        all &= capRejected;
        results.add(test("capability_required_param", capRejected, capRejected ? "walk 缺参被拒绝" : "缺参未拒绝"));

        boolean template = registry.getJson("template.combat").contains("template.combat");
        all &= template;
        results.add(test("template_registered", template, template ? "template.combat 存在" : "模板缺失"));

        return "{\"ok\":\"" + all + "\",\"tests\":[" + String.join(",", results) + "]}";
    }

    private static CombatCore.Ctx baseCtx() {
        CombatCore.Ctx c = new CombatCore.Ctx();
        c.distance = 3;
        c.selfHp = 20;
        c.selfMaxHp = 20;
        c.targetHp = 20;
        c.targetMaxHp = 20;
        c.los = true;
        c.hasShield = true;
        c.hasBow = true;
        c.arrow = 16;
        c.block = 16;
        c.tps = 20;
        c.tick = 1;
        return c;
    }

    private static List<CombatBrain.EnemyState> oneEnemy() {
        List<CombatBrain.EnemyState> l = new ArrayList<>();
        l.add(new CombatBrain.EnemyState("fixture", "player", 3, 64, 0, 20, 20,
                false, false, false));
        return l;
    }

    private static String test(String name, boolean pass, String detail) {
        return "{\"name\":" + Json.q(name) + ",\"pass\":\"" + pass + "\",\"detail\":" + Json.q(detail) + "}";
    }
}
