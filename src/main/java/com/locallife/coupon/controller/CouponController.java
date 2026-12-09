package com.locallife.coupon.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.seckill.CouponSeckillService;
import com.locallife.coupon.seckill.SeckillClaimStatus;
import com.locallife.coupon.seckill.SeckillStartResult;
import com.locallife.coupon.service.CouponCatalogQueryService;
import com.locallife.coupon.service.CouponDetail;
import com.locallife.coupon.service.CouponDetailService;
import com.locallife.coupon.service.CouponService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/coupons")
@RequiredArgsConstructor
public class CouponController {

    private final CouponService couponService;
    private final CouponCatalogQueryService catalogQueryService;
    private final CouponDetailService detailService;
    private final CouponSeckillService seckillService;

    public record SeckillReq(String requestId) {}

    @GetMapping("/templates")
    public R<PageResult<CouponTemplate>> templates(PageQuery page) {
        return R.ok(catalogQueryService.listTemplates(page));
    }

    @GetMapping("/templates/{templateId}")
    public R<CouponDetail> detail(@PathVariable String templateId) {
        long id;
        try {
            id = Long.parseLong(templateId);
        } catch (NumberFormatException e) {
            throw new BizException(ResultCode.PARAM_ERROR, "无效的优惠券编号");
        }
        return R.ok(detailService.detail(id));
    }

    @PostMapping("/{templateId}/receive")
    public R<UserCoupon> receive(@PathVariable Long templateId) {
        return R.ok(couponService.receive(UserContext.userId(), templateId));
    }

    /**
     * 秒杀抢券：Redis 预扣成功、MQ 确认后立即返回 QUEUED，不落 MySQL。
     * 同一个 requestId 重试返回同一个 claim 的当前状态。
     */
    @PostMapping("/{templateId}/seckill")
    public R<SeckillStartResult> seckill(@PathVariable Long templateId,
                                         @RequestBody(required = false) SeckillReq req) {
        return R.ok(seckillService.claim(UserContext.userId(), templateId,
                req == null ? null : req.requestId()));
    }

    /** 秒杀发放状态：Redis 优先，coupon_claim 兜底。 */
    @GetMapping("/seckill/claims/{claimId}")
    public R<SeckillClaimStatus> claimStatus(@PathVariable String claimId) {
        return R.ok(seckillService.status(UserContext.userId(), claimId));
    }

    /** status 可重复也可逗号分隔（{@code status=2,3}），不传默认不含已使用 */
    @GetMapping("/mine")
    public R<PageResult<UserCoupon>> mine(@RequestParam(required = false) List<Integer> status,
                                          PageQuery page) {
        return R.ok(catalogQueryService.myCoupons(UserContext.userId(), status, page));
    }
}
