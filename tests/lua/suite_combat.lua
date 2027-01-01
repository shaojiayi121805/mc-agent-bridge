-- 战斗 API 验收：跟随 + 攻击（需要另一个假人 S2 存活）
-- 前置：S1 在 1011,151,1024.5；S2 在 1016,151,1024.5；中间无遮挡
local out = {}

mc.cmd("tp S1 1011 151 1024.5")
mc.cmd("tp S2 1016 151 1024.5")

mc.give("diamond_sword", 1)
out[#out+1] = "equip=" .. tostring(mc.equip("diamond_sword", "hotbar1"))
out[#out+1] = "follow=" .. tostring(mc.follow("S2", 6))
out[#out+1] = "attack=" .. tostring(mc.attack("S2", 6))
out[#out+1] = "s2Alive=" .. mc.cmd("execute if entity @e[type=minecraft:player,name=\"S2\"]")

return table.concat(out, "\n")
