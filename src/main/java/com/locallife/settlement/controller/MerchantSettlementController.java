package com.locallife.settlement.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.settlement.service.MerchantSettlementQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户结算账单查询。
 * <p>
 * 路径前缀 {@code /api/merchant/settlements/**} 已在 {@code MerchantPermissionInterceptor}
 * 的 OWNER_ONLY 列表里，店员会被直接拒绝，这里不再重复判角色。
 * merchantId 只从 {@link MerchantContext} 取，不接受 query/body 传参，避免 A 店看到 B 店的账单。
 * <p>
 * 只读：打款由平台后台完成，商户侧不能改状态。
 */
@RestController
@RequestMapping("/api/merchant/settlements")
@RequiredArgsConstructor
public class MerchantSettlementController {

    private final MerchantSettlementQueryService settlementQueryService;

    /** 本店账单分页：status 0待打款/1已打款，为空表示全部；按结算日倒序。 */
    @GetMapping
    public R<PageResult<MerchantSettlementQueryService.SettlementRow>> list(
            @RequestParam(required = false) Integer status,
            PageQuery page) {
        return R.ok(settlementQueryService.merchantList(MerchantContext.merchantId(), status, page));
    }

    /** 待打款 / 已打款合计 + 本月已核销，用于页面顶部三张统计卡。 */
    @GetMapping("/summary")
    public R<MerchantSettlementQueryService.Summary> summary() {
        return R.ok(settlementQueryService.summary(MerchantContext.merchantId()));
    }
}
