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
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class CouponService {

    private final CouponTemplateMapper templateMapper;
    private final UserCouponMapper userCouponMapper;
    private final AbuseGuard abuseGuard;
    private final MerchantMapper merchantMapper;

    public PageResult<CouponTemplate> listTemplates(PageQuery query) {
        LocalDateTime now = LocalDateTime.now();
        PageResult<CouponTemplate> page = PageResult.of(templateMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<CouponTemplate>()
                        .eq(CouponTemplate::getStatus, 1)
                        // 秒杀券还没开始也要展示（前端倒计时），但已结束的不再出现
                        .and(w -> w.eq(CouponTemplate::getSaleMode, 1)
                                .or()
                                .gt(CouponTemplate::getEndAt, now))
                        .orderByAsc(CouponTemplate::getThresholdAmount)
                        .orderByAsc(CouponTemplate::getId)));
        List<CouponTemplate> flashCoupons = page.records().stream()
                .filter(tpl -> Integer.valueOf(2).equals(tpl.getSaleMode()))
                .toList();
        List<Long> merchantIds = flashCoupons.stream().map(CouponTemplate::getMerchantId)
                .filter(Objects::nonNull).distinct().toList();
        if (!merchantIds.isEmpty()) {
            Map<Long, String> names = new HashMap<>();
            for (Merchant merchant : merchantMapper.selectByIds(merchantIds)) {
                names.put(merchant.getId(), merchant.getName());
            }
            flashCoupons.forEach(tpl -> tpl.setMerchantName(names.get(tpl.getMerchantId())));
        }
        return page;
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

    /**
     * 普通领券。秒杀券不走这里，必须去 {@code /seckill} 走 Redis 预扣。
     * <p>
     * 多张领取的并发正确性靠两件事：
     * <ol>
     *   <li>{@code deductIssuedCount} 先锁住模板行，所有领取按模板串行；</li>
     *   <li>用户已领数量用当前读（READ_COMMITTED）数，RR 快照会漏掉并发已提交的券。</li>
     * </ol>
     * 超限抛异常，整个事务回滚，刚扣的发行量一起退回去。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public UserCoupon receive(Long userId, Long templateId) {
        // 先限流、再扣发行量：被频控挡下的请求连库存都不该碰
        abuseGuard.checkCouponReceive(userId);

        CouponTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null || tpl.getStatus() == null || tpl.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "coupon not found");
        }
        if (Integer.valueOf(2).equals(tpl.getSaleMode())) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券为秒杀券，请到券页抢购");
        }

        int affected = templateMapper.deductIssuedCount(templateId);
        if (affected == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "sold out");
        }

        int limit = tpl.getPerUserLimit() == null || tpl.getPerUserLimit() < 1
                ? 1 : tpl.getPerUserLimit();
        Long owned = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getTemplateId, templateId));
        if (owned != null && owned >= limit) {
            throw new BizException(ResultCode.BIZ_ERROR, "最多领取 " + limit + " 张");
        }

        UserCoupon uc = new UserCoupon();
        uc.setUserId(userId);
        uc.setTemplateId(templateId);
        uc.setMerchantId(tpl.getMerchantId());
        uc.setThresholdAmount(tpl.getThresholdAmount());
        uc.setDiscountAmount(tpl.getDiscountAmount());
        uc.setStatus(0);
        uc.setExpireAt(LocalDateTime.now().plusDays(tpl.getValidDays()));
        userCouponMapper.insert(uc);
        return uc;
    }
}
