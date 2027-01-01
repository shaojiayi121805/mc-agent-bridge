-- 钓鱼 API 验收：需要水池（本世界在 1024,151,1024 一带）与鱼竿
local out = {}

mc.cmd("tp S1 1022.5 151 1024.5")
mc.give("fishing_rod", 1)
out[#out+1] = "equip=" .. tostring(mc.equip("fishing_rod", "hotbar1"))
out[#out+1] = "fish=" .. tostring(mc.fish(60))
out[#out+1] = "cod=" .. mc.count("cod") .. " salmon=" .. mc.count("salmon")

return table.concat(out, "\n")
