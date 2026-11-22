-- 004: 放开「一个用户对一个模板只能领一张」的限制，改为按 per_user_limit 计数。
-- 可重复执行：唯一键已删除 / 普通索引已存在时跳过。
--
-- 用法（在项目根目录；PowerShell 直接管道传中文可能乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\004-coupon-multi-claim.sql ll-mysql:/tmp/004.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/004.sql"
--
-- 为什么先加索引再删唯一键：删除唯一键后，计数查询仍然需要 (user_id, template_id) 索引；
-- ALTER TABLE 期间先加普通索引不会改变唯一性，删掉唯一键后由业务层的计数校验接管。

SET NAMES utf8mb4;

-- ---------- user_coupon: 先补普通索引 ----------
SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'user_coupon' AND index_name = 'idx_user_template'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE `user_coupon` ADD KEY `idx_user_template` (`user_id`, `template_id`)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- user_coupon: 删除旧唯一键 ----------
SET @has_uk := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'user_coupon' AND index_name = 'uk_user_template'
);
SET @ddl := IF(@has_uk > 0,
  'ALTER TABLE `user_coupon` DROP INDEX `uk_user_template`',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
