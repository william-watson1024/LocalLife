package com.locallife.coupon.mapper;

import com.locallife.coupon.seckill.SeckillTransfer;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface SeckillTransferMapper {
    String COLUMNS = "SELECT transfer_id,template_id,bucket_id,amount,status FROM coupon_stock_transfer ";
    String KEY = "WHERE bucket_id=#{bucket} AND transfer_id=#{id}";
    String OPEN = " AND status IN ('PREPARED','DEBITED','CREDITED','CANCELLED')";

    @Insert("INSERT IGNORE INTO coupon_stock_transfer (transfer_id,template_id,bucket_id,amount,status) " +
            "VALUES (#{t.transferId},#{t.templateId},#{bucket},#{t.amount},#{state})")
    int insert(@Param("t") SeckillTransfer transfer, @Param("bucket") int bucket, @Param("state") String state);

    @Select(COLUMNS + KEY)
    SeckillTransfer find(@Param("id") String id, @Param("bucket") int bucket);

    @Select(COLUMNS + KEY + " FOR UPDATE")
    SeckillTransfer lock(@Param("id") String id, @Param("bucket") int bucket);

    @Update("UPDATE coupon_stock_transfer SET status=#{next} WHERE bucket_id=#{t.source} " +
            "AND transfer_id=#{t.transferId} AND template_id=#{t.templateId} AND amount=#{t.amount} AND status=#{prev}")
    int advance(@Param("t") SeckillTransfer transfer, @Param("prev") String prev, @Param("next") String next);

    @Update("UPDATE coupon_stock_bucket SET total_count=total_count-#{amount} " +
            "WHERE bucket_id=#{source} AND template_id=#{templateId} AND total_count-issued_count>=#{amount}")
    int debit(SeckillTransfer transfer);

    @Update("UPDATE coupon_stock_bucket SET total_count=total_count+#{t.amount} " +
            "WHERE bucket_id=#{bucket} AND template_id=#{t.templateId}")
    int credit(@Param("t") SeckillTransfer transfer, @Param("bucket") int bucket);

    @Select(COLUMNS + "WHERE bucket_id=#{bucket}" + OPEN + " ORDER BY scan_at,transfer_id LIMIT #{limit}")
    List<SeckillTransfer> pending(@Param("bucket") int bucket, @Param("limit") int limit);

    @Update("UPDATE coupon_stock_transfer SET scan_at=#{time} " + KEY)
    void rotate(@Param("id") String id, @Param("bucket") int bucket, @Param("time") LocalDateTime time);

    @Select("SELECT COUNT(*) FROM coupon_stock_transfer WHERE bucket_id=#{bucket} AND template_id=#{template}" + OPEN)
    long active(@Param("template") long template, @Param("bucket") int bucket);
}
