USE locallife;

CREATE TABLE IF NOT EXISTS coupon_detail_index (
  id TINYINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB COMMENT='协调秒杀券发布与布隆快照';

INSERT IGNORE INTO coupon_detail_index (id) VALUES (1);
