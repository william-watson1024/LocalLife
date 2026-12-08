package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.security.AbuseGuard;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.event.CouponIssuedEvent;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 普通领券（写路径）。券中心列表与“我的券”在 {@link CouponCatalogQueryService}。
 * <p>
 * 秒杀券不走这里，必须去 {@code /seckill} 走 Redis 预扣。
 * 多张领取的并发正确性靠两件事：
 * <ol>
 *   <li>{@code deductIssuedCount} 先锁住模板行，所有领取按模板串行；</li>
 *   <li>用户已领数量用当前读（READ_COMMITTED）数，RR 快照会漏掉并发已提交的券。</li>
 * </ol>
 * 超限抛异常，整个事务回滚，刚扣的发行量一起退回去。
 */
@Service
@RequiredArgsConstructor
public class CouponService {

    private final CouponTemplateMapper templateMapper;
    private final UserCouponMapper userCouponMapper;
    private final AbuseGuard abuseGuard;
    private final ApplicationEventPublisher events;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public UserCoupon receive(Long userId, Long templateId) {
        // 先限流、再扣发行量：被频控挡下的请求连库存都不该碰
        abuseGuard.checkCouponReceive(userId);

        CouponTemplate tpl = requireOnShelfTemplate(templateId);
        requireDirectClaimMode(tpl);

        deductIssuedCount(templateId);
        requireUserLimitNotReached(userId, templateId, resolvePerUserLimit(tpl));

        UserCoupon uc = buildUserCoupon(userId, templateId, tpl);
        userCouponMapper.insert(uc);
        // 提交之后（AFTER_COMMIT）给用户写「券到账」站内通知；回滚则不会有通知。
        // 通知是旁路：监听器内部吞异常，不影响本次领券。
        events.publishEvent(new CouponIssuedEvent(userId, uc.getId(), templateId, tpl.getTitle()));
        return uc;
    }

    /** 模板必须存在且已上架；不存在与未上架统一按「券不存在」处理。 */
    private CouponTemplate requireOnShelfTemplate(Long templateId) {
        CouponTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null || tpl.getStatus() == null || tpl.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "coupon not found");
        }
        return tpl;
    }

    /** 秒杀券与定向券不能走普通领取入口，必须由各自渠道发放。 */
    private static void requireDirectClaimMode(CouponTemplate tpl) {
        if (Integer.valueOf(2).equals(tpl.getSaleMode())) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券为秒杀券，请到券页抢购");
        }
        if (Integer.valueOf(3).equals(tpl.getSaleMode())) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券为定向券，仅由商家发放");
        }
    }

    /** 先锁模板行扣发行量；扣减 0 行时区分「已下架」与真正售罄。 */
    private void deductIssuedCount(Long templateId) {
        if (templateMapper.deductIssuedCount(templateId) != 0) {
            return;
        }
        CouponTemplate latest = templateMapper.selectById(templateId);
        if (latest == null || latest.getStatus() == null || latest.getStatus() != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券已下架");
        }
        throw new BizException(ResultCode.BIZ_ERROR, "sold out");
    }

    private static int resolvePerUserLimit(CouponTemplate tpl) {
        return tpl.getPerUserLimit() == null || tpl.getPerUserLimit() < 1
                ? 1 : tpl.getPerUserLimit();
    }

    /** 用当前读统计已领数量，达到限领数则拒绝，触发整个事务回滚。 */
    private void requireUserLimitNotReached(Long userId, Long templateId, int limit) {
        Long owned = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getTemplateId, templateId));
        if (owned != null && owned >= limit) {
            throw new BizException(ResultCode.BIZ_ERROR, "最多领取 " + limit + " 张");
        }
    }

    /** 按模板快照生成待领取的券，有效期从领取时刻起算；invalid validDays 兜底 1 天。 */
    private static UserCoupon buildUserCoupon(Long userId, Long templateId, CouponTemplate tpl) {
        int validDays = tpl.getValidDays() == null || tpl.getValidDays() < 1 ? 1 : tpl.getValidDays();
        UserCoupon uc = new UserCoupon();
        uc.setUserId(userId);
        uc.setTemplateId(templateId);
        uc.setMerchantId(tpl.getMerchantId());
        uc.setThresholdAmount(tpl.getThresholdAmount());
        uc.setDiscountAmount(tpl.getDiscountAmount());
        uc.setStatus(0);
        uc.setExpireAt(LocalDateTime.now().plusDays(validDays));
        return uc;
    }
}
