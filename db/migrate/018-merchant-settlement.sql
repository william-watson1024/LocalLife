-- 018: 商家结算账单 merchant_settlement。
--
-- 背景：商家结算按「核销日」归集已核销订单（merchant_verification），一个商家一天一条账单。
-- 表落在默认库 ds_default（不分片）：merchant_verification 已按 merchant_id 组织，
-- 结算只做单表聚合，再按商家+结算日写一条记录，不需要跟着 orders 分片。
--
-- 口径：
--   order_count       当天核销笔数
--   gross_amount      当天核销实付金额合计 SUM(pay_amount)
--   commission_rate   生成账单时的平台佣金率（0-1，4 位小数）
--   commission_amount gross_amount × commission_rate，HALF_UP 保留 2 位
--   net_amount        gross_amount − commission_amount，平台应结金额
--   status            0 待打款 / 1 已打款；只记录，不做真实分账/打款
--
-- 唯一键 uk_merchant_period 保证重跑定时任务或手动补账不会重复生成，也不会覆盖已存在的
-- （尤其是已打款的）账单；索引 idx_status_period 对应平台后台「状态 + 结算日」筛选。
-- 可重复执行：CREATE TABLE IF NOT EXISTS。历史账单由管理员调用
-- POST /api/admin/settlements/generate?date=yyyy-MM-dd 按日补生成。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\018-merchant-settlement.sql ll-mysql:/tmp/018.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/018.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `merchant_settlement` (
  `id`                BIGINT        NOT NULL AUTO_INCREMENT,
  `merchant_id`       BIGINT        NOT NULL,
  `period_date`       DATE          NOT NULL COMMENT '结算日（按核销日期归集）',
  `order_count`       INT           NOT NULL,
  `gross_amount`      DECIMAL(10,2) NOT NULL,
  `commission_rate`   DECIMAL(5,4)  NOT NULL,
  `commission_amount` DECIMAL(10,2) NOT NULL,
  `net_amount`        DECIMAL(10,2) NOT NULL,
  `status`            TINYINT       NOT NULL DEFAULT 0 COMMENT '0待打款 1已打款',
  `paid_at`           DATETIME      NULL,
  `created_at`        DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`        DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_merchant_period` (`merchant_id`, `period_date`),
  KEY `idx_status_period` (`status`, `period_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商家结算账单';

SELECT CONCAT('[018] merchant_settlement ready, rows=', COUNT(*)) AS result
FROM `merchant_settlement`;
