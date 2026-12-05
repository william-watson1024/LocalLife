package com.locallife.admin.controller;

import com.locallife.admin.service.AdminOrderService;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 平台运营的订单查询（只读）。
 * <p>
 * <b>覆盖范围</b>：数据来自 {@code merchant_order}（已支付/核销/退款读模型），
 * 因此只覆盖已支付之后的运营订单；<b>待支付、已取消、已超时的订单不在本表</b>，
 * 按状态 10/30/40 筛选会得到空页。完整订单状态仍以 {@code orders} 分片表为准。
 * <p>
 * 本接口不做订单干预/退款，所有查询都由 {@link AdminGuard} 校验管理员身份。
 */
@RestController
@RequestMapping("/api/admin/orders")
@RequiredArgsConstructor
public class AdminOrderController {

    private final AdminGuard adminGuard;
    private final AdminOrderService adminOrderService;

    /**
     * 订单分页。
     * <p>
     * status 取 {@code Order} 常量（10待支付 … 80已退款）；refundStatus 取
     * {@code PaymentRefund} 常量（0待退款 1已退款 2退款失败 3退款中 4需人工 5已人工处理）。
     * from/to 是 <b>paidAt 的日期闭区间</b>（yyyy-MM-dd，to 含当天）。
     * keyword 模糊匹配 orderNo / productTitle；排序固定 paidAt DESC、orderNo DESC。
     */
    @GetMapping
    public R<PageResult<AdminOrderService.AdminOrderRow>> list(
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) Integer refundStatus,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate from,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate to,
            PageQuery page) {
        adminGuard.require();
        return R.ok(adminOrderService.list(
                merchantId, status, refundStatus, keyword, from, to, page));
    }

    /**
     * 本单详情：列表字段 + originalAmount/discountAmount + items（解析 items_json，
     * 为空回退摘要一行）+ refundReason/refundedAt。订单不存在返回 NOT_FOUND。
     */
    @GetMapping("/{orderNo}")
    public R<AdminOrderService.AdminOrderDetail> detail(@PathVariable String orderNo) {
        adminGuard.require();
        return R.ok(adminOrderService.detail(orderNo));
    }
}
