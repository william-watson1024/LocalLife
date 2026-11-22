-- 只在没有在途预扣，且库存版本仍和读取 DB 前一致时写入库存。
-- KEYS[1] = seckill:coupon:{templateId}
-- KEYS[2] = seckill:coupon:{templateId}:pending
-- ARGV[1] expectedStock（DB total - issued）
-- ARGV[2] DB 查询前读取的库存版本（历史活动可能未设置）
-- ARGV[3] 修正后的库存版本
-- 返回 1 修正，0 快照不可用、已一致或有在途
if redis.call('ZCARD', KEYS[2]) > 0 then
  return 0
end
local current = redis.call('HGET', KEYS[1], 'stock')
local revision = redis.call('HGET', KEYS[1], 'stockRevision') or ''
if not current or revision ~= ARGV[2] or tonumber(current) == tonumber(ARGV[1]) then
  return 0
end
redis.call('HSET', KEYS[1], 'stock', ARGV[1], 'stockRevision', ARGV[3])
return 1
