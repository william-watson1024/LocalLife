-- 在 036 后执行，保留重试中的历史调拨和接收记录。
USE locallife;
CREATE TABLE IF NOT EXISTS `coupon_stock_transfer` (
  `transfer_id` VARCHAR(64) NOT NULL,
  `template_id` BIGINT NOT NULL,
  `bucket_id` INT NOT NULL,
  `amount` INT NOT NULL,
  `status` VARCHAR(16) NOT NULL,
  `scan_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`bucket_id`,`transfer_id`),
  KEY `idx_transfer_scan` (`bucket_id`,`scan_at`,`transfer_id`),
  KEY `idx_transfer_active` (`template_id`,`status`),
  CHECK (bucket_id IN (0,1) AND amount > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='来源库调拨流水兼发件箱，目标库 RECEIVED 收据';
CREATE TABLE IF NOT EXISTS locallife_0.coupon_stock_transfer LIKE locallife.coupon_stock_transfer;
CREATE TABLE IF NOT EXISTS locallife_1.coupon_stock_transfer LIKE locallife.coupon_stock_transfer;
