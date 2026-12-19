package com.locallife.order.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.R;
import com.locallife.common.payment.RefundApplication;
import com.locallife.common.payment.RefundPreview;
import com.locallife.common.payment.RefundSnapshot;
import com.locallife.order.controller.OrderRequests.RefundReq;
import com.locallife.order.service.OrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 订单生命周期动作：取消与退款申请。
 * <p>
 * 路径与返回结构保持 {@code /api/orders} 原有契约；退款状态仍以 payment_refund 为准。
 */
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderLifecycleController {

    private final OrderService orderService;
    private final RefundApplication refundApplication;

    @GetMapping("/{orderNo}/refund-preview")
    public R<RefundPreview> previewRefund(@PathVariable String orderNo) {
        return R.ok(refundApplication.preview(UserContext.userId(), orderNo));
    }

    @PostMapping("/{orderNo}/cancel")
    public R<Void> cancel(@PathVariable String orderNo) {
        orderService.cancel(UserContext.userId(), orderNo);
        return R.ok();
    }

    /**
     * 用户申请退款：只有已支付、未核销的订单能进入；重复申请幂等返回已有退款单。
     * <p>
     * body 可选：不传 / 空 body 走旧行为（原因默认「其他」）；传了则限制四个原因枚举，
     * 补充说明最多 200 字。
     */
    @PostMapping("/{orderNo}/refund")
    public R<RefundSnapshot> refund(
            @PathVariable String orderNo,
            @RequestBody(required = false) @Valid RefundReq req) {
        String reasonCode = req == null ? null : req.reasonCode();
        String reasonText = req == null ? null : req.reasonText();
        return R.ok(refundApplication.apply(
                UserContext.userId(), orderNo, reasonCode, reasonText));
    }
}
