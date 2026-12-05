-- 022: 用户评价 review。
--
-- 背景：订单核销后，用户可以给商家打 1-5 星并写一段文字（不做图片，不做商家回复）。
-- 一单一评由 uk_order 兜底：重复提交撞唯一键，不会产生第二行。
--
-- 表在默认库 locallife（ds_default），跟着 orders 分片反而要在 64 张表里各建一份；
-- 评价是按商家/商品跨用户查的，留在默认库才能一次分页查完。
-- merchant_id / product_id 是提交时的快照，评价落库后不再回 orders 分片取。
-- idx_merchant_created 服务「商家评价列表」，idx_product_created 服务商品维度的按时间查询。
--
-- 可重复执行：CREATE TABLE IF NOT EXISTS；不回填历史订单的评价，也不改 merchant.rating，
-- 商家评分只在新评价写入时按全部评价重算（见 ReviewService）。
--
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\022-user-review.sql ll-mysql:/tmp/022.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/022.sql"

SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `review` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `user_id`     BIGINT       NOT NULL,
  `order_no`    VARCHAR(32)  NOT NULL,
  `merchant_id` BIGINT       NOT NULL,
  `product_id`  BIGINT       NOT NULL,
  `rating`      TINYINT      NOT NULL COMMENT '1-5',
  `content`     VARCHAR(500) NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_no`),
  KEY `idx_merchant_created` (`merchant_id`, `created_at`),
  KEY `idx_product_created` (`product_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户评价';

SELECT CONCAT('[022] review ready, rows=', COUNT(*)) AS result
FROM `review`;
