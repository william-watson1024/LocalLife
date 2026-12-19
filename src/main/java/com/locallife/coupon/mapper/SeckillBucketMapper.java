package com.locallife.coupon.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SeckillBucketMapper {
    @Select("SELECT id FROM coupon_template WHERE sale_mode=2 AND id>#{after} " +
            "AND issued_count<total_count ORDER BY id LIMIT 100")
    java.util.List<Long> templateIds(@Param("after") long after);

    // 展示投影单调推进，多实例轮询不能让旧快照覆盖新数量。
    @Update("UPDATE coupon_template SET issued_count=#{issued} WHERE id=#{id} AND sale_mode=2 " +
            "AND issued_count<#{issued} AND total_count>=#{issued}")
    int project(@Param("id") long id, @Param("issued") long issued);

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
