package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.order.service.MerchantOrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户订单/售后查询。身份由 MerchantAuthInterceptor 注入，merchantId 只从
 * {@link MerchantContext} 取，不接受 query/body 传参，避免 A 店看到 B 店的订单。
 * <p>
 * 只读：商家侧不提供退款审批，退款仍由用户申请、系统自动执行。
 * 数据来自 {@code merchant_order} 读模型，极端情况下会比订单账本晚一个补偿周期。
 */
@RestController
@RequestMapping("/api/merchant/orders")
@RequiredArgsConstructor
public class MerchantOrderController {

    private final MerchantOrderService merchantOrderService;

    /**
     * @param status       订单状态，可选
     * @param refundStatus 退款状态，可选
     * @param afterSales   true 时只返回售后（refund_status 非空）
     * @param keyword      订单号 / 套餐名，可选
     */
    @GetMapping
    public R<PageResult<MerchantOrderService.OrderRow>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) Integer refundStatus,
            @RequestParam(required = false) Boolean afterSales,
            @RequestParam(required = false) String keyword,
            PageQuery page) {
        MerchantOrderService.OrderListQuery query = new MerchantOrderService.OrderListQuery(
                status, refundStatus, Boolean.TRUE.equals(afterSales), keyword, page);
        return R.ok(merchantOrderService.list(MerchantContext.merchantId(), query));
    }

    /** 本店订单详情；不存在/不是本店统一 NOT_FOUND。 */
    @GetMapping("/{orderNo}")
    public R<MerchantOrderService.OrderDetail> detail(@PathVariable String orderNo) {
        return R.ok(merchantOrderService.detail(MerchantContext.merchantId(), orderNo));
    }
}
