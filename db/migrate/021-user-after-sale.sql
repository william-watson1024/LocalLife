-- 021: 用户售后原因 order_after_sale。
--
-- 背景：用户申请退款时可以选择原因并补充说明。退款状态仍以 payment_refund 为准，
-- 这张表只保存用户填写的原因；不给 payment_refund 加列，也不改 64 张分片表。
--
-- 表在默认库 locallife（ds_default），不分片；uk_order 保证一单一条，
-- 重复事件按 INSERT ... ON DUPLICATE KEY UPDATE 覆盖原因。
-- idx_user_created 服务「我的售后」按用户 + 时间查询。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS；不修改 payment_refund，也不回填历史退款。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\021-user-after-sale.sql ll-mysql:/tmp/021.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/021.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `order_after_sale` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `order_no`    VARCHAR(32)  NOT NULL,
  `user_id`     BIGINT       NOT NULL,
  `merchant_id` BIGINT       NOT NULL,
  `refund_id`   BIGINT       NULL COMMENT 'payment_refund.id，退款申请成功后回填',
  `reason_code` VARCHAR(32)  NOT NULL COMMENT 'NOT_WANT / PLAN_CHANGED / WRONG_PURCHASE / OTHER',
  `reason_text` VARCHAR(255) NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_no`),
  KEY `idx_user_created` (`user_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户售后原因';

SELECT CONCAT('[021] order_after_sale ready, rows=', COUNT(*)) AS result
FROM `order_after_sale`;
