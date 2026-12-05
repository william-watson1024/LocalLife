package com.locallife.notification;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 用户站内通知的存取。表在 {@code ds_default}（不分片），一条 SQL 就是一次点查。
 * <p>
 * 写路径只有两个幂等插入：唯一键 {@code uk_ref} 兜底，重复事件命中时做一次空更新，
 * 不产生第二行，也不抛异常打断监听器。批量版本给定向发券用：一批最多几百行，
 * 不能每人一次网络往返。
 */
@Mapper
public interface UserNotificationMapper extends BaseMapper<UserNotification> {

    /**
     * 幂等写入。用 {@code ON DUPLICATE KEY UPDATE id = id} 而不是 {@code INSERT IGNORE}：
     * 和 merchant_notification / merchant_order 保持同一种 MySQL 方言，ShardingSphere 5.5
     * 解析更稳；{@code id = id} 是空更新，唯一键命中时只有 auto_increment 会跳号，行内容不变。
     */
    @Insert("INSERT INTO user_notification " +
            "(user_id, type, title, content, ref_type, ref_id, created_at) " +
            "VALUES (#{userId}, #{type}, #{title}, #{content}, #{refType}, #{refId}, CURRENT_TIMESTAMP) " +
            "ON DUPLICATE KEY UPDATE id = id")
    int insertIgnore(UserNotification notification);

    /**
     * 批量幂等写入（定向发券）。调用方负责按固定大小切块，
     * 避免一条 SQL 过长或超过 max_allowed_packet。
     */
    @Insert("<script>INSERT INTO user_notification " +
            "(user_id, type, title, content, ref_type, ref_id, created_at) VALUES " +
            "<foreach collection='list' item='n' separator=','>" +
            "(#{n.userId}, #{n.type}, #{n.title}, #{n.content}, #{n.refType}, #{n.refId}, CURRENT_TIMESTAMP)" +
            "</foreach> ON DUPLICATE KEY UPDATE id = id</script>")
    int insertIgnoreBatch(@Param("list") List<UserNotification> list);
}
