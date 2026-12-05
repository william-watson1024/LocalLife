-- 016: 给 merchant_staff 增加角色 role（1 店长 / 2 店员）。
--
-- 背景：商户端要区分「店长 / 店员」。店长保留全部权限，店员只能核销、只读经营数据/订单/售后、
-- 查看菜品与券、上下架菜品（售罄）、修改自己的密码；权限在 MerchantPermissionInterceptor 统一判断，
-- 角色本身只存在商户员工表里，不写进 token。校验时 MerchantGuard 每次请求回库读 role，
-- 因此改角色对已登录账号即时生效（旧 token 无需重新签发）。
--
-- 存量语义：旧版本没有角色概念，现有员工账号都按店长处理，所以加列默认 1。
-- 可重复执行：先查 information_schema.columns，缺列才 ALTER；MySQL 8 不支持
-- ADD COLUMN IF NOT EXISTS，所以用 PREPARE/EXECUTE 执行动态 DDL。
-- 回填只修 NULL/非法值，不覆盖已经改成 2 的店员，重复执行不会把店员重新提成店长。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\016-merchant-staff-role.sql ll-mysql:/tmp/016.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/016.sql"

SET NAMES utf8mb4;
USE locallife;

DROP PROCEDURE IF EXISTS `add_merchant_staff_role`;
DELIMITER $$
CREATE PROCEDURE `add_merchant_staff_role`()
BEGIN
  DECLARE v_has_column INT DEFAULT 0;

  SELECT COUNT(*) INTO v_has_column
  FROM information_schema.columns
  WHERE table_schema = 'locallife'
    AND table_name = 'merchant_staff'
    AND column_name = 'role';

  IF v_has_column = 0 THEN
    SET @ddl = 'ALTER TABLE `merchant_staff` ADD COLUMN `role` TINYINT NOT NULL DEFAULT 1 '
               'COMMENT ''角色：1店长 2店员'' AFTER `name`';
    PREPARE stmt FROM @ddl;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  ELSE
    SELECT '[016] merchant_staff.role already exists, skip add column' AS result;
  END IF;

  -- 加列时 DEFAULT 1 已经把存量行填成 1；这里再兜一次 NULL/脏值。
  -- 不写全量覆盖，避免重复执行把已经降级的店员（2）改回店长。
  UPDATE `merchant_staff`
  SET `role` = 1
  WHERE `role` IS NULL OR `role` NOT IN (1, 2);

  SELECT CONCAT('[016] merchant_staff.role ready, staff=', COUNT(*)) AS result
  FROM `merchant_staff`;
END$$
DELIMITER ;

CALL `add_merchant_staff_role`();
DROP PROCEDURE IF EXISTS `add_merchant_staff_role`;
