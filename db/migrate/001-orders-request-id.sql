-- 001: 给已有数据卷补 orders.request_id 与 uk_user_request。
-- 可重复执行：列 / 索引已存在时跳过。
-- 全新数据卷不需要执行，db/init/schema.sql 已包含。
--
-- 用法（在 worktree 根目录）：
--   Get-Content db\migrate\001-orders-request-id.sql -Raw |
--     docker exec -i ll-mysql mysql --default-character-set=utf8mb4 -uroot -proot123 locallife
--
-- 脚本用 DATABASE() 判断目标库，命令里的库名要与实际库一致。

SET NAMES utf8mb4;

SET @has_request_id := (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = DATABASE()
    AND table_name = 'orders'
    AND column_name = 'request_id'
);
SET @ddl := IF(@has_request_id = 0,
  'ALTER TABLE `orders` ADD COLUMN `request_id` VARCHAR(64) NULL COMMENT ''下单幂等键，用户内唯一'' AFTER `user_coupon_id`',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_uk := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE()
    AND table_name = 'orders'
    AND index_name = 'uk_user_request'
);
SET @ddl := IF(@has_uk = 0,
  'ALTER TABLE `orders` ADD UNIQUE KEY `uk_user_request` (`user_id`, `request_id`)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
