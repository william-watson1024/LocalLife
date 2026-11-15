-- 下发短信验证码：写码 + 清空该手机号的错误计数，两步原子
-- 只写码不清失败数会出现：旧码错了 4 次，换新码后新码再错 1 次就失效。
-- KEYS[1] = sms:code:{phone}
-- KEYS[2] = sms:fail:{phone}
-- ARGV[1] = 验证码
-- ARGV[2] = 验证码 TTL（秒）
redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[2])
redis.call('DEL', KEYS[2])
return 1
