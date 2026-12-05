-- 017: 商家订单/售后读模型 merchant_order。
--
-- 背景：orders 按 user_id 分片（64 张物理表），按 merchant_id 查订单会广播 64 张表。
-- 这里按 merchant_id 再放一份展示副本，商家端列表/详情变成默认库的单表点查。
-- 权威仍然是 orders / payment_refund；本表只读不判定，丢了可以从订单和核销账本重建。
--
-- 索引对应三个常用筛选：按支付时间排序、按订单状态、按售后状态。
-- 可重复执行：CREATE TABLE IF NOT EXISTS；回填用 LEFT JOIN + IS NULL，只补缺失行。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\017-merchant-order-read-model.sql ll-mysql:/tmp/017.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/017.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `merchant_order` (
  `order_no`        VARCHAR(32)   NOT NULL,
  `merchant_id`     BIGINT        NOT NULL,
  `user_id`         BIGINT        NULL,
  `product_title`   VARCHAR(64)   NOT NULL,
  `quantity`        INT           NOT NULL,
  `original_amount` DECIMAL(10,2) NULL,
  `discount_amount` DECIMAL(10,2) NULL,
  `pay_amount`      DECIMAL(10,2) NOT NULL,
  `order_status`    TINYINT       NOT NULL COMMENT '10待支付 20已支付 30已取消 40已超时 50异常 60已核销 70退款中 80已退款',
  `refund_status`   TINYINT       NULL COMMENT '0待退款 1已退款 2退款失败 3退款中 4需人工 5已人工处理',
  `refund_reason`   VARCHAR(32)   NULL COMMENT 'USER_CANCEL / DUPLICATE_PAY / ORDER_CLOSED',
  `created_at`      DATETIME      NULL,
  `paid_at`         DATETIME      NULL,
  `verified_at`     DATETIME      NULL,
  `refunded_at`     DATETIME      NULL,
  `synced_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`order_no`),
  KEY `idx_merchant_paid` (`merchant_id`, `paid_at`),
  KEY `idx_merchant_status` (`merchant_id`, `order_status`),
  KEY `idx_merchant_refund` (`merchant_id`, `refund_status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商家订单售后读模型';

-- 存量核销记录先补一份：只有核销快照，user_id/金额/下单时间留空，
-- 后续重复核销或支付事件会通过 upsert 的 COALESCE 补齐，不会把已有数据抹掉。
INSERT INTO `merchant_order`
  (`order_no`, `merchant_id`, `product_title`, `quantity`, `pay_amount`,
   `order_status`, `paid_at`, `verified_at`)
SELECT mv.`order_no`, mv.`merchant_id`, mv.`product_title`, mv.`quantity`, mv.`pay_amount`,
       60, mv.`paid_at`, mv.`verified_at`
FROM `merchant_verification` mv
LEFT JOIN `merchant_order` mo ON mo.`order_no` = mv.`order_no`
WHERE mo.`order_no` IS NULL;

SELECT CONCAT('[017] merchant_order ready, rows=', COUNT(*)) AS result FROM `merchant_order`;
