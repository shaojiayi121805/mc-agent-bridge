-- 核心 API 验收：查询 / 放置 / 破坏 / 交互 / 装备 / 寻路 / 等待 / 命令
-- 前置：假人 S1 站在 1010.5,151,1024.5；竞技场地板 y=150，上方为空气
local out = {}

out[#out+1] = "name=" .. mc.name()
local p = mc.pos()
out[#out+1] = string.format("pos=%.2f,%.2f,%.2f", p.x, p.y, p.z)
out[#out+1] = "hp=" .. mc.hp()

mc.give("cobblestone", 8)
out[#out+1] = "give/count=" .. mc.count("cobblestone")
out[#out+1] = "near=" .. #mc.near(16)
out[#out+1] = "findSelf=" .. tostring(mc.find("S1"))

-- 清场并回到固定站位
mc.cmd("setblock 1011 151 1024 minecraft:air")
mc.cmd("setblock 1012 151 1024 minecraft:air")
mc.cmd("setblock 1012 152 1024 minecraft:air")
mc.cmd("tp S1 1010.5 151 1024.5")

local okPlace = mc.place("cobblestone", 1011, 151, 1024)
out[#out+1] = "place=" .. tostring(okPlace) .. "|" ..
    mc.cmd("execute if block 1011 151 1024 minecraft:cobblestone")

local okMine = mc.mine(1011, 151, 1024)
out[#out+1] = "mine=" .. tostring(okMine) .. "|" ..
    mc.cmd("execute if block 1011 151 1024 minecraft:air")

-- 门必须放上下两半，否则 useItemOn 打不到门的碰撞箱
mc.cmd("setblock 1012 151 1024 minecraft:oak_door[half=lower,facing=north,hinge=left]")
mc.cmd("setblock 1012 152 1024 minecraft:oak_door[half=upper,facing=north,hinge=left]")
mc.cmd("tp S1 1010.5 151 1024.5")
local okUse = mc.use(1012, 151, 1024)
out[#out+1] = "use=" .. tostring(okUse) .. "|" ..
    mc.cmd("execute if block 1012 151 1024 minecraft:oak_door[open=true]")
mc.cmd("setblock 1012 151 1024 minecraft:air")
mc.cmd("setblock 1012 152 1024 minecraft:air")

mc.give("diamond_pickaxe", 1)
out[#out+1] = "equip=" .. tostring(mc.equip("diamond_pickaxe"))

local okWalk = mc.walk(1013, 151, 1024)
local p2 = mc.pos()
out[#out+1] = string.format("walk=%s|pos=%.2f,%.2f,%.2f", tostring(okWalk), p2.x, p2.y, p2.z)

mc.sleep(0.3)
out[#out+1] = "wait=" .. tostring(mc.wait(1))
out[#out+1] = "cmd=" .. mc.cmd("execute if entity @e[type=minecraft:player,name=\"S1\"]")

return table.concat(out, "\n")
