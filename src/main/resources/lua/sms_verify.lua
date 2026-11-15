-- 短信验证码：校验 + 消费 + 错误计数，三步原子
-- KEYS[1] = sms:code:{phone}
-- KEYS[2] = sms:fail:{phone}
-- ARGV[1] = 用户输入
-- ARGV[2] = 错误计数 TTL（秒）
-- ARGV[3] = 最大错误次数
-- 返回 {状态, 剩余次数}
--   1 = 通过并消费
--   0 = 验证码错误（未作废）
--  -1 = 验证码不存在/已过期
--  -2 = 错误次数用尽，验证码已作废
local expected = redis.call('GET', KEYS[1])
if not expected then
  return {-1, 0}
end
if expected == ARGV[1] then
  redis.call('DEL', KEYS[1])
  redis.call('DEL', KEYS[2])
  return {1, 0}
end
local fails = redis.call('INCR', KEYS[2])
if fails == 1 then
  redis.call('EXPIRE', KEYS[2], ARGV[2])
end
local max = tonumber(ARGV[3])
if fails >= max then
  redis.call('DEL', KEYS[1])
  redis.call('DEL', KEYS[2])
  return {-2, 0}
end
return {0, max - fails}