package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.security.AbuseGuard;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.event.CouponIssuedEvent;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CouponService {

    private final CouponTemplateMapper templateMapper;
    private final UserCouponMapper userCouponMapper;
    private final AbuseGuard abuseGuard;
    private final MerchantMapper merchantMapper;
    private final ApplicationEventPublisher events;

    public PageResult<CouponTemplate> listTemplates(PageQuery query) {
        LocalDateTime now = LocalDateTime.now();
        PageResult<CouponTemplate> page = PageResult.of(templateMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<CouponTemplate>()
                        .eq(CouponTemplate::getStatus, 1)
                        // 定向券只由任务发放，不进入券中心
                        .ne(CouponTemplate::getSaleMode, 3)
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
            Map<Long, String> names = merchantNames(merchantIds);
            flashCoupons.forEach(tpl -> tpl.setMerchantName(names.get(tpl.getMerchantId())));
        }
        return page;
    }

    /**
     * 我的券。status 可选、可多值（{@code status=2,3}），方便页面按「可用 / 已用+过期 / 全部」切 tab；
     * 切 tab 必须走服务端过滤，否则只能过滤当前页，翻页之后结果就错。
     * <p>
     * 券名和适用商家不在 {@code user_coupon} 里：模板和商家都在默认库，而券在分片库，跨库 join 不可用，
     * 所以先分页取券，再按 id 批量回填。每页固定多两次查询，不随券数量增长。
     */
    public PageResult<UserCoupon> myCoupons(Long userId, List<Integer> statuses, PageQuery query) {
        boolean filterStatus = statuses != null && !statuses.isEmpty();
        PageResult<UserCoupon> result = PageResult.of(userCouponMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getUserId, userId)
                        .in(filterStatus, UserCoupon::getStatus, statuses)
                        .orderByDesc(UserCoupon::getCreatedAt)
                        .orderByDesc(UserCoupon::getId)));
        fillDisplayInfo(result.records());
        return result;
    }

    private void fillDisplayInfo(List<UserCoupon> coupons) {
        if (coupons.isEmpty()) return;
        List<Long> templateIds = coupons.stream().map(UserCoupon::getTemplateId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, CouponTemplate> templates = templateIds.isEmpty() ? Map.of()
                : templateMapper.selectByIds(templateIds).stream()
                .collect(Collectors.toMap(CouponTemplate::getId, Function.identity()));
        List<Long> merchantIds = coupons.stream().map(UserCoupon::getMerchantId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> names = merchantIds.isEmpty() ? Map.of() : merchantNames(merchantIds);
        for (UserCoupon coupon : coupons) {
            CouponTemplate tpl = templates.get(coupon.getTemplateId());
            if (tpl != null) coupon.setTitle(tpl.getTitle());
            if (coupon.getMerchantId() != null) {
                coupon.setMerchantName(names.get(coupon.getMerchantId()));
            }
        }
    }

    private Map<Long, String> merchantNames(Collection<Long> merchantIds) {
        Map<Long, String> names = new HashMap<>();
        for (Merchant merchant : merchantMapper.selectByIds(merchantIds)) {
            names.put(merchant.getId(), merchant.getName());
        }
        return names;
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

    /** 先锁模板行扣发行量；扣减 0 行说明已抢光。 */
    private void deductIssuedCount(Long templateId) {
        if (templateMapper.deductIssuedCount(templateId) == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "sold out");
        }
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

    /** 按模板快照生成待领取的券，有效期从领取时刻起算。 */
    private static UserCoupon buildUserCoupon(Long userId, Long templateId, CouponTemplate tpl) {
        UserCoupon uc = new UserCoupon();
        uc.setUserId(userId);
        uc.setTemplateId(templateId);
        uc.setMerchantId(tpl.getMerchantId());
        uc.setThresholdAmount(tpl.getThresholdAmount());
        uc.setDiscountAmount(tpl.getDiscountAmount());
        uc.setStatus(0);
        uc.setExpireAt(LocalDateTime.now().plusDays(tpl.getValidDays()));
        return uc;
    }
}
