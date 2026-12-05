-- 028: 管理端独立账号 admin_user。
--
-- 背景：管理端此前借用 C 端 user 表 + is_admin 位 + C 端 JWT，管理员和用户共用一个账号体系：
--   * 管理端登录只能靠 user.phone='admin' 这种非手机号占位；
--   * 普通用户与管理员共用一张表，角色无法细分（运营/财务）；
--   * 管理员 token 同时能访问 C 端接口，购买动作只能靠 CustomerGuard 反拦。
-- 本迁移建立独立账号表，管理端 JWT 带 type=admin，与 C 端 user 完全隔离：
--   role：1 超级管理员（全部） 2 运营（用户/评价/商家/发券） 3 财务（退款/对账/结算）；
--   status：0 正常 1 禁用。
--
-- seed：从旧 user 表 phone='admin' 复制一条，username=admin、password_hash 沿用原 hash、
--   name = nickname（空则“平台管理员”）、role=1、status=0。
--   已存在同名账号时 ON DUPLICATE KEY UPDATE username=username 不覆盖（重跑不会重置已改的密码）。
--   若旧库没有 phone='admin'，则跳过复制并在结尾报告；不会硬编码任何明文密码。
--   新装库由 db/init/seed.sql 直接写入 admin/admin 的 BCrypt hash。
--
-- 表在默认库 locallife（ds_default），不分片；sharding.yaml 的 SINGLE 列表已同步。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS + INSERT ... ON DUPLICATE KEY UPDATE。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\028-admin-user.sql ll-mysql:/tmp/028.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/028.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `admin_user` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `username`      VARCHAR(32)  NOT NULL,
  `password_hash` VARCHAR(100) NOT NULL,
  `name`          VARCHAR(32)  NOT NULL,
  `role`          TINYINT      NOT NULL COMMENT '1超级管理员 2运营 3财务',
  `status`        TINYINT      NOT NULL DEFAULT 0 COMMENT '0正常 1禁用',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理端账号';

-- 只从「存在旧 user 表且有 phone='admin'」的库复制；没有就跳过，避免迁移在空库上报错。
SET @user_exists = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = 'locallife' AND table_name = 'user'
);
SET @legacy_admin = IF(@user_exists = 1,
  (SELECT COUNT(*) FROM `user` WHERE `phone` = 'admin'),
  0);

SET @seed = IF(@legacy_admin > 0,
  CONCAT('INSERT INTO `admin_user` (`username`, `password_hash`, `name`, `role`, `status`) ',
         'SELECT ''admin'', `password_hash`, COALESCE(NULLIF(`nickname`, ''''), ''平台管理员''), 1, 0 ',
         'FROM `user` WHERE `phone` = ''admin'' LIMIT 1 ',
         'ON DUPLICATE KEY UPDATE `username` = `username`'),
  'SELECT 1');
PREPARE stmt FROM @seed;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 覆盖检查：表必须存在；有旧管理员时 admin 账号也必须存在。
SET @table_ready = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = 'locallife' AND table_name = 'admin_user'
);
SET @admin_count = (
  SELECT COUNT(*) FROM `admin_user` WHERE `username` = 'admin'
);
SELECT CASE
         WHEN @table_ready = 0 THEN '[028] admin_user table NOT created'
         WHEN @legacy_admin > 0 AND @admin_count = 0 THEN '[028] admin_user ready, but legacy admin copy FAILED'
         WHEN @admin_count > 0 THEN '[028] admin_user ready, admin account present'
         ELSE '[028] admin_user ready, no legacy user.phone=admin, skipped seed'
       END AS result;
