package com.locallife.coupon.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.entity.CouponTemplate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CouponTemplateMapper extends BaseMapper<CouponTemplate> {

    /**
     * 扣减发行量：把「还能不能发」的判断挪进 WHERE，用影响行数判断结果。
     * <p>
     * 为什么不能「先 select 判断、再 update」：两个请求可以同时读到 {@code issued_count = total_count - 1}，
     * 然后各自 +1，双双成功——这就是超发。
     * <p>
     * 单条 UPDATE 由 InnoDB 的行锁保证串行：第二个请求拿到锁时重新计算 WHERE，条件已不成立，返回 0 行。
     * 所以「是否发得出去」只由这一句决定，调用方只需要看返回值。
     *
     * @return 1 扣减成功；0 已发完或模板已下架
     */
    @Update("UPDATE coupon_template SET issued_count = issued_count + 1 " +
            "WHERE id = #{templateId} AND status = 1 AND issued_count < total_count")
    int deductIssuedCount(@Param("templateId") Long templateId);
}
