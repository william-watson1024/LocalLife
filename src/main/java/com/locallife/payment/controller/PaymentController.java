package com.locallife.payment.controller;

import com.locallife.auth.CustomerGuard;
import com.locallife.auth.UserContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.PrepayResult;
import com.locallife.payment.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final AdminGuard adminGuard;
    private final CustomerGuard customerGuard;

    /** 发起支付：校验归属、状态、是否超时，返回前端要跳转的地址 */
    @PostMapping("/{orderNo}/prepay")
    public R<PrepayResult> prepay(@PathVariable String orderNo) {
        customerGuard.requireNotAdmin();
        return R.ok(paymentService.prepay(UserContext.userId(), orderNo));
    }

    /**
     * 运维查询：需要管理员。
     * <p>
     * 默认查「需人工」（status = 4）——退款单查了很多次渠道都没结论的那批，
     * 没有任何自动流程会再碰它们，只能靠人看。
     */
    @GetMapping("/refunds")
    public R<PageResult<PaymentRefund>> refunds(@RequestParam(required = false) Integer status,
                                                PageQuery page) {
        adminGuard.require();
        return R.ok(paymentService.findRefunds(status, page));
    }

    @GetMapping("/{orderNo}")
    public R<PaymentService.PaymentState> state(@PathVariable String orderNo) {
        return R.ok(paymentService.state(UserContext.userId(), orderNo));
    }

    /** 仅 mock：模拟用户在收银台点了「确认支付」 */
    @PostMapping("/{orderNo}/mock-confirm")
    public R<Map<String, Object>> mockConfirm(@PathVariable String orderNo) {
        customerGuard.requireNotAdmin();
        boolean paid = paymentService.mockConfirm(UserContext.userId(), orderNo);
        return R.ok(Map.of("paid", paid));
    }
}
