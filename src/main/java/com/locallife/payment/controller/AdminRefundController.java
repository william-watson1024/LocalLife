package com.locallife.payment.controller;

import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import com.locallife.payment.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台运营：退款人工处理。
 * <p>
 * 查询仍在 {@code GET /api/payments/refunds}（默认列「需人工」），
 * 这里只补一个写操作：运营线下核对并确认已退款后，把「需人工」退款单推成终态。
 * 单独一个 controller 是为了让路径落在 {@code /api/admin/**} 上，
 * 和用户侧的 {@code /api/payments/**} 分开，方便以后按前缀做权限或审计。
 */
@RestController
@RequestMapping("/api/admin/refunds")
@RequiredArgsConstructor
public class AdminRefundController {

    private final AdminGuard adminGuard;
    private final PaymentService paymentService;

    /**
     * 确认「需人工」退款单已线下退款。
     * <p>
     * 语义是终态，不只是改退款单：退款单 4 → 5（写 refunded_at），订单 70 → 80，
     * 复用用户退款的库存/券回补逻辑，提交后同步商家订单读模型。订单或退款单状态不对
     * （含重复点击）时返回业务错误，不会二次回补。
     */
    @PostMapping("/{orderNo}/resolve")
    public R<Void> resolve(@PathVariable String orderNo) {
        adminGuard.require();
        paymentService.resolveManual(orderNo);
        return R.ok();
    }
}
