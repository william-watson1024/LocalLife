package com.locallife.coupon.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SeckillBucketMapper {
    /** 仅首次创建分配配额，重试不可覆盖已扣库存或已调拨配额。 */
    @Insert("INSERT IGNORE INTO coupon_stock_bucket (template_id,bucket_id,total_count) " +
            "VALUES (#{templateId},#{bucketId},#{quota})")
    int init(@Param("templateId") long templateId, @Param("bucketId") int bucketId, @Param("quota") int quota);

    @Select("SELECT total_count - issued_count FROM coupon_stock_bucket " +
            "WHERE template_id=#{templateId} AND bucket_id=#{bucketId}")
    Long available(@Param("templateId") long templateId, @Param("bucketId") int bucketId);

    @Select("SELECT issued_count FROM coupon_stock_bucket WHERE template_id=#{templateId} AND bucket_id=#{bucketId}")
    Long issued(@Param("templateId") long templateId, @Param("bucketId") int bucketId);

    @Update("UPDATE coupon_stock_bucket SET issued_count=issued_count+#{count} " +
            "WHERE template_id=#{templateId} AND bucket_id=#{bucketId} " +
            "AND #{count}>0 AND issued_count+#{count}<=total_count")
    int deduct(@Param("templateId") long templateId, @Param("bucketId") int bucketId, @Param("count") int count);
}
