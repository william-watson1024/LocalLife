package com.locallife.review.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.review.entity.Review;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;

/**
 * 用户评价的存取。表在 {@code ds_default}（不分片），一条 SQL 就是一次点查/分页。
 * <p>
 * AVG 不在这里 ROUND：MySQL 的 ROUND 与 Java 的 {@code HALF_UP} 在边界值上口径不同，
 * 统一在 Java 里 {@code setScale(1, HALF_UP)}，聚合规则只留一处。
 */
@Mapper
public interface ReviewMapper extends BaseMapper<Review> {

    /** 商家可见评价（status=0）的平均分；没有可见评价时返回 null（不是 0）。 */
    @Select("SELECT AVG(rating) FROM review WHERE merchant_id = #{merchantId} AND status = "
            + Review.STATUS_VISIBLE)
    BigDecimal selectAverageRating(@Param("merchantId") Long merchantId);

    /** 商家可见评价（status=0）条数；被隐藏的评价不计入。 */
    @Select("SELECT COUNT(*) FROM review WHERE merchant_id = #{merchantId} AND status = "
            + Review.STATUS_VISIBLE)
    long selectMerchantCount(@Param("merchantId") Long merchantId);
}
