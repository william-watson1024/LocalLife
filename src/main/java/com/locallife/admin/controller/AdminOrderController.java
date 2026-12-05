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
 * <b>数据来源</b>：默认库的 {@code admin_order_index}（全状态订单索引），覆盖
 * 10 待支付 / 20 已支付 / 30 已取消 / 40 已超时 / 50 异常 / 60 已核销 / 70 退款中 / 80 已退款。
 * 索引是派生数据，权威仍是 {@code orders} 分片表；迁移之前就存在的待支付/取消/超时订单没有索引行。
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
     * from/to 是 <b>paidAt 的日期闭区间</b>（yyyy-MM-dd，to 含当天）；待支付/取消/超时的订单
     * paid_at 为空，只在未传 from/to 时出现。
     * keyword 模糊匹配 orderNo / productTitle；排序固定 paidAt DESC（空值排最后）、
     * createdAt DESC、orderNo DESC。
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
     * 为空回退摘要一行）+ refundReason/refundedAt。索引不存原价/优惠，
     * originalAmount/discountAmount 返回 null（前端显示 —）。订单不存在返回 NOT_FOUND。
     */
    @GetMapping("/{orderNo}")
    public R<AdminOrderService.AdminOrderDetail> detail(@PathVariable String orderNo) {
        adminGuard.require();
        return R.ok(adminOrderService.detail(orderNo));
    }
}
