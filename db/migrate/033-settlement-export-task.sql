-- 033: 结算导出异步任务 settlement_export_task。
--
-- 背景：GET /api/admin/settlements/export 在请求线程里全量查库 + 同步写 Excel，
-- 账单多时会把 Tomcat 线程和连接池一起拖住，前端也只能干等。改成异步：
--   1. 管理员 POST /api/admin/settlements/export-tasks 创建任务，立即拿到 taskNo（status=0）；
--   2. 后台 worker 每 5 秒领一条（0 → 1 条件 UPDATE，多实例不会重复执行）；
--   3. 按 (period_date, id) keyset 分页读库，把每页追加写进同一个 ExcelWriter；
--   4. 成功后 status=2 + row_count + file_name/file_path/finished_at，异常 status=3 + error_message；
--   5. 前端轮询任务状态，status=2 时走 /download 下载。
--
-- 状态机：0 待处理 → 1 处理中 → 2 完成 / 3 失败。
-- 过滤条件在创建时固化，口径与 GET /api/admin/settlements 列表一致：
--   merchant_id（可选）、status_filter（0 待打款 / 1 已打款，可选）、period_date（结算日，可选）。
-- file_path 只在服务端使用（下载时按它回读文件），接口不返回。
--
-- 表在默认库 locallife（ds_default），不参与分片；sharding.yaml 的 SINGLE 列表已同步。
-- 可重复执行：CREATE TABLE IF NOT EXISTS；已存在时不改结构（后续加列要另写迁移）。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\033-settlement-export-task.sql ll-mysql:/tmp/033.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/033.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `settlement_export_task` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `task_no`       VARCHAR(32)  NOT NULL COMMENT '任务号，SE + 雪花 id',
  `admin_id`      BIGINT       NOT NULL COMMENT '创建人 admin_user.id',
  `merchant_id`   BIGINT       NULL COMMENT '过滤：商家 id，NULL 表示全部商家',
  `status_filter` TINYINT      NULL COMMENT '过滤：账单状态 0待打款 1已打款，NULL 表示全部',
  `period_date`   DATE         NULL COMMENT '过滤：结算日，NULL 表示全部日期',
  `status`        TINYINT      NOT NULL DEFAULT 0 COMMENT '0待处理 1处理中 2完成 3失败',
  `file_name`     VARCHAR(255) NULL COMMENT '下载时展示的文件名',
  `file_path`     VARCHAR(500) NULL COMMENT '服务端绝对路径，接口不返回',
  `row_count`     INT          NULL COMMENT '导出行数，成功后写入',
  `error_message` VARCHAR(500) NULL COMMENT '失败原因，应用层截断 500',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `finished_at`   DATETIME     NULL COMMENT '完成/失败时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_no` (`task_no`),
  KEY `idx_status_created` (`status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='结算导出异步任务';

-- 覆盖检查：重跑时只输出结果。
SELECT COUNT(*) AS settlement_export_task_ready
FROM information_schema.tables
WHERE table_schema = 'locallife' AND table_name = 'settlement_export_task';
