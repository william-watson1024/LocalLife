package com.locallife.payment.controller;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台运营/财务：退款单查询与人工处理。
 * <p>
 * 查询和写操作都放在 {@code /api/admin/**} 下：管理端改为独立 admin JWT 后，
 * C 端路径 {@code /api/payments/**} 只认用户 token，管理员拿不到也进不去；
 * 路径前缀同时让财务角色（3）和操作审计覆盖到这里。
 */
@RestController
@RequestMapping("/api/admin/refunds")
@RequiredArgsConstructor
public class AdminRefundController {

    private final AdminGuard adminGuard;
    private final PaymentService paymentService;

    /**
     * 退款单分页：status 0待退款 1已退款 2失败 3退款中 4需人工 5已人工处理，为空表示全部；
     * 默认按 id DESC。只读，不产生审计记录。
     */
    @GetMapping
    public R<PageResult<PaymentRefund>> list(@RequestParam(required = false) Integer status,
                                             PageQuery page) {
        adminGuard.require();
        return R.ok(paymentService.findRefunds(status, page));
    }

    /**
     * 确认「需人工」退款单已线下退款。
     * <p>
     * 语义是终态，不只是改退款单：退款单 4 → 5（写 refunded_at）；
     * 用户退款还会把订单 70 → 80 并回补库存/券，系统退款（关单到账/重复支付）
     * 只终结退款单、不动物流。重复点击或退款单不在 4 时返回业务错误，不会二次回补。
     */
    @PostMapping("/{orderNo}/resolve")
    public R<Void> resolve(@PathVariable String orderNo) {
        adminGuard.require();
        paymentService.resolveManual(orderNo);
        return R.ok();
    }
}
