-- 示例：一个能实际打完一场的决斗模块。
-- 目标不是“最强”，而是展示 Agent 如何读 obs、返回动作计划、把兜底交给通用模板。

function decide(obs)
  local me = obs.me
  local c = obs.ctx
  local e = obs.enemies and obs.enemies[1] or nil

  if me.hp <= 6 and c.notch > 0 then
    return { action = "EAT_NOTCH", reason = "critical hp, notch" }
  end
  if me.hp <= 10 and c.apple > 0 then
    return { action = "EAT", reason = "low hp, apple" }
  end
  if me.hp / me.max_hp < 0.35 then
    return { action = "RETREAT", reason = "low hp" }
  end

  if e == nil then
    return { action = "TEMPLATE", reason = "no enemy" }
  end

  if c.target_shield and c.has_axe then
    return { action = "SWAP", reason = "axe for shield" }
  end
  if c.has_shield and not me.shielding and c.distance < 4.0 then
    return { action = "SHIELD", reason = "close, raise shield" }
  end
  if c.distance > 12 and c.has_bow and c.arrow > 0 then
    return { action = "BOW", target = e.id, reason = "far, bow" }
  end
  if c.distance > 4.0 then
    return { action = "APPROACH", target = e.id, speed = 0.32, reason = "close distance" }
  end
  if c.los then
    return { action = "ATTACK", target = e.id, reason = "in melee range" }
  end
  return { action = "STRAFE_LEFT", target = e.id, reason = "no line of sight" }
end
