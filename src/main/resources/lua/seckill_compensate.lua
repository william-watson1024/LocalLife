-- 秒杀预扣的补偿：回补库存、回退用户次数、把 claim/attempt 置失败、移出 pending。
-- pending 成员是一次实际预扣的凭据；回补和移除成员必须一起完成。
-- KEYS[1] = seckill:coupon:{templateId}
-- KEYS[2] = seckill:coupon:{templateId}:users
-- KEYS[3] = seckill:claim:{claimId}
-- KEYS[4] = seckill:coupon:{templateId}:pending
-- KEYS[5] = seckill:attempt:{attemptId}
-- ARGV[1] userId
-- ARGV[2] attemptId
-- ARGV[3] claimId
-- ARGV[4] templateId
-- ARGV[5] reason
-- ARGV[6] stockMode：zero 置 0（售罄/结束），increment 回补 1（发送失败/超领/超时/重复预扣）
-- ARGV[7] claimHashTtlMillis
-- 返回 1 本次执行了补偿，0 已经终态
if not redis.call('ZSCORE', KEYS[4], ARGV[2]) then
  return 0
end

local attemptStatus = redis.call('HGET', KEYS[5], 'status')
local claimStatus = redis.call('HGET', KEYS[3], 'status')
local claimAttempt = redis.call('HGET', KEYS[3], 'attemptId')
local legacy = not attemptStatus and not claimAttempt and ARGV[2] == ARGV[3]
local reservation = legacy and KEYS[3] or KEYS[5]
local reservationStatus = legacy and claimStatus or attemptStatus
if reservationStatus ~= 'QUEUED'
    or redis.call('HGET', reservation, 'userId') ~= ARGV[1]
    or redis.call('HGET', reservation, 'templateId') ~= ARGV[4]
    or (not legacy and redis.call('HGET', reservation, 'claimId') ~= ARGV[3]) then
  return 0
end

-- 旧代预扣不可回补到已重建的库存；无桶信息的旧记录交给数据库对账。
local bucket = redis.call('HGET', reservation, 'bucket')
local epoch = redis.call('HGET', reservation, 'epoch')
if bucket and epoch and epoch == redis.call('HGET', KEYS[1], 'epoch') then
  local field = 'stock:' .. bucket
  local available = tonumber(redis.call('HGET', KEYS[1], field))
  local stock = tonumber(redis.call('HGET', KEYS[1], 'stock'))
  local total = tonumber(redis.call('HGET', KEYS[1], 'total') or '0')
  if available and stock then
    local delta = 0
    if ARGV[6] == 'zero' then
      delta = -available
    elseif stock >= 0 and stock < total then
      delta = 1
    end
    redis.call('HINCRBY', KEYS[1], field, delta)
    redis.call('HINCRBY', KEYS[1], 'stock', delta)
    redis.call('HSET', KEYS[1], 'stockRevision', 'refund:' .. ARGV[2])
  end
end

local count = tonumber(redis.call('HGET', KEYS[2], ARGV[1]) or '0')
if count > 0 then
  redis.call('HINCRBY', KEYS[2], ARGV[1], -1)
end

-- 全局 claim 可能已经由另一次 attempt 或数据库终态接管。
if claimStatus == 'QUEUED' and (legacy or claimAttempt == ARGV[2]) then
  redis.call('HSET', KEYS[3], 'status', 'FAILED', 'reason', ARGV[5])
  redis.call('PEXPIRE', KEYS[3], ARGV[7])
end
if attemptStatus then
  redis.call('HSET', KEYS[5], 'status', 'FAILED', 'reason', ARGV[5])
  redis.call('PEXPIRE', KEYS[5], ARGV[7])
end
redis.call('ZREM', KEYS[4], ARGV[2])
return 1
