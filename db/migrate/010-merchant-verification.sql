-- 010: create the merchant verification read model and backfill it from the ledger.
--
-- Why a read model: 今日核销 is a merchant-dimension query, but the ledger is sharded by
-- user/order. Reading the ledger means broadcasting to 64 shards. This table is organized
-- by merchant_id, so the list becomes one point query that does not grow with shard count.
--
-- Authority stays in order_verification / orders. This table is a derived projection:
-- it only serves display, never "can this voucher be used / refunded" decisions.
-- Rebuild anytime by rerunning the backfill part (idempotent, PK = order_no).

USE locallife;

CREATE TABLE IF NOT EXISTS `merchant_verification` (
  `order_no`      VARCHAR(32)   NOT NULL,
  `merchant_id`   BIGINT        NOT NULL,
  `staff_id`      BIGINT        NOT NULL,
  `verified_at`   DATETIME      NOT NULL,
  `voucher_code`  VARCHAR(12)   NOT NULL,
  `product_title` VARCHAR(64)   NOT NULL,
  `quantity`      INT           NOT NULL,
  `pay_amount`    DECIMAL(10,2) NOT NULL,
  `paid_at`       DATETIME      NULL,
  `synced_at`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`order_no`),
  KEY `idx_merchant_time` (`merchant_id`, `verified_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商家核销读模型';

DROP PROCEDURE IF EXISTS backfill_merchant_verification_v010;
DELIMITER $$
CREATE PROCEDURE backfill_merchant_verification_v010()
BEGIN
  DECLARE done BOOLEAN DEFAULT FALSE;
  DECLARE v_schema VARCHAR(64);
  DECLARE v_table  VARCHAR(64);
  DECLARE v_qt     VARCHAR(160);
  DECLARE v_rows   BIGINT DEFAULT 0;
  DECLARE v_tables INT DEFAULT 0;

  DECLARE cur CURSOR FOR
    SELECT table_schema, table_name
    FROM information_schema.tables
    WHERE (table_schema = 'locallife' AND table_name = 'order_verification')
       OR (table_schema IN ('locallife_0', 'locallife_1')
           AND table_name REGEXP '^order_verification_([0-9]|[12][0-9]|3[01])$')
    ORDER BY table_schema, table_name;
  DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = TRUE;

  OPEN cur;
  loop_tables: LOOP
    FETCH cur INTO v_schema, v_table;
    IF done THEN LEAVE loop_tables; END IF;
    SET v_tables = v_tables + 1;
    SET v_qt = CONCAT('`', v_schema, '`.`', v_table, '`');

    SET @ddl = CONCAT('INSERT INTO locallife.merchant_verification ',
      '(order_no, merchant_id, staff_id, verified_at, voucher_code, product_title, quantity, pay_amount, paid_at) ',
      'SELECT order_no, merchant_id, staff_id, verified_at, voucher_code, product_title, quantity, pay_amount, paid_at FROM ', v_qt,
      ' ON DUPLICATE KEY UPDATE merchant_id = VALUES(merchant_id), staff_id = VALUES(staff_id), ',
      'verified_at = VALUES(verified_at), voucher_code = VALUES(voucher_code), ',
      'product_title = VALUES(product_title), quantity = VALUES(quantity), ',
      'pay_amount = VALUES(pay_amount), paid_at = VALUES(paid_at), synced_at = CURRENT_TIMESTAMP');
    PREPARE st FROM @ddl; EXECUTE st;
    SET v_rows = v_rows + ROW_COUNT();
    DEALLOCATE PREPARE st;
  END LOOP;
  CLOSE cur;

  SELECT CONCAT('[010] backfill done, ledger tables=', v_tables, ', affected rows=', v_rows) AS result;
END$$
DELIMITER ;

CALL backfill_merchant_verification_v010();
DROP PROCEDURE backfill_merchant_verification_v010;
