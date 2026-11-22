-- 秒杀预扣的补偿：回补库存、回退用户次数、把 claim/attempt 置失败、移出 pending。
-- 幂等闸门是 attempt 状态：同一次预扣只回补一次；legacy 没有 attempt 时退回 claim 状态。
-- KEYS[1] = seckill:coupon:{templateId}
-- KEYS[2] = seckill:coupon:{templateId}:users
-- KEYS[3] = seckill:claim:{claimId}
-- KEYS[4] = seckill:coupon:{templateId}:pending
-- KEYS[5] = seckill:attempt:{attemptId}
-- ARGV[1] userId
-- ARGV[2] attemptId
-- ARGV[3] total
-- ARGV[4] reason
-- ARGV[5] stockMode：zero 置 0（售罄/结束），increment 回补 1（发送失败/超领/超时/重复预扣）
-- ARGV[6] claimHashTtlMillis
-- 返回 1 本次执行了补偿，0 已经终态
local attemptStatus = redis.call('HGET', KEYS[5], 'status')
if attemptStatus and attemptStatus ~= 'QUEUED' then
  return 0
end
local claimStatus = redis.call('HGET', KEYS[3], 'status')
if not attemptStatus and (claimStatus == 'SUCCESS' or claimStatus == 'FAILED') then
  return 0
end

if ARGV[5] == 'zero' then
  if redis.call('EXISTS', KEYS[1]) == 1 then
    redis.call('HSET', KEYS[1], 'stock', 0)
  end
else
  local stock = tonumber(redis.call('HGET', KEYS[1], 'stock') or '-1')
  local total = tonumber(ARGV[3])
  if stock >= 0 and total > 0 and stock < total then
    redis.call('HINCRBY', KEYS[1], 'stock', 1)
  end
end

local count = tonumber(redis.call('HGET', KEYS[2], ARGV[1]) or '0')
if count > 0 then
  redis.call('HINCRBY', KEYS[2], ARGV[1], -1)
end

-- 重复预扣：DB 对应的 claim 可能已经是 SUCCESS，不能把 claim 状态改坏
if claimStatus ~= 'SUCCESS' and claimStatus ~= 'FAILED' then
  redis.call('HSET', KEYS[3], 'status', 'FAILED', 'reason', ARGV[4])
  redis.call('PEXPIRE', KEYS[3], ARGV[6])
end
if attemptStatus then
  redis.call('HSET', KEYS[5], 'status', 'FAILED', 'reason', ARGV[4])
  redis.call('PEXPIRE', KEYS[5], ARGV[6])
end
redis.call('ZREM', KEYS[4], ARGV[2])
return 1
