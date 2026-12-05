package com.locallife.favorite.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户收藏。商家与套餐共用一张表，{@code target_type} 区分目标类型。
 * <p>
 * 表在默认库 {@code ds_default}（不分片）：收藏只按 user_id 点查/分页，
 * 商家与套餐也都在默认库，回填信息不会有跨库查询。
 * <p>
 * 唯一键 {@code uk_user_target(user_id, target_type, target_id)} 承担幂等：
 * 重复收藏走 {@code ON DUPLICATE KEY UPDATE}，不会产生第二行。
 */
@Data
@TableName("user_favorite")
public class UserFavorite {

    public static final String TARGET_MERCHANT = "MERCHANT";
    public static final String TARGET_PRODUCT = "PRODUCT";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** MERCHANT / PRODUCT */
    private String targetType;
    private Long targetId;
    private LocalDateTime createdAt;
}
