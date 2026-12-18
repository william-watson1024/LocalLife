-- 秒杀预扣：时间窗、claimId 幂等、用户限领、库存扣减全部原子完成。
-- 任何一步失败都不改数据；成功后才由调用方发 MQ。
-- KEYS[1] = seckill:coupon:{templateId}
-- KEYS[2] = seckill:coupon:{templateId}:users
-- KEYS[3] = seckill:claim:{claimId}
-- KEYS[4] = seckill:coupon:{templateId}:pending
-- KEYS[5] = seckill:attempt:{attemptId}
-- ARGV[1] userId
-- ARGV[2] nowMillis
-- ARGV[3] claimId
-- ARGV[4] templateId
-- ARGV[5] claimHashTtlMillis
-- ARGV[6] activityExpireAtMillis
-- ARGV[7] attemptId（每次真实预扣唯一；重复请求不会走到这里）
-- ARGV[8] 用户所属库，由 Java 分片规则计算，避免大整数在 Lua 中丢失精度
-- 返回 {code, remaining, count, bucketRemaining}，6 表示本桶需调拨
--  1 成功；0 售罄；2 超领；3 未开始；4 已结束；5 claimId 已存在；-1 未初始化
local stock = redis.call('HGET', KEYS[1], 'stock')
local bucket = ARGV[8]
local epoch = redis.call('HGET', KEYS[1], 'epoch')
if not stock or not epoch or (bucket ~= '0' and bucket ~= '1')
    or redis.call('HEXISTS', KEYS[1], 'disabled') == 1 then
  return {-1, 0, 0}
end

local startAt = tonumber(redis.call('HGET', KEYS[1], 'start') or '0')
local endAt = tonumber(redis.call('HGET', KEYS[1], 'end') or '0')
local now = tonumber(ARGV[2])
if startAt > 0 and now < startAt then
  return {3, tonumber(stock), 0}
end
if endAt > 0 and now >= endAt then
  return {4, 0, 0}
end

-- 同一个 requestId 重试时不再扣库存；调用方读取已有 claim 状态返回
if redis.call('EXISTS', KEYS[3]) == 1 then
  return {5, 0, 0}
end

local limit = tonumber(redis.call('HGET', KEYS[1], 'perUserLimit') or '1')
local count = tonumber(redis.call('HGET', KEYS[2], ARGV[1]) or '0')
if count >= limit then
  return {2, tonumber(stock), count}
end

stock = tonumber(stock)
local available = tonumber(redis.call('HGET', KEYS[1], 'stock:' .. bucket))
if not available then return {-1, 0, 0} end
local wait = KEYS[1] .. ':wait:' .. bucket
if stock <= 0 and redis.call('HEXISTS', KEYS[1], 'transferId') == 0 then
  return {0, 0, count}
end
if available <= 0 then
  redis.call('ZREMRANGEBYSCORE', wait, '-inf', now)
  redis.call('ZADD', wait, now + 1500, ARGV[3])
  redis.call('PEXPIRE', wait, 3000)
  return {6, stock, count}
end
if stock <= 0 then return {-1, 0, 0} end

redis.call('ZREM', wait, ARGV[3])
redis.call('HINCRBY', KEYS[1], 'stock:' .. bucket, -1)
redis.call('HINCRBY', KEYS[1], 'stock', -1)
redis.call('HSET', KEYS[1], 'stockRevision', ARGV[7])
redis.call('HINCRBY', KEYS[2], ARGV[1], 1)
redis.call('HSET', KEYS[3],
  'userId', ARGV[1],
  'templateId', ARGV[4],
  'status', 'QUEUED',
  'claimCount', count + 1,
  'attemptId', ARGV[7],
  'createdAt', ARGV[2])
redis.call('PEXPIRE', KEYS[3], ARGV[5])
-- 每次真实预扣单独记一条 attempt，缓存缺失后的重复预扣也能各自回补
redis.call('HSET', KEYS[5],
  'bucket', bucket,
  'epoch', epoch,
  'claimId', ARGV[3],
  'userId', ARGV[1],
  'templateId', ARGV[4],
  'status', 'QUEUED',
  'claimCount', count + 1,
  'createdAt', ARGV[2])
redis.call('PEXPIRE', KEYS[5], ARGV[5])
redis.call('ZADD', KEYS[4], now, ARGV[7])
redis.call('PEXPIREAT', KEYS[2], ARGV[6])
-- pending 必须覆盖看门狗超时和重试窗口，不能跟活动 endAt 一起过期；
-- 用和 claim hash 相同的 claim-ttl-hours（默认 7 天），终态时 ZREM 清理。
redis.call('PEXPIRE', KEYS[4], ARGV[5])
return {1, stock - 1, count + 1, available - 1}
