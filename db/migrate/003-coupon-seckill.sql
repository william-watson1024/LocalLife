-- 003: 券模板增加秒杀字段与索引，新增秒杀领取记录表。
-- 可重复执行：列 / 索引 / 表已存在时跳过。
-- 全新数据卷不需要执行，db/init/schema.sql 已包含。
--
-- 用法（在项目根目录；PowerShell 直接管道传中文可能乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\003-coupon-seckill.sql ll-mysql:/tmp/003.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/003.sql"
--
-- 脚本用 DATABASE() 判断目标库，命令里的库名要与实际库一致。

SET NAMES utf8mb4;

-- ---------- coupon_template: sale_mode ----------
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'coupon_template' AND column_name = 'sale_mode'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE `coupon_template` ADD COLUMN `sale_mode` TINYINT NOT NULL DEFAULT 1 COMMENT ''1普通 2秒杀'' AFTER `status`',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- coupon_template: start_at ----------
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'coupon_template' AND column_name = 'start_at'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE `coupon_template` ADD COLUMN `start_at` DATETIME NULL COMMENT ''秒杀开始时间'' AFTER `sale_mode`',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- coupon_template: end_at ----------
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'coupon_template' AND column_name = 'end_at'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE `coupon_template` ADD COLUMN `end_at` DATETIME NULL COMMENT ''秒杀结束时间'' AFTER `start_at`',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- coupon_template: idx_flash ----------
SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'coupon_template' AND index_name = 'idx_flash'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE `coupon_template` ADD KEY `idx_flash` (`sale_mode`, `status`, `end_at`)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- coupon_template: idx_merchant_status ----------
SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'coupon_template' AND index_name = 'idx_merchant_status'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE `coupon_template` ADD KEY `idx_merchant_status` (`merchant_id`, `status`)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- coupon_claim ----------
CREATE TABLE IF NOT EXISTS `coupon_claim` (
  `id`             BIGINT      NOT NULL AUTO_INCREMENT,
  `claim_id`       VARCHAR(64) NOT NULL COMMENT '领取请求幂等键',
  `user_id`        BIGINT      NOT NULL,
  `template_id`    BIGINT      NOT NULL,
  `user_coupon_id` BIGINT      NULL COMMENT '成功时对应的用户券',
  `claim_count`    INT         NOT NULL DEFAULT 1 COMMENT '该用户对这张券的第几次领取',
  `status`         TINYINT     NOT NULL COMMENT '1成功 2失败',
  `fail_reason`    VARCHAR(64) NULL COMMENT 'SOLD_OUT/ENDED/OFF_SHELF/LIMIT_REACHED/TIMEOUT',
  `created_at`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_claim_id` (`claim_id`),
  KEY `idx_user_created` (`user_id`, `created_at`),
  KEY `idx_status_created` (`status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='秒杀领取记录';
