package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 券的只读查询：券中心列表与“我的券”。
 * <p>
 * 列表只展示上架、未结束且非定向的券；我的券按状态过滤后分页，再回填券名与商家名。
 * 写路径（领券）在 {@link CouponService}，展示字段回填在 {@link CouponDisplayAssembler}。
 */
@Service
@RequiredArgsConstructor
public class CouponCatalogQueryService {

    private final CouponTemplateMapper templateMapper;
    private final UserCouponMapper userCouponMapper;
    private final CouponDisplayAssembler display;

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
        display.fillMerchantNames(flashCoupons);
        return page;
    }

    /**
     * 我的券。status 可选、可多值（{@code status=2,3}），方便页面按「可用 / 不可用」取数；
     * 切分组必须走服务端过滤，否则只能过滤当前页，翻页之后结果就错。
     * <p>
     * 不传 status 是用户默认视图：已使用（2）不返回——用户列表不再展示用过的券。
     * 显式传 status 时原样过滤，领券计数需要一次取全量（含已使用）来对齐每人限领。
     */
    public PageResult<UserCoupon> myCoupons(Long userId, List<Integer> statuses, PageQuery query) {
        boolean filterStatus = statuses != null && !statuses.isEmpty();
        PageResult<UserCoupon> result = PageResult.of(userCouponMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getUserId, userId)
                        .in(filterStatus, UserCoupon::getStatus, statuses)
                        .ne(!filterStatus, UserCoupon::getStatus, UserCoupon.USED)
                        .orderByDesc(UserCoupon::getCreatedAt)
                        .orderByDesc(UserCoupon::getId)));
        display.fillUserCoupons(result.records());
        return result;
    }
}
