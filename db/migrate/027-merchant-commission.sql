-- 027: 单店佣金率 merchant.commission_rate。
--
-- 背景：结算此前只有全局佣金率 settlement.commission-rate（默认 0.10），运营需要按店议价：
--   commission_rate 非空 → 该店生成结算账单时使用这个费率；
--   commission_rate = NULL → 回落到全局配置 settlement.commission-rate。
-- 费率只影响「以后生成」的账单；账单里的 commission_rate 落的是生成时实际使用的值，
-- 因此历史账单不会因为改费率而变。
--
-- merchant 在默认库 locallife（ds_default），不跟 orders 分片，本迁移无分片变更。
--
-- 可重复执行：先查 information_schema，表存在且列不存在才 ALTER；表不存在直接跳过
-- （建表由 db/init/schema.sql 负责，不在这里补建）。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\027-merchant-commission.sql ll-mysql:/tmp/027.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/027.sql"

SET NAMES utf8mb4;
USE locallife;

SET @merchant_exists = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = 'locallife' AND table_name = 'merchant'
);
SET @commission_exists = (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = 'locallife' AND table_name = 'merchant'
    AND column_name = 'commission_rate'
);

-- 只有「表存在且列不存在」才执行 ALTER；其余情况执行 SELECT 1（无副作用）。
SET @ddl = IF(@merchant_exists = 1 AND @commission_exists = 0,
  CONCAT('ALTER TABLE `locallife`.`merchant` ADD COLUMN `commission_rate` DECIMAL(5,4) NULL ',
         'COMMENT ''单店佣金率；NULL 用全局 settlement.commission-rate'' AFTER `open_status`'),
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 覆盖检查：不直接 SELECT merchant，表不存在时也能正常跑完。
SET @commission_final = (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = 'locallife' AND table_name = 'merchant'
    AND column_name = 'commission_rate'
);
SELECT CASE
         WHEN @merchant_exists = 0 THEN '[027] merchant table missing, skipped'
         WHEN @commission_final = 1 THEN '[027] merchant.commission_rate ready'
         ELSE '[027] merchant.commission_rate NOT applied'
       END AS result;
