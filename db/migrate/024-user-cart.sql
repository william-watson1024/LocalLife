-- 024: 购物车 + 多菜品订单。
--
-- 背景：C 端需要购物车，且同一商家一次可以买多道菜、生成一张多 item 订单。
-- 订单主表继续保留 product_id/product_title/quantity 作为汇总字段（单菜品路径和旧消费方
-- 不受影响），菜品明细写进 items_json；商家订单读模型也复制一份用于详情展示。
--
-- 四部分：
--   1) 默认库 locallife 新建 cart_item（不分片，见 sharding.yaml 的 SINGLE 列表）；
--   2) 默认库遗留单表 orders 补 items_json（历史兼容，保证 migrate-from-single 的 SELECT * 列数一致）；
--   3) 默认库 merchant_order 增加 items_json（商家订单详情展示多菜品）；
--   4) locallife_0 / locallife_1 的 64 张物理订单表 orders_0..orders_31 各增加 items_json。
--
-- 幂等：CREATE TABLE IF NOT EXISTS；ALTER 前查 information_schema.columns，列已存在就跳过。
-- 分片表用存储过程 + 游标 + PREPARE 动态 SQL 遍历，物理表名显式限定为 32 个，
-- 不会误加到 orders_32 之类不存在的表上；过程每次先 DROP 再建，重复执行安全。
--
-- 用法（本迁移跨 locallife / locallife_0 / locallife_1 三个库，不带默认库参数）：
--   docker cp db\migrate\024-user-cart.sql ll-mysql:/tmp/024.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/024.sql"
--
-- 注意：DELIMITER 是 mysql 客户端指令，必须用 mysql 客户端执行本文件，
-- 不要用不支持 DELIMITER 的 JDBC/ORM 迁移器直接整文件执行。

SET NAMES utf8mb4;
USE locallife;

