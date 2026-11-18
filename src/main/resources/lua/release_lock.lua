-- 只删自己持有的锁：锁过期后被别人拿到时，旧持有者不能再把新持有者的锁删掉
local v = redis.call('GET', KEYS[1])
if v == ARGV[1] then
  redis.call('DEL', KEYS[1])
  return 1
end
return 0
