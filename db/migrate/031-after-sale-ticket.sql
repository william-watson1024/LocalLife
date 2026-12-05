-- 031: 售后工单 after_sale_ticket。
--
-- 背景：用户提交售后问题（退款 / 其他），管理端处理、回复、关闭。它和退款单是两件事：
--   * 退款单 payment_refund 仍按 order_no 分片，负责「钱」的流转；
--   * 售后工单只记录用户诉求与平台处理过程，不参与退款状态判定，放默认库 locallife。
--
-- 订单按 user_id 分片，平台需要按状态/关键词跨用户查工单，因此工单表不跟着 orders 分片，
-- 也不改 64 张分片表；sharding.yaml 的 SINGLE 列表已同步 ds_default.after_sale_ticket。
--
-- status：0 待处理 / 1 处理中 / 2 已解决 / 3 已关闭。
-- 同一 order_no 可以有多条历史工单（关闭/解决后可再次提交），但同一时间只允许存在
-- status 0/1 的工单，重复提交由 Service 校验拦截。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS；结尾只做存在性检查，不改任何已有数据。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\031-after-sale-ticket.sql ll-mysql:/tmp/031.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/031.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `after_sale_ticket` (
  `id`          BIGINT        NOT NULL AUTO_INCREMENT,
  `ticket_no`   VARCHAR(32)   NOT NULL,
  `user_id`     BIGINT        NOT NULL,
  `order_no`    VARCHAR(32)   NOT NULL,
  `merchant_id` BIGINT        NOT NULL,
  `type`        VARCHAR(16)   NOT NULL COMMENT 'REFUND/OTHER',
  `reason`      VARCHAR(500)  NOT NULL,
  `status`      TINYINT       NOT NULL DEFAULT 0 COMMENT '0待处理 1处理中 2已解决 3已关闭',
  `admin_id`    BIGINT        NULL COMMENT 'admin_user.id，最近一次处理人',
  `admin_reply` VARCHAR(1000) NULL,
  `created_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_no` (`ticket_no`),
  KEY `idx_user_created` (`user_id`, `created_at`),
  KEY `idx_status_created` (`status`, `created_at`),
  KEY `idx_order` (`order_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='售后工单';

-- 覆盖检查：重跑时也只输出结果。
SET @ticket_ready = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = 'locallife' AND table_name = 'after_sale_ticket'
);
SELECT CASE
         WHEN @ticket_ready = 1 THEN '[031] after_sale_ticket ready'
         ELSE '[031] after_sale_ticket NOT created'
       END AS result;
