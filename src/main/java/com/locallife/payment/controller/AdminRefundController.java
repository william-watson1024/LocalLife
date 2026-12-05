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
 * 这里只补一个写操作：把已核对过的「需人工」单标记成「已人工处理」。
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
     * 标记「需人工」退款单已人工处理。
     * <p>
     * 只改该 order_no 下 status = 4 的行（条件更新）：不存在或已被别人处理过时
     * 受影响行数为 0，回一句可读业务错误，避免重复点击把状态从 5 改回去。
     */
    @PostMapping("/{orderNo}/resolve")
    public R<Void> resolve(@PathVariable String orderNo) {
        adminGuard.require();
        paymentService.resolveManual(orderNo);
        return R.ok();
    }
}
