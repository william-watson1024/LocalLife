package com.locallife.coupon.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.service.CouponService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/coupons")
@RequiredArgsConstructor
public class CouponController {

    private final CouponService couponService;

    @GetMapping("/templates")
    public R<PageResult<CouponTemplate>> templates(PageQuery page) {
        return R.ok(couponService.listTemplates(page));
    }

    @PostMapping("/{templateId}/receive")
    public R<UserCoupon> receive(@PathVariable Long templateId) {
        return R.ok(couponService.receive(UserContext.userId(), templateId));
    }

    /** status 可重复也可逗号分隔（{@code status=2,3}），不传就是全部 */
    @GetMapping("/mine")
    public R<PageResult<UserCoupon>> mine(@RequestParam(required = false) List<Integer> status,
                                          PageQuery page) {
        return R.ok(couponService.myCoupons(UserContext.userId(), status, page));
    }
}