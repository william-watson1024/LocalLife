USE locallife;

CREATE TABLE IF NOT EXISTS `order_voucher_route` (
  `voucher_code` CHAR(8)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `user_id`      BIGINT      NOT NULL,
  `order_no`     VARCHAR(32) NOT NULL,
  PRIMARY KEY (`voucher_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='核销码全局占位与订单路由';

-- 应用停写时执行。重复运行只跳过完全一致的记录；同码不同单会报唯一键冲突。
DROP PROCEDURE IF EXISTS backfill_order_voucher_routes_v007;
DELIMITER $$
CREATE PROCEDURE backfill_order_voucher_routes_v007()
BEGIN
  DECLARE done BOOLEAN DEFAULT FALSE;
  DECLARE source_table VARCHAR(160);
  DECLARE sources CURSOR FOR
    SELECT CONCAT('`', table_schema, '`.`', table_name, '`')
    FROM information_schema.tables
    WHERE (table_schema = 'locallife' AND table_name = 'orders')
       OR (table_schema IN ('locallife_0', 'locallife_1')
           AND table_name REGEXP '^orders_([0-9]|[12][0-9]|3[01])$')
    ORDER BY table_schema, table_name;
  DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = TRUE;

  OPEN sources;
  read_sources: LOOP
    FETCH sources INTO source_table;
    IF done THEN
      LEAVE read_sources;
    END IF;
    SET @voucher_backfill = CONCAT(
      'INSERT INTO locallife.order_voucher_route (voucher_code, user_id, order_no) ',
      'SELECT o.voucher_code, o.user_id, o.order_no FROM ', source_table, ' o ',
      'WHERE o.voucher_code REGEXP ''^[0-9]{8}$'' AND NOT EXISTS (',
      'SELECT 1 FROM locallife.order_voucher_route r ',
      'WHERE r.voucher_code = CONVERT(o.voucher_code USING ascii) COLLATE ascii_bin ',
      'AND r.order_no = o.order_no AND r.user_id = o.user_id)');
    PREPARE voucher_backfill_stmt FROM @voucher_backfill;
    EXECUTE voucher_backfill_stmt;
    DEALLOCATE PREPARE voucher_backfill_stmt;
  END LOOP;
  CLOSE sources;
END$$
DELIMITER ;
CALL backfill_order_voucher_routes_v007();
DROP PROCEDURE backfill_order_voucher_routes_v007;
