-- 030: 管理端全状态订单索引 admin_order_index。
--
-- 背景：管理端订单原先只读 merchant_order（已支付之后的商家读模型），待支付/取消/超时的
-- 订单查不到。本表按 order_no 一单一条，覆盖 10 待支付 / 20 已支付 / 30 已取消 / 40 已超时 /
-- 50 异常 / 60 已核销 / 70 退款中 / 80 已退款，让管理端列表和详情都变成默认库单表查询。
--
-- 它是派生索引：权威仍是 orders（按 user_id 分片）和 payment_refund，这里只做展示，
-- 不参与任何「能不能支付/核销/退款」的判定。写入全部由业务事件提交后按 order_no upsert，
-- 主键保证重复支付回调、重复核销、重复退款事件只覆盖同一行。
--
-- 回填：merchant_order 只有已支付之后的订单，因此本次只回填 20/60/70/80。
-- 历史待支付、已取消、已超时的订单没有索引（需要另行从 orders 分片重建，本迁移不扫分片），
-- 新建订单从下一笔下单开始由事件写入。
--
-- 表在默认库 locallife（ds_default），不参与分片；sharding.yaml 的 SINGLE 列表已同步。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS；回填用 ON DUPLICATE KEY UPDATE 只写回主键，
-- 不覆盖已有行；结尾只做存在性/行数检查，不改任何已有数据。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\030-admin-order-index.sql ll-mysql:/tmp/030.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/030.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `admin_order_index` (
  `order_no`      VARCHAR(32)   NOT NULL,
  `user_id`       BIGINT        NULL,
  `merchant_id`   BIGINT        NOT NULL,
  `product_title` VARCHAR(64)   NOT NULL,
  `quantity`      INT           NOT NULL,
  `pay_amount`    DECIMAL(10,2) NOT NULL,
  `order_status`  TINYINT       NOT NULL COMMENT '10待支付 20已支付 30已取消 40已超时 50异常 60已核销 70退款中 80已退款',
  `refund_status` TINYINT       NULL COMMENT '0待退款 1已退款 2退款失败 3退款中 4需人工 5已人工处理',
  `refund_reason` VARCHAR(32)   NULL COMMENT 'USER_CANCEL / DUPLICATE_PAY / ORDER_CLOSED',
  `items_json`    MEDIUMTEXT    NULL COMMENT '多菜品明细 JSON；为空时按摘要字段回退',
  `created_at`    DATETIME      NULL,
  `paid_at`       DATETIME      NULL,
  `verified_at`   DATETIME      NULL,
  `closed_at`     DATETIME      NULL,
  `refunded_at`   DATETIME      NULL,
  `updated_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`order_no`),
  KEY `idx_status_created` (`order_status`, `created_at`),
  KEY `idx_merchant_paid` (`merchant_id`, `paid_at`),
  KEY `idx_user_created` (`user_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理端全状态订单索引';

-- 回填已支付之后的订单：merchant_order 只有 20/60/70/80，列与索引一一对应。
-- closed_at 恒为 NULL（这些订单不会再走关单）；refunded_at 原样带过来。
INSERT INTO `admin_order_index`
  (`order_no`, `user_id`, `merchant_id`, `product_title`, `quantity`, `pay_amount`,
   `order_status`, `refund_status`, `refund_reason`, `items_json`,
   `created_at`, `paid_at`, `verified_at`, `closed_at`, `refunded_at`)
SELECT mo.`order_no`, mo.`user_id`, mo.`merchant_id`, mo.`product_title`, mo.`quantity`,
       mo.`pay_amount`, mo.`order_status`, mo.`refund_status`, mo.`refund_reason`,
       mo.`items_json`, mo.`created_at`, mo.`paid_at`, mo.`verified_at`, NULL, mo.`refunded_at`
FROM `merchant_order` mo
WHERE mo.`order_status` IN (20, 60, 70, 80)
ON DUPLICATE KEY UPDATE `order_no` = VALUES(`order_no`);

-- 覆盖检查：重跑只输出统计。历史待支付/取消/超时的行不会出现在这里（见文件头说明）。
SELECT CONCAT('[030] admin_order_index ready, rows=', COUNT(*),
              ', paid_or_after=', COALESCE(SUM(`order_status` >= 20), 0),
              ', wait_pay=', COALESCE(SUM(`order_status` = 10), 0)) AS result
FROM `admin_order_index`;
