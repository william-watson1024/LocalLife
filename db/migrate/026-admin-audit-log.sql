-- 026: 管理端操作审计日志 admin_operation_log。
--
-- 背景：管理端已有独立登录/外壳，但写操作（启停商家、设置佣金、打款、隐藏评价等）
-- 没有留痕。本表只记录管理端「写操作」，用于回答「谁在什么时候动了后台的哪条数据」：
--   * 只记 method/path/query，**不记请求体**：请求体里可能有密码、手机号等隐私；
--   * success = 1 仅当请求没有抛异常且 HTTP 状态 < 400；
--   * error_message 截断 500 字符，query 截断 1000 字符；
--   * 审计写失败只打日志，不影响业务请求。
--
-- 表在默认库 locallife（ds_default），不分片（见 sharding.yaml 的 SINGLE 列表），
-- 查询接口按 created_at DESC、id DESC 分页，idx_created / idx_admin_created 对应两种入口。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS；不改已有表，也不回填历史操作。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\026-admin-audit-log.sql ll-mysql:/tmp/026.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/026.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `admin_operation_log` (
  `id`            BIGINT        NOT NULL AUTO_INCREMENT,
  `admin_id`      BIGINT        NOT NULL COMMENT '操作人 user.id（is_admin = 1）',
  `admin_name`    VARCHAR(64)   NULL COMMENT '操作人展示名快照：昵称 / 脱敏手机号',
  `method`        VARCHAR(8)    NOT NULL COMMENT 'HTTP 方法：POST/PUT/PATCH/DELETE',
  `path`          VARCHAR(255)  NOT NULL COMMENT '请求路径，不含 query string',
  `query`         VARCHAR(1000) NULL COMMENT 'query string，截断 1000；不记录请求体',
  `status_code`   INT           NULL COMMENT '响应 HTTP 状态码',
  `success`       TINYINT       NOT NULL DEFAULT 1 COMMENT '1成功 0失败（异常或状态码>=400）',
  `error_message` VARCHAR(500)  NULL COMMENT '异常信息，截断 500',
  `ip`            VARCHAR(64)   NULL COMMENT '客户端 IP（ClientIpResolver 解析）',
  `created_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_admin_created` (`admin_id`, `created_at`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理端操作审计日志';

SELECT CONCAT('[026] admin_operation_log ready, rows=', COUNT(*)) AS result
FROM `admin_operation_log`;
