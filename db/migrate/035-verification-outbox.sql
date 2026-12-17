-- 先执行本脚本再升级服务。分片部署须先初始化分片库。可重复执行，不清空积压。
USE locallife;
CREATE TABLE IF NOT EXISTS `verification_outbox` (
  `order_no` VARCHAR(32) NOT NULL,
  `next_attempt_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`order_no`),
  KEY `idx_due` (`next_attempt_at`, `order_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='待同步商家核销，成功后删除';
CREATE TABLE IF NOT EXISTS locallife_0.verification_outbox LIKE locallife.verification_outbox;
CREATE TABLE IF NOT EXISTS locallife_1.verification_outbox LIKE locallife.verification_outbox;
