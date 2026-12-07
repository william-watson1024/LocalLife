package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.merchant.service.MerchantDashboardService;
import com.locallife.merchant.service.MerchantVerificationQueryService;
import com.locallife.merchant.service.MerchantVerificationQueryService.VerificationRow;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商家经营数据（核销口径）。
 * <p>
 * merchantId 只从 {@link MerchantContext} 取（由 MerchantAuthInterceptor 注入），
 * 不接受 query/body 传参，避免 A 店看到 B 店的数据。
 * <p>
 * 数据只来自 merchant_verification 读模型；这里不提供订单列表，原因见
 * {@link MerchantDashboardService} 的类注释（orders 按 user_id 分片）。
 * 统计卡走 {@link MerchantDashboardService}，明细分页走 {@link MerchantVerificationQueryService}。
 */
@RestController
@RequestMapping("/api/merchant/dashboard")
@RequiredArgsConstructor
public class MerchantDashboardController {

    private final MerchantDashboardService dashboardService;
    private final MerchantVerificationQueryService verificationQueryService;

    /** 今日 / 近 7 天 / 累计的核销笔数与金额。 */
    @GetMapping("/overview")
    public R<MerchantDashboardService.Overview> overview() {
        return R.ok(dashboardService.overview(MerchantContext.merchantId()));
    }

    /**
     * 核销流水分页。from/to 可选，格式 yyyy-MM-dd，to 含当天；
     * 不传表示不限日期。排序固定 verified_at DESC、order_no DESC。
     */
    @GetMapping("/verifications")
    public R<PageResult<VerificationRow>> verifications(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            PageQuery page) {
        return R.ok(verificationQueryService.verifications(
                MerchantContext.merchantId(), from, to, page));
    }
}
