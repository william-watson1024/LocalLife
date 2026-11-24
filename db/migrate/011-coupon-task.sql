-- 商家定向发券：任务表、批次台账、失败表，以及 user_coupon 的任务字段。
-- 可重复执行：建表用 IF NOT EXISTS，加列/唯一键前查 information_schema。
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\011-coupon-task.sql ll-mysql:/tmp/011.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/011.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `coupon_task` (
  `id`                 BIGINT        NOT NULL,
  `task_no`            VARCHAR(40)   NOT NULL,
  `root_task_id`       BIGINT        NOT NULL COMMENT '根任务；重试/续传共享',
  `parent_task_id`     BIGINT        NULL COMMENT '直接父任务',
  `merchant_id`        BIGINT        NOT NULL,
  `template_id`        BIGINT        NOT NULL,
  `title`              VARCHAR(64)   NOT NULL,
  `source_type`        VARCHAR(16)   NOT NULL DEFAULT 'EXCEL' COMMENT 'EXCEL / FAIL_LIST',
  `source_file`        VARCHAR(128)  NOT NULL COMMENT '存储目录下的文件名',
  `source_total_rows`  INT           NOT NULL DEFAULT 0,
  `start_row`          INT           NOT NULL DEFAULT 1,
  `retry_mode`         VARCHAR(16)   NULL COMMENT 'FAILED_ONLY / CONTINUE / RESUME',
  `resume_from_row`    INT           NULL,
  `resume_from_batch`  INT           NULL,
  `status`             TINYINT       NOT NULL DEFAULT 0 COMMENT '0待执行 1执行中 2已中断 3成功 4部分成功 5失败 6已取消 7解析中',
  `total_count`        INT           NOT NULL DEFAULT 0 COMMENT '本任务范围去重后有效用户数',
  `success_count`      INT           NOT NULL DEFAULT 0,
  `failed_count`       INT           NOT NULL DEFAULT 0,
  `duplicate_rows`     INT           NOT NULL DEFAULT 0,
  `invalid_rows`       INT           NOT NULL DEFAULT 0,
  `read_row`           INT           NOT NULL DEFAULT 0 COMMENT '读取 checkpoint，只增不减',
  `error_message`      VARCHAR(255)  NULL,
  `scheduled_at`       DATETIME      NULL,
  `started_at`         DATETIME      NULL,
  `finished_at`        DATETIME      NULL,
  `created_by`         BIGINT        NULL COMMENT '商户员工 id',
  `created_at`         DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`         DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_no` (`task_no`),
  KEY `idx_merchant_created` (`merchant_id`, `created_at`),
  KEY `idx_template_status` (`template_id`, `status`),
  KEY `idx_root` (`root_task_id`),
  KEY `idx_status_scheduled` (`status`, `scheduled_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定向发券任务';

CREATE TABLE IF NOT EXISTS `coupon_task_fail` (
  `id`                  BIGINT       NOT NULL,
  `task_id`             BIGINT       NOT NULL,
  `root_task_id`        BIGINT       NOT NULL,
  `merchant_id`         BIGINT       NOT NULL,
  `batch_no`            INT          NULL,
  `user_id`             BIGINT       NULL,
  `row_no`              INT          NOT NULL,
  `input_value`         VARCHAR(64)  NULL,
  `reason_code`         VARCHAR(32)  NOT NULL,
  `reason`              VARCHAR(128) NOT NULL,
  `attempt_count`       INT          NOT NULL DEFAULT 1,
  `status`              TINYINT      NOT NULL DEFAULT 0 COMMENT '0待处理 1已解决',
  `resolved_by_task_id` BIGINT       NULL,
  `created_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_user` (`task_id`, `user_id`),
  KEY `idx_task_status` (`task_id`, `status`),
  KEY `idx_root` (`root_task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定向发券失败记录';

CREATE TABLE IF NOT EXISTS `coupon_task_batch` (
  `id`             BIGINT      NOT NULL,
  `task_id`        BIGINT      NOT NULL,
  `batch_no`       INT         NOT NULL,
  `from_row`       INT         NOT NULL,
  `to_row`         INT         NOT NULL,
  `user_count`     INT         NOT NULL DEFAULT 0,
  `existing_count` INT         NOT NULL DEFAULT 0 COMMENT '处理前同 root 已发人数',
  `reserved_count` INT         NOT NULL DEFAULT 0,
  `success_count`  INT         NOT NULL DEFAULT 0,
  `released_count` INT         NOT NULL DEFAULT 0,
  `status`         TINYINT     NOT NULL DEFAULT 0 COMMENT '0待处理 1处理中 2完成 3失败 4已放弃',
  `created_at`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_batch` (`task_id`, `batch_no`),
  KEY `idx_task_status` (`task_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定向发券批次台账';

DROP PROCEDURE IF EXISTS `add_coupon_task_columns`;
DELIMITER $$
CREATE PROCEDURE `add_coupon_task_columns`()
BEGIN
  DECLARE done INT DEFAULT 0;
  DECLARE s VARCHAR(64);
  DECLARE t VARCHAR(64);
  DECLARE cur CURSOR FOR
    SELECT table_schema, table_name
    FROM information_schema.tables
    WHERE table_schema IN ('locallife', 'locallife_0', 'locallife_1')
      AND (table_name = 'user_coupon' OR table_name LIKE 'user\_coupon\_%');
  DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = 1;

  OPEN cur;
  read_loop: LOOP
    FETCH cur INTO s, t;
    IF done = 1 THEN LEAVE read_loop; END IF;

    IF NOT EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = s AND table_name = t AND column_name = 'task_id'
    ) THEN
      SET @sql = CONCAT('ALTER TABLE `', s, '`.`', t,
        '` ADD COLUMN `task_id` BIGINT NULL COMMENT ''实际执行发券的任务''');
      PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;

    IF NOT EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = s AND table_name = t AND column_name = 'root_task_id'
    ) THEN
      SET @sql = CONCAT('ALTER TABLE `', s, '`.`', t,
        '` ADD COLUMN `root_task_id` BIGINT NULL COMMENT ''幂等根任务，重试/续传共享''');
      PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;

    IF NOT EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = s AND table_name = t AND column_name = 'batch_no'
    ) THEN
      SET @sql = CONCAT('ALTER TABLE `', s, '`.`', t,
        '` ADD COLUMN `batch_no` INT NULL COMMENT ''批次号''');
      PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;

    IF NOT EXISTS (
      SELECT 1 FROM information_schema.statistics
      WHERE table_schema = s AND table_name = t AND index_name = 'uk_root_user'
    ) THEN
      SET @sql = CONCAT('ALTER TABLE `', s, '`.`', t,
        '` ADD UNIQUE KEY `uk_root_user` (`root_task_id`, `user_id`)');
      PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;
  END LOOP;
  CLOSE cur;
END$$
DELIMITER ;

CALL `add_coupon_task_columns`();
DROP PROCEDURE IF EXISTS `add_coupon_task_columns`;

-- 更新模板类型注释（MySQL 不支持 MODIFY COLUMN IF NOT EXISTS，直接执行；重复执行也安全）。
ALTER TABLE `coupon_template`
  MODIFY COLUMN `sale_mode` TINYINT NOT NULL DEFAULT 1 COMMENT '1普通 2秒杀 3定向';
