-- 015: 给 merchant 增加开业状态 open_status（0 待开业 / 1 营业中 / 2 停业）。
--
-- 背景：merchant.status 一直是「平台账号状态」（0 停用 / 1 正常），管理端停用、商户登录、
-- MerchantGuard 都依赖它；新注册商家需要「能登录但 C 端暂不展示」，所以不能复用 status，
-- 单独加 open_status。C 端商家/商品查询只放行 status = 1 AND open_status = 1。
--
-- 存量语义：旧版本没有「待开业/停业」概念，已有商家都应保持可见，因此加列默认 1 并回填 1。
-- 可重复执行：先查 information_schema.columns，缺列才 ALTER；MySQL 8 不支持
-- ADD COLUMN IF NOT EXISTS，所以用 PREPARE/EXECUTE 执行动态 DDL。
-- 回填只修 NULL/非法值，不覆盖已经运营出来的 0/2，重复执行不会把停业店改回营业。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\015-merchant-open-status.sql ll-mysql:/tmp/015.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/015.sql"

SET NAMES utf8mb4;
USE locallife;

DROP PROCEDURE IF EXISTS `add_merchant_open_status`;
DELIMITER $$
CREATE PROCEDURE `add_merchant_open_status`()
BEGIN
  DECLARE v_has_column INT DEFAULT 0;

  SELECT COUNT(*) INTO v_has_column
  FROM information_schema.columns
  WHERE table_schema = 'locallife'
    AND table_name = 'merchant'
    AND column_name = 'open_status';

  IF v_has_column = 0 THEN
    SET @ddl = 'ALTER TABLE `merchant` ADD COLUMN `open_status` TINYINT NOT NULL DEFAULT 1 '
               'COMMENT ''0待开业 1营业中 2停业'' AFTER `status`';
    PREPARE stmt FROM @ddl;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  ELSE
    SELECT '[015] merchant.open_status already exists, skip add column' AS result;
  END IF;

  -- 加列时 DEFAULT 1 已经把存量行填成 1；这里再兜一次 NULL/脏值。
  -- 不写 WHERE open_status = 1 之类的全量覆盖，避免重复执行把 0/2 抹掉。
  UPDATE `merchant`
  SET `open_status` = 1
  WHERE `open_status` IS NULL OR `open_status` NOT IN (0, 1, 2);

  SELECT CONCAT('[015] merchant.open_status ready, merchants=', COUNT(*)) AS result
  FROM `merchant`;
END$$
DELIMITER ;

CALL `add_merchant_open_status`();
DROP PROCEDURE IF EXISTS `add_merchant_open_status`;
