-- INCRBY + PEXPIRE：仅在首次自增时设置过期
-- KEYS[1] = 计数键
-- ARGV[1] = 增量  ARGV[2] = TTL 毫秒（<=0 表示不设过期）
local v = redis.call('INCRBY', KEYS[1], ARGV[1])
local ttl = tonumber(ARGV[2])
if ttl ~= nil and ttl > 0 then
  if tonumber(v) == tonumber(ARGV[1]) then
    redis.call('PEXPIRE', KEYS[1], ARGV[2])
  end
end
return v