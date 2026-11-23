-- 009: add display snapshot columns and idx_verified_at to order_verification tables.
--
-- Why columns: 今日核销 used to join order_verification with orders. Neither table has
-- a sharding key in WHERE, so ShardingSphere fans the join out to 2048 physical SQLs.
-- Writing the display fields as a snapshot at verification time makes the read path a
-- single-table broadcast (64) and keeps the ledger self-contained.
--
-- Why idx_verified_at: read-model reconciliation scans by verified_at, which cannot use
-- the leftmost prefix of idx_merchant_time(merchant_id, verified_at).
--
-- Idempotent: columns/index are skipped when present; backfill only touches rows with
-- voucher_code IS NULL. DDL cannot be rolled back in MySQL, so stop the backend first.
-- If a ledger row has no matching order (orphan), its snapshot stays NULL and the script
-- aborts before switching to NOT NULL, so it fails loudly instead of storing NULLs.

USE locallife;

DROP PROCEDURE IF EXISTS migrate_order_verification_snapshot_v009;
DELIMITER $$
CREATE PROCEDURE migrate_order_verification_snapshot_v009()
BEGIN
  DECLARE done BOOLEAN DEFAULT FALSE;
  DECLARE v_schema VARCHAR(64);
  DECLARE v_table  VARCHAR(64);
  DECLARE v_orders VARCHAR(64);
  DECLARE v_qt     VARCHAR(160);
  DECLARE v_qo     VARCHAR(160);
  DECLARE v_cnt    INT DEFAULT 0;
  DECLARE v_orphan BIGINT DEFAULT 0;
  DECLARE v_total  INT DEFAULT 0;

  DECLARE cur CURSOR FOR
    SELECT table_schema, table_name
    FROM information_schema.tables
    WHERE (table_schema = 'locallife' AND table_name = 'order_verification')
       OR (table_schema IN ('locallife_0', 'locallife_1')
           AND table_name REGEXP '^order_verification_([0-9]|[12][0-9]|3[01])$')
    ORDER BY table_schema, table_name;
  DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = TRUE;

  -- pass 1: add nullable columns, add index, backfill snapshots, count orphans
  OPEN cur;
  add_loop: LOOP
    FETCH cur INTO v_schema, v_table;
    IF done THEN LEAVE add_loop; END IF;
    SET v_total = v_total + 1;
    SET v_orders = REPLACE(v_table, 'order_verification', 'orders');
    SET v_qt = CONCAT('`', v_schema, '`.`', v_table, '`');
    SET v_qo = CONCAT('`', v_schema, '`.`', v_orders, '`');

    SELECT COUNT(*) INTO v_cnt FROM information_schema.columns
      WHERE table_schema = v_schema AND table_name = v_table AND column_name = 'voucher_code';
    IF v_cnt = 0 THEN
      SET @ddl = CONCAT('ALTER TABLE ', v_qt,
        ' ADD COLUMN `voucher_code`  VARCHAR(12)   NULL AFTER `verified_at`,',
        ' ADD COLUMN `product_title` VARCHAR(64)   NULL AFTER `voucher_code`,',
        ' ADD COLUMN `quantity`      INT           NULL AFTER `product_title`,',
        ' ADD COLUMN `pay_amount`    DECIMAL(10,2) NULL AFTER `quantity`,',
        ' ADD COLUMN `paid_at`       DATETIME      NULL AFTER `pay_amount`');
      PREPARE st FROM @ddl; EXECUTE st; DEALLOCATE PREPARE st;
    END IF;

    SELECT COUNT(*) INTO v_cnt FROM information_schema.statistics
      WHERE table_schema = v_schema AND table_name = v_table AND index_name = 'idx_verified_at';
    IF v_cnt = 0 THEN
      SET @ddl = CONCAT('ALTER TABLE ', v_qt, ' ADD KEY `idx_verified_at` (`verified_at`)');
      PREPARE st FROM @ddl; EXECUTE st; DEALLOCATE PREPARE st;
    END IF;

    -- both tables live in the same physical shard, so this join stays inside one schema
    SET @ddl = CONCAT('UPDATE ', v_qt, ' v JOIN ', v_qo, ' o ON o.order_no = v.order_no SET ',
      'v.voucher_code = o.voucher_code, v.product_title = o.product_title, ',
      'v.quantity = o.quantity, v.pay_amount = o.pay_amount, v.paid_at = o.paid_at ',
      'WHERE v.voucher_code IS NULL');
    PREPARE st FROM @ddl; EXECUTE st; DEALLOCATE PREPARE st;

    SET @ddl = CONCAT('SELECT COUNT(*) INTO @orphan_rows FROM ', v_qt, ' WHERE voucher_code IS NULL');
    PREPARE st FROM @ddl; EXECUTE st; DEALLOCATE PREPARE st;
    IF @orphan_rows > 0 THEN
      SET v_orphan = v_orphan + @orphan_rows;
      SELECT CONCAT('[009] orphan rows ', v_qt, ' = ', @orphan_rows) AS warn;
    END IF;
  END LOOP;
  CLOSE cur;

  IF v_orphan > 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT =
      '[009] verification rows without order snapshot; fix data then rerun';
  END IF;

  -- pass 2: enforce NOT NULL now that no NULL is left
  SET done = FALSE;
  OPEN cur;
  tighten_loop: LOOP
    FETCH cur INTO v_schema, v_table;
    IF done THEN LEAVE tighten_loop; END IF;
    SET v_qt = CONCAT('`', v_schema, '`.`', v_table, '`');
    SELECT COUNT(*) INTO v_cnt FROM information_schema.columns
      WHERE table_schema = v_schema AND table_name = v_table
        AND column_name = 'voucher_code' AND is_nullable = 'YES';
    IF v_cnt > 0 THEN
      SET @ddl = CONCAT('ALTER TABLE ', v_qt,
        ' MODIFY COLUMN `voucher_code`  VARCHAR(12)   NOT NULL,',
        ' MODIFY COLUMN `product_title` VARCHAR(64)   NOT NULL,',
        ' MODIFY COLUMN `quantity`      INT           NOT NULL,',
        ' MODIFY COLUMN `pay_amount`    DECIMAL(10,2) NOT NULL');
      PREPARE st FROM @ddl; EXECUTE st; DEALLOCATE PREPARE st;
    END IF;
  END LOOP;
  CLOSE cur;

  SELECT CONCAT('[009] done, tables=', v_total) AS result;
END$$
DELIMITER ;

CALL migrate_order_verification_snapshot_v009();
DROP PROCEDURE migrate_order_verification_snapshot_v009;
