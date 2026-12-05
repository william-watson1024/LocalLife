-- 020: 用户收藏 user_favorite（商家 + 套餐）。
--
-- 背景：C 端需要收藏商家与套餐，并在列表/详情/收藏页回显心形状态。
-- 表落默认库 locallife（ds_default），不分片：收藏量按用户维度增长，
-- 单表即可支撑；商家/套餐都在默认库，回填信息不需要跨库。
--
-- 唯一键 uk_user_target 同时承担「重复收藏幂等」：接口用
-- INSERT ... ON DUPLICATE KEY UPDATE id = id 写入，重复请求不会产生第二行。
-- idx_target 对应「某商家/套餐被收藏」的反查（当前接口未用，预留给运营统计）。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS；不修改已有表，也不回填历史数据。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\020-user-favorite.sql ll-mysql:/tmp/020.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/020.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `user_favorite` (
  `id`          BIGINT      NOT NULL AUTO_INCREMENT,
  `user_id`     BIGINT      NOT NULL,
  `target_type` VARCHAR(16) NOT NULL COMMENT 'MERCHANT / PRODUCT',
  `target_id`   BIGINT      NOT NULL,
  `created_at`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_target` (`user_id`, `target_type`, `target_id`),
  KEY `idx_target` (`target_type`, `target_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户收藏（商家/套餐）';

SELECT CONCAT('[020] user_favorite ready, rows=', COUNT(*)) AS result
FROM `user_favorite`;
