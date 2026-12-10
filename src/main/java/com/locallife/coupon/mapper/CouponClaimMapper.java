package com.locallife.coupon.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.entity.CouponClaim;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface CouponClaimMapper extends BaseMapper<CouponClaim> {

    @Select("<script>SELECT * FROM coupon_claim WHERE user_id IN " +
            "<foreach collection='userIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> " +
            "AND claim_id IN " +
            "<foreach collection='claimIds' item='cid' open='(' separator=',' close=')'>#{cid}</foreach>" +
            "</script>")
    List<CouponClaim> selectByClaimIds(@Param("userIds") List<Long> userIds,
                                       @Param("claimIds") List<String> claimIds);

    @Insert("<script>INSERT INTO coupon_claim " +
            "(id, claim_id, attempt_id, user_id, template_id, user_coupon_id, " +
            "claim_count, status, fail_reason, created_at, updated_at) VALUES " +
            "<foreach collection='list' item='c' separator=','>" +
            "(#{c.id}, #{c.claimId}, #{c.attemptId}, #{c.userId}, #{c.templateId}, " +
            "#{c.userCouponId}, #{c.claimCount}, #{c.status}, #{c.failReason}, " +
            "#{c.createdAt}, #{c.updatedAt})</foreach></script>")
    int insertBatch(@Param("list") List<CouponClaim> list);

    /** 按幂等键查一次领取的最终结果；没有说明 consumer 还没处理或失败重试中。 */
    default CouponClaim selectByClaimId(Long userId, String claimId) {
        return selectOne(new LambdaQueryWrapper<CouponClaim>()
                .eq(CouponClaim::getUserId, userId)
                .eq(CouponClaim::getClaimId, claimId));
    }
}
