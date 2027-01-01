-- 沙箱逃逸验收：这些名字必须全是 nil
local names = { "os", "io", "package", "luajava", "require", "dofile", "loadfile", "load", "collectgarbage", "debug" }
local out = {}
for _, n in ipairs(names) do
    out[#out+1] = n .. "=" .. tostring(_G[n])
end
out[#out+1] = "mc=" .. type(mc)
return table.concat(out, "\n")
