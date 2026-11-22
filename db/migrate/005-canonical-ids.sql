-- 005: 统一外部 ID 的大小写规则。
-- 1) 应用签发的幂等键（coupon_claim.claim_id / orders.request_id）回填为小写 canonical；
-- 2) 外部渠道单号（payment_record / recon_diff 的 channel_trade_no）改成二进制 collation，
--    保留大小写，避免 MySQL 把 ABC 和 abc 当成同一个单号。
-- 可重复执行；执行前先看文件末尾的冲突预检查询，有冲突先人工处理。
--
-- 用法（在项目根目录；PowerShell 直接管道传中文可能乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\005-canonical-ids.sql ll-mysql:/tmp/005.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/005.sql"

SET NAMES utf8mb4;

-- ---------- 回填 canonical 小写 ----------
-- 两个唯一键本身都是 ai_ci（大小写不敏感），所以不会出现「只差大小写」的两行；
-- 这里只做形态统一，和 Redis key 对齐。
UPDATE `coupon_claim`
SET `claim_id` = LOWER(`claim_id`)
WHERE BINARY `claim_id` <> BINARY LOWER(`claim_id`);

UPDATE `orders`
SET `request_id` = LOWER(`request_id`)
WHERE `request_id` IS NOT NULL
  AND BINARY `request_id` <> BINARY LOWER(`request_id`);

-- ---------- 外部渠道单号：保留大小写 ----------
SET @trade_coll := (
  SELECT collation_name FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'payment_record'
    AND column_name = 'channel_trade_no'
);
SET @ddl := IF(@trade_coll IS NOT NULL AND @trade_coll <> 'utf8mb4_bin',
  'ALTER TABLE `payment_record` MODIFY `channel_trade_no` VARCHAR(64) COLLATE utf8mb4_bin NOT NULL COMMENT ''外部渠道单号，保留大小写''',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @recon_coll := (
  SELECT collation_name FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'recon_diff'
    AND column_name = 'channel_trade_no'
);
SET @ddl := IF(@recon_coll IS NOT NULL AND @recon_coll <> 'utf8mb4_bin',
  'ALTER TABLE `recon_diff` MODIFY `channel_trade_no` VARCHAR(64) COLLATE utf8mb4_bin NULL',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 冲突预检查（有结果就先人工处理，不要直接上线） ----------
-- 应用签发的幂等键：同一用户下不同大小写会被 MySQL 现有 ai_ci 唯一键挡住，正常情况下返回空。
SELECT 'orders_request_case_collision' AS check_name, user_id, LOWER(request_id) AS canonical, COUNT(*) AS n
FROM orders
WHERE request_id IS NOT NULL
GROUP BY user_id, LOWER(request_id)
HAVING n > 1;

SELECT 'coupon_claim_case_collision' AS check_name, LOWER(claim_id) AS canonical, COUNT(*) AS n
FROM coupon_claim
GROUP BY LOWER(claim_id)
HAVING n > 1;

-- 外部渠道单号改成 bin 之前，确认没有「同渠道只差大小写」的存量行；正常情况下也返回空。
SELECT 'payment_trade_case_collision' AS check_name, channel, LOWER(channel_trade_no) AS canonical, COUNT(*) AS n
FROM payment_record
GROUP BY channel, LOWER(channel_trade_no)
HAVING n > 1;
