-- 025: 评价隐藏状态 review.status。
--
-- 背景：管理端需要隐藏违规/垃圾评价。隐藏只改状态，不删除数据：
--   status = 0 显示（历史行默认补 0）
--   status = 1 隐藏（C 端商家评价列表/汇总不再统计，商家评分重算时也不参与 AVG）
--
-- review 在默认库 locallife（ds_default），不跟 orders 分片，本迁移无分片变更。
--
-- 可重复执行：先查 information_schema，表存在且列不存在才 ALTER；表不存在直接跳过
-- （建表由 db/init/schema.sql 负责，不在这里补建）。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\025-review-status.sql ll-mysql:/tmp/025.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/025.sql"

SET NAMES utf8mb4;
USE locallife;

SET @review_exists = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = 'locallife' AND table_name = 'review'
);
SET @status_exists = (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = 'locallife' AND table_name = 'review'
    AND column_name = 'status'
);

-- 只有「表存在且列不存在」才执行 ALTER；其余情况执行 SELECT 1（无副作用）。
SET @ddl = IF(@review_exists = 1 AND @status_exists = 0,
  CONCAT('ALTER TABLE `locallife`.`review` ADD COLUMN `status` TINYINT NOT NULL DEFAULT 0 ',
         'COMMENT ''0显示 1隐藏'' AFTER `content`'),
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 覆盖检查：不直接 SELECT review，表不存在时也能正常跑完。
SET @status_final = (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = 'locallife' AND table_name = 'review'
    AND column_name = 'status'
);
SELECT CASE
         WHEN @review_exists = 0 THEN '[025] review table missing, skipped'
         WHEN @status_final = 1 THEN '[025] review.status ready'
         ELSE '[025] review.status NOT applied'
       END AS result;
