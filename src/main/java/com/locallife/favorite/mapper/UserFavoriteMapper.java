package com.locallife.favorite.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.favorite.entity.UserFavorite;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户收藏的存取。表在 {@code ds_default}（不分片），一条 SQL 就是一次点查。
 * <p>
 * 写路径只有 {@link #insertIgnore(UserFavorite)}：唯一键 {@code uk_user_target} 兜底，
 * 重复收藏命中时做一次空更新，不产生第二行，也不抛异常。
 */
@Mapper
public interface UserFavoriteMapper extends BaseMapper<UserFavorite> {

    /**
     * 幂等收藏。{@code ON DUPLICATE KEY UPDATE id = id} 是空更新：唯一键命中时只有
     * auto_increment 会跳号，行内容与 created_at 都保持第一次收藏的时间。
     * <p>
     * created_at 不依赖实体字段：自定义 @Insert 不会被 MetaObjectHandler 填充，
     * 直接交给数据库默认值更稳。
     */
    @Insert("INSERT INTO user_favorite (user_id, target_type, target_id, created_at) " +
            "VALUES (#{userId}, #{targetType}, #{targetId}, CURRENT_TIMESTAMP) " +
            "ON DUPLICATE KEY UPDATE id = id")
    int insertIgnore(UserFavorite favorite);
}
