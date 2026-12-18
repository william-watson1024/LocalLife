-- KEYS: 活动、pending。ARGV: 桶0余额、原版本、新版本、桶1余额。
local key = KEYS[1]
if redis.call('ZCARD', KEYS[2]) > 0
    or redis.call('HEXISTS', key, 'epoch') == 0
    or redis.call('HEXISTS', key, 'disabled') == 1
    or redis.call('HEXISTS', key, 'transferId') == 1
    or tonumber(redis.call('HGET', key, 'frozen:0') or '0') > 0
    or tonumber(redis.call('HGET', key, 'frozen:1') or '0') > 0
    or redis.call('HGET', key, 'stockRevision') ~= ARGV[2] then
  return 0
end
local total = tonumber(ARGV[1]) + tonumber(ARGV[4])
if redis.call('HGET', key, 'stock:0') == ARGV[1]
    and redis.call('HGET', key, 'stock:1') == ARGV[4]
    and tonumber(redis.call('HGET', key, 'stock')) == total then return 0 end
redis.call('HSET', key, 'stock:0', ARGV[1], 'stock:1', ARGV[4],
    'stock', total, 'stockRevision', ARGV[3])
return 1
