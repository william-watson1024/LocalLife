-- 定向发券库存预扣：GET + 比较 + DECRBY 一次完成，避免先查后扣的竞态。
-- KEYS[1] coupon:task:stock:{templateId}
-- ARGV[1] 扣减数量（V1 为 1，V2 为整批）
-- 返回 1 成功；0 库存不足；-1 缓存未初始化
local stock = redis.call('GET', KEYS[1])
if not stock then
  return -1
end
stock = tonumber(stock)
local count = tonumber(ARGV[1])
if stock < count then
  return 0
end
redis.call('DECRBY', KEYS[1], count)
return 1
