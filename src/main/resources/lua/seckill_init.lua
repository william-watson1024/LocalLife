-- KEYS: 活动 hash、用户次数、pending。下架时保留冻结记录供调拨收尾。
local key = KEYS[1]
local moving = redis.call('HEXISTS', key, 'transferId') == 1
    or tonumber(redis.call('HGET', key, 'frozen:0') or '0') > 0
    or tonumber(redis.call('HGET', key, 'frozen:1') or '0') > 0
if ARGV[1] == 'evict' then
  if moving then
    redis.call('HSET', key, 'disabled', 1)
  else
    redis.call('DEL', key)
  end
  return 1
end

-- 查数据库前先占位，避免慢查询覆盖随后已完成的预扣。占位丢失后旧结果失效。
local token = redis.call('HGET', key, 'initToken')
if ARGV[1] == 'abort' then
  if token ~= ARGV[2] or moving then return 0 end
  return redis.call('DEL', key)
end
local pending = redis.call('ZCARD', KEYS[3]) > 0
if ARGV[1] == 'begin' then
  if redis.call('HEXISTS', key, 'epoch') == 1 then
    if ARGV[3] == '1' then redis.call('HDEL', key, 'disabled') end
    return 0
  end
  if token or moving or pending then return -1 end
  redis.call('DEL', key)
  redis.call('HSET', key, 'initToken', ARGV[2])
  redis.call('EXPIRE', key, 30)
  return 1
end

-- ARGV[1..12]: 桶0可用量、起止时间、总配额、限领、商家、门槛、优惠、天数、过期时间、代号、桶1可用量。
if not token or token ~= ARGV[11] or moving or pending then return 0 end
redis.call('HSET', key,
  'stock:0', ARGV[1], 'stock:1', ARGV[12],
  'stock', tonumber(ARGV[1]) + tonumber(ARGV[12]),
  'frozen:0', 0, 'frozen:1', 0,
  'epoch', ARGV[11], 'stockRevision', ARGV[11],
  'start', ARGV[2], 'end', ARGV[3],
  'total', ARGV[4], 'perUserLimit', ARGV[5],
  'merchantId', ARGV[6], 'thresholdAmount', ARGV[7],
  'discountAmount', ARGV[8], 'validDays', ARGV[9])
redis.call('HDEL', key, 'initToken')
redis.call('PEXPIREAT', key, ARGV[10])
redis.call('PEXPIREAT', KEYS[2], ARGV[10])
return 1
