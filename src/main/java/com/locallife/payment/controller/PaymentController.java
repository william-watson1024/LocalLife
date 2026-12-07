package com.locallife.payment.controller;

import com.locallife.auth.CustomerGuard;
import com.locallife.auth.UserContext;
import com.locallife.common.api.R;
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
    private final CustomerGuard customerGuard;

    /** 发起支付：校验归属、状态、是否超时，返回前端要跳转的地址 */
    @PostMapping("/{orderNo}/prepay")
    public R<PrepayResult> prepay(@PathVariable String orderNo) {
        customerGuard.requireNotAdmin();
        return R.ok(paymentService.prepay(UserContext.userId(), orderNo));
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
