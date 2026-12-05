-- 029: 平台活动 platform_activity、平台公告 platform_announcement。
--
-- 背景：管理端新增「平台活动」「平台公告」两个运营模块，数据由平台管理员维护、C 端展示：
--   * platform_activity：首页 banner / 运营活动位；status 0草稿 1上线 2下线；
--     C 端只展示 status=1 且当前时间在 [start_at, end_at) 内的记录，空时间视为不限。
--   * platform_announcement：平台公告；status 0草稿 1已发布 2下线；
--     C 端按 published_at DESC 取最新几条，发布时不给全平台用户批量写站内信。
--
-- 平台券（coupon_template.merchant_id IS NULL）不需要 DDL：merchant_id 早已允许 NULL，
-- 本轮只新增管理端接口，复用现有 coupon_template 表。
--
-- 两张表都在默认库 locallife（ds_default），不参与分片；sharding.yaml 的 SINGLE 列表已同步。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS；结尾只做存在性检查，不改任何已有数据。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\029-platform-activity-announcement.sql ll-mysql:/tmp/029.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/029.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `platform_activity` (
  `id`         BIGINT       NOT NULL AUTO_INCREMENT,
  `title`      VARCHAR(64)  NOT NULL,
  `subtitle`   VARCHAR(128) NULL,
  `image_url`  VARCHAR(255) NULL,
  `link_url`   VARCHAR(255) NULL,
  `type`       VARCHAR(16)  NOT NULL DEFAULT 'BANNER' COMMENT 'BANNER/ACTIVITY',
  `sort_no`    INT          NOT NULL DEFAULT 0,
  `status`     TINYINT      NOT NULL DEFAULT 0 COMMENT '0草稿 1上线 2下线',
  `start_at`   DATETIME     NULL,
  `end_at`     DATETIME     NULL,
  `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_sort` (`status`, `sort_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台活动';

CREATE TABLE IF NOT EXISTS `platform_announcement` (
  `id`           BIGINT       NOT NULL AUTO_INCREMENT,
  `title`        VARCHAR(128) NOT NULL,
  `content`      TEXT         NOT NULL,
  `status`       TINYINT      NOT NULL DEFAULT 0 COMMENT '0草稿 1已发布 2下线',
  `published_at` DATETIME     NULL,
  `created_by`   BIGINT       NULL COMMENT 'admin_user.id',
  `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_published` (`status`, `published_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台公告';

-- 覆盖检查：两张表都必须存在，重跑时也只输出结果。
SET @activity_ready = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = 'locallife' AND table_name = 'platform_activity'
);
SET @announcement_ready = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = 'locallife' AND table_name = 'platform_announcement'
);
SELECT CASE
         WHEN @activity_ready = 1 AND @announcement_ready = 1
           THEN '[029] platform_activity + platform_announcement ready'
         WHEN @activity_ready = 0 AND @announcement_ready = 0
           THEN '[029] BOTH tables NOT created'
         WHEN @activity_ready = 0
           THEN '[029] platform_announcement ready, platform_activity FAILED'
         ELSE '[029] platform_activity ready, platform_announcement FAILED'
       END AS result;
