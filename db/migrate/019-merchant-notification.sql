-- 019: 商户站内通知 merchant_notification。
--
-- 背景：商户工作台需要顶部铃铛与消息抽屉。支付成功、用户申请退款、退款完成、
-- 人工退款完成、定向发券终态、核销记录冲突等事件在业务事务提交后写一条通知；
-- 通知只是旁路，写失败不影响支付/核销/退款/发券主流程。
--
-- 表在默认库 locallife（ds_default），不分片；按 merchant_id 单表点查/分页。
-- uk_ref 保证重复支付回调、重复事件不会重复通知（同一商户 + 类型 + 业务引用只留一条）。
-- idx_unread 对应「未读数」和「未读列表」的查询顺序。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS；不修改已有表，也不回填历史事件。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\019-merchant-notification.sql ll-mysql:/tmp/019.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/019.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `merchant_notification` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `merchant_id` BIGINT       NOT NULL,
  `type`        VARCHAR(32)  NOT NULL COMMENT 'ORDER_PAID / REFUND_APPLIED / REFUND_SETTLED / REFUND_MANUAL_DONE / COUPON_TASK_DONE / COUPON_TASK_FAILED / VERIFY_CONFLICT',
  `title`       VARCHAR(64)  NOT NULL,
  `content`     VARCHAR(255) NOT NULL,
  `ref_type`    VARCHAR(16)  NULL COMMENT 'ORDER / REFUND / COUPON_TASK / VERIFY',
  `ref_id`      VARCHAR(64)  NULL,
  `read_at`     DATETIME     NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ref` (`merchant_id`, `type`, `ref_type`, `ref_id`),
  KEY `idx_unread` (`merchant_id`, `read_at`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商户站内通知';

SELECT CONCAT('[019] merchant_notification ready, rows=', COUNT(*)) AS result
FROM `merchant_notification`;
