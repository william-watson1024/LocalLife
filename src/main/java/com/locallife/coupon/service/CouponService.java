package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.security.AbuseGuard;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CouponService {

    private final CouponTemplateMapper templateMapper;
    private final UserCouponMapper userCouponMapper;
    private final AbuseGuard abuseGuard;

    public PageResult<CouponTemplate> listTemplates(PageQuery query) {
        return PageResult.of(templateMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<CouponTemplate>()
                        .eq(CouponTemplate::getStatus, 1)
                        .orderByAsc(CouponTemplate::getThresholdAmount)
                        .orderByAsc(CouponTemplate::getId)));
    }

    /**
     * 我的券。status 可选、可多值（{@code status=2,3}），方便页面按「可用 / 已用+过期 / 全部」切 tab；
     * 切 tab 必须走服务端过滤，否则只能过滤当前页，翻页之后结果就错。
     */
    public PageResult<UserCoupon> myCoupons(Long userId, List<Integer> statuses, PageQuery query) {
        boolean filterStatus = statuses != null && !statuses.isEmpty();
        return PageResult.of(userCouponMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getUserId, userId)
                        .in(filterStatus, UserCoupon::getStatus, statuses)
                        .orderByDesc(UserCoupon::getCreatedAt)
                        .orderByDesc(UserCoupon::getId)));
    }

    @Transactional
    public UserCoupon receive(Long userId, Long templateId) {
        // 先限流、再扣发行量：被频控挡下的请求连库存都不该碰
        abuseGuard.checkCouponReceive(userId);

        CouponTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null || tpl.getStatus() == null || tpl.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "coupon not found");
        }

        int affected = templateMapper.deductIssuedCount(templateId);
        if (affected == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "sold out");
        }

        UserCoupon uc = new UserCoupon();
        uc.setUserId(userId);
        uc.setTemplateId(templateId);
        uc.setMerchantId(tpl.getMerchantId());
        uc.setThresholdAmount(tpl.getThresholdAmount());
        uc.setDiscountAmount(tpl.getDiscountAmount());
        uc.setStatus(0);
        uc.setExpireAt(LocalDateTime.now().plusDays(tpl.getValidDays()));
        try {
            userCouponMapper.insert(uc);
        } catch (DuplicateKeyException e) {
            throw new BizException(ResultCode.BIZ_ERROR, "already received");
        }
        return uc;
    }
}