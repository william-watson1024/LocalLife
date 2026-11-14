package com.locallife.coupon.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.entity.CouponTemplate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CouponTemplateMapper extends BaseMapper<CouponTemplate> {

    /**
     * TODO(你来实现)：扣减发行量，必须做到并发下不超发。
     *
     * 现在这一版是故意写错的——它只加不减判断，
     * 单线程没问题，一并发就超发。跑 CouponConcurrencyTest 能看到。
     *
     * 提示：把"还能不能发"的条件挪进 WHERE，然后看影响行数。
     */
    @Update("UPDATE coupon_template SET issued_count = issued_count + 1 WHERE id = #{templateId}")
    int deductIssuedCount(@Param("templateId") Long templateId);
}