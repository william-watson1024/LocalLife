-- 006: 给 coupon_claim 记录本次发券对应的 Redis 预扣 id。
-- 同一 claim_id 可能被缓存缺失后的重放再次预扣；DB 只保留第一笔成功的 attempt_id，
-- 其余 attempt 由 pending 里的 attempt 记录定位并单独补偿，避免回滚原成功预扣。
-- 可重复执行。
--
-- 用法：
--   docker cp db\migrate\006-claim-attempt-id.sql ll-mysql:/tmp/006.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/006.sql"

SET NAMES utf8mb4;

SET @col := (
  SELECT column_name FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'coupon_claim'
    AND column_name = 'attempt_id'
);
SET @ddl := IF(@col IS NULL,
  'ALTER TABLE `coupon_claim` ADD COLUMN `attempt_id` VARCHAR(64) NULL COMMENT ''本次 Redis 预扣 id，用于重复预扣补偿'' AFTER `claim_id`',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 存量行没有 attempt_id，保持 NULL；新消息会写自己的 attempt_id。
SELECT 'coupon_claim_attempt_id' AS check_name, COUNT(*) AS total,
       SUM(attempt_id IS NULL) AS legacy_null
FROM coupon_claim;
