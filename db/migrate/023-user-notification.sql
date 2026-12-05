-- 023: 用户站内通知 user_notification。
--
-- 背景：C 端需要顶部铃铛与消息抽屉。支付成功、核销成功、退款申请、退款完成、
-- 优惠券到账等事件在业务事务提交后给下单/领券的用户写一条站内信；
-- 通知只是旁路，写失败不影响支付/核销/退款/发券主流程。
--
-- 表在默认库 locallife（ds_default），不分片：通知按 user_id 单表点查/分页，
-- 不跟着 orders/user_coupon 分片，避免一次写通知再路由到 64 个分片。
-- uk_ref 保证重复支付回调、重复退款结算、重复发券不会重复通知
-- （同一用户 + 类型 + 业务引用只留一条）；idx_unread 对应「未读数」和「未读列表」。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS；不修改已有表，也不回填历史事件。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\023-user-notification.sql ll-mysql:/tmp/023.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/023.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `user_notification` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `user_id`     BIGINT       NOT NULL,
  `type`        VARCHAR(32)  NOT NULL COMMENT 'COUPON_RECEIVED / ORDER_PAID / ORDER_VERIFIED / REFUND_APPLIED / REFUND_SETTLED',
  `title`       VARCHAR(64)  NOT NULL,
  `content`     VARCHAR(255) NOT NULL,
  `ref_type`    VARCHAR(16)  NULL COMMENT 'COUPON / ORDER / REFUND',
  `ref_id`      VARCHAR(64)  NULL,
  `read_at`     DATETIME     NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ref` (`user_id`, `type`, `ref_type`, `ref_id`),
  KEY `idx_unread` (`user_id`, `read_at`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户站内通知';

SELECT CONCAT('[023] user_notification ready, rows=', COUNT(*)) AS result
FROM `user_notification`;
