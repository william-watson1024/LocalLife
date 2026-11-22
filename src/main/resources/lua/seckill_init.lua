-- 秒杀活动缓存初始化：只有 key 不存在时才写，避免把已经扣过的库存覆盖回去。
-- KEYS[1] = seckill:coupon:{templateId}
-- KEYS[2] = seckill:coupon:{templateId}:users
-- KEYS[3] = seckill:coupon:{templateId}:pending
-- ARGV[1] baseStock（DB total - issued）
-- ARGV[2] startAt millis（0 = 无）
-- ARGV[3] endAt millis（0 = 无）
-- ARGV[4] total
-- ARGV[5] perUserLimit
-- ARGV[6] merchantId（空字符串 = 平台券）
-- ARGV[7] thresholdAmount
-- ARGV[8] discountAmount
-- ARGV[9] validDays
-- ARGV[10] expireAt millis
-- ARGV[11] stockRevision
-- 返回 1 初始化成功，0 已存在
if redis.call('EXISTS', KEYS[1]) == 1 then
  return 0
end
-- 在途预扣已经从 baseStock 里扣过一次；重建时减掉 pending，避免上下架把库存加回去。
local pending = tonumber(redis.call('ZCARD', KEYS[3]) or '0')
local stock = math.max(0, tonumber(ARGV[1]) - pending)
redis.call('HSET', KEYS[1],
  'stock', tostring(stock),
  'stockRevision', ARGV[11],
  'start', ARGV[2],
  'end', ARGV[3],
  'total', ARGV[4],
  'perUserLimit', ARGV[5],
  'merchantId', ARGV[6],
  'thresholdAmount', ARGV[7],
  'discountAmount', ARGV[8],
  'validDays', ARGV[9])
redis.call('PEXPIREAT', KEYS[1], ARGV[10])
if redis.call('EXISTS', KEYS[2]) == 1 then
  redis.call('PEXPIREAT', KEYS[2], ARGV[10])
end
return 1
