package com.locallife.merchant.notification;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * 商户站内通知的存取。表在 {@code ds_default}（不分片），一条 SQL 就是一次点查。
 * <p>
 * 写路径只有 {@link #insertIgnore(MerchantNotification)}：唯一键 {@code uk_ref} 兜底，
 * 重复事件命中时做一次空更新，不产生第二行，也不抛异常打断监听器。
 */
@Mapper
public interface MerchantNotificationMapper extends BaseMapper<MerchantNotification> {

    /**
     * 幂等写入。用 {@code ON DUPLICATE KEY UPDATE id = id} 而不是 {@code INSERT IGNORE}：
     * 和 merchant_order upsert 保持同一种 MySQL 方言，ShardingSphere 5.5 解析更稳；
     * {@code id = id} 是空更新，唯一键命中时只有 auto_increment 会跳号，行内容不变。
     */
    @Insert("INSERT INTO merchant_notification " +
            "(merchant_id, type, title, content, ref_type, ref_id, created_at) " +
            "VALUES (#{merchantId}, #{type}, #{title}, #{content}, #{refType}, #{refId}, CURRENT_TIMESTAMP) " +
            "ON DUPLICATE KEY UPDATE id = id")
    int insertIgnore(MerchantNotification notification);
}
