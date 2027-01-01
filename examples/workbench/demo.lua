-- 工作台示例脚本：读取参数/假人状态/附近实体，不做破坏性操作
-- 保存到 <存档>/mc-agent/workbench/scripts/demo.lua，然后：
-- POST /workbench/run  {"path":"demo.lua","name":"Bot1","args":{"note":"test"}}

local name = mc.arg("name") or mc.fake
mc.log("demo start, fake=", tostring(name), " note=", tostring(mc.arg("note")))

local players = mc.call("players", {})
mc.log("players ok=", tostring(players.ok))

if name then
  local near = mc.get("/near", {name = name, r = 8})
  mc.log("near ok=", tostring(near.ok))
  local pos = mc.pos()
  mc.log("pos=", pos.x, pos.y, pos.z)
end

return "demo done"
