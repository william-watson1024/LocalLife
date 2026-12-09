-- 034: 给 merchant 增加入驻审核状态 audit_status（0 待审核 / 1 已通过 / 2 已驳回）、
--      审核备注 audit_remark、审核时间 audit_at。
--
-- 背景：原来自助注册即生效（merchant.status=1），管理端没有任何审核环节。加审核后：
--   注册写 audit_status=0 且不再签发 token；MerchantAuthService#login 校验 audit_status，
--   未通过时给出「审核中 / 已被驳回：原因」，审核动作走管理端 /api/admin/merchants/{id}/audit。
--
-- 存量语义：加列默认 1（已通过）。已有商家都是历史合作过的，不能因为上线审核就把它们全部挡在登录之外。
-- 可重复执行：先查 information_schema.columns，缺列才 ALTER；MySQL 8 不支持 ADD COLUMN IF NOT EXISTS。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\034-merchant-audit.sql ll-mysql:/tmp/034.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/034.sql"

SET NAMES utf8mb4;
USE locallife;

DROP PROCEDURE IF EXISTS `add_merchant_audit`;
DELIMITER $$
CREATE PROCEDURE `add_merchant_audit`()
BEGIN
  DECLARE v_has_status INT DEFAULT 0;
  DECLARE v_has_remark INT DEFAULT 0;
  DECLARE v_has_at INT DEFAULT 0;

  SELECT COUNT(*) INTO v_has_status
  FROM information_schema.columns
  WHERE table_schema = 'locallife' AND table_name = 'merchant' AND column_name = 'audit_status';

  SELECT COUNT(*) INTO v_has_remark
  FROM information_schema.columns
  WHERE table_schema = 'locallife' AND table_name = 'merchant' AND column_name = 'audit_remark';

  SELECT COUNT(*) INTO v_has_at
  FROM information_schema.columns
  WHERE table_schema = 'locallife' AND table_name = 'merchant' AND column_name = 'audit_at';

  IF v_has_status = 0 THEN
    SET @ddl = 'ALTER TABLE `merchant` ADD COLUMN `audit_status` TINYINT NOT NULL DEFAULT 1 '
               'COMMENT ''入驻审核：0待审核 1已通过 2已驳回'' AFTER `open_status`';
    PREPARE stmt FROM @ddl;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  ELSE
    SELECT '[034] merchant.audit_status already exists, skip add column' AS result;
  END IF;

  IF v_has_remark = 0 THEN
    SET @ddl = 'ALTER TABLE `merchant` ADD COLUMN `audit_remark` VARCHAR(200) NULL '
               'COMMENT ''审核备注：驳回时给商家的原因'' AFTER `audit_status`';
    PREPARE stmt FROM @ddl;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;

  IF v_has_at = 0 THEN
    SET @ddl = 'ALTER TABLE `merchant` ADD COLUMN `audit_at` DATETIME NULL '
               'COMMENT ''审核时间'' AFTER `audit_remark`';
    PREPARE stmt FROM @ddl;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;

  -- 加列时 DEFAULT 1 已经把存量行填成 1；这里再兜一次 NULL/非法值。
  -- 不写全量覆盖，避免重复执行把已经驳回的 2 抹回 1。
  UPDATE `merchant`
  SET `audit_status` = 1
  WHERE `audit_status` IS NULL OR `audit_status` NOT IN (0, 1, 2);

  SELECT CONCAT('[034] merchant audit columns ready, merchants=', COUNT(*),
                ', pending=', SUM(`audit_status` = 0)) AS result
  FROM `merchant`;
END$$
DELIMITER ;

CALL `add_merchant_audit`();
DROP PROCEDURE IF EXISTS `add_merchant_audit`;
