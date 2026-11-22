-- 秒杀库存对账：pending 检查 + stock 写入必须在同一个 Lua 里完成。
-- 分开写会出现：Java 看到 pending=0，随后新的预扣扣了 stock，Java 又把 stock 覆盖回 total-issued。
-- KEYS[1] = seckill:coupon:{templateId}
-- KEYS[2] = seckill:coupon:{templateId}:pending
-- ARGV[1] expectedStock（DB total - issued）
-- 返回 1 修正，0 无需修改/有在途，-1 活动 key 不存在
if redis.call('ZCARD', KEYS[2]) > 0 then
  return 0
end
local current = redis.call('HGET', KEYS[1], 'stock')
if not current then
  return -1
end
if tonumber(current) == tonumber(ARGV[1]) then
  return 0
end
redis.call('HSET', KEYS[1], 'stock', ARGV[1])
return 1
