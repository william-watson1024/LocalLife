-- 定向发券失败明细的游标分页索引。
-- 目的：按 (row_no, id) keyset 翻页时不再 filesort；status 筛选走覆盖前缀。
-- 可重复执行：加索引前查 information_schema.statistics。
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\013-coupon-task-fail-cursor-index.sql ll-mysql:/tmp/013.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/013.sql"

SET NAMES utf8mb4;
USE locallife;

DROP PROCEDURE IF EXISTS `add_coupon_task_fail_cursor_index`;
DELIMITER $$
CREATE PROCEDURE `add_coupon_task_fail_cursor_index`()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.statistics
    WHERE table_schema = 'locallife' AND table_name = 'coupon_task_fail'
      AND index_name = 'idx_task_row'
  ) THEN
    ALTER TABLE `coupon_task_fail` ADD KEY `idx_task_row` (`task_id`, `row_no`, `id`);
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.statistics
    WHERE table_schema = 'locallife' AND table_name = 'coupon_task_fail'
      AND index_name = 'idx_task_status_row'
  ) THEN
    ALTER TABLE `coupon_task_fail` ADD KEY `idx_task_status_row` (`task_id`, `status`, `row_no`, `id`);
  END IF;

  -- 新索引的前缀已经覆盖 (task_id,status)，旧索引冗余，删掉减少写放大。
  IF EXISTS (
    SELECT 1 FROM information_schema.statistics
    WHERE table_schema = 'locallife' AND table_name = 'coupon_task_fail'
      AND index_name = 'idx_task_status'
  ) THEN
    ALTER TABLE `coupon_task_fail` DROP INDEX `idx_task_status`;
  END IF;
END$$
DELIMITER ;

CALL `add_coupon_task_fail_cursor_index`();
DROP PROCEDURE IF EXISTS `add_coupon_task_fail_cursor_index`;
