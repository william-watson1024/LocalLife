-- 定向发券性能优化：记录任务创建前模板已发数。
-- 首次发放（=0）时跳过“每人已领数”的跨分片 COUNT 查询；重试/续传继承父任务的值。
-- 可重复执行。
SET NAMES utf8mb4;
USE locallife;

DROP PROCEDURE IF EXISTS `add_coupon_task_issued_before`;
DELIMITER $$
CREATE PROCEDURE `add_coupon_task_issued_before`()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'locallife' AND table_name = 'coupon_task'
      AND column_name = 'template_issued_before'
  ) THEN
    ALTER TABLE `coupon_task`
      ADD COLUMN `template_issued_before` INT NOT NULL DEFAULT 0
      COMMENT '创建任务前模板已发数；0 表示本券首次发放'
      AFTER `total_count`;
  END IF;
END$$
DELIMITER ;

CALL `add_coupon_task_issued_before`();
DROP PROCEDURE IF EXISTS `add_coupon_task_issued_before`;
