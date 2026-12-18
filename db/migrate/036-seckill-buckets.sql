-- 上线前停止新请求，排空 MQ、pending，再执行。保留既有桶，禁止在线重算历史配额。
USE locallife;
CREATE TABLE IF NOT EXISTS `coupon_stock_bucket` (
  `template_id` BIGINT NOT NULL,
  `bucket_id` INT NOT NULL,
  `total_count` INT NOT NULL,
  `issued_count` INT NOT NULL DEFAULT 0,
  PRIMARY KEY (`template_id`,`bucket_id`),
  CHECK (bucket_id IN (0,1) AND issued_count >= 0 AND issued_count <= total_count)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='秒杀本库配额';
CREATE TABLE IF NOT EXISTS locallife_0.coupon_stock_bucket LIKE locallife.coupon_stock_bucket;
INSERT INTO locallife_0.coupon_stock_bucket(template_id,bucket_id,total_count,issued_count)
SELECT id,0,(total_count + 1) DIV 2,(issued_count + 1) DIV 2
FROM locallife.coupon_template t
WHERE sale_mode=2 AND NOT EXISTS
 (SELECT 1 FROM locallife_0.coupon_stock_bucket b WHERE b.template_id=t.id AND b.bucket_id=0);
CREATE TABLE IF NOT EXISTS locallife_1.coupon_stock_bucket LIKE locallife.coupon_stock_bucket;
INSERT INTO locallife_1.coupon_stock_bucket(template_id,bucket_id,total_count,issued_count)
SELECT id,1,(total_count + 0) DIV 2,(issued_count + 0) DIV 2
FROM locallife.coupon_template t
WHERE sale_mode=2 AND NOT EXISTS
 (SELECT 1 FROM locallife_1.coupon_stock_bucket b WHERE b.template_id=t.id AND b.bucket_id=1);
