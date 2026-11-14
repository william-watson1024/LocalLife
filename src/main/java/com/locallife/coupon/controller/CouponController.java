package com.locallife.coupon.controller;

import com.locallife.auth.UserContext;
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
    public R<List<CouponTemplate>> templates() {
        return R.ok(couponService.listTemplates());
    }

    @PostMapping("/{templateId}/receive")
    public R<UserCoupon> receive(@PathVariable Long templateId) {
        return R.ok(couponService.receive(UserContext.userId(), templateId));
    }

    @GetMapping("/mine")
    public R<List<UserCoupon>> mine() {
        return R.ok(couponService.myCoupons(UserContext.userId()));
    }
}