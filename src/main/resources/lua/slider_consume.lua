-- 通行证原子消费
-- KEYS[1] = slider:pass:{token}
-- ARGV[1] = 当前请求 IP
-- 返回：1 通过并消费 / 0 IP 不匹配（不删）/ -1 不存在
local v = redis.call('GET', KEYS[1])
if not v then
  return -1
end
if v ~= ARGV[1] then
  return 0
end
redis.call('DEL', KEYS[1])
return 1