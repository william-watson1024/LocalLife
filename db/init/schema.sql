SET NAMES utf8mb4;
USE locallife;

CREATE TABLE IF NOT EXISTS `user` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `phone`         VARCHAR(20)  NOT NULL,
  `nickname`      VARCHAR(16)  NOT NULL DEFAULT '',
  `password_hash` VARCHAR(100) NOT NULL,
  `status`        TINYINT      NOT NULL DEFAULT 0 COMMENT '0正常 1禁用',
  `is_admin`      TINYINT      NOT NULL DEFAULT 0 COMMENT '0普通 1管理员',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_phone` (`phone`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户';

-- 管理端独立账号：与 C 端 user 表完全分离，登录走 /api/admin/auth/login 并签发 type=admin 的 JWT。
-- 旧 user.is_admin 只保留给历史数据，管理端不再读取；迁移 028 会把 phone='admin' 的旧管理员复制过来。
-- role：1 超级管理员（全部权限） 2 运营 3 财务；status：0 正常 1 禁用。
CREATE TABLE IF NOT EXISTS `admin_user` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `username`      VARCHAR(32)  NOT NULL,
  `password_hash` VARCHAR(100) NOT NULL,
  `name`          VARCHAR(32)  NOT NULL,
  `role`          TINYINT      NOT NULL COMMENT '1超级管理员 2运营 3财务',
  `status`        TINYINT      NOT NULL DEFAULT 0 COMMENT '0正常 1禁用',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理端账号';

CREATE TABLE IF NOT EXISTS `merchant` (
  `id`               BIGINT        NOT NULL AUTO_INCREMENT,
  `name`             VARCHAR(64)   NOT NULL,
  `category`         VARCHAR(32)   NOT NULL,
  `address`          VARCHAR(255)  NOT NULL,
  `phone`            VARCHAR(20)   NOT NULL DEFAULT '',
  `business_hours`   VARCHAR(32)   NOT NULL DEFAULT '',
  `latitude`         DECIMAL(10,6) NULL,
  `longitude`        DECIMAL(10,6) NULL,
  `tags`             VARCHAR(128)  NOT NULL DEFAULT '',
  `avg_price`        DECIMAL(10,2) NOT NULL DEFAULT 0,
  `rating`           DECIMAL(2,1)  NOT NULL DEFAULT 5.0,
  `has_private_room` TINYINT       NOT NULL DEFAULT 0,
  `metro_distance_m` INT           NOT NULL DEFAULT 0,
  `spicy_level`      TINYINT       NOT NULL DEFAULT 0,
  `status`           TINYINT       NOT NULL DEFAULT 1 COMMENT '平台账号状态：0停用 1正常',
  `open_status`      TINYINT       NOT NULL DEFAULT 1 COMMENT '开业状态：0待开业 1营业中 2停业',
  `audit_status`     TINYINT       NOT NULL DEFAULT 1 COMMENT '入驻审核：0待审核 1已通过 2已驳回',
  `audit_remark`     VARCHAR(200)  NULL COMMENT '审核备注：驳回时给商家的原因',
  `audit_at`         DATETIME      NULL COMMENT '审核时间',
  `commission_rate`  DECIMAL(5,4)  NULL COMMENT '单店佣金率；NULL 用全局 settlement.commission-rate',
  `created_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_category_status` (`category`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商家';

CREATE TABLE IF NOT EXISTS `merchant_staff` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `merchant_id`   BIGINT       NOT NULL,
  `phone`         VARCHAR(20)  NOT NULL,
  `name`          VARCHAR(32)  NOT NULL DEFAULT '',
  `role`          TINYINT      NOT NULL DEFAULT 1 COMMENT '角色：1店长 2店员',
  `password_hash` VARCHAR(100) NOT NULL,
  `status`        TINYINT      NOT NULL DEFAULT 0 COMMENT '0正常 1禁用',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_phone` (`phone`),
  KEY `idx_merchant` (`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商户员工';

CREATE TABLE IF NOT EXISTS `product` (
  `id`             BIGINT        NOT NULL AUTO_INCREMENT,
  `merchant_id`    BIGINT        NOT NULL,
  `title`          VARCHAR(64)   NOT NULL,
  `description`    VARCHAR(255)  NOT NULL DEFAULT '',
  `original_price` DECIMAL(10,2) NOT NULL,
  `sale_price`     DECIMAL(10,2) NOT NULL,
  `stock`          INT           NOT NULL DEFAULT 0,
  `sold_count`     INT           NOT NULL DEFAULT 0,
  `status`         TINYINT       NOT NULL DEFAULT 1,
  `created_at`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_merchant` (`merchant_id`),
  KEY `idx_status_price` (`status`, `sale_price`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='套餐';

CREATE TABLE IF NOT EXISTS `coupon_template` (
  `id`               BIGINT        NOT NULL AUTO_INCREMENT,
  `merchant_id`      BIGINT        NULL,
  `title`            VARCHAR(64)   NOT NULL,
  `threshold_amount` DECIMAL(10,2) NOT NULL DEFAULT 0,
  `discount_amount`  DECIMAL(10,2) NOT NULL,
  `total_count`      INT           NOT NULL,
  `issued_count`     INT           NOT NULL DEFAULT 0,
  `per_user_limit`   INT           NOT NULL DEFAULT 1,
  `valid_days`       INT           NOT NULL DEFAULT 7,
  `status`           TINYINT       NOT NULL DEFAULT 1,
  `sale_mode`        TINYINT       NOT NULL DEFAULT 1 COMMENT '1普通 2秒杀 3定向',
  `start_at`         DATETIME      NULL COMMENT '秒杀开始时间',
  `end_at`           DATETIME      NULL COMMENT '秒杀结束时间',
  `created_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_flash` (`sale_mode`, `status`, `end_at`),
  KEY `idx_merchant_status` (`merchant_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='券模板';

CREATE TABLE IF NOT EXISTS coupon_detail_index (
  id TINYINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB COMMENT='协调秒杀券发布与布隆快照';

INSERT IGNORE INTO coupon_detail_index (id) VALUES (1);

CREATE TABLE IF NOT EXISTS `user_coupon` (
  `id`               BIGINT        NOT NULL AUTO_INCREMENT,
  `user_id`          BIGINT        NOT NULL,
  `template_id`      BIGINT        NOT NULL,
  `merchant_id`      BIGINT        NULL,
  `threshold_amount` DECIMAL(10,2) NOT NULL,
  `discount_amount`  DECIMAL(10,2) NOT NULL,
  `status`           TINYINT       NOT NULL DEFAULT 0 COMMENT '0未使用 1已锁定 2已使用 3已过期',
  `order_no`         VARCHAR(32)   NULL,
  `task_id`          BIGINT        NULL COMMENT '实际执行发券的任务',
  `root_task_id`     BIGINT        NULL COMMENT '幂等根任务，重试/续传共享',
  `batch_no`         INT           NULL COMMENT '批次号',
  `expire_at`        DATETIME      NOT NULL,
  `created_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `used_at`          DATETIME      NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_root_user` (`root_task_id`, `user_id`),
  KEY `idx_user_template` (`user_id`, `template_id`),
  KEY `idx_status_expire` (`status`, `expire_at`),
  KEY `idx_order_no` (`order_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户券';

CREATE TABLE IF NOT EXISTS `coupon_claim` (
  `id`             BIGINT      NOT NULL AUTO_INCREMENT,
  `claim_id`       VARCHAR(64) NOT NULL COMMENT '领取请求幂等键，canonical 小写',
  `attempt_id`     VARCHAR(64) NULL COMMENT '本次 Redis 预扣 id，用于重复预扣补偿',
  `user_id`        BIGINT      NOT NULL,
  `template_id`    BIGINT      NOT NULL,
  `user_coupon_id` BIGINT      NULL COMMENT '成功时对应的用户券',
  `claim_count`    INT         NOT NULL DEFAULT 1 COMMENT '该用户对这张券的第几次领取',
  `status`         TINYINT     NOT NULL COMMENT '1成功 2失败',
  `fail_reason`    VARCHAR(64) NULL COMMENT 'SOLD_OUT/ENDED/OFF_SHELF/LIMIT_REACHED/TIMEOUT',
  `created_at`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_claim_id` (`claim_id`),
  KEY `idx_user_created` (`user_id`, `created_at`),
  KEY `idx_status_created` (`status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='秒杀领取记录';

CREATE TABLE IF NOT EXISTS `coupon_task` (
  `id`                 BIGINT        NOT NULL,
  `task_no`            VARCHAR(40)   NOT NULL,
  `root_task_id`       BIGINT        NOT NULL COMMENT '根任务；重试/续传共享',
  `parent_task_id`     BIGINT        NULL COMMENT '直接父任务',
  `merchant_id`        BIGINT        NOT NULL,
  `template_id`        BIGINT        NOT NULL,
  `title`              VARCHAR(64)   NOT NULL,
  `source_type`        VARCHAR(16)   NOT NULL DEFAULT 'EXCEL' COMMENT 'EXCEL / FAIL_LIST',
  `source_file`        VARCHAR(128)  NOT NULL COMMENT '存储目录下的文件名',
  `source_total_rows`  INT           NOT NULL DEFAULT 0,
  `start_row`          INT           NOT NULL DEFAULT 1,
  `retry_mode`         VARCHAR(16)   NULL COMMENT 'FAILED_ONLY / CONTINUE / RESUME',
  `resume_from_row`    INT           NULL,
  `resume_from_batch`  INT           NULL,
  `status`             TINYINT       NOT NULL DEFAULT 0 COMMENT '0待执行 1执行中 2已中断 3成功 4部分成功 5失败 6已取消 7解析中',
  `total_count`        INT           NOT NULL DEFAULT 0 COMMENT '本任务范围去重后有效用户数',
  `template_issued_before` INT       NOT NULL DEFAULT 0 COMMENT '创建任务前模板已发数；0 表示本券首次发放',
  `success_count`      INT           NOT NULL DEFAULT 0,
  `failed_count`       INT           NOT NULL DEFAULT 0,
  `duplicate_rows`     INT           NOT NULL DEFAULT 0,
  `invalid_rows`       INT           NOT NULL DEFAULT 0,
  `read_row`           INT           NOT NULL DEFAULT 0 COMMENT '读取 checkpoint，只增不减',
  `error_message`      VARCHAR(255)  NULL,
  `scheduled_at`       DATETIME      NULL,
  `started_at`         DATETIME      NULL,
  `finished_at`        DATETIME      NULL,
  `created_by`         BIGINT        NULL COMMENT '商户员工 id',
  `created_at`         DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`         DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_no` (`task_no`),
  KEY `idx_merchant_created` (`merchant_id`, `created_at`),
  KEY `idx_template_status` (`template_id`, `status`),
  KEY `idx_root` (`root_task_id`),
  KEY `idx_status_scheduled` (`status`, `scheduled_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定向发券任务';

CREATE TABLE IF NOT EXISTS `coupon_task_fail` (
  `id`                  BIGINT       NOT NULL,
  `task_id`             BIGINT       NOT NULL,
  `root_task_id`        BIGINT       NOT NULL,
  `merchant_id`         BIGINT       NOT NULL,
  `batch_no`            INT          NULL,
  `user_id`             BIGINT       NULL,
  `row_no`              INT          NOT NULL,
  `input_value`         VARCHAR(64)  NULL,
  `reason_code`         VARCHAR(32)  NOT NULL,
  `reason`              VARCHAR(128) NOT NULL,
  `attempt_count`       INT          NOT NULL DEFAULT 1,
  `status`              TINYINT      NOT NULL DEFAULT 0 COMMENT '0待处理 1已解决',
  `resolved_by_task_id` BIGINT       NULL,
  `created_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_user` (`task_id`, `user_id`),
  KEY `idx_task_row` (`task_id`, `row_no`, `id`),
  KEY `idx_task_status_row` (`task_id`, `status`, `row_no`, `id`),
  KEY `idx_root` (`root_task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定向发券失败记录';

CREATE TABLE IF NOT EXISTS `coupon_task_batch` (
  `id`             BIGINT      NOT NULL,
  `task_id`        BIGINT      NOT NULL,
  `batch_no`       INT         NOT NULL,
  `from_row`       INT         NOT NULL,
  `to_row`         INT         NOT NULL,
  `user_count`     INT         NOT NULL DEFAULT 0,
  `existing_count` INT         NOT NULL DEFAULT 0 COMMENT '处理前同 root 已发人数',
  `reserved_count` INT         NOT NULL DEFAULT 0,
  `success_count`  INT         NOT NULL DEFAULT 0,
  `released_count` INT         NOT NULL DEFAULT 0,
  `status`         TINYINT     NOT NULL DEFAULT 0 COMMENT '0待处理 1处理中 2完成 3失败 4已放弃',
  `created_at`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_batch` (`task_id`, `batch_no`),
  KEY `idx_task_status` (`task_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定向发券批次台账';

CREATE TABLE IF NOT EXISTS `orders` (
  `id`              BIGINT        NOT NULL AUTO_INCREMENT,
  `order_no`        VARCHAR(32)   NOT NULL,
  `user_id`         BIGINT        NOT NULL,
  `merchant_id`     BIGINT        NOT NULL,
  `product_id`      BIGINT        NOT NULL,
  `product_title`   VARCHAR(64)   NOT NULL,
  `quantity`        INT           NOT NULL DEFAULT 1,
  `items_json`      MEDIUMTEXT    NULL COMMENT '多菜品明细 JSON 数组；旧单为空，按 product_id/quantity 回退',
  `original_amount` DECIMAL(10,2) NOT NULL,
  `discount_amount` DECIMAL(10,2) NOT NULL DEFAULT 0,
  `pay_amount`      DECIMAL(10,2) NOT NULL,
  `user_coupon_id`  BIGINT        NULL,
  `request_id`      VARCHAR(64)   NULL COMMENT '下单幂等键，canonical 小写，用户内唯一',
  `voucher_code`    VARCHAR(12)   NULL COMMENT '8 位核销券码，支付成功后生成',
  `status`          TINYINT       NOT NULL DEFAULT 10 COMMENT '10待支付 20已支付 30已取消 40已超时关闭 50异常 60已核销 70退款中 80已退款',
  `pay_deadline`    DATETIME      NOT NULL,
  `paid_at`         DATETIME      NULL,
  `verified_at`     DATETIME      NULL COMMENT '核销时间',
  `closed_at`       DATETIME      NULL,
  `created_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_no` (`order_no`),
  UNIQUE KEY `uk_user_request` (`user_id`, `request_id`),
  UNIQUE KEY `uk_voucher_code` (`voucher_code`),
  KEY `idx_user_created` (`user_id`, `created_at`),
  KEY `idx_status_deadline` (`status`, `pay_deadline`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单';

-- 核销记录：一单一条。uk_order 是核销幂等的关键，重复请求只会撞唯一键。
CREATE TABLE IF NOT EXISTS `order_voucher_route` (
  `voucher_code` CHAR(8)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `user_id`      BIGINT      NOT NULL,
  `order_no`     VARCHAR(32) NOT NULL,
  PRIMARY KEY (`voucher_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='核销码全局占位与订单路由';

-- 展示字段是核销时的快照：核销记录不随商品改名/改价变化，也省掉读路径回表 join orders。
CREATE TABLE IF NOT EXISTS `order_verification` (
  `id`            BIGINT        NOT NULL AUTO_INCREMENT,
  `order_no`      VARCHAR(32)   NOT NULL,
  `merchant_id`   BIGINT        NOT NULL,
  `staff_id`      BIGINT        NOT NULL,
  `verified_at`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `voucher_code`  VARCHAR(12)   NOT NULL COMMENT '核销时的券码快照',
  `product_title` VARCHAR(64)   NOT NULL COMMENT '核销时的套餐名快照',
  `quantity`      INT           NOT NULL COMMENT '核销时的数量快照',
  `pay_amount`    DECIMAL(10,2) NOT NULL COMMENT '核销时的实付金额快照',
  `paid_at`       DATETIME      NULL COMMENT '支付时间快照，历史上未支付成功的记录为 NULL',
  `created_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_no`),
  KEY `idx_merchant_time` (`merchant_id`, `verified_at`),
  KEY `idx_verified_at` (`verified_at`) COMMENT '读模型对账按时间扫用'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='核销记录';

CREATE TABLE IF NOT EXISTS `verification_outbox` (
  `order_no` VARCHAR(32) NOT NULL,
  `next_attempt_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`order_no`),
  KEY `idx_due` (`next_attempt_at`, `order_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='待同步商家核销，成功后删除';

-- 商家核销读模型：按 merchant_id 组织的展示副本，只读不判定。
-- 主键就是订单号（一单一条核销），所以重复同步天然幂等。
-- 数据可以从 order_verification 全量重建，丢了不影响核销本身。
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
  KEY `idx_merchant_time` (`merchant_id`, `verified_at`),
  KEY `idx_verified_at` (`verified_at`) COMMENT '看板按 DATE(verified_at) 做全局区间/分组，迁移 032'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商家核销读模型';

-- 商家订单/售后读模型：按 merchant_id 组织的订单展示副本，只读不判定。
-- 主键就是订单号（一单一条），重复支付回调/重复核销/重复补偿都走 upsert。
-- user_id、金额、下单时间允许为空：核销补偿只拿得到核销快照。
CREATE TABLE IF NOT EXISTS `merchant_order` (
  `order_no`        VARCHAR(32)   NOT NULL,
  `merchant_id`     BIGINT        NOT NULL,
  `user_id`         BIGINT        NULL,
  `product_title`   VARCHAR(64)   NOT NULL,
  `quantity`        INT           NOT NULL,
  `items_json`      MEDIUMTEXT    NULL COMMENT '多菜品明细 JSON 数组；核销补偿行可为空，按摘要字段回退',
  `original_amount` DECIMAL(10,2) NULL,
  `discount_amount` DECIMAL(10,2) NULL,
  `pay_amount`      DECIMAL(10,2) NOT NULL,
  `order_status`    TINYINT       NOT NULL COMMENT '10待支付 20已支付 30已取消 40已超时 50异常 60已核销 70退款中 80已退款',
  `refund_status`   TINYINT       NULL COMMENT '0待退款 1已退款 2退款失败 3退款中 4需人工 5已人工处理',
  `refund_reason`   VARCHAR(32)   NULL COMMENT 'USER_CANCEL / DUPLICATE_PAY / ORDER_CLOSED',
  `created_at`      DATETIME      NULL,
  `paid_at`         DATETIME      NULL,
  `verified_at`     DATETIME      NULL,
  `refunded_at`     DATETIME      NULL,
  `synced_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`order_no`),
  KEY `idx_merchant_paid` (`merchant_id`, `paid_at`),
  KEY `idx_merchant_status` (`merchant_id`, `order_status`),
  KEY `idx_merchant_refund` (`merchant_id`, `refund_status`),
  KEY `idx_paid_at` (`paid_at`) COMMENT '看板按 paid_at 全局区间/分组，迁移 032',
  KEY `idx_refunded_at` (`refunded_at`) COMMENT '看板退款趋势按 refunded_at 全局区间，迁移 032'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商家订单售后读模型';

-- 管理端全状态订单索引：按 order_no 一单一条，覆盖 10 待支付 … 80 已退款。
-- 与 merchant_order 的区别：这里连待支付/取消/超时的订单也有行，管理端不再只能看到已支付后的订单。
-- 派生数据，权威仍是 orders 分片与 payment_refund；写入由下单/关单/支付/核销/退款事件提交后 upsert。
-- 历史待支付/取消/超时订单由 db/migrate/030-admin-order-index.sql 说明：无索引、不回填。
CREATE TABLE IF NOT EXISTS `admin_order_index` (
  `order_no`      VARCHAR(32)   NOT NULL,
  `user_id`       BIGINT        NULL,
  `merchant_id`   BIGINT        NOT NULL,
  `product_title` VARCHAR(64)   NOT NULL,
  `quantity`      INT           NOT NULL,
  `pay_amount`    DECIMAL(10,2) NOT NULL,
  `order_status`  TINYINT       NOT NULL COMMENT '10待支付 20已支付 30已取消 40已超时 50异常 60已核销 70退款中 80已退款',
  `refund_status` TINYINT       NULL COMMENT '0待退款 1已退款 2退款失败 3退款中 4需人工 5已人工处理',
  `refund_reason` VARCHAR(32)   NULL COMMENT 'USER_CANCEL / DUPLICATE_PAY / ORDER_CLOSED',
  `items_json`    MEDIUMTEXT    NULL COMMENT '多菜品明细 JSON；为空时按摘要字段回退',
  `created_at`    DATETIME      NULL,
  `paid_at`       DATETIME      NULL,
  `verified_at`   DATETIME      NULL,
  `closed_at`     DATETIME      NULL,
  `refunded_at`   DATETIME      NULL,
  `updated_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`order_no`),
  KEY `idx_status_created` (`order_status`, `created_at`),
  KEY `idx_merchant_paid` (`merchant_id`, `paid_at`),
  KEY `idx_user_created` (`user_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理端全状态订单索引';

-- 商家结算账单：按核销日把一个商家当天的已核销订单归集成一条。
-- 只记账，不做真实分账/打款；(merchant_id, period_date) 唯一，重跑不覆盖已生成的账单。
CREATE TABLE IF NOT EXISTS `merchant_settlement` (
  `id`                BIGINT        NOT NULL AUTO_INCREMENT,
  `merchant_id`       BIGINT        NOT NULL,
  `period_date`       DATE          NOT NULL COMMENT '结算日（按核销日期归集）',
  `order_count`       INT           NOT NULL,
  `gross_amount`      DECIMAL(10,2) NOT NULL,
  `commission_rate`   DECIMAL(5,4)  NOT NULL,
  `commission_amount` DECIMAL(10,2) NOT NULL,
  `net_amount`        DECIMAL(10,2) NOT NULL,
  `status`            TINYINT       NOT NULL DEFAULT 0 COMMENT '0待打款 1已打款',
  `paid_at`           DATETIME      NULL,
  `created_at`        DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`        DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_merchant_period` (`merchant_id`, `period_date`),
  KEY `idx_status_period` (`status`, `period_date`),
  KEY `idx_period_date` (`period_date`) COMMENT '结算列表/导出按结算日过滤，迁移 032'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商家结算账单';

-- 商户站内通知：支付/退款/发券/核销异常等事件的旁路消息，只写默认库。
-- uk_ref 保证重复支付回调、重复事件不会重复通知；idx_unread 服务未读数与未读列表。
CREATE TABLE IF NOT EXISTS `merchant_notification` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `merchant_id` BIGINT       NOT NULL,
  `type`        VARCHAR(32)  NOT NULL COMMENT 'ORDER_PAID / REFUND_APPLIED / REFUND_SETTLED / REFUND_MANUAL_DONE / COUPON_TASK_DONE / COUPON_TASK_FAILED / VERIFY_CONFLICT',
  `title`       VARCHAR(64)  NOT NULL,
  `content`     VARCHAR(255) NOT NULL,
  `ref_type`    VARCHAR(16)  NULL COMMENT 'ORDER / REFUND / COUPON_TASK / VERIFY',
  `ref_id`      VARCHAR(64)  NULL,
  `read_at`     DATETIME     NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ref` (`merchant_id`, `type`, `ref_type`, `ref_id`),
  KEY `idx_unread` (`merchant_id`, `read_at`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商户站内通知';

-- 用户收藏：商家/套餐共用一张表，target_type 区分。
-- uk_user_target 让重复收藏幂等，idx_target 预留按目标反查。
CREATE TABLE IF NOT EXISTS `user_favorite` (
  `id`          BIGINT      NOT NULL AUTO_INCREMENT,
  `user_id`     BIGINT      NOT NULL,
  `target_type` VARCHAR(16) NOT NULL COMMENT 'MERCHANT / PRODUCT',
  `target_id`   BIGINT      NOT NULL,
  `created_at`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_target` (`user_id`, `target_type`, `target_id`),
  KEY `idx_target` (`target_type`, `target_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户收藏（商家/套餐）';

-- 购物车：一行一个商品，uk_user_product 让「同商品累加」可以用 upsert 保证幂等。
-- 表在默认库，不跟着 orders 分片；user_id/merchant_id 索引服务按商家分组读取。
-- 商品被删除/下架时行仍保留，读取时回退展示并标记 status，由用户决定删除或结算失败。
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

-- 用户售后原因：只保存用户在退款弹窗里填写的原因，退款状态仍以 payment_refund 为准。
-- 表在默认库，不跟着 orders 分片；uk_order 保证一单一条，重复事件按 upsert 覆盖原因。
-- 不给 payment_refund 加列，也不改 64 张分片表。
CREATE TABLE IF NOT EXISTS `order_after_sale` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `order_no`    VARCHAR(32)  NOT NULL,
  `user_id`     BIGINT       NOT NULL,
  `merchant_id` BIGINT       NOT NULL,
  `refund_id`   BIGINT       NULL COMMENT 'payment_refund.id，退款申请成功后回填',
  `reason_code` VARCHAR(32)  NOT NULL COMMENT 'NOT_WANT / PLAN_CHANGED / WRONG_PURCHASE / OTHER',
  `reason_text` VARCHAR(255) NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_no`),
  KEY `idx_user_created` (`user_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户售后原因';

-- 用户评价：核销后的订单可以给商家打 1-5 星并写一段文字，一单一评。
-- 表在默认库，不跟着 orders 分片；merchant_id / product_id 是提交时的快照。
-- uk_order 保证一单一条；两个时间索引分别服务商家维度与商品维度的按时间分页。
-- status 由管理端隐藏评价使用（0显示 1隐藏），隐藏不删除数据，C 端列表/评分只统计 0。
CREATE TABLE IF NOT EXISTS `review` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `user_id`     BIGINT       NOT NULL,
  `order_no`    VARCHAR(32)  NOT NULL,
  `merchant_id` BIGINT       NOT NULL,
  `product_id`  BIGINT       NOT NULL,
  `rating`      TINYINT      NOT NULL COMMENT '1-5',
  `content`     VARCHAR(500) NULL,
  `status`      TINYINT      NOT NULL DEFAULT 0 COMMENT '0显示 1隐藏',
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_no`),
  KEY `idx_merchant_created` (`merchant_id`, `created_at`),
  KEY `idx_product_created` (`product_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户评价';

-- 用户站内通知：支付/核销/退款/券到账等事件的旁路消息，只写默认库。
-- uk_ref 保证重复支付回调、重复退款结算、重复发券不会重复通知；
-- idx_unread 服务未读数与未读列表。
CREATE TABLE IF NOT EXISTS `user_notification` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `user_id`     BIGINT       NOT NULL,
  `type`        VARCHAR(32)  NOT NULL COMMENT 'COUPON_RECEIVED / ORDER_PAID / ORDER_VERIFIED / REFUND_APPLIED / REFUND_SETTLED',
  `title`       VARCHAR(64)  NOT NULL,
  `content`     VARCHAR(255) NOT NULL,
  `ref_type`    VARCHAR(16)  NULL COMMENT 'COUPON / ORDER / REFUND',
  `ref_id`      VARCHAR(64)  NULL,
  `read_at`     DATETIME     NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ref` (`user_id`, `type`, `ref_type`, `ref_id`),
  KEY `idx_unread` (`user_id`, `read_at`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户站内通知';

CREATE TABLE IF NOT EXISTS `payment_record` (
  `id`               BIGINT        NOT NULL AUTO_INCREMENT,
  `order_no`         VARCHAR(32)   NOT NULL,
  `channel`          VARCHAR(16)   NOT NULL DEFAULT 'MOCK',
  `channel_trade_no` VARCHAR(64)   COLLATE utf8mb4_bin NOT NULL COMMENT '外部渠道单号，保留大小写',
  `amount`           DECIMAL(10,2) NOT NULL,
  `status`           TINYINT       NOT NULL DEFAULT 1,
  `created_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_channel_trade` (`channel`, `channel_trade_no`),
  KEY `idx_order_no` (`order_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付流水';

-- 退款单：系统原因（关单到账 / 重复支付）或用户主动申请。
-- uk_payment 保证一笔流水只能生成一条退款单，回调重试不会退两次。
CREATE TABLE IF NOT EXISTS `payment_refund` (
  `id`          BIGINT        NOT NULL AUTO_INCREMENT,
  `order_no`    VARCHAR(32)   NOT NULL,
  `payment_id`  BIGINT        NOT NULL COMMENT '对应 payment_record.id',
  `channel`     VARCHAR(16)   NOT NULL,
  `amount`      DECIMAL(10,2) NOT NULL,
  `reason`      VARCHAR(32)   NOT NULL COMMENT 'ORDER_CLOSED / DUPLICATE_PAY / USER_CANCEL',
  `status`      TINYINT       NOT NULL DEFAULT 0 COMMENT '0待退款 1已退款 2退款失败 3退款中 4需人工 5已人工处理',
  `retry_count` INT           NOT NULL DEFAULT 0 COMMENT '已尝试发起退款的次数',
  `query_count` INT           NOT NULL DEFAULT 0 COMMENT '已查询退款结果的次数',
  `settle_fail_count` INT     NOT NULL DEFAULT 0 COMMENT '本地结算连续失败次数',
  `next_check_at` DATETIME    NULL                COMMENT '下次允许查询的时间（退避用）',
  `last_error`  VARCHAR(255)  NULL                COMMENT '最近一次失败原因',
  `refunded_at` DATETIME      NULL                COMMENT '退款成功时间',
  `created_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_payment` (`payment_id`),
  KEY `idx_status_created` (`status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退款单';

-- 对账差异：只记录，不自动修。同一天同一个单同一类差异只记一条。
CREATE TABLE IF NOT EXISTS `recon_diff` (
  `id`               BIGINT        NOT NULL AUTO_INCREMENT,
  `bill_date`        DATE          NOT NULL COMMENT '账单日期（渠道口径）',
  `channel`          VARCHAR(16)   NOT NULL,
  `order_no`         VARCHAR(32)   NULL,
  `channel_trade_no` VARCHAR(64)   COLLATE utf8mb4_bin NULL,
  `type`             VARCHAR(24)   NOT NULL COMMENT 'CHANNEL_ONLY / LOCAL_ONLY / AMOUNT_MISMATCH / STATUS_MISMATCH',
  `local_amount`     DECIMAL(10,2) NULL,
  `channel_amount`   DECIMAL(10,2) NULL,
  `detail`           VARCHAR(500)  NULL,
  `status`           TINYINT       NOT NULL DEFAULT 0 COMMENT '0待处理 1已处理 2已忽略',
  `created_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_diff` (`bill_date`, `channel`, `order_no`, `type`),
  KEY `idx_status_created` (`status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='对账差异';

-- 对账摘要：回答「昨天对账跑了没有」
CREATE TABLE IF NOT EXISTS `recon_task` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `bill_date`     DATE         NOT NULL,
  `channel`       VARCHAR(16)  NOT NULL,
  `channel_count` INT          NOT NULL DEFAULT 0,
  `local_count`   INT          NOT NULL DEFAULT 0,
  `diff_count`    INT          NOT NULL DEFAULT 0,
  `status`        TINYINT      NOT NULL DEFAULT 0 COMMENT '0运行中 1成功 2失败',
  `message`       VARCHAR(500) NULL,
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_bill` (`bill_date`, `channel`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='对账记录';

-- Agent 会话：只按用户隔离，不参与业务数据。
-- 标题取首条用户消息的前 30 个字，用于会话列表展示。
CREATE TABLE IF NOT EXISTS `agent_conversation` (
  `id`         BIGINT       NOT NULL AUTO_INCREMENT,
  `user_id`    BIGINT       NOT NULL,
  `title`      VARCHAR(128) NOT NULL DEFAULT '',
  `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_updated` (`user_id`, `updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 会话';

-- Agent 消息：user / assistant / tool 三种角色都落这一张表。
-- tool_calls 存模型返回的原始 JSON 字符串，6B 执行工具时按它还原；当前版本不产生工具事件。
CREATE TABLE IF NOT EXISTS `agent_message` (
  `id`                BIGINT      NOT NULL AUTO_INCREMENT,
  `conversation_id`   BIGINT      NOT NULL,
  `role`              VARCHAR(16) NOT NULL,
  `content`           MEDIUMTEXT  NULL,
  `tool_calls`        MEDIUMTEXT  NULL,
  `tool_call_id`      VARCHAR(64) NULL,
  `prompt_tokens`     INT         NOT NULL DEFAULT 0,
  `completion_tokens` INT         NOT NULL DEFAULT 0,
  `created_at`        DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_conversation_id` (`conversation_id`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 消息';

-- 聊天订单候选/券卡引用随 assistant 消息一同提交。只存订单号与候选摘要，不存券码。
CREATE TABLE IF NOT EXISTS `agent_message_ui` (
  `message_id` BIGINT NOT NULL,
  `cards_json` MEDIUMTEXT NOT NULL,
  PRIMARY KEY (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 消息卡片引用';

-- Agent 生成锁：数据库行锁，不依赖 Redis。
-- 新会话在同一个事务里写 conversation + lock + user，提交后才对列表可见，因此不会出现
-- 「会话已能查到、但第一轮还没上锁」的窗口。进程崩溃时 expires_at 到期后可被接管。
CREATE TABLE IF NOT EXISTS `agent_conversation_lock` (
  `conversation_id` BIGINT      NOT NULL,
  `token`           VARCHAR(64) NOT NULL,
  `expires_at`      DATETIME    NOT NULL,
  PRIMARY KEY (`conversation_id`),
  KEY `idx_expires` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 会话生成锁';

-- Agent 待确认动作：prepare_order 只写这张表，用户点击确认后才真正下单。
-- payload_json / quote_json / summary_json 只存白名单字段，不存券码、token、手机号。
-- status 状态机：PENDING → CONFIRMING → EXECUTED / FAILED；PENDING/FAILED → CANCELLED；
-- 过期后 PENDING/FAILED/CONFIRMING → EXPIRED。确认认领必须用条件 UPDATE，不能先查后改。
CREATE TABLE IF NOT EXISTS `agent_pending_action` (
  `id`              VARCHAR(36)  NOT NULL COMMENT '动作 id，UUID，同时作为下单 requestId',
  `conversation_id` BIGINT       NOT NULL,
  `user_id`         BIGINT       NOT NULL,
  `action_type`     VARCHAR(32)  NOT NULL COMMENT '首期只有 CREATE_ORDER',
  `payload_json`    TEXT         NOT NULL COMMENT 'productId / quantity / userCouponId',
  `quote_json`      TEXT         NOT NULL COMMENT 'prepare 时的报价快照',
  `summary_json`    TEXT         NOT NULL COMMENT '给 UI 的摘要，不含券码/token/手机号',
  `status`          VARCHAR(16)  NOT NULL COMMENT 'PENDING/CONFIRMING/EXECUTED/FAILED/EXPIRED/CANCELLED',
  `expires_at`      DATETIME     NOT NULL,
  `result_json`     TEXT         NULL COMMENT 'orderNo / payUrl',
  `error_message`   VARCHAR(255) NULL,
  `trace_id`        VARCHAR(64)  NOT NULL DEFAULT '',
  `created_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `executed_at`     DATETIME     NULL,
  PRIMARY KEY (`id`),
  KEY `idx_user_created` (`user_id`, `created_at`),
  KEY `idx_conversation_status` (`conversation_id`, `status`),
  KEY `idx_status_expires` (`status`, `expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 待确认动作';

-- 管理端操作审计日志：只记写操作（POST/PUT/PATCH/DELETE），不记录请求体。
-- 表在默认库 locallife（ds_default），不跟着订单分片；两条索引分别服务「按管理员倒序」和「全局倒序」。
-- success = 1 仅当请求没有抛异常、HTTP 状态 < 400 且业务码为 0；query / error_message 由应用层截断。
CREATE TABLE IF NOT EXISTS `admin_operation_log` (
  `id`            BIGINT        NOT NULL AUTO_INCREMENT,
  `admin_id`      BIGINT        NOT NULL COMMENT '操作人 admin_user.id',
  `admin_name`    VARCHAR(64)   NULL COMMENT '操作人展示名快照：admin_user.name / username',
  `method`        VARCHAR(8)    NOT NULL COMMENT 'HTTP 方法：POST/PUT/PATCH/DELETE',
  `path`          VARCHAR(255)  NOT NULL COMMENT '请求路径，不含 query string',
  `query`         VARCHAR(1000) NULL COMMENT 'query string，截断 1000；不记录请求体',
  `status_code`   INT           NULL COMMENT '响应 HTTP 状态码',
  `success`       TINYINT       NOT NULL DEFAULT 1 COMMENT '1成功 0失败（异常或状态码>=400）',
  `error_message` VARCHAR(500)  NULL COMMENT '异常信息，截断 500',
  `ip`            VARCHAR(64)   NULL COMMENT '客户端 IP（ClientIpResolver 解析）',
  `created_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_admin_created` (`admin_id`, `created_at`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理端操作审计日志';

-- 平台活动：首页 banner / 运营活动位，平台运营维护；表在默认库 locallife（ds_default），不分片。
-- status：0 草稿 1 上线 2 下线；C 端只展示 status=1 且当前时间在 [start_at, end_at) 内的记录。
-- 已有库由 db/migrate/029-platform-activity-announcement.sql 建表。
CREATE TABLE IF NOT EXISTS `platform_activity` (
  `id`         BIGINT       NOT NULL AUTO_INCREMENT,
  `title`      VARCHAR(64)  NOT NULL,
  `subtitle`   VARCHAR(128) NULL,
  `image_url`  VARCHAR(255) NULL,
  `link_url`   VARCHAR(255) NULL,
  `type`       VARCHAR(16)  NOT NULL DEFAULT 'BANNER' COMMENT 'BANNER/ACTIVITY',
  `sort_no`    INT          NOT NULL DEFAULT 0,
  `status`     TINYINT      NOT NULL DEFAULT 0 COMMENT '0草稿 1上线 2下线',
  `start_at`   DATETIME     NULL,
  `end_at`     DATETIME     NULL,
  `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_sort` (`status`, `sort_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台活动';

-- 平台公告：发布后 C 端展示；表在默认库 locallife（ds_default），不分片。
-- status：0 草稿 1 已发布 2 下线；published_at 首次发布时写入，重复发布保留首次时间，下线不清空。
-- 发布不群发站内信，避免给全平台用户批量写 user_notification。
CREATE TABLE IF NOT EXISTS `platform_announcement` (
  `id`           BIGINT       NOT NULL AUTO_INCREMENT,
  `title`        VARCHAR(128) NOT NULL,
  `content`      TEXT         NOT NULL,
  `status`       TINYINT      NOT NULL DEFAULT 0 COMMENT '0草稿 1已发布 2下线',
  `published_at` DATETIME     NULL,
  `created_by`   BIGINT       NULL COMMENT 'admin_user.id',
  `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_published` (`status`, `published_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台公告';

-- 售后工单：用户提交售后问题（退款/其他），管理端处理、回复、关闭；和退款单是两件事。
-- 表在默认库 locallife（ds_default），不跟着 orders 分片；平台按状态/关键词跨用户查询。
-- status：0 待处理 1 处理中 2 已解决 3 已关闭；同一订单同一时间只允许一条 0/1 工单。
-- 已有库由 db/migrate/031-after-sale-ticket.sql 建表。
CREATE TABLE IF NOT EXISTS `after_sale_ticket` (
  `id`          BIGINT        NOT NULL AUTO_INCREMENT,
  `ticket_no`   VARCHAR(32)   NOT NULL,
  `user_id`     BIGINT        NOT NULL,
  `order_no`    VARCHAR(32)   NOT NULL,
  `merchant_id` BIGINT        NOT NULL,
  `type`        VARCHAR(16)   NOT NULL COMMENT 'REFUND/OTHER',
  `reason`      VARCHAR(500)  NOT NULL,
  `status`      TINYINT       NOT NULL DEFAULT 0 COMMENT '0待处理 1处理中 2已解决 3已关闭',
  `admin_id`    BIGINT        NULL COMMENT 'admin_user.id，最近一次处理人',
  `admin_reply` VARCHAR(1000) NULL,
  `created_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_no` (`ticket_no`),
  KEY `idx_user_created` (`user_id`, `created_at`),
  KEY `idx_status_created` (`status`, `created_at`),
  KEY `idx_order` (`order_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='售后工单';

-- 结算导出异步任务：接口只创建任务，后台 worker 分页读库、流式写 xlsx，完成后前端下载。
-- 状态机：0待处理 → 1处理中 → 2完成 / 3失败；领取与完成都用带前置状态的条件 UPDATE，
-- 多实例并发时只有一个能把同一条任务推进到「处理中」。
-- 表在默认库 locallife（ds_default），不参与分片；file_path 只在服务端使用，接口不返回。
-- 已有库由 db/migrate/033-settlement-export-task.sql 建表。
CREATE TABLE IF NOT EXISTS `settlement_export_task` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `task_no`       VARCHAR(32)  NOT NULL COMMENT '任务号，SE + 雪花 id',
  `admin_id`      BIGINT       NOT NULL COMMENT '创建人 admin_user.id',
  `merchant_id`   BIGINT       NULL COMMENT '过滤：商家 id，NULL 表示全部商家',
  `status_filter` TINYINT      NULL COMMENT '过滤：账单状态 0待打款 1已打款，NULL 表示全部',
  `period_date`   DATE         NULL COMMENT '过滤：结算日，NULL 表示全部日期',
  `status`        TINYINT      NOT NULL DEFAULT 0 COMMENT '0待处理 1处理中 2完成 3失败',
  `file_name`     VARCHAR(255) NULL COMMENT '下载时展示的文件名',
  `file_path`     VARCHAR(500) NULL COMMENT '服务端绝对路径，接口不返回',
  `row_count`     INT          NULL COMMENT '导出行数，成功后写入',
  `error_message` VARCHAR(500) NULL COMMENT '失败原因，应用层截断 500',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `finished_at`   DATETIME     NULL COMMENT '完成/失败时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_no` (`task_no`),
  KEY `idx_status_created` (`status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='结算导出异步任务';

CREATE TABLE IF NOT EXISTS `coupon_stock_bucket` (
  `template_id` BIGINT NOT NULL,
  `bucket_id` INT NOT NULL,
  `total_count` INT NOT NULL,
  `issued_count` INT NOT NULL DEFAULT 0,
  PRIMARY KEY (`template_id`,`bucket_id`),
  CHECK (bucket_id IN (0,1) AND issued_count >= 0 AND issued_count <= total_count)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='秒杀本库配额';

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