-- 1. 购物车：一行一个商品，uk_user_product 让「同商品累加」可以用 upsert 幂等写入。
--    商品被删除/下架时行仍保留，读取时回退商品信息并标记 status。
CREATE TABLE IF NOT EXISTS `cart_item` (
  `id`          BIGINT   NOT NULL AUTO_INCREMENT,
  `user_id`     BIGINT   NOT NULL,
  `merchant_id` BIGINT   NOT NULL,
  `product_id`  BIGINT   NOT NULL,
  `quantity`    INT      NOT NULL,
  `created_at`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_product` (`user_id`, `product_id`),
  KEY `idx_user_merchant` (`user_id`, `merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户购物车';

-- 2. 旧单库 orders：只用于历史兼容（sharding.yaml 的 SINGLE 明确不把它当业务单表），
--    但 db/sharding/migrate-from-single.sql 用 INSERT ... SELECT * 复制数据，
--    源表少一列会列数不匹配；表存在且缺列时顺手补上，保持单库/分片结构一致。
SET @legacy_orders_exists = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = 'locallife' AND table_name = 'orders'
);
SET @legacy_items_json_exists = (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = 'locallife' AND table_name = 'orders'
    AND column_name = 'items_json'
);
SET @ddl = IF(@legacy_orders_exists = 1 AND @legacy_items_json_exists = 0,
  CONCAT('ALTER TABLE `locallife`.`orders` ADD COLUMN `items_json` MEDIUMTEXT NULL ',
         'COMMENT ''多菜品明细 JSON 数组；旧单为空，按 product_id/quantity 回退'' AFTER `quantity`'),
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3. merchant_order.items_json：表存在且列不存在时才 ALTER；表不存在/列已存在都走 SELECT 1。
SET @merchant_order_exists = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = 'locallife' AND table_name = 'merchant_order'
);
SET @items_json_exists = (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = 'locallife' AND table_name = 'merchant_order'
    AND column_name = 'items_json'
);
SET @ddl = IF(@merchant_order_exists = 1 AND @items_json_exists = 0,
  CONCAT('ALTER TABLE `locallife`.`merchant_order` ADD COLUMN `items_json` MEDIUMTEXT NULL ',
         'COMMENT ''多菜品明细 JSON 数组；核销补偿行可为空，按摘要字段回退'' AFTER `quantity`'),
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 4. 64 张物理订单表。显式列出 orders_0..orders_31，库限定 locallife_0/1。
--    游标只取「表存在且还没有 items_json 列」的，执行过的分片再跑不会重复 ALTER。
DROP PROCEDURE IF EXISTS `add_orders_items_json`;

DELIMITER $$
CREATE PROCEDURE `add_orders_items_json`()
BEGIN
  DECLARE done INT DEFAULT 0;
  DECLARE v_schema VARCHAR(64);
  DECLARE v_table VARCHAR(64);

  DECLARE cur CURSOR FOR
    SELECT t.table_schema, t.table_name
    FROM information_schema.tables t
    WHERE t.table_schema IN ('locallife_0', 'locallife_1')
      AND t.table_type = 'BASE TABLE'
      AND t.table_name IN (
        'orders_0',  'orders_1',  'orders_2',  'orders_3',
        'orders_4',  'orders_5',  'orders_6',  'orders_7',
        'orders_8',  'orders_9',  'orders_10', 'orders_11',
        'orders_12', 'orders_13', 'orders_14', 'orders_15',
        'orders_16', 'orders_17', 'orders_18', 'orders_19',
        'orders_20', 'orders_21', 'orders_22', 'orders_23',
        'orders_24', 'orders_25', 'orders_26', 'orders_27',
        'orders_28', 'orders_29', 'orders_30', 'orders_31'
      )
      AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns c
        WHERE c.table_schema = t.table_schema
          AND c.table_name = t.table_name
          AND c.column_name = 'items_json'
      )
    ORDER BY t.table_schema, CAST(SUBSTRING(t.table_name, 8) AS UNSIGNED);

  DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = 1;

  OPEN cur;
  read_loop: LOOP
    FETCH cur INTO v_schema, v_table;
    IF done = 1 THEN
      LEAVE read_loop;
    END IF;

    SET @ddl = CONCAT('ALTER TABLE `', v_schema, '`.`', v_table,
      '` ADD COLUMN `items_json` MEDIUMTEXT NULL COMMENT ',
      '''多菜品明细 JSON 数组；旧单为空，按 product_id/quantity 回退'' AFTER `quantity`');
    PREPARE stmt FROM @ddl;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END LOOP;
  CLOSE cur;
END$$
DELIMITER ;

CALL `add_orders_items_json`();
DROP PROCEDURE IF EXISTS `add_orders_items_json`;

-- 覆盖检查：目标 64 张表存在时，items_json 列数应等于表数（重复执行后仍为 64/64）。
SET @expected = (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema IN ('locallife_0', 'locallife_1')
    AND table_type = 'BASE TABLE'
    AND table_name IN (
      'orders_0',  'orders_1',  'orders_2',  'orders_3',
      'orders_4',  'orders_5',  'orders_6',  'orders_7',
      'orders_8',  'orders_9',  'orders_10', 'orders_11',
      'orders_12', 'orders_13', 'orders_14', 'orders_15',
      'orders_16', 'orders_17', 'orders_18', 'orders_19',
      'orders_20', 'orders_21', 'orders_22', 'orders_23',
      'orders_24', 'orders_25', 'orders_26', 'orders_27',
      'orders_28', 'orders_29', 'orders_30', 'orders_31'
    )
);
SET @actual = (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema IN ('locallife_0', 'locallife_1')
    AND column_name = 'items_json'
    AND table_name IN (
      'orders_0',  'orders_1',  'orders_2',  'orders_3',
      'orders_4',  'orders_5',  'orders_6',  'orders_7',
      'orders_8',  'orders_9',  'orders_10', 'orders_11',
      'orders_12', 'orders_13', 'orders_14', 'orders_15',
      'orders_16', 'orders_17', 'orders_18', 'orders_19',
      'orders_20', 'orders_21', 'orders_22', 'orders_23',
      'orders_24', 'orders_25', 'orders_26', 'orders_27',
      'orders_28', 'orders_29', 'orders_30', 'orders_31'
    )
);

SELECT CONCAT('[024] cart_item ready, orders.items_json coverage = ',
              @actual, '/', @expected) AS result;
