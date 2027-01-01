package mcagent;

/**
 * 技能包：对应 Numen 的 11 个知识包，内容改写成"用本模组现有接口怎么干"。
 * 只读，不碰世界。用 add(...) 逐行拼，避免大段文本块在单文件工程里出语法岔子。
 */
final class SkillBook {

    private SkillBook() {
    }

    private static final java.util.LinkedHashMap<String, String[]> PACKS = new java.util.LinkedHashMap<>();

    private static void add(String name, String title, String... lines) {
        PACKS.put(name, new String[]{title, String.join("\n", lines)});
    }

    static {
        add("blaze_rods", "下界烈焰棒",
                "目标：拿到 12 根以上烈焰棒（酿造台、烈焰粉、末影之眼都要它）。",
                "1) 备 10 块黑曜石：/give?name=..&item=obsidian&count=10，四边围框用 /place。",
                "2) 点火：/cmd?c=setblock <门内坐标> minecraft:fire",
                "3) 进门先定位要塞：/locate?kind=structure&id=fortress",
                "4) 走过去：/walk?name=..&x=&y=&z=（沙箱里 walk:x,y,z 会等到位再继续）",
                "5) 打烈焰人：先 /kit?target=..，再 /fight?name=..&target=blaze&seconds=20；被围交 /survive。",
                "6) 收棒：/near?name=..&radius=8 看掉落，走过去捡或 /cmd 给。",
                "验收：/inv?name=.. 里 minecraft:blaze_rod ≥ 12。");

        add("building_design", "建造与比例",
                "目标：按尺寸搭出对称、可验收的建筑。",
                "1) 选点：/scan?name=..&radius=16 看起伏，避开水面与陡坡。",
                "2) 定基：/place?name=..&x=&y=&z=&block=stone 逐格铺底。",
                "3) 起墙：四边同材质，先定 4 格高，拐角用柱。",
                "4) 开窗：对称留 2×1，窗框比墙深一格。",
                "5) 收顶：楼梯块 + 半砖压边，不要平顶。",
                "6) 验收：/scan 复查轮廓；/place 每格都会写进 sandbox.log。",
                "原则：先定中轴再左右镜像；材质不超过三种；高宽比 1:1.5 最稳。");

        add("combat_basics", "基础战斗",
                "目标：同装备不输，残血能活。",
                "1) 穿甲：/kit?target=..（九件套 + 图腾 + 192 烟花）。",
                "2) 开打前吃苹果：/eat?name=..&item=golden_apple",
                "3) 交火：/fight?name=..&target=..&seconds=N；>6 格会追，>12 格放弃。",
                "4) 残血：hp≤8 且 10 格内有怪，反射自动后撤 60 tick，这时别硬开 /fight。",
                "5) 跌落：/survive?on=1 自带落地水，水桶会回收。",
                "6) 看数：/fight 回 ticks/hits/damage，命中率低于 80% 就是距离或击退没控好。",
                "禁忌：空中开战不划算；岩浆边别后撤。");

        add("containers", "箱子与容器",
                "目标：物资集中管理，不丢东西。",
                "1) 放箱：/place?name=..&x=&y=&z=&block=chest",
                "2) 存入：/chest?name=..&x=&y=&z=&slot=..&from=..",
                "3) 取出：/take?name=..&x=&y=&z=&slot=..",
                "4) 清空：/clearcontainer?name=..&x=&y=&z=",
                "5) 背包对调：/slot?name=..&from=&to=（0..35，纯交换）。",
                "6) 查包：/inv?name=..",
                "原则：先 /inv 再动手；一次只搬一类，避免 slot 漂移。");

        add("dragon_combat", "末影龙",
                "目标：一次进末地打完龙。",
                "准备：钻石甲全套、弓 + 64 箭、水桶、珍珠 16、床 4、方块 128。",
                "1) 先炸水晶：垫柱到水晶高度，靠近打掉；或用床炸。",
                "2) 龙落地集中输出：/fight?name=..&target=ender_dragon&seconds=10，反复。",
                "3) 龙起飞就躲柱后，别站中央。",
                "4) 中龙息立刻 /walk 撤，反射接管跌落。",
                "5) 捡龙蛋与经验，再 /walk 回传送门。",
                "验收：/near?name=..&radius=32 能看到龙蛋。");

        add("end_game_overview", "通关清单",
                "顺序：木 → 石 → 铁 → 钻 → 下界合金 → 烈焰棒 → 珍珠 → 要塞 → 末地 → 龙 → 鞘翅。",
                "阶段验收：铁件看 /inv 有 iron_*；钻石看 diamond_*；合金看 netherite_*（/kit 直接给）。",
                "关键数量：烈焰棒 ≥12、末影之眼 ≥12。",
                "要塞：/locate?kind=structure&id=stronghold",
                "末地：打完龙拿 elytra。",
                "工具：/index 查配方，/craftable 看能否造，/craftauto 自动合成。");

        add("ender_pearls", "末影珍珠",
                "目标：凑 16 颗（眼睛 + 赶路）。",
                "来源一：末影人，夜里平原/沙漠，/fight?name=..&target=enderman&seconds=15。",
                "来源二：下界猪灵交易，穿金甲，/give 金锭后靠近交换。",
                "赶路优先 /walk，比丢珍珠稳；坠落保命用 /survive 的落地水。",
                "注意：珍珠落地 5 点摔伤，残血别丢。");

        add("nether_entry", "进下界",
                "目标：安全建门、进出、认路。",
                "1) 备料：黑曜石 10、打火石 1。",
                "2) 搭框：4×5 空心，四角可省，/place 逐格放。",
                "3) 点火：/cmd?c=setblock <门内坐标> minecraft:fire",
                "4) 进门先记点：/mark?name=nether_portal；主世界坐标 ÷8 才是下界对应点。",
                "5) 穿金甲再靠近猪灵，别打僵尸猪灵。",
                "6) 回程原路走回门，或 /tp 回记录点。",
                "风险：基岩顶、岩浆海；走路用 /walk，不要直线冲。");

        add("stronghold_finding", "找要塞",
                "目标：找到要塞并定位传送门房间。",
                "1) 做眼：/craft?item=ender_eye&count=12。",
                "2) 直接定位：/locate?kind=structure&id=stronghold（返回可走的 x,y,z）。",
                "3) 走过去：/walk?name=..&x=&y=&z=",
                "4) 到附近向下挖：/mine 逐层，别挖穿图书馆。",
                "5) 找框架：/scan?name=..&radius=16 看 end_portal_frame。",
                "6) 插眼：/place?name=..&x=&y=&z=&block=ender_eye，12 格插满。",
                "验收：/near?name=..&radius=8 出现 end_portal。");

        add("tier_progression", "阶段推进",
                "按 T 级推进，每级都有验收点：",
                "T0 木：/give log → /craft planks/stick → 木镐。",
                "T1 石：/mine 石头 20 → stone_*。",
                "T2 铁：/mine iron_ore → /smelt → iron_*。",
                "T3 钻：/mine diamond_ore（Y=-58 附近）→ diamond_*。",
                "T4 合金：/craft netherite_ingot（4 scrap + 4 gold）→ 升级台。",
                "T5 附魔：/craft enchanting_table + /cmd?c=enchant",
                "捷径：测试环境直接 /kit?target=..，一步到 T4 全套；每级先 /inv 验货再进下一级。");

        add("world_atlas", "世界图册",
                "目标：不迷路，能定位任何地形。",
                "群系：/locate?kind=biome&id=plains|desert|ocean|...",
                "结构：/locate?kind=structure&id=village_plains|fortress|stronghold|...",
                "周边：/scan?name=..&radius=16 看方块统计。",
                "记点：/mark?name=home；查点：/memory 或 /find?name=home。",
                "回点：/walk?name=..&x=&y=&z=",
                "原则：到新地形先 /mark；坐标只用整数方块坐标；找不到就报「合理距离内没有」，不要瞎走。");
    }

    static String list() {
        StringBuilder items = new StringBuilder("[");
        boolean firstItem = true;
        for (var e : PACKS.entrySet()) {
            if (!firstItem) items.append(",");
            firstItem = false;
            items.append("{\"name\":").append(Json.q(e.getKey()))
                    .append(",\"title\":").append(Json.q(e.getValue()[0])).append("}");
        }
        items.append("]");
        return "{\"ok\":true,\"count\":" + PACKS.size() + ",\"skills\":" + items + "}";
    }

    static String get(String name) {
        if (name == null) return "{\"ok\":false,\"error\":\"缺少参数 name\"}";
        String[] pack = PACKS.get(name.trim());
        if (pack == null) {
            StringBuilder all = new StringBuilder();
            for (String k : PACKS.keySet()) {
                if (all.length() > 0) all.append(", ");
                all.append(k);
            }
            return "{\"ok\":false,\"error\":" + Json.q("没有技能包 " + name + "，可用：" + all) + "}";
        }
        return "{\"ok\":true,\"name\":" + Json.q(name) + ",\"title\":" + Json.q(pack[0])
                + ",\"body\":" + Json.q(pack[1]) + "}";
    }
}
