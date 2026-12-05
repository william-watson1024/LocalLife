-- 032: 看板聚合的时间索引。
--
-- 背景：管理端看板（/api/admin/dashboard）按 DATE(paid_at)、DATE(verified_at)、DATE(refunded_at)
-- 做区间过滤与按天分组；结算页按 period_date 过滤/排序。现有复合索引都以 merchant_id 打头，
-- 平台级（跨商家）扫描用不上，只能全表扫：
--   * merchant_order.idx_merchant_paid (merchant_id, paid_at)                 —— 看板不按商家过滤
--   * merchant_verification.idx_merchant_time (merchant_id, verified_at)      —— 同上
--   * merchant_settlement.idx_status_period (status, period_date)             —— 只服务「状态 + 日期」组合
-- 这里补四条单列索引，让上述查询能走索引范围扫描（EXPLAIN 里 type=range），
-- 而不是把整张读模型扫一遍。只加索引，不改任何数据、不改表结构。
--
-- 可重复执行：每条 ALTER 前先查 information_schema.statistics；
-- merchant_order.paid_at / refunded_at 两列不存在时跳过（本库这两列由 017 建读模型时创建），
-- 结尾的覆盖检查会打印每条索引的最终状态，缺列的情况在那里也能看出来。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\032-dashboard-indexes.sql ll-mysql:/tmp/032.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/032.sql"

SET NAMES utf8mb4;
USE locallife;

DROP PROCEDURE IF EXISTS `add_dashboard_indexes`;
DELIMITER $$
CREATE PROCEDURE `add_dashboard_indexes`()
BEGIN
  -- merchant_order.paid_at：GMV / 今日订单 / 支付趋势
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'locallife' AND table_name = 'merchant_order' AND column_name = 'paid_at'
  ) AND NOT EXISTS (
    SELECT 1 FROM information_schema.statistics
    WHERE table_schema = 'locallife' AND table_name = 'merchant_order' AND index_name = 'idx_paid_at'
  ) THEN
    ALTER TABLE `merchant_order` ADD KEY `idx_paid_at` (`paid_at`);
  END IF;

  -- merchant_order.refunded_at：退款趋势 / 今日退款金额
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'locallife' AND table_name = 'merchant_order' AND column_name = 'refunded_at'
  ) AND NOT EXISTS (
    SELECT 1 FROM information_schema.statistics
    WHERE table_schema = 'locallife' AND table_name = 'merchant_order' AND index_name = 'idx_refunded_at'
  ) THEN
    ALTER TABLE `merchant_order` ADD KEY `idx_refunded_at` (`refunded_at`);
  END IF;

  -- merchant_verification.verified_at：核销累计 / 今日核销 / 核销趋势
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'locallife' AND table_name = 'merchant_verification' AND column_name = 'verified_at'
  ) AND NOT EXISTS (
    SELECT 1 FROM information_schema.statistics
    WHERE table_schema = 'locallife' AND table_name = 'merchant_verification' AND index_name = 'idx_verified_at'
  ) THEN
    ALTER TABLE `merchant_verification` ADD KEY `idx_verified_at` (`verified_at`);
  END IF;

  -- merchant_settlement.period_date：结算列表按日期过滤 / 按结算日排序
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'locallife' AND table_name = 'merchant_settlement' AND column_name = 'period_date'
  ) AND NOT EXISTS (
    SELECT 1 FROM information_schema.statistics
    WHERE table_schema = 'locallife' AND table_name = 'merchant_settlement' AND index_name = 'idx_period_date'
  ) THEN
    ALTER TABLE `merchant_settlement` ADD KEY `idx_period_date` (`period_date`);
  END IF;
END$$
DELIMITER ;

CALL `add_dashboard_indexes`();
DROP PROCEDURE IF EXISTS `add_dashboard_indexes`;

-- 覆盖检查：只输出这四条索引的现状，重跑时也只输出结果。
-- 某一行缺失说明索引没建成（多半是对应列不存在，见上面各分支的列存在性判断）。
SELECT table_name, index_name,
       GROUP_CONCAT(column_name ORDER BY seq_in_index) AS index_columns
FROM information_schema.statistics
WHERE table_schema = 'locallife'
  AND ((table_name = 'merchant_order' AND index_name IN ('idx_paid_at', 'idx_refunded_at'))
    OR (table_name = 'merchant_verification' AND index_name = 'idx_verified_at')
    OR (table_name = 'merchant_settlement' AND index_name = 'idx_period_date'))
GROUP BY table_name, index_name
ORDER BY table_name, index_name;

-- 列存在性检查：两条 0 表示 merchant_order 的时间列缺失（迁移 017 没跑过），
-- 此时 idx_paid_at / idx_refunded_at 会被跳过，需要先补读模型表结构。
SELECT
  SUM(column_name = 'paid_at')     AS has_paid_at,
  SUM(column_name = 'refunded_at') AS has_refunded_at
FROM information_schema.columns
WHERE table_schema = 'locallife' AND table_name = 'merchant_order';
