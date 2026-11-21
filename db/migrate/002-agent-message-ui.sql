-- 已有数据卷的增量迁移，可重复执行。仅保存订单候选和券卡引用，不存券码。
CREATE TABLE IF NOT EXISTS `agent_message_ui` (
  `message_id` BIGINT NOT NULL,
  `cards_json` MEDIUMTEXT NOT NULL,
  PRIMARY KEY (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 消息卡片引用';
